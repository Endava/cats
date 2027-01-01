package com.endava.cats.openapi.stats;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@QuarkusTest
class StatsPaginationTest {

    @Test
    void shouldClassifyPaginationStylesMissingPaginationAndUnknownShapes() {
        Operation pageOp = new Operation()
                .parameters(List.of(
                        new Parameter().in("query").name("page").schema(new Schema<>().type("integer")),
                        new Parameter().in("query").name("limit").schema(new Schema<>().type("integer"))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().type("array").items(new Schema<>().type("string")))))));

        Operation cursorKeysetMetaOp = new Operation()
                .parameters(List.of(
                        new Parameter().in("query").name("starting_after").schema(new Schema<>().type("string")),
                        new Parameter().in("query").name("offset").schema(new Schema<>().type("integer"))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()
                        .headers(Map.of("Link", new Header().examples(Map.of("ex", new Example().value("<https://api/next>; rel=\"next\"")))))
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().type("object")
                                        .addProperty("items", new Schema<>().type("array").items(new Schema<>().type("string")))
                                        .addProperty("meta", new Schema<>().type("object")
                                                .addProperty("nextCursor", new Schema<>().type("string"))
                                                .addProperty("nextLink", new Schema<>().type("string"))
                                                .addProperty("hasMore", new Schema<>().type("boolean"))))))));

        Operation extensionOp = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().type("object"))))));
        extensionOp.addExtension("x-pagination", true);

        Operation disabledExtUnpaginated = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().type("object")
                                        .addProperty("all_orders", new Schema<>().type("array").items(new Schema<>().type("string"))))))));
        disabledExtUnpaginated.addExtension("x-ms-pageable", Map.of("enabled", false));

        Operation unknownNo2xx = new Operation()
                .responses(new ApiResponses().addApiResponse("400", new ApiResponse().description("Err")));

        Operation unknownEmptyContent = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("No media")));

        Operation itemGet = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().type("object")
                                        .addProperty("items", new Schema<>().type("array").items(new Schema<>().type("string"))))))));

        OpenAPI api = new OpenAPI()
                .components(new Components())
                .paths(new Paths()
                        .addPathItem("/books", new PathItem().get(pageOp))
                        .addPathItem("/events", new PathItem().get(cursorKeysetMetaOp))
                        .addPathItem("/ext", new PathItem().get(extensionOp))
                        .addPathItem("/orders", new PathItem().get(disabledExtUnpaginated))
                        .addPathItem("/orders/{id}", new PathItem().get(itemGet))
                        .addPathItem("/broken", new PathItem().get(unknownNo2xx))
                        .addPathItem("/opaque", new PathItem().get(unknownEmptyContent)));

        StatsInventory inventory = new StatsInventory(new StatsSource(api, Optional.empty(), "3.0.3", 0));
        StatsPagination.Result result = StatsPagination.analyze(api, inventory);

        Assertions.assertThat(Map.<String, Object>copyOf(result.section().summary()))
                .containsEntry("paginationDeclaredOrInferred", 3)
                .containsEntry("collectionWithoutPaginationEvidence", 1)
                .containsEntry("responseShapeUnknown", 2);
        Assertions.assertThat(result.missingPaths()).containsExactly("/orders");
    }
}
