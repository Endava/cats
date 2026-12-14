package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.BasePortfolioLinter;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@PortfolioLinter
@Singleton
public class EffectiveSecurityAndScopeDriftPortfolioLinter extends BasePortfolioLinter {
    private static final int MAX_SAMPLE_OPS = 5;
    private static final Set<PathItem.HttpMethod> WRITE_METHODS = Set.of(
            PathItem.HttpMethod.POST, PathItem.HttpMethod.PUT, PathItem.HttpMethod.PATCH, PathItem.HttpMethod.DELETE
    );
    private static final Set<String> PUBLIC_WRITE_SEGMENTS = Set.of(
            "login", "signin", "signup", "register", "token", "oauth", "oauth2", "auth",
            "refresh", "logout", "signout", "webhook", "webhooks", "callback", "callbacks",
            "health", "healthz", "ping", "forgot-password", "reset-password", "verify"
    );
    private static final Set<String> SCOPE_ACTION_TOKENS = Set.of(
            "read", "write", "delete", "create", "update", "admin", "manage",
            "list", "view", "edit", "get", "post", "put", "patch", "execute", "access"
    );
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check effective write-operation authentication coverage, weak auth transport outliers, and OAuth2 scope naming consistency across contracts",
            "Contracts declaring security schemes should enforce authentication on write operations, avoid weak auth transport outliers, and follow a consistent OAuth2 scope taxonomy",
            "Effective write authentication coverage, auth transport posture, and OAuth2 scope conventions are consistent across the portfolio",
            "Effective security posture or OAuth2 scope convention drift detected across portfolio"
    );

    public EffectiveSecurityAndScopeDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, List<String>> writeCoverageVariants = new LinkedHashMap<>();
        Map<String, List<String>> authStrengthVariants = new LinkedHashMap<>();
        Map<String, List<String>> scopeStyleVariants = new LinkedHashMap<>();
        List<String> findings = new ArrayList<>();

        for (LoadedContract contract : portfolio.contracts()) {
            ContractSecurityPosture posture = inspectContract(contract.openApi());
            if (!posture.declaredUnsecuredWrites().isEmpty()) {
                findings.add(formatUnsecuredWrites(contract.name(), posture.declaredUnsecuredWrites()));
            }
            recordIfPresent(writeCoverageVariants, posture.writeCoverage(), contract.name());
            recordIfPresent(authStrengthVariants, posture.authStrength(), contract.name());
            recordIfPresent(scopeStyleVariants, posture.scopeStyle(), contract.name());
        }

        PortfolioDriftFormatter.formatDrift("Write operation authentication coverage", writeCoverageVariants).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("Authentication transport strength", authStrengthVariants).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("OAuth2 scope naming convention", scopeStyleVariants).ifPresent(findings::add);
        reportDrift(data, SPEC, findings);
    }

    private static ContractSecurityPosture inspectContract(OpenAPI openAPI) {
        if (openAPI == null) {
            return new ContractSecurityPosture(List.of(), null, null, null);
        }
        Map<String, SecurityScheme> schemes = openAPI.getComponents() != null && openAPI.getComponents().getSecuritySchemes() != null
                ? openAPI.getComponents().getSecuritySchemes()
                : Map.of();
        String authStrength = classifyAuthStrength(schemes);
        ContractScanAcc acc = new ContractScanAcc(openAPI);

        collectDeclaredOAuthScopes(schemes, acc.scopeStyleCounts);
        collectSecurityRequirementScopes(openAPI.getSecurity(), acc.scopeStyleCounts);
        inspectPaths(acc);

        List<String> declaredUnsecured = schemes.isEmpty() ? List.of() : List.copyOf(acc.unsecuredWrites);
        String writeCoverage = classifyWriteCoverage(acc.totalWrites, acc.securedWrites);
        String scopeStyle = PortfolioDriftFormatter.dominantKey(acc.scopeStyleCounts);
        return new ContractSecurityPosture(declaredUnsecured, writeCoverage, authStrength, scopeStyle);
    }

    private static void inspectPaths(ContractScanAcc acc) {
        if (acc.openAPI.getPaths() == null) {
            return;
        }
        acc.openAPI.getPaths().forEach((path, item) -> {
            if (item == null || item.readOperationsMap() == null) {
                return;
            }
            item.readOperationsMap().forEach((method, op) -> inspectOperation(path, method, op, acc));
        });
    }

    private static void inspectOperation(String path, PathItem.HttpMethod method, Operation op, ContractScanAcc acc) {
        if (method == null || op == null) {
            return;
        }
        collectSecurityRequirementScopes(op.getSecurity(), acc.scopeStyleCounts);
        if (!WRITE_METHODS.contains(method) || isPublicWritePath(path)) {
            return;
        }
        List<SecurityRequirement> effective = op.getSecurity() != null ? op.getSecurity() : acc.openAPI.getSecurity();
        acc.recordWrite(isEffectivelySecured(effective), method.name() + " " + path);
    }

    private static boolean isEffectivelySecured(List<SecurityRequirement> requirements) {
        if (CatsUtil.isEmpty(requirements)) {
            return false;
        }
        boolean hasNonEmpty = false;
        for (SecurityRequirement req : requirements) {
            if (req == null || req.isEmpty()) {
                return false;
            }
            hasNonEmpty = true;
        }
        return hasNonEmpty;
    }

    private static boolean isPublicWritePath(String path) {
        if (StringUtils.isBlank(path)) {
            return false;
        }
        for (String segment : path.toLowerCase(Locale.ROOT).split("/", -1)) {
            if (PUBLIC_WRITE_SEGMENTS.contains(segment)) {
                return true;
            }
        }
        return false;
    }

    private static String classifyWriteCoverage(int totalWrites, int securedWrites) {
        if (totalWrites == 0) {
            return null;
        }
        if (securedWrites == totalWrites) {
            return "all-writes-secured";
        }
        return securedWrites == 0 ? "unsecured-writes" : "partially-secured-writes";
    }

    private static String classifyAuthStrength(Map<String, SecurityScheme> schemes) {
        if (schemes.isEmpty()) {
            return null;
        }
        Set<String> weak = new TreeSet<>();
        for (SecurityScheme scheme : schemes.values()) {
            if (scheme == null || scheme.getType() == null) {
                continue;
            }
            if (scheme.getType() == SecurityScheme.Type.HTTP && "basic".equalsIgnoreCase(scheme.getScheme())) {
                weak.add("http:basic");
            } else if (scheme.getType() == SecurityScheme.Type.APIKEY && scheme.getIn() == SecurityScheme.In.QUERY) {
                weak.add("apiKey:query");
            }
        }
        return weak.isEmpty() ? "modern-auth" : "weak-auth(" + String.join("+", weak) + ")";
    }

    private static void collectDeclaredOAuthScopes(Map<String, SecurityScheme> schemes, Map<String, Integer> counts) {
        for (SecurityScheme scheme : schemes.values()) {
            if (scheme == null || scheme.getType() != SecurityScheme.Type.OAUTH2 || scheme.getFlows() == null) {
                continue;
            }
            OAuthFlows flows = scheme.getFlows();
            tallyFlowScopes(flows.getAuthorizationCode(), counts);
            tallyFlowScopes(flows.getClientCredentials(), counts);
            tallyFlowScopes(flows.getImplicit(), counts);
            tallyFlowScopes(flows.getPassword(), counts);
        }
    }

    private static void tallyFlowScopes(OAuthFlow flow, Map<String, Integer> counts) {
        if (flow == null || flow.getScopes() == null) {
            return;
        }
        flow.getScopes().keySet().forEach(scope -> tallyScopeStyle(scope, counts));
    }

    private static void collectSecurityRequirementScopes(List<SecurityRequirement> requirements, Map<String, Integer> counts) {
        if (CatsUtil.isEmpty(requirements)) {
            return;
        }
        for (SecurityRequirement req : requirements) {
            if (req != null) {
                req.values().stream()
                        .filter(CatsUtil::isNotEmpty)
                        .flatMap(List::stream)
                        .forEach(scope -> tallyScopeStyle(scope, counts));
            }
        }
    }

    static String classifyScopeStyle(String scope) {
        if (StringUtils.isBlank(scope)) {
            return null;
        }
        String trimmed = scope.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("urn:")) {
            return "uri-scoped";
        }
        if (trimmed.indexOf(':') >= 0) {
            return classifyDelimitedScope(trimmed, ":", "colon");
        }
        if (trimmed.indexOf('.') >= 0) {
            return classifyDelimitedScope(trimmed, "\\.", "dot");
        }
        if (trimmed.indexOf('/') >= 0) {
            return "slash-delimited";
        }
        if (trimmed.indexOf('_') >= 0) {
            return "underscore-delimited";
        }
        return trimmed.indexOf('-') >= 0 ? "hyphen-delimited" : null;
    }

    private static String classifyDelimitedScope(String scope, String splitRegex, String delimiterName) {
        String[] parts = scope.split(splitRegex, -1);
        if (parts.length == 2) {
            boolean firstAction = SCOPE_ACTION_TOKENS.contains(parts[0].toLowerCase(Locale.ROOT));
            boolean secondAction = SCOPE_ACTION_TOKENS.contains(parts[1].toLowerCase(Locale.ROOT));
            if (firstAction && !secondAction) {
                return "action" + delimiterChar(delimiterName) + "resource";
            }
            if (secondAction && !firstAction) {
                return "resource" + delimiterChar(delimiterName) + "action";
            }
        }
        return delimiterName + "-delimited";
    }

    private static String delimiterChar(String delimiterName) {
        return "colon".equals(delimiterName) ? ":" : ".";
    }

    private static void tallyScopeStyle(String scope, Map<String, Integer> counts) {
        String style = classifyScopeStyle(scope);
        if (style != null) {
            counts.merge(style, 1, Integer::sum);
        }
    }

    private static String formatUnsecuredWrites(String contractName, List<String> ops) {
        List<String> sorted = ops.stream().distinct().sorted().toList();
        String sample = sorted.size() <= MAX_SAMPLE_OPS
                ? sorted.toString()
                : "%s (+%d more)".formatted(sorted.subList(0, MAX_SAMPLE_OPS), sorted.size() - MAX_SAMPLE_OPS);
        return "Contract '%s' declares securitySchemes but leaves %d write operation(s) effectively unsecured: %s"
                .formatted(contractName, sorted.size(), sample);
    }

    private static void recordIfPresent(Map<String, List<String>> map, String variant, String contractName) {
        if (variant != null) {
            map.computeIfAbsent(variant, _ -> new ArrayList<>()).add(contractName);
        }
    }

    private static final class ContractScanAcc {
        private final OpenAPI openAPI;
        private final List<String> unsecuredWrites = new ArrayList<>();
        private final Map<String, Integer> scopeStyleCounts = new LinkedHashMap<>();
        private int totalWrites;
        private int securedWrites;

        private ContractScanAcc(OpenAPI openAPI) {
            this.openAPI = openAPI;
        }

        private void recordWrite(boolean secured, String opLabel) {
            totalWrites++;
            if (secured) {
                securedWrites++;
            } else {
                unsecuredWrites.add(opLabel);
            }
        }
    }

    private record ContractSecurityPosture(List<String> declaredUnsecuredWrites, String writeCoverage,
                                           String authStrength, String scopeStyle) {
    }

    @Override
    public String description() {
        return "detects declared-but-unapplied write authentication, weak auth transport outliers, and OAuth2 scope naming convention drift across contracts";
    }
}
