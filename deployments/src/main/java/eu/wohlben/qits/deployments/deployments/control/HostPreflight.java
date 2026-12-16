package eu.wohlben.qits.deployments.deployments.control;

import eu.wohlben.qits.deployments.deployments.control.SpecSource.DeploymentSpec;
import eu.wohlben.qits.deployments.environments.control.EnvironmentService;
import eu.wohlben.qits.deployments.environments.entity.PdEnvironment;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * <b>The host rule, asked before a release</b> (qits-4001). qits-release sends the {@code
 * .config/qits/deployments.yml} of a fold it builds, and this answers the problems a deployment of
 * it would refuse on: the file does not parse, or its host collides with another application's
 * ({@link HostClaims#refusals}). The deploy asks the same code at apply time, so a release that
 * passes here is refused there only when the runtime changed in between.
 *
 * <p>It reads the runtime's labels and this component's environments, and changes nothing: no
 * catalogue row, no setting, no service. A deployment goes to the entry tier ({@code register}), so
 * that is the tier asked. With no entry tier nothing would deploy, and nothing is a problem.
 *
 * <p>Not asked: a variant's own file, and hosts that another repository declares but has not
 * deployed. The deploy still checks both kinds of claim once they are on the runtime.
 */
@ApplicationScoped
public class HostPreflight {

  @Inject HostClaims hostClaims;

  @Inject EnvironmentService environments;

  /**
   * What the check found.
   *
   * @param application the application the file deploys as, or the repository when it does not
   *     parse
   * @param problems the refusals, in the deploy's words; empty when it would deploy
   */
  public record Result(String application, List<String> problems) {}

  /**
   * @param repository the repository's name, which the application is derived from
   * @param declaration the file's text
   * @return empty when the runtime's labels cannot be read, so nothing could be checked
   */
  public Optional<Result> check(String repository, String declaration) {
    DeploymentSpec spec;
    try {
      spec = DeploymentSpecParser.parse(declaration, SpecSource.SPEC_PATH + " of " + repository);
    } catch (SpecException refused) {
      return Optional.of(new Result(repository, List.of(refused.getMessage())));
    }
    String application = DeployService.applicationName(repository, spec);
    List<PdEnvironment> tiers =
        QuarkusTransaction.requiringNew()
            .call(() -> environments.platformEnvironment().map(List::of).orElseGet(List::of));
    List<String> problems = new ArrayList<>();
    for (PdEnvironment tier : tiers) {
      DeployService.Target target =
          DeployService.targetIn(tier, application, spec, null, List.of(), null, null);
      Optional<List<String>> refusals = hostClaims.refusals(target.deploying());
      if (refusals.isEmpty()) {
        return Optional.empty();
      }
      problems.addAll(refusals.get());
    }
    return Optional.of(new Result(application, List.copyOf(problems)));
  }
}
