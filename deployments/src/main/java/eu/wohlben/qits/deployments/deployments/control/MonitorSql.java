package eu.wohlben.qits.deployments.deployments.control;

import eu.wohlben.qits.deployments.environments.control.PdIdentifiers;

/**
 * The SQL of the monitor resource, {@code postgresql-monitor:<name>} (qits-4268). Both seams run the
 * same statements: {@code PgResourceProvisioner} over JDBC, and the one-shot container through
 * {@link DatabaseScripts}.
 *
 * <p><b>CONNECT goes to {@code pg_monitor}, not to each monitor role.</b> Provisioning revokes
 * CONNECT from PUBLIC on every database it creates. So each database grants CONNECT to the
 * predefined role {@code pg_monitor} when it is provisioned, and every member of that role inherits
 * it. A database created after the monitor role is then readable with no second step, and no
 * database has to know which monitor roles exist. The sweep covers the databases that were
 * provisioned before this grant existed.
 *
 * <p>CONNECT lets a role open a session. It gives no right on any table. The monitor reads sizes
 * and statistics, which need no table privilege.
 */
public final class MonitorSql {

  /** The predefined role that may read every statistics view. */
  public static final String MONITOR_ROLE = "pg_monitor";

  /** The database a monitor connects to, and where {@code pg_stat_statements} is created. */
  public static final String MAINTENANCE_DATABASE = "postgres";

  /** The suffix that makes a monitor role's name from the application's database name. */
  static final String ROLE_SUFFIX = "_monitor";

  /**
   * Grants CONNECT on every database that takes connections to {@code pg_monitor}. Names come from
   * {@code pg_database} and are quoted with {@code %I}, so no name reaches the string unquoted.
   * Idempotent: a second GRANT changes nothing.
   */
  public static final String CONNECT_SWEEP =
      "DO $$\n"
          + "DECLARE d name;\n"
          + "BEGIN\n"
          + "  FOR d IN SELECT datname FROM pg_database WHERE datallowconn AND NOT datistemplate"
          + " LOOP\n"
          + "    EXECUTE format('GRANT CONNECT ON DATABASE %I TO "
          + MONITOR_ROLE
          + "', d);\n"
          + "  END LOOP;\n"
          + "END\n"
          + "$$";

  /**
   * Creates {@code pg_stat_statements} in the maintenance database. The extension is not trusted,
   * so only a superuser may create it, and provisioning is the one place that holds that
   * credential. One database is enough: the view shows the statements of every database.
   */
  public static final String STATEMENTS_EXTENSION =
      "CREATE EXTENSION IF NOT EXISTS pg_stat_statements";

  private MonitorSql() {}

  /** The monitor role of an application: its convention database name plus {@code _monitor}. */
  public static String roleFor(String applicationName) {
    return PdIdentifiers.requireDatabaseName(
        ResourceProvisioning.conventionDatabase(applicationName) + ROLE_SUFFIX);
  }

  /** Makes the role a member of {@code pg_monitor}. Idempotent. */
  public static String grantMonitorSql(String role) {
    return "GRANT " + MONITOR_ROLE + " TO " + PdIdentifiers.requireDatabaseName(role);
  }

  /** Lets every {@code pg_monitor} member connect to one database. Idempotent. */
  public static String grantConnectSql(String database) {
    return "GRANT CONNECT ON DATABASE "
        + PdIdentifiers.requireDatabaseName(database)
        + " TO "
        + MONITOR_ROLE;
  }
}
