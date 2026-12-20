package eu.wohlben.qits.deployments.deployments.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.deployments.deployments.control.SpecSource.DeploymentSpec.ResourceSpec;
import eu.wohlben.qits.deployments.deployments.entity.PdResource;
import eu.wohlben.qits.deployments.deployments.persistence.PdResourceRepository;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The monitor resource, {@code postgresql-monitor:<name>} (qits-4268), between the registry and the
 * seam: which request goes out, which row is written, which variables come back, and what is
 * refused. What postgres does with the request is {@code PgResourceProvisionerTest}'s.
 */
@QuarkusTest
public class ResourceProvisioningMonitorTest {

  @Inject ResourceProvisioning provisioning;
  @Inject FakeResourceProvisioner provisioner;
  @Inject PdResourceRepository resources;

  @BeforeEach
  void reset() {
    provisioner.reset();
  }

  private static List<ResourceProvisioning.Resolved> monitor(String name) {
    return List.of(
        new ResourceProvisioning.Resolved(name, null, ResourceSpec.Type.POSTGRESQL_MONITOR));
  }

  private PdResource row(String application, String environment, String name) {
    return QuarkusTransaction.requiringNew()
        .call(() -> resources.findOne(application, environment, name))
        .orElseThrow();
  }

  private void existing(
      String type, String application, String environment, String name, String database, String role) {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              PdResource row = new PdResource();
              row.id = UUID.randomUUID().toString();
              row.applicationName = application;
              row.environmentName = environment;
              row.resourceName = name;
              row.resourceType = type;
              row.databaseName = database;
              row.roleName = role;
              row.password = "a-recorded-password";
              row.createdAt = Instant.now();
              resources.persist(row);
            });
  }

  @Test
  void resolveKeepsTheMonitorTypeAndNoDatabase() {
    assertEquals(
        monitor("stats"),
        ResourceProvisioning.resolve(
            "qits-mon-resolve",
            List.of(new ResourceSpec("stats", null, ResourceSpec.Type.POSTGRESQL_MONITOR))));
  }

  @Test
  void aNewMonitorRoleIsAskedForWrittenDownAndInjected() {
    List<DeploymentDriver.ResourceBinding> bindings =
        provisioning.ensureAll("qits-mon-new", "mon-a", monitor("stats"));

    ResourceProvisioner.Request request = provisioner.requests().get(0);
    assertEquals(ResourceProvisioner.Kind.MONITOR, request.kind());
    assertEquals("qits_mon_new_monitor", request.roleName());
    assertNull(request.databaseName(), "a monitor role owns no database");
    assertNull(request.storedPassword());

    PdResource row = row("qits-mon-new", "mon-a", "stats");
    assertEquals("postgresql-monitor", row.resourceType);
    assertEquals("qits_mon_new_monitor", row.roleName);
    assertNull(row.databaseName);
    assertEquals(request.freshPassword(), row.password);
    assertEquals("public", row.server);

    assertEquals(1, bindings.size());
    DeploymentDriver.ResourceBinding binding = bindings.get(0);
    assertEquals("stats", binding.name());
    assertEquals(
        "jdbc:postgresql://mon-a-qits-oci-postgresql:5432/postgres", binding.value("URL"));
    assertEquals("qits_mon_new_monitor", binding.value("USERNAME"));
    assertEquals(request.freshPassword(), binding.value("PASSWORD"));
  }

  @Test
  void aRedeploymentSendsTheRecordedPasswordSoAResetVolumeGetsItBack() {
    provisioning.ensureAll("qits-mon-again", "mon-b", monitor("stats"));
    String first = row("qits-mon-again", "mon-b", "stats").password;
    provisioner.reset();

    List<DeploymentDriver.ResourceBinding> bindings =
        provisioning.ensureAll("qits-mon-again", "mon-b", monitor("stats"));

    assertEquals(first, provisioner.requests().get(0).storedPassword());
    assertEquals(first, bindings.get(0).value("PASSWORD"));
    assertEquals(first, row("qits-mon-again", "mon-b", "stats").password);
  }

  @Test
  void recordedBindingsCarryTheMonitorRole() {
    provisioning.ensureAll("qits-mon-recorded", "mon-c", monitor("stats"));
    String password = row("qits-mon-recorded", "mon-c", "stats").password;

    List<DeploymentDriver.ResourceBinding> recorded =
        QuarkusTransaction.requiringNew()
            .call(() -> provisioning.recordedBindings("qits-mon-recorded", "mon-c"));

    assertEquals(1, recorded.size());
    assertEquals(
        "jdbc:postgresql://mon-c-qits-oci-postgresql:5432/postgres", recorded.get(0).value("URL"));
    assertEquals("qits_mon_recorded_monitor", recorded.get(0).value("USERNAME"));
    assertEquals(password, recorded.get(0).value("PASSWORD"));
  }

  @Test
  void aSeamFailureFailsTheDeploymentAndWritesNoRow() {
    provisioner.scriptResult(new ResourceProvisioner.Result(false, null, "postgres refused: no"));

    ResourceException refused =
        assertThrows(
            ResourceException.class,
            () -> provisioning.ensureAll("qits-mon-fail", "mon-d", monitor("stats")));

    assertTrue(refused.getMessage().contains("qits_mon_fail_monitor"), refused.getMessage());
    assertTrue(
        QuarkusTransaction.requiringNew()
            .call(() -> resources.findOne("qits-mon-fail", "mon-d", "stats"))
            .isEmpty());
  }

  @Test
  void aRoleAnotherApplicationHoldsIsRefused() {
    existing("postgresql-monitor", "qits-mon-other", "mon-e", "stats", null, "qits_mon_taken_monitor");

    ResourceException refused =
        assertThrows(
            ResourceException.class,
            () -> provisioning.ensureAll("qits-mon-taken", "mon-e", monitor("stats")));

    assertTrue(refused.getMessage().contains("qits-mon-other"), refused.getMessage());
    assertTrue(provisioner.requests().isEmpty(), "nothing reached postgres");
  }

  @Test
  void aRoleThatIsSomebodysDatabaseIsRefused() {
    existing(
        "postgresql", "qits-mon-db-owner", "mon-f", "db", "qits_mon_clash_monitor", "qits_mon_clash_monitor");

    ResourceException refused =
        assertThrows(
            ResourceException.class,
            () -> provisioning.ensureAll("qits-mon-clash", "mon-f", monitor("stats")));

    assertTrue(refused.getMessage().contains("qits-mon-db-owner"), refused.getMessage());
  }

  @Test
  void aNameThatIsAlreadyAnotherResourceTypeIsRefused() {
    existing("postgresql", "qits-mon-retype", "mon-g", "stats", "qits_mon_retype", "qits_mon_retype");

    ResourceException refused =
        assertThrows(
            ResourceException.class,
            () -> provisioning.ensureAll("qits-mon-retype", "mon-g", monitor("stats")));

    assertTrue(refused.getMessage().contains("already a `postgresql`"), refused.getMessage());
  }

  @Test
  void aDatabaseNamedLikeAnotherApplicationsMonitorRoleIsRefused() {
    existing("postgresql-monitor", "qits-mon-holder", "mon-h", "stats", null, "qits_mon_victim");

    ResourceException refused =
        assertThrows(
            ResourceException.class,
            () ->
                provisioning.ensureAll(
                    "qits-mon-thief",
                    "mon-h",
                    List.of(new ResourceProvisioning.Resolved("db", "qits_mon_victim"))));

    assertTrue(refused.getMessage().contains("monitor role"), refused.getMessage());
    assertTrue(provisioner.requests().isEmpty(), "nothing reached postgres");
  }
}
