package eu.wohlben.qits.deployments.deployments.control;

import io.quarkus.test.Mock;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The suite's stand-in for qits-certificates' A1 (qits-3258): {@code @Mock}, so no {@code
 * @QuarkusTest} dials anything. By default it holds no certificate (every fetch fails, as a
 * qits-certificates that answers 503 does); {@link #hold} gives it one, {@link #holdFor} for a
 * number of fetches only. Reset in {@code @BeforeEach}.
 *
 * <p>The own-set doors (qits-3417): {@link #holdOwn} gives an application's set a pair, which
 * every {@link #own} of it answers; without one a registration fails as a 503 does. {@link
 * #registrations} and {@link #drops} record what was asked; {@link #failDrops} makes every drop
 * fail.
 */
@Mock
@ApplicationScoped
public class FakePublicCertificateSource implements PublicCertificateSource {

  private volatile Held held;
  private final AtomicInteger fetches = new AtomicInteger();
  private final AtomicInteger answers = new AtomicInteger(-1);

  private final Map<String, Held> ownHeld = new ConcurrentHashMap<>();
  private final List<String> registrations = Collections.synchronizedList(new ArrayList<>());
  private final List<String> drops = Collections.synchronizedList(new ArrayList<>());
  private volatile boolean failDrops;

  public void reset() {
    held = null;
    fetches.set(0);
    answers.set(-1);
    ownHeld.clear();
    registrations.clear();
    drops.clear();
    failDrops = false;
  }

  /** Every {@link #own} of {@code application} answers {@code certificate}; null: none. */
  public void holdOwn(String application, Held certificate) {
    if (certificate == null) {
      ownHeld.remove(application);
    } else {
      ownHeld.put(application, certificate);
    }
  }

  /** Every registration so far, as {@code <application>=<name>,<name>}. */
  public List<String> registrations() {
    return List.copyOf(registrations);
  }

  /** Every drop so far, by application. */
  public List<String> drops() {
    return List.copyOf(drops);
  }

  /** Whether every drop fails (as an unreachable qits-certificates would). */
  public void failDrops(boolean fail) {
    failDrops = fail;
  }

  @Override
  public Held own(String application, List<String> names) {
    registrations.add(application + "=" + String.join(",", names));
    Held current = ownHeld.get(application);
    if (current == null) {
      throw new PublicCertificateException(
          "qits-certificates answered 503 to PUT own-certificates/" + application);
    }
    return current;
  }

  @Override
  public void dropOwn(String application) {
    drops.add(application);
    if (failDrops) {
      throw new PublicCertificateException(
          "qits-certificates answered 502 to DELETE own-certificates/" + application);
    }
  }

  /** Every fetch answers {@code certificate}; null: none held. */
  public void hold(Held certificate) {
    held = certificate;
    answers.set(-1);
  }

  /** The next {@code count} fetches answer {@code certificate}; every later one fails. */
  public void holdFor(Held certificate, int count) {
    held = certificate;
    answers.set(count);
  }

  public int fetches() {
    return fetches.get();
  }

  @Override
  public Held fetch() {
    fetches.incrementAndGet();
    Held current = held;
    int left = answers.get();
    if (current != null && left == 0) {
      current = null;
    } else if (left > 0) {
      answers.decrementAndGet();
    }
    if (current == null) {
      throw new PublicCertificateException("qits-certificates answered 503 (the suite holds none)");
    }
    return current;
  }
}
