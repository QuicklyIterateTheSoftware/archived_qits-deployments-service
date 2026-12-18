package eu.wohlben.qits.deployments.deployments.control;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * The public certificate a {@code tls} service is handed at each deployment (qits-3258, task G2.1),
 * and the names it serves.
 *
 * <ul>
 *   <li>{@code tls: wildcard} is handed the shared certificate, {@code tls: own} (qits-3417) one for
 *       its own served names alone: {@link #forDeploy} registers those names with qits-certificates
 *       ({@link PublicCertificateSource#own}, idempotent) and hands the pair it answers. A service
 *       that leaves {@code tls: own} has its set dropped ({@link #afterDeploy}, {@link #release}).
 *   <li>{@link #fetch} fetches the certificate from qits-certificates ({@link
 *       PublicCertificateSource}) and returns it, or why it could not. What a deployment does
 *       without one is {@code DeployService}'s decision (qits-3261).
 *   <li>{@link #servedHosts} composes the full names from the same {@code host:} labels the host rule
 *       reads: {@code <host>.<project>.<domain>}, and {@code <project>.<domain>} for {@code host:
 *       landing}. For a project other than {@code qits} the environment form {@code
 *       <host>.<env>.<project>.<domain>} is listed too: this component does not know whether that
 *       project has environments, and a name too many only means one reload too many.
 * </ul>
 */
@ApplicationScoped
public class PublicCertificates {

  private static final Logger LOG = Logger.getLogger(PublicCertificates.class);

  /** The project every platform service belongs to, and the answer when none is recorded. */
  static final String PLATFORM_PROJECT = "qits";

  /** The reserved host label that means the project's own door. */
  static final String LANDING = "landing";

  @Inject PublicCertificateSource source;

  @Inject ProjectSlugs projectSlugs;

  @Inject DeploymentDriver driver;

  /**
   * The application that serves the certificate (qits-3261, qits-3708) — {@code
   * qits-certificates-goservice} shipped. Its own deployment never needs a fetch from itself: see
   * {@link #forDeploy}.
   */
  @ConfigProperty(
      name = "qits.deployments.certificates.application",
      defaultValue = "qits-certificates-goservice")
  String certificatesApplication = "qits-certificates-goservice";

  @ConfigProperty(name = "qits.deployments.platform-domain")
  Optional<String> platformDomain;

  /**
   * Applications whose own set a {@link #release} could not drop (qits-3417): the next successful
   * deployment of each tries again. Memory only — a restart forgets it, and a leftover set costs
   * qits-certificates renewals but grants nothing.
   */
  private final Set<String> owedDrops = ConcurrentHashMap.newKeySet();

  /** The configured name of the application that serves the certificate. */
  public String certificatesApplication() {
    return certificatesApplication == null ? null : certificatesApplication.strip();
  }

  /**
   * One fetch: the certificate, or why there is none. Exactly one of the two is set.
   *
   * @param held the whole certificate qits-certificates answered
   * @param failure why it could not be fetched; never carries the key
   */
  public record Fetched(PublicCertificateSource.Held held, String failure) {

    /** The certificate as a resource binding, or null without one. */
    public DeploymentDriver.ResourceBinding binding() {
      return held == null
          ? null
          : DeploymentDriver.ResourceBinding.certificate(held.chainPem(), held.keyPem(), held.serial());
    }
  }

  /** The certificate qits-certificates holds now, or why not, with one WARN. Never throws. */
  public Fetched fetch(String forApplication) {
    try {
      PublicCertificateSource.Held held = source.fetch();
      if (held == null
          || blank(held.serial())
          || blank(held.chainPem())
          || blank(held.keyPem())) {
        LOG.warnf("qits-certificates answered no whole certificate for %s", forApplication);
        return new Fetched(null, "qits-certificates answered no whole certificate");
      }
      return new Fetched(held, null);
    } catch (RuntimeException e) {
      LOG.warnf("Could not fetch the public certificate for %s: %s", forApplication, e.getMessage());
      return new Fetched(null, String.valueOf(e.getMessage()));
    }
  }

  /**
   * {@code application}'s own name set registered (qits-3417), and its current pair, or why not,
   * with one WARN. Never throws.
   */
  public Fetched registerOwn(String application, List<String> names) {
    try {
      PublicCertificateSource.Held held = source.own(application, names);
      if (held == null
          || blank(held.serial())
          || blank(held.chainPem())
          || blank(held.keyPem())) {
        LOG.warnf("qits-certificates answered no whole own certificate for %s", application);
        return new Fetched(null, "qits-certificates answered no whole certificate");
      }
      // Registered again: whatever drop was owed is moot, the set is wanted.
      owedDrops.remove(application);
      return new Fetched(held, null);
    } catch (RuntimeException e) {
      LOG.warnf(
          "Could not register the own certificate set of %s %s: %s",
          application, names, e.getMessage());
      return new Fetched(null, String.valueOf(e.getMessage()));
    }
  }

  /**
   * What one deployment hands a {@code tls} service: a certificate binding, none, or a
   * refusal. At most one of the two is set; both null hands no certificate.
   */
  public record Choice(DeploymentDriver.ResourceBinding binding, String failure) {

    static final Choice NONE = new Choice(null, null);
  }

  /**
   * The certificate a deployment of {@code application}, served as {@code service}, hands
   * (qits-3261). There is no volume to fall back on any more:
   *
   * <ol>
   *   <li>qits-certificates answers: its certificate.
   *   <li>It does not, and this IS qits-certificates: the certificate its live service holds,
   *       whose swarm secrets exist because the service uses them, else none. A broken or stopped
   *       qits-certificates can always be deployed again.
   *   <li>It does not, and no live service holds a certificate yet: none, with a WARN. That is a
   *       cold boot, where services deploy before qits-certificates holds one. Each such service
   *       is labelled {@code tls=wildcard} with no serial, so {@code CertificateRollout} redeploys
   *       it with the first certificate issued.
   *   <li>Otherwise the deployment fails with the reason, and the live service keeps running.
   * </ol>
   */
  public Choice forDeploy(String application, String service) {
    return forDeploy(application, service, AccessShape.Tls.WILDCARD, List.of());
  }

  /**
   * As {@link #forDeploy(String, String)} for {@code tls: wildcard}. For {@code tls: own}
   * (qits-3417) the deployment registers {@code names} — the hosts it states as {@code
   * QITS_SERVED_HOSTS} — and hands the pair qits-certificates answers. No case goes on without one:
   * not qits-certificates (the parser refuses {@code tls: own} for it), not a cold boot (the PUT
   * answers a temporary platform-CA pair before Let's Encrypt has issued), so a refused or failed
   * registration fails the deployment and the running service keeps what it holds.
   */
  public Choice forDeploy(
      String application, String service, AccessShape.Tls tls, List<String> names) {
    if (tls == AccessShape.Tls.OWN) {
      return forOwnDeploy(application, names);
    }
    Fetched fetched = fetch(application);
    if (fetched.held() != null) {
      return new Choice(fetched.binding(), null);
    }
    Optional<List<DeploymentDriver.LabelledService>> live = live();
    if (isCertificatesApplication(application)) {
      return keepHeld(application, service, live, fetched.failure());
    }
    if (live.isPresent() && live.get().stream().noneMatch(PublicCertificates::holdsCertificate)) {
      LOG.warnf(
          "%s is deployed without a certificate: no service holds one yet, and qits-certificates"
              + " answered: %s. It is redeployed with the first certificate issued",
          application, fetched.failure());
      return Choice.NONE;
    }
    return new Choice(
        null,
        "[certificate unavailable: "
            + application
            + " declares `tls: wildcard` and qits-certificates gave no certificate ("
            + fetched.failure()
            + "); nothing was changed, the running service keeps its certificate]");
  }

  private Choice forOwnDeploy(String application, List<String> names) {
    if (isCertificatesApplication(application)) {
      return new Choice(
          null,
          "[certificate unavailable: "
              + application
              + " declares `tls: own`, and qits-certificates must stay on `tls: wildcard` (the cold"
              + " boot); nothing was changed]");
    }
    if (names == null || names.isEmpty()) {
      return new Choice(
          null,
          "[certificate unavailable: "
              + application
              + " declares `tls: own` and serves no host name to register (it needs `host:`, and"
              + " the deployer a platform domain); nothing was changed, the running service keeps"
              + " its certificate]");
    }
    Fetched fetched = registerOwn(application, names);
    if (fetched.held() != null) {
      return new Choice(fetched.binding(), null);
    }
    return new Choice(
        null,
        "[certificate unavailable: "
            + application
            + " declares `tls: own` and qits-certificates gave no certificate for "
            + String.join(", ", names)
            + " ("
            + fetched.failure()
            + "); nothing was changed, the running service keeps its certificate]");
  }

  /**
   * The certificate a restore hands: a fetched one, else the one the live service holds, else
   * none. A restore puts back what served before and never fails on the certificate.
   */
  public Choice forRestore(String application, String service) {
    return forRestore(application, service, AccessShape.Tls.WILDCARD, List.of());
  }

  /**
   * As {@link #forRestore(String, String)}; for {@code tls: own} the names are registered again
   * (idempotent) and the set's current pair is handed, else the one the service holds.
   */
  public Choice forRestore(
      String application, String service, AccessShape.Tls tls, List<String> names) {
    Fetched fetched =
        tls == AccessShape.Tls.OWN
            ? names == null || names.isEmpty()
                ? new Fetched(null, "no served host name to register")
                : registerOwn(application, names)
            : fetch(application);
    if (fetched.held() != null) {
      return new Choice(fetched.binding(), null);
    }
    return keepHeld(application, service, live(), fetched.failure());
  }

  /**
   * Whether the live service named {@code service} carries {@code tls=own} (qits-3417). False
   * when it does not, does not exist, or the services cannot be listed.
   */
  public boolean holdsOwn(String service) {
    if (service == null) {
      return false;
    }
    return live()
        .map(
            services ->
                services.stream()
                    .anyMatch(
                        candidate ->
                            service.equals(candidate.service())
                                && AccessShape.Tls.OWN
                                    .wire()
                                    .equals(candidate.label(DeploymentDriver.TLS_LABEL))))
        .orElse(false);
  }

  /**
   * Decision 9 of qits-3417, after a deployment of {@code application} that is NOT {@code tls:
   * own} went live: its own set is dropped when the service it replaced carried {@code tls=own}
   * ({@code heldOwn}, read before the update), or when an earlier drop failed. Never throws.
   */
  public void afterDeploy(String application, String service, boolean heldOwn) {
    if (application == null || (!heldOwn && !owedDrops.contains(application))) {
      return;
    }
    release(application, service);
  }

  /**
   * Drops {@code application}'s own set (qits-3417), unless another live service of it — in
   * another environment — still carries {@code tls=own}: the set is per application, not per
   * environment. {@code exceptService} is the service this call is about, which never counts. A
   * failed drop is a WARN and is owed to the next successful deployment of the application; never
   * throws.
   */
  public void release(String application, String exceptService) {
    if (application == null) {
      return;
    }
    Optional<List<DeploymentDriver.LabelledService>> live = live();
    if (live.isPresent()
        && live.get().stream()
            .anyMatch(
                candidate ->
                    !candidate.service().equals(exceptService)
                        && application.equals(candidate.label(DeploymentDriver.APP_NAME_LABEL))
                        && AccessShape.Tls.OWN
                            .wire()
                            .equals(candidate.label(DeploymentDriver.TLS_LABEL)))) {
      LOG.infof(
          "%s keeps its own certificate set: another live service of it still declares tls: own",
          application);
      owedDrops.remove(application);
      return;
    }
    try {
      source.dropOwn(application);
      owedDrops.remove(application);
      LOG.infof("Dropped the own certificate set of %s: it no longer declares tls: own", application);
    } catch (RuntimeException e) {
      owedDrops.add(application);
      LOG.warnf(
          "Could not drop the own certificate set of %s, which no longer declares tls: own; the"
              + " next deployment of it tries again: %s",
          application, e.getMessage());
    }
  }

  /** Tests: whether a drop for {@code application} is owed. */
  boolean dropOwed(String application) {
    return owedDrops.contains(application);
  }

  /** Tests: forget every owed drop. */
  void forgetOwedDrops() {
    owedDrops.clear();
  }

  private Choice keepHeld(
      String application,
      String service,
      Optional<List<DeploymentDriver.LabelledService>> live,
      String why) {
    String serial = live.flatMap(services -> heldSerial(services, service)).orElse(null);
    if (serial != null) {
      LOG.warnf(
          "%s keeps the certificate %s it holds: qits-certificates answered: %s",
          application, serial, why);
      return new Choice(DeploymentDriver.ResourceBinding.heldCertificate(serial), null);
    }
    LOG.warnf(
        "%s is deployed without a certificate: it holds none, and qits-certificates answered: %s",
        application, why);
    return Choice.NONE;
  }

  /** Whether {@code application} is the one that serves the certificate. */
  boolean isCertificatesApplication(String application) {
    return application != null
        && certificatesApplication != null
        && application.equals(certificatesApplication.strip());
  }

  private Optional<List<DeploymentDriver.LabelledService>> live() {
    try {
      Optional<List<DeploymentDriver.LabelledService>> read = driver.labelledServices();
      return read == null ? Optional.empty() : read;
    } catch (RuntimeException e) {
      LOG.debugf(e, "Could not list the services");
      return Optional.empty();
    }
  }

  private static boolean holdsCertificate(DeploymentDriver.LabelledService service) {
    return service.label(DeploymentDriver.CERTIFICATE_SERIAL_LABEL) != null;
  }

  /** The serial label of the service named {@code service}, if it carries one. */
  static Optional<String> heldSerial(
      List<DeploymentDriver.LabelledService> services, String service) {
    return services.stream()
        .filter(candidate -> candidate.service().equals(service))
        .map(candidate -> candidate.label(DeploymentDriver.CERTIFICATE_SERIAL_LABEL))
        .filter(serial -> serial != null)
        .findFirst();
  }

  /** The full names {@code applicationName} serves at {@code hostLabel}; empty without either. */
  public List<String> servedHosts(String applicationName, String environmentName, String hostLabel) {
    String domain = platformDomain.map(String::strip).orElse("");
    if (blank(hostLabel) || domain.isEmpty()) {
      return List.of();
    }
    String project = null;
    try {
      project = projectSlugs.ofApplication(applicationName);
    } catch (RuntimeException e) {
      LOG.debugf(e, "No project for %s; its names are the platform's", applicationName);
    }
    return compose(hostLabel.strip(), environmentName, blank(project) ? PLATFORM_PROJECT : project, domain);
  }

  static List<String> compose(String host, String environment, String project, String domain) {
    List<String> names = new ArrayList<>();
    String tail = project + "." + domain;
    names.add(LANDING.equals(host) ? tail : host + "." + tail);
    if (!PLATFORM_PROJECT.equals(project) && !blank(environment)) {
      String envTail = environment + "." + tail;
      names.add(LANDING.equals(host) ? envTail : host + "." + envTail);
    }
    return List.copyOf(names);
  }

  /**
   * Whether {@code names} cover {@code host}: an equal name, or a {@code *.} wildcard whose rest
   * equals the host without its first label (one label only, as TLS matches). Case does not
   * matter.
   */
  public static boolean covers(Collection<String> names, String host) {
    if (names == null || blank(host)) {
      return false;
    }
    String wanted = host.strip().toLowerCase(Locale.ROOT);
    int dot = wanted.indexOf('.');
    String parent = dot < 0 ? null : wanted.substring(dot + 1);
    for (String name : names) {
      if (name == null) {
        continue;
      }
      String candidate = name.strip().toLowerCase(Locale.ROOT);
      if (candidate.equals(wanted)) {
        return true;
      }
      if (candidate.startsWith("*.") && parent != null && candidate.substring(2).equals(parent)) {
        return true;
      }
    }
    return false;
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
