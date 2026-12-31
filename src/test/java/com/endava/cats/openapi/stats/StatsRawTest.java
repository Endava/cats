package com.endava.cats.openapi.stats;

import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class StatsRawTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldResolvePointersExternalFilesArraysAndRecordReferenceIssues() throws Exception {
        Path external = tempDir.resolve("common.yaml");
        Files.writeString(external, """
                item:
                  type: string
                """);
        Path root = tempDir.resolve("openapi.yaml");
        Files.writeString(root, """
                openapi: 3.0.3
                info:
                  title: Test
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    CycleA:
                      $ref: '#/components/schemas/CycleB'
                    CycleB:
                      $ref: '#/components/schemas/CycleA'
                    BadUri:
                      $ref: 'http://[invalid'
                    Remote:
                      $ref: 'https://example.com/schema.yaml'
                    QueryRef:
                      $ref: 'common.yaml?v=1'
                    AnchorRef:
                      $ref: '#myAnchor'
                    MissingRef:
                      $ref: '#/components/schemas/DoesNotExist'
                    MissingFile:
                      $ref: 'absent.yaml#/item'
                    NullTarget:
                      $ref: '#/components/schemas/ExplicitNull'
                    ExplicitNull: null
                    ExternalRef:
                      $ref: 'common.yaml#/item'
                    ListHolder:
                      items:
                        - first
                        - second
                """);

        RawOpenApiDocument doc = RawOpenApiLoader.load(root.toString()).orElseThrow();
        StatsRaw raw = new StatsRaw(doc);

        StatsRaw.Node extNode = raw.at("/components/schemas/ExternalRef");
        Assertions.assertThat(extNode).isNotNull();
        Assertions.assertThat(extNode.value().path("type").asText()).isEqualTo("string");
        Assertions.assertThat(raw.display(extNode.location())).isEqualTo("common.yaml#/item");

        StatsRaw.Node listNode = raw.at("/components/schemas/ListHolder/items");
        Assertions.assertThat(listNode).isNotNull();
        List<String> arrayValues = listNode.children().map(n -> n.value().asText()).toList();
        Assertions.assertThat(arrayValues).containsExactly("first", "second");
        Assertions.assertThat(raw.display(listNode.location())).startsWith("#/components/schemas/ListHolder/items");

        StatsRaw.Node holder = raw.at("/components/schemas/ListHolder");
        Assertions.assertThat(holder.children().count()).isEqualTo(1);

        Assertions.assertThat(raw.at("/components/schemas/CycleA")).isNull();
        Assertions.assertThat(raw.at("/components/schemas/BadUri")).isNull();
        Assertions.assertThat(raw.at("/components/schemas/Remote")).isNull();
        Assertions.assertThat(raw.at("/components/schemas/QueryRef")).isNull();
        Assertions.assertThat(raw.at("/components/schemas/AnchorRef")).isNull();
        Assertions.assertThat(raw.at("/components/schemas/MissingRef")).isNull();
        Assertions.assertThat(raw.at("/components/schemas/MissingFile")).isNull();
        Assertions.assertThat(raw.at("/components/schemas/NullTarget")).isNull();
        Assertions.assertThat(raw.at("/components/schemas/CycleA/deeper")).isNull();
        Assertions.assertThat(raw.at("/does/not/exist")).isNull();

        raw.issue("Custom warning");
        Assertions.assertThat(raw.issues())
                .anyMatch(s -> s.startsWith("Cyclic object reference"))
                .anyMatch(s -> s.startsWith("Reference not assessed"))
                .anyMatch(s -> s.startsWith("Anchor reference not assessed"))
                .anyMatch(s -> s.startsWith("Unresolved reference"))
                .contains("Custom warning");
    }
}
