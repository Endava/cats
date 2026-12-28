package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Map;

@QuarkusTest
class MaximumExactNumbersInNumericFieldsFuzzerTest {
    private MaximumExactNumbersInNumericFieldsFuzzer maximumExactNumbersInNumericFieldsFuzzer;

    private FilesArguments filesArguments;

    @BeforeEach
    void setup() {
        filesArguments = Mockito.mock(FilesArguments.class);
        maximumExactNumbersInNumericFieldsFuzzer = new MaximumExactNumbersInNumericFieldsFuzzer(null, null, filesArguments);
        Mockito.when(filesArguments.getRefData(Mockito.anyString())).thenReturn(Collections.emptyMap());
    }

    @Test
    void shouldApply() {
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.getSchemaTypesTheFuzzerWillApplyTo()).containsOnly("integer", "number");
    }

    @Test
    void shouldNotRunWhenRefData() {
        Mockito.when(filesArguments.getRefData("/test")).thenReturn(Map.of("test", "value"));
        StringSchema stringSchema = new StringSchema();
        FuzzingData data = FuzzingData.builder().path("/test").requestPropertyTypes(Collections.singletonMap("test", stringSchema)).build();
        stringSchema.setMaximum(new BigDecimal(100));
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.hasBoundaryDefined("test", data)).isFalse();
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.description()).isNotBlank();
    }

    @Test
    void shouldNotHaveBoundaryDefined() {
        StringSchema stringSchema = new StringSchema();
        FuzzingData data = FuzzingData.builder().requestPropertyTypes(Collections.singletonMap("test", stringSchema)).build();
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.hasBoundaryDefined("test", data)).isFalse();
    }

    @Test
    void shouldHaveBoundaryDefined() {
        StringSchema stringSchema = new StringSchema();
        FuzzingData data = FuzzingData.builder().requestPropertyTypes(Collections.singletonMap("test", stringSchema)).build();
        stringSchema.setMaximum(BigDecimal.TEN);
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.hasBoundaryDefined("test", data)).isTrue();
    }

    @Test
    void shouldSkipForDeleteAndGet() {
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.skipForHttpMethods()).containsOnly(HttpMethod.GET, HttpMethod.DELETE);
    }

    @Test
    void shouldReturnDataToSendToTheService() {
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.typeOfDataSentToTheService()).isEqualTo("exact maximum size values");
    }

    @Test
    void shouldHaveBoundaryValue() {
        StringSchema stringSchema = new StringSchema();
        stringSchema.setMaximum(BigDecimal.TEN);
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.getBoundaryValue(stringSchema)).isNotNull();
    }

    @Test
    void shouldReturn2XXForExpectedResultCodes() {
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed()).isEqualTo(ResponseCodeFamilyPredefined.TWOXX);
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed()).isEqualTo(ResponseCodeFamilyPredefined.TWOXX);
    }

    @Test
    void shouldGenerateNumberBoundaryValue() {
        IntegerSchema schema = new IntegerSchema();
        schema.setMaximum(BigDecimal.ONE);
        Object generated = maximumExactNumbersInNumericFieldsFuzzer.getBoundaryValue(schema);

        Assertions.assertThat(generated).isInstanceOf(Number.class);
    }

    @ParameterizedTest
    @CsvSource({",true", "mama,true"})
    void shouldTestBoundaryDefinedBasedOnFormat(String format, boolean expected) {
        StringSchema stringSchema = new StringSchema();
        FuzzingData data = FuzzingData.builder().requestPropertyTypes(Collections.singletonMap("test", stringSchema)).build();
        stringSchema.setMaximum(BigDecimal.TEN);
        stringSchema.setFormat(format);
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.hasBoundaryDefined("test", data)).isEqualTo(expected);
    }

    @Test
    void shouldReturnNumericReplaceStrategyFromFieldFuzzingStrategy() {
        IntegerSchema schema = new IntegerSchema();
        schema.setMaximum(BigDecimal.valueOf(1000));
        FuzzingData data = FuzzingData.builder()
                .path("/rules")
                .payload("{\"priority\":500}")
                .requestPropertyTypes(Map.of("priority", schema))
                .build();

        var strategies = maximumExactNumbersInNumericFieldsFuzzer.getFieldFuzzingStrategy(data, "priority");
        Assertions.assertThat(strategies).hasSize(1);
        Assertions.assertThat(strategies.getFirst().getData()).isEqualTo(BigDecimal.valueOf(1000));
    }

    @Test
    void shouldNormalizeScientificAndIntegralDecimalMaximumForIntegerSchema() {
        IntegerSchema scientificSchema = new IntegerSchema();
        scientificSchema.setMaximum(new BigDecimal("1E+3"));

        IntegerSchema trailingZeroSchema = new IntegerSchema();
        trailingZeroSchema.setMaximum(new BigDecimal("1000.0"));

        Object fromScientific = maximumExactNumbersInNumericFieldsFuzzer.getBoundaryValue(scientificSchema);
        Object fromTrailingZero = maximumExactNumbersInNumericFieldsFuzzer.getBoundaryValue(trailingZeroSchema);

        Assertions.assertThat(fromScientific).isEqualTo(new BigDecimal("1000")).hasToString("1000");
        Assertions.assertThat(fromTrailingZero).isEqualTo(new BigDecimal("1000")).hasToString("1000");
        Assertions.assertThat(com.endava.cats.util.CatsUtil.justReplaceField("{\"priority\":50}", "priority", fromScientific).json())
                .isEqualTo("{\"priority\":1000}");
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void shouldSendTheClosestAcceptedNumberForExclusiveLimits(boolean openApi31) {
        IntegerSchema schema = new IntegerSchema();
        if (openApi31) {
            schema.exclusiveMinimumValue(BigDecimal.ONE).exclusiveMaximumValue(BigDecimal.TEN);
        } else {
            schema.minimum(BigDecimal.ONE).maximum(BigDecimal.TEN).exclusiveMinimum(true).exclusiveMaximum(true);
        }
        FuzzingData data = FuzzingData.builder().requestPropertyTypes(Collections.singletonMap("test", schema)).build();

        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.hasBoundaryDefined("test", data)).isTrue();
        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.getBoundaryValue(schema)).hasToString("9");
    }

    @Test
    void shouldRespectMultipleOf() {
        IntegerSchema schema = new IntegerSchema();
        schema.minimum(BigDecimal.ONE).maximum(BigDecimal.valueOf(50)).multipleOf(BigDecimal.valueOf(7));

        Assertions.assertThat(maximumExactNumbersInNumericFieldsFuzzer.getBoundaryValue(schema)).hasToString("49");
    }
}
