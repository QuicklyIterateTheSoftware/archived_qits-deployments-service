package eu.wohlben.qits.deployments.pghost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.deployments.deployments.control.DeployExecutionLock;
import io.agroal.api.AgroalDataSource;
import io.quarkus.agroal.DataSource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Proves {@link PgDeployExecutionLock} acquires advisory lock 8172191253650796652 (qits-4275). */
@QuarkusTest
class PgDeployExecutionLockTest {

  @Inject DeployExecutionLock lock;

  @Inject
  @DataSource("platformdeployments")
  AgroalDataSource dataSource;

  @Test
  void acquiresSharedAdvisoryLockAndSupportsReentrancy() throws Exception {
    AtomicInteger innerRuns = new AtomicInteger();

    lock.runLocked(
        () -> {
          // A separate session cannot acquire the same key while held.
          try (Connection other = dataSource.getConnection();
              PreparedStatement ps = other.prepareStatement("select pg_try_advisory_lock(?)")) {
            ps.setLong(1, DeployExecutionLock.LOCK_KEY);
            try (ResultSet rs = ps.executeQuery()) {
              assertTrue(rs.next());
              assertFalse(rs.getBoolean(1), "lock key must be held exclusively");
            }
          } catch (Exception e) {
            throw new RuntimeException(e);
          }

          // Re-entrant call on the same thread succeeds without deadlocking.
          lock.runLocked(innerRuns::incrementAndGet);
        });

    assertEquals(1, innerRuns.get());

    // After release, another session can acquire and release the key cleanly.
    try (Connection other = dataSource.getConnection()) {
      try (PreparedStatement ps = other.prepareStatement("select pg_try_advisory_lock(?)")) {
        ps.setLong(1, DeployExecutionLock.LOCK_KEY);
        try (ResultSet rs = ps.executeQuery()) {
          assertTrue(rs.next());
          assertTrue(rs.getBoolean(1), "lock key must be free after runLocked returns");
        }
      }
      try (PreparedStatement ps = other.prepareStatement("select pg_advisory_unlock(?)")) {
        ps.setLong(1, DeployExecutionLock.LOCK_KEY);
        ps.execute();
      }
    }
  }

  @Test
  void serializesConcurrentCallers() throws Exception {
    CountDownLatch holderEntered = new CountDownLatch(1);
    CountDownLatch releaseHolder = new CountDownLatch(1);
    CountDownLatch waiterEntered = new CountDownLatch(1);

    Thread holder =
        new Thread(
            () ->
                lock.runLocked(
                    () -> {
                      holderEntered.countDown();
                      try {
                        releaseHolder.await(5, TimeUnit.SECONDS);
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                    }));
    holder.start();
    assertTrue(holderEntered.await(5, TimeUnit.SECONDS));

    Thread waiter = new Thread(() -> lock.runLocked(waiterEntered::countDown));
    waiter.start();

    assertFalse(
        waiterEntered.await(300, TimeUnit.MILLISECONDS),
        "second caller must wait while advisory lock is held");

    releaseHolder.countDown();
    assertTrue(waiterEntered.await(5, TimeUnit.SECONDS), "second caller proceeds after release");
    holder.join(5000);
    waiter.join(5000);
  }
}
