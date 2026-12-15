package com.endava.cats.fuzzer.contract.util;

import com.endava.cats.fuzzer.contract.util.SchemaReachabilityAnalyzer.SchemaDirectionMap;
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
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class SchemaReachabilityAnalyzerTest {

    @Test
    void shouldReturnEmptyMapWhenOpenApiOrPathsIsNull() {
        SchemaDirectionMap nullMap = SchemaReachabilityAnalyzer.analyze(null);
        SchemaDirectionMap emptyMap = SchemaReachabilityAnalyzer.analyze(new OpenAPI());

        Assertions.assertThat(nullMap.isRequestReachable(null)).isFalse();
        Assertions.assertThat(emptyMap.requestSchemas()).isEmpty();
        Assertions.assertThat(emptyMap.responseSchemas()).isEmpty();
    }

    @Test
    void shouldClassifyRequestOnlyResponseOnlyAndSharedSchemas() {
        Schema<?> reqOnly = new Schema<>().type("object").properties(Map.of(
                "nested", new Schema<>().$ref("#/components/schemas/Shared"),
                "tags", new Schema<>().type("array").items(new Schema<>().$ref("#/components/schemas/TagItem")),
                "meta", new Schema<>().type("object").additionalProperties(new Schema<>().$ref("#/components/schemas/MetaVal"))
        ));
        Schema<?> respOnly = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Shared")));
        Schema<?> shared = new Schema<>().type("object").properties(Map.of("id", new Schema<>().type("string")));
        Schema<?> tagItem = new Schema<>().type("string");
        Schema<?> metaVal = new Schema<>().type("string");
        Schema<?> errorSchema = new Schema<>().type("object");
        Schema<?> paramSchema = new Schema<>().type("string");

        Operation post = new Operation()
                .addParametersItem(new Parameter().name("filter").in("query").schema(paramSchema))
                .requestBody(new RequestBody().content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/ReqOnly")))))
                .responses(new ApiResponses()
                        .addApiResponse("201", new ApiResponse().content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/RespOnly")))))
                        .addApiResponse("400", new ApiResponse().content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorSchema"))))));

        OpenAPI openAPI = new OpenAPI()
                .components(new Components()
                        .addSchemas("ReqOnly", reqOnly)
                        .addSchemas("RespOnly", respOnly)
                        .addSchemas("Shared", shared)
                        .addSchemas("TagItem", tagItem)
                        .addSchemas("MetaVal", metaVal)
                        .addSchemas("ErrorSchema", errorSchema))
                .paths(new Paths().addPathItem("/items", new PathItem().post(post)));

        SchemaDirectionMap map = SchemaReachabilityAnalyzer.analyze(openAPI);

        Assertions.assertThat(map.isRequestOnly(reqOnly)).isTrue();
        Assertions.assertThat(map.isRequestOnly(tagItem)).isTrue();
        Assertions.assertThat(map.isRequestOnly(metaVal)).isTrue();
        Assertions.assertThat(map.isRequestOnly(paramSchema)).isTrue();
        Assertions.assertThat(map.isResponseOnly(respOnly)).isTrue();
        Assertions.assertThat(map.isRequestReachable(shared)).isTrue();
        Assertions.assertThat(map.isResponseReachable(shared)).isTrue();
        Assertions.assertThat(map.isRequestOnly(shared)).isFalse();
        Assertions.assertThat(map.isResponseOnly(shared)).isFalse();
        Assertions.assertThat(map.isResponseReachable(errorSchema)).isFalse();
    }

    @Test
    void shouldHandleNullPathItemsCyclicRefsAndSparseMediaTypes() {
        Schema<?> cyclic = new Schema<>().type("object");
        cyclic.addProperty("self", new Schema<>().$ref("#/components/schemas/Cyclic"));
        cyclic.addProperty("missing", new Schema<>().$ref("#/components/schemas/Missing"));

        Operation sparseOp = new Operation()
                .addParametersItem(new Parameter().name("empty").in("query"))
                .requestBody(new RequestBody().content(new Content()
                        .addMediaType("application/json", null)
                        .addMediaType("text/plain", new MediaType())))
                .responses(new ApiResponses()
                        .addApiResponse("200", new ApiResponse())
                        .addApiResponse("204", null)
                        .addApiResponse("201", new ApiResponse().content(new Content()
                                .addMediaType("application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/Cyclic"))))));

        OpenAPI openAPI = new OpenAPI()
                .components(new Components().addSchemas("Cyclic", cyclic))
                .paths(new Paths()
                        .addPathItem("/nullPath", null)
                        .addPathItem("/noResp", new PathItem().get(new Operation()))
                        .addPathItem("/sparse", new PathItem().post(sparseOp)));

        SchemaDirectionMap map = SchemaReachabilityAnalyzer.analyze(openAPI);
        Assertions.assertThat(map.isResponseReachable(null)).isFalse();
        Assertions.assertThat(map.isResponseOnly(cyclic)).isTrue();
        Assertions.assertThat(map.isRequestOnly(cyclic)).isFalse();
    }
}
