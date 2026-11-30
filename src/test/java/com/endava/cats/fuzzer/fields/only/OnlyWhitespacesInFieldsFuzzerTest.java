package com.endava.cats.fuzzer.fields.only;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.StringSchema;
import org.apache.commons.lang3.StringUtils;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

@QuarkusTest
class OnlyWhitespacesInFieldsFuzzerTest {

    private OnlyWhitespacesInFieldsFuzzer fuzzer;
    private ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        ServiceCaller serviceCaller = Mockito.mock(ServiceCaller.class);
        TestCaseListener testCaseListener = Mockito.mock(TestCaseListener.class);
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        FilterArguments filterArguments = Mockito.mock(FilterArguments.class);
        processingArguments = new ProcessingArguments();
        Mockito.when(filterArguments.getProcessingArguments()).thenReturn(processingArguments);
        fuzzer = new OnlyWhitespacesInFieldsFuzzer(serviceCaller, testCaseListener, filesArguments, filterArguments);
    }

    @ParameterizedTest
    @CsvSource({
            "TRIM_AND_VALIDATE, FOURXX, TWOXX, FOURXX",
            "VALIDATE_AND_TRIM, FOURXX, FOURXX, FOURXX"
    })
    void shouldReturnExpectedHttpCodesBasedOnStrategy(ProcessingArguments.TrimmingStrategy strategy,
                                                      ResponseCodeFamilyPredefined expectedRequired,
                                                      ResponseCodeFamilyPredefined expectedOptional,
                                                      ResponseCodeFamilyPredefined expectedPattern) {
        ReflectionTestUtils.setField(processingArguments, "edgeSpacesStrategy", strategy);

        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed()).isEqualTo(expectedRequired);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed()).isEqualTo(expectedOptional);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern()).isEqualTo(expectedPattern);
    }

    @Test
    void shouldReturnProperLengthBasedOnMinLength() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        StringSchema withMin = new StringSchema();
        withMin.setMinLength(5);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("plain", new StringSchema(), "bounded", withMin));

        FuzzingStrategy plain = fuzzer.getFieldFuzzingStrategy(data, "plain").getFirst();
        FuzzingStrategy bounded = fuzzer.getFieldFuzzingStrategy(data, "bounded").getFirst();
        FuzzingStrategy missing = fuzzer.getFieldFuzzingStrategy(data, "unknown").getFirst();

        Assertions.assertThat(plain.name()).isEqualTo(FuzzingStrategy.replace().name());
        Assertions.assertThat(plain.getData()).isEqualTo(" ");
        Assertions.assertThat(bounded.getData()).isEqualTo(StringUtils.repeat(" ", 6));
        Assertions.assertThat(missing.getData()).isEqualTo(" ");
        Assertions.assertThat(fuzzer.getInvisibleChars()).contains(" ");
        Assertions.assertThat(fuzzer.skipForHttpMethods()).isEmpty();
        Assertions.assertThat(fuzzer.description()).isNotBlank();
        Assertions.assertThat(fuzzer.typeOfDataSentToTheService()).isNotBlank();
    }
}
