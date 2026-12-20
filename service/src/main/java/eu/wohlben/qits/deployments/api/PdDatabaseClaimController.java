package eu.wohlben.qits.deployments.api;

import eu.wohlben.qits.deployments.deployments.control.ResourceProvisioning;
import eu.wohlben.qits.deployments.deployments.dto.PdDatabaseClaimDto;
import eu.wohlben.qits.deployments.deployments.persistence.PdResourceRepository;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Every postgres database this component provisioned, with the application that owns it
 * (qits-4268): {@code {"claims":[{"database","applicationName","environmentName","resourceName",
 * "roleName","server"}]}}, ordered by database.
 *
 * <p><b>Who asks.</b> qits-database-service labels each per-database metric with the application
 * that owns the database. A database not in this list (for example {@code postgres}) belongs to no
 * application.
 *
 * <p>Only {@code postgresql} rows are listed. A monitor role owns no database, and an idp client is
 * not a database. No password is ever in the answer.
 *
 * <p><b>Roles.</b> The same two as {@code GET /claims/idp-clients}: {@code qits:system} for the
 * service that reads it, and {@code qits:agent} for an agent's own bearer. It is not a person's
 * read surface, so {@code qits:admin} is not among them.
 */
@Path("/claims/databases")
@Produces(MediaType.APPLICATION_JSON)
@jakarta.annotation.security.RolesAllowed({"qits:system", "qits:agent"})
public class PdDatabaseClaimController {

  @Inject PdResourceRepository resources;

  public record ListDatabaseClaimsResponse(List<PdDatabaseClaimDto> claims) {}

  @GET
  @Operation(
      operationId = "listDatabaseClaims",
      summary =
          "Every provisioned postgres database with the application that owns it, ordered by"
              + " database — qits-database-service's read for labelling its metrics")
  @APIResponse(
      responseCode = "200",
      description = "One entry per pd_resource row of type postgresql; never a password")
  public ListDatabaseClaimsResponse list() {
    return new ListDatabaseClaimsResponse(
        resources.listByTypeOrderedByDatabase(ResourceProvisioning.RESOURCE_TYPE).stream()
            .filter(resource -> resource.databaseName != null)
            .map(
                resource ->
                    new PdDatabaseClaimDto(
                        resource.databaseName,
                        resource.applicationName,
                        resource.environmentName,
                        resource.resourceName,
                        resource.roleName,
                        resource.server))
            .toList());
  }
}
