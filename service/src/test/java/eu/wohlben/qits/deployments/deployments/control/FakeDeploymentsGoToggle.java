package eu.wohlben.qits.deployments.deployments.control;

import io.quarkus.test.Mock;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Test double for {@link DeploymentsGoToggle} (qits-4275): defaults to {@code false} (Java active)
 * so existing suites behave unchanged while cutover tests can flip it to {@code true}.
 */
@Mock
@ApplicationScoped
public class FakeDeploymentsGoToggle implements DeploymentsGoToggle {

  private final AtomicBoolean active = new AtomicBoolean(false);

  public void reset() {
    active.set(false);
  }

  public void setGoActive(boolean value) {
    active.set(value);
  }

  @Override
  public boolean goActive() {
    return active.get();
  }
}
