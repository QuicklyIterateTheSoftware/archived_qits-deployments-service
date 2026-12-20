package eu.wohlben.qits.deployments.api;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.deployments.deployments.entity.PdResource;
import eu.wohlben.qits.deployments.deployments.persistence.PdResourceRepository;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * {@code GET /deployments/api/claims/databases} (qits-4268): each provisioned postgres database
 * with its owning application, ordered by database, never a password.
 *
 * <p>The suite shares one database, so each case uses its own names and reads its own entries.
 */
@QuarkusTest
public class PdDatabaseClaimApiTest {

  private static final String PATH = "/deployments/api/claims/databases";
  private static final String SECRET = "a-password-nobody-should-ever-see-here";

  @Inject PdResourceRepository resources;

  private PdResource row(
      String type, String application, String environment, String resource, String database, String role) {
    PdResource row = new PdResource();
    row.id = UUID.randomUUID().toString();
    row.applicationName = application;
    row.environmentName = environment;
    row.resourceName = resource;
    row.resourceType = type;
    row.databaseName = database;
    row.roleName = role;
    row.password = SECRET;
    row.createdAt = Instant.now();
    return row;
  }

  private void persist(PdResource row) {
    QuarkusTransaction.requiringNew().run(() -> resources.persist(row));
  }

  @Test
  void aDatabaseCarriesItsApplicationResourceRoleAndServer() {
    PdResource row =
        row("postgresql", "dbclaims-a", "staging", "db", "qits_dbclaims_a", "qits_dbclaims_a");
    row.server = "private";
    persist(row);

    Map<String, Object> claim = claimOf("qits_dbclaims_a");
    assertEquals("dbclaims-a", claim.get("applicationName"));
    assertEquals("staging", claim.get("environmentName"));
    assertEquals("db", claim.get("resourceName"));
    assertEquals("qits_dbclaims_a", claim.get("roleName"));
    assertEquals("private", claim.get("server"));
  }

  @Test
  void aPlatformPlaneRowHasNoEnvironment() {
    persist(row("postgresql", "dbclaims-boot", null, "db", "qits_dbclaims_boot", "qits_dbclaims_boot"));

    assertNull(claimOf("qits_dbclaims_boot").get("environmentName"));
  }

  @Test
  void onlyDatabasesAreListedNotMonitorRolesOrIdpClients() {
    persist(
        row("postgresql-monitor", "dbclaims-mon", "staging", "stats", null, "qits_dbclaims_mon_monitor"));
    PdResource idp = row("idp-client", "dbclaims-mon", "staging", "idp", null, null);
    idp.clientId = "dbclaims-mon-staging";
    persist(idp);

    for (Map<String, Object> claim : claims()) {
      assertFalse("dbclaims-mon".equals(claim.get("applicationName")), String.valueOf(claim));
    }
  }

  @Test
  void claimsAreOrderedByDatabase() {
    persist(row("postgresql", "dbclaims-z", "staging", "db", "qits_dbclaims_order_b", "qits_dbclaims_order_b"));
    persist(row("postgresql", "dbclaims-y", "staging", "db", "qits_dbclaims_order_a", "qits_dbclaims_order_a"));

    List<String> databases =
        claims().stream().map(claim -> (String) claim.get("database")).toList();
    assertTrue(
        databases.indexOf("qits_dbclaims_order_a") < databases.indexOf("qits_dbclaims_order_b"),
        String.valueOf(databases));
  }

  @Test
  void noPasswordEverReachesTheWire() {
    persist(row("postgresql", "dbclaims-s", "staging", "db", "qits_dbclaims_s", "qits_dbclaims_s"));

    List<Map<String, Object>> claims = claims();
    assertTrue(claims.stream().anyMatch(c -> "qits_dbclaims_s".equals(c.get("database"))));
    for (Map<String, Object> claim : claims) {
      assertFalse(claim.containsKey("password"));
      assertFalse(claim.values().stream().anyMatch(SECRET::equals));
    }
  }

  @Test
  void anAgentMayReadAndAnOperatorMayNot() {
    given()
        .header("Authorization", SuiteBearers.bearer("dbclaims-agent", "qits:agent"))
        .when()
        .get(PATH)
        .then()
        .statusCode(200);
    given()
        .header("Authorization", SuiteBearers.operator())
        .when()
        .get(PATH)
        .then()
        .statusCode(403);
  }

  private Map<String, Object> claimOf(String database) {
    return claims().stream()
        .filter(claim -> database.equals(claim.get("database")))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no claim for " + database));
  }

  private List<Map<String, Object>> claims() {
    return given()
        .header("Authorization", SuiteBearers.platform())
        .when()
        .get(PATH)
        .then()
        .statusCode(200)
        .extract()
        .jsonPath()
        .getList("claims");
  }
}
