package com.endava.cats.fuzzer.rules;

import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.fuzzer.rules.LintRuleDocument.LintRule;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleExpectation;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleSeverity;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleTarget;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public final class LintRuleParser {
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());
    private static final Pattern VAR_PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");
    private static final Pattern REGEX_LITERAL_PREDICATE =
            Pattern.compile("(?i)\\b(?:not\\s+)?matches\\s+(?:'([^']*)'|\"([^\"]*)\")");

    private LintRuleParser() {
    }

    public static LintRuleDocument parseFiles(List<File> ruleFiles) {
        if (ruleFiles == null || ruleFiles.isEmpty()) {
            return new LintRuleDocument(Map.of(), List.of(), List.of(), List.of());
        }
        MergedRuleSections merged = new MergedRuleSections();
        ImportContext ctx = new ImportContext(new LinkedHashSet<>(), new LinkedHashSet<>());
        for (File file : ruleFiles) {
            if (file == null || !file.exists() || !file.isFile()) {
                throw new CatsUsageException("Custom lint rules file does not exist: " + file);
            }
            parsePath(toNormalizedPath(file.toPath()), ctx, merged);
        }
        return merged.toDocument();
    }

    public static LintRuleDocument parseContent(String yamlContent) {
        if (StringUtils.isBlank(yamlContent)) {
            throw new CatsUsageException("Custom lint rules YAML content is empty");
        }
        try {
            JsonNode root = YAML_MAPPER.readTree(yamlContent);
            MergedRuleSections merged = new MergedRuleSections();
            parseRootNode(root, null, new ImportContext(new LinkedHashSet<>(), new LinkedHashSet<>()), merged);
            return merged.toDocument();
        } catch (IOException e) {
            throw new CatsUsageException("Unable to parse custom lint rules YAML: " + e.getMessage());
        }
    }

    private static void parsePath(Path path, ImportContext ctx, MergedRuleSections merged) {
        if (!ctx.activeChain().add(path)) {
            throw new CatsUsageException("Cyclic import detected in lint rules file: " + path);
        }
        if (!ctx.loadedFiles().add(path)) {
            ctx.activeChain().remove(path);
            return;
        }
        try {
            String content = Files.readString(path);
            JsonNode root = YAML_MAPPER.readTree(content);
            parseRootNode(root, path.getParent(), ctx, merged);
        } catch (IOException e) {
            throw new CatsUsageException("Unable to read custom lint rules file '%s': %s".formatted(path, e.getMessage()));
        } finally {
            ctx.activeChain().remove(path);
        }
    }

    private static void parseRootNode(JsonNode root, Path baseDir, ImportContext ctx, MergedRuleSections merged) {
        if (root == null || root.isNull() || !root.isObject()) {
            throw new CatsUsageException("Custom lint rules YAML root must be a mapping containing 'rules:' (or 'imports:')");
        }
        processImports(root.get("imports"), baseDir, ctx, merged);
        collectVariables(root.get("variables"), merged.variables);
        collectTagList(root.get("ruleTags"), merged.ruleTags);
        collectTagList(root.get("skipRuleTags"), merged.skipRuleTags);
        collectRules(root.get("rules"), merged);
    }

    private static void processImports(JsonNode importsNode, Path baseDir, ImportContext ctx, MergedRuleSections merged) {
        if (importsNode == null || importsNode.isNull()) {
            return;
        }
        if (!importsNode.isTextual() && !importsNode.isArray()) {
            throw new CatsUsageException("Invalid 'imports' in custom lint rules YAML: expected a file path or list of file paths");
        }
        List<String> importPaths = readStringList(importsNode);
        for (String importPath : importPaths) {
            Path resolved = baseDir != null ? baseDir.resolve(importPath) : Path.of(importPath);
            Path normalized = toNormalizedPath(resolved);
            if (!Files.exists(normalized) || !Files.isRegularFile(normalized)) {
                throw new CatsUsageException("Imported lint rules file does not exist: " + resolved);
            }
            parsePath(normalized, ctx, merged);
        }
    }

    private static void collectVariables(JsonNode varsNode, Map<String, String> target) {
        if (varsNode == null || !varsNode.isObject()) {
            return;
        }
        varsNode.properties().forEach(entry -> {
            if (entry.getValue() != null && !entry.getValue().isNull()) {
                target.put(entry.getKey(), entry.getValue().asText());
            }
        });
    }

    private static void collectTagList(JsonNode node, Set<String> target) {
        readStringList(node).stream()
                .map(tag -> tag.toLowerCase(Locale.ROOT))
                .forEach(target::add);
    }

    private static void collectRules(JsonNode rulesNode, MergedRuleSections merged) {
        if (rulesNode == null || rulesNode.isNull()) {
            return;
        }
        if (!rulesNode.isArray()) {
            throw new CatsUsageException("'rules' in custom lint rules YAML must be a list");
        }
        int idx = 0;
        for (JsonNode ruleNode : rulesNode) {
            idx++;
            LintRule rule = parseSingleRule(ruleNode, idx, merged.variables);
            merged.rulesByName.put(rule.name(), rule);
        }
    }

    private static LintRule parseSingleRule(JsonNode node, int index, Map<String, String> variables) {
        if (node == null || !node.isObject()) {
            throw new CatsUsageException("Lint rule #%d must be a YAML mapping".formatted(index));
        }
        String name = textField(node, "name");
        if (StringUtils.isBlank(name)) {
            throw new CatsUsageException("Lint rule #%d is missing required 'name'".formatted(index));
        }
        String description = textField(node, "description");
        List<String> tags = readStringList(node.get("tags"));
        RuleSeverity severity = parseSeverity(name, textField(node, "severity"));
        RuleTarget target = parseTarget(name, firstNonBlank(textField(node, "on"), textField(node, "target")));
        String when = substituteKnownVars(firstNonBlank(textField(node, "when"), textField(node, "if")), variables);
        validateRegexLiterals(name, when);
        RuleExpectation expect = parseExpectation(name, node.get("expect"), variables);
        return new LintRule(name.trim(), description, tags, severity, target, when, expect);
    }

    private static void validateRegexLiterals(String ruleName, String expression) {
        if (StringUtils.isBlank(expression)) {
            return;
        }
        Matcher matcher = REGEX_LITERAL_PREDICATE.matcher(expression);
        while (matcher.find()) {
            String regex = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            if (regex != null && !regex.contains("${")) {
                compileOrThrow(ruleName, regex);
            }
        }
    }

    private static void compileOrThrow(String ruleName, String regex) {
        try {
            Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            throw new CatsUsageException("Rule '%s' has invalid regex '%s': %s".formatted(ruleName, regex, e.getDescription()));
        }
    }

    private static RuleSeverity parseSeverity(String ruleName, String raw) {
        return RuleSeverity.fromString(raw).orElseThrow(() ->
                new CatsUsageException("Rule '%s' has invalid severity '%s' (expected 'warn' or 'error')".formatted(ruleName, raw)));
    }

    private static RuleTarget parseTarget(String ruleName, String raw) {
        return RuleTarget.fromString(raw).orElseThrow(() ->
                new CatsUsageException("Rule '%s' has missing or invalid 'on' target '%s' (expected one of: contract, server, operation, parameter, response, schema, property)"
                        .formatted(ruleName, raw)));
    }

    private static RuleExpectation parseExpectation(String ruleName, JsonNode expectNode, Map<String, String> variables) {
        if (expectNode == null || !expectNode.isObject()) {
            throw new CatsUsageException("Rule '%s' is missing required 'expect' mapping".formatted(ruleName));
        }
        List<String> that = readStringList(expectNode.get("that")).stream()
                .map(expr -> substituteKnownVars(expr, variables))
                .toList();
        that.forEach(expr -> validateRegexLiterals(ruleName, expr));
        String consistent = substituteKnownVars(textField(expectNode, "consistent"), variables);
        String unique = substituteKnownVars(textField(expectNode, "unique"), variables);
        boolean forbid = expectNode.path("forbid").asBoolean(false);
        boolean require = expectNode.path("require").asBoolean(false);
        if (forbid && require) {
            throw new CatsUsageException("Rule '%s' cannot set both 'expect.forbid' and 'expect.require'".formatted(ruleName));
        }
        RuleExpectation expectation = new RuleExpectation(that, consistent, unique, forbid, require);
        if (expectation.isEmpty()) {
            throw new CatsUsageException("Rule '%s' must define at least one expectation under 'expect' (that, consistent, unique, forbid, or require)"
                    .formatted(ruleName));
        }
        return expectation;
    }

    static String substituteKnownVars(String input, Map<String, String> variables) {
        if (StringUtils.isBlank(input) || variables.isEmpty()) {
            return input;
        }
        Matcher matcher = VAR_PLACEHOLDER.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1).trim();
            String replacement = variables.containsKey(key) ? variables.get(key) : matcher.group(0);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static List<String> readStringList(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (node.isTextual()) {
            String text = node.asText().trim();
            return text.isEmpty() ? List.of() : List.of(text);
        }
        if (!node.isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (item != null && !item.isNull() && StringUtils.isNotBlank(item.asText())) {
                result.add(item.asText().trim());
            }
        }
        return result;
    }

    private static String textField(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && !value.isNull() ? value.asText() : null;
    }

    private static String firstNonBlank(String primary, String fallback) {
        return StringUtils.isNotBlank(primary) ? primary : fallback;
    }

    private static Path toNormalizedPath(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private record ImportContext(Set<Path> activeChain, Set<Path> loadedFiles) {
    }

    private static final class MergedRuleSections {
        private final Map<String, String> variables = new LinkedHashMap<>();
        private final Set<String> ruleTags = new LinkedHashSet<>();
        private final Set<String> skipRuleTags = new LinkedHashSet<>();
        private final Map<String, LintRule> rulesByName = new LinkedHashMap<>();

        private LintRuleDocument toDocument() {
            return new LintRuleDocument(variables, List.copyOf(ruleTags), List.copyOf(skipRuleTags),
                    List.copyOf(rulesByName.values()));
        }
    }
}
