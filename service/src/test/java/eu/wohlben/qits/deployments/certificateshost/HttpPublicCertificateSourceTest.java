package eu.wohlben.qits.deployments.certificateshost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import eu.wohlben.qits.deployments.deployments.control.PublicCertificateSource;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A1's body, as qits-certificates' golden master shapes it (qits-3257). */
class HttpPublicCertificateSourceTest {

  @Test
  void theBodyReadsIntoAHeldCertificate() {
    PublicCertificateSource.Held held =
        HttpPublicCertificateSource.parse(
            "{\"kind\":\"public\",\"serial\":\"623f14e6\",\"names\":[\"wohlben.eu\",\"*.wohlben.eu\"],"
                + "\"notBefore\":\"2026-01-01T00:00:00Z\",\"notAfter\":\"2026-04-01T00:00:00Z\","
                + "\"issuer\":\"CN=R11\",\"staging\":false,\"certificate\":\"LEAF\","
                + "\"chain\":\"LEAF+INTERMEDIATE\",\"key\":\"PRIVATE\"}");
    assertEquals("623f14e6", held.serial());
    assertEquals(List.of("wohlben.eu", "*.wohlben.eu"), held.names());
    assertEquals("LEAF+INTERMEDIATE", held.chainPem());
    assertEquals("PRIVATE", held.keyPem());
    assertFalse(held.toString().contains("PRIVATE"), "the key never reaches a log line");
  }

  @Test
  void anUnreadableBodyNeverQuotesItself() {
    PublicCertificateSource.PublicCertificateException refused =
        assertThrows(
            PublicCertificateSource.PublicCertificateException.class,
            () -> HttpPublicCertificateSource.parse("{\"key\":\"PRIVATE\""));
    assertFalse(refused.getMessage().contains("PRIVATE"), refused.getMessage());
  }

  @Test
  void theOwnSetDoorSitsBesideThePublicCertificate() {
    // qits-3417: the same host, port and prefix as the configured A1 address.
    assertEquals(
        "https://certificates.qits.wohlben.eu/certificates/api/own-certificates/qits-public",
        PublicCertificateSources.at(
                "https://certificates.qits.wohlben.eu/certificates/api/public-certificate", "t")
            .ownCertificateUrl("qits-public"));
    assertEquals(
        "http://127.0.0.1:4711/certificates/api/own-certificates/qits-public",
        PublicCertificateSources.at("http://127.0.0.1:4711/certificates/api/public-certificate", "t")
            .ownCertificateUrl("qits-public"));
  }

  @Test
  void anApplicationThatIsNoNameIsNeverPutIntoThePath() {
    HttpPublicCertificateSource source =
        PublicCertificateSources.at(
            "https://certificates.qits.wohlben.eu/certificates/api/public-certificate", "t");
    assertThrows(
        PublicCertificateSource.PublicCertificateException.class,
        () -> source.ownCertificateUrl("../anchors"));
    assertThrows(
        PublicCertificateSource.PublicCertificateException.class, () -> source.ownCertificateUrl(null));
  }
}
