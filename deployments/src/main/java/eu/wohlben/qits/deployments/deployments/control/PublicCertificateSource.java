package eu.wohlben.qits.deployments.deployments.control;

import java.util.List;

/**
 * qits-certificates' public certificate WITH its key (qits-3258, contract A1): {@code GET
 * https://certificates.qits.<domain>/certificates/api/public-certificate} (qits-certificates' one
 * TLS port, by its host name; qits-3607) with this component's
 * own {@code qits:system} bearer. The one implementation is {@code HttpPublicCertificateSource};
 * the suite's is {@code FakePublicCertificateSource}.
 */
public interface PublicCertificateSource {

  /**
   * The certificate qits-certificates holds now.
   *
   * @throws PublicCertificateException when it cannot be fetched: no bearer, no answer, a 503 (none
   *     held yet), or any other refusal. The message never carries the key.
   */
  Held fetch();

  /**
   * Registers {@code application}'s own name set (qits-3417): {@code PUT
   * …/certificates/api/own-certificates/{application}} with {@code {"names":[…]}}, the same bearer.
   * Idempotent: a set already registered with the same names is answered as it stands. The answer
   * is the set's current pair — the temporary platform-CA one until Let's Encrypt has issued.
   *
   * @param application the deployed application name, as the certificate principal reads it
   * @param names the exact host names the service serves
   * @throws PublicCertificateException on any refusal (400 for a refused name, 403, 503) or no
   *     answer. The message never carries the key.
   */
  Held own(String application, List<String> names);

  /**
   * Drops {@code application}'s own name set (qits-3417): {@code DELETE
   * …/certificates/api/own-certificates/{application}}. 204 also when there is none.
   *
   * @throws PublicCertificateException on any other answer, or none
   */
  void dropOwn(String application);

  /**
   * One certificate.
   *
   * @param serial the canonical serial: lower-case hex, no leading zero digits
   * @param names the names it covers, wildcards included
   * @param chainPem the leaf and its intermediates
   * @param keyPem the private key, PKCS#8 PEM
   */
  record Held(String serial, List<String> names, String chainPem, String keyPem) {

    public Held {
      names = names == null ? List.of() : List.copyOf(names);
    }

    /** Never the key. */
    @Override
    public String toString() {
      return "Held[serial=" + serial + ", names=" + names + "]";
    }
  }

  /** Why a fetch failed. */
  class PublicCertificateException extends RuntimeException {
    public PublicCertificateException(String message) {
      super(message);
    }

    public PublicCertificateException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
