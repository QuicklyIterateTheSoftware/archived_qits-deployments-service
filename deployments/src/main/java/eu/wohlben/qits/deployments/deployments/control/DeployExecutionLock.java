package eu.wohlben.qits.deployments.deployments.control;

/**
 * Cross-process PostgreSQL advisory lock shared between {@code qits-deployments-service} (Java) and
 * {@code qits-deployments-goservice} (Go) on {@code qits_deployments} (epic qits-4273, feature
 * qits-4275).
 *
 * <p>Serializes deploy execution, observation, startup sweeps, owed-release sweeps, hold-issue
 * sweeps, and public-name rollouts across both processes so an in-flight deploy finishes cleanly
 * before the other service can act during a {@code deployments-go-active} toggle flip.
 */
public interface DeployExecutionLock {

  /**
   * 64-bit PostgreSQL advisory lock key ({@code "qitsdepl"} in big-endian ASCII), shared verbatim
   * with {@code qits-deployments-goservice}.
   */
  long LOCK_KEY = 8172191253650796652L;

  /**
   * Runs {@code action} while holding {@link #LOCK_KEY}. Re-entrant on the same thread so nested
   * worker calls do not borrow a second connection or deadlock.
   */
  void runLocked(Runnable action);
}
