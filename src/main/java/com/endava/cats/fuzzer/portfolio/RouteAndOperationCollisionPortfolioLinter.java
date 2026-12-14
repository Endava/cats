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
import io.swagger.v3.oas.models.servers.Server;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

@PortfolioLinter
@Singleton
public class RouteAndOperationCollisionPortfolioLinter extends BasePortfolioLinter {
    private static final Pattern TEMPLATE_VAR = Pattern.compile("\\{[^/]+}");
    private static final Pattern LOCAL_HOST = Pattern.compile(
            "^(?:localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0|\\[::1])$", Pattern.CASE_INSENSITIVE
    );
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that HTTP routes, path templates, and operationIds do not collide across contracts in the portfolio",
            "Contracts in the portfolio must expose unique (HTTP method, path) routes, unambiguous path templates, and globally unique operationIds",
            "No route, path template, or operationId collisions detected across the portfolio",
            "Cross-contract route or operationId collisions detected across portfolio"
    );

    public RouteAndOperationCollisionPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        CollisionScanState state = new CollisionScanState();
        for (LoadedContract contract : portfolio.contracts()) {
            collectContractRoutes(contract, state);
        }

        List<String> findings = new ArrayList<>();
        appendExactRouteCollisions(state.routeOccurrences(), findings);
        appendAmbiguousRouteCollisions(state.routesByMethodAndDepth(), findings);
        appendOperationIdCollisions(state.opIdOccurrences(), findings);
        reportDrift(data, SPEC, findings);
    }

    private static void collectContractRoutes(LoadedContract contract, CollisionScanState state) {
        OpenAPI openAPI = contract.openApi();
        if (openAPI == null || openAPI.getPaths() == null) {
            return;
        }
        ParsedServer primaryServer = resolvePrimaryServer(openAPI.getServers());
        ContractRouteContext ctx = new ContractRouteContext(contract.name(), primaryServer.host(), primaryServer.basePath());
        openAPI.getPaths().forEach((rawPath, item) -> collectPathItem(ctx, rawPath, item, state));
    }

    private static void collectPathItem(ContractRouteContext ctx, String rawPath, PathItem item, CollisionScanState state) {
        if (StringUtils.isBlank(rawPath) || item == null || item.readOperationsMap() == null) {
            return;
        }
        String effectiveRaw = joinBaseAndPath(ctx.basePath(), rawPath);
        String normalizedPath = normalizePath(effectiveRaw);
        List<String> segments = splitSegments(effectiveRaw);

        item.readOperationsMap().forEach((httpMethod, op) -> {
            if (httpMethod != null && op != null) {
                recordOperation(new RouteEntry(ctx.contractName(), httpMethod.name(), effectiveRaw, segments),
                        new RouteKey(ctx.host(), httpMethod.name(), normalizedPath), op, state);
            }
        });
    }

    private static void recordOperation(RouteEntry entry, RouteKey routeKey, Operation op, CollisionScanState state) {
        state.routeOccurrences()
                .computeIfAbsent(routeKey, _ -> new TreeMap<>())
                .computeIfAbsent(entry.contract(), _ -> new TreeSet<>())
                .add(entry.rawPath());
        if (!entry.segments().isEmpty()) {
            String bucketKey = routeKey.host() + "|" + entry.method() + ":" + entry.segments().size();
            state.routesByMethodAndDepth()
                    .computeIfAbsent(bucketKey, _ -> new ArrayList<>())
                    .add(entry);
        }
        if (StringUtils.isNotBlank(op.getOperationId())) {
            state.opIdOccurrences()
                    .computeIfAbsent(op.getOperationId().trim(), _ -> new TreeMap<>())
                    .computeIfAbsent(entry.contract(), _ -> new TreeSet<>())
                    .add(entry.method() + " " + entry.rawPath());
        }
    }

    private static void appendExactRouteCollisions(Map<RouteKey, Map<String, Set<String>>> routeOccurrences,
                                                   List<String> findings) {
        routeOccurrences.forEach((key, contractToPaths) -> {
            if (contractToPaths.size() < 2) {
                return;
            }
            List<String> contracts = new ArrayList<>(contractToPaths.keySet());
            String variants = formatContractPaths(contractToPaths);
            findings.add("Route collision on '%s %s' across %d contracts %s (%s)"
                    .formatted(key.method(), key.normalizedPath(), contracts.size(),
                            PortfolioDriftFormatter.formatContractList(contracts), variants));
        });
    }

    private static void appendAmbiguousRouteCollisions(Map<String, List<RouteEntry>> routesByMethodAndDepth,
                                                       List<String> findings) {
        Set<String> reportedPairs = new LinkedHashSet<>();
        for (List<RouteEntry> group : routesByMethodAndDepth.values()) {
            for (int i = 0; i < group.size(); i++) {
                for (int j = i + 1; j < group.size(); j++) {
                    checkAmbiguousPair(group.get(i), group.get(j), reportedPairs, findings);
                }
            }
        }
    }

    private static void checkAmbiguousPair(RouteEntry first, RouteEntry second,
                                           Set<String> reportedPairs, List<String> findings) {
        if (first.contract().equals(second.contract())
                || !areMutuallyAmbiguous(first.segments(), second.segments())) {
            return;
        }
        String a = first.contract() + ":" + first.rawPath();
        String b = second.contract() + ":" + second.rawPath();
        String pairKey = a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
        if (reportedPairs.add(first.method() + "|" + pairKey)) {
            findings.add("Ambiguous cross-contract routes on %s: '%s' (%s) vs '%s' (%s)"
                    .formatted(first.method(), first.rawPath(), first.contract(), second.rawPath(), second.contract()));
        }
    }

    private static void appendOperationIdCollisions(Map<String, Map<String, Set<String>>> opIdOccurrences,
                                                    List<String> findings) {
        opIdOccurrences.forEach((opId, contractToOps) -> {
            if (contractToOps.size() < 2) {
                return;
            }
            List<String> contracts = new ArrayList<>(contractToOps.keySet());
            String locations = formatContractPaths(contractToOps);
            findings.add("Duplicate operationId '%s' across %d contracts %s (%s)"
                    .formatted(opId, contracts.size(),
                            PortfolioDriftFormatter.formatContractList(contracts), locations));
        });
    }

    private static String formatContractPaths(Map<String, Set<String>> contractToItems) {
        List<String> parts = new ArrayList<>();
        contractToItems.forEach((contract, items) -> parts.add(contract + ": " + String.join(", ", items)));
        return String.join("; ", parts);
    }

    static boolean areMutuallyAmbiguous(List<String> first, List<String> second) {
        if (first.isEmpty() || first.size() != second.size()) {
            return false;
        }
        boolean firstMoreConcrete = false;
        boolean secondMoreConcrete = false;
        for (int i = 0; i < first.size(); i++) {
            boolean firstTpl = isTemplate(first.get(i));
            boolean secondTpl = isTemplate(second.get(i));
            if (!firstTpl && !secondTpl && !first.get(i).equals(second.get(i))) {
                return false;
            }
            firstMoreConcrete |= !firstTpl && secondTpl;
            secondMoreConcrete |= firstTpl && !secondTpl;
        }
        return firstMoreConcrete && secondMoreConcrete;
    }

    static ParsedServer resolvePrimaryServer(List<Server> servers) {
        if (CatsUtil.isEmpty(servers)) {
            return ParsedServer.EMPTY;
        }
        ParsedServer fallback = null;
        for (Server server : servers) {
            if (server == null || StringUtils.isBlank(server.getUrl())) {
                continue;
            }
            ParsedServer parsed = parseServerUrl(server.getUrl());
            if (fallback == null) {
                fallback = parsed;
            }
            if (!parsed.local()) {
                return parsed;
            }
        }
        return fallback != null ? fallback : ParsedServer.EMPTY;
    }

    private static ParsedServer parseServerUrl(String rawUrl) {
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("/")) {
            return new ParsedServer("", stripTrailingSlash(stripQueryAndFragment(trimmed)), false);
        }
        String sanitized = TEMPLATE_VAR.matcher(trimmed).replaceAll("placeholder");
        try {
            URI uri = URI.create(sanitized);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean local = !host.isEmpty() && LOCAL_HOST.matcher(host).matches();
            String effectiveHost = local || hostHasTemplate(trimmed) ? "" : host;
            String path = uri.getPath();
            String basePath = StringUtils.isBlank(path) || "/".equals(path)
                    ? ""
                    : stripTrailingSlash(restorePathTemplates(trimmed, path));
            return new ParsedServer(effectiveHost, basePath, local);
        } catch (IllegalArgumentException _) {
            return ParsedServer.EMPTY;
        }
    }

    private static boolean hostHasTemplate(String originalUrl) {
        int schemeIdx = originalUrl.indexOf("://");
        if (schemeIdx < 0) {
            return false;
        }
        int authorityStart = schemeIdx + 3;
        int pathStart = originalUrl.indexOf('/', authorityStart);
        String authority = pathStart >= 0 ? originalUrl.substring(authorityStart, pathStart) : originalUrl.substring(authorityStart);
        return authority.contains("{");
    }

    private static String restorePathTemplates(String originalUrl, String parsedPath) {
        int schemeIdx = originalUrl.indexOf("://");
        int pathStart = schemeIdx >= 0 ? originalUrl.indexOf('/', schemeIdx + 3) : originalUrl.indexOf('/');
        if (pathStart < 0) {
            return parsedPath;
        }
        return stripQueryAndFragment(originalUrl.substring(pathStart));
    }

    private static String joinBaseAndPath(String basePath, String rawPath) {
        String cleanPath = stripQueryAndFragment(rawPath.trim());
        if (!cleanPath.startsWith("/")) {
            cleanPath = "/" + cleanPath;
        }
        if (StringUtils.isBlank(basePath)) {
            return cleanPath;
        }
        String combined = stripTrailingSlash(basePath) + cleanPath;
        return combined.replaceAll("/{2,}", "/");
    }

    private static String normalizePath(String path) {
        String stripped = stripTrailingSlash(stripQueryAndFragment(path));
        return TEMPLATE_VAR.matcher(stripped).replaceAll("{}").toLowerCase(Locale.ROOT);
    }

    private static List<String> splitSegments(String path) {
        String clean = stripQueryAndFragment(path);
        List<String> segments = new ArrayList<>();
        for (String seg : clean.split("/", -1)) {
            if (!seg.isEmpty()) {
                segments.add(isTemplate(seg) ? "{}" : seg.toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(segments);
    }

    private static String stripQueryAndFragment(String path) {
        int end = path.length();
        int queryIdx = path.indexOf('?');
        if (queryIdx >= 0) {
            end = Math.min(end, queryIdx);
        }
        int hashIdx = path.indexOf('#');
        if (hashIdx >= 0) {
            end = Math.min(end, hashIdx);
        }
        return path.substring(0, end);
    }

    private static String stripTrailingSlash(String path) {
        String result = path;
        while (result.length() > 1 && result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static boolean isTemplate(String segment) {
        return segment.startsWith("{") && segment.endsWith("}");
    }

    private record ContractRouteContext(String contractName, String host, String basePath) {
    }

    private record RouteKey(String host, String method, String normalizedPath) implements Comparable<RouteKey> {
        @Override
        public int compareTo(RouteKey other) {
            int cmp = this.host.compareTo(other.host);
            if (cmp != 0) {
                return cmp;
            }
            cmp = this.normalizedPath.compareTo(other.normalizedPath);
            return cmp != 0 ? cmp : this.method.compareTo(other.method);
        }
    }

    private record RouteEntry(String contract, String method, String rawPath, List<String> segments) {
    }

    private record CollisionScanState(
            Map<RouteKey, Map<String, Set<String>>> routeOccurrences,
            Map<String, List<RouteEntry>> routesByMethodAndDepth,
            Map<String, Map<String, Set<String>>> opIdOccurrences) {
        CollisionScanState() {
            this(new TreeMap<>(), new TreeMap<>(), new TreeMap<>());
        }
    }

    record ParsedServer(String host, String basePath, boolean local) {
        static final ParsedServer EMPTY = new ParsedServer("", "", false);
    }

    @Override
    public String description() {
        return "detects duplicate HTTP routes, mutually ambiguous path templates, and colliding operationIds across contracts in a portfolio";
    }
}
