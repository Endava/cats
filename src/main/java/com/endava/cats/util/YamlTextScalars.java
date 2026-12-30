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
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Swagger Parser reads YAML 1.1, where unquoted {@code OFF}, {@code no} or {@code 12:30} are booleans and numbers.
 * OpenAPI uses YAML 1.2, where they are text. This quotes them wherever a contract declares text: enum values, defaults
 * and examples of string schemas, names of properties, headers and components, and lists of required properties.
 * In structured examples it quotes names, times, which are never meant as numbers, and the values which their schemas declare as text.
 */
final class YamlTextScalars {
    private static final Set<String> BOOLEAN_TEXT_SCALARS = Set.of(
            "yes", "Yes", "YES", "no", "No", "NO", "on", "On", "ON", "off", "Off", "OFF");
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
        if (StringUtils.isBlank(contents) || contents.stripLeading().startsWith("{") || !mayContainTextScalar(contents)) {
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
        } else if (node instanceof ScalarNode scalar && isTimeScalar(scalar.getValue())) {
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
                && isTextScalarValue(scalar.getValue());
    }

    private static boolean mayContainTextScalar(String contents) {
        int len = contents.length();
        int i = 0;
        while (i < len) {
            if (!isTokenStart(contents, i)) {
                i++;
                continue;
            }
            int end = scanScalarTokenEnd(contents, i);
            if (end > i && hasTextScalarAt(contents, i, end)) {
                return true;
            }
            i = Math.max(end, i + 1);
        }
        return false;
    }

    private static boolean isTokenStart(String text, int index) {
        return index == 0 || isLeadDelimiter(text.charAt(index - 1));
    }

    private static boolean isLeadDelimiter(char ch) {
        return Character.isWhitespace(ch) || ch == '[' || ch == '{' || ch == ',';
    }

    private static boolean isTrailDelimiter(char ch) {
        return ch == ',' || ch == ']' || ch == '}' || ch == ':' || ch == '#' || ch == '\n' || ch == '\r';
    }

    private static int scanScalarTokenEnd(String text, int start) {
        int pos = start;
        while (pos < text.length() && isScalarCandidateChar(text.charAt(pos))) {
            pos++;
        }
        return pos;
    }

    private static boolean isScalarCandidateChar(char ch) {
        return isAsciiDigit(ch) || (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
                || ch == '+' || ch == '-' || ch == '_' || ch == '.' || ch == ':';
    }

    private static boolean hasTextScalarAt(String text, int start, int rawEnd) {
        for (int colon = text.indexOf(':', start); colon >= 0 && colon < rawEnd; colon = text.indexOf(':', colon + 1)) {
            if (colon > start && isTextScalarValue(text.substring(start, colon))) {
                return true;
            }
        }
        int end = rawEnd;
        while (end > start && text.charAt(end - 1) == ':') {
            end--;
        }
        if (end == start) {
            return false;
        }
        int afterWs = end;
        while (afterWs < text.length() && Character.isWhitespace(text.charAt(afterWs))
                && text.charAt(afterWs) != '\n' && text.charAt(afterWs) != '\r') {
            afterWs++;
        }
        boolean validBoundary = afterWs == text.length() || isTrailDelimiter(text.charAt(afterWs));
        return validBoundary && isTextScalarValue(text.substring(start, end));
    }

    private static boolean isTextScalarValue(String value) {
        return BOOLEAN_TEXT_SCALARS.contains(value)
                || isSexagesimalScalar(value)
                || isUnderscoreIntegerScalar(value);
    }

    private static boolean isTimeScalar(String value) {
        int pos = skipAsciiDigits(value, 0);
        return pos > 0 && consumeSexagesimalSegments(value, pos) == value.length();
    }

    private static boolean isSexagesimalScalar(String value) {
        int len = value.length();
        int pos = skipOptionalSign(value);
        if (pos >= len || !isAsciiDigit(value.charAt(pos))) {
            return false;
        }
        pos++;
        while (pos < len && (isAsciiDigit(value.charAt(pos)) || value.charAt(pos) == '_')) {
            pos++;
        }
        int afterSegments = consumeSexagesimalSegments(value, pos);
        if (afterSegments <= pos) {
            return false;
        }
        pos = afterSegments;
        if (pos < len && value.charAt(pos) == '.') {
            pos = skipAsciiDigits(value, pos + 1);
        }
        return pos == len;
    }

    private static int consumeSexagesimalSegments(String value, int start) {
        int len = value.length();
        int pos = start;
        int segments = 0;
        while (pos < len && value.charAt(pos) == ':') {
            int digitStart = pos + 1;
            int digitEnd = skipAsciiDigits(value, digitStart);
            int digitCount = digitEnd - digitStart;
            boolean validPart = digitCount == 1 || (digitCount == 2 && value.charAt(digitStart) <= '5');
            if (!validPart) {
                return -1;
            }
            pos = digitEnd;
            segments++;
        }
        return segments > 0 ? pos : -1;
    }

    private static boolean isUnderscoreIntegerScalar(String value) {
        int len = value.length();
        int pos = skipOptionalSign(value);
        int afterFirst = skipAsciiDigits(value, pos);
        if (afterFirst == pos || afterFirst >= len || value.charAt(afterFirst) != '_') {
            return false;
        }
        pos = afterFirst;
        while (pos < len && value.charAt(pos) == '_') {
            int next = skipAsciiDigits(value, pos + 1);
            if (next == pos + 1) {
                return false;
            }
            pos = next;
        }
        return pos == len;
    }

    private static int skipOptionalSign(String value) {
        return !value.isEmpty() && (value.charAt(0) == '+' || value.charAt(0) == '-') ? 1 : 0;
    }

    private static int skipAsciiDigits(String value, int start) {
        int pos = start;
        while (pos < value.length() && isAsciiDigit(value.charAt(pos))) {
            pos++;
        }
        return pos;
    }

    private static boolean isAsciiDigit(char ch) {
        return ch >= '0' && ch <= '9';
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
