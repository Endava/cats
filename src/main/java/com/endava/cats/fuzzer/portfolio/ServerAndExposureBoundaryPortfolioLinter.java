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
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.servers.ServerVariable;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

@PortfolioLinter
@Singleton
public class ServerAndExposureBoundaryPortfolioLinter extends BasePortfolioLinter {
    private static final int MAX_SAMPLE_ROUTES = 5;
    private static final Pattern TEMPLATE_VAR = Pattern.compile("\\{[^/]+}");
    private static final Pattern LOCAL_HOST = Pattern.compile(
            "^(?:localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0|\\[::1])$", Pattern.CASE_INSENSITIVE
    );
    private static final Pattern INTERNAL_HOST = Pattern.compile(
            ".*\\.(?:internal|local|localhost|svc|svc\\.cluster\\.local|cluster\\.local|corp|lan|intranet)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Set<String> INTERNAL_ROUTE_SEGMENTS = Set.of(
            "internal", "_internal", "admin", "actuator", "debug", "metrics",
            "private", "swagger", "graphiql", "pprof", "jolokia"
    );
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check server transport schemes, non-production/internal server URL leaks, gateway host consistency, and internal route exposure boundaries across contracts",
            "Contracts should follow a consistent server transport and gateway topology without leaking non-production server URLs or internal/operational routes",
            "Server URLs, gateway hosts, and route exposure boundaries are consistent across the portfolio",
            "Server topology or exposure boundary drift detected across portfolio"
    );

    public ServerAndExposureBoundaryPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        ExposureScanState state = new ExposureScanState();
        for (LoadedContract contract : portfolio.contracts()) {
            ContractExposure exp = inspectContract(contract.openApi());
            if (exp != null) {
                state.recordContract(contract.name(), exp);
            }
        }

        List<String> findings = new ArrayList<>();
        PortfolioDriftFormatter.formatDrift("Server URL transport convention", state.transportVariants).ifPresent(findings::add);
        if (state.hasPublicHttpsContract) {
            appendLeakedServerFindings(state.leakedServerUrlsByContract, findings);
        }
        appendGatewayHostDrift(state.hostVariants, findings);
        appendInternalRouteExposureFindings(state.exposureVariants, state.internalRoutesByContract, findings);
        reportDrift(data, SPEC, findings);
    }

    private static ContractExposure inspectContract(OpenAPI openAPI) {
        if (openAPI == null) {
            return null;
        }
        ServerSummary serverSummary = inspectServers(openAPI.getServers());
        List<String> internalRoutes = findInternalRoutes(openAPI);
        String exposure = openAPI.getPaths() == null || openAPI.getPaths().isEmpty()
                ? null
                : (internalRoutes.isEmpty() ? "public-routes-only" : "exposes-internal-routes");
        return new ContractExposure(serverSummary, new RouteExposure(exposure, internalRoutes));
    }

    private static ServerSummary inspectServers(List<Server> servers) {
        if (CatsUtil.isEmpty(servers)) {
            return new ServerSummary("missing-servers", null, false, List.of());
        }
        Set<String> transports = new TreeSet<>();
        Set<String> leakedUrls = new TreeSet<>();
        String primaryPublicHost = null;
        boolean hasPublicHttps = false;

        for (Server server : servers) {
            if (server == null || StringUtils.isBlank(server.getUrl())) {
                continue;
            }
            ClassifiedServer classified = classifyServer(server);
            transports.add(classified.transport());
            if (classified.leakReason() != null) {
                leakedUrls.add(classified.url() + " (" + classified.leakReason() + ")");
            } else if ("https".equals(classified.transport())) {
                hasPublicHttps = true;
                if (primaryPublicHost == null && classified.host() != null) {
                    primaryPublicHost = classified.host();
                }
            }
        }
        String transport = transports.isEmpty() ? "missing-servers" : resolveDominantTransport(transports);
        return new ServerSummary(transport, primaryPublicHost, hasPublicHttps, List.copyOf(leakedUrls));
    }

    private static String resolveDominantTransport(Set<String> transports) {
        if (transports.contains("https") && transports.size() == 1) {
            return "https";
        }
        if (transports.contains("http") && !transports.contains("https")) {
            return "http";
        }
        return String.join("+", transports);
    }

    private static ClassifiedServer classifyServer(Server server) {
        String raw = server.getUrl().trim();
        if (raw.startsWith("/")) {
            return new ClassifiedServer(raw, "relative", null, null);
        }
        if (hasInsecureProtocolVariable(server)) {
            return new ClassifiedServer(raw, "http", null, "http protocol variable");
        }
        String sanitized = sanitizeServerUrl(server, raw);
        try {
            URI uri = URI.create(sanitized);
            String scheme = uri.getScheme() == null ? "relative" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
            String leakReason = detectLeakReason(scheme, host);
            String publicHost = (host != null && leakReason == null && !hostHasTemplate(raw)) ? host : null;
            return new ClassifiedServer(raw, scheme, publicHost, leakReason);
        } catch (IllegalArgumentException _) {
            return new ClassifiedServer(raw, "unparseable", null, null);
        }
    }

    private static String sanitizeServerUrl(Server server, String raw) {
        String resolved = resolveProtocolVariableDefault(server, raw);
        return TEMPLATE_VAR.matcher(resolved).replaceAll("placeholder");
    }

    private static String resolveProtocolVariableDefault(Server server, String raw) {
        if (!raw.startsWith("{") || server.getVariables() == null) {
            return raw;
        }
        int close = raw.indexOf('}');
        if (close <= 1 || !raw.startsWith("://", close + 1)) {
            return raw;
        }
        ServerVariable variable = server.getVariables().get(raw.substring(1, close));
        if (variable == null || StringUtils.isBlank(variable.getDefault())) {
            return raw;
        }
        return variable.getDefault().trim() + raw.substring(close + 1);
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

    private static String detectLeakReason(String scheme, String host) {
        if (host != null && LOCAL_HOST.matcher(host).matches()) {
            return "localhost";
        }
        if (host != null && INTERNAL_HOST.matcher(host).matches()) {
            return "internal DNS";
        }
        if ("http".equals(scheme)) {
            return "insecure http";
        }
        return null;
    }

    private static boolean hasInsecureProtocolVariable(Server server) {
        String url = server.getUrl().trim();
        if (!url.startsWith("{") || server.getVariables() == null) {
            return false;
        }
        int close = url.indexOf('}');
        if (close <= 1 || !url.startsWith("://", close + 1)) {
            return false;
        }
        ServerVariable variable = server.getVariables().get(url.substring(1, close));
        if (variable == null) {
            return false;
        }
        return "http".equalsIgnoreCase(variable.getDefault())
                || (variable.getEnum() != null && variable.getEnum().stream().anyMatch("http"::equalsIgnoreCase));
    }

    private static List<String> findInternalRoutes(OpenAPI openAPI) {
        if (openAPI.getPaths() == null) {
            return List.of();
        }
        Set<String> matched = new TreeSet<>();
        for (String path : openAPI.getPaths().keySet()) {
            if (isInternalRoute(path)) {
                matched.add(path);
            }
        }
        return List.copyOf(matched);
    }

    private static boolean isInternalRoute(String path) {
        if (StringUtils.isBlank(path)) {
            return false;
        }
        int queryIdx = path.indexOf('?');
        String cleanPath = queryIdx >= 0 ? path.substring(0, queryIdx) : path;
        for (String seg : cleanPath.toLowerCase(Locale.ROOT).split("/", -1)) {
            if (INTERNAL_ROUTE_SEGMENTS.contains(seg)) {
                return true;
            }
        }
        return false;
    }

    private static void appendLeakedServerFindings(Map<String, List<String>> leakedByContract, List<String> findings) {
        leakedByContract.forEach((contract, urls) -> findings.add(
                "Contract '%s' declares non-production or insecure server URL(s) alongside HTTPS portfolio contracts: %s"
                        .formatted(contract, urls)));
    }

    private static void appendGatewayHostDrift(Map<String, List<String>> hostVariants, List<String> findings) {
        boolean hasSharedGatewayHost = hostVariants.values().stream().anyMatch(contracts -> contracts.size() >= 2);
        if (!hasSharedGatewayHost) {
            return;
        }
        PortfolioDriftFormatter.formatDrift("Server gateway host", hostVariants).ifPresent(findings::add);
    }

    private static void appendInternalRouteExposureFindings(Map<String, List<String>> exposureVariants,
                                                            Map<String, List<String>> internalRoutesByContract,
                                                            List<String> findings) {
        if (exposureVariants.size() <= 1) {
            return;
        }
        PortfolioDriftFormatter.formatDrift("Internal/operational route exposure", exposureVariants).ifPresent(findings::add);
        internalRoutesByContract.forEach((contract, routes) -> {
            String sample = routes.size() <= MAX_SAMPLE_ROUTES
                    ? routes.toString()
                    : "%s (+%d more)".formatted(routes.subList(0, MAX_SAMPLE_ROUTES), routes.size() - MAX_SAMPLE_ROUTES);
            findings.add("Contract '%s' exposes internal/operational path(s): %s".formatted(contract, sample));
        });
    }

    private static final class ExposureScanState {
        private final Map<String, List<String>> transportVariants = new LinkedHashMap<>();
        private final Map<String, List<String>> hostVariants = new LinkedHashMap<>();
        private final Map<String, List<String>> leakedServerUrlsByContract = new LinkedHashMap<>();
        private final Map<String, List<String>> exposureVariants = new LinkedHashMap<>();
        private final Map<String, List<String>> internalRoutesByContract = new LinkedHashMap<>();
        private boolean hasPublicHttpsContract;

        private void recordContract(String contractName, ContractExposure exp) {
            ServerSummary srv = exp.server();
            RouteExposure routes = exp.routes();
            hasPublicHttpsContract |= srv.hasPublicHttps();
            addVariant(transportVariants, srv.transport(), contractName);
            if (srv.publicHost() != null) {
                addVariant(hostVariants, srv.publicHost(), contractName);
            }
            if (!srv.leakedUrls().isEmpty()) {
                leakedServerUrlsByContract.put(contractName, srv.leakedUrls());
            }
            if (routes.exposure() != null) {
                addVariant(exposureVariants, routes.exposure(), contractName);
            }
            if (!routes.internalRoutes().isEmpty()) {
                internalRoutesByContract.put(contractName, routes.internalRoutes());
            }
        }

        private static void addVariant(Map<String, List<String>> map, String key, String contractName) {
            map.computeIfAbsent(key, _ -> new ArrayList<>()).add(contractName);
        }
    }

    private record ClassifiedServer(String url, String transport, String host, String leakReason) {
    }

    private record ServerSummary(String transport, String publicHost, boolean hasPublicHttps, List<String> leakedUrls) {
    }

    private record RouteExposure(String exposure, List<String> internalRoutes) {
    }

    private record ContractExposure(ServerSummary server, RouteExposure routes) {
    }

    @Override
    public String description() {
        return "detects server transport drift, localhost/internal DNS server leaks, gateway host outliers, and internal/admin route exposure drift across contracts";
    }
}
