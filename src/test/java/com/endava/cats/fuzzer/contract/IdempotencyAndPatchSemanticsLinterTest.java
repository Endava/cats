package com.endava.cats.fuzzer.contract;

import com.endava.cats.args.NamingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class IdempotencyAndPatchSemanticsLinterTest {
    private TestCaseListener testCaseListener;
    private NamingArguments namingArguments;
    private IdempotencyAndPatchSemanticsLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        namingArguments = new NamingArguments();
        linter = new IdempotencyAndPatchSemanticsLinter(testCaseListener, namingArguments);
    }

    @Test
    void shouldSkipWhenOperationNotPresent() {
        FuzzingData data = FuzzingData.builder().path("/orders").method(HttpMethod.POST).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("Operation not present"));
    }

    @Test
    void shouldReportInfoForIdempotentPostWithConflictAndNonCreatingPost() {
        Operation createOp = new Operation()
                .operationId("createOrder")
                .addParametersItem(new Parameter().name("Idempotency-Key").in("header").schema(new Schema<>().type("string").format("uuid")))
                .responses(new ApiResponses()
                        .addApiResponse("201", new ApiResponse().description("Created"))
                        .addApiResponse("409", new ApiResponse().description("Conflict")));
        FuzzingData createData = FuzzingData.builder()
                .path("/orders").method(HttpMethod.POST)
                .pathItem(new PathItem().post(createOp))
                .openApi(new OpenAPI())
                .build();

        Operation searchOp = new Operation()
                .operationId("searchOrders")
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        FuzzingData searchData = FuzzingData.builder()
                .path("/orders/search").method(HttpMethod.POST)
                .pathItem(new PathItem().post(searchOp))
                .openApi(new OpenAPI())
                .build();

        linter.fuzz(createData);
        linter.fuzz(searchData);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(createData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(searchData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));
    }

    @Test
    void shouldWarnOnCreatingPostMissingIdempotencyAndOnCustomConfiguredHeader() {
        Operation createOp = new Operation()
                .operationId("createUser")
                .responses(new ApiResponses().addApiResponse("201", new ApiResponse().description("Created")));
        FuzzingData data = FuzzingData.builder()
                .path("/users").method(HttpMethod.POST)
                .pathItem(new PathItem().post(createOp))
                .openApi(new OpenAPI())
                .build();

        ReflectionTestUtils.setField(namingArguments, "idempotencyHeader", "X-XE-IdempotencyKey");
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Idempotency or PATCH semantic issues detected"),
                Mockito.contains("X-XE-IdempotencyKey"));
    }

    @Test
    void shouldWarnWhenIdempotentPostMissingConflictCodeOrUsesNonStringSchema() {
        Operation op = new Operation()
                .operationId("createPayment")
                .addParametersItem(new Parameter().name("X-XE-IdempotencyKey").in("header").schema(new Schema<>().type("integer")))
                .responses(new ApiResponses().addApiResponse("201", new ApiResponse().description("Created")));
        FuzzingData data = FuzzingData.builder()
                .path("/payments").method(HttpMethod.POST)
                .pathItem(new PathItem().post(op))
                .openApi(new OpenAPI())
                .build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Idempotency or PATCH semantic issues detected"),
                Mockito.argThat((String msg) -> msg.contains("409/422 conflict response")
                        && msg.contains("should use type 'string' rather than 'integer'")));
    }

    @Test
    void shouldValidatePatchSchemasForAllRequiredEmptyNoOpAndJsonPatch() {
        Schema<?> allReq = new Schema<>().type("object")
                .required(List.of("name", "email"))
                .properties(Map.of("name", new Schema<>().type("string"), "email", new Schema<>().type("string")));
        Schema<?> allOptNoMin = new Schema<>().type("object")
                .properties(Map.of("name", new Schema<>().type("string"), "email", new Schema<>().type("string")));
        Schema<?> goodPatch = new Schema<>().type("object")
                .minProperties(1)
                .properties(Map.of("name", new Schema<>().type("string"), "email", new Schema<>().type("string")));
        Schema<?> nonArrayJsonPatch = new Schema<>().type("object");

        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("AllReq", allReq)
                .addSchemas("AllOptNoMin", allOptNoMin)
                .addSchemas("GoodPatch", goodPatch)
                .addSchemas("NonArrayPatch", nonArrayJsonPatch));

        Operation allReqOp = patchOp("application/json", "#/components/schemas/AllReq");
        FuzzingData d1 = FuzzingData.builder().path("/users/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(allReqOp)).openApi(openAPI).build();
        linter.fuzz(d1);
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(d1),
                Mockito.eq("Idempotency or PATCH semantic issues detected"),
                Mockito.contains("marks all 2 properties as required"));

        Operation optOp = patchOp("application/merge-patch+json", "#/components/schemas/AllOptNoMin");
        FuzzingData d2 = FuzzingData.builder().path("/orders/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(optOp)).openApi(openAPI).build();
        linter.fuzz(d2);
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(d2),
                Mockito.eq("Idempotency or PATCH semantic issues detected"),
                Mockito.contains("without minProperties: 1"));

        Operation jsonPatchOp = patchOp("application/json-patch+json", "#/components/schemas/NonArrayPatch");
        FuzzingData d3 = FuzzingData.builder().path("/accounts/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(jsonPatchOp)).openApi(openAPI).build();
        linter.fuzz(d3);
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(d3),
                Mockito.eq("Idempotency or PATCH semantic issues detected"),
                Mockito.contains("RFC 6902"));

        Operation goodOp = patchOp("application/json", "#/components/schemas/GoodPatch");
        FuzzingData d4 = FuzzingData.builder().path("/profiles/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(goodOp)).openApi(openAPI).build();
        linter.fuzz(d4);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(d4),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Schema<?> allOfAllReq = new Schema<>().allOf(List.of(
                new Schema<>().type("object").required(List.of("status")).properties(Map.of("status", new Schema<>().type("string"))),
                new Schema<>().type("object").required(List.of("reason")).properties(Map.of("reason", new Schema<>().type("string")))
        ));
        openAPI.getComponents().addSchemas("AllOfAllReq", allOfAllReq);
        Operation allOfOp = patchOp("application/json", "#/components/schemas/AllOfAllReq");
        FuzzingData d5 = FuzzingData.builder().path("/cases/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(allOfOp)).openApi(openAPI).build();
        linter.fuzz(d5);
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(d5),
                Mockito.eq("Idempotency or PATCH semantic issues detected"),
                Mockito.contains("marks all 2 properties as required"));
    }

    @Test
    void shouldHandleCatsHeadersFallbackCreatingOpIdWebhookAndEdgePatchCases() {
        Operation opByPrefix = new Operation().operationId("createInvoice")
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK"))
                        .addApiResponse("409", new ApiResponse().description("Conflict")));
        FuzzingData withCatsHeader = FuzzingData.builder()
                .path("/invoices").method(HttpMethod.POST)
                .pathItem(new PathItem().post(opByPrefix))
                .headers(Set.of(CatsHeader.from("Idempotency-Key", "abc", true, null)))
                .responseCodes(Set.of("200", "409"))
                .openApi(new OpenAPI())
                .build();
        linter.fuzz(withCatsHeader);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(withCatsHeader),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Operation webhookOp = new Operation().operationId("handleWebhook")
                .responses(new ApiResponses().addApiResponse("201", new ApiResponse().description("Created")));
        FuzzingData webhookData = FuzzingData.builder()
                .path("/webhooks/stripe").method(HttpMethod.POST)
                .pathItem(new PathItem().post(webhookOp)).openApi(new OpenAPI()).build();
        linter.fuzz(webhookData);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(webhookData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Operation emptyPatch = new Operation();
        FuzzingData emptyPatchData = FuzzingData.builder()
                .path("/items-empty/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(emptyPatch)).openApi(new OpenAPI()).build();
        linter.fuzz(emptyPatchData);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(emptyPatchData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Schema<?> singleProp = new Schema<>().type("object").properties(Map.of("only", new Schema<>().type("string")));
        Schema<?> validJsonPatch = new Schema<>().type("array").items(new Schema<>().type("object"));
        OpenAPI api = new OpenAPI().components(new Components()
                .addSchemas("SingleProp", singleProp)
                .addSchemas("ValidJsonPatch", validJsonPatch));
        FuzzingData singlePropData = FuzzingData.builder().path("/items-single/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(patchOp("application/json", "#/components/schemas/SingleProp")))
                .openApi(api).build();
        FuzzingData validJsonPatchData = FuzzingData.builder().path("/items-jsonpatch/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(patchOp("application/json-patch+json", "#/components/schemas/ValidJsonPatch")))
                .openApi(api).build();
        linter.fuzz(singlePropData);
        linter.fuzz(validJsonPatchData);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(singlePropData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(validJsonPatchData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));
    }

    @Test
    void shouldCoverMonitoringNonCreatingOpIdsCyclicAllOfAndCustomIdempotencyHeaderMatch() {
        ReflectionTestUtils.setField(namingArguments, "idempotencyHeader", "X-Idem-Key");
        Operation postWithConfiguredHeader = new Operation()
                .operationId("registerOrder")
                .addParametersItem(new Parameter().name(" ").in("header"))
                .addParametersItem(new Parameter().name("X-Other").in("header"))
                .addParametersItem(new Parameter().name("X-Idem-Key").in("header").schema(new Schema<>().type("string")))
                .responses(new ApiResponses()
                        .addApiResponse("200", new ApiResponse().description("OK"))
                        .addApiResponse("422", new ApiResponse().description("Conflict")));
        FuzzingData configuredHeaderData = FuzzingData.builder()
                .path("/orders").method(HttpMethod.POST)
                .pathItem(new PathItem().post(postWithConfiguredHeader))
                .openApi(new OpenAPI())
                .build();
        linter.fuzz(configuredHeaderData);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(configuredHeaderData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Operation healthPost = new Operation().operationId("createCheck")
                .responses(new ApiResponses().addApiResponse("201", new ApiResponse().description("Created")));
        OpenAPI apiWithHealth = new OpenAPI().paths(new Paths()
                .addPathItem("/health", new PathItem().post(healthPost)));
        FuzzingData healthData = FuzzingData.builder()
                .path("/health").method(HttpMethod.POST)
                .pathItem(apiWithHealth.getPaths().get("/health"))
                .openApi(apiWithHealth)
                .build();
        linter.fuzz(healthData);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(healthData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Operation nonCreatingPost = new Operation().operationId("verifyToken")
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        FuzzingData verifyData = FuzzingData.builder()
                .path("/tokens/action").method(HttpMethod.POST)
                .pathItem(new PathItem().post(nonCreatingPost))
                .headers(Set.of(CatsHeader.from("X-Other", "1", false, null)))
                .openApi(new OpenAPI())
                .build();
        linter.fuzz(verifyData);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(verifyData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Operation plainNoOpIdPost = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        FuzzingData plainData = FuzzingData.builder()
                .path("/jobs/run").method(HttpMethod.POST)
                .pathItem(new PathItem().post(plainNoOpIdPost))
                .openApi(new OpenAPI())
                .build();
        linter.fuzz(plainData);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(plainData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Schema<?> cyclicA = new Schema<>().type("object").addProperty("a", new Schema<>().type("string"));
        cyclicA.addAllOfItem(new Schema<>().$ref("#/components/schemas/CyclicA"));
        cyclicA.addAllOfItem(new Schema<>().$ref("#/components/schemas/Missing"));
        OpenAPI cyclicApi = new OpenAPI().components(new Components().addSchemas("CyclicA", cyclicA));
        FuzzingData cyclicPatch = FuzzingData.builder()
                .path("/cyclic/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(patchOp("application/json", "#/components/schemas/CyclicA")))
                .openApi(cyclicApi)
                .build();
        linter.fuzz(cyclicPatch);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(cyclicPatch),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Operation trailingSlashSearch = new Operation()
                .responses(new ApiResponses().addApiResponse("201", new ApiResponse().description("Created")));
        FuzzingData trailingSlashData = FuzzingData.builder()
                .path("/orders/search/").method(HttpMethod.POST)
                .pathItem(new PathItem().post(trailingSlashSearch))
                .openApi(new OpenAPI())
                .build();
        linter.fuzz(trailingSlashData);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(trailingSlashData),
                Mockito.eq("Operation satisfies idempotency and PATCH semantics"));

        Schema<?> zeroMinProps = new Schema<>().type("object").minProperties(0)
                .addProperty("name", new Schema<>().type("string"))
                .addProperty("status", new Schema<>().type("string"));
        FuzzingData zeroMinPropsPatch = FuzzingData.builder()
                .path("/orders/{id}").method(HttpMethod.PATCH)
                .pathItem(new PathItem().patch(patchOp("application/json", "#/components/schemas/ZeroMin")))
                .openApi(new OpenAPI().components(new Components().addSchemas("ZeroMin", zeroMinProps)))
                .build();
        linter.fuzz(zeroMinPropsPatch);
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(zeroMinPropsPatch),
                Mockito.eq("Idempotency or PATCH semantic issues detected"),
                Mockito.contains("minProperties: 1"));
    }

    @Test
    void shouldSkipNonPostPatchMethodsAndExposeMetadata() {
        Assertions.assertThat(linter.skipForHttpMethods()).containsExactlyInAnyOrder(
                HttpMethod.GET, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.TRACE);
        Assertions.assertThat(linter).hasToString("IdempotencyAndPatchSemanticsLinter");
        Assertions.assertThat(linter.description()).contains("idempotency").contains("PATCH");
    }

    private static Operation patchOp(String mediaType, String ref) {
        return new Operation().requestBody(new RequestBody().content(
                new Content().addMediaType(mediaType, new MediaType().schema(new Schema<>().$ref(ref)))));
    }
}
