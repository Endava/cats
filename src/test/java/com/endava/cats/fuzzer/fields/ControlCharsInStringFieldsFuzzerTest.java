package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

@QuarkusTest
class ControlCharsInStringFieldsFuzzerTest {

    private ControlCharsInStringFieldsFuzzer fuzzer;
    private ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        ServiceCaller serviceCaller = Mockito.mock(ServiceCaller.class);
        TestCaseListener testCaseListener = Mockito.mock(TestCaseListener.class);
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        processingArguments = new ProcessingArguments();
        fuzzer = new ControlCharsInStringFieldsFuzzer(serviceCaller, testCaseListener, filesArguments, processingArguments);
        Mockito.when(testCaseListener.isFieldNotADiscriminator(Mockito.anyString())).thenReturn(true);
        Mockito.when(testCaseListener.isFieldNotADiscriminator("pet#type")).thenReturn(false);
    }

    @ParameterizedTest
    @CsvSource({
            "SANITIZE_AND_VALIDATE, TWOXX",
            "VALIDATE_AND_SANITIZE, FOURXX"
    })
    void shouldReturnExpectedHttpCodesBasedOnStrategy(ProcessingArguments.SanitizationStrategy strategy,
                                                      ResponseCodeFamilyPredefined expected) {
        ReflectionTestUtils.setField(processingArguments, "sanitizationStrategy", strategy);

        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed()).isEqualTo(expected);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed()).isEqualTo(expected);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern()).isEqualTo(expected);
    }

    @Test
    void shouldReturnInsertStrategyAndOnlyFuzzStringFields() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Map<String, Schema> schemas = Map.of("name", new StringSchema(), "count", new IntegerSchema(), "pet#type", new StringSchema());
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(schemas);

        FuzzingStrategy strategy = fuzzer.getFieldFuzzingStrategy(data, "name").getFirst();
        Assertions.assertThat(strategy.name()).isEqualTo(FuzzingStrategy.insert().name());
        Assertions.assertThat(fuzzer.shouldCheckForFuzzedValueMatchingPattern()).isFalse();
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(data, "name")).isTrue();
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(data, "count")).isFalse();
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(data, "pet#type")).isFalse();
        Assertions.assertThat(fuzzer.description()).isNotBlank();
        Assertions.assertThat(fuzzer.typeOfDataSentToTheService()).isNotBlank();
    }
}
