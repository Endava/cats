package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.strategy.FuzzingStrategy;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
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

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class ControlCharsInStringFieldsFuzzerTest {

    private ServiceCaller serviceCaller;
    @InjectSpy
    private TestCaseListener testCaseListener;
    private ControlCharsInStringFieldsFuzzer fuzzer;
    private ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        Mockito.when(filesArguments.getRefData(Mockito.anyString())).thenReturn(Map.of());
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        processingArguments = new ProcessingArguments();
        fuzzer = new ControlCharsInStringFieldsFuzzer(serviceCaller, testCaseListener, filesArguments, processingArguments);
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
        Mockito.doReturn(true).when(testCaseListener).isFieldNotADiscriminator(Mockito.anyString());
        Mockito.doReturn(false).when(testCaseListener).isFieldNotADiscriminator("pet#type");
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

    @Test
    void shouldAllowContainer400ForNulByteInPathParamWhileKeepingStrictChecksForOtherCharsAndBody() {
        CatsResponse html400 = CatsResponse.builder().responseCode(400).body("<html>Bad Request</html>")
                .responseContentType("text/html;charset=utf-8").build();
        CatsResponse ok204 = CatsResponse.builder().responseCode(204).body("")
                .responseContentType("application/json").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            com.endava.cats.io.ServiceData sd = inv.getArgument(0);
            return sd.getPayload().contains("\\u0000") ? html400 : ok204;
        });

        FuzzingData pathData = FuzzingData.builder()
                .method(HttpMethod.DELETE)
                .path("/accounts/{accountId}/items/{itemId}")
                .headers(Set.of())
                .payload("{\"accountId\":\"acct-1001\",\"itemId\":\"item-9876543210\"}")
                .allFields(Set.of("accountId"))
                .allRequiredFields(List.of("accountId"))
                .reqSchema(new Schema<>().type("object"))
                .requestPropertyTypes(Map.of("accountId", new Schema<>().type("string")))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("204", "400"))
                .responseContentTypes(Map.of("400", List.of("application/json")))
                .build();

        fuzzer.fuzz(pathData);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(pathData), Mockito.eq(html400),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX_TWOXX), Mockito.eq(false), Mockito.eq(false));
        Mockito.verify(testCaseListener, Mockito.times(4)).reportResult(
                Mockito.any(), Mockito.eq(pathData), Mockito.eq(ok204),
                Mockito.eq(ResponseCodeFamilyPredefined.TWOXX), Mockito.eq(true), Mockito.eq(true));

        Mockito.reset(testCaseListener, serviceCaller);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(html400);
        FuzzingData bodyData = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/items")
                .headers(Set.of())
                .payload("{\"title\":\"abc\"}")
                .allFields(Set.of("title"))
                .allRequiredFields(List.of())
                .reqSchema(new Schema<>().type("object"))
                .requestPropertyTypes(Map.of("title", new Schema<>().type("string")))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("201", "400"))
                .responseContentTypes(Map.of("400", List.of("application/json")))
                .build();

        fuzzer.fuzz(bodyData);

        Mockito.verify(testCaseListener, Mockito.times(5)).reportResult(
                Mockito.any(), Mockito.eq(bodyData), Mockito.eq(html400),
                Mockito.eq(ResponseCodeFamilyPredefined.TWOXX), Mockito.eq(true), Mockito.eq(true));
    }

    @Test
    void shouldKeepStrictChecksWhenNulByteInPathReturns200OrUnderValidateFirstStrategy() {
        CatsResponse plain200 = CatsResponse.builder().responseCode(200).body("ok")
                .responseContentType("text/plain").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(plain200);

        FuzzingData pathData = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/accounts/{accountId}/items")
                .headers(Set.of())
                .payload("{\"accountId\":\"acct-1001\"}")
                .allFields(Set.of("accountId"))
                .allRequiredFields(List.of("accountId"))
                .reqSchema(new Schema<>().type("object"))
                .requestPropertyTypes(Map.of("accountId", new Schema<>().type("string")))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("200", "400"))
                .responseContentTypes(Map.of("200", List.of("application/json"), "400", List.of("application/json")))
                .build();

        fuzzer.fuzz(pathData);
        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(pathData), Mockito.eq(plain200),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX_TWOXX), Mockito.eq(true), Mockito.eq(true));

        Mockito.reset(testCaseListener);
        ReflectionTestUtils.setField(processingArguments, "sanitizationStrategy",
                ProcessingArguments.SanitizationStrategy.VALIDATE_AND_SANITIZE);
        CatsResponse html400 = CatsResponse.builder().responseCode(400).body("<html>Bad Request</html>")
                .responseContentType("text/html;charset=utf-8").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(html400);

        fuzzer.fuzz(pathData);
        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(pathData), Mockito.eq(html400),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX), Mockito.eq(false), Mockito.eq(false));
        Mockito.verify(testCaseListener, Mockito.times(4)).reportResult(
                Mockito.any(), Mockito.eq(pathData), Mockito.eq(html400),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX), Mockito.eq(true), Mockito.eq(true));
    }
}
