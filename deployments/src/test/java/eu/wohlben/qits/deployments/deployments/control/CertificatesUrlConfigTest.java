package eu.wohlben.qits.deployments.deployments.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * qits-3607: qits-certificates serves on one TLS port, and the deployer fetches the public
 * certificate from it by the service host name, never by the retired {@code
 * <env>-qits-certificates:8443}.
 */
class CertificatesUrlConfigTest {

  private static final String KEY = "qits.deployments.certificates.url";

  @Test
  void theDeployerDialsQitsCertificatesByItsHostName() throws Exception {
    Properties file = new Properties();
    try (InputStream in =
        CertificatesUrlConfigTest.class.getResourceAsStream("/META-INF/microprofile-config.properties")) {
      file.load(in);
    }
    assertEquals(
        "${QITS_PLATFORM_DEPLOYMENTS_CERTIFICATES_URL:https://certificates.qits.${QITS_DOMAIN}"
            + "/certificates/api/public-certificate}",
        file.getProperty(KEY));
    for (String profile : new String[] {"", "%dev.", "%test."}) {
      String value = file.getProperty(profile + KEY);
      assertFalse(value.contains("8443"), profile + KEY + " = " + value);
      assertFalse(value.contains("-qits-certificates"), profile + KEY + " = " + value);
    }
  }
}
