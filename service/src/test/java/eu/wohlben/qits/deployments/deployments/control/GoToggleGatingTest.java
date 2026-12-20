package eu.wohlben.qits.deployments.deployments.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.deployments.bus.PdCertificateSubscriber;
import eu.wohlben.qits.deployments.bus.PdRepositoryRenamedSubscriber;
import eu.wohlben.qits.deployments.bus.PdSoftwareReleaseSubscriber;
import eu.wohlben.qits.eventstream.control.EventFrame;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Proves Java listeners, observer, and sweeps no-op when {@code deployments-go-active} is {@code
 * true} (qits-4275).
 */
@QuarkusTest
class GoToggleGatingTest {

  @Inject FakeDeploymentsGoToggle goToggle;
  @Inject FakeDeploymentDriver driver;
  @Inject DeploymentObserver observer;
  @Inject OwedReleaseSweep owedReleaseSweep;
  @Inject DeployService deployService;
  @Inject PdSoftwareReleaseSubscriber releaseSubscriber;
  @Inject PdCertificateSubscriber certificateSubscriber;
  @Inject PdRepositoryRenamedSubscriber renameSubscriber;

  @BeforeEach
  void reset() {
    goToggle.reset();
    driver.reset();
  }

  @AfterEach
  void restore() {
    goToggle.reset();
  }

  @Test
  void activeGoToggleNoOpsObserverSweepsAndSubscribers() throws Exception {
    goToggle.setGoActive(true);

    observer.observeOnce();
    assertTrue(driver.calls().isEmpty(), "observer must not inspect containers when Go is active");

    assertEquals(0, owedReleaseSweep.sweep(), "owed-release sweep must no-op when Go is active");

    deployService.sweepInFlight();
    deployService.sweepHeldSpecReads();
    assertTrue(driver.calls().isEmpty(), "startup sweeps must not call driver when Go is active");

    EventFrame release =
        new EventFrame(
            "00000000-0000-7000-8000-000000000001",
            "SoftwareRelease",
            Instant.now(),
            "{\"repoId\":\"r1\",\"version\":\"2026.1220.100000\",\"packageType\":\"docker\","
                + "\"packageName\":\"qits/qits-sample\"}",
            null,
            null,
            null);
    releaseSubscriber.onFrame(release);
    deployService.awaitIdle();
    assertTrue(driver.calls().isEmpty(), "SoftwareRelease listener must no-op when Go is active");

    EventFrame cert =
        new EventFrame(
            "00000000-0000-7000-8000-000000000002",
            "CertificateIssued",
            Instant.now(),
            "{\"kind\":\"public\",\"serial\":\"s1\",\"names\":[\"*.qits.example\"]}",
            null,
            null,
            null);
    certificateSubscriber.onFrame(cert);
    deployService.awaitIdle();
    assertTrue(driver.calls().isEmpty(), "Certificate listener must no-op when Go is active");

    EventFrame rename =
        new EventFrame(
            "00000000-0000-7000-8000-000000000003",
            "RepositoryRenamed",
            Instant.now(),
            "{\"projectId\":\"p1\",\"repositoryId\":\"r1\",\"oldName\":\"a\",\"newName\":\"b\","
                + "\"renamedAt\":\"2026-12-20T00:00:00Z\"}",
            null,
            null,
            null);
    renameSubscriber.onFrame(rename);
    assertTrue(driver.calls().isEmpty(), "RepositoryRenamed listener must no-op when Go is active");
  }
}
