package eu.wohlben.qits.deployments.deployments.dto;

/**
 * One provisioned postgres database and the application that owns it (qits-4268). Never a
 * password.
 *
 * @param database the database name
 * @param applicationName the application whose {@code resources:} line provisioned it
 * @param environmentName the environment it was provisioned in; null for a platform-plane row
 * @param resourceName the resource name in that line, for example {@code db}
 * @param roleName the login role that owns the database
 * @param server the postgres server it lives on: {@code public} or {@code private}
 */
public record PdDatabaseClaimDto(
    String database,
    String applicationName,
    String environmentName,
    String resourceName,
    String roleName,
    String server) {}
