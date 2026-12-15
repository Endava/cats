package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.api.SchemaLocation;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.openapi.raw.RawNodeLocation;
import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.WordUtils;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

@Linter
@Singleton
public class SchemaTypeAndFormatHygieneLinter extends BaseLinter {
    private static final int MIN_DUPLICATE_SCHEMA_PROPERTIES = 4;
    private static final Map<String, String> FORMAT_TYPO_SUGGESTIONS = Map.of(
            "base64", "byte",
            "datetime", "date-time",
            "guid", "uuid",
            "int", "int32",
            "long", "int64",
            "url", "uri",
            "bool", "(omit format on boolean)",
            "boolean", "(omit format on boolean)"
    );
    private static final Set<String> NON_NEGATIVE_COUNT_FIELDS = Set.of(
            "count", "total", "totalcount", "totalelements", "totalpages",
            "pagesize", "limit", "offset", "page", "size", "quantity",
            "retrycount", "attemptcount"
    );

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());
    private final CatsGlobalContext globalContext;

    public SchemaTypeAndFormatHygieneLinter(TestCaseListener tcl, CatsGlobalContext globalContext) {
        super(tcl);
        this.globalContext = globalContext;
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check schemas for type/keyword mismatches, enum duplicates and type mismatches, format typos/drift, non-negative count bounds, name collisions, and duplicate component schemas");
        testCaseListener.addExpectedResult(log, "Schemas must use matching type keywords, valid typed unique enums, consistent standard formats, non-negative bounds on counts, and avoid codegen name clashes or duplicate definitions");
        super.addDefaultsForPathAgnosticFuzzers();

        OpenAPI openAPI = data.getOpenApi();
        if (openAPI == null) {
            testCaseListener.skipTest(log, "OpenAPI specification not available");
            return;
        }

        Optional<RawOpenApiDocument> rawDoc = globalContext != null ? globalContext.getRawOpenApiDocument() : Optional.empty();
        HygieneState state = new HygieneState(OpenApiUtils.getComponentSchemas(openAPI), rawDoc.isPresent());
        rawDoc.ifPresent(doc -> doc.walkObjects((loc, node) -> inspectRawSchemaNode(loc, node, state.errors())));
        SchemaWalker.walk(openAPI, (loc, schema) -> inspectSchema(loc, schema, state));
        inspectComponentSchemas(state);
        reportFormatSpellingDrift(state);

        reportFindings(data, state);
    }

    private void reportFindings(FuzzingData data, HygieneState state) {
        if (!state.errors().isEmpty()) {
            List<String> all = new ArrayList<>(state.errors());
            all.addAll(state.warnings());
            testCaseListener.reportResultError(log, data, "Schema type or enum integrity errors found", String.join("\n", all));
        } else if (!state.warnings().isEmpty()) {
            testCaseListener.reportResultWarn(log, data, "Schema format or structure hygiene issues found", String.join("\n", state.warnings()));
        } else {
            testCaseListener.reportResultInfo(log, data, "All schemas pass type, enum, format, and structural hygiene checks");
        }
    }

    private static void inspectRawSchemaNode(RawNodeLocation loc, JsonNode node, Set<String> errors) {
        if (RawOpenApiDocument.isInsideSampleValue(loc.pointer())) {
            return;
        }
        String rawType = extractRawPrimaryType(node);
        if ("object".equalsIgnoreCase(rawType) && node.has("items")) {
            errors.add("Schema '%s' declares type 'object' together with 'items' (valid only on arrays)".formatted(loc.formatted()));
        }
        if ("array".equalsIgnoreCase(rawType) && node.has("properties") && node.get("properties").isObject() && !node.get("properties").isEmpty()) {
            errors.add("Schema '%s' declares type 'array' together with 'properties' (valid only on objects)".formatted(loc.formatted()));
        }
        JsonNode enumNode = node.get("enum");
        if (enumNode != null && enumNode.isArray()) {
            checkRawEnumIntegrity(loc.formatted(), rawType, enumNode, errors);
        }
    }

    private static String extractRawPrimaryType(JsonNode node) {
        JsonNode typeNode = node.get("type");
        if (typeNode == null) {
            return null;
        }
        if (typeNode.isTextual()) {
            return typeNode.asText();
        }
        if (typeNode.isArray()) {
            for (JsonNode item : typeNode) {
                if (item.isTextual() && !"null".equalsIgnoreCase(item.asText())) {
                    return item.asText();
                }
            }
        }
        return null;
    }

    private static void checkRawEnumIntegrity(String location, String rawType, JsonNode enumNode, Set<String> errors) {
        Set<String> seen = new HashSet<>();
        for (JsonNode val : enumNode) {
            String key = canonicalJsonEnumKey(val);
            if (!seen.add(key)) {
                errors.add("Schema '%s' contains duplicate enum value '%s'".formatted(location, val.isTextual() ? val.asText() : val.toString()));
            }
            if (!val.isNull() && rawType != null && !matchesJsonEnumType(val, rawType)) {
                errors.add("Schema '%s' enum value '%s' does not match declared type '%s'"
                        .formatted(location, val.isTextual() ? val.asText() : val.toString(), rawType));
            }
        }
    }

    private static String canonicalJsonEnumKey(JsonNode val) {
        if (val == null || val.isNull()) {
            return "<null>";
        }
        if (val.isNumber()) {
            return "N:" + val.decimalValue().stripTrailingZeros().toPlainString();
        }
        if (val.isTextual()) {
            return "S:" + val.asText();
        }
        return val.getNodeType().name() + ":" + val;
    }

    private static boolean matchesJsonEnumType(JsonNode val, String primaryType) {
        return switch (primaryType.toLowerCase(Locale.ROOT)) {
            case "string" -> val.isTextual();
            case "boolean" -> val.isBoolean();
            case "number" -> val.isNumber();
            case "integer" -> val.isNumber() && (val.isIntegralNumber() || val.decimalValue().stripTrailingZeros().scale() <= 0);
            default -> true;
        };
    }

    private static void inspectSchema(SchemaLocation loc, Schema<?> schema, HygieneState state) {
        if (schema == null) {
            return;
        }
        String location = loc.fqn();
        if (!state.checkedViaRawAst()) {
            checkTypeKeywordMismatch(location, schema, state.errors());
            checkEnumIntegrity(location, schema, state.errors());
        }
        checkFormatHygiene(location, schema, state);
        checkNonNegativeCountProperties(location, schema, state);
    }

    private static void checkTypeKeywordMismatch(String location, Schema<?> schema, Set<String> errors) {
        if (schema == null) {
            return;
        }
        String primaryType = CatsModelUtils.getPrimaryType(schema);
        if ("object".equalsIgnoreCase(primaryType) && schema.getItems() != null) {
            errors.add("Schema '%s' declares type 'object' together with 'items' (valid only on arrays)".formatted(location));
        }
        if ("array".equalsIgnoreCase(primaryType) && schema.getProperties() != null && !schema.getProperties().isEmpty()) {
            errors.add("Schema '%s' declares type 'array' together with 'properties' (valid only on objects)".formatted(location));
        }
    }

    private static void checkEnumIntegrity(String location, Schema<?> schema, Set<String> errors) {
        List<?> values = schema.getEnum();
        if (CatsUtil.isEmpty(values)) {
            return;
        }
        String primaryType = CatsModelUtils.getPrimaryType(schema);
        Set<String> seen = new HashSet<>();
        for (Object value : values) {
            String key = canonicalEnumKey(value);
            if (!seen.add(key)) {
                errors.add("Schema '%s' contains duplicate enum value '%s'".formatted(location, value));
            }
            if (value != null && primaryType != null && !matchesEnumType(value, primaryType)) {
                errors.add("Schema '%s' enum value '%s' does not match declared type '%s'".formatted(location, value, primaryType));
            }
        }
    }

    private static String canonicalEnumKey(Object value) {
        if (value == null) {
            return "<null>";
        }
        if (value instanceof Number num) {
            try {
                return "N:" + new BigDecimal(num.toString()).stripTrailingZeros().toPlainString();
            } catch (NumberFormatException _) {
                return "N:" + num;
            }
        }
        return value.getClass().getSimpleName() + ":" + value;
    }

    private static boolean matchesEnumType(Object value, String primaryType) {
        return switch (primaryType.toLowerCase(Locale.ROOT)) {
            case "string" -> value instanceof String || value instanceof UUID || value instanceof Date || value instanceof TemporalAccessor;
            case "boolean" -> value instanceof Boolean;
            case "number" -> value instanceof Number;
            case "integer" -> isIntegralNumber(value);
            default -> true;
        };
    }

    private static boolean isIntegralNumber(Object value) {
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            return true;
        }
        if (value instanceof Number num) {
            try {
                return new BigDecimal(num.toString()).stripTrailingZeros().scale() <= 0;
            } catch (NumberFormatException _) {
                return false;
            }
        }
        return false;
    }

    private static void checkFormatHygiene(String location, Schema<?> schema, HygieneState state) {
        String format = schema.getFormat();
        if (StringUtils.isBlank(format)) {
            return;
        }
        String lower = format.toLowerCase(Locale.ROOT);
        String suggestion = FORMAT_TYPO_SUGGESTIONS.get(lower);
        if (suggestion != null) {
            state.warnings().add("Schema '%s' uses non-standard format '%s'; prefer '%s'".formatted(location, format, suggestion));
            return;
        }
        String normalized = WordUtils.normalizeAlphaNumeric(format);
        if (!normalized.isEmpty()) {
            state.formatSpellings().computeIfAbsent(normalized, _ -> new TreeSet<>()).add(format);
        }
    }

    @SuppressWarnings("rawtypes")
    private static void checkNonNegativeCountProperties(String location, Schema<?> schema, HygieneState state) {
        if (schema.getProperties() == null) {
            return;
        }
        for (Map.Entry<String, Schema> entry : schema.getProperties().entrySet()) {
            String propName = entry.getKey();
            Schema<?> resolved = CatsModelUtils.resolveSchema(entry.getValue(), state.componentSchemas());
            if (resolved == null || CatsUtil.isNotEmpty(resolved.getEnum())) {
                continue;
            }
            String normalized = WordUtils.normalizeAlphaNumeric(propName);
            boolean isNumeric = CatsModelUtils.isIntegerSchema(resolved) || CatsModelUtils.isNumberSchema(resolved);
            if (isNumeric && NON_NEGATIVE_COUNT_FIELDS.contains(normalized) && allowsNegativeValues(resolved)) {
                state.warnings().add("Numeric count/pagination property '%s.%s' allows negative values (minimum < 0); counts and pagination bounds should be non-negative"
                        .formatted(location, propName));
            }
        }
    }

    private static boolean allowsNegativeValues(Schema<?> schema) {
        if (schema.getMinimum() != null && schema.getMinimum().signum() < 0) {
            return true;
        }
        return schema.getExclusiveMinimumValue() != null && schema.getExclusiveMinimumValue().compareTo(BigDecimal.valueOf(-1)) < 0;
    }

    @SuppressWarnings("rawtypes")
    private static void inspectComponentSchemas(HygieneState state) {
        Map<String, List<String>> fingerprints = new LinkedHashMap<>();
        state.componentSchemas().forEach((name, schema) -> {
            if (schema == null || !CatsModelUtils.isNotGeneratedPattern(name) || schema.getProperties() == null) {
                return;
            }
            checkClassPropertyNameCollision(name, schema, state.warnings());
            if (schema.getProperties().size() >= MIN_DUPLICATE_SCHEMA_PROPERTIES && !CatsModelUtils.isComposedSchema(schema)) {
                String fp = buildPropertyFingerprint(schema);
                fingerprints.computeIfAbsent(fp, _ -> new ArrayList<>()).add(name);
            }
        });
        fingerprints.values().stream()
                .filter(names -> names.size() > 1)
                .forEach(names -> state.warnings().add("Duplicate identical component schemas detected: %s; consider extracting a shared schema".formatted(names)));
    }

    private static void checkClassPropertyNameCollision(String schemaName, Schema<?> schema, Set<String> warnings) {
        for (Object propObj : schema.getProperties().keySet()) {
            String propName = String.valueOf(propObj);
            if (propName.equalsIgnoreCase(schemaName)) {
                warnings.add("Component schema '%s' declares property '%s' with the same name, which causes code-generation member clashes"
                        .formatted(schemaName, propName));
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static String buildPropertyFingerprint(Schema<?> schema) {
        Set<String> required = CatsUtil.isEmpty(schema.getRequired()) ? Set.of() : Set.copyOf(schema.getRequired());
        Map<String, String> sorted = new TreeMap<>();
        schema.getProperties().forEach((propNameObj, rawProp) -> {
            String propName = String.valueOf(propNameObj);
            sorted.put(propName, propertySignature(rawProp, required.contains(propName)));
        });
        return sorted.toString();
    }

    private static String propertySignature(Schema<?> prop, boolean isRequired) {
        if (prop == null) {
            return "?:" + isRequired;
        }
        if (prop.get$ref() != null) {
            return prop.get$ref() + ":" + isRequired;
        }
        String itemSig = "";
        if (prop.getItems() != null) {
            Schema<?> items = prop.getItems();
            itemSig = "[" + (items.get$ref() != null ? items.get$ref() : CatsModelUtils.getPrimaryType(items)) + "]";
        }
        return "%s%s:%s:%s".formatted(CatsModelUtils.getPrimaryType(prop), itemSig, prop.getFormat(), isRequired);
    }

    private static void reportFormatSpellingDrift(HygieneState state) {
        state.formatSpellings().values().stream()
                .filter(spellings -> spellings.size() > 1)
                .forEach(spellings -> state.warnings().add("Inconsistent format spelling variants used across contract: %s".formatted(spellings)));
    }

    @SuppressWarnings("rawtypes")
    private record HygieneState(Map<String, Schema> componentSchemas,
                                boolean checkedViaRawAst,
                                Map<String, Set<String>> formatSpellings,
                                Set<String> errors,
                                Set<String> warnings) {
        HygieneState(Map<String, Schema> componentSchemas, boolean checkedViaRawAst) {
            this(componentSchemas, checkedViaRawAst, new LinkedHashMap<>(), new LinkedHashSet<>(), new LinkedHashSet<>());
        }
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "schema-type-and-format-hygiene-linter";
    }

    @Override
    public String description() {
        return "detects schema type/keyword mismatches, duplicate or mistyped enum values, non-standard or drifting formats, negative count bounds, class/property name clashes, and duplicate component schemas";
    }
}
