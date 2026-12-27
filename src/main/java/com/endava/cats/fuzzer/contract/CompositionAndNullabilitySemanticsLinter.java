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
import com.endava.cats.util.NumericBounds;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import jakarta.inject.Singleton;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Linter
@Singleton
public class CompositionAndNullabilitySemanticsLinter extends BaseLinter {
    private static final String ALL_OF = "allOf";
    private static final String ONE_OF = "oneOf";
    private static final String ANY_OF = "anyOf";
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());
    private final CatsGlobalContext globalContext;

    public CompositionAndNullabilitySemanticsLinter(TestCaseListener tcl, CatsGlobalContext globalContext) {
        super(tcl);
        this.globalContext = globalContext;
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check schemas for unsatisfiable allOf compositions, required circular $ref cycles, nullable traps, required+default contradictions, and redundant single-item wrappers");
        testCaseListener.addExpectedResult(log, "All composed schemas and nullable declarations must be satisfiable and free of contradictory or redundant constructs");
        super.addDefaultsForPathAgnosticFuzzers();

        OpenAPI openAPI = data.getOpenApi();
        if (openAPI == null) {
            testCaseListener.skipTest(log, "OpenAPI specification not available");
            return;
        }

        CheckState state = new CheckState(OpenApiUtils.getComponentSchemas(openAPI), openAPI.getSpecVersion() != SpecVersion.V31);
        SchemaWalker.walk(openAPI, (loc, schema) -> inspectSchema(loc, schema, state));
        checkRequiredParametersWithDefault(openAPI, state);
        checkRequiredRefCycles(state);
        checkRawSingleItemCompositions(state);

        reportFindings(data, state);
    }

    private void reportFindings(FuzzingData data, CheckState state) {
        if (!state.errors().isEmpty()) {
            List<String> all = new ArrayList<>(state.errors());
            all.addAll(state.warnings());
            testCaseListener.reportResultError(log, data, "Unsatisfiable schema composition or invalid nullability found", String.join("\n", all));
        } else if (!state.warnings().isEmpty()) {
            testCaseListener.reportResultWarn(log, data, "Schema composition or nullability issues found", String.join("\n", state.warnings()));
        } else {
            testCaseListener.reportResultInfo(log, data, "All schema compositions and nullable declarations are valid and consistent");
        }
    }

    private static void inspectSchema(SchemaLocation loc, Schema<?> schema, CheckState state) {
        if (schema == null) {
            return;
        }
        String location = loc.fqn();
        checkAllOfSemantics(location, schema, state);
        checkNullabilitySemantics(location, schema, state);
        checkRequiredWithDefaultProperties(location, schema, state);
    }

    @SuppressWarnings("rawtypes")
    private static void checkAllOfSemantics(String location, Schema<?> schema, CheckState state) {
        List<Schema> allOf = schema.getAllOf();
        if (CatsUtil.isEmpty(allOf)) {
            return;
        }
        if (state.isOas30() && allOf.size() > 1 && isAdditionalPropertiesFalse(schema.getAdditionalProperties())) {
            state.errors().add("Schema '%s' combines allOf with additionalProperties: false in OpenAPI 3.0, which rejects properties from composed branches".formatted(location));
        }
        checkAllOfPropertyConflicts(location, allOf, state);
    }

    @SuppressWarnings("rawtypes")
    private static void checkAllOfPropertyConflicts(String location, List<Schema> allOf, CheckState state) {
        Map<String, BranchConstraint> seen = new LinkedHashMap<>();
        for (Schema<?> branch : allOf) {
            Schema<?> resolved = CatsModelUtils.resolveSchema(branch, state.componentSchemas());
            if (resolved == null || resolved.getProperties() == null) {
                continue;
            }
            for (Map.Entry<String, Schema> entry : resolved.getProperties().entrySet()) {
                mergeBranchProperty(location, entry.getKey(), entry.getValue(), seen, state);
            }
        }
    }

    private static void mergeBranchProperty(String location, String propName, Schema<?> rawProp,
                                            Map<String, BranchConstraint> seen, CheckState state) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(rawProp, state.componentSchemas());
        if (resolved == null) {
            return;
        }
        BranchConstraint incoming = BranchConstraint.from(resolved);
        BranchConstraint existing = seen.get(propName);
        if (existing == null) {
            seen.put(propName, incoming);
            return;
        }
        BranchConstraint merged = existing.mergeAndCheck(location, propName, incoming, state.errors());
        seen.put(propName, merged);
    }

    private static void checkNullabilitySemantics(String location, Schema<?> schema, CheckState state) {
        if (!Boolean.TRUE.equals(schema.getNullable())) {
            return;
        }
        String primaryType = CatsModelUtils.getPrimaryType(schema);
        if (primaryType == null && !CatsModelUtils.isComposedSchema(schema) && schema.get$ref() == null) {
            state.errors().add("Schema '%s' sets nullable: true without declaring a type".formatted(location));
            return;
        }
        if (CatsUtil.isNotEmpty(schema.getEnum()) && schema.getEnum().stream().noneMatch(Objects::isNull)) {
            state.errors().add("Schema '%s' sets nullable: true on an enum that does not include null".formatted(location));
        }
        if (CatsModelUtils.isArraySchema(schema)) {
            state.warnings().add("Schema '%s' sets nullable: true on an array; prefer representing empty collections as []".formatted(location));
        } else if (CatsModelUtils.isBooleanSchema(schema)) {
            state.warnings().add("Schema '%s' sets nullable: true on a boolean (tri-state boolean); omit optional booleans instead".formatted(location));
        }
    }

    @SuppressWarnings("rawtypes")
    private static void checkRequiredWithDefaultProperties(String location, Schema<?> schema, CheckState state) {
        if (CatsUtil.isEmpty(schema.getRequired()) || schema.getProperties() == null) {
            return;
        }
        for (String reqProp : schema.getRequired()) {
            Schema<?> raw = schema.getProperties().get(reqProp);
            Schema<?> resolved = CatsModelUtils.resolveSchema(raw, state.componentSchemas());
            if ((raw != null && raw.getDefault() != null) || (resolved != null && resolved.getDefault() != null)) {
                state.warnings().add("Schema '%s' marks property '%s' as required while also declaring a default value".formatted(location, reqProp));
            }
        }
    }

    private static void checkRequiredParametersWithDefault(OpenAPI openAPI, CheckState state) {
        if (openAPI.getPaths() == null) {
            return;
        }
        openAPI.getPaths().forEach((path, item) -> inspectPathParams(path, item, openAPI, state));
    }

    private static void inspectPathParams(String path, PathItem item, OpenAPI openAPI, CheckState state) {
        if (item == null || item.readOperationsMap() == null) {
            return;
        }
        item.readOperationsMap().forEach((method, op) ->
                inspectOpParams(method.name() + " " + path, OpenApiUtils.collectPathAndOperationParameters(item, op, openAPI), state));
    }

    private static void inspectOpParams(String endpoint, List<Parameter> params, CheckState state) {
        for (Parameter param : params) {
            if (!Boolean.TRUE.equals(param.getRequired())) {
                continue;
            }
            Schema<?> resolved = CatsModelUtils.resolveSchema(param.getSchema(), state.componentSchemas());
            if (resolved != null && resolved.getDefault() != null) {
                state.warnings().add("Required parameter '%s' (in: %s) of %s also declares a default value"
                        .formatted(param.getName(), param.getIn(), endpoint));
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static void checkRequiredRefCycles(CheckState state) {
        Set<Schema<?>> fullyExplored = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<String, Schema> entry : state.componentSchemas().entrySet()) {
            CycleState cycle = new CycleState(Collections.newSetFromMap(new IdentityHashMap<>()), fullyExplored, new ArrayList<>());
            detectRequiredCycle(entry.getKey(), entry.getValue(), state, cycle);
        }
    }

    private static void detectRequiredCycle(String name, Schema<?> rawSchema, CheckState state, CycleState cycle) {
        Schema<?> schema = CatsModelUtils.resolveSchema(rawSchema, state.componentSchemas());
        if (schema == null || Boolean.TRUE.equals(schema.getNullable()) || cycle.fullyExplored().contains(schema)) {
            return;
        }
        if (!cycle.inStack().add(schema)) {
            state.errors().add("Required-only circular $ref cycle detected: %s -> %s (unsatisfiable finite payload)"
                    .formatted(String.join(" -> ", cycle.chain()), name));
            return;
        }
        cycle.chain().add(name);
        followRequiredEdges(schema, state, cycle);
        cycle.chain().removeLast();
        cycle.inStack().remove(schema);
        cycle.fullyExplored().add(schema);
    }

    @SuppressWarnings("rawtypes")
    private static void followRequiredEdges(Schema<?> schema, CheckState state, CycleState cycle) {
        followRequiredProperties(schema, state, cycle);
        followAllOfEdges(schema, state, cycle);
    }

    @SuppressWarnings("rawtypes")
    private static void followRequiredProperties(Schema<?> schema, CheckState state, CycleState cycle) {
        if (CatsUtil.isEmpty(schema.getRequired()) || schema.getProperties() == null) {
            return;
        }
        for (String reqProp : schema.getRequired()) {
            String targetRef = extractNonNullableRef(schema.getProperties().get(reqProp));
            if (targetRef != null) {
                detectRequiredCycle(CatsModelUtils.getSimpleRef(targetRef), new Schema<>().$ref(targetRef), state, cycle);
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static void followAllOfEdges(Schema<?> schema, CheckState state, CycleState cycle) {
        if (CatsUtil.isEmpty(schema.getAllOf())) {
            return;
        }
        for (Schema<?> sub : schema.getAllOf()) {
            if (sub == null) {
                continue;
            }
            if (sub.get$ref() != null) {
                detectRequiredCycle(CatsModelUtils.getSimpleRef(sub.get$ref()), sub, state, cycle);
            } else {
                followRequiredEdges(sub, state, cycle);
            }
        }
    }

    private static String extractNonNullableRef(Schema<?> propSchema) {
        if (propSchema == null || Boolean.TRUE.equals(propSchema.getNullable())) {
            return null;
        }
        if (propSchema.get$ref() != null) {
            return propSchema.get$ref();
        }
        if (propSchema.getAllOf() != null && propSchema.getAllOf().size() == 1) {
            Schema<?> only = propSchema.getAllOf().getFirst();
            return only != null ? only.get$ref() : null;
        }
        return null;
    }

    private record CycleState(Set<Schema<?>> inStack, Set<Schema<?>> fullyExplored, List<String> chain) {
    }

    private void checkRawSingleItemCompositions(CheckState state) {
        globalContext.getRawOpenApiDocument().ifPresent(rawDoc ->
                rawDoc.walkObjects((loc, node) -> inspectRawComposition(rawDoc, loc, node, state.warnings())));
    }

    private static void inspectRawComposition(RawOpenApiDocument rawDoc, RawNodeLocation loc, JsonNode node, Set<String> warnings) {
        if (RawOpenApiDocument.isInsideSampleValue(loc.pointer())) {
            return;
        }
        checkSingleItemVariant(loc, node, ONE_OF, warnings);
        checkSingleItemVariant(loc, node, ANY_OF, warnings);
        checkSingleItemAllOf(rawDoc, loc, node, warnings);
    }

    private static void checkSingleItemVariant(RawNodeLocation loc, JsonNode node, String keyword, Set<String> warnings) {
        JsonNode arr = node.get(keyword);
        if (arr != null && arr.isArray() && arr.size() == 1) {
            warnings.add("Schema at '%s' uses single-item '%s' wrapper which can be simplified directly".formatted(loc.formatted(), keyword));
        }
    }

    private static void checkSingleItemAllOf(RawOpenApiDocument rawDoc, RawNodeLocation loc, JsonNode node, Set<String> warnings) {
        JsonNode arr = node.get(ALL_OF);
        if (arr == null || !arr.isArray() || arr.size() != 1) {
            return;
        }
        JsonNode onlyItem = arr.get(0);
        if (onlyItem == null || !onlyItem.isObject() || !onlyItem.has("$ref")) {
            return;
        }
        boolean hasSiblings = node.size() > 1;
        if (!hasSiblings) {
            warnings.add("Schema at '%s' wraps a single $ref in allOf with no sibling keywords; use $ref directly".formatted(loc.formatted()));
        } else if (rawDoc.isOpenApi31OrHigher()) {
            warnings.add("Schema at '%s' wraps a single $ref in allOf in OpenAPI 3.1+; sibling keywords are supported directly alongside $ref".formatted(loc.formatted()));
        }
    }

    private static boolean isAdditionalPropertiesFalse(Object additionalProperties) {
        return Boolean.FALSE.equals(additionalProperties)
                || (additionalProperties instanceof Schema<?> ap && Boolean.FALSE.equals(ap.getBooleanSchemaValue()));
    }

    private record BranchConstraint(String type, Integer minLength, Integer maxLength, BigDecimal minimum, BigDecimal maximum) {
        static BranchConstraint from(Schema<?> schema) {
            String primaryType = CatsModelUtils.getPrimaryType(schema);
            NumericBounds bounds = NumericBounds.of(schema);
            return new BranchConstraint(
                    primaryType != null ? primaryType.toLowerCase(Locale.ROOT) : null,
                    schema.getMinLength(), schema.getMaxLength(), bounds.min(), bounds.max());
        }

        BranchConstraint mergeAndCheck(String location, String propName, BranchConstraint other, Set<String> errors) {
            String mergedType = mergeTypes(location, propName, this.type, other.type, errors);
            Integer mergedMinLen = maxInt(this.minLength, other.minLength);
            Integer mergedMaxLen = minInt(this.maxLength, other.maxLength);
            if (mergedMinLen != null && mergedMaxLen != null && mergedMinLen > mergedMaxLen) {
                errors.add("Schema '%s' allOf branches produce unsatisfiable length bounds for '%s' (minLength %d > maxLength %d)"
                        .formatted(location, propName, mergedMinLen, mergedMaxLen));
            }
            BigDecimal mergedMin = maxDec(this.minimum, other.minimum);
            BigDecimal mergedMax = minDec(this.maximum, other.maximum);
            if (mergedMin != null && mergedMax != null && mergedMin.compareTo(mergedMax) > 0) {
                errors.add("Schema '%s' allOf branches produce unsatisfiable numeric bounds for '%s' (minimum %s > maximum %s)"
                        .formatted(location, propName, mergedMin, mergedMax));
            }
            return new BranchConstraint(mergedType, mergedMinLen, mergedMaxLen, mergedMin, mergedMax);
        }

        private static String mergeTypes(String location, String propName, String first, String second, Set<String> errors) {
            if (first == null) {
                return second;
            }
            if (second == null || first.equals(second)) {
                return first;
            }
            if (("number".equals(first) && "integer".equals(second)) || ("integer".equals(first) && "number".equals(second))) {
                return "integer";
            }
            errors.add("Schema '%s' allOf branches declare property '%s' with conflicting types '%s' and '%s'"
                    .formatted(location, propName, first, second));
            return first;
        }

        private static Integer maxInt(Integer a, Integer b) {
            if (a == null) {
                return b;
            }
            return b == null ? a : Math.max(a, b);
        }

        private static Integer minInt(Integer a, Integer b) {
            if (a == null) {
                return b;
            }
            return b == null ? a : Math.min(a, b);
        }

        private static BigDecimal maxDec(BigDecimal a, BigDecimal b) {
            return a == null ? b : (b == null ? a : a.max(b));
        }

        private static BigDecimal minDec(BigDecimal a, BigDecimal b) {
            return a == null ? b : (b == null ? a : a.min(b));
        }
    }

    @SuppressWarnings("rawtypes")
    private record CheckState(Map<String, Schema> componentSchemas, boolean isOas30,
                              Set<String> errors, Set<String> warnings) {
        CheckState(Map<String, Schema> componentSchemas, boolean isOas30) {
            this(componentSchemas, isOas30, new LinkedHashSet<>(), new LinkedHashSet<>());
        }
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "composition-and-nullability-semantics-linter";
    }

    @Override
    public String description() {
        return "detects unsatisfiable allOf compositions, required-only circular $ref cycles, invalid nullable usage, required+default contradictions, and redundant single-item composition wrappers";
    }
}
