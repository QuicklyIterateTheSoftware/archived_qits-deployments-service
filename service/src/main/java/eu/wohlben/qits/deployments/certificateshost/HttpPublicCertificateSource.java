package eu.wohlben.qits.deployments.certificateshost;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.wohlben.qits.deployments.deployments.control.PublicCertificateSource;
import eu.wohlben.qits.deployments.githost.GitHostBearer;
import eu.wohlben.qits.http.QitsHttpClients;
import eu.wohlben.qits.trust.PlatformTrust;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * qits-certificates' public certificate with its key (qits-3258, contract A1), over the JDK {@link
 * HttpClient}: {@code GET qits.deployments.certificates.url} — and, for a {@code tls: own}
 * service (qits-3417), {@code PUT} and {@code DELETE} of {@code
 * /certificates/api/own-certificates/{application}} on the same host — with this component's own {@code qits}
 * client bearer ({@link GitHostBearer}, a {@code qits:system} JWT whose principal is {@code
 * application:qits-deployments}). qits-certificates' TLS port serves the public certificate once
 * one exists and a platform-CA one for the same host name until then (qits-3607), so its server
 * certificate is checked against the public CAs and the platform anchors ({@link
 * PlatformTrust#trustManager()}), with the host name.
 *
 * <p>Nothing here logs or puts the key into an exception message.
 */
@ApplicationScoped
public class HttpPublicCertificateSource implements PublicCertificateSource {

  static final int DETAIL_MAX_CHARS = 200;

  private static final ObjectMapper JSON = new ObjectMapper();

  /** The last path segment of the configured public-certificate address. */
  static final String PUBLIC_CERTIFICATE_SEGMENT = "public-certificate";

  /** The own-set door's collection (qits-3417), beside it. */
  static final String OWN_CERTIFICATES_SEGMENT = "own-certificates/";

  @ConfigProperty(name = "qits.deployments.certificates.url")
  String url;

  @ConfigProperty(name = "qits.deployments.certificates.timeout-seconds")
  long timeoutSeconds;

  @Inject QitsHttpClients clients;

  @Inject GitHostBearer bearer;

  @Inject PlatformTrust trust;

  private volatile HttpClient client;

  private HttpClient client() {
    HttpClient existing = client;
    if (existing == null) {
      synchronized (this) {
        existing = client;
        if (existing == null) {
          HttpClient.Builder builder =
              HttpClient.newBuilder()
                  .version(HttpClient.Version.HTTP_1_1)
                  .connectTimeout(Duration.ofSeconds(timeoutSeconds));
          // No trust outside CDI: the pact's mock server speaks plain HTTP.
          if (trust != null) {
            builder.sslContext(publicOrPlatform());
          }
          existing = clients.wrap(builder.build());
          client = existing;
        }
      }
    }
    return existing;
  }

  private SSLContext publicOrPlatform() {
    try {
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(null, new TrustManager[] {trust.trustManager()}, null);
      return context;
    } catch (Exception e) {
      throw new PublicCertificateException("no TLS context for qits-certificates: " + e, e);
    }
  }

  @Override
  public Held fetch() {
    String target = publicCertificateUrl();
    HttpResponse<String> response =
        send(HttpRequest.newBuilder(URI.create(target)).GET(), "GET", target);
    if (response.statusCode() != 200) {
      throw refused(response, "GET", target);
    }
    return parse(response.body());
  }

  @Override
  public Held own(String application, List<String> names) {
    String target = ownCertificateUrl(application);
    String body;
    try {
      body = JSON.writeValueAsString(Map.of("names", names == null ? List.of() : names));
    } catch (Exception e) {
      throw new PublicCertificateException("could not write the names for " + application, e);
    }
    HttpResponse<String> response =
        send(
            HttpRequest.newBuilder(URI.create(target))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body)),
            "PUT",
            target);
    if (response.statusCode() != 200) {
      throw refused(response, "PUT", target);
    }
    return parse(response.body());
  }

  @Override
  public void dropOwn(String application) {
    String target = ownCertificateUrl(application);
    HttpResponse<String> response =
        send(HttpRequest.newBuilder(URI.create(target)).DELETE(), "DELETE", target);
    if (response.statusCode() != 204 && response.statusCode() != 200) {
      throw refused(response, "DELETE", target);
    }
  }

  private String publicCertificateUrl() {
    if (url == null || url.isBlank()) {
      throw new PublicCertificateException("no address is configured for qits-certificates");
    }
    return url.strip();
  }

  /**
   * The own-set door (qits-3417), derived from the configured public-certificate address: the same
   * scheme, host and port, path {@code /certificates/api/own-certificates/{application}}. The
   * configured path's {@code public-certificate} segment is replaced, so a prefix in front of it
   * is kept. Package-private for the test.
   */
  String ownCertificateUrl(String application) {
    if (application == null || !application.matches("[a-z0-9][a-z0-9-]{0,62}")) {
      throw new PublicCertificateException("not an application name: " + application);
    }
    URI configured = URI.create(publicCertificateUrl());
    String path = configured.getPath() == null ? "" : configured.getPath();
    int at = path.lastIndexOf(PUBLIC_CERTIFICATE_SEGMENT);
    String base = at >= 0 ? path.substring(0, at) : "/certificates/api/";
    return configured.getScheme()
        + "://"
        + configured.getRawAuthority()
        + base
        + OWN_CERTIFICATES_SEGMENT
        + application;
  }

  /** One request with the bearer, the timeout and the JSON accept header. */
  private HttpResponse<String> send(HttpRequest.Builder request, String method, String target) {
    String token =
        bearer
            .token()
            .filter(value -> !value.isBlank())
            .orElseThrow(
                () ->
                    new PublicCertificateException(
                        "no machine bearer from the `qits` oidc client to "
                            + method
                            + " "
                            + target
                            + " with"));
    try {
      return client()
          .send(
              request
                  .timeout(Duration.ofSeconds(timeoutSeconds))
                  .header("Authorization", "Bearer " + token)
                  .header("Accept", "application/json")
                  .build(),
              HttpResponse.BodyHandlers.ofString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new PublicCertificateException("interrupted while calling " + method + " " + target, e);
    } catch (Exception e) {
      throw new PublicCertificateException("could not " + method + " " + target + ": " + e, e);
    }
  }

  private static PublicCertificateException refused(
      HttpResponse<String> response, String method, String target) {
    // An error body never carries the key; it is cut short all the same.
    return new PublicCertificateException(
        "qits-certificates answered "
            + response.statusCode()
            + " to "
            + method
            + " "
            + target
            + detailOf(response.body()));
  }

  /** A1's body as a {@link Held}. Package-private for the test. */
  static Held parse(String body) {
    JsonNode node;
    try {
      node = JSON.readTree(body == null ? "" : body);
    } catch (Exception e) {
      // Not the body: it may hold the key.
      throw new PublicCertificateException("qits-certificates answered no JSON");
    }
    if (node == null || !node.isObject()) {
      throw new PublicCertificateException("qits-certificates answered no JSON object");
    }
    List<String> names = new ArrayList<>();
    node.path("names").forEach(name -> names.add(name.asText()));
    String chain = text(node, "chain");
    return new Held(
        text(node, "serial"), names, chain == null ? text(node, "certificate") : chain, text(node, "key"));
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    return value == null || value.isNull() ? null : value.asText();
  }

  private static String detailOf(String body) {
    if (body == null || body.isBlank()) {
      return "";
    }
    String stripped = body.strip();
    return ": "
        + (stripped.length() > DETAIL_MAX_CHARS
            ? stripped.substring(0, DETAIL_MAX_CHARS) + "…"
            : stripped);
  }
}
