package eu.wohlben.qits.deployments.deployments.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import eu.wohlben.qits.deployments.deployments.control.EgressDeclarationParser.Route;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Every rule of {@code .config/qits/egress.yml} (epic qits-2523), one refusal at a time. */
class EgressDeclarationParserTest {

  private static final String SOURCE = ".config/qits/egress.yml of qits-edge@2026.1201.101010";

  private static List<Route> parse(String yaml) {
    return EgressDeclarationParser.parse(yaml, SOURCE);
  }

  private static String messageOf(String yaml) {
    SpecException thrown = assertThrows(SpecException.class, () -> parse(yaml));
    assertTrue(thrown.getMessage().startsWith(SOURCE), thrown.getMessage());
    assertTrue(!thrown.retryable(), "a file that was read is never read again for the same answer");
    return thrown.getMessage();
  }

  /** A file of one route with these lines under its {@code - name: r} line. */
  private static String route(String... lines) {
    StringBuilder yaml = new StringBuilder("version: 1\nroutes:\n  - name: r\n");
    for (String line : lines) {
      yaml.append("    ").append(line).append('\n');
    }
    return yaml.toString();
  }

  private static final String HTTPS = "target: https://api.hetzner.cloud";

  // --- the accepted shapes ---------------------------------------------------------------------

  @Test
  void theDossiersExampleParsesWithItsMethodsSorted() {
    List<Route> routes =
        parse(
            """
            # Routes this application sends through qits-egress (qits-2523).
            version: 1
            routes:
              - name: hetzner                       # [a-z][a-z0-9-]{0,62}
                target: https://api.hetzner.cloud   # https://<host>[:port][/base path]
                secret: HETZNER_DNS                 # [A-Z][A-Z0-9_]{0,63}
                inject: bearer                      # bearer | header:<Header-Name>
                methods: [GET, POST, PUT, DELETE]   # HTTP methods
            """);
    assertEquals(
        List.of(
            new Route(
                "hetzner",
                "https://api.hetzner.cloud",
                "HETZNER_DNS",
                "bearer",
                List.of("DELETE", "GET", "POST", "PUT"))),
        routes);
  }

  @Test
  void aPlatformRouteTakesNoSecretAndNoInjection() {
    Route route = parse(route("target: platform:projects", "methods: [GET]")).get(0);
    assertEquals("platform:projects", route.target());
    assertNull(route.secret());
    assertNull(route.inject());
  }

  @Test
  void methodsMayBeABlockListAndConnectIsAMethod() {
    Route route =
        parse(route(HTTPS, "secret: S", "inject: header:X-Api-Key", "methods:", "  - CONNECT", "  - GET"))
            .get(0);
    assertEquals(List.of("CONNECT", "GET"), route.methods());
    assertEquals("header:X-Api-Key", route.inject());
  }

  @Test
  void aTargetMayCarryAPortAndABasePath() {
    Route route =
        parse(route("target: https://dns.example:8443/v1", "secret: S", "inject: bearer", "methods: [GET]"))
            .get(0);
    assertEquals("https://dns.example:8443/v1", route.target());
  }

  @Test
  void severalRoutesKeepTheFilesOrderAndAnEmptyListIsNoRoutes() {
    List<Route> routes =
        parse(
            "version: 1\nroutes:\n"
                + "  - name: b\n    target: platform:projects\n    methods: [GET]\n"
                + "  - name: a\n    target: platform:ci\n    methods: [POST]\n");
    assertEquals(List.of("b", "a"), routes.stream().map(Route::name).toList());
    assertEquals(List.of(), parse("version: 1\nroutes: []\n"));
    assertEquals(List.of(), parse("version: 1\n"));
  }

  // --- version and keys ------------------------------------------------------------------------

  @Test
  void versionIsRequiredAndMustBeOne() {
    assertTrue(messageOf("routes: []\n").contains("`version: 1` is required"));
    assertTrue(messageOf("").contains("`version: 1` is required"));
    assertTrue(messageOf("version: 2\nroutes: []\n").contains("`version` must be 1"));
  }

  @Test
  void anUnknownKeyIsRefusedAtEveryLevel() {
    assertTrue(messageOf("version: 1\ngrants: []\n").contains("unknown key `grants`"));
    String message = messageOf(route(HTTPS, "secret: S", "inject: bearer", "methods: [GET]", "timeout: 5s"));
    assertTrue(message.contains("unknown key `timeout`"), message);
    assertTrue(message.contains("name, target, secret, inject, methods"), message);
  }

  @Test
  void aKeyTwiceIsRefused() {
    assertTrue(messageOf("version: 1\nversion: 1\n").contains("duplicate key `version`"));
    assertTrue(
        messageOf(route("target: platform:a", "target: platform:b", "methods: [GET]"))
            .contains("duplicate key `target`"));
  }

  // --- name ------------------------------------------------------------------------------------

  @Test
  void aNameIsRequiredAndFollowsItsPattern() {
    assertTrue(
        messageOf("version: 1\nroutes:\n  - target: platform:a\n    methods: [GET]\n")
            .contains("has no `name`"));
    for (String bad : List.of("Hetzner", "1dns", "dns_api", "-dns", "a".repeat(64))) {
      String message =
          messageOf("version: 1\nroutes:\n  - name: " + bad + "\n    target: platform:a\n    methods: [GET]\n");
      assertTrue(message.contains("[a-z][a-z0-9-]{0,62}"), message);
    }
  }

  @Test
  void aNameIsUniqueWithinTheFile() {
    String message =
        messageOf(
            "version: 1\nroutes:\n"
                + "  - name: dns\n    target: platform:a\n    methods: [GET]\n"
                + "  - name: dns\n    target: platform:b\n    methods: [GET]\n");
    assertTrue(message.contains("route `dns`"), message);
    assertTrue(message.contains("earlier route"), message);
  }

  // --- target ----------------------------------------------------------------------------------

  @Test
  void aTargetIsRequired() {
    assertTrue(messageOf(route("methods: [GET]")).contains("has no `target`"));
  }

  @Test
  void plainHttpIsRefused() {
    String message =
        messageOf(route("target: http://api.hetzner.cloud", "secret: S", "inject: bearer", "methods: [GET]"));
    assertTrue(message.contains("plain `http://` is refused"), message);
  }

  @Test
  void aTargetIsHttpsOrPlatformAndNothingElse() {
    for (String bad :
        List.of(
            "ftp://x.example",
            "api.hetzner.cloud",
            "https://",
            "https://user@x.example",
            "https://x.example/?q=1",
            "https://x.example/#frag",
            "https://x.example:99999")) {
      String message =
          messageOf(route("target: " + bad, "secret: S", "inject: bearer", "methods: [GET]"));
      assertTrue(message.contains("route `r`"), message);
    }
  }

  @Test
  void aPlatformTargetNamesOneHostLabel() {
    for (String bad : List.of("platform:", "platform:Projects", "platform:a.b", "platform:-x")) {
      String message = messageOf(route("target: " + bad, "methods: [GET]"));
      assertTrue(message.contains("one DNS label"), message);
    }
  }

  // --- secret and inject -----------------------------------------------------------------------

  @Test
  void aPlatformTargetRefusesASecretOrAnInjection() {
    assertTrue(
        messageOf(route("target: platform:projects", "secret: S", "methods: [GET]"))
            .contains("takes no `secret` and no `inject`"));
    assertTrue(
        messageOf(route("target: platform:projects", "inject: bearer", "methods: [GET]"))
            .contains("takes no `secret` and no `inject`"));
  }

  @Test
  void anHttpsTargetNeedsBothASecretAndAnInjection() {
    assertTrue(
        messageOf(route(HTTPS, "secret: S", "methods: [GET]")).contains("needs both `secret` and `inject`"));
    assertTrue(
        messageOf(route(HTTPS, "inject: bearer", "methods: [GET]"))
            .contains("needs both `secret` and `inject`"));
  }

  @Test
  void aSecretFollowsItsPattern() {
    for (String bad : List.of("hetzner_dns", "1DNS", "_DNS", "DNS-KEY", "A".repeat(65))) {
      String message = messageOf(route(HTTPS, "secret: " + bad, "inject: bearer", "methods: [GET]"));
      assertTrue(message.contains("[A-Z][A-Z0-9_]{0,63}"), message);
    }
  }

  @Test
  void anInjectionIsBearerANamedHeaderACookieOrBasic() {
    for (String bad :
        List.of(
            "basic",
            "basic:",
            "basic:user:pass",
            "basic:a b",
            "basic:a/b",
            "basic:a@b",
            "basic:" + "u".repeat(65),
            "header:",
            "header:X Api",
            "header:1x",
            "Bearer",
            "cookie:",
            "cookie:a=b",
            "cookie:a;b",
            "cookie:a,b",
            "cookie:" + "c".repeat(65))) {
      String message = messageOf(route(HTTPS, "secret: S", "inject: " + bad, "methods: [GET]"));
      assertTrue(
          message.contains(
              "`bearer`, `header:<Header-Name>`, `cookie:<name>` or `basic:<username>`"),
          message);
    }
  }

  // --- qits-2659: the cookie injection and the project namespace -------------------------------

  @Test
  void aCookieInjectionNamesAnRfc6265Token() {
    for (String name : List.of("session", "__Host-sid", "a!#$%&'*+.^_`|~-z", "c".repeat(64))) {
      List<Route> routes =
          parse(route(HTTPS, "secret: SESSION", "inject: cookie:" + name, "methods: [GET]"));
      assertEquals("cookie:" + name, routes.get(0).inject());
      assertEquals("SESSION", routes.get(0).secret());
    }
  }

  @Test
  void anApplicationMayNotNameAProjectSecret() {
    String message =
        messageOf(route(HTTPS, "secret: PROJECT_FOO", "inject: bearer", "methods: [GET]"));
    assertTrue(message.contains("may not start with `PROJECT_`"), message);
    // ...and a name that merely contains the word is its own.
    assertEquals(
        "MY_PROJECT_FOO",
        parse(route(HTTPS, "secret: MY_PROJECT_FOO", "inject: bearer", "methods: [GET]"))
            .get(0)
            .secret());
  }

  @Test
  void aProjectsSecretIsAnsweredInItsNamespace() {
    String yaml =
        """
        version: 1
        routes:
          - name: github
            target: https://api.github.com
            secret: GITHUB_READ
            inject: bearer
            methods: [GET, HEAD, CONNECT]
          - name: portal
            target: https://portal.example.com
            secret: SESSION
            inject: cookie:sid
            methods: [GET]
        """;
    List<Route> routes = EgressDeclarationParser.parseProject(yaml, SOURCE, "qits");
    assertEquals("PROJECT_QITS_GITHUB_READ", routes.get(0).secret());
    assertEquals(List.of("CONNECT", "GET", "HEAD"), routes.get(0).methods());
    assertEquals("PROJECT_QITS_SESSION", routes.get(1).secret());
    assertEquals("cookie:sid", routes.get(1).inject());
    assertEquals(
        "PROJECT_MY_TEAM_7_X",
        EgressDeclarationParser.parseProject(
                route(HTTPS, "secret: X", "inject: bearer", "methods: [GET]"), SOURCE, "my-team-7")
            .get(0)
            .secret());
  }

  @Test
  void aProjectsFileGrantsNoPlatformTargetAndNeedsASlug() {
    SpecException platform =
        assertThrows(
            SpecException.class,
            () ->
                EgressDeclarationParser.parseProject(
                    route("target: platform:projects", "methods: [GET]"), SOURCE, "qits"));
    assertTrue(platform.getMessage().contains("grants no `platform:` target"), platform.getMessage());
    for (String slug : java.util.Arrays.asList(null, "", "Qits", "a_b", "-a")) {
      assertThrows(
          SpecException.class,
          () ->
              EgressDeclarationParser.parseProject(
                  route(HTTPS, "secret: X", "inject: bearer", "methods: [GET]"), SOURCE, slug),
          String.valueOf(slug));
    }
  }

  // --- qits-3837: basic injection and project wrapper for: application:<app> -------------------

  @Test
  void aBasicInjectionNamesAValidUsernameInApplicationAndProjectFiles() {
    for (String user : List.of("x-access-token", "oauth2", "Bot_User.1-a", "a", "u".repeat(64))) {
      Route appRoute =
          parse(route(HTTPS, "secret: MIRROR", "inject: basic:" + user, "methods: [GET]")).get(0);
      assertEquals("basic:" + user, appRoute.inject());
      assertEquals("MIRROR", appRoute.secret());
      assertNull(appRoute.forApplication());

      Route projectRoute =
          EgressDeclarationParser.parseProject(
                  route(HTTPS, "secret: MIRROR", "inject: basic:" + user, "methods: [GET]"),
                  SOURCE,
                  "qits")
              .get(0);
      assertEquals("basic:" + user, projectRoute.inject());
      assertEquals("PROJECT_QITS_MIRROR", projectRoute.secret());
      assertNull(projectRoute.forApplication());
    }
  }

  @Test
  void aProjectWrapperRefusesInvalidBasicUsernames() {
    for (String bad : List.of("basic", "basic:", "basic:user:pass", "basic:a b", "basic:" + "u".repeat(65))) {
      SpecException thrown =
          assertThrows(
              SpecException.class,
              () ->
                  EgressDeclarationParser.parseProject(
                      route(HTTPS, "secret: MIRROR", "inject: " + bad, "methods: [GET]"),
                      SOURCE,
                      "qits"));
      assertTrue(thrown.getMessage().contains("`basic:<username>`"), thrown.getMessage());
    }
  }

  @Test
  void aProjectWrapperMayScopeARouteToAnApplication() {
    String yaml =
        """
        version: 1
        routes:
          - name: github-mirror
            target: https://github.com/org/repo.git
            secret: GITHUB_MIRROR
            inject: basic:x-access-token
            methods: [GET, POST]
            for: application:qits-githost-goservice
          - name: github
            target: https://api.github.com
            secret: GITHUB_READ
            inject: bearer
            methods: [GET]
        """;
    List<Route> routes = EgressDeclarationParser.parseProject(yaml, SOURCE, "qits");
    assertEquals(2, routes.size());
    assertEquals(
        new Route(
            "github-mirror",
            "https://github.com/org/repo.git",
            "PROJECT_QITS_GITHUB_MIRROR",
            "basic:x-access-token",
            List.of("GET", "POST"),
            "qits-githost-goservice"),
        routes.get(0));
    assertNull(routes.get(1).forApplication());
  }

  @Test
  void aProjectWrapperRefusesMalformedForValuesAndDuplicateNames() {
    for (String bad :
        List.of(
            "",
            "application:",
            "project:abc",
            "qits-githost-goservice",
            "application:Upper",
            "application:1app",
            "application:a_b",
            "application:-a",
            "application:" + "a".repeat(64))) {
      String line = bad.isEmpty() ? "for:" : "for: " + bad;
      SpecException thrown =
          assertThrows(
              SpecException.class,
              () ->
                  EgressDeclarationParser.parseProject(
                      route(HTTPS, "secret: S", "inject: bearer", "methods: [GET]", line),
                      SOURCE,
                      "qits"),
              "for: " + bad);
      assertTrue(thrown.getMessage().contains("`for` must be `application:<app>`"), thrown.getMessage());
    }

    String duplicateName =
        """
        version: 1
        routes:
          - name: mirror
            target: https://github.com/a
            secret: S
            inject: bearer
            methods: [GET]
          - name: mirror
            target: https://github.com/b
            secret: S
            inject: bearer
            methods: [GET]
            for: application:qits-githost-goservice
        """;
    SpecException dup =
        assertThrows(
            SpecException.class,
            () -> EgressDeclarationParser.parseProject(duplicateName, SOURCE, "qits"));
    assertTrue(dup.getMessage().contains("earlier route"), dup.getMessage());
  }

  @Test
  void anApplicationsFileRefusesFor() {
    String withApp =
        messageOf(
            route(
                HTTPS,
                "secret: S",
                "inject: bearer",
                "methods: [GET]",
                "for: application:qits-githost-goservice"));
    assertTrue(withApp.contains("`for` is only allowed in a project wrapper"), withApp);

    String empty = messageOf(route(HTTPS, "secret: S", "inject: bearer", "methods: [GET]", "for:"));
    assertTrue(empty.contains("`for` is only allowed in a project wrapper"), empty);
  }

  @Test
  void routeJsonOmitsForApplicationWhenNullAndReadsLegacyFiveFieldJson() throws Exception {
    ObjectMapper json = new ObjectMapper();
    Route ordinary = new Route("hetzner", "https://api.hetzner.cloud", "HETZNER_DNS", "bearer", List.of("GET"));
    String written = json.writeValueAsString(ordinary);
    assertTrue(!written.contains("forApplication"), written);
    assertEquals(ordinary, json.readValue(written, Route.class));

    Route scoped =
        new Route(
            "mirror",
            "https://github.com/org/repo.git",
            "PROJECT_QITS_MIRROR",
            "basic:x-access-token",
            List.of("GET", "POST"),
            "qits-githost-goservice");
    String scopedJson = json.writeValueAsString(scoped);
    assertTrue(scopedJson.contains("\"forApplication\":\"qits-githost-goservice\""), scopedJson);
    assertEquals(scoped, json.readValue(scopedJson, Route.class));
  }

  // --- methods ---------------------------------------------------------------------------------

  @Test
  void methodsAreRequiredAndNotEmpty() {
    assertTrue(messageOf(route("target: platform:a")).contains("grants no `methods`"));
    assertTrue(messageOf(route("target: platform:a", "methods: []")).contains("grants no `methods`"));
    assertTrue(messageOf(route("target: platform:a", "methods:")).contains("grants no `methods`"));
  }

  @Test
  void aMethodIsAnUpperCaseHttpMethodListedOnce() {
    assertTrue(
        messageOf(route("target: platform:a", "methods: [get]")).contains("`get` is not a method"));
    assertTrue(
        messageOf(route("target: platform:a", "methods: [TRACE]")).contains("`TRACE` is not a method"));
    assertTrue(
        messageOf(route("target: platform:a", "methods: [GET, GET]")).contains("listed twice"));
    assertTrue(
        messageOf(route("target: platform:a", "methods: GET")).contains("`methods` is a list"));
  }

  // --- shape -----------------------------------------------------------------------------------

  @Test
  void theShapeIsTheOneShape() {
    assertTrue(messageOf("version: 1\nroutes: hetzner\n").contains("`routes` is a list"));
    assertTrue(messageOf("version: 1\n  - name: x\n").contains("belongs under `routes:`"));
    assertTrue(
        messageOf("version: 1\nroutes:\n\t- name: x\n").contains("a tab in the indentation"));
    assertTrue(
        messageOf("version: 1\nroutes:\n  - name: a\n    target: platform:a\n    methods: [GET]\n"
                + "    - name: b\n")
            .contains("must line up"));
    assertTrue(
        messageOf("version: 1\nroutes:\n  - name: a\n      target: platform:a\n")
            .contains("unexpected indentation"));
    assertTrue(messageOf("version: 1\nroutes:\n  -\n").contains("starts with its first key"));
    assertTrue(messageOf("version: &v 1\n").contains("anchors"));
    assertTrue(
        messageOf("version: 1\nroutes: []\n  - name: a\n").contains("belongs under `routes:`"));
  }

  @Test
  void aRefusalNamesTheLine() {
    String message = messageOf("version: 1\nroutes:\n  - name: a\n    colour: blue\n");
    assertTrue(message.contains("line 4"), message);
  }
}
