package com.endava.cats.openapi.overlay;

import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class OpenApiOverlayApplierTest {
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());

    @TempDir
    Path tempDir;

    @Test
    void shouldDeepMergeObjectsAppendArraysAndRemoveInDescendingIndexOrder() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("""
                openapi: 3.0.3
                info:
                  title: Petstore
                  version: 1.0.0
                servers:
                  - url: https://prod.example.com
                paths:
                  /pets:
                    get:
                      tags: [keep0, drop1, keep2, drop3]
                      responses:
                        '200':
                          description: OK
                components:
                  schemas:
                    Pet:
                      type: object
                      properties:
                        name:
                          type: string
                          minLength: 1
                        age:
                          type: integer
                """);

        Path overlay = tempDir.resolve("changes.overlay.yml");
        Files.writeString(overlay, """
                overlay: "1.0.0"
                info:
                  title: Test overlay
                  version: "1.0.0"
                actions:
                  - target: $.components.schemas.Pet.properties.name
                    description: Add realistic example and tighter maxLength
                    update:
                      example: "Fido"
                      maxLength: 40
                  - target: $.servers
                    description: Append staging server
                    update:
                      - url: https://staging.example.com
                  - target: "$.paths['/pets'].get.tags[1,3]"
                    description: Remove dropped tags by index
                    remove: true
                  - target: "$.paths['/pets'].get.responses"
                    description: Document observed 404
                    update:
                      '404':
                        description: Not Found
                """);

        OverlayApplyResult result = OpenApiOverlayApplier.apply(base, List.of(overlay.toFile()), true);

        Assertions.assertThat(result.overlaysApplied()).isEqualTo(1);
        Assertions.assertThat(result.actionsProcessed()).isEqualTo(4);
        Assertions.assertThat(result.targetsMatched()).isEqualTo(5);
        Assertions.assertThat(result.zeroMatchWarnings()).isEmpty();

        JsonNode doc = result.document();
        JsonNode nameProp = doc.at("/components/schemas/Pet/properties/name");
        Assertions.assertThat(nameProp.get("type").asText()).isEqualTo("string");
        Assertions.assertThat(nameProp.get("minLength").asInt()).isEqualTo(1);
        Assertions.assertThat(nameProp.get("maxLength").asInt()).isEqualTo(40);
        Assertions.assertThat(nameProp.get("example").asText()).isEqualTo("Fido");
        Assertions.assertThat(doc.at("/components/schemas/Pet/properties/age/type").asText()).isEqualTo("integer");

        Assertions.assertThat(doc.get("servers")).hasSize(2);
        Assertions.assertThat(doc.at("/servers/1/url").asText()).isEqualTo("https://staging.example.com");

        JsonNode tags = doc.at("/paths/~1pets/get/tags");
        Assertions.assertThat(tags).hasSize(2);
        Assertions.assertThat(tags.get(0).asText()).isEqualTo("keep0");
        Assertions.assertThat(tags.get(1).asText()).isEqualTo("keep2");

        Assertions.assertThat(doc.at("/paths/~1pets/get/responses/404/description").asText()).isEqualTo("Not Found");
        Assertions.assertThat(doc.at("/paths/~1pets/get/responses/200/description").asText()).isEqualTo("OK");
        Assertions.assertThat(base.at("/paths/~1pets/get/responses/404").isMissingNode()).isTrue();
    }

    @Test
    void shouldWarnOnZeroMatchesByDefaultAndFailInStrictMode() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("""
                openapi: 3.0.3
                info:
                  title: API
                  version: 1.0.0
                paths: {}
                """);
        Path overlay = tempDir.resolve("missing-target.overlay.yml");
        Files.writeString(overlay, """
                overlay: "1.1.0"
                info:
                  title: Missing target
                  version: "1.0.0"
                actions:
                  - target: "$.paths['/does-not-exist'].get"
                    update:
                      summary: Never matches
                """);

        OverlayApplyResult lenient = OpenApiOverlayApplier.apply(base, List.of(overlay.toFile()), false);
        Assertions.assertThat(lenient.targetsMatched()).isZero();
        Assertions.assertThat(lenient.zeroMatchWarnings()).hasSize(1);
        Assertions.assertThat(lenient.zeroMatchWarnings().getFirst()).contains("action[0]", "/does-not-exist");

        var overlays = List.of(overlay.toFile());
        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(base, overlays, true))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("action[0]")
                .hasMessageContaining("/does-not-exist");
    }

    @Test
    void shouldApplyMultipleOverlaysSequentiallyInSuppliedOrder() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("""
                openapi: 3.0.3
                info:
                  title: API
                  version: 1.0.0
                paths:
                  /items:
                    get:
                      summary: Base
                """);
        Path first = tempDir.resolve("01.overlay.yml");
        Path second = tempDir.resolve("02.overlay.yml");
        Files.writeString(first, """
                overlay: "1.0.0"
                info: { title: First, version: "1.0.0" }
                actions:
                  - target: "$.paths['/items'].get.summary"
                    update: "First"
                """);
        Files.writeString(second, """
                overlay: "1.0.0"
                info: { title: Second, version: "1.0.0" }
                actions:
                  - target: "$.paths['/items'].get.summary"
                    update: "Second"
                """);

        OverlayApplyResult result = OpenApiOverlayApplier.apply(base, List.of(first.toFile(), second.toFile()), true);
        Assertions.assertThat(result.overlaysApplied()).isEqualTo(2);
        Assertions.assertThat(result.document().at("/paths/~1items/get/summary").asText()).isEqualTo("Second");
    }

    @Test
    void shouldHandleSpecialCharactersInPathKeysAndObjectRemoval() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("""
                openapi: 3.0.3
                info:
                  title: Special
                  version: 1.0.0
                paths:
                  "/o'hara\\\\v1/{id}":
                    post:
                      deprecated: true
                      responses:
                        '200':
                          description: OK
                """);
        Path overlay = tempDir.resolve("special.overlay.yml");
        Files.writeString(overlay, """
                overlay: "1.0.0"
                info: { title: Special, version: "1.0.0" }
                actions:
                  - target: "$.paths['/o\\\\'hara\\\\\\\\v1/{id}'].post.responses"
                    update:
                      '409':
                        description: Conflict
                  - target: "$.paths['/o\\\\'hara\\\\\\\\v1/{id}'].post.deprecated"
                    remove: true
                """);

        OverlayApplyResult result = OpenApiOverlayApplier.apply(base, List.of(overlay.toFile()), true);
        JsonNode post = result.document().get("paths").get("/o'hara\\v1/{id}").get("post");
        Assertions.assertThat(post.has("deprecated")).isFalse();
        Assertions.assertThat(post.get("responses").get("409").get("description").asText()).isEqualTo("Conflict");
    }

    @Test
    void shouldSupportOverlay11CopyActionAndRejectInvalidCopyOrNoOpActions() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("""
                openapi: 3.0.3
                info: { title: CopyTest, version: "1.0.0" }
                paths:
                  /source:
                    get:
                      responses:
                        '400':
                          description: Shared Bad Request
                  /target:
                    get:
                      responses:
                        '200':
                          description: OK
                """);
        Path copyOverlay = tempDir.resolve("copy-11.overlay.yml");
        Files.writeString(copyOverlay, """
                overlay: "1.1.0"
                info: { title: Copy response, version: "1.0.0" }
                actions:
                  - target: "$.paths['/target'].get.responses"
                    copy: "$.paths['/source'].get.responses"
                """);

        OverlayApplyResult copied = OpenApiOverlayApplier.apply(base, List.of(copyOverlay.toFile()), true);
        Assertions.assertThat(copied.targetsMatched()).isEqualTo(1);
        Assertions.assertThat(copied.document().at("/paths/~1target/get/responses/400/description").asText())
                .isEqualTo("Shared Bad Request");
        Assertions.assertThat(copied.document().at("/paths/~1target/get/responses/200/description").asText())
                .isEqualTo("OK");

        Path copyIn10 = tempDir.resolve("copy-10.overlay.yml");
        Files.writeString(copyIn10, """
                overlay: "1.0.0"
                info: { title: Invalid 1.0 copy, version: "1.0.0" }
                actions:
                  - target: "$.paths['/target'].get.responses"
                    copy: "$.paths['/source'].get.responses"
                """);
        var overlays = List.of(copyIn10.toFile());
        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(base, overlays, true))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("1.1.x");

        Path emptyAction = tempDir.resolve("noop.overlay.yml");
        Files.writeString(emptyAction, """
                overlay: "1.1.0"
                info: { title: Empty action, version: "1.0.0" }
                actions:
                  - target: "$.info"
                """);
        var emptyOverlays = List.of(emptyAction.toFile());
        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(base, emptyOverlays, true))
                .isInstanceOf(CatsUsageException.class);
    }

    @Test
    void shouldConcatenateNestedArraysDuringStructuredObjectMerge() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("""
                openapi: 3.0.3
                info: { title: NestedArrays, version: "1.0.0" }
                paths:
                  /pets:
                    get:
                      tags: ["first"]
                      responses: { '200': { description: OK } }
                """);
        Path mergeOverlay = tempDir.resolve("merge-nested-arrays.overlay.yml");
        Files.writeString(mergeOverlay, """
                overlay: "1.1.0"
                info: { title: Append nested tag, version: "1.0.0" }
                actions:
                  - target: "$.paths['/pets'].get"
                    update:
                      tags: ["second"]
                """);

        OverlayApplyResult result = OpenApiOverlayApplier.apply(base, List.of(mergeOverlay.toFile()), true);
        JsonNode tags = result.document().at("/paths/~1pets/get/tags");
        Assertions.assertThat(tags).hasSize(2);
        Assertions.assertThat(tags.get(0).asText()).isEqualTo("first");
        Assertions.assertThat(tags.get(1).asText()).isEqualTo("second");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "overlay: 2.0.0\nactions: []",
            "info: { title: Missing version }\nactions: []",
            "overlay: '1.0.0'\nactions: not-an-array",
            "overlay: '1.0.0'\nactions:\n  - update: { a: 1 }",
            "overlay: '1.0.0'\nactions:\n  - target: '$['\n    update: { a: 1 }",
            "overlay: '1.0.0'\nactions:\n  - target: '$.info'\n    remove: 'yes'"
    })
    void shouldRejectMalformedOverlaysWithUsageException(String overlayYaml) throws Exception {
        JsonNode base = YAML_MAPPER.readTree("openapi: 3.0.3\ninfo: { title: A, version: '1' }\npaths: {}\n");
        Path bad = tempDir.resolve("bad.overlay.yml");
        Files.writeString(bad, overlayYaml);

        var overlays = List.of(bad.toFile());
        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(base, overlays, false))
                .isInstanceOf(CatsUsageException.class);
    }

    @Test
    void shouldApplyOverlaySafelyToMultiFileExternalRefAndSwagger20Specs() throws Exception {
        Path externalSchema = tempDir.resolve("pet.yml");
        Files.writeString(externalSchema, """
                type: object
                properties:
                  name:
                    type: string
                """);
        Path multiFileSpec = tempDir.resolve("main.yml");
        Files.writeString(multiFileSpec, """
                openapi: 3.0.3
                info:
                  title: MultiFile
                  version: 1.0.0
                paths:
                  /pets:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema:
                              $ref: './pet.yml'
                      responses:
                        '201':
                          description: Created
                """);
        Path overlay = tempDir.resolve("overlay.yml");
        Files.writeString(overlay, """
                overlay: "1.0.0"
                info: { title: Add 422, version: "1.0.0" }
                actions:
                  - target: "$.paths['/pets'].post.responses"
                    update:
                      '422':
                        description: Unprocessable Entity
                """);

        OpenAPI resolved = OpenApiUtils.readOpenApi(multiFileSpec.toString(), List.of(overlay.toFile()), true);
        Assertions.assertThat(resolved).isNotNull();
        Assertions.assertThat(resolved.getPaths().get("/pets").getPost().getResponses()).containsKeys("201", "422");
        Assertions.assertThat(resolved.getPaths().get("/pets").getPost().getRequestBody().getContent()
                .get("application/json").getSchema()).isNotNull();

        Path swagger20 = tempDir.resolve("swagger20.yml");
        Files.writeString(swagger20, """
                swagger: "2.0"
                info:
                  title: Legacy
                  version: 1.0.0
                paths:
                  /pets:
                    post:
                      responses:
                        '201':
                          description: Created
                """);
        OpenAPI upgraded = OpenApiUtils.readOpenApi(swagger20.toString(), List.of(overlay.toFile()), true);
        Assertions.assertThat(upgraded).isNotNull();
        Assertions.assertThat(upgraded.getPaths().get("/pets").getPost().getResponses()).containsKeys("201", "422");
    }

    @Test
    void shouldApplyRootUpdatesAndReplaceIndividualArrayEntries() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("{info: {title: Before}, values: [old], keep: true}");
        Path overlay = tempDir.resolve("root-and-array.yml");
        Files.writeString(overlay, """
                overlay: "1.1.0"
                actions:
                  - target: "$"
                    update: {info: {title: After}}
                  - target: "$.values[0]"
                    update: replacement
                  - target: "$.values"
                    update: added
                  - target: "$"
                    remove: true
                """);

        OverlayApplyResult result = OpenApiOverlayApplier.apply(base, List.of(overlay.toFile()), true);

        Assertions.assertThat(result.document()).isEqualTo(
                YAML_MAPPER.readTree("{info: {title: After}, values: [replacement, added], keep: true}"));
        Assertions.assertThat(result.targetsMatched()).isEqualTo(3);
        Assertions.assertThat(base.at("/values/0").asText()).isEqualTo("old");
    }

    @Test
    void shouldRequireExactlyOneCopySourceAndWarnWhenMissingInLenientMode() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("{source: [first, second], target: current}");
        Path overlay = tempDir.resolve("copy-source.yml");
        String action = """
                overlay: "1.1.0"
                actions:
                  - target: "$.target"
                    copy: "%s"
                """;
        Files.writeString(overlay, action.formatted("$.missing"));
        var overlays = List.of(overlay.toFile());

        OverlayApplyResult lenient = OpenApiOverlayApplier.apply(base, overlays, false);
        Assertions.assertThat(lenient.document()).isEqualTo(base);
        Assertions.assertThat(lenient.zeroMatchWarnings()).singleElement().asString().contains("source matched 0 nodes");
        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(base, overlays, true))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("source matched 0 nodes");

        Files.writeString(overlay, action.formatted("$.source[*]"));
        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(base, overlays, false))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("expected a single node");
    }

    @Test
    void shouldRequireObjectBaseAndResolveAnEmptyOverlayListWithoutCopyingIt() {
        JsonNode base = JsonNodeFactory.instance.objectNode();
        var nonObject = JsonNodeFactory.instance.arrayNode();
        Assertions.assertThat(OpenApiOverlayApplier.apply(base, null, true).document()).isSameAs(base);
        Assertions.assertThat(OpenApiOverlayApplier.apply(base, List.of(), true).actionsProcessed()).isZero();
        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(null, null, true))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("non-object OpenAPI document");
        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(nonObject, null, true))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("non-object OpenAPI document");
        Assertions.assertThat(new OverlayApplyResult(base, 0, 0, 0, null).zeroMatchWarnings()).isEmpty();
    }

    @Test
    void shouldReplaceRootWithScalarAndAppendAnArrayThroughALaterRootAction() throws Exception {
        JsonNode base = YAML_MAPPER.readTree("{title: before}");
        Path scalar = tempDir.resolve("scalar.json");
        Files.writeString(scalar, """
                {"overlay":"1.1.0","actions":[{"target":"$","update":"done"}]}
                """);
        Path array = tempDir.resolve("array.json");
        Files.writeString(array, """
                {"overlay":"1.1.0","actions":[{"target":"$","update":["first"]},{"target":"$","update":["second"]}]}
                """);

        Assertions.assertThat(OpenApiOverlayApplier.apply(base, List.of(scalar.toFile()), true).document().asText())
                .isEqualTo("done");
        Assertions.assertThat(OpenApiOverlayApplier.apply(base, List.of(array.toFile()), true).document())
                .isEqualTo(YAML_MAPPER.readTree("[first, second]"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            [] | root must be a YAML/JSON object
            overlay: [ | Failed to parse OpenAPI overlay
            {overlay: 1.1, actions: []} | unsupported or missing
            {overlay: '1.1.0', actions: [false]} | must be an object
            {overlay: '1.1.0', actions: [{target: '', update: 1}]} | requires a non-empty string
            {overlay: '1.1.0', actions: [{target: '$', copy: ''}]} | must be a non-empty JSONPath
            {overlay: '1.1.0', actions: [{target: '$', copy: '$.info', update: {}}]} | cannot specify both
            """)
    void shouldExplainInvalidOverlayDocuments(String contents, String message) throws Exception {
        JsonNode base = JsonNodeFactory.instance.objectNode();
        Path overlay = Files.writeString(tempDir.resolve("invalid.yml"), "---\n" + contents);
        var files = List.of(overlay.toFile());

        Assertions.assertThatThrownBy(() -> OpenApiOverlayApplier.apply(base, files, true))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining(message);
    }
}
