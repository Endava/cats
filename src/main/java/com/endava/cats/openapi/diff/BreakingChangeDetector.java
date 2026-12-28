package com.endava.cats.openapi.diff;

import com.endava.cats.openapi.diff.SpecDiffModels.BreakingChange;
import com.endava.cats.generator.simple.StringGenerator;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.NumericBounds;
import com.github.curiousoddman.rgxgen.RgxGen;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * High-confidence static breaking-change detector comparing a matched base vs. target OpenAPI operation.
 */
final class BreakingChangeDetector {

    private BreakingChangeDetector() {
    }

    record OperationPair(OpenAPI baseApi, OpenAPI targetApi, String method, String targetPath) {
        void addBreaking(List<BreakingChange> out, String category, String description) {
            out.add(new BreakingChange(method, targetPath, category, description));
        }
    }

    static void detectParameterBreaks(OperationPair pair, Map<String, Parameter> baseParams,
                                      Map<String, Parameter> targetParams, List<BreakingChange> out) {
        for (Map.Entry<String, Parameter> entry : targetParams.entrySet()) {
            Parameter targetParam = entry.getValue();
            Parameter baseParam = baseParams.get(entry.getKey());
            if (baseParam == null) {
                if (Boolean.TRUE.equals(targetParam.getRequired()) && !"path".equalsIgnoreCase(targetParam.getIn())) {
                    pair.addBreaking(out, "NEW_REQUIRED_PARAMETER",
                            "Added required %s parameter '%s'".formatted(targetParam.getIn(), targetParam.getName()));
                }
                continue;
            }
            if (!Boolean.TRUE.equals(baseParam.getRequired()) && Boolean.TRUE.equals(targetParam.getRequired())) {
                pair.addBreaking(out, "NEW_REQUIRED_PARAMETER",
                        "Parameter '%s' (%s) changed from optional to required".formatted(targetParam.getName(), targetParam.getIn()));
            }
            detectRequestSchemaBreaks(pair, "parameter '%s'".formatted(targetParam.getName()),
                    baseParam.getSchema(), targetParam.getSchema(), new HashSet<>(), out);
        }
    }

    static void detectRequestBodyBreaks(OperationPair pair, RequestBody baseBody,
                                        RequestBody targetBody, List<BreakingChange> out) {
        if (targetBody == null) {
            return;
        }
        if (baseBody == null) {
            if (Boolean.TRUE.equals(targetBody.getRequired())) {
                pair.addBreaking(out, "NEW_REQUIRED_REQUEST_BODY", "Added required request body");
            }
            return;
        }
        if (!Boolean.TRUE.equals(baseBody.getRequired()) && Boolean.TRUE.equals(targetBody.getRequired())) {
            pair.addBreaking(out, "NEW_REQUIRED_REQUEST_BODY", "Request body changed from optional to required");
        }
        Content baseContent = baseBody.getContent();
        Content targetContent = targetBody.getContent();
        if (baseContent == null || targetContent == null) {
            return;
        }
        for (Map.Entry<String, MediaType> entry : baseContent.entrySet()) {
            MediaType targetMedia = targetContent.get(entry.getKey());
            if (targetMedia == null) {
                pair.addBreaking(out, "REMOVED_REQUEST_MEDIA_TYPE",
                        "Removed request media type '%s'".formatted(entry.getKey()));
            } else {
                detectRequestSchemaBreaks(pair, "requestBody",
                        entry.getValue().getSchema(), targetMedia.getSchema(), new HashSet<>(), out);
            }
        }
    }

    static void detectResponseBreaks(OperationPair pair, ApiResponses baseResponses,
                                     ApiResponses targetResponses, List<BreakingChange> out) {
        if (baseResponses == null || targetResponses == null) {
            return;
        }
        for (Map.Entry<String, ApiResponse> entry : baseResponses.entrySet()) {
            String code = entry.getKey();
            if (code == null || !code.startsWith("2")) {
                continue;
            }
            ApiResponse targetResp = targetResponses.get(code);
            if (targetResp == null) {
                pair.addBreaking(out, "REMOVED_RESPONSE_STATUS", "Removed documented %s response".formatted(code));
            } else {
                detectResponseContentBreaks(pair, code, entry.getValue(), targetResp, out);
            }
        }
    }

    private static void detectResponseContentBreaks(OperationPair pair, String code,
                                                    ApiResponse baseResp, ApiResponse targetResp,
                                                    List<BreakingChange> out) {
        Content baseContent = baseResp != null ? baseResp.getContent() : null;
        Content targetContent = targetResp != null ? targetResp.getContent() : null;
        if (baseContent == null || targetContent == null) {
            return;
        }
        for (Map.Entry<String, MediaType> entry : baseContent.entrySet()) {
            MediaType targetMedia = targetContent.get(entry.getKey());
            if (targetMedia != null) {
                detectResponseSchemaBreaks(pair, "response %s".formatted(code),
                        entry.getValue().getSchema(), targetMedia.getSchema(), new HashSet<>(), out);
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static void detectRequestSchemaBreaks(OperationPair pair, String location,
                                                  Schema<?> rawBase, Schema<?> rawTarget,
                                                  Set<String> visited, List<BreakingChange> out) {
        Schema<?> base = AllOfMerger.merge(pair.baseApi(), rawBase);
        Schema<?> target = AllOfMerger.merge(pair.targetApi(), rawTarget);
        if (base == null || target == null || !visited.add(schemaVisitKey(rawBase, rawTarget, location))) {
            return;
        }
        checkTypeChange(pair, location, base, target, out);
        checkNarrowedScalarConstraints(pair, location, base, target, out);
        checkNewRequiredFields(pair, location, base, target, out);
        Map<String, Schema> baseProps = base.getProperties();
        Map<String, Schema> targetProps = target.getProperties();
        if (baseProps != null && targetProps != null) {
            for (Map.Entry<String, Schema> entry : baseProps.entrySet()) {
                Schema<?> targetProp = targetProps.get(entry.getKey());
                if (targetProp != null) {
                    detectRequestSchemaBreaks(pair, location + "." + entry.getKey(), entry.getValue(), targetProp, visited, out);
                }
            }
        }
        if (base.getItems() != null && target.getItems() != null) {
            detectRequestSchemaBreaks(pair, location + "[]", base.getItems(), target.getItems(), visited, out);
        }
    }

    @SuppressWarnings("rawtypes")
    private static void detectResponseSchemaBreaks(OperationPair pair, String location,
                                                   Schema<?> rawBase, Schema<?> rawTarget,
                                                   Set<String> visited, List<BreakingChange> out) {
        Schema<?> base = AllOfMerger.merge(pair.baseApi(), rawBase);
        Schema<?> target = AllOfMerger.merge(pair.targetApi(), rawTarget);
        if (base == null || target == null || !visited.add(schemaVisitKey(rawBase, rawTarget, location))) {
            return;
        }
        checkTypeChange(pair, location, base, target, out);
        Map<String, Schema> baseProps = base.getProperties();
        Map<String, Schema> targetProps = target.getProperties();
        if (baseProps != null && targetProps != null) {
            for (Map.Entry<String, Schema> entry : baseProps.entrySet()) {
                Schema<?> targetProp = targetProps.get(entry.getKey());
                if (targetProp == null) {
                    pair.addBreaking(out, "REMOVED_RESPONSE_FIELD",
                            "Removed response field '%s' in %s".formatted(entry.getKey(), location));
                } else {
                    detectResponseSchemaBreaks(pair, location + "." + entry.getKey(), entry.getValue(), targetProp, visited, out);
                }
            }
        }
        if (base.getItems() != null && target.getItems() != null) {
            detectResponseSchemaBreaks(pair, location + "[]", base.getItems(), target.getItems(), visited, out);
        }
    }

    private static void checkTypeChange(OperationPair pair, String location, Schema<?> base,
                                        Schema<?> target, List<BreakingChange> out) {
        String baseType = effectiveType(base);
        String targetType = effectiveType(target);
        if (baseType != null && targetType != null && !baseType.equals(targetType)) {
            pair.addBreaking(out, "SCHEMA_TYPE_CHANGED",
                    "Changed type of %s from '%s' to '%s'".formatted(location, baseType, targetType));
        }
    }

    private static String effectiveType(Schema<?> schema) {
        if (schema.getType() != null) {
            return schema.getType();
        }
        return schema.getTypes() != null && !schema.getTypes().isEmpty()
                ? schema.getTypes().iterator().next() : null;
    }

    private static void checkNewRequiredFields(OperationPair pair, String location, Schema<?> base,
                                               Schema<?> target, List<BreakingChange> out) {
        List<String> targetRequired = target.getRequired();
        if (targetRequired == null || targetRequired.isEmpty()) {
            return;
        }
        Set<String> baseRequired = base.getRequired() == null ? Set.of() : Set.copyOf(base.getRequired());
        for (String field : targetRequired) {
            if (!baseRequired.contains(field)) {
                pair.addBreaking(out, "NEW_REQUIRED_REQUEST_FIELD",
                        "Field '%s' became required in %s".formatted(field, location));
            }
        }
    }

    private static void checkNarrowedScalarConstraints(OperationPair pair, String location, Schema<?> base,
                                                       Schema<?> target, List<BreakingChange> out) {
        checkNarrowedEnum(pair, location, base, target, out);
        NumericBounds baseBounds = NumericBounds.of(base);
        NumericBounds targetBounds = NumericBounds.of(target);
        if (targetBounds.isMinStricterThan(baseBounds)) {
            addNarrowedConstraint(pair, "Tightened minimum on %s (%s -> %s)".formatted(location, NumericBounds.describe(baseBounds.min(), baseBounds.minExclusive()),
                    NumericBounds.describe(targetBounds.min(), targetBounds.minExclusive())), out);
        }
        if (targetBounds.isMaxStricterThan(baseBounds)) {
            addNarrowedConstraint(pair, "Tightened maximum on %s (%s -> %s)".formatted(location, NumericBounds.describe(baseBounds.max(), baseBounds.maxExclusive()),
                    NumericBounds.describe(targetBounds.max(), targetBounds.maxExclusive())), out);
        }
        checkIncreasedInt(pair, location, "minLength", base.getMinLength(), target.getMinLength(), out);
        checkDecreasedInt(pair, location, "maxLength", base.getMaxLength(), target.getMaxLength(), out);
        checkIncreasedInt(pair, location, "minItems", base.getMinItems(), target.getMinItems(), out);
        checkDecreasedInt(pair, location, "maxItems", base.getMaxItems(), target.getMaxItems(), out);
        if (isPatternNarrowed(base.getPattern(), target.getPattern())) {
            pair.addBreaking(out, "NARROWED_REQUEST_CONSTRAINT",
                    "Narrowed pattern constraint on %s (%s -> %s)".formatted(location, base.getPattern(), target.getPattern()));
        }
    }

    private static final int PATTERN_WITNESS_SAMPLES = 24;
    private static final long PATTERN_WITNESS_SEED = 0xC475_D1FFL;
    private static final List<String> UNCONSTRAINED_PROBES = List.of(
            "", "a", "Z", "0", "abc123", "a-b_c", "!@#$", " ", "\t", "a\nb", "éñ", "{}", "[]");

    static boolean isPatternNarrowed(String basePattern, String targetPattern) {
        if (targetPattern == null || Objects.equals(basePattern, targetPattern)) {
            return false;
        }
        try {
            Pattern targetRegex = CatsModelUtils.compilePattern(targetPattern);
            if (basePattern == null) {
                return rejectsAnyUnconstrainedString(targetRegex);
            }
            Pattern baseRegex = CatsModelUtils.compilePattern(basePattern);
            Random isolatedRng = CatsRandom.isolated(PATTERN_WITNESS_SEED);
            RgxGen generator = RgxGen.parse(StringGenerator.toGeneratorPattern(basePattern));
            for (int i = 0; i < PATTERN_WITNESS_SAMPLES; i++) {
                String sample = generator.generate(isolatedRng);
                // the other cases are only accepted by patterns which ignore the case
                if (Stream.of(sample, sample.toUpperCase(Locale.ROOT), sample.toLowerCase(Locale.ROOT))
                        .anyMatch(text -> baseRegex.matcher(text).find() && !targetRegex.matcher(text).find())) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException _) {
            return false;
        }
    }

    private static boolean rejectsAnyUnconstrainedString(Pattern targetRegex) {
        return UNCONSTRAINED_PROBES.stream().anyMatch(probe -> !targetRegex.matcher(probe).find());
    }

    private static void checkNarrowedEnum(OperationPair pair, String location, Schema<?> base,
                                          Schema<?> target, List<BreakingChange> out) {
        List<?> targetEnum = target.getEnum();
        if (targetEnum == null || targetEnum.isEmpty()) {
            return;
        }
        List<?> baseEnum = base.getEnum();
        if (baseEnum == null || baseEnum.isEmpty()) {
            pair.addBreaking(out, "NARROWED_REQUEST_CONSTRAINT",
                    "Added enum restriction on %s".formatted(location));
            return;
        }
        Set<String> targetValues = targetEnum.stream().map(String::valueOf).collect(java.util.stream.Collectors.toSet());
        List<String> removed = baseEnum.stream().map(String::valueOf).filter(v -> !targetValues.contains(v)).toList();
        if (!removed.isEmpty()) {
            pair.addBreaking(out, "NARROWED_REQUEST_CONSTRAINT",
                    "Removed enum value(s) %s on %s".formatted(removed, location));
        }
    }

    private static void addNarrowedConstraint(OperationPair pair, String description, List<BreakingChange> out) {
        pair.addBreaking(out, "NARROWED_REQUEST_CONSTRAINT", description);
    }

    private static void checkIncreasedInt(OperationPair pair, String location, String name,
                                          Integer baseVal, Integer targetVal, List<BreakingChange> out) {
        if (targetVal != null && (baseVal == null || targetVal > baseVal)) {
            pair.addBreaking(out, "NARROWED_REQUEST_CONSTRAINT",
                    "Tightened %s on %s (%s -> %s)".formatted(name, location, baseVal, targetVal));
        }
    }

    private static void checkDecreasedInt(OperationPair pair, String location, String name,
                                          Integer baseVal, Integer targetVal, List<BreakingChange> out) {
        if (targetVal != null && (baseVal == null || targetVal < baseVal)) {
            pair.addBreaking(out, "NARROWED_REQUEST_CONSTRAINT",
                    "Tightened %s on %s (%s -> %s)".formatted(name, location, baseVal, targetVal));
        }
    }

    private static String schemaVisitKey(Schema<?> rawBase, Schema<?> rawTarget, String location) {
        String baseRef = rawBase != null ? rawBase.get$ref() : null;
        String targetRef = rawTarget != null ? rawTarget.get$ref() : null;
        if (baseRef != null || targetRef != null) {
            return "ref:" + baseRef + "->" + targetRef;
        }
        return "loc:" + location;
    }
}
