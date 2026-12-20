package eu.wohlben.qits.deployments.toggleshost;

import eu.wohlben.qits.http.QitsHttpClients;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import java.util.Optional;

/** {@link HttpDeploymentsGoToggle} outside CDI, at one address — for the pact and its test. */
public final class DeploymentsGoToggles {

  public static final String BEARER = "test-deployments-machine-token";

  private DeploymentsGoToggles() {}

  /** @param url the toggles API base, {@code …/toggles/api} */
  public static HttpDeploymentsGoToggle at(String url) {
    return at(url, BEARER, Duration.ZERO);
  }

  /** @param bearer the token presented, without its {@code Bearer } prefix */
  public static HttpDeploymentsGoToggle at(String url, String bearer, Duration pollInterval) {
    HttpDeploymentsGoToggle client = new HttpDeploymentsGoToggle();
    client.enabled = true;
    client.url = url;
    client.timeoutSeconds = 5;
    client.pollInterval = pollInterval;
    client.clients = QitsHttpClients.of(OpenTelemetry.noop(), null);
    client.bearer = () -> Optional.ofNullable(bearer);
    return client;
  }
}
