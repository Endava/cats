package com.endava.cats.openapi.stats;

import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.stats.StatsRaw.Location;
import com.endava.cats.openapi.stats.StatsRaw.Node;
import com.endava.cats.util.JsonUtils;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Transitive request and response dependents of authored schema references. */
public final class StatsSchemaUsage {
    private static final int MAX_SCHEMA_VISITS = 1_000_000;
    private static final Set<String> METHODS = Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");
    private static final List<String> SCHEMA_MAPS = List.of("properties", "patternProperties", "dependentSchemas",
            "dependencies");
    private static final List<String> SCHEMA_LISTS = List.of("allOf", "oneOf", "anyOf", "prefixItems");
    private static final List<String> SCHEMA_VALUES = List.of("not", "if", "then", "else", "contains", "propertyNames",
            "items", "additionalItems", "additionalProperties", "unevaluatedItems", "unevaluatedProperties", "contentSchema");

    private final StatsRaw raw;
    private final RawOpenApiDocument document;
    private final Set<String> schemaNames;
    private final Map<Location, Usage> usage = new HashMap<>();
    private int visits;

    private StatsSchemaUsage(RawOpenApiDocument document, Set<String> schemaNames) {
        this.document = document;
        this.raw = new StatsRaw(document);
        this.schemaNames = schemaNames;
    }

    public static Result analyze(StatsSource source, StatsInventory inventory, Set<String> schemaNames) {
        return source.authored().map(doc -> new StatsSchemaUsage(doc, schemaNames).collect(inventory))
                .orElseGet(() -> new Result(new StatsSection(Map.of("status", "unavailable"),
                        Map.of("reason", "Authored contract unavailable")), List.of()));
    }

    private Result collect(StatsInventory inventory) {
        verifyOperations(inventory);
        for (StatsOperation op : inventory.operations()) {
            if (visits >= MAX_SCHEMA_VISITS) {
                raw.issue("Schema traversal limit reached");
                break;
            }
            var roots = new StatsPayloadRoots(raw, op.site().pointer());
            walk(op.site().pointer(), roots.request(), Role.REQUEST);
            walk(op.site().pointer(), roots.response(), Role.RESPONSE);
        }
        return summarize();
    }

    private void verifyOperations(StatsInventory inventory) {
        Set<String> observed = inventory.operations().stream().map(op -> op.site().pointer()).collect(Collectors.toSet());
        verifySection("/paths", observed);
        verifySection("/webhooks", observed);
        inventory.operations().forEach(op -> verifyCallbacks(op.site().pointer(), observed));
    }

    private void verifySection(String pointer, Set<String> observed) {
        Node section = raw.at(pointer);
        if (section != null) {
            section.children().filter(path -> !"/paths".equals(pointer) || path.location().pointer().startsWith("/paths/~1"))
                    .forEach(path -> verifyPath(path, path.location().pointer(), observed));
        }
    }

    private void verifyCallbacks(String pointer, Set<String> observed) {
        Node operation = raw.at(pointer);
        if (operation != null) {
            operation.child("callbacks").children().forEach(callback -> verifyCallback(callback, pointer, observed));
        }
    }

    private void verifyCallback(Node declaration, String pointer, Set<String> observed) {
        Node callback = raw.resolve(declaration);
        if (callback != null) {
            String alias = declaration.location().pointer().substring(declaration.location().pointer().lastIndexOf('/'));
            callback.value().propertyStream().filter(entry -> !entry.getKey().startsWith("x-") && entry.getValue().isObject()).forEach(entry ->
                    verifyPath(callback.child(entry.getKey()), pointer + "/callbacks" + alias + "/" + JsonUtils.escape(entry.getKey()), observed));
        }
    }

    private void verifyPath(Node declaration, String pointer, Set<String> observed) {
        Node path = raw.resolve(declaration);
        if (path == null) {
            return;
        }
        path.value().propertyStream().filter(entry -> METHODS.contains(entry.getKey()) && entry.getValue().isObject())
                .map(entry -> pointer + "/" + entry.getKey()).filter(site -> !observed.contains(site))
                .forEach(site -> raw.issue("Authored operation not assessed at #" + site));
    }

    private void walk(String operation, Stream<Node> roots, Role role) {
        var pending = new ArrayDeque<Node>();
        roots.forEach(pending::addLast);
        Set<Location> seen = new HashSet<>();
        while (!pending.isEmpty() && visits < MAX_SCHEMA_VISITS) {
            Node node = pending.removeFirst();
            if (seen.add(node.location())) {
                visits++;
                expand(node, pending, operation, role);
            }
        }
        if (!pending.isEmpty()) {
            raw.issue("Schema traversal limit reached");
        }
    }

    private void expand(Node node, ArrayDeque<Node> pending, String operation, Role role) {
        if (node.value().has("$id") || node.value().has("$dynamicRef") || node.value().has("$recursiveRef")) {
            raw.issue("Schema resource or dynamic reference not assessed", node);
            return;
        }
        var ref = node.value().path("$ref");
        if (ref.isTextual()) {
            enqueueReference(node, ref.textValue(), pending, new Dependent(operation, role));
            if (!document.isOpenApi31OrHigher()) {
                return;
            }
        }
        children(node).forEach(pending::addLast);
        enqueueDiscriminator(node, pending, new Dependent(operation, role));
    }

    private static Stream<Node> children(Node node) {
        Stream<Node> containers = Stream.concat(SCHEMA_MAPS.stream(), SCHEMA_LISTS.stream())
                .map(node::child).flatMap(Node::children);
        return Stream.concat(containers, SCHEMA_VALUES.stream().map(node::child))
                .filter(child -> child.value().isObject() || child.value().isBoolean());
    }

    private void enqueueDiscriminator(Node node, ArrayDeque<Node> pending, Dependent dependent) {
        node.value().path("discriminator").path("mapping").propertyStream()
                .filter(entry -> entry.getValue().isTextual()).forEach(entry -> {
                    String value = entry.getValue().textValue();
                    String ref = schemaNames.contains(value) ? schemaPointer(value) : value;
                    enqueueReference(node, ref, pending, dependent);
                });
    }

    private void enqueueReference(Node node, String ref, ArrayDeque<Node> pending, Dependent dependent) {
        Node target = raw.follow(node, ref);
        if (target == null) {
            return;
        }
        if (!target.value().isObject() && !target.value().isBoolean()) {
            raw.issue("Schema reference target not assessed", node);
            return;
        }
        usage.computeIfAbsent(target.location(), _ -> new Usage()).add(dependent);
        pending.addLast(target);
    }

    private Result summarize() {
        List<String> unused = raw.issues().isEmpty() ? unusedSchemas() : List.of();
        var byLocation = new TreeMap<String, Object>();
        usage.forEach((location, value) -> byLocation.put(raw.display(location), value.details()));
        var summary = new TreeMap<String, Object>(Map.of("status", raw.issues().isEmpty() ? "complete" : "partial",
                "referencedSchemas", usage.size()));
        if (raw.issues().isEmpty()) {
            summary.put("unusedDeclaredSchemas", unused.size());
        }
        var details = Map.of("schemas", byLocation, "mostReusedSchemas", mostReused(), "unusedDeclaredSchemas", unused,
                "issues", List.copyOf(raw.issues()));
        return new Result(new StatsSection(summary, details), unused);
    }

    private Map<String, Integer> mostReused() {
        var result = new LinkedHashMap<String, Integer>();
        usage.entrySet().stream().sorted(Comparator.<Map.Entry<Location, Usage>>comparingInt(entry -> entry.getValue().total())
                        .reversed().thenComparing(entry -> raw.display(entry.getKey())))
                .limit(5).forEach(entry -> result.put(raw.display(entry.getKey()), entry.getValue().total()));
        return result;
    }

    private List<String> unusedSchemas() {
        String prefix = schemaPointer("").substring(1);
        Set<String> used = new HashSet<>();
        usage.keySet().stream().filter(location -> document.rootPath().equals(location.file()))
                .map(Location::pointer).filter(pointer -> pointer.startsWith(prefix))
                .map(pointer -> pointer.substring(prefix.length()).split("/", 2)[0])
                .forEach(used::add);
        return schemaNames.stream().filter(name -> !used.contains(JsonUtils.escape(name))).sorted().toList();
    }

    private String schemaPointer(String name) {
        return (document.isSwagger20() ? "#/definitions/" : "#/components/schemas/") + JsonUtils.escape(name);
    }

    private enum Role { REQUEST, RESPONSE }

    private record Dependent(String operation, Role role) {
    }

    private static final class Usage {
        private final Set<String> request = new TreeSet<>();
        private final Set<String> response = new TreeSet<>();

        void add(Dependent dependent) {
            (dependent.role() == Role.REQUEST ? request : response).add(dependent.operation());
        }

        int total() {
            return request.size() + (int) response.stream().filter(op -> !request.contains(op)).count();
        }

        Map<String, Object> details() {
            return new TreeMap<>(Map.of("operations", total(), "requestOperations", List.copyOf(request),
                    "responseOperations", List.copyOf(response)));
        }
    }

    public record Result(StatsSection section, List<String> unusedSchemas) {
    }
}
