package com.endava.cats.openapi.stats;

import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.util.JsonUtils;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;

import java.net.URI;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Resolves JSON Pointers against the files already loaded with the contract. */
final class StatsRaw {
    private final RawOpenApiDocument document;
    private final Set<String> issues = new TreeSet<>();

    StatsRaw(RawOpenApiDocument document) {
        this.document = document;
    }

    Node at(String pointer) {
        Node node = new Node(new Location(document.rootPath(), ""), document.root());
        for (JsonPointer step = JsonPointer.compile(pointer); !step.matches() && node != null; step = step.tail()) {
            Node target = resolve(node);
            node = target == null ? null : target.child(step.getMatchingProperty());
        }
        return node == null || node.value().isMissingNode() ? null : resolve(node);
    }

    Node resolve(Node start) {
        Set<Location> seen = new HashSet<>();
        Node node = start;
        while (node != null && node.value().path("$ref").isTextual()) {
            if (!seen.add(node.location())) {
                issue("Cyclic object reference", node);
                return null;
            }
            node = follow(node, node.value().path("$ref").textValue());
        }
        return node;
    }

    Node follow(Node source, String value) {
        try {
            return resolveUri(source, URI.create(value.strip()));
        } catch (IllegalArgumentException _) {
            issue("Reference not assessed", source);
            return null;
        }
    }

    private Node resolveUri(Node source, URI uri) {
        if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getRawQuery() != null) {
            issue("Reference not assessed", source);
            return null;
        }
        String pointer = uri.getFragment() == null ? "" : uri.getFragment();
        if (!pointer.isEmpty() && !pointer.startsWith("/")) {
            issue("Anchor reference not assessed", source);
            return null;
        }
        Path file = source.location().file();
        Path target = uri.getPath().isEmpty() ? file : file.getParent().resolve(uri.getPath()).normalize();
        JsonNode tree = document.documents().get(target);
        JsonNode node = tree == null ? null : tree.at(pointer);
        if (node == null || node.isMissingNode() || node.isNull()) {
            issue("Unresolved reference", source);
            return null;
        }
        return new Node(new Location(target, pointer), node);
    }

    void issue(String message, Node source) {
        issues.add(message + " at " + display(source.location()));
    }

    void issue(String message) {
        issues.add(message);
    }

    String display(Location location) {
        Path root = document.rootPath();
        String file = root.equals(location.file()) ? "" : root.getParent().relativize(location.file()).toString().replace('\\', '/');
        return file + "#" + location.pointer();
    }

    Set<String> issues() {
        return issues;
    }

    record Location(Path file, String pointer) {
    }

    record Node(Location location, JsonNode value) {
        Node child(String name) {
            return new Node(new Location(location.file(), location.pointer() + "/" + JsonUtils.escape(name)), value.path(name));
        }

        private Node child(int index) {
            return new Node(new Location(location.file(), location.pointer() + "/" + index), value.path(index));
        }

        Stream<Node> children() {
            if (value.isArray()) {
                return IntStream.range(0, value.size()).mapToObj(this::child);
            }
            return value.propertyStream().map(entry -> child(entry.getKey()));
        }
    }
}
