package com.endava.cats.command.triage;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.openapi.overlay.OpenApiOverlayApplier;
import com.endava.cats.openapi.overlay.OverlayApplyResult;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class ContractDriftDetectorTest {
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());

    @Test
    void shouldOnlyProposeObservedWireStatusesWhenTheBodyRemapsTheResult() {
        OpenAPI spec = new OpenAPI().paths(new Paths().addPathItem("/pets",
                new PathItem().get(new Operation().responses(
                        new ApiResponses().addApiResponse("200", new ApiResponse().description("OK"))))));
        ContractDriftDetector detector = new ContractDriftDetector(spec);
        TriageTestCase envelope = mappedResponse(200, 422);
        detector.observe(envelope);

        Assertions.assertThat(detector.isUndocumented(envelope)).isFalse();
        Assertions.assertThat(detector.renderPatch()).contains("actions: []");

        TriageTestCase undocumented = mappedResponse(201, 200);
        detector.observe(undocumented);
        Assertions.assertThat(detector.isUndocumented(undocumented)).isTrue();
        Assertions.assertThat(detector.renderPatch()).contains("201").doesNotContain("422");
        Assertions.assertThat(undocumented.statusCode()).isEqualTo(200);
    }

    private static TriageTestCase mappedResponse(int wire, int effective) {
        TriageTestCase observation = testCase("/pets", "GET", effective, "Undocumented response code");
        observation.testCase().setResponse(CatsResponse.builder().responseCode(effective)
                .wireResponseCode(wire).statusMappedFrom("code").build());
        return observation;
    }

    @Test
    void shouldRenderValidOpenApiOverlay100ForObservedUndocumentedCodes() throws Exception {
        OpenAPI spec = new OpenAPI().paths(new Paths().addPathItem("/pets",
                new PathItem().get(new Operation().responses(
                        new ApiResponses().addApiResponse("200", new ApiResponse().description("OK"))))));

        ContractDriftDetector detector = new ContractDriftDetector(spec);
        detector.observe(testCase("/pets", "GET", 404, "Undocumented response code"));
        detector.observe(testCase("/pets", "GET", 422, "Undocumented response code"));
        detector.observe(testCase("/pets", "GET", 200, "All good"));
        detector.observe(testCase("/pets", "GET", 500, "Server crash"));
        detector.observe(testCase("/pets", "DIFF", 405, "Method not allowed"));

        String rendered = detector.renderPatch();
        Assertions.assertThat(rendered).contains("overlay: \"1.0.0\"", "version: \"1.0.0\"");
        JsonNode root = YAML_MAPPER.readTree(rendered);

        Assertions.assertThat(root.get("overlay").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("info").get("title").asText()).isEqualTo("CATS contract drift overlay");
        Assertions.assertThat(root.get("info").get("version").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("actions")).hasSize(1);

        JsonNode action = root.get("actions").get(0);
        Assertions.assertThat(action.get("target").asText()).isEqualTo("$.paths['/pets'].get.responses");
        Assertions.assertThat(action.get("description").asText()).isEqualTo("Document observed status codes for GET /pets");
        Assertions.assertThat(action.get("update").get("404").get("description").asText()).isEqualTo("Not Found");
        Assertions.assertThat(action.get("update").get("422").get("description").asText()).isEqualTo("Unprocessable Entity");
        Assertions.assertThat(action.get("update").has("200")).isFalse();
        Assertions.assertThat(action.get("update").has("500")).isFalse();
    }

    @Test
    void shouldRenderValidEmptyOpenApiOverlay100WhenNoDriftDetected() throws Exception {
        ContractDriftDetector detector = new ContractDriftDetector(null);

        String rendered = detector.renderPatch();
        Assertions.assertThat(rendered).contains("# No undocumented status codes detected");

        JsonNode root = YAML_MAPPER.readTree(rendered);
        Assertions.assertThat(root.get("overlay").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("info").get("title").asText()).isEqualTo("CATS contract drift overlay");
        Assertions.assertThat(root.get("info").get("version").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("actions").isArray()).isTrue();
        Assertions.assertThat(root.get("actions")).isEmpty();
    }

    @Test
    void shouldEscapeSingleQuotesBackslashesAndNewlinesInJsonPathTarget() throws Exception {
        ContractDriftDetector detector = new ContractDriftDetector(null);
        detector.observe(testCase("/o'hara\\v1/\"items\"\r\n/{id}", "POST", 409, "Undocumented response code"));

        String rendered = detector.renderPatch();
        JsonNode root = YAML_MAPPER.readTree(rendered);

        Assertions.assertThat(root.get("overlay").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("actions")).hasSize(1);
        JsonNode action = root.get("actions").get(0);
        Assertions.assertThat(action.get("target").asText())
                .isEqualTo("$.paths['/o\\'hara\\\\v1/\"items\"\\r\\n/{id}'].post.responses");
        Assertions.assertThat(action.get("update").get("409").get("description").asText()).isEqualTo("Conflict");
    }

    @Test
    void shouldEmitContentTypeAndResponseFieldOverlayAndRoundTripCleanly(@TempDir Path tempDir) throws Exception {
        String specYaml = """
                openapi: 3.0.3
                info: { title: Pets, version: "1.0.0" }
                paths:
                  /pets:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                $ref: '#/components/schemas/Pet'
                        '400':
                          description: Bad Request
                components:
                  schemas:
                    Pet:
                      type: object
                      properties:
                        id: { type: integer }
                """;
        Path specFile = tempDir.resolve("openapi.yml");
        Files.writeString(specFile, specYaml);
        OpenAPI spec = OpenApiUtils.readOpenApi(specFile.toString());

        ContractDriftDetector detector = new ContractDriftDetector(spec, true);
        detector.observe(testCaseWithResponse("/pets", "GET", 200, "application/json; charset=UTF-8",
                "{\"id\":1,\"nickname\":\"Rex\",\"vaccinated\":true}"));
        detector.observe(testCaseWithResponse("/pets", "GET", 200, "application/vnd.pets+json", "{}"));
        detector.observe(testCaseWithResponse("/pets", "GET", 400, "application/problem+json", "{\"title\":\"Bad\"}"));
        detector.observe(testCaseWithResponse("/pets", "GET", 422, "application/json", "{\"error\":\"invalid\"}"));

        String patchYaml = detector.renderPatch();
        Path patchFile = tempDir.resolve("drift.overlay.yml");
        Files.writeString(patchFile, patchYaml);

        JsonNode patchRoot = YAML_MAPPER.readTree(patchYaml);
        Assertions.assertThat(patchRoot.get("actions")).hasSize(4);

        OverlayApplyResult applied = OpenApiOverlayApplier.apply(YAML_MAPPER.readTree(specYaml), List.of(patchFile.toFile()), true);
        Assertions.assertThat(applied.zeroMatchWarnings()).isEmpty();
        Assertions.assertThat(applied.targetsMatched()).isEqualTo(4);

        OpenAPI overlaid = OpenApiUtils.readOpenApi(specFile.toString(), List.of(patchFile.toFile()), true);
        Assertions.assertThat(overlaid.getPaths().get("/pets").getGet().getResponses()).containsKeys("200", "400", "422");
        Assertions.assertThat(overlaid.getPaths().get("/pets").getGet().getResponses().get("200").getContent())
                .containsKeys("application/json", "application/vnd.pets+json");
        Assertions.assertThat(overlaid.getPaths().get("/pets").getGet().getResponses().get("400").getContent())
                .containsKey("application/problem+json");
        Assertions.assertThat(overlaid.getComponents().getSchemas().get("Pet").getProperties())
                .containsKeys("id", "nickname", "vaccinated");

        ContractDriftDetector recheck = new ContractDriftDetector(overlaid, true);
        recheck.observe(testCaseWithResponse("/pets", "GET", 200, "application/vnd.pets+json", "{}"));
        recheck.observe(testCaseWithResponse("/pets", "GET", 400, "application/problem+json", "{}"));
        recheck.observe(testCaseWithResponse("/pets", "GET", 422, "application/json", "{}"));
        recheck.observe(testCaseWithResponse("/pets", "GET", 200, "application/json", "{\"id\":1,\"nickname\":\"Rex\",\"vaccinated\":true}"));
        Assertions.assertThat(YAML_MAPPER.readTree(recheck.renderPatch()).get("actions")).isEmpty();
    }

    @Test
    void shouldTargetComponentResponseRefAndNotMisassignUnmatchedMediaTypeFields(@TempDir Path tempDir) throws Exception {
        String specYaml = """
                openapi: 3.0.3
                info: { title: Reusable, version: "1.0.0" }
                paths:
                  /pets:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                $ref: '#/components/schemas/Pet'
                        '400':
                          $ref: '#/components/responses/BadRequest'
                components:
                  responses:
                    BadRequest:
                      description: Bad Request
                      content:
                        application/json:
                          schema:
                            type: object
                  schemas:
                    Pet:
                      type: object
                      properties:
                        id: { type: integer }
                """;
        Path specFile = tempDir.resolve("reusable.yml");
        Files.writeString(specFile, specYaml);
        OpenAPI spec = OpenApiUtils.readOpenApi(specFile.toString());
        var responseRefs = OpenApiUtils.readComponentResponseRefs(specFile.toString());

        ContractDriftDetector detector = new ContractDriftDetector(spec, true, responseRefs);
        detector.observe(testCaseWithResponse("/pets", "GET", 400, "application/problem+json", "{\"title\":\"Bad\"}"));
        detector.observe(testCaseWithResponse("/pets", "GET", 200, "application/vnd.v2+json", "{\"v2OnlyField\":\"x\"}"));

        String patchYaml = detector.renderPatch();
        Path patchFile = tempDir.resolve("reusable-drift.overlay.yml");
        Files.writeString(patchFile, patchYaml);

        JsonNode patchRoot = YAML_MAPPER.readTree(patchYaml);
        List<String> targets = new java.util.ArrayList<>();
        patchRoot.get("actions").forEach(a -> targets.add(a.get("target").asText()));
        Assertions.assertThat(targets)
                .contains("$.components.responses['BadRequest'].content")
                .doesNotContain("$.components.schemas['Pet'].properties");

        OpenAPI overlaid = OpenApiUtils.readOpenApi(specFile.toString(), List.of(patchFile.toFile()), true);
        Assertions.assertThat(overlaid.getComponents().getResponses().get("BadRequest").getContent())
                .containsKeys("application/json", "application/problem+json");
        Assertions.assertThat(overlaid.getComponents().getSchemas().get("Pet").getProperties())
                .doesNotContainKey("v2OnlyField");

        ContractDriftDetector recheck = new ContractDriftDetector(overlaid, true, responseRefs);
        recheck.observe(testCaseWithResponse("/pets", "GET", 400, "application/problem+json", "{\"title\":\"Bad\"}"));
        Assertions.assertThat(YAML_MAPPER.readTree(recheck.renderPatch()).get("actions")).isEmpty();
    }

    @Test
    void shouldRoundTripInlineResponseSchemaFieldsWithoutSyntheticInlineComponentRef(@TempDir Path tempDir) throws Exception {
        String specYaml = """
                openapi: 3.0.3
                info: { title: InlineResp, version: "1.0.0" }
                paths:
                  /items:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  id: { type: integer }
                """;
        Path specFile = tempDir.resolve("inline.yml");
        Files.writeString(specFile, specYaml);
        OpenAPI spec = OpenApiUtils.readOpenApi(specFile.toString());
        var responseRefs = OpenApiUtils.readComponentResponseRefs(specFile.toString());
        var declaredSchemas = OpenApiUtils.readDeclaredComponentSchemas(specFile.toString());

        ContractDriftDetector detector = new ContractDriftDetector(spec, true, responseRefs, declaredSchemas);
        detector.observe(testCaseWithResponse("/items", "GET", 200, "application/json",
                "{\"id\":1,\"extraTag\":\"gold\",\"labels\":[\"a\",\"b\"],\"optional\":null}"));

        String patchYaml = detector.renderPatch();
        Path patchFile = tempDir.resolve("inline-drift.overlay.yml");
        Files.writeString(patchFile, patchYaml);

        JsonNode patchRoot = YAML_MAPPER.readTree(patchYaml);
        Assertions.assertThat(patchRoot.get("actions")).hasSize(1);
        JsonNode updateNode = patchRoot.get("actions").get(0).get("update");
        Assertions.assertThat(patchRoot.get("actions").get(0).get("target").asText())
                .isEqualTo("$.paths['/items'].get.responses['200'].content['application/json'].schema.properties");
        Assertions.assertThat(updateNode.get("labels").has("items")).isTrue();
        Assertions.assertThat(updateNode.get("optional").isObject()).isTrue();
        Assertions.assertThat(updateNode.get("optional").has("type")).isFalse();

        var parseResult = OpenApiUtils.readAsParseResult(specFile.toString(), List.of(patchFile.toFile()), true);
        Assertions.assertThat(parseResult.getSwaggerParseResult().getMessages()).isEmpty();

        OpenAPI overlaid = parseResult.getSwaggerParseResult().getOpenAPI();
        ContractDriftDetector recheck = new ContractDriftDetector(overlaid, true, responseRefs, declaredSchemas);
        recheck.observe(testCaseWithResponse("/items", "GET", 200, "application/json",
                "{\"id\":1,\"extraTag\":\"gold\",\"labels\":[\"a\",\"b\"],\"optional\":null}"));
        Assertions.assertThat(YAML_MAPPER.readTree(recheck.renderPatch()).get("actions")).isEmpty();
    }

    @Test
    void shouldMergeCompatibleObservationsAcrossWildcardResponsesAndLeaveMixedFieldsUntyped() throws Exception {
        OpenAPI spec = OpenApiUtils.readOpenApiFromContents("""
                openapi: 3.0.3
                info: { title: Items, version: "1.0" }
                paths:
                  /items:
                    get:
                      responses:
                        '2XX':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  id: { type: integer }
                        default: { description: Error }
                """);
        ContractDriftDetector detector = new ContractDriftDetector(spec, true);
        detector.observe(testCaseWithResponse("/items", "GET", 201, null,
                """
                {"id":1,"total":3,"mixed":5,"maybe":null,"object":{},"list":[],"stable":false}
                """));
        detector.observe(testCaseWithResponse("/items", "GET", 202, null,
                """
                {"id":2,"total":3.5,"mixed":"unknown","maybe":"later","stable":true}
                """));

        JsonNode actions = YAML_MAPPER.readTree(detector.renderPatch()).get("actions");

        Assertions.assertThat(actions).hasSize(1);
        JsonNode action = actions.get(0);
        Assertions.assertThat(action.get("target").asText()).contains("responses['2XX']");
        JsonNode update = action.get("update");
        Assertions.assertThat(update.at("/total/type").asText()).isEqualTo("number");
        Assertions.assertThat(update.at("/object/type").asText()).isEqualTo("object");
        Assertions.assertThat(update.at("/list/type").asText()).isEqualTo("array");
        Assertions.assertThat(update.at("/stable/type").asText()).isEqualTo("boolean");
        Assertions.assertThat(update.get("mixed").isEmpty()).isTrue();
        Assertions.assertThat(update.get("maybe").isEmpty()).isTrue();
    }

    private static TriageTestCase testCaseWithResponse(String path, String method, int status, String contentType, String body) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setContractPath(path);
        tc.setPath(path);
        tc.setResult("warn");
        tc.setResultReason("Undocumented response code");
        tc.setRequest(CatsRequest.builder().httpMethod(method).url("http://localhost:8080" + path).build());
        tc.setResponse(CatsResponse.builder().responseCode(status).responseContentType(contentType).body(body).build());
        return new TriageTestCase(1, tc);
    }

    private static TriageTestCase testCase(String path, String method, int status, String reason) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setContractPath(path);
        tc.setPath(path);
        tc.setResult("warn");
        tc.setResultReason(reason);
        tc.setRequest(CatsRequest.builder().httpMethod(method).url("http://localhost:8080" + path).build());
        tc.setResponse(CatsResponse.builder().responseCode(status).body("{}").build());
        return new TriageTestCase(1, tc);
    }
}
