package eu.wohlben.qits.deployments.toggleshost;

import eu.wohlben.qits.deployments.deployments.control.DeploymentsGoToggle;
import eu.wohlben.qits.deployments.githost.GitHostBearer;
import eu.wohlben.qits.http.QitsHttpClients;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Fail-steady HTTP client for {@code GET /toggles/api/toggle/deployments-go-active/boolean} (epic
 * qits-4273, feature qits-4275).
 *
 * <p>Caches the last-known boolean for {@code qits.deployments.toggles.poll-interval} (5s default)
 * and holds that value across any network, timeout, bearer, or HTTP error so deploying or
 * restarting {@code qits-toggles} itself never flips deployer ownership.
 *
 * <p>The pact row is {@code Contracts.TOGGLES}. Only {@link #goActive()} is public, matching {@code
 * ClientCallGuardTest}.
 */
@ApplicationScoped
public class HttpDeploymentsGoToggle implements DeploymentsGoToggle {

  private static final Logger LOG = Logger.getLogger(HttpDeploymentsGoToggle.class);

  static final String PATH = "/toggle/" + SLUG + "/boolean";

  @ConfigProperty(name = "qits.deployments.toggles.enabled")
  boolean enabled;

  @ConfigProperty(name = "qits.deployments.toggles.url")
  String url;

  @ConfigProperty(name = "qits.deployments.toggles.timeout-seconds")
  long timeoutSeconds;

  @ConfigProperty(name = "qits.deployments.toggles.poll-interval")
  Duration pollInterval;

  @Inject QitsHttpClients clients;

  @Inject GitHostBearer bearer;

  private final AtomicBoolean lastKnown = new AtomicBoolean(false);
  private final AtomicBoolean initialized = new AtomicBoolean(false);
  private final AtomicLong lastCheckedNanos = new AtomicLong(0L);
  private final AtomicBoolean lastFailed = new AtomicBoolean(false);

  private volatile HttpClient client;

  private HttpClient client() {
    HttpClient existing = client;
    if (existing == null) {
      synchronized (this) {
        existing = client;
        if (existing == null) {
          existing =
              clients.wrap(
                  HttpClient.newBuilder()
                      .version(HttpClient.Version.HTTP_1_1)
                      .connectTimeout(Duration.ofSeconds(Math.max(1, timeoutSeconds)))
                      .build());
          client = existing;
        }
      }
    }
    return existing;
  }

  @Override
  public boolean goActive() {
    if (!enabled) {
      return false;
    }
    long now = System.nanoTime();
    long intervalNanos = pollInterval == null ? 0L : Math.max(0L, pollInterval.toNanos());
    if (initialized.get() && intervalNanos > 0L && (now - lastCheckedNanos.get()) < intervalNanos) {
      return lastKnown.get();
    }
    synchronized (this) {
      now = System.nanoTime();
      if (initialized.get()
          && intervalNanos > 0L
          && (now - lastCheckedNanos.get()) < intervalNanos) {
        return lastKnown.get();
      }
      refresh();
      lastCheckedNanos.set(System.nanoTime());
      initialized.set(true);
      return lastKnown.get();
    }
  }

  private void refresh() {
    if (url == null || url.isBlank()) {
      warnOnce("no address is configured for qits-toggles");
      return;
    }
    String token = bearer == null ? null : bearer.token().filter(v -> !v.isBlank()).orElse(null);
    if (token == null) {
      warnOnce("no machine bearer from the `qits` oidc client to evaluate " + SLUG);
      return;
    }
    String target = url.strip().replaceAll("/+$", "") + PATH;
    try {
      HttpResponse<String> response =
          client()
              .send(
                  HttpRequest.newBuilder(URI.create(target))
                      .timeout(Duration.ofSeconds(Math.max(1, timeoutSeconds)))
                      .header("Authorization", "Bearer " + token)
                      .header("Accept", "application/json")
                      .GET()
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      int status = response.statusCode();
      if (status != 200) {
        warnOnce("qits-toggles answered " + status + " to GET " + target);
        return;
      }
      String body = response.body() == null ? "" : response.body().strip();
      Boolean parsed;
      if ("true".equals(body)) {
        parsed = Boolean.TRUE;
      } else if ("false".equals(body)) {
        parsed = Boolean.FALSE;
      } else {
        warnOnce("qits-toggles answered unexpected boolean body '" + body + "' for " + SLUG);
        return;
      }
      boolean previous = lastKnown.getAndSet(parsed);
      boolean recovered = lastFailed.getAndSet(false);
      if (previous != parsed) {
        LOG.infof("Toggle %s changed: %s -> %s", SLUG, previous, parsed);
      } else if (recovered) {
        LOG.infof("Toggle %s reachable again; holding %s", SLUG, parsed);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      warnOnce("interrupted while calling GET " + target + ": " + e.getMessage());
    } catch (Exception e) {
      warnOnce("could not GET " + target + ": " + e.getMessage());
    }
  }

  private void warnOnce(String detail) {
    if (lastFailed.compareAndSet(false, true)) {
      LOG.warnf(
          "Could not read toggle %s (%s); holding last-known value %s",
          SLUG, detail, lastKnown.get());
    }
  }
}
