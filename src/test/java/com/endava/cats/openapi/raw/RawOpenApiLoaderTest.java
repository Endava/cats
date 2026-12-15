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
        String yaml = "%s: \"%s\"%npaths: {}%n".formatted(key, version);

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
    void shouldReturnEmptyForRemoteOrMissingContract() throws IOException {
        assertThat(RawOpenApiLoader.load(null)).isEmpty();
        assertThat(RawOpenApiLoader.load("   ")).isEmpty();
        assertThat(RawOpenApiLoader.load("https://example.com/openapi.yaml")).isEmpty();
        assertThat(RawOpenApiLoader.load("http://example.com/openapi.yaml")).isEmpty();
        assertThat(RawOpenApiLoader.load(tempDir.resolve("nope.yaml").toString())).isEmpty();
        assertThat(RawOpenApiLoader.load(tempDir.toString())).isEmpty();
        assertThat(RawOpenApiLoader.loadFromContent("   ")).isEmpty();
        assertThat(RawOpenApiLoader.loadFromContent("[1, 2, 3]")).isEmpty();
        assertThat(RawOpenApiLoader.loadFromContent("{invalid json")).isEmpty();

        Path arrayFile = tempDir.resolve("array.json");
        Files.writeString(arrayFile, "[1, 2]", StandardCharsets.UTF_8);
        assertThat(RawOpenApiLoader.load(arrayFile.toString())).isEmpty();

        Path badJson = tempDir.resolve("bad.json");
        Files.writeString(badJson, "{not-json", StandardCharsets.UTF_8);
        assertThat(RawOpenApiLoader.load(badJson.toString())).isEmpty();
    }

    @Test
    void shouldLoadJsonSpecWithOverlaysAndHandleMissingOrUnparseableExternalRefs() throws IOException {
        Path brokenExt = tempDir.resolve("broken.yaml");
        Files.writeString(brokenExt, ":\n  - : [bad", StandardCharsets.UTF_8);

        Path jsonRoot = tempDir.resolve("spec.json");
        Files.writeString(jsonRoot, """
                {
                  "openapi": "3.1.0",
                  "paths": {},
                  "components": {
                    "schemas": {
                      "A": {"$ref": "./missing.yaml#/X"},
                      "B": {"$ref": "./broken.yaml#/Y"},
                      "C": {"$ref": "https://example.com/ext.yaml#/Z"},
                      "D": {"$ref": "urn:example:schema"},
                      "E": {"$ref": "#/components/schemas/F"},
                      "F": {"type": "string"}
                    }
                  }
                }
                """, StandardCharsets.UTF_8);

        Path overlay = tempDir.resolve("overlay.yaml");
        Files.writeString(overlay, """
                overlay: 1.0.0
                info:
                  title: Add info
                  version: 1.0.0
                actions:
                  - target: $.info
                    update:
                      title: Patched
                """, StandardCharsets.UTF_8);

        RawOpenApiDocument doc = RawOpenApiLoader.load(jsonRoot.toString(), List.of(overlay.toFile())).orElseThrow();
        assertThat(doc.isOpenApi31OrHigher()).isTrue();
        assertThat(doc.missingFiles()).contains(tempDir.resolve("missing.yaml").toAbsolutePath().normalize(),
                brokenExt.toAbsolutePath().normalize());
        assertThat(doc.resolveRef(jsonRoot, "./missing.yaml#/X").isBroken()).isTrue();
        assertThat(doc.resolveRef(jsonRoot, "./broken.yaml#/Y").status()).isEqualTo(RefResolution.Status.MISSING_FILE);
        assertThat(doc.resolveRef(jsonRoot, "https://example.com/ext.yaml#/Z").status()).isEqualTo(RefResolution.Status.UNSUPPORTED_URI);
        assertThat(doc.resolveRef(jsonRoot, "urn:example:schema").status()).isEqualTo(RefResolution.Status.UNSUPPORTED_URI);
        assertThat(doc.resolveRef(jsonRoot, "urn:example:schema").isBroken()).isFalse();
        assertThat(doc.resolveRef(jsonRoot, "  ").status()).isEqualTo(RefResolution.Status.MISSING_POINTER);
        assertThat(doc.resolveRef(jsonRoot, null).isBroken()).isTrue();
        assertThat(doc.resolveRef(jsonRoot, "#/components/schemas/F").isBroken()).isFalse();

        RawOpenApiDocument fallbackDoc = RawOpenApiLoader.load(jsonRoot.toString(), List.of(tempDir.resolve("no-overlay.yaml").toFile())).orElseThrow();
        assertThat(fallbackDoc.openApiVersion()).isEqualTo("3.1.0");
    }

    private static final String POINTER_TEST_JSON = """
            {
              "items": [{"name": "first"}],
              "a~b": {"c/d": "escaped"},
              "scalar": 42
            }
            """;

    @Test
    void shouldResolvePointersAndDecodeUriParts() {
        RawOpenApiDocument memDoc = RawOpenApiLoader.loadFromContent(POINTER_TEST_JSON).orElseThrow();

        assertThat(memDoc.isOpenApi30()).isFalse();
        assertThat(memDoc.isOpenApi31OrHigher()).isFalse();
        assertThat(memDoc.isSwagger20()).isFalse();
        assertThat(memDoc.resolveRef(null, "#/items/0/name").targetNode().asText()).isEqualTo("first");
        assertThat(memDoc.resolveRef(null, "#/items/99").status()).isEqualTo(RefResolution.Status.MISSING_POINTER);
        assertThat(memDoc.resolveRef(null, "#/items/abc").status()).isEqualTo(RefResolution.Status.MISSING_POINTER);
        assertThat(memDoc.resolveRef(null, "#/scalar/nested").status()).isEqualTo(RefResolution.Status.MISSING_POINTER);
        assertThat(memDoc.resolveRef(null, "#/a~0b/c~1d").targetNode().asText()).isEqualTo("escaped");
        assertThat(memDoc.resolveRef(null, "#invalid").status()).isEqualTo(RefResolution.Status.MISSING_POINTER);
        assertThat(memDoc.resolveRef(null, "./rel.yaml#/X").status()).isEqualTo(RefResolution.Status.UNSUPPORTED_URI);
        assertThat(RawOpenApiDocument.resolvePointer(null, "/a")).isNull();
        assertThat(RawOpenApiDocument.resolvePointer(memDoc.root(), "")).isSameAs(memDoc.root());
        assertThat(RawOpenApiDocument.resolvePointer(memDoc.root(), "/")).isSameAs(memDoc.root());
        assertThat(RawOpenApiDocument.decodeUriPart(null)).isNull();
        assertThat(RawOpenApiDocument.decodeUriPart("%ZZbad")).isEqualTo("%ZZbad");
    }

    @Test
    void shouldFormatDisplayPathsSampleValuesAndNodeLocations() {
        RawOpenApiDocument memDoc = RawOpenApiLoader.loadFromContent(POINTER_TEST_JSON).orElseThrow();

        assertThat(memDoc.displayPath(null)).isEmpty();
        assertThat(memDoc.displayPath(Path.of("other.yaml"))).isEmpty();
        assertThat(RawOpenApiDocument.isInsideSampleValue(null)).isFalse();
        assertThat(RawOpenApiDocument.isInsideSampleValue("")).isFalse();
        assertThat(RawOpenApiDocument.isInsideSampleValue("/components/schemas/Pet/example")).isTrue();
        assertThat(RawOpenApiDocument.isInsideSampleValue("/components/schemas/Pet/default")).isTrue();
        assertThat(RawOpenApiDocument.isInsideSampleValue("/components/examples/Sample/value")).isTrue();
        assertThat(RawOpenApiDocument.isInsideSampleValue("/components/schemas/Pet/properties/example")).isFalse();

        assertThat(new RawNodeLocation(null, null, null).formatted()).isEqualTo("#");
        assertThat(new RawNodeLocation(null, "", "/paths").formatted()).isEqualTo("#/paths");
        assertThat(new RawNodeLocation(null, "sub.yaml", "/a").formatted()).isEqualTo("sub.yaml#/a");

        RawOpenApiDocument withNullMaps = new RawOpenApiDocument(tempDir.resolve("root.yaml"), memDoc.root(), null, null, null);
        assertThat(withNullMaps.displayPath(tempDir.resolve("root.yaml"))).isEqualTo("root.yaml");
        assertThat(withNullMaps.displayPath(tempDir.resolve("sub/part.yaml"))).isEqualTo("sub/part.yaml");
        assertThat(withNullMaps.displayPath(Path.of("/completely/elsewhere/ext.yaml"))).isEqualTo("ext.yaml");
        List<String> walked = new ArrayList<>();
        withNullMaps.walkObjects((loc, _) -> walked.add(loc.formatted()));
        assertThat(walked).contains("#", "#/items/0", "#/a~0b");
    }
}
