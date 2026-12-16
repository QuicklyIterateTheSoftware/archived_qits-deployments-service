package eu.wohlben.qits.deployments.deployments.control;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;

import eu.wohlben.qits.deployments.api.SuiteBearers;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The host check a release asks before it is tagged (qits-4001): {@code POST
 * /deployments/api/host-claims/check} against {@link FakeDeploymentDriver}'s labels. It must judge
 * a file as the deploy's {@link HostClaims#clash} does, and change nothing.
 */
@QuarkusTest
class PdHostClaimTest {

  private static final String CHECK = "/deployments/api/host-claims/check";

  @Inject FakeDeploymentDriver driver;
  @Inject DeployService deployService;

  private String environmentId;
  private String environmentName;
  private String host;

  @BeforeEach
  void reset() throws Exception {
    deployService.awaitIdle();
    driver.reset();
    String token = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    environmentName = "hc-" + token;
    host = "hc-host-" + token;
    environmentId =
        given()
            .header("Authorization", SuiteBearers.platform())
            .contentType(ContentType.JSON)
            .body(Map.of("name", environmentName, "designated", true))
            .when()
            .post("/deployments/api/environments")
            .then()
            .statusCode(201)
            .extract()
            .path("environment.id");
  }

  /** A private, direct service of {@code application} serving {@code host} in the environment. */
  private DeploymentDriver.LabelledService serving(
      String application, String host, String takesHostFrom) {
    Map<String, String> labels = new HashMap<>();
    labels.put(DeploymentDriver.APP_NAME_LABEL, application);
    labels.put(DeploymentDriver.ENVIRONMENT_LABEL, environmentId);
    labels.put(DeploymentDriver.EXPOSURE_LABEL, "private");
    labels.put(DeploymentDriver.INGRESS_LABEL, "direct");
    labels.put(DeploymentDriver.HOSTS_LABEL, host);
    labels.put(DeploymentDriver.ROUTES_LABEL, "/" + application);
    if (takesHostFrom != null) {
      labels.put(DeploymentDriver.TAKES_HOST_FROM_LABEL, takesHostFrom);
    }
    return new DeploymentDriver.LabelledService(environmentName + "-" + application, labels);
  }

  private String declaration(String extra) {
    return "host: "
        + host
        + "\nroutes: /projects\nexposure: private\ntls: wildcard\ningress: direct\n"
        + extra;
  }

  private io.restassured.response.ValidatableResponse check(String repository, String yaml) {
    Map<String, String> body = new HashMap<>();
    body.put("repository", repository);
    body.put("declaration", yaml);
    return given()
        .header("Authorization", SuiteBearers.platform())
        .contentType(ContentType.JSON)
        .body(body)
        .when()
        .post(CHECK)
        .then();
  }

  @Test
  void aHostAnotherApplicationHoldsIsTheDeploysRefusal() {
    driver.scriptLabelledServices(List.of(serving("qits-projects-goservice", host, null)));

    check("qits-projects-service", declaration("application: qits-projects\n"))
        .statusCode(200)
        .body("application", equalTo("qits-projects"))
        .body(
            "problems",
            contains(
                "the "
                    + environmentName
                    + " host `"
                    + host
                    + "` is claimed by both qits-projects and qits-projects-goservice"));
  }

  @Test
  void aFreeHostPasses() {
    driver.scriptLabelledServices(List.of(serving("qits-other", "other-" + host, null)));

    check("qits-projects-service", declaration("application: qits-projects\n"))
        .statusCode(200)
        .body("application", equalTo("qits-projects"))
        .body("problems", empty());
  }

  @Test
  void theApplicationsOwnServiceIsNoCollision() {
    driver.scriptLabelledServices(List.of(serving("qits-projects", host, null)));

    check("qits-projects-service", declaration("application: qits-projects\n"))
        .statusCode(200)
        .body("problems", empty());
  }

  @Test
  void aLinkedTakeoverPassesAsAtDeploy() {
    driver.scriptLabelledServices(List.of(serving("qits-projects", host, null)));

    check("qits-projects-goservice", declaration("takes_host_from: qits-projects\n"))
        .statusCode(200)
        .body("application", equalTo("qits-projects-goservice"))
        .body("problems", empty());
  }

  @Test
  void aFileThatDoesNotParseIsAProblem() {
    check("qits-broken", "routes: [not a list\nunknown_key: 1\n")
        .statusCode(200)
        .body("application", equalTo("qits-broken"))
        .body("problems", hasSize(1))
        .body("problems[0]", startsWith(".config/qits/deployments.yml of qits-broken"));
  }

  @Test
  void anUnreadableRuntimeChecksNothing() {
    driver.scriptLabelledServices(null);

    check("qits-projects-service", declaration("")).statusCode(503);
  }

  @Test
  void aBodyWithoutTheFileIsRefused() {
    given()
        .header("Authorization", SuiteBearers.platform())
        .contentType(ContentType.JSON)
        .body(Map.of("repository", "qits-projects-service"))
        .when()
        .post(CHECK)
        .then()
        .statusCode(400);
  }

  /** The environment's deployments, as the listing answers them. */
  private List<Object> deployments() {
    return given()
        .header("Authorization", SuiteBearers.operator())
        .when()
        .get("/deployments/api/deployments?environmentId=" + environmentId)
        .then()
        .statusCode(200)
        .extract()
        .jsonPath()
        .getList("deployments");
  }

  @Test
  void theCheckChangesNothing() {
    driver.scriptLabelledServices(List.of(serving("qits-projects-goservice", host, null)));

    check("qits-projects-service", declaration("application: qits-projects\n")).statusCode(200);

    assertEquals(List.of(), deployments());
    assertEquals(0, driver.applied().size());
  }
}
