package com.endava.cats.openapi.diff;

import com.endava.cats.openapi.diff.SpecDiffModels.ChangeType;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffResult;
import com.endava.cats.util.OpenApiUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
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
}
