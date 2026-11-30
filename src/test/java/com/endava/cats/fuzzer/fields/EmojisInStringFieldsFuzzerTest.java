package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import io.quarkus.test.junit.QuarkusTest;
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
class EmojisInStringFieldsFuzzerTest {

    private EmojisInStringFieldsFuzzer fuzzer;
    private ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        ServiceCaller serviceCaller = Mockito.mock(ServiceCaller.class);
        TestCaseListener testCaseListener = Mockito.mock(TestCaseListener.class);
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        processingArguments = new ProcessingArguments();
        fuzzer = new EmojisInStringFieldsFuzzer(serviceCaller, testCaseListener, filesArguments, processingArguments);
        Mockito.when(testCaseListener.isFieldNotADiscriminator(Mockito.anyString())).thenReturn(true);
    }

    @ParameterizedTest
    @CsvSource({
            "SANITIZE_AND_VALIDATE, TWOXX, false",
            "VALIDATE_AND_SANITIZE, FOURXX, true"
    })
    void shouldAdaptExpectationsAndMaintainSizeToStrategy(ProcessingArguments.SanitizationStrategy strategy,
                                                          ResponseCodeFamilyPredefined expected,
                                                          boolean expectedMaintainSize) {
        ReflectionTestUtils.setField(processingArguments, "sanitizationStrategy", strategy);

        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed()).isEqualTo(expected);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed()).isEqualTo(expected);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern()).isEqualTo(expected);
        Assertions.assertThat(fuzzer.shouldMaintainSize()).isEqualTo(expectedMaintainSize);
    }

    @Test
    void shouldProduceEmojiStrategies() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        StringSchema schema = new StringSchema();
        schema.setMinLength(2);
        schema.setMaxLength(10);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("field", schema));

        FuzzingStrategy strategy = fuzzer.getFieldFuzzingStrategy(data, "field").getFirst();
        Assertions.assertThat(strategy.name()).isEqualTo(FuzzingStrategy.replace().name());
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(data, "field")).isTrue();
        Assertions.assertThat(fuzzer.description()).isNotBlank();
        Assertions.assertThat(fuzzer.typeOfDataSentToTheService()).isNotBlank();
    }
}
