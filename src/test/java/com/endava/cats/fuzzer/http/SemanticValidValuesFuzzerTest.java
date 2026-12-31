package com.endava.cats.fuzzer.http;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.util.JsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class SemanticValidValuesFuzzerTest {

    private SimpleExecutor simpleExecutor;
    private RuntimeResourcePool resourcePool;
    private CatsGlobalContext catsGlobalContext;
    private SemanticValidValuesFuzzer fuzzer;

    @BeforeEach
    void setup() throws Exception {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        catsGlobalContext = Mockito.mock(CatsGlobalContext.class);
        ProcessingArguments processingArguments = new ProcessingArguments();
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.loadRefData();
        filesArguments.loadQueryParams();
        filesArguments.loadURLParams();
        filesArguments.loadHeaders();
        resourcePool = new RuntimeResourcePool(processingArguments, filesArguments);
        fuzzer = new SemanticValidValuesFuzzer(simpleExecutor, resourcePool, catsGlobalContext);
    }

    @Test
    void shouldPairMinedResponseVocabularyWithRichProseOnFormOrBodyFields() {
        resourcePool.observe(
                ServiceData.builder().relativePath("/v2/languages").httpMethod(HttpMethod.GET).payload("{}").build(),
                CatsRequest.builder().httpMethod("GET").url("http://localhost/v2/languages").payload("{}").build(),
                CatsResponse.builder().responseCode(200)
                        .body("[{\"code\":\"en\",\"longCode\":\"en-US\"},{\"code\":\"de\",\"longCode\":\"de-DE\"},{\"code\":\"fr\",\"longCode\":\"fr\"}]")
                        .build());

        Map<String, Schema> types = new LinkedHashMap<>();
        types.put("text", stringSchema(null, null, null, null));
        types.put("language", stringSchema(null, null, null, null));
        FuzzingData data = FuzzingData.builder()
                .path("/v2/check")
                .method(HttpMethod.POST)
                .payload("{\"text\":\"abc\",\"language\":\"xyz\"}")
                .requestPropertyTypes(types)
                .requestContentTypes(List.of("application/x-www-form-urlencoded"))
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.atLeast(3)).execute(captor.capture());

        List<SimpleExecutorContext> executed = captor.getAllValues();
        Assertions.assertThat(executed)
                .allSatisfy(ctx -> {
                    Assertions.assertThat(ctx.getExpectedResponseCode()).isEqualTo(ResponseCodeFamilyPredefined.FOURXX_TWOXX);
                    Assertions.assertThat(ctx.isValidJson()).isTrue();
                    Assertions.assertThat(ctx.isReplaceRefData()).isTrue();
                });

        List<String> sentLanguages = executed.stream()
                .map(ctx -> String.valueOf(JsonUtils.getVariableFromJson(ctx.getPayload(), "language")))
                .toList();
        Assertions.assertThat(sentLanguages).contains("en-US", "de-DE", "fr");

        List<String> sentTexts = executed.stream()
                .map(ctx -> String.valueOf(JsonUtils.getVariableFromJson(ctx.getPayload(), "text")))
                .toList();
        Assertions.assertThat(sentTexts).anyMatch(text -> text.contains(" ") && text.length() > 30);
    }

    @Test
    void shouldRespectSchemaLengthBoundsAndSkipEnumOrStrictFormatProseFields() {
        Map<String, Schema> types = new LinkedHashMap<>();
        types.put("description", stringSchema(5, 24, null, null));
        types.put("status", enumSchema(List.of("OPEN", "CLOSED")));
        types.put("createdAt", stringSchema(null, null, "date-time", null));
        FuzzingData data = FuzzingData.builder()
                .path("/items")
                .method(HttpMethod.POST)
                .payload("{\"description\":\"abc\",\"status\":\"OPEN\",\"createdAt\":\"2025-01-01T00:00:00Z\"}")
                .requestPropertyTypes(types)
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.atLeastOnce()).execute(captor.capture());

        for (SimpleExecutorContext ctx : captor.getAllValues()) {
            String description = String.valueOf(JsonUtils.getVariableFromJson(ctx.getPayload(), "description"));
            Assertions.assertThat(description.length()).isBetween(5, 24);
            Assertions.assertThat(JsonUtils.getVariableFromJson(ctx.getPayload(), "status")).isEqualTo("OPEN");
            Assertions.assertThat(JsonUtils.getVariableFromJson(ctx.getPayload(), "createdAt")).isEqualTo("2025-01-01T00:00:00Z");
        }
    }

    @Test
    void shouldCoVaryMultiParameterNumericBoundaryTuplesRespectingSchemaBounds() {
        Map<String, Schema> types = new LinkedHashMap<>();
        types.put("n", numericSchema("integer", BigDecimal.ONE, BigDecimal.TEN));
        types.put("x", numericSchema("number", BigDecimal.ZERO, new BigDecimal("20")));
        FuzzingData data = FuzzingData.builder()
                .path("/api/bessj/{n}/{x}")
                .method(HttpMethod.GET)
                .payload("{\"n\":7,\"x\":12.5}")
                .requestPropertyTypes(types)
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.atLeast(4)).execute(captor.capture());

        List<SimpleExecutorContext> executed = captor.getAllValues();
        for (SimpleExecutorContext ctx : executed) {
            Number n = (Number) JsonUtils.getVariableFromJson(ctx.getPayload(), "n");
            Number x = (Number) JsonUtils.getVariableFromJson(ctx.getPayload(), "x");
            Assertions.assertThat(n.longValue()).isBetween(1L, 10L);
            Assertions.assertThat(x.doubleValue()).isBetween(0.0, 20.0);
        }
        long distinctPairs = executed.stream()
                .map(ctx -> JsonUtils.getVariableFromJson(ctx.getPayload(), "n") + ":" + JsonUtils.getVariableFromJson(ctx.getPayload(), "x"))
                .distinct()
                .count();
        Assertions.assertThat(distinctPairs).isGreaterThanOrEqualTo(4);
    }

    @Test
    void shouldReportNotApplicableForEmptyOrIneligiblePayloads() {
        FuzzingData empty = FuzzingData.builder()
                .path("/health")
                .method(HttpMethod.GET)
                .payload("{}")
                .requestPropertyTypes(Map.of())
                .headers(Set.of())
                .build();

        FuzzingData onlyUuid = FuzzingData.builder()
                .path("/users/{id}")
                .method(HttpMethod.GET)
                .payload("{\"id\":\"550e8400-e29b-41d4-a716-446655440000\"}")
                .requestPropertyTypes(Map.of("id", stringSchema(null, null, "uuid", null)))
                .headers(Set.of())
                .build();

        Assertions.assertThat(fuzzer.isApplicableTo(empty)).isFalse();
        Assertions.assertThat(fuzzer.isApplicableTo(onlyUuid)).isFalse();
        Assertions.assertThat(fuzzer.skipForHttpMethods()).containsExactly(HttpMethod.DELETE);
        Assertions.assertThat(fuzzer.description()).isNotBlank();
    }

    @Test
    void shouldStratifyLargeVocabularyCatalogsAndFuzzQueryParamsInPathParamsPayload() {
        StringBuilder languagesJson = new StringBuilder("[");
        for (int i = 0; i < 40; i++) {
            if (i > 0) {
                languagesJson.append(',');
            }
            languagesJson.append("{\"longCode\":\"lang-").append("%02d".formatted(i)).append("\"}");
        }
        languagesJson.append(']');
        resourcePool.observe(
                ServiceData.builder().relativePath("/v2/languages").httpMethod(HttpMethod.GET).payload("{}").build(),
                CatsRequest.builder().httpMethod("GET").url("http://localhost/v2/languages").payload("{}").build(),
                CatsResponse.builder().responseCode(200).body(languagesJson.toString()).build());

        Map<String, Schema> types = new LinkedHashMap<>();
        types.put("language", stringSchema(null, null, null, null));
        FuzzingData data = FuzzingData.builder()
                .path("/v2/check")
                .method(HttpMethod.POST)
                .payload("{\"ignored\":true}")
                .pathParamsPayload("{\"language\":\"xyz\"}")
                .queryParams(Set.of("language"))
                .requestPropertyTypes(types)
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(12)).execute(captor.capture());

        List<String> sentLanguages = captor.getAllValues().stream()
                .map(ctx -> String.valueOf(JsonUtils.getVariableFromJson(ctx.getPathParamsPayload(), "language")))
                .toList();
        Assertions.assertThat(sentLanguages).contains("lang-00", "lang-39");
    }

    @ParameterizedTest
    @CsvSource({"boolean,", "integer,", "array,", "string,enum"})
    void shouldNotSendProseToQueryParamsOfBodyMethodsWhenTheirSchemaIsNotFreeText(String type, String constraint) {
        Schema<Object> paramSchema = new Schema<>();
        paramSchema.setType(type);
        paramSchema.setEnum(constraint == null ? null : List.of("on", "off"));
        FuzzingData data = bodyAndQueryData(Map.of("spellcheck_query", paramSchema), "spellcheck_query").build();

        Assertions.assertThat(fuzzer.isApplicableTo(data)).isFalse();
        fuzzer.fuzz(data);

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldRespectLimitsOfFreeTextQueryParamsOfBodyMethods() {
        FuzzingData data = bodyAndQueryData(Map.of("search_text", stringSchema(null, 20, null, null)), "search_text").build();

        fuzzer.fuzz(data);

        Assertions.assertThat(executedContexts()).isNotEmpty().allSatisfy(ctx -> {
            Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(ctx.getPathParamsPayload(), "search_text"))).hasSizeLessThanOrEqualTo(20);
            Assertions.assertThat(ctx.getMutationTargets()).containsExactly(RequestTarget.query("search_text"));
        });
    }

    @ParameterizedTest
    @EnumSource(value = HttpMethod.class, names = {"POST", "DELETE"})
    void shouldUseTheSchemaOfTheChangedContainerWhenBodyFieldAndQueryParamHaveTheSameName(HttpMethod method) {
        FuzzingData data = bodyAndQueryData(Map.of("text", new Schema<>().type("boolean")), "text")
                .method(method)
                .hasRequestBody(true)
                .payload("{\"text\":\"abc\"}")
                .requestPropertyTypes(Map.of("text", stringSchema(null, null, null, null)))
                .build();

        fuzzer.fuzz(data);

        Assertions.assertThat(executedContexts()).isNotEmpty().allSatisfy(ctx -> {
            Assertions.assertThat(ctx.getPayload()).isNotEqualTo(data.getPayload());
            Assertions.assertThat(ctx.getPathParamsPayload()).isNull();
            Assertions.assertThat(ctx.getMutationTargets()).containsExactly(RequestTarget.body("text"));
        });
    }

    @Test
    void shouldNotLeakSchemasAcrossContainersOrSendProseToUntypedNonStringFields() {
        resourcePool.observe(
                ServiceData.builder().relativePath("/v2/languages").httpMethod(HttpMethod.GET).payload("{}").build(),
                CatsRequest.builder().httpMethod("GET").url("http://localhost/v2/languages").payload("{}").build(),
                CatsResponse.builder().responseCode(200).body("[{\"code\":\"en-US\"}]").build());

        FuzzingData data = FuzzingData.builder()
                .path("/v2/search")
                .method(HttpMethod.POST)
                .hasRequestBody(true)
                .payload("{\"query\":true,\"language\":42}")
                .pathParamsPayload("{\"query\":true,\"other\":1}")
                .queryParams(Set.of("query", "other"))
                .requestPropertyTypes(Map.of())
                .parameterPropertyTypes(Map.of("other", numericSchema("integer", BigDecimal.ONE, BigDecimal.TEN)))
                .headers(Set.of())
                .build();

        Assertions.assertThat(fuzzer.isApplicableTo(data)).isFalse();
        fuzzer.fuzz(data);

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @ParameterizedTest
    @CsvSource({"undeclared, false", "enumText, false", "shortText, true", "nested#shortText, true"})
    void shouldFindTheSchemaOfFieldsWithoutKnownTypes(String field, boolean applicable) {
        Schema<?> nested = new Schema<>().type("object").addProperty("shortText", stringSchema(null, 20, null, null));
        Schema<?> body = new Schema<>().type("object")
                .addProperty("enumText", enumSchema(List.of("OPEN", "CLOSED")))
                .addProperty("shortText", new Schema<>().$ref("#/components/schemas/Short"))
                .addProperty("nested", nested);
        String payload = field.contains("#") ? "{\"nested\":{\"shortText\":\"OPEN\"}}" : "{\"%s\":\"OPEN\"}".formatted(field.replace("undeclared", "text"));
        FuzzingData data = FuzzingData.builder()
                .path("/items").method(HttpMethod.POST).hasRequestBody(true).payload(payload)
                .requestPropertyTypes(Map.of())
                .requestBodySchema(body).reqSchema(body)
                .schemaMap(Map.of("Short", stringSchema(null, 20, null, null)))
                .headers(Set.of())
                .build();

        Assertions.assertThat(fuzzer.isApplicableTo(data)).isEqualTo(applicable);
        if (applicable) {
            fuzzer.fuzz(data);
            Assertions.assertThat(executedContexts()).allSatisfy(ctx ->
                    Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(ctx.getPayload(), field))).hasSizeLessThanOrEqualTo(20).contains(" "));
        }
    }

    @ParameterizedTest
    @CsvSource({"kind", "title"})
    void shouldNotReplaceDiscriminators(String field) {
        resourcePool.observe(
                ServiceData.builder().relativePath("/pets").httpMethod(HttpMethod.GET).payload("{}").build(),
                CatsRequest.builder().httpMethod("GET").url("http://localhost/pets").payload("{}").build(),
                CatsResponse.builder().responseCode(200).body("[{\"kind\":\"hamster\"}]").build());
        FuzzingData data = FuzzingData.builder()
                .path("/pets").method(HttpMethod.POST).hasRequestBody(true)
                .payload("{\"%s\":\"cat\"}".formatted(field))
                .requestPropertyTypes(Map.of(field, stringSchema(null, null, null, null)))
                .headers(Set.of())
                .build();

        Assertions.assertThat(fuzzer.isApplicableTo(data)).isTrue();
        Mockito.when(catsGlobalContext.isDiscriminator(field)).thenReturn(true);
        Assertions.assertThat(fuzzer.isApplicableTo(data)).isFalse();
    }

    @Test
    void shouldHonorExactMinEqualsMaxLengthProseBounds() {
        Map<String, Schema> types = Map.of("comment", stringSchema(12, 12, null, null));
        FuzzingData data = FuzzingData.builder()
                .path("/notes")
                .method(HttpMethod.POST)
                .payload("{\"comment\":\"abcdefghijkl\"}")
                .requestPropertyTypes(types)
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.atLeastOnce()).execute(captor.capture());

        for (SimpleExecutorContext ctx : captor.getAllValues()) {
            String comment = String.valueOf(JsonUtils.getVariableFromJson(ctx.getPayload(), "comment"));
            Assertions.assertThat(comment).hasSize(12);
        }
    }

    @Test
    void shouldMineSchemaDescriptionLiteralsWhenNoSiblingGetVocabularyExists() {
        Schema<String> langSchema = stringSchema(2, 10, null, null);
        langSchema.setDescription("Target language code, e.g. 'en-US', 'de-DE', 'auto'.");
        FuzzingData data = FuzzingData.builder()
                .path("/v2/check")
                .method(HttpMethod.POST)
                .payload("{\"language\":\"xx\"}")
                .requestPropertyTypes(Map.of("language", langSchema))
                .headers(Set.of())
                .build();

        Assertions.assertThat(fuzzer.isApplicableTo(data)).isTrue();
        fuzzer.fuzz(data);

        List<String> sentLanguages = executedContexts().stream()
                .map(ctx -> String.valueOf(JsonUtils.getVariableFromJson(ctx.getPayload(), "language")))
                .toList();
        Assertions.assertThat(sentLanguages).contains("en-US", "de-DE", "auto");
    }

    @Test
    void shouldIncludeObserved2xxFreeTextInProseProbes() {
        resourcePool.observe(
                ServiceData.builder().relativePath("/v1/reports").httpMethod(HttpMethod.GET).payload("{}").build(),
                CatsRequest.builder().httpMethod("GET").url("http://localhost/v1/reports").payload("{}").build(),
                CatsResponse.builder().responseCode(200)
                        .body("[{\"title\":\"Quarterly revenue report for European logistics\"}]")
                        .build());
        FuzzingData data = FuzzingData.builder()
                .path("/v1/search")
                .method(HttpMethod.POST)
                .payload("{\"query\":\"init\"}")
                .requestPropertyTypes(Map.of("query", stringSchema(null, null, null, null)))
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        List<String> sentQueries = executedContexts().stream()
                .map(ctx -> String.valueOf(JsonUtils.getVariableFromJson(ctx.getPayload(), "query")))
                .toList();
        Assertions.assertThat(sentQueries).contains("Quarterly revenue report for European logistics");
        Assertions.assertThat(sentQueries.getFirst()).contains("status:active");
    }

    @Test
    void shouldNotReplaceArrayFieldsWithScalarNumericTuplesWhenPropertyTypesStoreItemSchema() {
        Map<String, Schema> types = new LinkedHashMap<>();
        types.put("pow", numericSchema("integer", BigDecimal.ZERO, BigDecimal.valueOf(100)));
        types.put("nonce", numericSchema("integer", BigDecimal.ZERO, BigDecimal.valueOf(100)));
        types.put("height", numericSchema("integer", BigDecimal.ONE, BigDecimal.valueOf(100)));
        FuzzingData data = FuzzingData.builder()
                .path("/v3/key-blocks")
                .method(HttpMethod.POST)
                .payload("{\"pow\":[1,2,3],\"nonce\":5,\"height\":10}")
                .requestPropertyTypes(types)
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        for (SimpleExecutorContext ctx : executedContexts()) {
            Assertions.assertThat(JsonUtils.isArray(ctx.getPayload(), "pow")).isTrue();
            Assertions.assertThat(JsonUtils.isPrimitive(ctx.getPayload(), "nonce")).isTrue();
            Assertions.assertThat(JsonUtils.isPrimitive(ctx.getPayload(), "height")).isTrue();
        }
    }

    private List<SimpleExecutorContext> executedContexts() {
        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.atLeastOnce()).execute(captor.capture());
        return captor.getAllValues();
    }

    private static FuzzingData.FuzzingDataBuilder bodyAndQueryData(Map<String, Schema> parameterTypes, String queryParam) {
        return FuzzingData.builder()
                .path("/v2/search")
                .method(HttpMethod.POST)
                .payload("[{\"id\":\"1\"}]")
                .pathParamsPayload("{\"%s\":true}".formatted(queryParam))
                .queryParams(Set.of(queryParam))
                .requestPropertyTypes(Map.of())
                .parameterPropertyTypes(parameterTypes)
                .headers(Set.of());
    }

    private static Schema<String> stringSchema(Integer minLength, Integer maxLength, String format, String pattern) {
        Schema<String> schema = new Schema<>();
        schema.setType("string");
        schema.setMinLength(minLength);
        schema.setMaxLength(maxLength);
        schema.setFormat(format);
        schema.setPattern(pattern);
        return schema;
    }

    private static Schema<String> enumSchema(List<String> values) {
        Schema<String> schema = new Schema<>();
        schema.setType("string");
        schema.setEnum(values);
        return schema;
    }

    private static Schema<BigDecimal> numericSchema(String type, BigDecimal min, BigDecimal max) {
        Schema<BigDecimal> schema = new Schema<>();
        schema.setType(type);
        schema.setMinimum(min);
        schema.setMaximum(max);
        return schema;
    }
}
