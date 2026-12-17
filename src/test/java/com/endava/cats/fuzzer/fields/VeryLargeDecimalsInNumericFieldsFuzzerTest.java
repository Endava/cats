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
class VeryLargeDecimalsInNumericFieldsFuzzerTest {
    private VeryLargeDecimalsInNumericFieldsFuzzer veryLargeDecimalsInNumericFieldsFuzzer;
    private ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        processingArguments = new ProcessingArguments();
        veryLargeDecimalsInNumericFieldsFuzzer = new VeryLargeDecimalsInNumericFieldsFuzzer(null, null, null, processingArguments);
    }

    @Test
    void shouldReturnDescriptionAndTypeOfData() {
        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.description()).contains("500");
        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.typeOfDataSentToTheService()).isNotNull();

    }

    @Test
    void shouldUseDefaultAppReachableSizeAndExtremePayloadsSize() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new NumberSchema()));

        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().getData().toString())
                .hasSize(ProcessingArguments.DEFAULT_LARGE_NUMBERS_SIZE + 41);

        processingArguments.setExtremePayloads(true);
        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().getData().toString())
                .hasSize(ProcessingArguments.EXTREME_LARGE_STRINGS_SIZE + 41);
    }

    @Test
    void shouldGetPayloadSizeForNumberSchema() {
        new CommandLine(processingArguments).parseArgs("--largeStringsSize=20000");
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new NumberSchema()));

        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().getData().toString()).hasSize(20041);
    }

    @Test
    void shouldGetPayloadSizeForIntegerSchema() {
        new CommandLine(processingArguments).parseArgs("--largeStringsSize=30000");
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new IntegerSchema()));

        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().getData().toString()).hasSize(30041);
    }

    @Test
    void shouldSkipWhenNotNumericFields() {
        new CommandLine(processingArguments).parseArgs("--largeStringsSize=30000");
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new StringSchema()));

        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "myField").getFirst().isSkip()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"POST,true", "GET,false"})
    void shouldNotMatchResponseContentType(HttpMethod method, boolean expected) {
        FuzzingData data = FuzzingData.builder().method(method).build();
        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.shouldMatchContentType(data)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"POST,true", "GET,false"})
    void shouldMatchResponseSchema(HttpMethod method, boolean expected) {
        FuzzingData data = FuzzingData.builder().method(method).build();
        Assertions.assertThat(veryLargeDecimalsInNumericFieldsFuzzer.shouldMatchResponseSchema(data)).isEqualTo(expected);
    }
}
