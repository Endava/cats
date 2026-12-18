package com.endava.cats.openapi.stats;

import com.endava.cats.openapi.stats.StatsOperation.Scope;
import com.endava.cats.util.SensitiveDataPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.parameters.Parameter;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Inventory over normalized operations, with authored component names when available. */
public final class StatsInventory {
    private static final Map<String, String> SWAGGER_SECTIONS = Map.of(
            "schemas", "definitions", "parameters", "parameters", "responses", "responses",
            "securitySchemes", "securityDefinitions");
    private static final List<String> SECTIONS = List.of("schemas", "responses", "parameters", "examples",
            "requestBodies", "headers", "securitySchemes", "links", "callbacks", "pathItems");

    private final StatsSource source;
    private final StatsOperations resolver;
    private final List<StatsOperation> operations;
    private final List<StatsOperation> paths;

    public StatsInventory(StatsSource source) {
        this.source = source;
        this.resolver = new StatsOperations(source);
        this.operations = resolver.collect();
        this.paths = operations.stream().filter(op -> op.site().scope() == Scope.PATH).toList();
    }

    public List<StatsOperation> operations() {
        return operations;
    }

    public List<StatsOperation> paths() {
        return paths;
    }

    private Set<String> components(String section, Set<String> normalizedNames) {
        return source.authored().map(raw -> {
            String name = SWAGGER_SECTIONS.getOrDefault(section, section);
            JsonNode node = raw.isSwagger20() ? raw.root().path(name) : raw.root().path("components").path(section);
            return sorted(node.propertyStream().map(Map.Entry::getKey));
        }).orElseGet(() -> sorted(normalizedNames.stream()));
    }

    public StatsSection section(Map<String, Set<String>> components) {
        var summary = Map.of("webhookOperations", count(Scope.WEBHOOK), "callbackOperations", count(Scope.CALLBACK),
                "duplicateOperationIds", duplicateIds().size(), "effectiveServers", effectiveServers().size());
        var details = new TreeMap<String, Object>();
        details.put("componentBasis", source.authored().isPresent() ? "authored" : "normalized");
        details.put("componentsByType", components);
        details.put("methods", histogram(paths.stream().map(op -> op.site().method())));
        details.put("operationsByTag", histogram(paths.stream().flatMap(StatsInventory::tags)));
        details.put("webhooks", locations(Scope.WEBHOOK));
        details.put("callbacks", locations(Scope.CALLBACK));
        details.put("duplicateOperationIds", duplicateIds());
        details.put("versionEvidence", StatsVersionEvidence.collect(this));
        details.put("declaredServers", declaredServers());
        details.put("operations", operationDetails());
        return new StatsSection(summary, details);
    }

    public Map<String, Set<String>> components(Map<String, Set<String>> normalized) {
        var result = new TreeMap<String, Set<String>>();
        SECTIONS.forEach(section -> result.put(section, components(section, normalized.getOrDefault(section, Set.of()))));
        return Collections.unmodifiableMap(result);
    }

    private Map<String, Object> operationDetails() {
        var result = new TreeMap<String, Object>();
        operations.forEach(op -> result.put(op.site().pointer(), new TreeMap<>(Map.of(
                "parameters", parameterNames(op), "requestMediaTypes", sorted(op.consumes()),
                "responseMediaTypes", sorted(op.produces()), "responseCodes", op.effective().responses().keySet(),
                "responseHeaders", responseHeaders(op), "servers", sorted(op.effective().servers().stream().map(StatsInventory::maskServer))))));
        return result;
    }

    private static Set<String> parameterNames(StatsOperation op) {
        return sorted(op.effective().parameters().stream().map(p -> p.getIn() + ":" + p.getName()));
    }

    private long count(Scope scope) {
        return operations.stream().filter(op -> op.site().scope() == scope).count();
    }

    private List<String> locations(Scope scope) {
        return operations.stream().filter(op -> op.site().scope() == scope).map(op -> op.site().label()).toList();
    }

    public Set<String> servers() {
        return sorted(Stream.concat(declaredServers().stream(), effectiveServers().stream()));
    }

    private Set<String> effectiveServers() {
        return sorted(operations.stream().flatMap(op -> op.effective().servers().stream()).map(StatsInventory::maskServer));
    }

    public Set<String> versionLabels() {
        return StatsVersionEvidence.labels(this);
    }

    private Set<String> declaredServers() {
        return source.authored().map(raw -> {
            if (raw.isSwagger20()) {
                return raw.root().has("host") || raw.root().has("basePath") || raw.root().has("schemes")
                        ? normalizedRootServers() : Set.<String>of();
            }
            return sorted(raw.root().path("servers").valueStream().map(server -> server.path("url"))
                    .filter(JsonNode::isTextual).map(JsonNode::textValue).map(StatsInventory::maskServer));
        }).orElseGet(this::normalizedRootServers);
    }

    private Set<String> normalizedRootServers() {
        return sorted(StatsOperations.serverUrls(source.api().getServers()).stream().map(StatsInventory::maskServer));
    }

    private static String maskServer(String value) {
        int suffix = value.indexOf('?');
        int fragment = value.indexOf('#');
        if (fragment >= 0 && (suffix < 0 || fragment < suffix)) {
            suffix = fragment;
        }
        String base = suffix < 0 ? value : value.substring(0, suffix);
        return SensitiveDataPolicy.maskUrlPreservingPathForDisplay(base, null);
    }

    public Set<String> requestMediaTypes() {
        return sorted(paths.stream().flatMap(StatsOperation::consumes));
    }

    public Set<String> responseMediaTypes() {
        return sorted(paths.stream().flatMap(StatsOperation::produces));
    }

    public Set<String> responseCodes() {
        return sorted(paths.stream().flatMap(op -> op.effective().responses().keySet().stream()));
    }

    public Set<String> methods() {
        return sorted(paths.stream().map(op -> op.site().method()));
    }

    public Set<String> operationTags() {
        return sorted(paths.stream().flatMap(StatsInventory::tags));
    }

    public Set<String> operationLabels(Predicate<StatsOperation> predicate) {
        Set<String> duplicates = duplicateIds().keySet();
        Set<String> locations = sorted(paths.stream().map(op -> op.site().label()));
        return sorted(paths.stream().filter(predicate).map(op -> label(op, duplicates, locations)));
    }

    private static String label(StatsOperation op, Set<String> duplicates, Set<String> locations) {
        String id = op.definition().getOperationId();
        return id == null || id.isBlank() || duplicates.contains(id) || locations.contains(id) ? op.site().label() : id;
    }

    private Map<String, List<String>> duplicateIds() {
        return operations.stream().filter(op -> op.definition().getOperationId() != null
                        && !op.definition().getOperationId().isBlank())
                .collect(Collectors.groupingBy(op -> op.definition().getOperationId(), TreeMap::new,
                        Collectors.mapping(op -> op.site().pointer(), Collectors.toList())))
                .entrySet().stream().filter(entry -> entry.getValue().size() > 1)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, _) -> a, TreeMap::new));
    }

    public Set<String> deprecatedHeaders() {
        return sorted(paths.stream().flatMap(op -> Stream.concat(
                requestHeaders(op).filter(p -> Boolean.TRUE.equals(p.getDeprecated())).map(Parameter::getName),
                deprecatedResponseHeaders(op))).map(StatsInventory::headerName));
    }

    private Stream<String> deprecatedResponseHeaders(StatsOperation op) {
        return op.effective().responses().entrySet().stream().flatMap(response ->
                StatsOperations.entries(response.getValue().getHeaders()).filter(entry -> Boolean.TRUE.equals(
                        resolveHeader(op, response.getKey(), entry.getKey(), entry.getValue()).getDeprecated()))
                        .map(Map.Entry::getKey));
    }

    Header resolveHeader(StatsOperation op, String code, String name, Header header) {
        return resolver.resolveHeader(op, code, name, header);
    }

    static Stream<Parameter> requestHeaders(StatsOperation op) {
        return op.effective().parameters().stream().filter(p -> "header".equals(p.getIn()));
    }

    static Stream<Map.Entry<String, Header>> responseHeaderEntries(StatsOperation op) {
        return op.effective().responses().values().stream().flatMap(r -> StatsOperations.entries(r.getHeaders()));
    }

    private static Set<String> responseHeaders(StatsOperation op) {
        return sorted(responseHeaderEntries(op).map(Map.Entry::getKey).map(StatsInventory::headerName));
    }

    static String headerName(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static Stream<String> tags(StatsOperation op) {
        return StatsOperations.values(op.definition().getTags()).distinct();
    }

    static Map<String, Long> histogram(Stream<String> values) {
        return values.collect(Collectors.groupingBy(Function.identity(), TreeMap::new, Collectors.counting()));
    }

    public static Set<String> sorted(Stream<String> values) {
        return Collections.unmodifiableSet(values.collect(toSortedSet()));
    }

    private static Collector<String, ?, Set<String>> toSortedSet() {
        return Collectors.toCollection(TreeSet::new);
    }
}
