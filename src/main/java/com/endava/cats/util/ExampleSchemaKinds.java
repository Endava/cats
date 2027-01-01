package com.endava.cats.util;

import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds the kinds of values which the schemas of a YAML contract accept inside an example, before the contract is parsed.
 *
 * @param root the root of the document, used to resolve its local references
 */
record ExampleSchemaKinds(Node root) {
    private static final Set<String> STRUCTURE = Set.of("$ref", "allOf", "oneOf", "anyOf", "properties", "patternProperties", "additionalProperties",
            "items", "prefixItems");

    /** The kinds of values which YAML 1.1 and YAML 1.2 can read differently. */
    enum Kind {
        TEXT, BOOLEAN, NUMBER, OTHER;

        private static Set<Kind> any() {
            return EnumSet.allOf(Kind.class);
        }
    }

    /**
     * A step from an example to one of its nested values.
     *
     * @param property the name of the property, or null for the items of an array
     */
    record Step(String property) {
        static final Step ITEM = new Step(null);
    }

    /** Nodes are only equal to themselves. */
    private record Position(Node schema, int depth) {
    }

    /**
     * Finds the kinds of values accepted at the given location.
     *
     * @param schema the schema of the entire example
     * @param path   the location of the value inside the example
     * @return the accepted kinds, all of them when the schema is not known, or empty when no schema declares the location
     */
    Optional<Set<Kind>> at(Node schema, List<Step> path) {
        return new Lookup(path).find(schema, 0);
    }

    private final class Lookup {
        private final List<Step> path;
        private final Map<Position, Optional<Set<Kind>>> found = new HashMap<>();
        private final Set<Position> visiting = new HashSet<>();

        private Lookup(List<Step> path) {
            this.path = path;
        }

        private Optional<Set<Kind>> find(Node node, int depth) {
            if (!(node instanceof MappingNode schema)) {
                return Optional.of(Kind.any());
            }
            Position position = new Position(schema, depth);
            Optional<Set<Kind>> cached = found.get(position);
            if (cached != null) {
                return cached;
            }
            if (!visiting.add(position)) {
                // recursive schemas do not add constraints to themselves
                return Optional.empty();
            }
            try {
                Optional<Set<Kind>> result = combine(schema, depth);
                found.put(position, result);
                return result;
            } finally {
                visiting.remove(position);
            }
        }

        /** A value has to respect the keywords of the schema, all the {@code allOf} parts and one of the alternatives. */
        private Optional<Set<Kind>> combine(MappingNode schema, int depth) {
            Stream<Optional<Set<Kind>>> own = Stream.of(depth == path.size() ? Optional.of(ownKinds(schema)) : findNested(schema, depth));
            Stream<Optional<Set<Kind>>> referenced = valuesOf(schema, "$ref").map(reference -> find(resolve(textOf(reference)), depth));
            Stream<Optional<Set<Kind>>> parts = itemsOf(schema, "allOf").map(part -> find(part, depth));
            Stream<Optional<Set<Kind>>> alternatives = Stream.of("oneOf", "anyOf")
                    .map(keyword -> merge(itemsOf(schema, keyword).map(part -> find(part, depth)), ExampleSchemaKinds::union));
            return merge(Stream.of(own, referenced, parts, alternatives).flatMap(Function.identity()), ExampleSchemaKinds::intersection);
        }

        private Optional<Set<Kind>> findNested(MappingNode schema, int depth) {
            return isOpen(schema) ? Optional.of(Kind.any()) : merge(nestedSchemas(schema, path.get(depth)).map(nested -> find(nested, depth + 1)), ExampleSchemaKinds::union);
        }
    }

    private static Stream<Node> nestedSchemas(MappingNode schema, Step step) {
        if (step.property() == null) {
            return Stream.concat(valuesOf(schema, "items"), itemsOf(schema, "prefixItems"));
        }
        List<Node> declared = valuesOf(schema, "properties").flatMap(properties -> valuesOf(properties, step.property())).toList();
        return declared.isEmpty() ? Stream.concat(valuesOf(schema, "patternProperties").flatMap(ExampleSchemaKinds::allValuesOf),
                valuesOf(schema, "additionalProperties").filter(additional -> !isFalse(additional))) : declared.stream();
    }

    /** Checks if a schema, such as {@code {}} or {@code {type: object}}, accepts nested values without describing any of them. */
    private static boolean isOpen(MappingNode schema) {
        return STRUCTURE.stream().allMatch(keyword -> valuesOf(schema, keyword).findAny().isEmpty())
                && ownKinds(schema).contains(Kind.OTHER);
    }

    private static boolean isFalse(Node node) {
        return "false".equalsIgnoreCase(textOf(node));
    }

    private static Set<Kind> ownKinds(MappingNode schema) {
        List<Node> types = valuesOf(schema, "type").flatMap(type -> type instanceof SequenceNode list ? list.getValue().stream() : Stream.of(type)).toList();
        if (!types.isEmpty()) {
            return types.stream().map(ExampleSchemaKinds::kindsOfType).flatMap(Collection::stream).collect(Collectors.toSet());
        }
        List<Node> values = itemsOf(schema, "enum").toList();
        return values.isEmpty() ? Kind.any() : values.stream().map(ExampleSchemaKinds::kindOfEnumValue).collect(Collectors.toSet());
    }

    private static Set<Kind> kindsOfType(Node type) {
        return switch (textOf(type)) {
            case "string" -> Set.of(Kind.TEXT);
            case "boolean" -> Set.of(Kind.BOOLEAN);
            case "integer", "number" -> Set.of(Kind.NUMBER);
            case "object", "array", "null" -> Set.of(Kind.OTHER);
            default -> Kind.any();
        };
    }

    /** Words such as {@code NO} are read as text in enums without a type. */
    private static Kind kindOfEnumValue(Node value) {
        if (!(value instanceof ScalarNode scalar)) {
            return Kind.OTHER;
        }
        if (scalar.isPlain() && scalar.getValue().matches("(?i:true|false)")) {
            return Kind.BOOLEAN;
        }
        return scalar.isPlain() && scalar.getValue().matches("[-+.\\d][-+.\\deE]*") ? Kind.NUMBER : Kind.TEXT;
    }

    private static Optional<Set<Kind>> merge(Stream<Optional<Set<Kind>>> kinds, BinaryOperator<Set<Kind>> operator) {
        return kinds.flatMap(Optional::stream).reduce(operator);
    }

    private static Set<Kind> union(Set<Kind> first, Set<Kind> second) {
        return Stream.of(first, second).flatMap(Collection::stream).collect(Collectors.toSet());
    }

    private static Set<Kind> intersection(Set<Kind> first, Set<Kind> second) {
        return first.stream().filter(second::contains).collect(Collectors.toSet());
    }

    /**
     * Resolves a reference to the same document.
     *
     * @param reference the value of {@code $ref}, such as {@code #/components/schemas/Pet}
     * @return the referenced node, or null when it is in another document or does not exist
     */
    Node resolve(String reference) {
        if (!reference.startsWith("#/")) {
            return null;
        }
        Node current = root;
        for (String segment : reference.substring(2).split("/", -1)) {
            current = childOf(current, decode(segment));
        }
        return current;
    }

    private static Node childOf(Node parent, String name) {
        if (parent instanceof SequenceNode sequence) {
            return name.matches("\\d{1,9}") ? sequence.getValue().stream().skip(Integer.parseInt(name)).findFirst().orElse(null) : null;
        }
        return valuesOf(parent, name).findFirst().orElse(null);
    }

    private static String decode(String segment) {
        try {
            return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8).replace("~1", "/").replace("~0", "~");
        } catch (IllegalArgumentException _) {
            return segment;
        }
    }

    static String textOf(Node node) {
        return node instanceof ScalarNode scalar ? scalar.getValue() : "";
    }

    static Stream<Node> valuesOf(Node node, String key) {
        return node instanceof MappingNode mapping ? mapping.getValue().stream()
                .filter(entry -> entry.getKeyNode() instanceof ScalarNode name && key.equals(name.getValue()))
                .map(NodeTuple::getValueNode) : Stream.empty();
    }

    private static Stream<Node> allValuesOf(Node node) {
        return node instanceof MappingNode mapping ? mapping.getValue().stream().map(NodeTuple::getValueNode) : Stream.empty();
    }

    private static Stream<Node> itemsOf(Node node, String key) {
        return valuesOf(node, key).filter(SequenceNode.class::isInstance).flatMap(list -> ((SequenceNode) list).getValue().stream());
    }
}
