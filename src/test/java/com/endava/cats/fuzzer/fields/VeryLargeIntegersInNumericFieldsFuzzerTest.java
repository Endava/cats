package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import picocli.CommandLine;

import java.util.Map;

@QuarkusTest
class VeryLargeIntegersInNumericFieldsFuzzerTest {
    private VeryLargeIntegersInNumericFieldsFuzzer veryLargeIntegersInNumericFieldsFuzzer;
    private ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        processingArguments = new ProcessingArguments();
        veryLargeIntegersInNumericFieldsFuzzer = new VeryLargeIntegersInNumericFieldsFuzzer(null, null, null, processingArguments);
    }

    @Test
    void shouldReturnDescriptionAndTypeOfData() {
        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.description()).contains("500");
        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.typeOfDataSentToTheService()).isNotNull();

    }

    @Test
    void shouldUseDefaultAppReachableSizeAndExtremePayloadsSize() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new NumberSchema()));

        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().getData().toString())
                .hasSize(ProcessingArguments.DEFAULT_LARGE_NUMBERS_SIZE);

        processingArguments.setExtremePayloads(true);
        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().getData().toString())
                .hasSize(ProcessingArguments.EXTREME_LARGE_STRINGS_SIZE);
    }

    @Test
    void shouldGetPayloadSizeForNumberSchema() {
        new CommandLine(processingArguments).parseArgs("--largeStringsSize=20000");
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new NumberSchema()));

        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().getData().toString()).hasSize(20000);
    }

    @Test
    void shouldGetPayloadSizeForIntegerSchema() {
        new CommandLine(processingArguments).parseArgs("--largeStringsSize=30000");
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new IntegerSchema()));

        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().getData().toString()).hasSize(30000);
    }

    @Test
    void shouldSkipWhenNotNumericFields() {
        new CommandLine(processingArguments).parseArgs("--largeStringsSize=30000");
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new StringSchema()));

        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().isSkip()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"POST,true", "GET,false"})
    void shouldNotMatchResponseContentType(HttpMethod method, boolean expected) {
        FuzzingData data = FuzzingData.builder().method(method).build();
        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.shouldMatchContentType(data)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"POST,true", "GET,false"})
    void shouldMatchResponseSchema(HttpMethod method, boolean expected) {
        FuzzingData data = FuzzingData.builder().method(method).build();
        Assertions.assertThat(veryLargeIntegersInNumericFieldsFuzzer.shouldMatchResponseSchema(data)).isEqualTo(expected);
    }
}
