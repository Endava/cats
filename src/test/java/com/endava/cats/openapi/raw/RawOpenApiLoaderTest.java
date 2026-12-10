package com.endava.cats.openapi.raw;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class RawOpenApiLoaderTest {

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @CsvSource({
            "3.0.1, true, false, false",
            "3.0.3, true, false, false",
            "3.1.0, false, true, false",
            "2.0, false, false, true"
    })
    void shouldDetectSpecVersionsFromContent(String version, boolean is30, boolean is31Plus, boolean is20) {
        String key = version.startsWith("2.") ? "swagger" : "openapi";
        String yaml = "%s: \"%s\"\npaths: {}\n".formatted(key, version);

        RawOpenApiDocument doc = RawOpenApiLoader.loadFromContent(yaml).orElseThrow();

        assertThat(doc.openApiVersion()).isEqualTo(version);
        assertThat(doc.isOpenApi30()).isEqualTo(is30);
        assertThat(doc.isOpenApi31OrHigher()).isEqualTo(is31Plus);
        assertThat(doc.isSwagger20()).isEqualTo(is20);
    }

    @Test
    void shouldPreserveRefSiblingsAndSingleItemAllOfInRawAst() {
        String yaml = """
                openapi: 3.0.1
                components:
                  schemas:
                    Target:
                      type: string
                    WithSibling:
                      $ref: '#/components/schemas/Target'
                      description: sibling kept in raw AST
                    SingleAllOf:
                      allOf:
                        - $ref: '#/components/schemas/Target'
                """;

        RawOpenApiDocument doc = RawOpenApiLoader.loadFromContent(yaml).orElseThrow();
        JsonNode withSibling = RawOpenApiDocument.resolvePointer(doc.root(), "/components/schemas/WithSibling");
        JsonNode singleAllOf = RawOpenApiDocument.resolvePointer(doc.root(), "/components/schemas/SingleAllOf");

        assertThat(withSibling.get("$ref").asText()).isEqualTo("#/components/schemas/Target");
        assertThat(withSibling.get("description").asText()).isEqualTo("sibling kept in raw AST");
        assertThat(singleAllOf.get("allOf")).hasSize(1);
    }

    @Test
    void shouldLoadMultiFileGraphHandleCyclesAndRecordMissingFiles() throws IOException {
        Path schemasDir = Files.createDirectories(tempDir.resolve("components/schemas"));
        Path root = tempDir.resolve("api.yaml");
        Path common = schemasDir.resolve("common.yaml");
        Path cycle = schemasDir.resolve("cycle.yaml");

        Files.writeString(root, """
                openapi: 3.0.3
                paths:
                  /pets/{id}:
                    get:
                      responses:
                        '200':
                          content:
                            application/json:
                              schema:
                                $ref: './components/schemas/common.yaml#/Pet'
                components:
                  schemas:
                    BrokenFileRef:
                      $ref: './components/schemas/missing.yaml#/Ghost'
                    BrokenLocalRef:
                      $ref: '#/components/schemas/DoesNotExist'
                """, StandardCharsets.UTF_8);

        Files.writeString(common, """
                Pet:
                  type: object
                  properties:
                    owner:
                      $ref: './cycle.yaml#/Owner'
                """, StandardCharsets.UTF_8);

        Files.writeString(cycle, """
                Owner:
                  type: object
                  properties:
                    pet:
                      $ref: './common.yaml#/Pet'
                """, StandardCharsets.UTF_8);

        RawOpenApiDocument doc = RawOpenApiLoader.load(root.toString()).orElseThrow();

        assertThat(doc.documents()).hasSize(3);
        assertThat(doc.missingFiles()).containsExactly(schemasDir.resolve("missing.yaml").toAbsolutePath().normalize());
        assertThat(doc.resolveRef(root, "./components/schemas/common.yaml#/Pet").status())
                .isEqualTo(RefResolution.Status.RESOLVED);
        assertThat(doc.resolveRef(common, "./cycle.yaml#/Owner").status())
                .isEqualTo(RefResolution.Status.RESOLVED);
        assertThat(doc.resolveRef(root, "./components/schemas/common.yaml#/Unknown").status())
                .isEqualTo(RefResolution.Status.MISSING_POINTER);
        assertThat(doc.resolveRef(root, "./components/schemas/missing.yaml#/Ghost").status())
                .isEqualTo(RefResolution.Status.MISSING_FILE);
        assertThat(doc.resolveRef(root, "#/components/schemas/DoesNotExist").status())
                .isEqualTo(RefResolution.Status.MISSING_POINTER);
        assertThat(doc.resolveRef(root, "https://example.com/schema.json").status())
                .isEqualTo(RefResolution.Status.UNSUPPORTED_URI);
        assertThat(doc.displayPath(common)).isEqualTo("components/schemas/common.yaml");
    }

    @Test
    void shouldResolveEscapedJsonPointersAndArrayIndices() {
        String json = """
                {
                  "openapi": "3.0.0",
                  "paths": {
                    "/users/{id}": {
                      "get": {
                        "parameters": [
                          { "name": "id", "in": "path" }
                        ]
                      }
                    }
                  },
                  "x-tilde~key": { "ok": true }
                }
                """;

        RawOpenApiDocument doc = RawOpenApiLoader.loadFromContent(json).orElseThrow();

        JsonNode param = RawOpenApiDocument.resolvePointer(doc.root(), "/paths/~1users~1{id}/get/parameters/0/name");
        JsonNode tilde = RawOpenApiDocument.resolvePointer(doc.root(), "/x-tilde~0key/ok");
        JsonNode outOfBounds = RawOpenApiDocument.resolvePointer(doc.root(), "/paths/~1users~1{id}/get/parameters/9");

        assertThat(param.asText()).isEqualTo("id");
        assertThat(tilde.asBoolean()).isTrue();
        assertThat(outOfBounds).isNull();
    }

    @Test
    void shouldWalkAllObjectsWithEscapedPointers() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /orders/{id}:
                    get:
                      responses:
                        '200':
                          description: ok
                """;

        RawOpenApiDocument doc = RawOpenApiLoader.loadFromContent(yaml).orElseThrow();
        List<String> locations = new ArrayList<>();
        doc.walkObjects((loc, _) -> locations.add(loc.formatted()));

        assertThat(locations).contains("#", "#/paths", "#/paths/~1orders~1{id}", "#/paths/~1orders~1{id}/get");
    }

    @Test
    void shouldApplyOverlaysWhenProvided() throws IOException {
        Path spec = tempDir.resolve("base.yaml");
        Path overlay = tempDir.resolve("overlay.yaml");
        Files.writeString(spec, """
                openapi: 3.0.1
                info:
                  title: Base
                  version: "1.0"
                paths: {}
                """, StandardCharsets.UTF_8);
        Files.writeString(overlay, """
                overlay: 1.0.0
                info:
                  title: Test Overlay
                  version: "1.0"
                actions:
                  - target: $.info
                    update:
                      title: Overlaid
                """, StandardCharsets.UTF_8);

        RawOpenApiDocument doc = RawOpenApiLoader.load(spec.toString(), List.of(overlay.toFile())).orElseThrow();

        assertThat(doc.root().path("info").path("title").asText()).isEqualTo("Overlaid");
    }

    @Test
    void shouldResolveUrlEncodedExternalRefFilePaths() throws IOException {
        Path spacedDir = Files.createDirectories(tempDir.resolve("my schemas"));
        Path root = tempDir.resolve("api.yaml");
        Path target = spacedDir.resolve("common types.yaml");
        Files.writeString(target, "\"My Type\":\n  type: string\n", StandardCharsets.UTF_8);
        Files.writeString(root, """
                openapi: 3.0.1
                components:
                  schemas:
                    Ref:
                      $ref: './my%20schemas/common%20types.yaml#/My%20Type'
                """, StandardCharsets.UTF_8);

        RawOpenApiDocument doc = RawOpenApiLoader.load(root.toString()).orElseThrow();
        RefResolution res = doc.resolveRef(root, "./my%20schemas/common%20types.yaml#/My%20Type");

        assertThat(res.status()).isEqualTo(RefResolution.Status.RESOLVED);
        assertThat(res.targetNode().path("type").asText()).isEqualTo("string");
    }

    @Test
    void shouldReturnEmptyForRemoteOrMissingContract() {
        assertThat(RawOpenApiLoader.load("https://example.com/openapi.yaml")).isEqualTo(Optional.empty());
        assertThat(RawOpenApiLoader.load(tempDir.resolve("nope.yaml").toString())).isEqualTo(Optional.empty());
        assertThat(RawOpenApiLoader.loadFromContent("   ")).isEqualTo(Optional.empty());
    }
}
