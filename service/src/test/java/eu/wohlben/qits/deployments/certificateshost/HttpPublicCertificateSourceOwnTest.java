package eu.wohlben.qits.deployments.certificateshost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import eu.wohlben.qits.deployments.deployments.control.PublicCertificateSource;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The own-set doors on the wire (qits-3417): what {@link HttpPublicCertificateSource#own} and
 * {@link HttpPublicCertificateSource#dropOwn} send, and what they make of each answer, against
 * the JDK's own {@code HttpServer} ({@code HttpArtifactPurgeTest}'s arrangement).
 */
class HttpPublicCertificateSourceOwnTest {

  private static final String PAIR =
      "{\"kind\":\"public\",\"set\":\"qits-public\",\"serial\":\"5c1e0a9f\","
          + "\"names\":[\"public.qits.wohlben.eu\"],\"notBefore\":\"2026-01-01T00:00:00Z\","
          + "\"notAfter\":\"2026-04-01T00:00:00Z\",\"issuer\":\"CN=qits platform CA\","
          + "\"staging\":false,\"certificate\":\"LEAF\",\"chain\":\"LEAF+CA\",\"key\":\"PRIVATE\","
          + "\"temporary\":true}";

  private HttpServer server;
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private volatile int status = 200;
  private volatile String answer = PAIR;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private void handle(HttpExchange exchange) throws IOException {
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    requests.add(
        exchange.getRequestMethod()
            + " "
            + exchange.getRequestURI().getRawPath()
            + " "
            + exchange.getRequestHeaders().getFirst("Authorization")
            + " "
            + exchange.getRequestHeaders().getFirst("Content-Type")
            + " "
            + body);
    if (status == 204) {
      exchange.sendResponseHeaders(204, -1);
      exchange.close();
      return;
    }
    byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  private HttpPublicCertificateSource source() {
    return PublicCertificateSources.at(
        "http://127.0.0.1:"
            + server.getAddress().getPort()
            + "/certificates/api/public-certificate",
        "deployer-token");
  }

  @Test
  void aRegistrationPutsTheNamesOnTheDeployersBearerAndReadsThePair() {
    PublicCertificateSource.Held held =
        source().own("qits-public", List.of("public.qits.wohlben.eu"));

    assertEquals(
        List.of(
            "PUT /certificates/api/own-certificates/qits-public Bearer deployer-token"
                + " application/json {\"names\":[\"public.qits.wohlben.eu\"]}"),
        requests);
    assertEquals("5c1e0a9f", held.serial());
    assertEquals(List.of("public.qits.wohlben.eu"), held.names());
    assertEquals("LEAF+CA", held.chainPem());
    assertEquals("PRIVATE", held.keyPem());
  }

  @Test
  void aRefusedNameIsAFailureThatNamesTheStatus() {
    status = 400;
    answer = "{\"error\":\"name refused: a wildcard\",\"name\":\"*.qits.wohlben.eu\"}";

    PublicCertificateSource.PublicCertificateException refused =
        assertThrows(
            PublicCertificateSource.PublicCertificateException.class,
            () -> source().own("qits-public", List.of("*.qits.wohlben.eu")));
    assertTrue(refused.getMessage().contains("400"), refused.getMessage());
  }

  @Test
  void aForbiddenOrUnavailableRegistrationIsAFailure() {
    for (int answered : new int[] {403, 503}) {
      status = answered;
      answer = "{\"error\":\"no\"}";
      PublicCertificateSource.PublicCertificateException refused =
          assertThrows(
              PublicCertificateSource.PublicCertificateException.class,
              () -> source().own("qits-public", List.of("public.qits.wohlben.eu")));
      assertTrue(refused.getMessage().contains(String.valueOf(answered)), refused.getMessage());
      assertFalse(refused.getMessage().contains("PRIVATE"), refused.getMessage());
    }
  }

  @Test
  void aDropDeletesTheSetAndTakes204() {
    status = 204;

    source().dropOwn("qits-public");

    assertEquals(
        List.of("DELETE /certificates/api/own-certificates/qits-public Bearer deployer-token null "),
        requests);
  }

  @Test
  void aDropThatIsRefusedIsAFailure() {
    status = 503;
    answer = "{\"error\":\"unavailable\"}";

    PublicCertificateSource.PublicCertificateException refused =
        assertThrows(
            PublicCertificateSource.PublicCertificateException.class,
            () -> source().dropOwn("qits-public"));
    assertTrue(refused.getMessage().contains("503"), refused.getMessage());
  }
}
