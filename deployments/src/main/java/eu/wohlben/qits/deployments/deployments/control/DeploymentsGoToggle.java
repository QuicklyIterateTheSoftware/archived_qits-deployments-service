package eu.wohlben.qits.deployments.deployments.control;

/**
 * Seam for reading the {@value #SLUG} cutover toggle (epic qits-4273, feature qits-4275).
 *
 * <p>When {@link #goActive()} is {@code false}, {@code qits-deployments-service} (Java) owns
 * deploys, sweeps, observation, and event handling. When {@code true}, {@code
 * qits-deployments-goservice} owns them and Java no-ops its event listeners, observer, sweeps, and
 * background rollouts.
 *
 * <p>Implementations MUST be fail-steady: because this service deploys {@code qits-toggles} itself,
 * a transient outage or restart of {@code qits-toggles} must hold the last-known value rather than
 * flipping ownership.
 */
public interface DeploymentsGoToggle {

  /** The toggle slug declared in {@code qits-toggles-service}. */
  String SLUG = "deployments-go-active";

  /** {@code true} when {@code qits-deployments-goservice} owns deployment execution. */
  boolean goActive();
}
