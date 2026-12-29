package com.endava.cats.fuzzer.http;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.util.JsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
    private SemanticValidValuesFuzzer fuzzer;

    @BeforeEach
    void setup() throws Exception {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        ProcessingArguments processingArguments = new ProcessingArguments();
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.loadRefData();
        filesArguments.loadQueryParams();
        filesArguments.loadURLParams();
        filesArguments.loadHeaders();
        resourcePool = new RuntimeResourcePool(processingArguments, filesArguments);
        fuzzer = new SemanticValidValuesFuzzer(simpleExecutor, resourcePool);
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
        Assertions.assertThat(fuzzer.skipForHttpMethods()).isEmpty();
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
