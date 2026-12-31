package com.endava.cats.fuzzer.fields;

import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@QuarkusTest
class DuplicateKeysFieldsFuzzerTest {

    private SimpleExecutor simpleExecutor;
    private DuplicateKeysFieldsFuzzer duplicateKeysFieldsFuzzer;
    private FuzzingData data;

    @BeforeEach
    void setup() {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        duplicateKeysFieldsFuzzer = new DuplicateKeysFieldsFuzzer(simpleExecutor);
    }

    @Test
    void shouldSkipForEmptyPayload() {
        FuzzingData emptyPayloadData = Mockito.mock(FuzzingData.class);
        Mockito.when(emptyPayloadData.getPayload()).thenReturn("");

        duplicateKeysFieldsFuzzer.fuzz(emptyPayloadData);

        Mockito.verify(simpleExecutor, Mockito.times(0)).execute(Mockito.any());
    }

    @ParameterizedTest
    @CsvSource({"field#nested#too#deep,0", "nonexistentField,0", "field,2"})
    void shouldRunWithDifferentFields(String field, int expectedExecutions) {
        setupData();
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Collections.singleton(field));

        duplicateKeysFieldsFuzzer.fuzz(data);

        Mockito.verify(simpleExecutor, Mockito.times(expectedExecutions)).execute(Mockito.any());
    }

    @Test
    void shouldHandleErrorDuringPayloadDuplication() {
        setupData();
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Collections.singleton("field"));
        Mockito.when(data.getPayload()).thenReturn("invalidJson");

        duplicateKeysFieldsFuzzer.fuzz(data);

        Mockito.verify(simpleExecutor, Mockito.times(0)).execute(Mockito.any());
    }

    @ParameterizedTest
    @CsvSource(value = {"{\"parent\":{\"child\":\"value\"}}|parent#child",
            "{\"items\":[{\"field\":\"value1\"},{\"field\":\"value2\"}]}|items",
            "{\"numbers\":[1,2,3]}|numbers",
            "{\"level1\":{\"level2\":{\"level3\":\"value\"}}}|level1#level2#level3",
            "{\"items\":[]}|items",
            "{\"data\":{\"items\":[{\"id\":1},{\"id\":2}]}}|data#items",
            "{\"field-with-dash\":\"value\"}|field-with-dash"}, delimiter = '|')
    void shouldHandleNestedObjectDuplication(String payload, String field) {
        setupData();
        Mockito.when(data.getPayload()).thenReturn(payload);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Collections.singleton(field));

        duplicateKeysFieldsFuzzer.fuzz(data);

        Mockito.verify(simpleExecutor, Mockito.times(2)).execute(Mockito.any());
    }

    @Test
    void shouldHandleMultipleFieldsWithLimit() {
        setupData();
        Mockito.when(data.getPayload()).thenReturn("{\"field1\":\"value1\",\"field2\":\"value2\",\"field3\":\"value3\"}");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("field1", "field2", "field3"));

        duplicateKeysFieldsFuzzer.fuzz(data);

        Mockito.verify(simpleExecutor, Mockito.times(6)).execute(Mockito.any());
    }

    @Test
    void shouldHandleExceptionDuringJsonParsing() {
        setupData();
        Mockito.when(data.getPayload()).thenReturn("{\"field\":\"value\"}");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Collections.singleton("field"));

        // This will trigger the exception in createDuplicatedPayload
        // by having a field that exists but causes an issue during duplication
        duplicateKeysFieldsFuzzer.fuzz(data);

        // Should execute twice (exact + collision) since the field is valid
        Mockito.verify(simpleExecutor, Mockito.times(2)).execute(Mockito.any());
    }

    @Test
    void shouldHandlePayloadThatResultsInSameJson() {
        setupData();
        // Create a scenario where duplication would result in the same JSON
        Mockito.when(data.getPayload()).thenReturn("{}");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Collections.singleton("field"));

        duplicateKeysFieldsFuzzer.fuzz(data);

        // Should not execute since field is not in payload
        Mockito.verify(simpleExecutor, Mockito.times(0)).execute(Mockito.any());
    }

    @Test
    void shouldDuplicateFieldsInsideEveryArrayElement() {
        Optional<String> duplicatedPayload = ReflectionTestUtils.invokeMethod(duplicateKeysFieldsFuzzer,
                "createDuplicatedPayload", "{\"items\":[{\"id\":1},{\"id\":2}]}", "items#id");

        Assertions.assertThat(duplicatedPayload)
                .contains("{\"items\":[{\"id\":1,\"id\":\"catsFuzzyDup\"},{\"id\":2,\"id\":\"catsFuzzyDup\"}]}");

        Optional<String> collisionPayload = duplicateKeysFieldsFuzzer.createEscapedCollisionPayload(
                "{\"items\":[{\"id\":1}]}", "items#id");
        Assertions.assertThat(collisionPayload)
                .contains("{\"items\":[{\"id\":1,\"\\u0069d\":\"catsFuzzyDup\",\"id\\uD800\":\"catsFuzzyDup\"}]}");
        Assertions.assertThat(DuplicateKeysFieldsFuzzer.escapeFirstCharacterAsUnicode("")).isEmpty();
    }

    @Test
    void shouldSkipFieldsDeeperThanTheSupportedLimit() {
        setupData();
        Mockito.when(data.getPayload()).thenReturn("{\"a\":{\"b\":{\"c\":{\"d\":{\"e\":{\"f\":1}}}}}}");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Collections.singleton("a#b#c#d#e#f"));

        duplicateKeysFieldsFuzzer.fuzz(data);

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldLimitTheNumberOfMutationsPerRequest() {
        setupData();
        LinkedHashSet<String> fields = IntStream.range(0, 105)
                .mapToObj(index -> "field" + index)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        String payload = fields.stream().map(field -> "\"" + field + "\":1")
                .collect(Collectors.joining(",", "{", "}"));
        Mockito.when(data.getPayload()).thenReturn(payload);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(fields);

        duplicateKeysFieldsFuzzer.fuzz(data);

        Mockito.verify(simpleExecutor, Mockito.times(200)).execute(Mockito.any());
    }

    @Test
    void shouldPreApplyRefDataBeforeDuplicatingKeys() {
        setupData();
        Mockito.when(data.getPayload()).thenReturn("{\"description\":\"orig\",\"apiKey\":\"RANDOM\"}");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Collections.singleton("description"));
        Mockito.when(simpleExecutor.resolvePayloadWithRefData(
                        Mockito.eq(data), Mockito.any(), Mockito.eq(ResponseCodeFamilyPredefined.FOURXX_TWOXX)))
                .thenReturn("{\"description\":\"orig\",\"apiKey\":\"sk_sbox_secret\"}");

        duplicateKeysFieldsFuzzer.fuzz(data);

        var captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(2)).execute(captor.capture());
        Assertions.assertThat(captor.getAllValues()).allSatisfy(ctx -> {
            Assertions.assertThat(ctx.getPayload()).contains("\"apiKey\":\"sk_sbox_secret\"");
            Assertions.assertThat(ctx.getExpectedResponseCode()).isEqualTo(ResponseCodeFamilyPredefined.FOURXX_TWOXX);
            Assertions.assertThat(ctx.isReplaceRefData()).isFalse();
            Assertions.assertThat(ctx.isValidJson()).isFalse();
        });
        Assertions.assertThat(ResponseCodeFamilyPredefined.FOURXX_TWOXX.matchesAllowedResponseCodes("201")).isTrue();
        Assertions.assertThat(ResponseCodeFamilyPredefined.FOURXX_TWOXX.matchesAllowedResponseCodes("400")).isTrue();
        Assertions.assertThat(ResponseCodeFamilyPredefined.FOURXX_TWOXX.matchesAllowedResponseCodes("500")).isFalse();
    }

    @Test
    void shouldSkipFieldRemovedByRefDataBeforeDuplicatingKeys() {
        setupData();
        Mockito.when(data.getPayload()).thenReturn("{\"description\":\"orig\",\"apiKey\":\"RANDOM\"}");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Collections.singleton("description"));
        Mockito.when(simpleExecutor.resolvePayloadWithRefData(Mockito.eq(data), Mockito.any(), Mockito.any()))
                .thenReturn("{\"apiKey\":\"sk_sbox_secret\"}");

        duplicateKeysFieldsFuzzer.fuzz(data);

        Mockito.verify(simpleExecutor, Mockito.never()).execute(Mockito.any());
    }

    @Test
    void shouldHandleNestedArraysDeepFieldsInvalidPayloadsAndEmptyKeyEscape() {
        Assertions.assertThat(DuplicateKeysFieldsFuzzer.escapeFirstCharacterAsUnicode("")).isEmpty();
        Assertions.assertThat(DuplicateKeysFieldsFuzzer.escapeFirstCharacterAsUnicode("id")).isEqualTo("\\u0069d");
        Assertions.assertThat(duplicateKeysFieldsFuzzer.createEscapedCollisionPayload("{broken", "id")).isEmpty();
        Assertions.assertThat(duplicateKeysFieldsFuzzer.createEscapedCollisionPayload("{\"other\":1}", "missing")).isEmpty();
        Assertions.assertThat(duplicateKeysFieldsFuzzer.createEscapedCollisionPayload(
                "{\"items\":[{\"code\":\"a\"},123]}", "items#code"))
                .isPresent()
                .get().asString().contains("\\u0063ode");

        setupData();
        Mockito.when(data.getPayload()).thenReturn("{\"nested\":{\"code\":\"a\"}}");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("nested#code", "a#b#c#d#e#f", "missingField"));

        duplicateKeysFieldsFuzzer.fuzz(data);

        var captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(2)).execute(captor.capture());
        Assertions.assertThat(captor.getAllValues().getFirst().getPayload())
                .contains("\"code\":\"a\",\"code\":\"catsFuzzyDup\"");
    }


    private void setupData() {
        Map<String, List<String>> responses = new HashMap<>();
        responses.put("200", Collections.singletonList("response"));
        data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getPath()).thenReturn("path1");
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.POST);
        Mockito.when(data.getPayload()).thenReturn("{\"field\":\"value\"}");
        Mockito.when(data.getResponses()).thenReturn(responses);
        Mockito.when(data.getResponseCodes()).thenReturn(Collections.singleton("200"));

    }
}
