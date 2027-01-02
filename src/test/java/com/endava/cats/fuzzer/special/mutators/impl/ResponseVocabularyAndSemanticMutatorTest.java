package com.endava.cats.fuzzer.special.mutators.impl;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.JsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class ResponseVocabularyAndSemanticMutatorTest {

    private RuntimeResourcePool resourcePool;
    private ResponseVocabularyAndSemanticMutator mutator;

    @BeforeEach
    void setup() throws Exception {
        CatsRandom.initRandom(42L);
        ProcessingArguments processingArguments = new ProcessingArguments();
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.loadRefData();
        filesArguments.loadQueryParams();
        filesArguments.loadURLParams();
        filesArguments.loadHeaders();
        resourcePool = new RuntimeResourcePool(processingArguments, filesArguments);
        mutator = new ResponseVocabularyAndSemanticMutator(resourcePool);
    }

    @Test
    void shouldMutateFieldUsingMinedResponseVocabularyWhenAvailable() {
        resourcePool.observe(
                ServiceData.builder().relativePath("/v2/languages").httpMethod(HttpMethod.GET).payload("{}").build(),
                CatsRequest.builder().httpMethod("GET").url("http://localhost/v2/languages").payload("{}").build(),
                CatsResponse.builder().responseCode(200)
                        .body("[{\"code\":\"en\",\"longCode\":\"en-US\"},{\"code\":\"de\",\"longCode\":\"de-DE\"}]")
                        .build());

        String mutated = mutator.mutate("{\"language\":\"xyz\",\"text\":\"abc\"}", "language");

        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(mutated, "language")))
                .isIn("en-US", "de-DE", "en", "de");
    }

    @Test
    void shouldMutateProseFieldWithNaturalLanguageRespectingMaxLength() {
        Schema<String> schema = new Schema<>();
        schema.setType("string");
        schema.setMaxLength(32);
        FuzzingData data = FuzzingData.builder()
                .requestPropertyTypes(Map.of("text", schema))
                .build();

        String mutated = mutator.mutate("{\"text\":\"abc\"}", "text", data);
        String value = String.valueOf(JsonUtils.getVariableFromJson(mutated, "text"));

        Assertions.assertThat(value).isNotEqualTo("abc");
        Assertions.assertThat(value.length()).isLessThanOrEqualTo(32);
        Assertions.assertThat(value).contains(" ");
    }

    @Test
    void shouldMutateNumericFieldWithSmallDomainBoundaryRespectingSchemaBounds() {
        Schema<BigDecimal> schema = new Schema<>();
        schema.setType("integer");
        schema.setMinimum(BigDecimal.ONE);
        schema.setMaximum(BigDecimal.valueOf(5));
        FuzzingData data = FuzzingData.builder()
                .requestPropertyTypes(Map.of("n", schema))
                .build();

        String mutated = mutator.mutate("{\"n\":100}", "n", data);
        Number value = (Number) JsonUtils.getVariableFromJson(mutated, "n");

        Assertions.assertThat(value.longValue()).isBetween(1L, 5L);
        Assertions.assertThat(mutator.description()).isNotBlank();
    }

    @Test
    void shouldNotInjectStringVocabularyIntoNumericSchemaField() {
        resourcePool.observe(
                ServiceData.builder().relativePath("/api/categories").httpMethod(HttpMethod.GET).payload("{}").build(),
                CatsRequest.builder().httpMethod("GET").url("http://localhost/api/categories").payload("{}").build(),
                CatsResponse.builder().responseCode(200).body("[{\"code\":\"BOOKS\"}]").build());

        Schema<BigDecimal> intSchema = new Schema<>();
        intSchema.setType("integer");
        intSchema.setMinimum(BigDecimal.ZERO);
        intSchema.setMaximum(BigDecimal.TEN);
        FuzzingData data = FuzzingData.builder()
                .requestPropertyTypes(Map.of("code", intSchema))
                .build();

        String mutated = mutator.mutate("{\"code\":7}", "code", data);
        Object value = JsonUtils.getVariableFromJson(mutated, "code");

        Assertions.assertThat(value).isInstanceOf(Number.class);
        Assertions.assertThat(((Number) value).longValue()).isBetween(0L, 10L);
    }

    @Test
    void shouldHandleBlankInputsBooleanFlipNumericWithoutSchemaAndFallbackProse() {
        Assertions.assertThat(mutator.mutate("  ", "name")).isEqualTo("  ");
        Assertions.assertThat(mutator.mutate("{\"name\":\"a\"}", "")).isEqualTo("{\"name\":\"a\"}");

        String flipped = mutator.mutate("{\"active\":true}", "active");
        Assertions.assertThat(JsonUtils.getVariableFromJson(flipped, "active")).isEqualTo(false);

        String numericNoSchema = mutator.mutate("{\"amount\":999}", "amount");
        Assertions.assertThat(JsonUtils.getVariableFromJson(numericNoSchema, "amount")).isInstanceOf(Number.class);

        String plainFallback = mutator.mutate("{\"code\":\"abc\"}", "code");
        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(plainFallback, "code"))).isNotBlank();

        Schema<String> tinyProseSchema = new Schema<>();
        tinyProseSchema.setType("string");
        tinyProseSchema.setMaxLength(1);
        tinyProseSchema.setMinLength(5);
        FuzzingData impossibleProse = FuzzingData.builder()
                .requestPropertyTypes(Map.of("description", tinyProseSchema))
                .build();
        String fallbackLiteral = mutator.mutate("{\"description\":\"x\"}", "description", impossibleProse);
        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(fallbackLiteral, "description")))
                .isEqualTo("example value");

        Schema<String> patternSchema = new Schema<>();
        patternSchema.setType("string");
        patternSchema.setPattern("^[0-9]{4}$");
        FuzzingData constrainedData = FuzzingData.builder()
                .requestPropertyTypes(Map.of("pin", patternSchema))
                .build();
        String preserved = mutator.mutate("{\"pin\":\"1234\"}", "pin", constrainedData);
        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(preserved, "pin")))
                .isEqualTo("1234");

        String missingField = mutator.mutate("{\"pin\":null}", "pin", constrainedData);
        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(missingField, "pin")))
                .isEqualTo("example value");

        Schema<String> freeStringSchema = new Schema<>();
        freeStringSchema.setType("string");
        FuzzingData unconstrainedNonProse = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/items")
                .requestPropertyTypes(Map.of("label", freeStringSchema))
                .build();
        String freeText = mutator.mutate("{\"label\":\"x\"}", "label", unconstrainedNonProse);
        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(freeText, "label"))).isNotBlank();
    }

    @Test
    void shouldUseDescriptionLiteralsFeedbackWeightedRankingAndOperationKeyFallbacks() {
        resourcePool.observe(
                ServiceData.builder().relativePath("/v2/status").httpMethod(HttpMethod.GET).payload("{}").build(),
                CatsRequest.builder().httpMethod("GET").url("http://localhost/v2/status").payload("{}").build(),
                CatsResponse.builder().responseCode(200).body("[{\"status\":\"ACTIVE\"}]").build());

        Schema<String> describedSchema = new Schema<>();
        describedSchema.setType("string");
        describedSchema.setDescription("Allowed values: `PENDING` or `CLOSED`");

        String opKey = "POST /orders";
        resourcePool.recordVocabularyFeedback(opKey, "status", "description", 200);
        resourcePool.recordVocabularyFeedback(opKey, "status", "description", 200);
        resourcePool.recordVocabularyFeedback(opKey, "status", "response", 400);

        FuzzingData withContractPath = FuzzingData.builder()
                .method(HttpMethod.POST)
                .contractPath("/orders")
                .requestPropertyTypes(Map.of("status", describedSchema))
                .build();

        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 30; i++) {
            String mutated = mutator.mutate("{\"status\":\"x\"}", "status", withContractPath);
            seen.add(String.valueOf(JsonUtils.getVariableFromJson(mutated, "status")));
        }
        Assertions.assertThat(seen).containsAnyOf("PENDING", "CLOSED", "ACTIVE");

        FuzzingData blankPath = FuzzingData.builder().method(HttpMethod.GET).path("").build();
        Assertions.assertThat(mutator.mutate("{\"flag\":false}", "flag", blankPath))
                .contains("true");
    }
}
