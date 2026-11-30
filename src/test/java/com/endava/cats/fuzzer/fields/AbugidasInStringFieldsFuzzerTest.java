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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@QuarkusTest
class AbugidasInStringFieldsFuzzerTest {

    private AbugidasInStringFieldsFuzzer fuzzer;
    private FilesArguments filesArguments;
    private ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        ServiceCaller serviceCaller = Mockito.mock(ServiceCaller.class);
        TestCaseListener testCaseListener = Mockito.mock(TestCaseListener.class);
        filesArguments = Mockito.mock(FilesArguments.class);
        processingArguments = new ProcessingArguments();
        fuzzer = new AbugidasInStringFieldsFuzzer(serviceCaller, testCaseListener, filesArguments, processingArguments);
        Mockito.when(testCaseListener.isFieldNotADiscriminator(Mockito.anyString())).thenReturn(true);
        Mockito.when(testCaseListener.isFieldNotADiscriminator("pet#type")).thenReturn(false);
    }

    @ParameterizedTest
    @CsvSource({
            "SANITIZE_AND_VALIDATE, TWOXX, TWOXX, FOURXX_TWOXX",
            "VALIDATE_AND_SANITIZE, FOURXX, FOURXX, FOURXX_TWOXX"
    })
    void shouldReturnExpectedHttpCodesBasedOnStrategy(ProcessingArguments.SanitizationStrategy strategy,
                                                      ResponseCodeFamilyPredefined expectedRequired,
                                                      ResponseCodeFamilyPredefined expectedOptional,
                                                      ResponseCodeFamilyPredefined expectedPattern) {
        ReflectionTestUtils.setField(processingArguments, "sanitizationStrategy", strategy);

        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed()).isEqualTo(expectedRequired);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed()).isEqualTo(expectedOptional);
        Assertions.assertThat(fuzzer.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern()).isEqualTo(expectedPattern);
    }

    @Test
    void shouldGetReplaceFuzzingStrategy() {
        FuzzingData data = mockFuzzingData();
        FuzzingStrategy fuzzingStrategy = fuzzer.getFieldFuzzingStrategy(data, "field").getFirst();
        Assertions.assertThat(fuzzingStrategy.name()).isEqualTo(FuzzingStrategy.replace().name());
        Assertions.assertThat(fuzzingStrategy.getData().toString()).contains("జ్ఞ\u200Cా");
        Assertions.assertThat(fuzzer.description()).isNotBlank();
        Assertions.assertThat(fuzzer.typeOfDataSentToTheService()).isNotBlank();
    }

    @Test
    void shouldRespectDiscriminatorRefDataEnumAndNonStringSchemas() {
        FuzzingData data = mockFuzzingData();
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(data, "pet#type")).isFalse();
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(data, "pet#number")).isTrue();
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(data, "pet#age")).isFalse();
        Mockito.when(filesArguments.getRefData("/test")).thenReturn(Map.of("field", "test"));
        Assertions.assertThat(fuzzer.isFuzzerWillingToFuzz(data, "field")).isFalse();
        Assertions.assertThat(fuzzer.getFieldFuzzingStrategy(data, "pet#size").getFirst().isSkip()).isTrue();
    }

    private FuzzingData mockFuzzingData() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Map<String, Schema> reqTypes = new HashMap<>();
        StringSchema petAge = new StringSchema();
        petAge.setEnum(List.of("1", "2"));
        reqTypes.put("field", new StringSchema());
        reqTypes.put("pet#number", new StringSchema());
        reqTypes.put("pet#age", petAge);
        reqTypes.put("pet#size", new IntegerSchema());
        Mockito.when(data.getPath()).thenReturn("/test");
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(reqTypes);
        return data;
    }
}
