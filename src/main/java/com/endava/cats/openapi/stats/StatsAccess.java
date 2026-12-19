package com.endava.cats.openapi.stats;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/** Effective security declarations for the REST surface. */
public final class StatsAccess {
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private final OpenAPI api;
    private final Map<String, Policy> policies = new TreeMap<>();
    private final List<String> writesWithoutRequirement = new ArrayList<>();

    public StatsAccess(OpenAPI api, StatsInventory inventory) {
        this.api = api;
        inventory.paths().forEach(this::addPolicy);
    }

    private void addPolicy(StatsOperation op) {
        Policy policy = policyFor(op);
        policies.put(op.site().pointer(), policy);
        if (WRITE_METHODS.contains(op.site().method()) && policy.withoutDeclaredRequirement()) {
            writesWithoutRequirement.add(op.site().label());
        }
    }

    public StatsSection section() {
        var summary = new TreeMap<String, Long>(StatsInventory.histogram(policies.values().stream().map(Policy::state)));
        Stream.of("required", "optional", "none", "unspecified", "unresolved").forEach(key -> summary.putIfAbsent(key, 0L));
        summary.put("writesWithoutDeclaredRequirement", (long) writesWithoutRequirement.size());
        var operations = new TreeMap<String, Object>();
        policies.forEach((location, policy) -> operations.put(location, policy.details()));
        return new StatsSection(summary, Map.of("operations", operations, "oauthScopesUsed", oauthScopes(),
                "writesWithoutDeclaredRequirement", List.copyOf(writesWithoutRequirement)));
    }

    public Set<String> authenticationHeaders() {
        return StatsInventory.sorted(policies.values().stream().flatMap(Policy::schemes)
                .map(this::scheme).flatMap(StatsAccess::header));
    }

    private Map<String, Set<String>> oauthScopes() {
        var scopes = new TreeMap<String, Set<String>>();
        policies.values().stream().flatMap(policy -> policy.alternatives().stream())
                .flatMap(requirement -> requirement.entrySet().stream())
                .filter(entry -> isOAuth(scheme(entry.getKey())))
                .forEach(entry -> scopes.merge(entry.getKey(), StatsInventory.sorted(entry.getValue().stream()),
                        (left, right) -> StatsInventory.sorted(Stream.concat(left.stream(), right.stream()))));
        return scopes;
    }

    private Policy policyFor(StatsOperation op) {
        List<SecurityRequirement> declared = op.definition().getSecurity();
        List<SecurityRequirement> effective = declared == null ? api.getSecurity() : declared;
        String source = declared != null ? "operation" : effective != null ? "contract" : "unspecified";
        if (effective == null) {
            return new Policy("unspecified", source, List.of(), Set.of());
        }
        var alternatives = StatsOperations.values(effective).map(StatsAccess::requirement)
                .sorted(Comparator.comparing(Map::toString)).toList();
        var unknown = StatsInventory.sorted(alternatives.stream().flatMap(map -> map.keySet().stream())
                .filter(name -> scheme(name) == null));
        String state = effective.stream().anyMatch(Objects::isNull) ? "unresolved" : state(alternatives, unknown);
        return new Policy(state, source, alternatives, unknown);
    }

    private static Map<String, List<String>> requirement(SecurityRequirement requirement) {
        var values = new TreeMap<String, List<String>>();
        requirement.forEach((scheme, scopes) -> values.put(scheme,
                StatsOperations.values(scopes).distinct().sorted().toList()));
        return Collections.unmodifiableMap(values);
    }

    private static String state(List<Map<String, List<String>>> alternatives, Set<String> unknown) {
        if (alternatives.stream().allMatch(Map::isEmpty)) {
            return "none";
        }
        if (alternatives.stream().anyMatch(Map::isEmpty)) {
            return "optional";
        }
        return unknown.isEmpty() ? "required" : "unresolved";
    }

    private SecurityScheme scheme(String name) {
        Map<String, SecurityScheme> schemes = api.getComponents().getSecuritySchemes();
        if (schemes == null || name == null) {
            return null;
        }
        SecurityScheme scheme = StatsOperations.resolve(schemes.get(name), SecurityScheme::get$ref, schemes, "securitySchemes");
        return scheme != null && scheme.getType() != null ? scheme : null;
    }

    private static boolean isOAuth(SecurityScheme scheme) {
        return scheme != null && (scheme.getType() == SecurityScheme.Type.OAUTH2
                || scheme.getType() == SecurityScheme.Type.OPENIDCONNECT);
    }

    private static Stream<String> header(SecurityScheme scheme) {
        if (scheme == null) {
            return Stream.empty();
        }
        return switch (scheme.getType()) {
            case APIKEY -> scheme.getIn() == SecurityScheme.In.HEADER && scheme.getName() != null
                    ? Stream.of(StatsInventory.headerName(scheme.getName())) : Stream.empty();
            case HTTP, OAUTH2, OPENIDCONNECT -> Stream.of("authorization");
            default -> Stream.empty();
        };
    }

    private record Policy(String state, String source, List<Map<String, List<String>>> alternatives,
                          Set<String> unknown) {
        boolean withoutDeclaredRequirement() {
            return "optional".equals(state) || "none".equals(state) || "unspecified".equals(state);
        }

        Stream<String> schemes() {
            return alternatives.stream().flatMap(alternative -> alternative.keySet().stream()).distinct();
        }

        Map<String, Object> details() {
            return new TreeMap<>(Map.of("state", state, "source", source, "alternatives", alternatives,
                    "unresolvedSchemes", unknown));
        }
    }
}
