package com.endava.cats.fuzzer.contract;

import com.endava.cats.fuzzer.contract.util.HttpMethodConsistencyAnalyzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Map;

@QuarkusTest
class StatusCodeAndHeaderSemanticsLinterTest {
    private TestCaseListener testCaseListener;
    private StatusCodeAndHeaderSemanticsLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new StatusCodeAndHeaderSemanticsLinter(testCaseListener, new HttpMethodConsistencyAnalyzer());
    }

    @Test
    void shouldSkipWhenOperationNotPresent() {
        linter.fuzz(FuzzingData.builder().path("/orders").method(HttpMethod.GET).build());

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("Operation not present"));
    }

    @Test
    void shouldReportInfoForCompliantResponsesHeadersAndPaginatedBareArray() {
        Operation post = new Operation().responses(new ApiResponses()
                .addApiResponse("201", new ApiResponse()
                        .headers(Map.of("Location", new Header()))
                        .content(jsonContent("#/components/schemas/Order")))
                .addApiResponse("429", new ApiResponse()
                        .headers(Map.of("Retry-After", new Header())))
                .addApiResponse("204", new ApiResponse().description("No Content")));
        FuzzingData postData = FuzzingData.builder()
                .path("/orders").method(HttpMethod.POST)
                .pathItem(new PathItem().post(post))
                .openApi(new OpenAPI())
                .build();

        Operation paginatedGet = new Operation()
                .addParametersItem(new Parameter().name("limit").in("query"))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().type("array").items(new Schema<>().type("string")))))));
        FuzzingData getData = FuzzingData.builder()
                .path("/orders").method(HttpMethod.GET)
                .pathItem(new PathItem().get(paginatedGet))
                .openApi(new OpenAPI())
                .build();

        Operation webhookPost = new Operation().responses(new ApiResponses()
                .addApiResponse("200", new ApiResponse().description("Accepted")));
        FuzzingData webhookData = FuzzingData.builder()
                .path("/notifications/{transactionId}").method(HttpMethod.POST)
                .pathItem(new PathItem().post(webhookPost))
                .openApi(new OpenAPI())
                .build();

        linter.fuzz(postData);
        linter.fuzz(getData);
        linter.fuzz(webhookData);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(postData),
                Mockito.eq("HTTP status codes, headers, and method semantics are consistent"));
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(getData),
                Mockito.eq("HTTP status codes, headers, and method semantics are consistent"));
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(webhookData),
                Mockito.eq("HTTP status codes, headers, and method semantics are consistent"));
    }

    @Test
    void shouldReportErrorsFor204WithBodyAnd201OnGetDelete() {
        Operation badGet = new Operation().responses(new ApiResponses()
                .addApiResponse("201", new ApiResponse().description("Created"))
                .addApiResponse("204", new ApiResponse().content(jsonContent("#/components/schemas/Item"))));
        FuzzingData data = FuzzingData.builder()
                .path("/items/{id}").method(HttpMethod.GET)
                .pathItem(new PathItem().get(badGet))
                .openApi(new OpenAPI())
                .build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Invalid HTTP status code semantics detected"),
                Mockito.argThat((String msg) -> msg.contains("Response 204 on GET /items/{id} must not declare a response body")
                        && msg.contains("Response 201 Created is invalid for GET /items/{id}")
                        && !msg.contains("Location")));
    }

    @Test
    void shouldReportWarningsForMissingHeadersErrorOn200BareArrayGetAndPostOnItem() {
        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("CustomFault", new Schema<>().type("object"))
                .addSchemas("ItemList", new Schema<>().type("array").items(new Schema<>().type("string"))));

        Operation postItem = new Operation().responses(new ApiResponses()
                .addApiResponse("201", new ApiResponse().description("Created"))
                .addApiResponse("429", new ApiResponse().description("Too Many Requests"))
                .addApiResponse("400", new ApiResponse().content(jsonContent("#/components/schemas/CustomFault")))
                .addApiResponse("200", new ApiResponse().content(jsonContent("#/components/schemas/CustomFault"))));
        FuzzingData postData = FuzzingData.builder()
                .path("/items/{id}").method(HttpMethod.POST)
                .pathItem(new PathItem().post(postItem))
                .openApi(openAPI)
                .build();

        Operation bareArrayGet = new Operation().responses(new ApiResponses()
                .addApiResponse("200", new ApiResponse().content(jsonContent("#/components/schemas/ItemList"))));
        FuzzingData getData = FuzzingData.builder()
                .path("/items").method(HttpMethod.GET)
                .pathItem(new PathItem().get(bareArrayGet))
                .openApi(openAPI)
                .build();

        linter.fuzz(postData);
        linter.fuzz(getData);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(postData),
                Mockito.eq("HTTP status code or response header semantic issues detected"),
                Mockito.argThat((String msg) -> msg.contains("POST targets an item path '/items/{id}'")
                        && msg.contains("does not declare a 'Location' header")
                        && msg.contains("does not declare a 'Retry-After' header")
                        && msg.contains("200 response on POST /items/{id} returns an error schema")));

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(getData),
                Mockito.eq("HTTP status code or response header semantic issues detected"),
                Mockito.contains("bare top-level JSON array"));
    }

    @Test
    void shouldHandleNullResponsesNonJsonMediaNonArrayObjectsAndNonPaginationQueryParams() {
        Operation sparseGet = new Operation()
                .addParametersItem(new Parameter().name("sort").in("query"))
                .addParametersItem(new Parameter().name("X-Trace").in("header"))
                .responses(new ApiResponses()
                        .addApiResponse("200", new ApiResponse().content(new Content()
                                .addMediaType("text/plain", new MediaType().schema(new Schema<>().type("string")))
                                .addMediaType("application/json", new MediaType().schema(new Schema<>().type("object")))))
                        .addApiResponse("202", new ApiResponse().description("Accepted"))
                        .addApiResponse("204", new ApiResponse().content(new Content()))
                        .addApiResponse("500", new ApiResponse().description("Error"))
                        .addApiResponse("502", null));
        FuzzingData getData = FuzzingData.builder()
                .path("/catalog").method(HttpMethod.GET)
                .pathItem(new PathItem().get(sparseGet))
                .openApi(new OpenAPI())
                .build();

        Operation emptyRespOp = new Operation();
        FuzzingData emptyRespData = FuzzingData.builder()
                .path("/empty").method(HttpMethod.GET)
                .pathItem(new PathItem().get(emptyRespOp))
                .openApi(new OpenAPI())
                .build();

        linter.fuzz(getData);
        linter.fuzz(emptyRespData);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(getData),
                Mockito.eq("HTTP status codes, headers, and method semantics are consistent"));
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(emptyRespData),
                Mockito.eq("HTTP status codes, headers, and method semantics are consistent"));
    }

    @Test
    void shouldReturnDescriptionAndClassName() {
        Assertions.assertThat(linter).hasToString("StatusCodeAndHeaderSemanticsLinter");
        Assertions.assertThat(linter.description()).contains("RFC 9110").contains("Location").contains("Retry-After");
    }

    private static Content jsonContent(String ref) {
        return new Content().addMediaType("application/json", new MediaType().schema(new Schema<>().$ref(ref)));
    }
}
