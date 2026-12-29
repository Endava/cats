package com.endava.cats.util;

import com.endava.cats.util.ExampleSchemaKinds.Kind;
import com.endava.cats.util.ExampleSchemaKinds.Step;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Finds the unquoted values of examples, such as {@code NO}, {@code off} or {@code 1_3008}, which are text according to their schemas,
 * although YAML 1.1 reads them as booleans or numbers. Values are only reported when all the schemas they are used with accept text and
 * none of them accepts the boolean or the number. The other ones, including those with schemas from other files, are left as they are.
 */
final class ExampleTextScalars {
    private static final String SCHEMA = "schema";
    private static final String VALUE = "value";
    /** Deeper values are left as they are, so that examples cannot exhaust the stack. */
    private static final int MAX_DEPTH = 100;
    private static final String SHARED_EXAMPLES = "#/components/examples";

    private final ExampleSchemaKinds schemas;
    private final Predicate<Node> misread;
    private final Map<Node, Boolean> text = new IdentityHashMap<>();
    private final Set<Node> ambiguous = identitySet();

    /**
     * @param root    the root of the document
     * @param misread checks if YAML 1.1 reads a value as a boolean or a number although it might be text
     */
    ExampleTextScalars(Node root, Predicate<Node> misread) {
        this.schemas = new ExampleSchemaKinds(root);
        this.misread = misread;
    }

    /**
     * Checks the values of {@code example}, or of another keyword for a single example.
     *
     * @param owner the schema, media type, parameter or header which declares the example
     * @param value the example
     */
    void addExample(MappingNode owner, Node value) {
        Node schema = ExampleSchemaKinds.valuesOf(owner, SCHEMA).findFirst().orElse(owner);
        new Example(schema).visit(value, List.of());
    }

    /**
     * Checks the values of {@code examples}: a list in schemas, and otherwise a map by name, or by media type in Swagger 2.0 responses.
     * Shared examples do not have a schema, so they are checked for each reference to them.
     *
     * @param owner    the schema, media type, parameter, header or response which declares the examples
     * @param examples the examples
     */
    void addExamples(MappingNode owner, Node examples) {
        if (examples instanceof SequenceNode list) {
            list.getValue().forEach(value -> addExample(owner, value));
        } else if (examples instanceof MappingNode byName && examples != schemas.resolve(SHARED_EXAMPLES)) {
            byName.getValue().forEach(entry -> addExample(owner, valueOf(entry)));
        }
    }

    private Node valueOf(NodeTuple entry) {
        Node example = ExampleSchemaKinds.valuesOf(entry.getValueNode(), "$ref").findFirst()
                .map(ExampleSchemaKinds::textOf).map(schemas::resolve).orElse(entry.getValueNode());
        boolean namedByMediaType = ExampleSchemaKinds.textOf(entry.getKeyNode()).contains("/");
        return namedByMediaType ? example : ExampleSchemaKinds.valuesOf(example, VALUE).findFirst().orElse(example);
    }

    /**
     * @return the values which have to be quoted
     */
    Stream<Node> values() {
        return text.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey);
    }

    private static Set<Node> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private final class Example {
        private final Node schema;
        private final Set<Node> visited = identitySet();

        private Example(Node schema) {
            this.schema = schema;
        }

        private void visit(Node node, List<Step> path) {
            if (path.size() > MAX_DEPTH) {
                return;
            }
            if (node instanceof ScalarNode) {
                checkValue(node, path);
            } else if (!visited.add(node)) {
                // the same YAML anchor can be used with several schemas
                reject(node);
            } else if (node instanceof SequenceNode sequence) {
                sequence.getValue().forEach(item -> visit(item, append(path, Step.ITEM)));
            } else if (node instanceof MappingNode mapping) {
                mapping.getValue().forEach(entry -> visit(entry.getValueNode(), append(path, new Step(ExampleSchemaKinds.textOf(entry.getKeyNode())))));
            }
        }

        private void checkValue(Node value, List<Step> path) {
            if (misread.test(value)) {
                Optional<Set<Kind>> accepted = schemas.at(schema, path);
                accepted.ifPresent(kinds -> text.merge(value, kinds.contains(Kind.TEXT) && !kinds.contains(misreadKind(value)), Boolean::logicalAnd));
            }
        }
    }

    private void reject(Node node) {
        if (node instanceof ScalarNode) {
            text.put(node, false);
        } else if (ambiguous.add(node)) {
            childrenOf(node).forEach(this::reject);
        }
    }

    private static Stream<Node> childrenOf(Node node) {
        return switch (node) {
            case SequenceNode sequence -> sequence.getValue().stream();
            case MappingNode mapping -> mapping.getValue().stream().map(NodeTuple::getValueNode);
            default -> Stream.empty();
        };
    }

    private static Kind misreadKind(Node value) {
        return Character.isLetter(ExampleSchemaKinds.textOf(value).charAt(0)) ? Kind.BOOLEAN : Kind.NUMBER;
    }

    private static List<Step> append(List<Step> path, Step step) {
        return Stream.concat(path.stream(), Stream.of(step)).toList();
    }
}
