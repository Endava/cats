package com.endava.cats.util;

import org.apache.commons.lang3.StringUtils;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.StringReader;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Swagger Parser reads YAML 1.1, where unquoted {@code OFF}, {@code no} or {@code 12:30} are booleans and numbers.
 * OpenAPI uses YAML 1.2, where they are text. This quotes them wherever a contract declares text: enum values, defaults
 * and examples of string schemas, names of properties, headers and components, and lists of required properties.
 * In structured examples it quotes names, times, which are never meant as numbers, and the values which their schemas declare as text.
 */
final class YamlTextScalars {
    private static final String TEXT = "(?:yes|Yes|YES|no|No|NO|on|On|ON|off|Off|OFF|[-+]?\\d[\\d_]*(?::[0-5]?\\d)+(?:\\.\\d*)?|[-+]?\\d+(?:_\\d+)+)";
    private static final Pattern TEXT_SCALAR = Pattern.compile(TEXT);
    private static final Pattern TIME = Pattern.compile("\\d+(?::[0-5]?\\d)+");
    private static final Pattern MAY_CONTAIN_TEXT_SCALAR = Pattern.compile("(?m)(?:^|[\\s\\[{,])" + TEXT + "\\s*(?:$|[,\\]}:#])");
    private static final int MAX_NESTING_DEPTH = 1_000;
    private static final Set<String> STRING_SCHEMA_VALUES = Set.of("default", "example", "x-example", "const");
    private static final Set<String> MAPS_BY_NAME = Set.of("properties", "headers", "schemas", "definitions", "parameters", "responses",
            "requestBodies", "examples", "links", "callbacks", "securitySchemes", "encoding", "variables");
    private static final Set<String> SINGLE_EXAMPLE = Set.of("example", "x-example");
    private static final Set<String> SEVERAL_EXAMPLES = Set.of("examples", "x-examples");
    private static final Set<String> NON_TEXT_TYPES = Set.of("boolean", "integer", "number");

    private final Set<Node> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Node> visitedExamples = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Integer, String> scalarsByCodePoint = new TreeMap<>();

    private final ExampleTextScalars exampleValues;

    private YamlTextScalars(Node root) {
        exampleValues = new ExampleTextScalars(root, YamlTextScalars::isTextScalar);
    }

    /**
     * Quotes the unquoted text of a YAML contract that YAML 1.1 would read as a boolean or a number.
     *
     * @param contents the contract, in YAML or JSON
     * @return the contract with the affected scalars quoted, or the same contents when there are none
     */
    static String quote(String contents) {
        if (StringUtils.isBlank(contents) || contents.stripLeading().startsWith("{") || !MAY_CONTAIN_TEXT_SCALAR.matcher(contents).find()) {
            return contents;
        }
        try {
            Node root = new Yaml(loaderOptions()).compose(new StringReader(contents));
            YamlTextScalars scalars = new YamlTextScalars(root);
            scalars.visit(root);
            scalars.exampleValues.values().forEach(scalars::collect);
            return scalars.quoteIn(contents);
        } catch (YAMLException _) {
            return contents;
        }
    }

    private static LoaderOptions loaderOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(OpenApiUtils.MAX_YAML_CODE_POINTS);
        options.setMaxAliasesForCollections(Integer.MAX_VALUE);
        options.setNestingDepthLimit(MAX_NESTING_DEPTH);
        return options;
    }

    private void visit(Node node) {
        if (node == null || !visited.add(node)) {
            return;
        }
        if (node instanceof SequenceNode sequence) {
            sequence.getValue().forEach(this::visit);
        } else if (node instanceof MappingNode mapping) {
            Set<String> types = declaredTypes(mapping);
            mapping.getValue().forEach(entry -> visitEntry(entry, types));
            mapping.getValue().forEach(entry -> visitExamples(mapping, entry));
            collectParameterName(mapping);
        }
    }

    private void visitEntry(NodeTuple entry, Set<String> types) {
        String key = entry.getKeyNode() instanceof ScalarNode scalar ? scalar.getValue() : "";
        Node value = entry.getValueNode();
        if (isListOfText(key, types) && value instanceof SequenceNode sequence) {
            sequence.getValue().forEach(this::collect);
        } else if ("discriminator".equals(key) && value instanceof MappingNode discriminator) {
            valuesOf(discriminator, "mapping").forEach(this::collectKeys);
        } else if (STRING_SCHEMA_VALUES.contains(key) && types.contains("string")) {
            collect(value);
        }
        if (MAPS_BY_NAME.contains(key)) {
            collectKeys(value);
        }
        visit(value);
    }

    private void visitExamples(MappingNode owner, NodeTuple entry) {
        String key = entry.getKeyNode() instanceof ScalarNode scalar ? scalar.getValue() : "";
        if (SINGLE_EXAMPLE.contains(key)) {
            exampleValues.addExample(owner, entry.getValueNode());
        } else if (SEVERAL_EXAMPLES.contains(key)) {
            exampleValues.addExamples(owner, entry.getValueNode());
        } else {
            return;
        }
        collectNamesAndTimes(entry.getValueNode());
    }

    private void collectNamesAndTimes(Node node) {
        if (!visitedExamples.add(node)) {
            return;
        }
        if (node instanceof SequenceNode sequence) {
            sequence.getValue().forEach(this::collectNamesAndTimes);
        } else if (node instanceof MappingNode mapping) {
            collectKeys(mapping);
            mapping.getValue().stream().map(NodeTuple::getValueNode).forEach(this::collectNamesAndTimes);
        } else if (node instanceof ScalarNode scalar && TIME.matcher(scalar.getValue()).matches()) {
            collect(scalar);
        }
    }

    private void collectKeys(Node node) {
        if (node instanceof MappingNode mapping) {
            mapping.getValue().forEach(entry -> collect(entry.getKeyNode()));
        }
    }

    private void collectParameterName(MappingNode mapping) {
        if (valuesOf(mapping, "in").anyMatch(ScalarNode.class::isInstance)) {
            valuesOf(mapping, "name").forEach(this::collect);
        }
    }

    private static Stream<Node> valuesOf(MappingNode mapping, String key) {
        return mapping.getValue().stream()
                .filter(entry -> entry.getKeyNode() instanceof ScalarNode name && key.equals(name.getValue()))
                .map(NodeTuple::getValueNode);
    }

    private static boolean isListOfText(String key, Set<String> types) {
        return "required".equals(key) || ("enum".equals(key) && Collections.disjoint(types, NON_TEXT_TYPES));
    }

    private static Set<String> declaredTypes(MappingNode mapping) {
        return mapping.getValue().stream()
                .filter(entry -> entry.getKeyNode() instanceof ScalarNode key && "type".equals(key.getValue()))
                .flatMap(entry -> entry.getValueNode() instanceof SequenceNode types ? types.getValue().stream() : Stream.of(entry.getValueNode()))
                .filter(ScalarNode.class::isInstance)
                .map(type -> ((ScalarNode) type).getValue())
                .collect(Collectors.toSet());
    }

    private void collect(Node node) {
        if (isTextScalar(node) && node instanceof ScalarNode scalar) {
            scalarsByCodePoint.put(scalar.getStartMark().getIndex(), scalar.getValue());
        }
    }

    private static boolean isTextScalar(Node node) {
        return node instanceof ScalarNode scalar && scalar.getScalarStyle() == DumperOptions.ScalarStyle.PLAIN
                && TEXT_SCALAR.matcher(scalar.getValue()).matches();
    }

    private String quoteIn(String contents) {
        StringBuilder quoted = new StringBuilder(contents.length() + 2 * scalarsByCodePoint.size());
        int copied = 0;
        int position = 0;
        int codePoint = 0;
        for (Map.Entry<Integer, String> scalar : scalarsByCodePoint.entrySet()) {
            position = contents.offsetByCodePoints(position, scalar.getKey() - codePoint);
            codePoint = scalar.getKey();
            if (contents.startsWith(scalar.getValue(), position)) {
                quoted.append(contents, copied, position).append('"').append(scalar.getValue()).append('"');
                copied = position + scalar.getValue().length();
            }
        }
        return quoted.append(contents, copied, contents.length()).toString();
    }
}
