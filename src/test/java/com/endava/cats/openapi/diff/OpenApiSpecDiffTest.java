package com.endava.cats.openapi.diff;

import com.endava.cats.openapi.diff.SpecDiffModels.ChangeType;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffResult;
import com.endava.cats.util.OpenApiUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

@QuarkusTest
class OpenApiSpecDiffTest {

    @Test
    void shouldDetectIdenticalSpecAsEmptyDiff() {
        String specYaml = """
                openapi: 3.0.3
                info: { title: Orders, version: "1.0.0" }
                paths:
                  /orders:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema: { $ref: '#/components/schemas/Order' }
                      responses:
                        '201': { description: Created }
                  /health:
                    get:
                      responses:
                        '200': { description: OK }
                components:
                  schemas:
                    Order:
                      type: object
                      properties:
                        amount: { type: integer, minimum: 1 }
                """;
        OpenAPI base = OpenApiUtils.readOpenApiFromContents(specYaml);
        OpenAPI target = OpenApiUtils.readOpenApiFromContents(specYaml);

        SpecDiffResult diff = OpenApiSpecDiff.diff("base.yml", base, target);

        Assertions.assertThat(diff.hasChanges()).isFalse();
        Assertions.assertThat(diff.hasBreakingChanges()).isFalse();
        Assertions.assertThat(diff.toSummary(java.util.List.of()).changedOperations()).isZero();
    }

    @Test
    void shouldDistinguishAbsentResponsesFromAnExplicitlyEmptyResponseMap() {
        OpenAPI base = new OpenAPI().path("/health", new PathItem().get(new Operation().responses(
                new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")))));
        Operation targetOperation = new Operation();
        OpenAPI target = new OpenAPI().path("/health", new PathItem().get(targetOperation));

        SpecDiffResult absent = OpenApiSpecDiff.diff("base.yml", base, target);
        Assertions.assertThat(absent.modified()).singleElement()
                .satisfies(change -> Assertions.assertThat(change.changedFacets()).containsExactly("response:200"));
        Assertions.assertThat(absent.breakingChanges()).isEmpty();

        targetOperation.setResponses(new ApiResponses());
        SpecDiffResult explicitlyEmpty = OpenApiSpecDiff.diff("base.yml", base, target);
        Assertions.assertThat(explicitlyEmpty.breakingChanges()).singleElement()
                .satisfies(change -> Assertions.assertThat(change.category()).isEqualTo("REMOVED_RESPONSE_STATUS"));
    }

    @Test
    void shouldDetectTransitiveRefChangeOnlyOnReferencingOperations() {
        String baseYaml = """
                openapi: 3.0.3
                info: { title: Shop, version: "1.0.0" }
                paths:
                  /users:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema: { $ref: '#/components/schemas/User' }
                      responses:
                        '201': { description: Created }
                  /orders:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema: { $ref: '#/components/schemas/Order' }
                      responses:
                        '201': { description: Created }
                  /health:
                    get:
                      responses:
                        '200': { description: OK }
                components:
                  schemas:
                    Address:
                      type: object
                      properties:
                        zip: { type: string, minLength: 5 }
                    User:
                      type: object
                      properties:
                        name: { type: string }
                    Order:
                      type: object
                      properties:
                        shippingAddress: { $ref: '#/components/schemas/Address' }
                """;
        String targetYaml = baseYaml.replace("minLength: 5", "minLength: 6");

        SpecDiffResult diff = OpenApiSpecDiff.diff("base.yml",
                OpenApiUtils.readOpenApiFromContents(baseYaml),
                OpenApiUtils.readOpenApiFromContents(targetYaml));

        Assertions.assertThat(diff.modified()).hasSize(1);
        Assertions.assertThat(diff.modified().getFirst().displayName()).isEqualTo("POST /orders");
        Assertions.assertThat(diff.modified().getFirst().changedFacets())
                .contains("requestBody", "schema:Address", "schema:Order");
        Assertions.assertThat(diff.breakingChanges())
                .anyMatch(bc -> bc.category().equals("NARROWED_REQUEST_CONSTRAINT") && bc.path().equals("/orders"));
        Assertions.assertThat(diff.changedPaths()).containsExactly("/orders");
    }

    @Test
    void shouldHandleCyclicRefsWithoutStackOverflow() {
        String baseYaml = """
                openapi: 3.0.3
                info: { title: Tree, version: "1.0.0" }
                paths:
                  /nodes:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: '#/components/schemas/Node' }
                components:
                  schemas:
                    Node:
                      type: object
                      properties:
                        id: { type: string }
                        parent: { $ref: '#/components/schemas/Node' }
                """;
        String targetYaml = baseYaml.replace("id: { type: string }", "id: { type: string }\n        label: { type: string }");

        SpecDiffResult diff = OpenApiSpecDiff.diff("base.yml",
                OpenApiUtils.readOpenApiFromContents(baseYaml),
                OpenApiUtils.readOpenApiFromContents(targetYaml));

        Assertions.assertThat(diff.modified()).hasSize(1);
        Assertions.assertThat(diff.modified().getFirst().changedFacets()).contains("response:200", "schema:Node");
    }

    @Test
    void shouldNormalizePathParamRenameAndFlagBreakingChanges() {
        String baseYaml = """
                openapi: 3.0.3
                info: { title: Users, version: "1.0.0" }
                paths:
                  /users/{id}:
                    get:
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema: { type: string }
                        - name: status
                          in: query
                          required: false
                          schema: { type: string, enum: [ACTIVE, INACTIVE] }
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  id: { type: string }
                                  legacyField: { type: string }
                    delete:
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema: { type: string }
                      responses:
                        '204': { description: No Content }
                """;
        String targetYaml = """
                openapi: 3.0.3
                info: { title: Users, version: "2.0.0" }
                paths:
                  /users/{userId}:
                    get:
                      parameters:
                        - name: userId
                          in: path
                          required: true
                          schema: { type: string }
                        - name: status
                          in: query
                          required: true
                          schema: { type: string, enum: [ACTIVE] }
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  id: { type: string }
                  /users:
                    post:
                      responses:
                        '201': { description: Created }
                """;

        SpecDiffResult diff = OpenApiSpecDiff.diff("base.yml",
                OpenApiUtils.readOpenApiFromContents(baseYaml),
                OpenApiUtils.readOpenApiFromContents(targetYaml));

        Assertions.assertThat(diff.added()).extracting(SpecDiffModels.OperationChange::displayName)
                .containsExactly("POST /users");
        Assertions.assertThat(diff.removed()).extracting(SpecDiffModels.OperationChange::displayName)
                .containsExactly("DELETE /users/{id}");
        Assertions.assertThat(diff.modified()).hasSize(1);
        Assertions.assertThat(diff.modified().getFirst().displayName()).isEqualTo("GET /users/{userId}");
        Assertions.assertThat(diff.modified().getFirst().changeType()).isEqualTo(ChangeType.MODIFIED);
        Assertions.assertThat(diff.modified().getFirst().changedFacets())
                .contains("pathParam:id->userId", "queryParam:status", "response:200");

        Assertions.assertThat(diff.breakingChanges())
                .extracting(SpecDiffModels.BreakingChange::category)
                .contains("OPERATION_REMOVED", "PATH_PARAM_RENAMED", "NEW_REQUIRED_PARAMETER",
                        "NARROWED_REQUEST_CONSTRAINT", "REMOVED_RESPONSE_FIELD");
    }

    @Test
    void shouldDetectSecurityChangeAsModifiedFacet() {
        String baseYaml = """
                openapi: 3.0.3
                info: { title: Sec, version: "1.0.0" }
                paths:
                  /secret:
                    get:
                      responses:
                        '200': { description: OK }
                """;
        String targetYaml = """
                openapi: 3.0.3
                info: { title: Sec, version: "1.0.0" }
                security:
                  - bearerAuth: []
                components:
                  securitySchemes:
                    bearerAuth:
                      type: http
                      scheme: bearer
                paths:
                  /secret:
                    get:
                      responses:
                        '200': { description: OK }
                """;

        SpecDiffResult diff = OpenApiSpecDiff.diff("base.yml",
                OpenApiUtils.readOpenApiFromContents(baseYaml),
                OpenApiUtils.readOpenApiFromContents(targetYaml));

        Assertions.assertThat(diff.modified()).hasSize(1);
        Assertions.assertThat(diff.modified().getFirst().changedFacets()).contains("security");
    }

    @Test
    void shouldDetectTrailingSlashChangeAndExampleChangeWithoutFalseBreakingOnWidenedPattern() {
        String baseYaml = """
                openapi: 3.0.3
                info: { title: Edge, version: "1.0.0" }
                paths:
                  /items/:
                    get:
                      responses: { '200': { description: OK } }
                  /search:
                    get:
                      parameters:
                        - name: code
                          in: query
                          example: "ABC"
                          schema:
                            type: string
                            pattern: "^[A-Z]+$"
                      responses: { '200': { description: OK } }
                  /strict:
                    get:
                      parameters:
                        - name: code
                          in: query
                          schema:
                            type: string
                            pattern: "^[A-Za-z]+$"
                      responses: { '200': { description: OK } }
                """;
        String targetYaml = """
                openapi: 3.0.3
                info: { title: Edge, version: "1.0.0" }
                paths:
                  /items:
                    get:
                      responses: { '200': { description: OK } }
                  /search:
                    get:
                      parameters:
                        - name: code
                          in: query
                          example: "abc"
                          schema:
                            type: string
                            pattern: "^[A-Za-z]+$"
                      responses: { '200': { description: OK } }
                  /strict:
                    get:
                      parameters:
                        - name: code
                          in: query
                          schema:
                            type: string
                            pattern: "^[A-Z]+$"
                      responses: { '200': { description: OK } }
                """;

        SpecDiffResult diff = OpenApiSpecDiff.diff("base.yml",
                OpenApiUtils.readOpenApiFromContents(baseYaml),
                OpenApiUtils.readOpenApiFromContents(targetYaml));

        Assertions.assertThat(diff.removed()).extracting(SpecDiffModels.OperationChange::displayName)
                .containsExactly("GET /items/");
        Assertions.assertThat(diff.added()).extracting(SpecDiffModels.OperationChange::displayName)
                .containsExactly("GET /items");
        Assertions.assertThat(diff.modified()).extracting(SpecDiffModels.OperationChange::displayName)
                .containsExactlyInAnyOrder("GET /search", "GET /strict");

        Assertions.assertThat(diff.breakingChanges())
                .anyMatch(bc -> bc.category().equals("OPERATION_REMOVED") && bc.path().equals("/items/"))
                .anyMatch(bc -> bc.category().equals("NARROWED_REQUEST_CONSTRAINT") && bc.path().equals("/strict"))
                .noneMatch(bc -> bc.path().equals("/search"));

        String exampleOnlyTarget = baseYaml.replace("example: \"ABC\"", "example: \"XYZ\"");
        SpecDiffResult exampleDiff = OpenApiSpecDiff.diff("base.yml",
                OpenApiUtils.readOpenApiFromContents(baseYaml),
                OpenApiUtils.readOpenApiFromContents(exampleOnlyTarget));
        Assertions.assertThat(exampleDiff.modified()).extracting(SpecDiffModels.OperationChange::displayName)
                .containsExactly("GET /search");
        Assertions.assertThat(exampleDiff.breakingChanges()).isEmpty();
    }

    @Test
    void shouldNotConsumeCatsRandomOrFlagUniversalPatternsAndShouldDetectReorderedSchemaExamples() {
        com.endava.cats.util.CatsRandom.initRandom(999L);
        long expectedNext = com.endava.cats.util.CatsRandom.instance().nextLong();

        com.endava.cats.util.CatsRandom.initRandom(999L);
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed(null, "[\\s\\S]*")).isFalse();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed(null, "(?s).*")).isFalse();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed(null, "(?:a|[^a])*")).isFalse();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed(null, ".*")).isFalse();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed(null, "^.*$")).isTrue();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed("^[A-Z]+$", "^[A-Za-z]+$")).isFalse();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed(null, "^[A-Z]+$")).isTrue();
        long actualNext = com.endava.cats.util.CatsRandom.instance().nextLong();
        Assertions.assertThat(actualNext).isEqualTo(expectedNext);

        String base31 = """
                openapi: 3.1.0
                info: { title: ExamplesOrder, version: "1.0.0" }
                paths:
                  /tags:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema:
                              type: object
                              properties:
                                name:
                                  type: string
                                  examples: ["first", "second"]
                      responses: { '201': { description: Created } }
                """;
        String reordered31 = base31.replace("[\"first\", \"second\"]", "[\"second\", \"first\"]");
        SpecDiffResult diff = OpenApiSpecDiff.diff("base.yml",
                OpenApiUtils.readOpenApiFromContents(base31),
                OpenApiUtils.readOpenApiFromContents(reordered31));
        Assertions.assertThat(diff.modified()).extracting(SpecDiffModels.OperationChange::displayName)
                .containsExactly("POST /tags");
    }

    @Test
    void shouldResolveReferencedResponseHeadersAndExamplesAndRequestBodies() {
        OpenAPI before = specWithReusableComponents(false, "sample", false);
        OpenAPI after = specWithReusableComponents(true, "revised", true);

        SpecDiffResult diff = OpenApiSpecDiff.diff("base", before, after);

        Assertions.assertThat(diff.modified()).singleElement().satisfies(change ->
                Assertions.assertThat(change.changedFacets()).containsExactly("requestBody", "response:200"));
        Assertions.assertThat(diff.breakingChanges()).extracting(SpecDiffModels.BreakingChange::category)
                .containsExactly("NEW_REQUIRED_REQUEST_BODY");
    }

    @Test
    void shouldClassifyAContractWithNoPathsAsAddingAllOperationsFromTheTarget() {
        var target = new OpenAPI().path("/health", new PathItem().get(new Operation()));

        SpecDiffResult diff = OpenApiSpecDiff.diff("empty", new OpenAPI(), target);

        Assertions.assertThat(diff.added()).singleElement()
                .satisfies(change -> Assertions.assertThat(change.displayName()).isEqualTo("GET /health"));
        Assertions.assertThat(diff.breakingChanges()).isEmpty();
    }

    @Test
    void shouldDetectChangesToAPathLevelReferencedParameter() {
        OpenAPI before = specWithReusableParameter(false);
        OpenAPI after = specWithReusableParameter(true);

        SpecDiffResult diff = OpenApiSpecDiff.diff("base", before, after);

        Assertions.assertThat(diff.modified()).singleElement().satisfies(change ->
                Assertions.assertThat(change.changedFacets()).containsExactly("queryParam:locale"));
        Assertions.assertThat(diff.breakingChanges()).extracting(SpecDiffModels.BreakingChange::category)
                .containsExactly("NEW_REQUIRED_PARAMETER");
    }

    private static OpenAPI specWithReusableParameter(boolean required) {
        var parameter = new Parameter().name("locale").in("query").required(required).schema(new StringSchema());
        return new OpenAPI().components(new Components().addParameters("Locale", parameter))
                .path("/example", new PathItem().get(new Operation())
                        .addParametersItem(new Parameter().$ref("#/components/parameters/Locale")));
    }

    private static OpenAPI specWithReusableComponents(boolean requiredHeader, String exampleValue, boolean requiredBody) {
        var media = new MediaType().schema(new StringSchema())
                .addExamples("example", new Example().$ref("#/components/examples/Sample"))
                .addExamples("inline", new Example().value("unchanged"));
        var components = new Components()
                .addRequestBodies("Input", new RequestBody().required(requiredBody)
                        .content(new Content().addMediaType("text/plain", new MediaType().schema(new StringSchema()))))
                .addResponses("Output", new ApiResponse()
                        .addHeaderObject("X-Example", new Header().$ref("#/components/headers/ExampleHeader"))
                        .addHeaderObject("X-Inline", new Header().schema(new StringSchema()))
                        .content(new Content().addMediaType("text/plain", media)))
                .addHeaders("ExampleHeader", new Header().required(requiredHeader).schema(new StringSchema()))
                .addExamples("Sample", new Example().value(exampleValue));
        var operation = new Operation().requestBody(new RequestBody().$ref("#/components/requestBodies/Input"))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().$ref("#/components/responses/Output")));
        return new OpenAPI().components(components).path("/example", new PathItem().post(operation));
    }
}
