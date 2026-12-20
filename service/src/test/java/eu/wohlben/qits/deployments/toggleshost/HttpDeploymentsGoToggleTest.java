package eu.wohlben.qits.deployments.toggleshost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Proves {@link HttpDeploymentsGoToggle} caches and fails steady across outages (qits-4275). */
class HttpDeploymentsGoToggleTest {

  private HttpServer server;
  private String baseUrl;
  private final AtomicInteger status = new AtomicInteger(200);
  private final AtomicReference<String> body = new AtomicReference<>("false");
  private final AtomicInteger requests = new AtomicInteger(0);

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/toggles/api/toggle/deployments-go-active/boolean",
        exchange -> {
          requests.incrementAndGet();
          byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(status.get(), bytes.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
          }
        });
    server.start();
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/toggles/api";
  }

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void holdsLastKnownValueOnTransientErrorsAndUnreachableServer() {
    HttpDeploymentsGoToggle toggle =
        DeploymentsGoToggles.at(baseUrl, DeploymentsGoToggles.BEARER, Duration.ZERO);

    body.set("false");
    assertFalse(toggle.goActive());

    body.set("true");
    assertTrue(toggle.goActive());

    // Simulate qits-toggles returning 503 during a redeploy: must hold true (fail-steady).
    status.set(503);
    body.set("{\"error\":\"unavailable\"}");
    assertTrue(toggle.goActive());

    // Simulate qits-toggles completely unreachable: must still hold true.
    server.stop(0);
    server = null;
    assertTrue(toggle.goActive());
  }

  @Test
  void cachesWithinPollInterval() {
    HttpDeploymentsGoToggle toggle =
        DeploymentsGoToggles.at(baseUrl, DeploymentsGoToggles.BEARER, Duration.ofMinutes(1));

    body.set("true");
    assertTrue(toggle.goActive());
    body.set("false");
    assertTrue(toggle.goActive(), "cached value stays until poll interval expires");
    assertEquals(1, requests.get());
  }

  @Test
  void recoversAfterTransientError() {
    HttpDeploymentsGoToggle toggle =
        DeploymentsGoToggles.at(baseUrl, DeploymentsGoToggles.BEARER, Duration.ZERO);

    status.set(500);
    assertFalse(toggle.goActive(), "initial error holds default false");

    status.set(200);
    body.set("true");
    assertTrue(toggle.goActive(), "recovery reads true");

    status.set(502);
    assertTrue(toggle.goActive(), "error after true holds true");

    status.set(200);
    body.set("false");
    assertFalse(toggle.goActive(), "recovery reads false");
  }
}
