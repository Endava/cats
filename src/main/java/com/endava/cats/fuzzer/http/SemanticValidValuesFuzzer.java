package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.generator.simple.SemanticValidValueGenerator;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Exercises operations with domain-rich valid input diversity: mined non-ID response vocabulary
 * (such as language or category codes from sibling GET collections), realistic multi-sentence prose
 * for free-text fields, and co-varying multi-parameter numeric boundary tuples.
 */
@Singleton
@HttpFuzzer
public class SemanticValidValuesFuzzer implements Fuzzer {
    private static final int MAX_VOCABULARY_PROBES_PER_FIELD = 12;
    private static final int MAX_VOCABULARY_FIELDS = 2;
    private static final int MAX_PROSE_FIELDS = 2;
    private static final int MAX_CO_VARYING_NUMERIC_FIELDS = 4;
    private static final int MAX_JSON_DEPTH = 6;

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final SimpleExecutor simpleExecutor;
    private final RuntimeResourcePool runtimeResourcePool;

    @Inject
    public SemanticValidValuesFuzzer(SimpleExecutor simpleExecutor, RuntimeResourcePool runtimeResourcePool) {
        this.simpleExecutor = simpleExecutor;
        this.runtimeResourcePool = runtimeResourcePool;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (!isApplicableTo(data)) {
            return;
        }
        if (isNonEmptyJsonObject(data.getPayload())) {
            fuzzPayloadContainer(data, data.getPayload(), false);
        }
        if (isNonEmptyJsonObject(data.getPathParamsPayload())) {
            fuzzPayloadContainer(data, data.getPathParamsPayload(), true);
        }
    }

    @Override
    public boolean isApplicableTo(FuzzingData data) {
        if (data == null) {
            return false;
        }
        return hasEligibleProbes(data, data.getPayload())
                || hasEligibleProbes(data, data.getPathParamsPayload());
    }

    private boolean hasEligibleProbes(FuzzingData data, String containerJson) {
        if (!isNonEmptyJsonObject(containerJson)) {
            return false;
        }
        List<String> fields = eligibleFields(data, containerJson);
        if (fields.isEmpty()) {
            return false;
        }
        return !selectVocabularyFields(data, fields).isEmpty()
                || !selectProseFields(data, fields).isEmpty()
                || selectNumericFields(data, fields).size() >= 2;
    }

    private void fuzzPayloadContainer(FuzzingData data, String containerJson, boolean pathParamsContainer) {
        ContainerContext ctx = new ContainerContext(data, containerJson, pathParamsContainer);
        List<String> fields = eligibleFields(data, containerJson);
        List<String> proseFields = selectProseFields(data, fields);
        Map<String, List<Object>> vocabularyByField = selectVocabularyFields(data, fields);
        List<String> numericFields = selectNumericFields(data, fields);

        executeVocabularyProbes(ctx, vocabularyByField, proseFields);
        executeProseProbes(ctx, proseFields, !vocabularyByField.isEmpty());
        executeNumericTupleProbes(ctx, numericFields);
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of();
    }

    private void executeVocabularyProbes(ContainerContext ctx,
                                         Map<String, List<Object>> vocabularyByField, List<String> proseFields) {
        String primaryProseField = proseFields.isEmpty() ? null : proseFields.getFirst();
        List<String> proseSamples = primaryProseField == null
                ? List.of()
                : SemanticValidValueGenerator.proseSamplesFor(schemaFor(ctx.data(), primaryProseField));

        for (Map.Entry<String, List<Object>> entry : vocabularyByField.entrySet()) {
            String field = entry.getKey();
            List<Object> values = entry.getValue();
            for (int i = 0; i < values.size(); i++) {
                Object vocabValue = values.get(i);
                String mutated = CatsUtil.justReplaceField(ctx.baseJson(), field, vocabValue).json();
                Set<RequestTarget> targets = new LinkedHashSet<>();
                targets.add(targetForField(ctx.data(), field));
                if (primaryProseField != null && !proseSamples.isEmpty() && !primaryProseField.equals(field)) {
                    String prose = proseSamples.get(i % proseSamples.size());
                    mutated = CatsUtil.justReplaceField(mutated, primaryProseField, prose).json();
                    targets.add(targetForField(ctx.data(), primaryProseField));
                }
                executeProbe(ctx, mutated, targets,
                        "Send mined response vocabulary value [%s] for field [%s]".formatted(vocabValue, field));
            }
        }
    }

    private void executeProseProbes(ContainerContext ctx, List<String> proseFields, boolean alreadyPairedPrimaryWithVocab) {
        int startIndex = alreadyPairedPrimaryWithVocab ? 1 : 0;
        for (int f = startIndex; f < proseFields.size(); f++) {
            String field = proseFields.get(f);
            List<String> samples = SemanticValidValueGenerator.proseSamplesFor(schemaFor(ctx.data(), field));
            for (int i = 0; i < samples.size(); i++) {
                String mutated = CatsUtil.justReplaceField(ctx.baseJson(), field, samples.get(i)).json();
                executeProbe(ctx, mutated, Set.of(targetForField(ctx.data(), field)),
                        "Send realistic multi-sentence prose sample #%d for field [%s]".formatted(i + 1, field));
            }
        }
    }

    private void executeNumericTupleProbes(ContainerContext ctx, List<String> numericFields) {
        if (numericFields.size() < 2) {
            return;
        }
        List<Schema<?>> schemas = numericFields.stream().<Schema<?>>map(field -> schemaFor(ctx.data(), field)).toList();
        List<List<Number>> tuples = SemanticValidValueGenerator.coVaryingNumericTuples(schemas);
        for (List<Number> tuple : tuples) {
            String mutated = ctx.baseJson();
            Set<RequestTarget> targets = new LinkedHashSet<>();
            for (int i = 0; i < numericFields.size(); i++) {
                String field = numericFields.get(i);
                mutated = CatsUtil.justReplaceField(mutated, field, tuple.get(i)).json();
                targets.add(targetForField(ctx.data(), field));
            }
            executeProbe(ctx, mutated, targets,
                    "Send co-varying numeric boundary tuple %s across fields %s".formatted(tuple, numericFields));
        }
    }

    private void executeProbe(ContainerContext ctx, String mutatedJson, Set<RequestTarget> targets, String scenario) {
        SimpleExecutorContext.SimpleExecutorContextBuilder builder = SimpleExecutorContext.builder()
                .fuzzer(this)
                .fuzzingData(ctx.data())
                .logger(logger)
                .payload(ctx.pathParamsContainer() ? ctx.data().getPayload() : mutatedJson)
                .validJson(true)
                .replaceRefData(true)
                .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_TWOXX)
                .scenario(scenario);
        if (ctx.pathParamsContainer()) {
            builder.pathParamsPayload(mutatedJson);
        }
        targets.forEach(builder::mutationTarget);
        simpleExecutor.execute(builder.build());
    }

    private record ContainerContext(FuzzingData data, String baseJson, boolean pathParamsContainer) {
    }

    private List<String> eligibleFields(FuzzingData data, String containerJson) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        Set<String> schemaFields = data.getAllFieldsByHttpMethod();
        if (schemaFields != null) {
            candidates.addAll(schemaFields);
        }
        candidates.addAll(extractJsonPrimitiveFields(containerJson));
        List<String> fields = new ArrayList<>();
        for (String field : candidates) {
            if (StringUtils.isNotBlank(field) && JsonUtils.isFieldInJson(containerJson, field)) {
                fields.add(field);
            }
        }
        return fields;
    }

    private static Set<String> extractJsonPrimitiveFields(String payload) {
        Set<String> result = new LinkedHashSet<>();
        JsonElement root = JsonUtils.parseAsJsonElement(payload);
        if (root != null && root.isJsonObject()) {
            collectPrimitiveKeys(root.getAsJsonObject(), "", 0, result);
        }
        return result;
    }

    private static void collectPrimitiveKeys(JsonObject object, String prefix, int depth, Set<String> target) {
        if (depth >= MAX_JSON_DEPTH) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            String path = prefix.isEmpty() ? entry.getKey() : prefix + "#" + entry.getKey();
            JsonElement value = entry.getValue();
            if (value == null || value.isJsonNull()) {
                continue;
            }
            if (value.isJsonPrimitive()) {
                target.add(path);
            } else if (value.isJsonObject()) {
                collectPrimitiveKeys(value.getAsJsonObject(), path, depth + 1, target);
            }
        }
    }

    private List<String> selectProseFields(FuzzingData data, List<String> fields) {
        List<String> selected = new ArrayList<>();
        for (String field : fields) {
            if (selected.size() >= MAX_PROSE_FIELDS) {
                break;
            }
            Schema<?> schema = schemaFor(data, field);
            if (SemanticValidValueGenerator.isProseField(field, schema)
                    && !SemanticValidValueGenerator.proseSamplesFor(schema).isEmpty()) {
                selected.add(field);
            }
        }
        return selected;
    }

    private Map<String, List<Object>> selectVocabularyFields(FuzzingData data, List<String> fields) {
        Map<String, List<Object>> selected = new LinkedHashMap<>();
        for (String field : fields) {
            if (selected.size() >= MAX_VOCABULARY_FIELDS) {
                break;
            }
            Schema<?> schema = schemaFor(data, field);
            if (!isEligibleForVocabulary(schema)) {
                continue;
            }
            List<Object> candidates = runtimeResourcePool.vocabularyValuesForField(field).stream()
                    .filter(candidate -> SemanticValidValueGenerator.matchesSchema(candidate, schema))
                    .toList();
            if (!candidates.isEmpty()) {
                selected.put(field, SemanticValidValueGenerator.selectStratified(candidates, MAX_VOCABULARY_PROBES_PER_FIELD));
            }
        }
        return selected;
    }

    private List<String> selectNumericFields(FuzzingData data, List<String> fields) {
        List<String> selected = new ArrayList<>();
        for (String field : fields) {
            if (selected.size() >= MAX_CO_VARYING_NUMERIC_FIELDS) {
                break;
            }
            if (SemanticValidValueGenerator.isNumericSchema(schemaFor(data, field))) {
                selected.add(field);
            }
        }
        return selected;
    }

    private static boolean isEligibleForVocabulary(Schema<?> schema) {
        if (schema == null) {
            return true;
        }
        if (schema.getEnum() != null && !schema.getEnum().isEmpty()) {
            return false;
        }
        return CatsModelUtils.isStringSchema(schema)
                || CatsModelUtils.isIntegerSchema(schema)
                || CatsModelUtils.isNumberSchema(schema);
    }

    private static boolean isNonEmptyJsonObject(String payload) {
        return !JsonUtils.isEmptyPayload(payload)
                && JsonUtils.isValidJson(payload)
                && payload.trim().startsWith("{");
    }

    private static Schema<?> schemaFor(FuzzingData data, String field) {
        Map<String, Schema> types = data.getRequestPropertyTypes();
        return types == null ? null : types.get(field);
    }

    private static RequestTarget targetForField(FuzzingData data, String field) {
        if (data.getPath() != null && OpenApiUtils.getPathVariables(data.getPath()).contains(field)) {
            return RequestTarget.path(field);
        }
        if (data.getQueryParams() != null && data.getQueryParams().contains(field)) {
            return RequestTarget.query(field);
        }
        return RequestTarget.body(field);
    }

    @Override
    public String description() {
        return "send domain-rich valid inputs combining mined response vocabulary, natural-language prose, and co-varying numeric tuples";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }
}
