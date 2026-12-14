package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.servers.ServerVariable;
import io.swagger.v3.oas.models.tags.Tag;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Linter
@Singleton
public class SecurityTransportAndAuthHygieneLinter extends BaseLinter {
    private static final Set<PathItem.HttpMethod> WRITE_METHODS = Set.of(
            PathItem.HttpMethod.POST, PathItem.HttpMethod.PUT, PathItem.HttpMethod.PATCH, PathItem.HttpMethod.DELETE
    );
    private static final Pattern UNSAFE_MARKDOWN_PATTERN = Pattern.compile(
            "<\\s*script\\b|\\beval\\s*\\(|javascript\\s*:", Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LOCAL_HTTP_HOST = Pattern.compile(
            "^http://(?:localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0|\\[::1])(?:[:/]|$)", Pattern.CASE_INSENSITIVE
    );

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    public SecurityTransportAndAuthHygieneLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check transport security (HTTPS), authentication scheme hygiene, OAuth2 scopes, anonymous write fallbacks, and unsafe Markdown");
        testCaseListener.addExpectedResult(log, "Servers and auth URLs should use HTTPS, auth schemes/flows should be secure, OAuth2 scopes should be defined, write operations should not allow anonymous fallbacks, and descriptions should avoid executable Markdown");
        super.addDefaultsForPathAgnosticFuzzers();

        OpenAPI openAPI = data.getOpenApi();
        if (openAPI == null) {
            testCaseListener.skipTest(log, "OpenAPI specification not available");
            return;
        }

        SecurityScanState state = new SecurityScanState(openAPI);
        checkServers("Global server", openAPI.getServers(), state.violations());
        inspectSecuritySchemes(state);
        checkSecurityScopes("Global security", openAPI.getSecurity(), state);
        inspectPaths(state);
        inspectMetadataMarkdown(state);

        if (state.violations().isEmpty()) {
            testCaseListener.reportResultInfo(log, data, "Transport, authentication schemes, OAuth scopes, and Markdown descriptions satisfy security hygiene");
        } else {
            testCaseListener.reportResultWarn(log, data, "Security transport or authentication hygiene issues detected", String.join("\n", state.violations()));
        }
    }

    private static void inspectSecuritySchemes(SecurityScanState state) {
        OpenAPI openAPI = state.openAPI();
        if (openAPI.getComponents() == null || openAPI.getComponents().getSecuritySchemes() == null) {
            return;
        }
        openAPI.getComponents().getSecuritySchemes().forEach((name, scheme) -> inspectSingleScheme(name, scheme, state));
    }

    private static void inspectSingleScheme(String name, SecurityScheme scheme, SecurityScanState state) {
        if (scheme == null || scheme.getType() == null) {
            return;
        }
        if (scheme.getType() == SecurityScheme.Type.HTTP && "basic".equalsIgnoreCase(scheme.getScheme())) {
            state.violations().add("Security scheme '%s' uses HTTP Basic authentication; prefer Bearer JWT or OAuth2".formatted(name));
        }
        if (scheme.getType() == SecurityScheme.Type.APIKEY && scheme.getIn() == SecurityScheme.In.QUERY) {
            state.violations().add("Security scheme '%s' passes an API key in the URL query string; move it to a header".formatted(name));
        }
        if (scheme.getType() == SecurityScheme.Type.OPENIDCONNECT && isInsecureHttpUrl(scheme.getOpenIdConnectUrl())) {
            state.violations().add("Security scheme '%s' openIdConnectUrl '%s' uses insecure HTTP instead of HTTPS".formatted(name, scheme.getOpenIdConnectUrl()));
        }
        if (scheme.getType() == SecurityScheme.Type.OAUTH2) {
            state.oauthScopes().put(name, inspectOAuth2Flows(name, scheme.getFlows(), state.violations()));
        }
    }

    private static Set<String> inspectOAuth2Flows(String schemeName, OAuthFlows flows, Set<String> violations) {
        Set<String> declaredScopes = new LinkedHashSet<>();
        if (flows == null) {
            return declaredScopes;
        }
        if (flows.getImplicit() != null) {
            violations.add("OAuth2 scheme '%s' enables the deprecated 'implicit' flow; use 'authorizationCode' with PKCE".formatted(schemeName));
            collectFlowDetails(schemeName + ".implicit", flows.getImplicit(), declaredScopes, violations);
        }
        if (flows.getPassword() != null) {
            violations.add("OAuth2 scheme '%s' enables the deprecated 'password' flow".formatted(schemeName));
            collectFlowDetails(schemeName + ".password", flows.getPassword(), declaredScopes, violations);
        }
        collectFlowDetails(schemeName + ".clientCredentials", flows.getClientCredentials(), declaredScopes, violations);
        collectFlowDetails(schemeName + ".authorizationCode", flows.getAuthorizationCode(), declaredScopes, violations);
        return declaredScopes;
    }

    private static void collectFlowDetails(String flowLabel, OAuthFlow flow, Set<String> declaredScopes, Set<String> violations) {
        if (flow == null) {
            return;
        }
        if (flow.getScopes() != null) {
            declaredScopes.addAll(flow.getScopes().keySet());
        }
        checkAuthUrl(flowLabel + " authorizationUrl", flow.getAuthorizationUrl(), violations);
        checkAuthUrl(flowLabel + " tokenUrl", flow.getTokenUrl(), violations);
        checkAuthUrl(flowLabel + " refreshUrl", flow.getRefreshUrl(), violations);
    }

    private static void checkAuthUrl(String fieldLabel, String url, Set<String> violations) {
        if (isInsecureHttpUrl(url)) {
            violations.add("OAuth2 %s '%s' uses insecure HTTP instead of HTTPS".formatted(fieldLabel, url));
        }
    }

    private static void inspectPaths(SecurityScanState state) {
        if (state.openAPI().getPaths() == null) {
            return;
        }
        state.openAPI().getPaths().forEach((path, pathItem) -> inspectPathItem(path, pathItem, state));
    }

    private static void inspectPathItem(String path, PathItem pathItem, SecurityScanState state) {
        if (pathItem == null) {
            return;
        }
        checkServers("Path '%s' server".formatted(path), pathItem.getServers(), state.violations());
        if (pathItem.readOperationsMap() == null) {
            return;
        }
        pathItem.readOperationsMap().forEach((method, op) -> inspectOperation(path, method, pathItem, state));
    }

    private static void inspectOperation(String path, PathItem.HttpMethod method, PathItem pathItem, SecurityScanState state) {
        Operation op = pathItem.readOperationsMap().get(method);
        if (op == null) {
            return;
        }
        String opLabel = method.name() + " " + path;
        checkServers("Operation '%s' server".formatted(opLabel), op.getServers(), state.violations());

        List<SecurityRequirement> effectiveSecurity = op.getSecurity() != null ? op.getSecurity() : state.openAPI().getSecurity();
        checkSecurityScopes(opLabel, op.getSecurity(), state);
        if (WRITE_METHODS.contains(method) && hasAnonymousFallback(effectiveSecurity)) {
            state.violations().add("Write operation %s allows an anonymous security fallback ({}) alongside authenticated schemes".formatted(opLabel));
        }
        inspectOperationMarkdown(opLabel, pathItem, op, state);
    }

    private static void inspectOperationMarkdown(String opLabel, PathItem pathItem, Operation op, SecurityScanState state) {
        checkMarkdown(opLabel + " summary", op.getSummary(), state.violations());
        checkMarkdown(opLabel + " description", op.getDescription(), state.violations());
        for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(pathItem, op, state.openAPI())) {
            checkMarkdown("Parameter '%s' of %s".formatted(param.getName(), opLabel), param.getDescription(), state.violations());
        }
        if (op.getResponses() != null) {
            op.getResponses().forEach((code, rawResp) -> {
                ApiResponse resp = OpenApiUtils.resolveApiResponse(rawResp, state.openAPI());
                if (resp != null) {
                    checkMarkdown("Response %s of %s".formatted(code, opLabel), resp.getDescription(), state.violations());
                }
            });
        }
    }

    private static void checkSecurityScopes(String location, List<SecurityRequirement> requirements, SecurityScanState state) {
        if (CatsUtil.isEmpty(requirements) || state.oauthScopes().isEmpty()) {
            return;
        }
        for (SecurityRequirement req : requirements) {
            if (req != null) {
                req.forEach((schemeName, scopes) -> checkSchemeScopes(location, schemeName, scopes, state));
            }
        }
    }

    private static void checkSchemeScopes(String location, String schemeName, List<String> requestedScopes, SecurityScanState state) {
        Set<String> declared = state.oauthScopes().get(schemeName);
        if (declared == null || CatsUtil.isEmpty(requestedScopes)) {
            return;
        }
        for (String scope : requestedScopes) {
            if (!declared.contains(scope)) {
                state.violations().add("%s references undefined OAuth2 scope '%s' on scheme '%s'".formatted(location, scope, schemeName));
            }
        }
    }

    private static boolean hasAnonymousFallback(List<SecurityRequirement> requirements) {
        if (requirements == null || requirements.size() < 2) {
            return false;
        }
        boolean hasEmpty = requirements.stream().anyMatch(req -> req != null && req.isEmpty());
        boolean hasNonEmpty = requirements.stream().anyMatch(req -> req != null && !req.isEmpty());
        return hasEmpty && hasNonEmpty;
    }

    private static void checkServers(String context, List<Server> servers, Set<String> violations) {
        if (CatsUtil.isEmpty(servers)) {
            return;
        }
        for (Server server : servers) {
            if (server == null) {
                continue;
            }
            if (isInsecureHttpUrl(server.getUrl()) || hasInsecureProtocolVariable(server)) {
                violations.add("%s URL '%s' uses insecure HTTP instead of HTTPS".formatted(context, server.getUrl()));
            }
        }
    }

    private static boolean hasInsecureProtocolVariable(Server server) {
        String url = server.getUrl();
        if (StringUtils.isBlank(url) || !url.startsWith("{") || server.getVariables() == null) {
            return false;
        }
        int close = url.indexOf('}');
        if (close <= 1 || !url.startsWith("://", close + 1)) {
            return false;
        }
        if (LOCAL_HTTP_HOST.matcher("http://" + url.substring(close + 4)).find()) {
            return false;
        }
        ServerVariable variable = server.getVariables().get(url.substring(1, close));
        if (variable == null) {
            return false;
        }
        return "http".equalsIgnoreCase(variable.getDefault())
                || (variable.getEnum() != null && variable.getEnum().stream().anyMatch("http"::equalsIgnoreCase));
    }

    private static void inspectMetadataMarkdown(SecurityScanState state) {
        OpenAPI openAPI = state.openAPI();
        if (openAPI.getInfo() != null) {
            checkMarkdown("info.title", openAPI.getInfo().getTitle(), state.violations());
            checkMarkdown("info.description", openAPI.getInfo().getDescription(), state.violations());
        }
        if (openAPI.getTags() != null) {
            for (Tag tag : openAPI.getTags()) {
                if (tag != null) {
                    checkMarkdown("Tag '%s' description".formatted(tag.getName()), tag.getDescription(), state.violations());
                }
            }
        }
        SchemaWalker.walk(openAPI, (loc, schema) -> {
            if (schema != null) {
                checkMarkdown("Schema '%s' description".formatted(loc.fqn()), schema.getDescription(), state.violations());
            }
        });
    }

    private static void checkMarkdown(String location, String text, Set<String> violations) {
        if (StringUtils.isNotBlank(text) && UNSAFE_MARKDOWN_PATTERN.matcher(text).find()) {
            violations.add("%s contains potentially unsafe executable Markdown (<script>, eval(), or javascript:)".formatted(location));
        }
    }

    static boolean isInsecureHttpUrl(String url) {
        if (StringUtils.isBlank(url)) {
            return false;
        }
        String trimmed = url.trim();
        if (!trimmed.toLowerCase(Locale.ROOT).startsWith("http://")) {
            return false;
        }
        return !LOCAL_HTTP_HOST.matcher(trimmed).find();
    }

    private record SecurityScanState(OpenAPI openAPI, Map<String, Set<String>> oauthScopes, Set<String> violations) {
        SecurityScanState(OpenAPI openAPI) {
            this(openAPI, new LinkedHashMap<>(), new LinkedHashSet<>());
        }
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "security-transport-and-auth-hygiene-linter";
    }

    @Override
    public String description() {
        return "checks HTTPS transport on servers and auth URLs, insecure auth schemes and OAuth2 flows, undefined OAuth2 scopes, anonymous write fallbacks, and unsafe Markdown content";
    }
}
