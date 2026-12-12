package eu.wohlben.qits.deployments.deployments.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import eu.wohlben.qits.deployments.deployments.dto.EgressGrantTableDto;
import eu.wohlben.qits.deployments.deployments.entity.PdDeployment;
import eu.wohlben.qits.deployments.deployments.entity.PdDeploymentStatus;
import eu.wohlben.qits.deployments.deployments.entity.PdEgressDeclaration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@link EgressGrantTables#contentOf}: route emission and sorting, without a boot. */
class EgressGrantTablesTest {

  private static final String PROJECT_A = "7d0c8a4e-4b1f-4c3e-9a51-0e2f3c4d5e6f";
  private static final String PROJECT_B = "9e8d7c6b-5a4f-4e3d-8c2b-1a0f9e8d7c6b";

  @Test
  void projectForRouteEmitsApplicationPrincipalAndPrefixedNameWhileOrdinaryRouteStaysOnProject() {
    List<EgressDeclarationParser.Route> parsed =
        EgressDeclarationParser.parseProject(
            """
            version: 1
            routes:
              - name: github-mirror
                target: https://github.com/org/repo.git
                secret: GITHUB_MIRROR
                inject: basic:x-access-token
                methods: [POST, GET]
                for: application:qits-githost-goservice
              - name: github
                target: https://api.github.com
                secret: GITHUB_READ
                inject: bearer
                methods: [GET, HEAD]
            """,
            "egress.yml of project qits",
            "qits");

    ProjectEgressGrants.Grants grants =
        new ProjectEgressGrants.Grants(PROJECT_A, "0f1e2d3c4b5a", parsed, null);

    EgressGrantTables.Content content =
        EgressGrantTables.contentOf(List.of(), Map.of(), Map.of(), List.of(grants));

    assertEquals(List.of(), content.refused());
    assertEquals(2, content.routes().size());

    // Sorted by environment (nulls first), then principal (`application:...` before `project:...`).
    EgressGrantTableDto.Route forRoute = content.routes().get(0);
    assertEquals("application:qits-githost-goservice", forRoute.principal());
    assertEquals("qits-githost-goservice", forRoute.application());
    assertNull(forRoute.environment());
    assertEquals("0f1e2d3c4b5a", forRoute.deployedVersion());
    assertEquals("project-" + PROJECT_A + "-github-mirror", forRoute.name());
    assertEquals("https://github.com/org/repo.git", forRoute.target());
    assertEquals("PROJECT_QITS_GITHUB_MIRROR", forRoute.secret());
    assertEquals("basic:x-access-token", forRoute.inject());
    assertEquals(List.of("GET", "POST"), forRoute.methods());

    EgressGrantTableDto.Route projectRoute = content.routes().get(1);
    assertEquals("project:" + PROJECT_A, projectRoute.principal());
    assertNull(projectRoute.application());
    assertNull(projectRoute.environment());
    assertEquals("0f1e2d3c4b5a", projectRoute.deployedVersion());
    assertEquals("github", projectRoute.name());
    assertEquals("https://api.github.com", projectRoute.target());
    assertEquals("PROJECT_QITS_GITHUB_READ", projectRoute.secret());
    assertEquals("bearer", projectRoute.inject());
    assertEquals(List.of("GET", "HEAD"), projectRoute.methods());
  }

  @Test
  void twoProjectsTargetingSameApplicationReceiveDistinctPrefixedNamesBesideAppOwnRoutes() {
    String yaml =
        """
        version: 1
        routes:
          - name: mirror
            target: https://github.com/org/repo.git
            secret: MIRROR
            inject: basic:x-access-token
            methods: [GET]
            for: application:qits-githost-goservice
        """;
    ProjectEgressGrants.Grants grantsA =
        new ProjectEgressGrants.Grants(
            PROJECT_A, "aaaaaaaaaaaa", EgressDeclarationParser.parseProject(yaml, "a", "alpha"), null);
    ProjectEgressGrants.Grants grantsB =
        new ProjectEgressGrants.Grants(
            PROJECT_B, "bbbbbbbbbbbb", EgressDeclarationParser.parseProject(yaml, "b", "beta"), null);

    PdDeployment appRow = new PdDeployment();
    appRow.applicationName = "qits-githost-goservice";
    appRow.version = "2026.1212.100000";
    appRow.environmentId = "env-1";
    appRow.status = PdDeploymentStatus.ACTIVE;
    appRow.seq = 1L;

    PdEgressDeclaration appDecl = new PdEgressDeclaration();
    appDecl.id = PdEgressDeclaration.idOf(appRow.applicationName, appRow.version);
    appDecl.applicationName = appRow.applicationName;
    appDecl.version = appRow.version;
    appDecl.routes =
        "[{\"name\":\"own\",\"target\":\"https://example.com\",\"secret\":\"OWN\","
            + "\"inject\":\"bearer\",\"methods\":[\"GET\"]}]";

    EgressGrantTables.Content content =
        EgressGrantTables.contentOf(
            List.of(appRow),
            Map.of(appDecl.id, appDecl),
            Map.of("env-1", "dev"),
            List.of(grantsB, grantsA));

    assertEquals(3, content.routes().size());
    assertEquals("project-" + PROJECT_A + "-mirror", content.routes().get(0).name());
    assertEquals("PROJECT_ALPHA_MIRROR", content.routes().get(0).secret());
    assertNull(content.routes().get(0).environment());

    assertEquals("project-" + PROJECT_B + "-mirror", content.routes().get(1).name());
    assertEquals("PROJECT_BETA_MIRROR", content.routes().get(1).secret());
    assertNull(content.routes().get(1).environment());

    assertEquals("own", content.routes().get(2).name());
    assertEquals("application:qits-githost-goservice", content.routes().get(2).principal());
    assertEquals("dev", content.routes().get(2).environment());
  }
}
