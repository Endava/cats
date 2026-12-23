package com.endava.cats.config;

import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.fuzzer.special.FunctionalFlowParser;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Loads, validates against {@code cats-config.schema.json}, and normalizes a {@code cats.yml} / {@code cats.yaml} file
 * into an immutable {@link CatsProjectConfig}.
 */
public final class CatsProjectConfigLoader {
    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(CatsProjectConfigLoader.class);
    private static final String SCHEMA_RESOURCE = "cats-config.schema.json";
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private static final List<String> SUBCOMMAND_SECTIONS = List.of(
            "lint", "triage", "compare", "replay", "smoke", "run", "random", "template");

    private static final Set<String> PATH_VALUED_OPTIONS = Set.of(
            "contract", "overlay", "changedSince", "markdownOut",
            "headers", "refData", "queryParams", "correlations", "correlate", "wfcAuth",
            "baseline", "target", "envFile", "profileFile", "functionalFlow", "securityFlow",
            "sslKeystore", "mutators", "operationPrefixMapFile", "output", "report", "words",
            "exportHar", "exportFlow", "exportRefData", "exportCorrelations", "exportContractPatch",
            "exportReproducers");

    private static final Set<String> SCRIPT_PATH_OPTIONS = Set.of("authRefreshScript", "ars");

    private static final Set<String> SPLITTABLE_MAP_OPTIONS = Set.of("oneOfSelection", "anyOfSelection");

    private static final Map<String, String> TOP_LEVEL_SECTION_BY_MAP_OPTION = Map.of(
            "header", "headers",
            "refDataParam", "refData",
            "queryParam", "queryParams",
            "urlParam", "urlParams");

    private static final Set<String> RESTRICTED_AUTO_DISCOVERY_OPTIONS = Set.of("authrefreshscript", "ars");
    private static final int MAX_MASK_PATTERN_LENGTH = 500;
    private static final int MAX_MASK_RULES = 100;

    private CatsProjectConfigLoader() {
    }

    public static CatsProjectConfig load(Path configPath, boolean explicitlySupplied) {
        Path normalizedPath = configPath.toAbsolutePath().normalize();
        JsonNode root = readYamlRoot(normalizedPath);
        validateAgainstSchema(root, normalizedPath);

        Path baseDir = normalizedPath.getParent();
        Map<String, String> rootDefaults = extractRootOptionDefaults(root, baseDir, explicitlySupplied);
        Map<String, Map<String, String>> subcommandDefaults = extractSubcommandDefaults(root, baseDir, explicitlySupplied);

        return new CatsProjectConfig(
                normalizedPath,
                explicitlySupplied,
                rootDefaults,
                subcommandDefaults,
                extractScopedMap(root.get("headers")),
                extractScopedMap(root.get("refData")),
                extractScopedMap(root.get("queryParams")),
                extractObjectMap(root.get("urlParams")),
                FunctionalFlowParser.parseCorrelationsNode(root.get("correlations")),
                extractProfiles(root.get("profiles")),
                extractFuzzersConfig(root.get("fuzzersConfig")),
                extractStringSet(root.get("errorLeaksKeywords")),
                extractStringList(root.get("pathsRunOrder")),
                extractFingerprinting(root.get("fingerprinting"), normalizedPath),
                extractResponseStatusMapping(root.get("responseStatusMapping"), normalizedPath));
    }

    private static final class SchemaHolder {
        private static final Schema INSTANCE = loadCompiledSchema();

        private static Schema loadCompiledSchema() {
            try (InputStream in = CatsProjectConfigLoader.class.getClassLoader().getResourceAsStream(SCHEMA_RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("Bundled CATS config schema resource not found: " + SCHEMA_RESOURCE);
                }
                String schemaJson = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                SchemaRegistry registry = SchemaRegistry.withDialect(
                        Dialects.getDraft202012(),
                        builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources(false)));
                Schema schema = registry.getSchema(schemaJson);
                schema.initializeValidators();
                return schema;
            } catch (IOException e) {
                throw new IllegalStateException("Unable to load CATS config schema resource: " + SCHEMA_RESOURCE, e);
            }
        }
    }

    private static JsonNode readYamlRoot(Path configPath) {
        try {
            String content = Files.readString(configPath, StandardCharsets.UTF_8);
            JsonNode parsed = YAML_MAPPER.readTree(content);
            if (parsed == null || parsed.isMissingNode() || parsed.isNull()) {
                return JSON_MAPPER.createObjectNode();
            }
            return parsed;
        } catch (IOException e) {
            throw new CatsConfigValidationException(
                    "Unable to parse CATS config file %s: %s".formatted(configPath, e.getMessage()), e);
        }
    }

    private static void validateAgainstSchema(JsonNode root, Path configPath) {
        try {
            String jsonPayload = JSON_MAPPER.writeValueAsString(root);
            List<String> errors = SchemaHolder.INSTANCE.validate(jsonPayload, InputFormat.JSON,
                            ctx -> ctx.executionConfig(cfg -> cfg.formatAssertionsEnabled(false)))
                    .stream()
                    .map(CatsProjectConfigLoader::formatValidationError)
                    .distinct()
                    .toList();
            if (!errors.isEmpty()) {
                throw new CatsConfigValidationException(
                        "Invalid CATS configuration in %s:%n  - %s".formatted(configPath, String.join(System.lineSeparator() + "  - ", errors)));
            }
        } catch (IOException e) {
            throw new CatsConfigValidationException(
                    "Unable to validate CATS config file %s: %s".formatted(configPath, e.getMessage()), e);
        }
    }

    private static String formatValidationError(Error error) {
        String location = String.valueOf(error.getInstanceLocation());
        if (location.isBlank()) {
            location = "$";
        }
        return location + ": " + error.getMessage();
    }

    private static Map<String, String> extractRootOptionDefaults(JsonNode root, Path baseDir, boolean explicitlySupplied) {
        Map<String, String> defaults = new LinkedHashMap<>();
        appendOptionMap(root.get("options"), baseDir, explicitlySupplied, defaults);
        putTopLevelScalar(root, "contract", baseDir, defaults);
        putTopLevelScalar(root, "server", baseDir, defaults);
        putTopLevelScalar(root, "profile", baseDir, defaults);
        putTopLevelOption(root, "overlay", baseDir, defaults);
        appendOptionMap(root.get("qualityGate"), baseDir, explicitlySupplied, defaults);
        return defaults;
    }

    private static void putTopLevelOption(JsonNode root, String key, Path baseDir, Map<String, String> target) {
        JsonNode valueNode = root.get(key);
        String formatted = formatOptionValue(key, valueNode, baseDir);
        if (formatted != null) {
            target.put(key, formatted);
        }
    }

    private static Map<String, Map<String, String>> extractSubcommandDefaults(
            JsonNode root, Path baseDir, boolean explicitlySupplied) {
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        for (String subcommand : SUBCOMMAND_SECTIONS) {
            JsonNode section = root.get(subcommand);
            if (section != null && section.isObject()) {
                Map<String, String> subDefaults = new LinkedHashMap<>();
                appendOptionMap(section, baseDir, explicitlySupplied, subDefaults);
                if (!subDefaults.isEmpty()) {
                    result.put(subcommand, subDefaults);
                }
            }
        }
        return result;
    }

    private static void putTopLevelScalar(JsonNode root, String key, Path baseDir, Map<String, String> target) {
        JsonNode valueNode = root.get(key);
        if (valueNode != null && !valueNode.isNull()) {
            target.put(key, resolveOptionValue(key, valueNode.asText(), baseDir));
        }
    }

    private static void appendOptionMap(JsonNode mapNode, Path baseDir, boolean explicitlySupplied, Map<String, String> target) {
        if (mapNode == null || !mapNode.isObject()) {
            return;
        }
        mapNode.properties().forEach(entry -> {
            String key = entry.getKey();
            if (isRestrictedOnAutoDiscovery(key, explicitlySupplied)) {
                LOGGER.warn("Ignoring '{}' in auto-discovered cats.yml for security; pass --configFile explicitly to enable it.", key);
                return;
            }
            String formatted = formatOptionValue(key, entry.getValue(), baseDir);
            if (formatted != null) {
                target.put(key, formatted);
            }
        });
    }

    private static boolean isRestrictedOnAutoDiscovery(String optionName, boolean explicitlySupplied) {
        String normalized = optionName.replace("-", "").toLowerCase(Locale.ROOT);
        return !explicitlySupplied && RESTRICTED_AUTO_DISCOVERY_OPTIONS.contains(normalized);
    }

    private static String formatOptionValue(String key, JsonNode valueNode, Path baseDir) {
        if (valueNode == null || valueNode.isNull()) {
            return null;
        }
        if (valueNode.isArray()) {
            List<String> items = new ArrayList<>();
            valueNode.forEach(item -> items.add(resolveOptionValue(key, item.asText(), baseDir)));
            return String.join(",", items);
        }
        if (valueNode.isObject()) {
            if (valueNode.size() > 1 && !SPLITTABLE_MAP_OPTIONS.contains(key)) {
                String topLevelSection = TOP_LEVEL_SECTION_BY_MAP_OPTION.get(key);
                String guidance = topLevelSection != null
                        ? "use the top-level '%s:' section in cats.yml instead".formatted(topLevelSection)
                        : "pass repeated CLI flags instead";
                throw new CatsConfigValidationException(
                        "Option '%s' cannot accept multiple entries as a YAML map in cats.yml; %s.".formatted(key, guidance));
            }
            return valueNode.properties().stream()
                    .map(entry -> entry.getKey() + "=" + entry.getValue().asText())
                    .collect(Collectors.joining(","));
        }
        return resolveOptionValue(key, valueNode.asText(), baseDir);
    }

    private static String resolveOptionValue(String optionName, String value, Path baseDir) {
        if (baseDir == null || value == null || value.isBlank()) {
            return value;
        }
        if ("data".equals(optionName) && value.startsWith("@") && value.length() > 1) {
            return "@" + resolveRelativePath(value.substring(1), baseDir);
        }
        if (!shouldResolvePath(optionName, value)) {
            return value;
        }
        return resolveRelativePath(value, baseDir);
    }

    private static String resolveRelativePath(String value, Path baseDir) {
        if (value.startsWith("http://") || value.startsWith("https://") || value.startsWith("$$") || value.startsWith("git:")) {
            return value;
        }
        try {
            Path parsed = Path.of(value);
            return parsed.isAbsolute() ? value : baseDir.resolve(parsed).normalize().toString();
        } catch (InvalidPathException _) {
            return value;
        }
    }

    private static boolean shouldResolvePath(String optionName, String value) {
        if (PATH_VALUED_OPTIONS.contains(optionName)) {
            return true;
        }
        return SCRIPT_PATH_OPTIONS.contains(optionName) && (value.contains("/") || value.contains("\\"));
    }

    private static Map<String, Map<String, Object>> extractScopedMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, Map<String, Object>> scoped = new LinkedHashMap<>();
        node.properties().forEach(entry -> scoped.put(entry.getKey(), extractObjectMap(entry.getValue())));
        return scoped;
    }

    private static Map<String, Object> extractObjectMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        node.properties().forEach(entry -> result.put(entry.getKey(), convertJsonNode(entry.getValue())));
        return result;
    }

    private static Object convertJsonNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isIntegralNumber()) {
            return node.longValue();
        }
        if (node.isFloatingPointNumber()) {
            return node.decimalValue();
        }
        if (node.isTextual()) {
            return node.textValue();
        }
        return YAML_MAPPER.convertValue(node, Object.class);
    }

    private static Map<String, ProfileLoader.Profile> extractProfiles(JsonNode profilesNode) {
        if (profilesNode == null || !profilesNode.isObject()) {
            return Map.of();
        }
        Map<String, ProfileLoader.Profile> profiles = new LinkedHashMap<>();
        profilesNode.properties().forEach(entry -> {
            String name = entry.getKey();
            JsonNode def = entry.getValue();
            String description = def.has("description") && !def.get("description").isNull()
                    ? def.get("description").asText()
                    : "";
            List<String> fuzzers = extractStringList(def.get("fuzzers"));
            List<String> extendsProfiles = extractProfileExtends(def.get("extends"));
            profiles.put(name, new ProfileLoader.Profile(name, description, fuzzers, extendsProfiles));
        });
        return profiles;
    }

    private static List<String> extractProfileExtends(JsonNode extendsNode) {
        if (extendsNode == null || extendsNode.isNull()) {
            return List.of();
        }
        if (extendsNode.isTextual()) {
            String parent = extendsNode.asText().trim();
            return parent.isEmpty() ? List.of() : List.of(parent);
        }
        if (extendsNode.isArray()) {
            return extractStringList(extendsNode).stream()
                    .map(String::trim)
                    .filter(Predicate.not(String::isEmpty))
                    .toList();
        }
        return List.of();
    }

    private static Properties extractFuzzersConfig(JsonNode node) {
        Properties props = new Properties();
        if (node != null && node.isObject()) {
            node.properties().forEach(entry -> props.setProperty(entry.getKey(), entry.getValue().asText()));
        }
        return props;
    }

    private static Set<String> extractStringSet(JsonNode node) {
        if (node == null || !node.isArray()) {
            return Set.of();
        }
        Set<String> set = new LinkedHashSet<>();
        node.forEach(item -> set.add(item.asText()));
        return Collections.unmodifiableSet(set);
    }

    private static List<String> extractStringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        node.forEach(item -> list.add(item.asText()));
        return List.copyOf(list);
    }

    private static FingerprintingConfig extractFingerprinting(JsonNode node, Path configPath) {
        if (node == null || !node.isObject()) {
            return FingerprintingConfig.EMPTY;
        }
        List<FingerprintingConfig.MaskRule> masks = extractMaskRules(node.get("masks"), configPath);
        List<String> libraryFrames = extractTrimmedList(node.get("libraryFrames"));
        Set<String> ignoreFields = extractTrimmedSet(node.get("ignoreFields"));
        Set<String> genericCodes = extractTrimmedSet(node.get("genericCodes"));
        return new FingerprintingConfig(masks, libraryFrames, ignoreFields, genericCodes);
    }

    private static List<FingerprintingConfig.MaskRule> extractMaskRules(JsonNode masksNode, Path configPath) {
        if (masksNode == null || !masksNode.isArray()) {
            return List.of();
        }
        if (masksNode.size() > MAX_MASK_RULES) {
            throw new CatsConfigValidationException(
                    "Invalid CATS configuration in %s: fingerprinting.masks exceeds maximum of %d rules"
                            .formatted(configPath, MAX_MASK_RULES));
        }
        List<FingerprintingConfig.MaskRule> rules = new ArrayList<>(masksNode.size());
        for (int i = 0; i < masksNode.size(); i++) {
            rules.add(parseMaskRule(masksNode.get(i), i, configPath));
        }
        return List.copyOf(rules);
    }

    private static FingerprintingConfig.MaskRule parseMaskRule(JsonNode item, int index, Path configPath) {
        String patternText = item.isTextual() ? item.asText() : item.path("pattern").asText("");
        String replacement = item.isObject() && item.has("replacement") && !item.get("replacement").isNull()
                ? item.get("replacement").asText().strip()
                : FingerprintingConfig.DEFAULT_MASK_REPLACEMENT;
        Pattern compiled = compileMaskPattern(patternText, index, configPath);
        return new FingerprintingConfig.MaskRule(patternText, compiled, replacement);
    }

    private static Pattern compileMaskPattern(String patternText, int index, Path configPath) {
        if (patternText == null || patternText.isBlank()) {
            throw new CatsConfigValidationException(
                    "Invalid CATS configuration in %s: fingerprinting.masks[%d] pattern must not be blank".formatted(configPath, index));
        }
        if (patternText.length() > MAX_MASK_PATTERN_LENGTH) {
            throw new CatsConfigValidationException(
                    "Invalid CATS configuration in %s: fingerprinting.masks[%d] pattern exceeds %d characters"
                            .formatted(configPath, index, MAX_MASK_PATTERN_LENGTH));
        }
        Pattern compiled;
        try {
            compiled = Pattern.compile(patternText);
        } catch (PatternSyntaxException e) {
            throw new CatsConfigValidationException(
                    "Invalid CATS configuration in %s: fingerprinting.masks[%d] has invalid regex '%s': %s"
                            .formatted(configPath, index, patternText, e.getDescription()), e);
        }
        if (matchesZeroLength(compiled)) {
            throw new CatsConfigValidationException(
                    "Invalid CATS configuration in %s: fingerprinting.masks[%d] regex '%s' matches an empty string and would corrupt error messages"
                            .formatted(configPath, index, patternText));
        }
        return compiled;
    }

    private static boolean matchesZeroLength(Pattern compiled) {
        return Stream.of("", "a", "Z", "0", " ", "_", "-", ".", "foo bar", "exit").anyMatch(probe -> {
            Matcher matcher = compiled.matcher(probe);
            return matcher.find() && matcher.start() == matcher.end();
        });
    }

    private static List<String> extractTrimmedList(JsonNode node) {
        return extractStringList(node).stream().map(String::strip).filter(Predicate.not(String::isEmpty)).toList();
    }

    private static Set<String> extractTrimmedSet(JsonNode node) {
        return extractStringList(node).stream().map(String::strip).filter(Predicate.not(String::isEmpty))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static ResponseStatusMappingConfig extractResponseStatusMapping(JsonNode node, Path configPath) {
        if (node == null || !node.isObject()) {
            return ResponseStatusMappingConfig.EMPTY;
        }
        String field = node.path("field").asText("").strip();
        if (field.isEmpty()) {
            throw new CatsConfigValidationException(
                    "Invalid CATS configuration in %s: responseStatusMapping.field must not be blank".formatted(configPath));
        }
        Set<Integer> whenStatuses = extractHttpStatusSet(node.get("whenHttpStatus"), configPath);
        Map<String, Integer> values = extractStatusValueMap(node.get("values"), configPath);
        return new ResponseStatusMappingConfig(field, whenStatuses, values, node.has("values"));
    }

    private static Set<Integer> extractHttpStatusSet(JsonNode node, Path configPath) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            return ResponseStatusMappingConfig.DEFAULT_WHEN_HTTP_STATUS;
        }
        Set<Integer> codes = new LinkedHashSet<>();
        for (int i = 0; i < node.size(); i++) {
            codes.add(requireValidHttpStatus(node.get(i), "responseStatusMapping.whenHttpStatus[%d]".formatted(i), configPath));
        }
        return codes;
    }

    private static Map<String, Integer> extractStatusValueMap(JsonNode node, Path configPath) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, Integer> values = new LinkedHashMap<>();
        node.properties().forEach(entry -> values.put(
                entry.getKey(),
                requireValidHttpStatus(entry.getValue(), "responseStatusMapping.values.%s".formatted(entry.getKey()), configPath)));
        return values;
    }

    private static int requireValidHttpStatus(JsonNode node, String location, Path configPath) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()
                || !ResponseStatusMappingConfig.isValidHttpStatus(node.intValue())) {
            throw new CatsConfigValidationException(
                    "Invalid CATS configuration in %s: %s must be an integer HTTP status between 100 and 599"
                            .formatted(configPath, location));
        }
        return node.intValue();
    }
}
