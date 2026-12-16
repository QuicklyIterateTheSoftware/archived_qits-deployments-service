package eu.wohlben.qits.deployments.api;

import eu.wohlben.qits.deployments.deployments.control.HostPreflight;
import eu.wohlben.qits.deployments.environments.error.BadRequestException;
import eu.wohlben.qits.deployments.environments.error.PdException;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * {@code POST /deployments/api/host-claims/check} (qits-4001): would a repository's {@code
 * deployments.yml} be refused for its host? qits-release asks it for each fold it builds, so a host
 * that another application holds fails the release request's QA rather than its deploy, after the
 * release. The answer is {@link HostPreflight}'s, the deploy's own rule; nothing changes.
 *
 * <p>A POST because the file travels in the body; it is a read all the same, open to the callers of
 * the other reads ({@link PdDeploymentRequestController}), {@code qits:system} included.
 */
@Path("/host-claims")
@Produces(MediaType.APPLICATION_JSON)
@jakarta.annotation.security.RolesAllowed({
  "qits:admin", "qits:admin-agent", "qits:desk-admin", "qits:desk", "qits:agent", "qits:system"
})
public class PdHostClaimController {

  @Inject HostPreflight preflight;

  /**
   * @param repository the repository's name: the application is derived from it, as at deploy
   * @param declaration the text of its {@code .config/qits/deployments.yml}
   */
  public record HostCheckRequest(String repository, String declaration) {}

  /**
   * @param application what the file deploys as
   * @param problems why a deployment of it would be refused, in the deploy's words; empty: it would
   *     not be refused for its host or its grammar
   */
  public record HostCheckResponse(String application, List<String> problems) {}

  @POST
  @Path("/check")
  @Consumes(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "checkHostClaims",
      summary =
          "Check a repository's deployments.yml against the hosts the running applications claim"
              + " — changes nothing")
  @APIResponse(
      responseCode = "200",
      description = "The problems a deployment of it would be refused on; empty when none")
  @APIResponse(responseCode = "400", description = "No repository or no declaration")
  @APIResponse(
      responseCode = "503",
      description = "The running services' labels could not be read, so nothing was checked")
  public HostCheckResponse check(HostCheckRequest request) {
    if (request == null
        || request.repository() == null
        || request.repository().isBlank()
        || request.declaration() == null) {
      throw new BadRequestException(
          "the body must be {\"repository\":\"<name>\",\"declaration\":\"<deployments.yml>\"}");
    }
    HostPreflight.Result result =
        preflight
            .check(request.repository().strip(), request.declaration())
            .orElseThrow(
                () ->
                    new PdException(
                        503, "the running services' labels could not be read; nothing was checked"));
    return new HostCheckResponse(result.application(), result.problems());
  }
}
