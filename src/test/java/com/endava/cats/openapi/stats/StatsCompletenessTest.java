package com.endava.cats.openapi.stats;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@QuarkusTest
class StatsCompletenessTest {

    @Test
    void shouldClassifySuccessErrorExamplesAndSharedErrorSchemasAcrossOperations() {
        Schema<?> errSchema = new Schema<>().type("object");
        Schema<?> itemSchema = new Schema<>().type("object").example(Map.of("id", 1));
        Schema<String> examplesSchema = new Schema<>();
        examplesSchema.setType("string");
        examplesSchema.setExamples(List.of("sample"));

        Operation completeOp = new Operation()
                .operationId("createItem")
                .summary("Creates item")
                .requestBody(new RequestBody().content(new Content()
                        .addMediaType("application/json", new MediaType().schema(new Schema<>().type("string")))))
                .responses(new ApiResponses()
                        .addApiResponse("200", new ApiResponse().description("OK").content(new Content()
                                .addMediaType("application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/Item")))
                                .addMediaType("text/plain", new MediaType().schema(new Schema<>().$ref("#/components/schemas/Missing")))
                                .addMediaType("application/octet-stream", new MediaType().examples(Map.of("ex", new Example().value("bin"))))))
                        .addApiResponse("400", new ApiResponse().description("Bad").content(new Content()
                                .addMediaType("application/problem+json; charset=utf-8",
                                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/Error")))))
                        .addApiResponse("500", new ApiResponse().description("Err").content(new Content()
                                .addMediaType("application/json",
                                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/Error"))))));

        Operation bareOp = new Operation()
                .deprecated(true)
                .responses(new ApiResponses()
                        .addApiResponse("204", new ApiResponse().description("No Content"))
                        .addApiResponse("201", new ApiResponse().$ref("#/components/responses/Unresolved"))
                        .addApiResponse("202", new ApiResponse().description("Empty content"))
                        .addApiResponse("default", new ApiResponse().description("Fallback").content(new Content()
                                .addMediaType("application/json",
                                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/Error"))))));

        Operation noSuccessOrErrors = new Operation()
                .operationId("check")
                .description("Only 302")
                .requestBody(new RequestBody().content(new Content()
                        .addMediaType("application/json", new MediaType().schema(examplesSchema))))
                .responses(new ApiResponses()
                        .addApiResponse("302", new ApiResponse().description("Redirect")));

        OpenAPI api = new OpenAPI()
                .components(new Components()
                        .addSchemas("Error", errSchema)
                        .addSchemas("Item", itemSchema))
                .paths(new Paths()
                        .addPathItem("/items", new PathItem().post(completeOp).delete(bareOp))
                        .addPathItem("/redirect", new PathItem().post(noSuccessOrErrors)));

        StatsInventory inventory = new StatsInventory(new StatsSource(api, Optional.empty(), "3.1.0", 0));
        StatsSection section = StatsCompleteness.analyze(api, Set.of("Error", "Item"), inventory);

        Assertions.assertThat(Map.<String, Object>copyOf(section.summary()))
                .containsEntry("missingOperationIds", 1)
                .containsEntry("missingDescriptions", 1)
                .containsEntry("deprecatedOperations", 1)
                .containsEntry("noExplicitSuccess", 1)
                .containsEntry("bodylessSuccessResponses", 1)
                .containsEntry("unresolvedSuccessResponses", 1)
                .containsEntry("successWithoutDeclaredContent", 1)
                .containsEntry("successMediaTypesWithSchema", 1)
                .containsEntry("successMediaTypesWithUnresolvedSchema", 1)
                .containsEntry("successMediaTypesWithoutSchema", 1)
                .containsEntry("requestMediaTypesWithoutExamples", 1)
                .containsEntry("explicitClientErrors", 1)
                .containsEntry("explicitServerErrors", 1)
                .containsEntry("defaultWithoutExplicitErrors", 1)
                .containsEntry("noDeclaredErrors", 1)
                .containsEntry("problemDetailsResponses", 1)
                .containsEntry("sharedErrorSchemas", 1);
    }
}
