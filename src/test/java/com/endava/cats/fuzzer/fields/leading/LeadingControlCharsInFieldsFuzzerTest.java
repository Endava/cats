package com.endava.cats.fuzzer.fields.leading;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

@QuarkusTest
class LeadingControlCharsInFieldsFuzzerTest {

    private LeadingControlCharsInFieldsFuzzer fuzzer;
    private ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        ServiceCaller serviceCaller = Mockito.mock(ServiceCaller.class);
        TestCaseListener testCaseListener = Mockito.mock(TestCaseListener.class);
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        processingArguments = new ProcessingArguments();
        fuzzer = new LeadingControlCharsInFieldsFuzzer(serviceCaller, testCaseListener, filesArguments, processingArguments);
        Mockito.when(testCaseListener.isFieldNotADiscriminator(Mockito.anyString())).thenReturn(true);
        Mockito.when(testCaseListener.isFieldNotADiscriminator("pet#type")).thenReturn(false);
    }

    @ParameterizedTest
    @CsvSource({
            "TRIM_AND_VALIDATE, TWOXX",
            "VALIDATE_AND_TRIM, FOURXX"
    })
    void shouldReturnExpectedHttpCodesBasedOnStrategy(ProcessingArguments.TrimmingStrategy strategy,
                                                      ResponseCodeFamilyPredefined expected) {
        ReflectionTestUtils.setField(processingArguments, "edgeSpacesStrategy", strategy);

        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed()).isEqualTo(expected);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed()).isEqualTo(expected);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern()).isEqualTo(expected);
    }

    @Test
    void shouldReturnPrefixStrategyAndRespectDiscriminator() {
        FuzzingStrategy strategy = fuzzer.getFieldFuzzingStrategy(null, null).getFirst();
        Assertions.assertThat(strategy.name()).isEqualTo(FuzzingStrategy.prefix().name());
        Assertions.assertThat(strategy.getData()).isEqualTo("\r\n");
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(null, "pet#type")).isFalse();
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(null, "pet#number")).isTrue();
        Assertions.assertThat(fuzzer.description()).isNotBlank();
        Assertions.assertThat(fuzzer.typeOfDataSentToTheService()).isNotBlank();
    }
}
