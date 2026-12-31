package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.StringSchema;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.AdditionalMatchers;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

@QuarkusTest
class HttpMethodsFuzzerTest {
    @Inject
    HttpMethodFuzzerUtil httpMethodFuzzerUtil;
    @Inject
    ProcessingArguments processingArguments;
    private ServiceCaller serviceCaller;
    @InjectSpy
    private TestCaseListener testCaseListener;
    private HttpMethodsFuzzer httpMethodsFuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        httpMethodsFuzzer = new HttpMethodsFuzzer(httpMethodFuzzerUtil);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        SimpleExecutor simpleExecutor = new SimpleExecutor(testCaseListener, serviceCaller);
        ReflectionTestUtils.setField(httpMethodFuzzerUtil, "simpleExecutor", simpleExecutor);
    }

    @Test
    void givenAGetOperationImplemented_whenCallingTheHttpMethodsFuzzer_thenResultsAreCorrectlyReported() {
        PathItem item = new PathItem();
        item.setGet(new Operation());
        item.setPost(new Operation());
        item.setTrace(new Operation());
        item.setPatch(new Operation());
        item.setDelete(new Operation());
        item.setHead(new Operation());
        item.setPut(new Operation());
        FuzzingData data = FuzzingData.builder().pathItem(item).build();
        httpMethodsFuzzer.fuzz(data);
        Mockito.verifyNoInteractions(testCaseListener);
    }

    @Test
    void givenAnOperation_whenCallingTheHttpMethodsFuzzer_thenResultsAreCorrectlyReported() {
        FuzzingData data = FuzzingData.builder().pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(405).httpMethod("POST").headers(List.of(new KeyValuePair<>("Allow", "GET, PUT, DELETE"))).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultInfo(Mockito.any(), Mockito.any(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"POST", 405}));
    }

    @Test
    void givenAnOperation_whenCallingTheHttpMethodsFuzzerAndTheServiceResponsesWithA2xx_thenResultsAreCorrectlyReported() {
        FuzzingData data = FuzzingData.builder().pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(200).httpMethod("POST").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultError(Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"POST", 405, 200}));
    }

    @Test
    void shouldStillReportWarnWhenRestMethodReturns501() {
        FuzzingData data = FuzzingData.builder().pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(501).httpMethod("PUT").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultWarn(Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"PUT", 405, 501}));
    }

    @Test
    void shouldHaveToString() {
        Assertions.assertThat(httpMethodsFuzzer).hasToString(httpMethodsFuzzer.getClass().getSimpleName());
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(httpMethodsFuzzer.description()).isNotBlank();
    }

    @Test
    void shouldNotSkipForAnyHttpMethod() {
        Assertions.assertThat(httpMethodsFuzzer.skipForHttpMethods()).isEmpty();
    }

    @Test
    void shouldNotFuzzSamePathTwice() {
        FuzzingData data = FuzzingData.builder().path("/pet").pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(200).httpMethod("POST").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultError(Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"POST", 405, 200}));
        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultError(Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"POST", 405, 200}));
    }

    @Test
    void givenAnOperation_whenCallingTheHttpMethodsFuzzerAndTheServiceResponsesWithNon2xxNon405_thenWarningIsReported() {
        FuzzingData data = FuzzingData.builder().pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(500).httpMethod("POST").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultWarn(Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"POST", 405, 500}));
    }

    @Test
    void givenAnOperation_whenCallingTheHttpMethodsFuzzerAndTheServiceResponsesWith405AndAllowHeaderContainsMethod_thenWarningIsReported() {
        ReflectionTestUtils.setField(processingArguments, "checkAllowHeader", true);
        FuzzingData data = FuzzingData.builder().pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(405).httpMethod("POST").headers(List.of(new KeyValuePair<>("Allow", "GET, POST, PUT"))).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultWarn(Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"POST", 405, "POST"}));
    }

    @Test
    void givenCheckAllowHeaderIsFalse_whenCallingTheHttpMethodsFuzzerAndTheServiceResponsesWith405ButMissingAllowHeader_thenInfoIsReported() {
        ReflectionTestUtils.setField(processingArguments, "checkAllowHeader", false);
        FuzzingData data = FuzzingData.builder().pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(405).httpMethod("POST").headers(List.of()).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultInfo(Mockito.any(), Mockito.any(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"POST", 405}));
    }

    @Test
    void givenCheckAllowHeaderIsFalse_whenCallingTheHttpMethodsFuzzerAndTheServiceResponsesWith405AndAllowHeaderContainsMethod_thenInfoIsReported() {
        ReflectionTestUtils.setField(processingArguments, "checkAllowHeader", false);
        FuzzingData data = FuzzingData.builder().pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(405).httpMethod("POST").headers(List.of(new KeyValuePair<>("Allow", "GET, POST, PUT"))).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultInfo(Mockito.any(), Mockito.any(), Mockito.anyString(), AdditionalMatchers.aryEq(new Object[]{"POST", 405}));
    }

    @Test
    void givenCheckAllowHeaderIsTrue_whenCallingTheHttpMethodsFuzzerAndTheServiceResponsesWith405ButMissingAllowHeader_thenWarningIsReported() {
        ReflectionTestUtils.setField(processingArguments, "checkAllowHeader", true);
        FuzzingData data = FuzzingData.builder().pathItem(new PathItem()).reqSchema(new StringSchema()).requestContentTypes(List.of("application/json")).build();
        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(405).httpMethod("POST").headers(List.of()).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        httpMethodsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(7)).reportResultWarn(Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.any(), AdditionalMatchers.aryEq(new Object[]{"POST", 405}));
    }

    @ParameterizedTest
    @CsvSource({
            "GET,422,INFO",
            "PATCH,422,INFO",
            "DELETE,404,INFO",
            "HEAD,422,INFO",
            "GET,405,INFO",
            "PUT,422,WARN",
            "TRACE,422,WARN",
            "GET,200,ERROR",
            "GET,500,WARN"
    })
    void shouldHandleSiblingPathTemplateShadowing(String methodName, int statusCode, String expectedVerdict) {
        ReflectionTestUtils.setField(processingArguments, "checkAllowHeader", false);
        PathItem batchItem = new PathItem().post(new Operation());
        PathItem singleItem = new PathItem().get(new Operation()).patch(new Operation()).delete(new Operation());
        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/accounts/{accountId}/items/batch", batchItem)
                .addPathItem("/accounts/{accountId}/items/{itemId}", singleItem));
        FuzzingData data = FuzzingData.builder()
                .path("/accounts/{accountId}/items/batch")
                .pathItem(batchItem)
                .openApi(openAPI)
                .reqSchema(new StringSchema())
                .requestContentTypes(List.of("application/json"))
                .build();
        CatsResponse response = CatsResponse.builder().body("{}").responseCode(statusCode).httpMethod(methodName).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(response);

        httpMethodFuzzerUtil.process(httpMethodsFuzzer, data, com.endava.cats.http.HttpMethod.valueOf(methodName));

        switch (expectedVerdict) {
            case "INFO" -> Mockito.verify(testCaseListener).reportResultInfo(
                    Mockito.any(), Mockito.eq(data), Mockito.anyString(), Mockito.any(Object[].class));
            case "WARN" -> Mockito.verify(testCaseListener).reportResultWarn(
                    Mockito.any(), Mockito.eq(data), Mockito.anyString(), Mockito.anyString(), Mockito.any(Object[].class));
            case "ERROR" -> Mockito.verify(testCaseListener).reportResultError(
                    Mockito.any(), Mockito.eq(data), Mockito.anyString(), Mockito.anyString(), Mockito.any(Object[].class));
            default -> Assertions.fail("Unexpected verdict: " + expectedVerdict);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "/users/{id},/users/me,GET,false",
            "/items/batch,/items/{itemId}/status,GET,false",
            "/items/batch,/other/{itemId},GET,false",
            "/files/latest.json,/files/{name}.json,GET,true",
            "/files/latest.xml,/files/{name}.json,GET,false",
            "/files/.json,/files/{name}.json,GET,false",
            "/items/a-b,/items/{first}-{second},GET,true",
            "/items/ab,/items/{first}-{second},GET,false"
    })
    void shouldDetectSiblingPathTemplateShadowingAccurately(String currentPath, String siblingPath, String methodName, boolean expected) {
        PathItem currentItem = new PathItem().post(new Operation());
        PathItem siblingItem = new PathItem().get(new Operation());
        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem(currentPath, currentItem)
                .addPathItem(siblingPath, siblingItem));
        FuzzingData data = FuzzingData.builder().path(currentPath).pathItem(currentItem).openApi(openAPI).build();

        Assertions.assertThat(httpMethodFuzzerUtil.isMethodHandledBySiblingPathTemplate(
                data, com.endava.cats.http.HttpMethod.valueOf(methodName))).isEqualTo(expected);
    }

    @Test
    void shouldCheckAllHttpMethodsQueryFragmentsAndValidAllowHeader() {
        ReflectionTestUtils.setField(processingArguments, "checkAllowHeader", true);
        PathItem currentItem = new PathItem().get(new Operation());
        PathItem allMethodsSibling = new PathItem()
                .post(new Operation())
                .put(new Operation())
                .patch(new Operation())
                .delete(new Operation())
                .trace(new Operation())
                .head(new Operation())
                .options(new Operation());
        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/items/special?foo=1#top", currentItem)
                .addPathItem("/items/{id}", allMethodsSibling));
        FuzzingData data = FuzzingData.builder()
                .path("/items/special?foo=1#top")
                .contractPath("/items/special?foo=1#top")
                .pathItem(currentItem)
                .openApi(openAPI)
                .reqSchema(new StringSchema())
                .requestContentTypes(List.of("application/json"))
                .build();

        Assertions.assertThat(httpMethodFuzzerUtil.isMethodHandledBySiblingPathTemplate(data, HttpMethod.POST)).isTrue();
        Assertions.assertThat(httpMethodFuzzerUtil.isMethodHandledBySiblingPathTemplate(data, HttpMethod.OPTIONS)).isTrue();
        Assertions.assertThat(httpMethodFuzzerUtil.isMethodHandledBySiblingPathTemplate(data, HttpMethod.HEAD)).isTrue();
        Assertions.assertThat(httpMethodFuzzerUtil.isMethodHandledBySiblingPathTemplate(data, HttpMethod.PROPFIND)).isFalse();
        Assertions.assertThat(httpMethodFuzzerUtil.isMethodHandledBySiblingPathTemplate(null, HttpMethod.GET)).isFalse();
        Assertions.assertThat(httpMethodFuzzerUtil.isMethodHandledBySiblingPathTemplate(
                FuzzingData.builder().path("/").openApi(openAPI).build(), HttpMethod.POST)).isFalse();

        CatsResponse valid405 = CatsResponse.builder()
                .body("{}")
                .responseCode(405)
                .httpMethod("POST")
                .headers(List.of(new KeyValuePair<>("Allow", "GET")))
                .build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(valid405);
        httpMethodFuzzerUtil.process(httpMethodsFuzzer, data, HttpMethod.POST);
        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data), Mockito.contains("Request failed as expected"), Mockito.any(Object[].class));
    }
}
