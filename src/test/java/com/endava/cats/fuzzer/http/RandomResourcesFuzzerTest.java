package com.endava.cats.fuzzer.http;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.generator.simple.NumberGenerator;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.argThat;

@QuarkusTest
class RandomResourcesFuzzerTest {

    private ServiceCaller serviceCaller;
    private FilesArguments filesArguments;
    @InjectSpy
    private TestCaseListener testCaseListener;

    private RandomResourcesFuzzer randomResourcesFuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        filesArguments = Mockito.mock(FilesArguments.class);
        SimpleExecutor simpleExecutor = new SimpleExecutor(testCaseListener, serviceCaller);
        randomResourcesFuzzer = new RandomResourcesFuzzer(simpleExecutor, filesArguments, testCaseListener);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
    }

    @Test
    void shouldNotRunForPathsWithNoVariables() {
        randomResourcesFuzzer.fuzz(FuzzingData.builder().path("/test").build());

        Mockito.verifyNoInteractions(testCaseListener);
    }

    @ParameterizedTest
    @CsvSource({"GET,10", "POST,20"})
    void shouldNotReplaceUrlParams(HttpMethod method, int times) {
        FuzzingData data = FuzzingData.builder().method(method).path("/test/{id}/another/{urlParam}").
                reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).responseCodes(Set.of("400")).build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"id\":\"d46df8b7-7d69-4bb4-b63b-88c3ebe0e1b8\"}");
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(404).build();

        Mockito.when(filesArguments.getUrlParam("urlParam")).thenReturn("urlParamValue");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);
        Mockito.doNothing().when(testCaseListener).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
        randomResourcesFuzzer.fuzz(data);
        Mockito.verify(serviceCaller, Mockito.times(times)).call(argThat(serviceData -> !serviceData.getPayload().contains("urlParamValue")));
        Mockito.verify(testCaseListener, Mockito.times(times)).reportResult(Mockito.any(), Mockito.eq(data), Mockito.eq(catsResponse), Mockito.eq(ResponseCodeFamilyPredefined.FOURXX_NF_AND_VALIDATION), Mockito.anyBoolean(), Mockito.eq(true));
    }

    @ParameterizedTest
    @CsvSource({"{\"id\":12345}", "{\"id\":\"d46df8b7-7d69-4bb4-b63b-88c3ebe0e1b8\"}", "{\"id\":\"someString\"}"})
    void shouldRunForPathsWithVariables(String payload) {
        FuzzingData data = FuzzingData.builder().method(HttpMethod.GET).path("/test/{id}").
                reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).responseCodes(Set.of("400")).build();
        ReflectionTestUtils.setField(data, "processedPayload", payload);
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(404).build();

        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);
        Mockito.doNothing().when(testCaseListener).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.any(), Mockito.anyBoolean());

        randomResourcesFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(10)).reportResult(Mockito.any(), Mockito.eq(data), Mockito.eq(catsResponse), Mockito.eq(ResponseCodeFamilyPredefined.FOURXX_NF_AND_VALIDATION), Mockito.anyBoolean(), Mockito.eq(true));
    }

    @Test
    void shouldSendTheRandomValuesInTheOrderInWhichTheyWereGenerated() {
        CatsRandom.initRandom(42);
        List<String> expected = IntStream.range(0, 10)
                .mapToObj(_ -> "{\"id\":%s}".formatted(NumberGenerator.generateRandomLong(2345, 22345))).toList();
        FuzzingData data = FuzzingData.builder().method(HttpMethod.GET).path("/test/{id}").
                reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).responseCodes(Set.of("400")).build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"id\":12345}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(404).build());
        Mockito.doNothing().when(testCaseListener).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.any(), Mockito.anyBoolean());

        CatsRandom.initRandom(42);
        randomResourcesFuzzer.fuzz(data);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.times(10)).call(captor.capture());
        Assertions.assertThat(captor.getAllValues()).extracting(ServiceData::getPayload).containsExactlyElementsOf(expected);
    }

    @ParameterizedTest
    @CsvSource({"DELETE", "GET"})
    void shouldSendRandomValuesForOperationsWithoutBodyMethodsWhichDeclareABody(HttpMethod method) {
        FuzzingData data = FuzzingData.builder().method(method).path("/test/{id}").hasRequestBody(true).pathParamsPayload("{\"id\":12345}").
                reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).responseCodes(Set.of("400")).build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"reason\":\"test\"}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(404).build());
        Mockito.doNothing().when(testCaseListener).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.any(), Mockito.anyBoolean());

        randomResourcesFuzzer.fuzz(data);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.times(10)).call(captor.capture());
        Assertions.assertThat(captor.getAllValues()).allSatisfy(call -> {
            Assertions.assertThat(call.getRelativePath()).startsWith("/test/").doesNotContain("{", "12345");
            Assertions.assertThat(call.getPayload()).isEqualTo("{\"reason\":\"test\"}");
            Assertions.assertThat(call.hasRequestBody()).isTrue();
        });
        Mockito.verify(testCaseListener, Mockito.never()).recordError(Mockito.any());
    }

    @ParameterizedTest
    @CsvSource({"POST", "DELETE"})
    void shouldOnlyReplaceTheVariablesOfThePath(HttpMethod method) {
        FuzzingData data = FuzzingData.builder().method(method).path("/users/{user}/roles/{role}?key={key}").hasRequestBody(true).
                reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).responseCodes(Set.of("400")).build();
        ReflectionTestUtils.setField(data, "processedPayload", "{}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(404).build());
        Mockito.doNothing().when(testCaseListener).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.any(), Mockito.anyBoolean());

        randomResourcesFuzzer.fuzz(data);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.times(20)).call(captor.capture());
        Assertions.assertThat(captor.getAllValues()).extracting(ServiceData::getRelativePath)
                .allSatisfy(path -> Assertions.assertThat(path).matches("/users/[\\w-]*/roles/[\\w-]*\\?key=\\{key}"));
    }

    @ParameterizedTest
    @CsvSource({"first", "second"})
    void shouldKeepTheRandomValuesOfTheOtherVariablesWhenOneIsAnUrlParam(String urlParam) {
        String other = "first".equals(urlParam) ? "second" : "first";
        FuzzingData data = FuzzingData.builder().method(HttpMethod.GET).path("/test/{first}/another/{second}").
                reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).responseCodes(Set.of("400")).build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"%s\":\"d46df8b7-7d69-4bb4-b63b-88c3ebe0e1b8\"}".formatted(other));
        Mockito.when(filesArguments.getUrlParam(Mockito.anyString())).thenReturn("");
        Mockito.when(filesArguments.getUrlParam(urlParam)).thenReturn("urlParamValue");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(404).build());
        Mockito.doNothing().when(testCaseListener).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.any(), Mockito.anyBoolean());

        randomResourcesFuzzer.fuzz(data);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.times(10)).call(captor.capture());
        Assertions.assertThat(captor.getAllValues()).extracting(ServiceData::getPayload)
                .allSatisfy(payload -> Assertions.assertThat(payload).contains("first", "second").doesNotContain("urlParamValue", "d46df8b7"));
    }

    @Test
    void shouldRecordErrorWhenPathParamNotDeclared() {
        FuzzingData data = FuzzingData.builder().method(HttpMethod.GET).path("/test/{id}").
                reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        ReflectionTestUtils.setField(data, "processedPayload", "{}");
        testCaseListener.createAndExecuteTest(Mockito.mock(PrettyLogger.class), randomResourcesFuzzer, () -> randomResourcesFuzzer.fuzz(data), data);

        Mockito.verify(testCaseListener, Mockito.times(10)).recordError("OpenAPI spec is missing definition for id");
    }

    @Test
    void shouldHaveToString() {
        Assertions.assertThat(randomResourcesFuzzer).hasToString(randomResourcesFuzzer.getClass().getSimpleName());
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(randomResourcesFuzzer.description()).isNotBlank();
    }

    @Test
    void shouldSkipForNonHttpBodyMethods() {
        Assertions.assertThat(randomResourcesFuzzer.skipForHttpMethods())
                .containsOnly(HttpMethod.HEAD, HttpMethod.TRACE);
    }

}
