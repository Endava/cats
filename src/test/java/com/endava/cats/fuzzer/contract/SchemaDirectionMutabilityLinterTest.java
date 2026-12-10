package com.endava.cats.fuzzer.contract;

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
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

@QuarkusTest
class SchemaDirectionMutabilityLinterTest {
    private TestCaseListener testCaseListener;
    private SchemaDirectionMutabilityLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new SchemaDirectionMutabilityLinter(testCaseListener);
    }

    @Test
    void shouldSkipWhenOpenApiIsNull() {
        linter.fuzz(FuzzingData.builder().build());

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("OpenAPI specification not available"));
    }

    @Test
    void shouldReportInfoForValidSharedAndDirectionalSchemas() {
        Schema<?> sharedUser = new Schema<>().type("object")
                .required(List.of("name"))
                .properties(Map.of(
                        "id", new Schema<>().type("string").readOnly(true),
                        "password", new Schema<>().type("string").writeOnly(true),
                        "name", new Schema<>().type("string")
                ));
        Schema<?> createOnly = new Schema<>().type("object")
                .required(List.of("secret"))
                .properties(Map.of("secret", new Schema<>().type("string").writeOnly(true)));
        Schema<?> responseOnly = new Schema<>().type("object")
                .required(List.of("version"))
                .properties(Map.of("version", new Schema<>().type("integer").readOnly(true)));

        Operation postShared = new Operation()
                .requestBody(jsonBody("#/components/schemas/SharedUser"))
                .responses(json200("#/components/schemas/SharedUser"));
        Operation postDirectional = new Operation()
                .requestBody(jsonBody("#/components/schemas/CreateOnly"))
                .responses(json200("#/components/schemas/ResponseOnly"));

        OpenAPI openAPI = new OpenAPI()
                .components(new Components()
                        .addSchemas("SharedUser", sharedUser)
                        .addSchemas("CreateOnly", createOnly)
                        .addSchemas("ResponseOnly", responseOnly))
                .paths(new Paths()
                        .addPathItem("/users", new PathItem().post(postShared))
                        .addPathItem("/tokens", new PathItem().post(postDirectional)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All readOnly and writeOnly property annotations match schema directionality"));
    }

    @Test
    void shouldReportErrorsWhenRequiredReadOnlyInRequestRequiredWriteOnlyInResponseOrBothFlagsSet() {
        Schema<?> badReq = new Schema<>().type("object")
                .required(List.of("id"))
                .properties(Map.of(
                        "id", new Schema<>().type("string").readOnly(true),
                        "impossible", new Schema<>().type("string").readOnly(true).writeOnly(true)
                ));
        Schema<?> badResp = new Schema<>().type("object")
                .required(List.of("privateKey"))
                .properties(Map.of(
                        "privateKey", new Schema<>().type("string").writeOnly(true)
                ));

        Operation post = new Operation()
                .requestBody(jsonBody("#/components/schemas/BadReq"))
                .responses(json200("#/components/schemas/BadResp"));

        Schema<?> inlineReq = new Schema<>().type("object")
                .required(List.of("serverGeneratedId"))
                .properties(Map.of("serverGeneratedId", new Schema<>().type("string").readOnly(true)));
        Operation putInline = new Operation().requestBody(new RequestBody().content(
                new Content().addMediaType("application/json", new MediaType().schema(inlineReq))));
        Schema<?> baseWithRo = new Schema<>().type("object")
                .properties(Map.of("inheritedRo", new Schema<>().type("string").readOnly(true)));
        Schema<?> allOfReq = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/BaseWithRo"),
                new Schema<>().required(List.of("inheritedRo"))));
        Operation postAllOf = new Operation().requestBody(jsonBody("#/components/schemas/AllOfReq"));

        OpenAPI openAPI = new OpenAPI()
                .components(new Components()
                        .addSchemas("BadReq", badReq)
                        .addSchemas("BadResp", badResp)
                        .addSchemas("BaseWithRo", baseWithRo)
                        .addSchemas("AllOfReq", allOfReq))
                .paths(new Paths()
                        .addPathItem("/keys", new PathItem().post(post))
                        .addPathItem("/inline", new PathItem().put(putInline))
                        .addPathItem("/composed", new PathItem().post(postAllOf)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Invalid readOnly/writeOnly usage for schema direction"),
                Mockito.argThat((String msg) -> msg.contains("Request-only schema 'BadReq' marks readOnly property 'id' as required")
                        && msg.contains("Schema 'BadReq' marks property 'impossible' as both readOnly and writeOnly")
                        && msg.contains("Response-only schema 'BadResp' marks writeOnly property 'privateKey' as required")
                        && msg.contains("marks readOnly property 'serverGeneratedId' as required")
                        && msg.contains("Request-only schema 'AllOfReq' marks readOnly property 'inheritedRo' as required"))
        );
    }

    @Test
    void shouldReportWarningsForOptionalReadOnlyInRequestAndOptionalWriteOnlyInResponse() {
        Schema<?> reqWithOptionalRo = new Schema<>().type("object")
                .properties(Map.of("createdAt", new Schema<>().type("string").readOnly(true)));
        Schema<?> respWithOptionalWo = new Schema<>().type("object")
                .properties(Map.of("apiSecret", new Schema<>().type("string").writeOnly(true)));

        Operation post = new Operation()
                .requestBody(jsonBody("#/components/schemas/ReqOptionalRo"))
                .responses(json200("#/components/schemas/RespOptionalWo"));

        OpenAPI openAPI = new OpenAPI()
                .components(new Components()
                        .addSchemas("ReqOptionalRo", reqWithOptionalRo)
                        .addSchemas("RespOptionalWo", respWithOptionalWo))
                .paths(new Paths().addPathItem("/configs", new PathItem().post(post)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Suspicious readOnly/writeOnly usage for schema direction"),
                Mockito.argThat((String msg) -> msg.contains("Request-only schema 'ReqOptionalRo' declares readOnly property 'createdAt'")
                        && msg.contains("Response-only schema 'RespOptionalWo' declares writeOnly property 'apiSecret'"))
        );
    }

    @Test
    void shouldReturnDescriptionAndClassName() {
        Assertions.assertThat(linter).hasToString("SchemaDirectionMutabilityLinter");
        Assertions.assertThat(linter.description()).contains("readOnly").contains("writeOnly");
    }

    private static RequestBody jsonBody(String ref) {
        return new RequestBody().content(new Content().addMediaType("application/json",
                new MediaType().schema(new Schema<>().$ref(ref))));
    }

    private static ApiResponses json200(String ref) {
        return new ApiResponses().addApiResponse("200", new ApiResponse().content(new Content()
                .addMediaType("application/json", new MediaType().schema(new Schema<>().$ref(ref)))));
    }
}
