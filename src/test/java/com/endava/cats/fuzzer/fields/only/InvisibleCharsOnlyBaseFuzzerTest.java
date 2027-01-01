package com.endava.cats.fuzzer.fields.only;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

@QuarkusTest
class InvisibleCharsOnlyBaseFuzzerTest {

    private static InvisibleCharsOnlyBaseFuzzer create(FilterArguments fa) {
        return new InvisibleCharsOnlyBaseFuzzer(
                Mockito.mock(ServiceCaller.class),
                Mockito.mock(TestCaseListener.class),
                Mockito.mock(FilesArguments.class),
                fa) {
            @Override
            List<String> getInvisibleChars() {
                return List.of(" ", "\u200B");
            }

            @Override
            protected String typeOfDataSentToTheService() {
                return "invisible chars";
            }
        };
    }

    @Test
    void shouldAdaptOptionalExpectationsToEdgeSpacesStrategyAndExposeMetadata() {
        InvisibleCharsOnlyBaseFuzzer nullFilter = create(null);
        Assertions.assertThat(nullFilter.isTrimFirst()).isTrue();
        Assertions.assertThat(nullFilter.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed())
                .isEqualTo(ResponseCodeFamilyPredefined.TWOXX);
        Assertions.assertThat(nullFilter.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern())
                .isEqualTo(ResponseCodeFamilyPredefined.FOURXX);
        Assertions.assertThat(nullFilter.description()).isEqualTo("iterate through each field and send invisible chars");

        FilterArguments noProcessingArgs = Mockito.mock(FilterArguments.class);
        Mockito.when(noProcessingArgs.getProcessingArguments()).thenReturn(null);
        Mockito.when(noProcessingArgs.getSkipFields()).thenReturn(List.of("secret"));
        InvisibleCharsOnlyBaseFuzzer nullPaFuzzer = create(noProcessingArgs);
        Assertions.assertThat(nullPaFuzzer.isTrimFirst()).isTrue();
        Assertions.assertThat(nullPaFuzzer.skipForFields()).containsExactly("secret");

        ProcessingArguments validateFirst = Mockito.mock(ProcessingArguments.class);
        Mockito.when(validateFirst.getEdgeSpacesStrategy()).thenReturn(ProcessingArguments.TrimmingStrategy.VALIDATE_AND_TRIM);
        FilterArguments validateFilter = Mockito.mock(FilterArguments.class);
        Mockito.when(validateFilter.getProcessingArguments()).thenReturn(validateFirst);
        InvisibleCharsOnlyBaseFuzzer validateFuzzer = create(validateFilter);
        Assertions.assertThat(validateFuzzer.isTrimFirst()).isFalse();
        Assertions.assertThat(validateFuzzer.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed())
                .isEqualTo(ResponseCodeFamilyPredefined.FOURXX);

        FuzzingData data = FuzzingData.builder()
                .requestPropertyTypes(Map.of("name", new Schema<>().type("string")))
                .build();
        Assertions.assertThat(validateFuzzer.getFieldFuzzingStrategy(data, "name"))
                .extracting(strategy -> strategy.getData())
                .containsExactly(" ", "\u200B");
    }
}
