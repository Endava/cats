package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import java.util.Set;

@QuarkusTest
class VeryLargeUnicodeStringsInFieldsFuzzerTest {
    private ProcessingArguments processingArguments;

    private VeryLargeUnicodeStringsInFieldsFuzzer veryLargeUnicodeStringsInFieldsFuzzer;

    @BeforeEach
    void setup() {
        processingArguments = Mockito.mock(ProcessingArguments.class);
        veryLargeUnicodeStringsInFieldsFuzzer = new VeryLargeUnicodeStringsInFieldsFuzzer(null, null, null, processingArguments);
    }

    @Test
    void shouldOverrideDefaultMethods() {
        Assertions.assertThat(veryLargeUnicodeStringsInFieldsFuzzer.description()).isNotNull();
        Assertions.assertThat(veryLargeUnicodeStringsInFieldsFuzzer.typeOfDataSentToTheService()).isNotNull();
    }

    @Test
    void shouldGetPayloadSize() {
        Mockito.when(processingArguments.getLargeStringsSize()).thenReturn(20000);

        Assertions.assertThat(veryLargeUnicodeStringsInFieldsFuzzer.getFieldFuzzingStrategy(null, null).getFirst().getData().toString()).hasSizeGreaterThan(20000);
    }

    @Test
    void shouldGenerateLessThan500() {
        Mockito.when(processingArguments.getLargeStringsSize()).thenReturn(20);
        Assertions.assertThat(veryLargeUnicodeStringsInFieldsFuzzer.getFieldFuzzingStrategy(null, null).getFirst().getData().toString()).hasSize(20 + "cats".length());
    }

    @Test
    void shouldUseSmallerUnicodeSizeForUrlParametersInDefaultMode() {
        ProcessingArguments realArgs = new ProcessingArguments();
        VeryLargeUnicodeStringsInFieldsFuzzer fuzzer = new VeryLargeUnicodeStringsInFieldsFuzzer(null, null, null, realArgs);

        FuzzingData getData = FuzzingData.builder().method(HttpMethod.GET).build();
        FuzzingData postData = FuzzingData.builder().method(HttpMethod.POST).build();

        String urlValue = fuzzer.getFieldFuzzingStrategy(getData, "q").getFirst().getData().toString();
        String bodyValue = fuzzer.getFieldFuzzingStrategy(postData, "name").getFirst().getData().toString();

        Assertions.assertThat(urlValue.length()).isLessThanOrEqualTo(ProcessingArguments.DEFAULT_URL_UNICODE_STRINGS_SIZE + "cats".length());
        Assertions.assertThat(bodyValue.length()).isGreaterThan(ProcessingArguments.DEFAULT_LARGE_STRINGS_SIZE);

        realArgs.setExtremePayloads(true);
        String extremeUrlValue = fuzzer.getFieldFuzzingStrategy(getData, "q").getFirst().getData().toString();
        Assertions.assertThat(extremeUrlValue.length()).isGreaterThan(ProcessingArguments.EXTREME_LARGE_STRINGS_SIZE);

        realArgs.setExtremePayloads(false);
        FuzzingData postWithQuery = FuzzingData.builder().method(HttpMethod.POST).queryParams(Set.of("filter")).build();
        String postQueryValue = fuzzer.getFieldFuzzingStrategy(postWithQuery, "filter").getFirst().getData().toString();
        String postBodyValue = fuzzer.getFieldFuzzingStrategy(postWithQuery, "name").getFirst().getData().toString();
        String postNullField = fuzzer.getFieldFuzzingStrategy(postWithQuery, null).getFirst().getData().toString();
        Assertions.assertThat(postQueryValue.length()).isLessThanOrEqualTo(ProcessingArguments.DEFAULT_URL_UNICODE_STRINGS_SIZE + "cats".length());
        Assertions.assertThat(postBodyValue.length()).isGreaterThan(ProcessingArguments.DEFAULT_LARGE_STRINGS_SIZE);
        Assertions.assertThat(postNullField.length()).isGreaterThan(ProcessingArguments.DEFAULT_LARGE_STRINGS_SIZE);
    }

    @Test
    void shouldOverrideToNotMatchPatterns() {
        Assertions.assertThat(veryLargeUnicodeStringsInFieldsFuzzer.shouldCheckForFuzzedValueMatchingPattern()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"POST,true", "GET,false"})
    void shouldNotMatchResponseContentType(HttpMethod method, boolean expected) {
        FuzzingData data = FuzzingData.builder().method(method).build();
        Assertions.assertThat(veryLargeUnicodeStringsInFieldsFuzzer.shouldMatchContentType(data)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"POST,true", "GET,false"})
    void shouldMatchResponseSchema(HttpMethod method, boolean expected) {
        FuzzingData data = FuzzingData.builder().method(method).build();
        Assertions.assertThat(veryLargeUnicodeStringsInFieldsFuzzer.shouldMatchResponseSchema(data)).isEqualTo(expected);
    }
}