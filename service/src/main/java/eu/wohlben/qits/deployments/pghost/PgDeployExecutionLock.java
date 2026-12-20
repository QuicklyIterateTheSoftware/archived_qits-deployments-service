package eu.wohlben.qits.deployments.pghost;

import eu.wohlben.qits.deployments.deployments.control.DeployExecutionLock;
import io.agroal.api.AgroalDataSource;
import io.quarkus.agroal.DataSource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import org.jboss.logging.Logger;

/**
 * Production {@link DeployExecutionLock} backed by a session-level PostgreSQL advisory lock ({@code
 * pg_try_advisory_lock} / {@code pg_advisory_unlock}) on the shared {@code platformdeployments}
 * datasource (epic qits-4273, feature qits-4275).
 *
 * <p>Uses a polling {@code pg_try_advisory_lock} loop rather than a blocking {@code
 * pg_advisory_lock} so waiting for the sibling service's deploy never trips pgjdbc's {@code
 * socketTimeout=120}. Re-entrant on the same thread via a {@link ThreadLocal} depth counter.
 */
@ApplicationScoped
public class PgDeployExecutionLock implements DeployExecutionLock {

  private static final Logger LOG = Logger.getLogger(PgDeployExecutionLock.class);

  private static final long RETRY_SLEEP_MS = 200L;
  private static final Duration ACQUIRE_ERROR_BUDGET = Duration.ofSeconds(15);

  private final ThreadLocal<Integer> holdDepth = ThreadLocal.withInitial(() -> 0);

  @Inject
  @DataSource("platformdeployments")
  AgroalDataSource dataSource;

  @Override
  public void runLocked(Runnable action) {
    int depth = holdDepth.get();
    if (depth > 0) {
      holdDepth.set(depth + 1);
      try {
        action.run();
      } finally {
        holdDepth.set(depth);
      }
      return;
    }

    Connection conn = acquireConnectionWithLock();
    holdDepth.set(1);
    try {
      action.run();
    } finally {
      holdDepth.remove();
      release(conn);
    }
  }

  private Connection acquireConnectionWithLock() {
    long errorDeadline = 0L;
    while (true) {
      Connection conn = null;
      boolean acquired = false;
      try {
        conn = dataSource.getConnection();
        errorDeadline = 0L;
        while (true) {
          if (tryLock(conn)) {
            acquired = true;
            return conn;
          }
          if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("Interrupted while waiting for deploy execution lock");
          }
          sleepQuietly(RETRY_SLEEP_MS);
        }
      } catch (SQLException e) {
        closeQuietly(conn);
        long now = System.nanoTime();
        if (errorDeadline == 0L) {
          errorDeadline = now + ACQUIRE_ERROR_BUDGET.toNanos();
        }
        if (now >= errorDeadline) {
          throw new IllegalStateException(
              "Could not acquire PostgreSQL deploy execution lock " + LOCK_KEY, e);
        }
        LOG.debugf(
            "Transient database error acquiring deploy execution lock %d; retrying: %s",
            LOCK_KEY, e.getMessage());
        sleepQuietly(RETRY_SLEEP_MS);
      } catch (RuntimeException e) {
        if (!acquired) {
          closeQuietly(conn);
        }
        throw e;
      }
    }
  }

  private static boolean tryLock(Connection conn) throws SQLException {
    try (PreparedStatement ps = conn.prepareStatement("select pg_try_advisory_lock(?)")) {
      ps.setLong(1, LOCK_KEY);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() && rs.getBoolean(1);
      }
    }
  }

  private static void release(Connection conn) {
    try (PreparedStatement ps = conn.prepareStatement("select pg_advisory_unlock(?)")) {
      ps.setLong(1, LOCK_KEY);
      ps.execute();
    } catch (SQLException e) {
      // A postgres self-cutover kills connections; closing the socket already released any
      // session-level advisory lock on the old server.
      LOG.debugf(
          "Could not explicitly unlock deploy execution lock %d (connection may have reset): %s",
          LOCK_KEY, e.getMessage());
    } finally {
      closeQuietly(conn);
    }
  }

  private static void closeQuietly(Connection conn) {
    if (conn == null) {
      return;
    }
    try {
      conn.close();
    } catch (SQLException ignored) {
      // Best-effort cleanup.
    }
  }

  private static void sleepQuietly(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for deploy execution lock", e);
    }
  }
}
