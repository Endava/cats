package com.endava.cats.fuzzer.http;

import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

@QuarkusTest
class InsertRandomValuesInBodyFuzzerTest {
    private static final ObjectMapper STRICT_JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private ServiceCaller serviceCaller;
    @InjectSpy
    private TestCaseListener testCaseListener;
    private InsertRandomValuesInBodyFuzzer insertRandomValuesInBodyFuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        SimpleExecutor simpleExecutor = new SimpleExecutor(testCaseListener, serviceCaller);
        insertRandomValuesInBodyFuzzer = new InsertRandomValuesInBodyFuzzer(simpleExecutor);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "{}", "{ }", "[]", "[ ]", "\"primitive\"", "123", "true"})
    void shouldNotRunForEmptyOrNonContainerPayload(String payload) {
        FuzzingData data = buildJsonData(payload);

        insertRandomValuesInBodyFuzzer.fuzz(data);

        Mockito.verifyNoInteractions(testCaseListener);
    }

    @Test
    void givenAHttpMethodWithObjectPayload_whenApplyingInsertRandomValuesFuzzer_thenDistinctInvalidJsonPayloadsAreSent() {
        FuzzingData data = buildJsonData("  {\"id\": 1}  ");
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(400).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);
        Mockito.doNothing().when(testCaseListener).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.any(), Mockito.anyBoolean());

        insertRandomValuesInBodyFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(10))
                .reportResult(Mockito.any(), Mockito.eq(data), Mockito.eq(catsResponse), Mockito.eq(ResponseCodeFamilyPredefined.FOURXX), Mockito.anyBoolean(), Mockito.eq(true));

        List<ServiceData> sentCalls = captureServiceCalls(10);
        List<String> payloads = sentCalls.stream().map(ServiceData::getPayload).toList();
        Assertions.assertThat(payloads).contains(
                "{0:0,\"id\": 1}",
                "{\"backslash\": \"\\\",\"id\": 1}",
                "{\"id\": 1,}",
                "{,\"id\": 1}",
                "{{\"nested\": \"broken\"},\"id\": 1}");
        Assertions.assertThat(payloads.stream().filter(p -> p.startsWith("{{")).count()).isEqualTo(1);
        assertAllStrictlyInvalidAndMarkedNotValidJson(sentCalls);
    }

    @Test
    void givenAHttpMethodWithArrayPayload_whenApplyingInsertRandomValuesFuzzer_thenDistinctInvalidJsonPayloadsAreSent() {
        FuzzingData data = buildJsonData("[{\"id\": 1}]");
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(400).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);
        Mockito.doNothing().when(testCaseListener).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.any(), Mockito.anyBoolean());

        insertRandomValuesInBodyFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(9))
                .reportResult(Mockito.any(), Mockito.eq(data), Mockito.eq(catsResponse), Mockito.eq(ResponseCodeFamilyPredefined.FOURXX), Mockito.anyBoolean(), Mockito.eq(true));

        List<ServiceData> sentCalls = captureServiceCalls(9);
        List<String> payloads = sentCalls.stream().map(ServiceData::getPayload).toList();
        Assertions.assertThat(payloads).contains(
                "[{0},{\"id\": 1}]",
                "[{\"backslash\": \"\\\"},{\"id\": 1}]",
                "[{\"id\": 1},]",
                "[,{\"id\": 1}]");
        assertAllStrictlyInvalidAndMarkedNotValidJson(sentCalls);
    }

    @Test
    void shouldHaveToString() {
        Assertions.assertThat(insertRandomValuesInBodyFuzzer).hasToString(insertRandomValuesInBodyFuzzer.getClass().getSimpleName());
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(insertRandomValuesInBodyFuzzer.description()).isNotBlank();
    }

    @Test
    void shouldSkipForNonHttpBodyMethods() {
        Assertions.assertThat(insertRandomValuesInBodyFuzzer.skipForHttpMethods()).contains(HttpMethod.GET, HttpMethod.DELETE);
    }

    private FuzzingData buildJsonData(String payload) {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .reqSchema(new StringSchema())
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("400"))
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", payload);
        return data;
    }

    private List<ServiceData> captureServiceCalls(int expectedCount) {
        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.times(expectedCount)).call(captor.capture());
        return captor.getAllValues();
    }

    private static void assertAllStrictlyInvalidAndMarkedNotValidJson(List<ServiceData> sentCalls) {
        Assertions.assertThat(sentCalls).isNotEmpty().allSatisfy(sent -> {
            Assertions.assertThat(sent.isValidJson()).isFalse();
            Assertions.assertThat(sent.isReplaceRefData()).isFalse();
            Assertions.assertThatThrownBy(() -> STRICT_JSON.readTree(sent.getPayload()))
                    .isInstanceOf(JsonProcessingException.class);
        });
    }
}
