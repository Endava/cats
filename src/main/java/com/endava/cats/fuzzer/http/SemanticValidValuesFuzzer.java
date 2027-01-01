package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.generator.simple.DescriptionLiteralExtractor;
import com.endava.cats.generator.simple.SemanticValidValueGenerator;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.pool.VocabularyCandidate;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.SchemaPathResolver;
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
import java.util.Optional;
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
    private final CatsGlobalContext catsGlobalContext;

    @Inject
    public SemanticValidValuesFuzzer(SimpleExecutor simpleExecutor, RuntimeResourcePool runtimeResourcePool, CatsGlobalContext catsGlobalContext) {
        this.simpleExecutor = simpleExecutor;
        this.runtimeResourcePool = runtimeResourcePool;
        this.catsGlobalContext = catsGlobalContext;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (!isApplicableTo(data)) {
            return;
        }
        if (isNonEmptyJsonObject(data.getPayload())) {
            fuzzPayloadContainer(new ContainerContext(data, data.getPayload(), false));
        }
        if (isNonEmptyJsonObject(data.getPathParamsPayload())) {
            fuzzPayloadContainer(new ContainerContext(data, data.getPathParamsPayload(), true));
        }
    }

    @Override
    public boolean isApplicableTo(FuzzingData data) {
        if (data == null) {
            return false;
        }
        return hasEligibleProbes(new ContainerContext(data, data.getPayload(), false))
                || hasEligibleProbes(new ContainerContext(data, data.getPathParamsPayload(), true));
    }

    private boolean hasEligibleProbes(ContainerContext ctx) {
        if (!isNonEmptyJsonObject(ctx.baseJson())) {
            return false;
        }
        List<String> fields = eligibleFields(ctx);
        if (fields.isEmpty()) {
            return false;
        }
        return !selectVocabularyFields(ctx, fields).isEmpty()
                || !selectProseFields(ctx, fields).isEmpty()
                || selectNumericFields(ctx, fields).size() >= 2;
    }

    private void fuzzPayloadContainer(ContainerContext ctx) {
        List<String> fields = eligibleFields(ctx);
        List<String> proseFields = selectProseFields(ctx, fields);
        Map<String, List<Object>> vocabularyByField = selectVocabularyFields(ctx, fields);
        List<String> numericFields = selectNumericFields(ctx, fields);

        boolean pairedPrimaryProse = executeVocabularyProbes(ctx, vocabularyByField, proseFields);
        executeProseProbes(ctx, proseFields, pairedPrimaryProse);
        executeNumericTupleProbes(ctx, numericFields);
    }

    /** Known values include identifiers of existing resources, which must not be deleted. */
    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.DELETE);
    }

    private boolean executeVocabularyProbes(ContainerContext ctx,
                                            Map<String, List<Object>> vocabularyByField, List<String> proseFields) {
        String primaryProseField = proseFields.isEmpty() ? null : proseFields.getFirst();
        List<String> proseSamples = primaryProseField == null
                ? List.of()
                : SemanticValidValueGenerator.proseSamplesFor(
                        primaryProseField, schemaFor(ctx, primaryProseField), runtimeResourcePool.observedFreeTextValues());

        boolean pairedPrimary = false;
        for (Map.Entry<String, List<Object>> entry : vocabularyByField.entrySet()) {
            String field = entry.getKey();
            List<Object> values = entry.getValue();
            for (int i = 0; i < values.size(); i++) {
                Object vocabValue = values.get(i);
                String mutated = CatsUtil.justReplaceField(ctx.baseJson(), field, vocabValue).json();
                Set<RequestTarget> targets = new LinkedHashSet<>();
                targets.add(targetForField(ctx, field));
                if (primaryProseField != null && !proseSamples.isEmpty() && !primaryProseField.equals(field)) {
                    String prose = proseSamples.get(i % proseSamples.size());
                    mutated = CatsUtil.justReplaceField(mutated, primaryProseField, prose).json();
                    targets.add(targetForField(ctx, primaryProseField));
                    pairedPrimary = true;
                }
                executeProbe(ctx, mutated, targets,
                        "Send mined response vocabulary value [%s] for field [%s]".formatted(vocabValue, field));
            }
        }
        return pairedPrimary;
    }

    private void executeProseProbes(ContainerContext ctx, List<String> proseFields, boolean alreadyPairedPrimaryWithVocab) {
        int startIndex = alreadyPairedPrimaryWithVocab ? 1 : 0;
        for (int f = startIndex; f < proseFields.size(); f++) {
            String field = proseFields.get(f);
            List<String> samples = SemanticValidValueGenerator.proseSamplesFor(
                    field, schemaFor(ctx, field), runtimeResourcePool.observedFreeTextValues());
            for (int i = 0; i < samples.size(); i++) {
                String mutated = CatsUtil.justReplaceField(ctx.baseJson(), field, samples.get(i)).json();
                executeProbe(ctx, mutated, Set.of(targetForField(ctx, field)),
                        "Send realistic multi-sentence prose sample #%d for field [%s]".formatted(i + 1, field));
            }
        }
    }

    private void executeNumericTupleProbes(ContainerContext ctx, List<String> numericFields) {
        if (numericFields.size() < 2) {
            return;
        }
        List<Schema<?>> schemas = numericFields.stream().<Schema<?>>map(field -> schemaFor(ctx, field)).toList();
        List<List<Number>> tuples = SemanticValidValueGenerator.coVaryingNumericTuples(schemas);
        for (List<Number> tuple : tuples) {
            String mutated = ctx.baseJson();
            Set<RequestTarget> targets = new LinkedHashSet<>();
            for (int i = 0; i < numericFields.size(); i++) {
                String field = numericFields.get(i);
                mutated = CatsUtil.justReplaceField(mutated, field, tuple.get(i)).json();
                targets.add(targetForField(ctx, field));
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

    private List<String> eligibleFields(ContainerContext ctx) {
        Set<String> candidates = new LinkedHashSet<>(Optional.ofNullable(ctx.data().getAllFieldsByHttpMethod()).orElseGet(Set::of));
        candidates.addAll(extractJsonPrimitiveFields(ctx.baseJson()));
        return candidates.stream()
                .filter(StringUtils::isNotBlank)
                .filter(field -> ctx.pathParamsContainer() || !catsGlobalContext.isDiscriminator(field))
                .filter(field -> JsonUtils.isFieldInJson(ctx.baseJson(), field))
                .filter(field -> JsonUtils.isPrimitive(ctx.baseJson(), field))
                .toList();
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

    private List<String> selectProseFields(ContainerContext ctx, List<String> fields) {
        List<String> selected = new ArrayList<>();
        for (String field : fields) {
            if (selected.size() >= MAX_PROSE_FIELDS) {
                break;
            }
            Schema<?> schema = schemaFor(ctx, field);
            if (schema != null && SemanticValidValueGenerator.isProseField(field, schema)
                    && !SemanticValidValueGenerator.proseSamplesFor(schema).isEmpty()) {
                selected.add(field);
            }
        }
        return selected;
    }

    private Map<String, List<Object>> selectVocabularyFields(ContainerContext ctx, List<String> fields) {
        Map<String, List<Object>> selected = new LinkedHashMap<>();
        String opKey = operationKey(ctx.data());
        for (String field : fields) {
            if (selected.size() >= MAX_VOCABULARY_FIELDS) {
                break;
            }
            resolveVocabularyProbes(ctx, opKey, field).ifPresent(probes -> selected.put(field, probes));
        }
        return selected;
    }

    private Optional<List<Object>> resolveVocabularyProbes(ContainerContext ctx, String opKey, String field) {
        Schema<?> schema = schemaFor(ctx, field);
        if (!isEligibleForVocabulary(schema)) {
            return Optional.empty();
        }
        List<VocabularyCandidate> combined = new ArrayList<>(runtimeResourcePool.vocabularyCandidatesForField(opKey, field));
        DescriptionLiteralExtractor.extractLiterals(schema).forEach(lit ->
                combined.add(new VocabularyCandidate(lit, VocabularyCandidate.SOURCE_DESCRIPTION)));
        List<VocabularyCandidate> ranked = runtimeResourcePool.rankVocabularyCandidates(opKey, field, combined).stream()
                .filter(candidate -> SemanticValidValueGenerator.matchesSchema(candidate.value(), schema))
                .toList();
        return ranked.isEmpty() ? Optional.empty() : Optional.of(selectFeedbackAware(opKey, field, ranked));
    }

    private List<Object> selectFeedbackAware(String opKey, String field, List<VocabularyCandidate> ranked) {
        if (ranked.size() <= MAX_VOCABULARY_PROBES_PER_FIELD) {
            return ranked.stream().map(VocabularyCandidate::value).toList();
        }
        double topScore = runtimeResourcePool.vocabularyFeedbackScore(opKey, field, ranked.getFirst().sourceKey());
        double bottomScore = runtimeResourcePool.vocabularyFeedbackScore(opKey, field, ranked.getLast().sourceKey());
        if (topScore <= bottomScore) {
            return SemanticValidValueGenerator.selectStratified(
                    ranked.stream().map(VocabularyCandidate::value).toList(), MAX_VOCABULARY_PROBES_PER_FIELD);
        }
        List<Object> preferred = ranked.stream()
                .filter(c -> runtimeResourcePool.vocabularyFeedbackScore(opKey, field, c.sourceKey()) >= topScore)
                .map(VocabularyCandidate::value)
                .toList();
        List<Object> exploratory = ranked.stream()
                .filter(c -> runtimeResourcePool.vocabularyFeedbackScore(opKey, field, c.sourceKey()) < topScore)
                .map(VocabularyCandidate::value)
                .toList();
        int preferredBudget = Math.min(preferred.size(), MAX_VOCABULARY_PROBES_PER_FIELD - Math.min(2, exploratory.size()));
        List<Object> chosen = new ArrayList<>(SemanticValidValueGenerator.selectStratified(preferred, preferredBudget));
        chosen.addAll(SemanticValidValueGenerator.selectStratified(exploratory, MAX_VOCABULARY_PROBES_PER_FIELD - chosen.size()));
        return List.copyOf(chosen);
    }

    private static String operationKey(FuzzingData data) {
        if (data == null || data.getMethod() == null) {
            return "";
        }
        String path = StringUtils.defaultIfBlank(data.getContractPath(), StringUtils.defaultString(data.getPath()));
        return path.isEmpty() ? "" : data.getMethod().name() + " " + path;
    }

    private List<String> selectNumericFields(ContainerContext ctx, List<String> fields) {
        List<String> selected = new ArrayList<>();
        for (String field : fields) {
            if (selected.size() >= MAX_CO_VARYING_NUMERIC_FIELDS) {
                break;
            }
            if (SemanticValidValueGenerator.isNumericSchema(schemaFor(ctx, field))) {
                selected.add(field);
            }
        }
        return selected;
    }

    private static boolean isEligibleForVocabulary(Schema<?> schema) {
        if (schema == null) {
            return false;
        }
        if ((schema.getEnum() != null && !schema.getEnum().isEmpty()) || schema.getConst() != null) {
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

    /** Fields without a known schema are not changed, because there is no way to tell which values are valid. */
    private static Schema<?> schemaFor(ContainerContext ctx, String field) {
        FuzzingData data = ctx.data();
        Map<String, Schema> bodyTypes = Optional.ofNullable(data.getRequestPropertyTypes()).orElseGet(Map::of);
        Map<String, Schema> parameterTypes = Optional.ofNullable(data.getParameterPropertyTypes()).orElseGet(Map::of);
        if (ctx.pathParamsContainer()) {
            return parameterTypes.isEmpty() ? bodyTypes.get(field) : parameterTypes.get(field);
        }
        return Optional.<Schema<?>>ofNullable(bodyTypes.get(field)).orElseGet(() -> findDeclaredSchema(data, field));
    }

    private static Schema<?> findDeclaredSchema(FuzzingData data, String field) {
        Schema<?> root = data.getRequestBodySchema() != null ? data.getRequestBodySchema() : data.getReqSchema();
        Map<String, Schema> schemas = Optional.ofNullable(data.getSchemaMap()).orElseGet(Map::of);
        return new SchemaPathResolver(schemas).findUnambiguous(root, field)
                .<Schema<?>>map(schema -> CatsModelUtils.resolveSchema(schema, schemas))
                .orElse(null);
    }

    private static RequestTarget targetForField(ContainerContext ctx, String field) {
        FuzzingData data = ctx.data();
        if (!ctx.pathParamsContainer() && FuzzingData.sendsRequestBody(data)) {
            return RequestTarget.body(field);
        }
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
