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
class StatsPayloadRootsTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldSelectRequestAndResponseSchemasWithParameterOverrideAndHeaders() throws Exception {
        Path spec = tempDir.resolve("payload-roots.yaml");
        Files.writeString(spec, """
                openapi: 3.1.0
                info:
                  title: Payload Roots
                  version: '1.0'
                paths:
                  /items/{id}:
                    parameters:
                      - name: id
                        in: path
                        schema:
                          type: string
                      - $ref: '#/components/parameters/SharedLimit'
                    post:
                      parameters:
                        - name: id
                          in: path
                          schema:
                            type: integer
                      requestBody:
                        $ref: '#/components/requestBodies/CreateItem'
                      responses:
                        '200':
                          description: ok
                          headers:
                            X-Rate:
                              schema:
                                type: integer
                            X-Flag:
                              schema: true
                          content:
                            application/json:
                              schema:
                                type: object
                        '204':
                          $ref: '#/components/responses/EmptyResp'
                components:
                  parameters:
                    SharedLimit:
                      name: limit
                      in: query
                      items:
                        type: string
                  requestBodies:
                    CreateItem:
                      content:
                        application/json:
                          schema:
                            type: object
                  responses:
                    EmptyResp:
                      description: empty
                """);

        RawOpenApiDocument doc = RawOpenApiLoader.load(spec.toString()).orElseThrow();
        StatsRaw raw = new StatsRaw(doc);
        StatsPayloadRoots roots = new StatsPayloadRoots(raw, "/paths/~1items~1{id}/post");

        List<String> requestTypes = roots.request().map(node -> node.value().path("type").asText()).toList();
        Assertions.assertThat(requestTypes).containsExactlyInAnyOrder("integer", "string", "object");

        List<StatsRaw.Node> responseSchemas = roots.response().toList();
        Assertions.assertThat(responseSchemas).hasSize(3);
        Assertions.assertThat(responseSchemas).anyMatch(node -> node.value().isBoolean() && node.value().asBoolean());
        Assertions.assertThat(responseSchemas).anyMatch(node -> "integer".equals(node.value().path("type").asText()));
        Assertions.assertThat(responseSchemas).anyMatch(node -> "object".equals(node.value().path("type").asText()));
    }

    @Test
    void shouldRecordIssueAndReturnEmptyStreamsWhenOperationIsMissing() throws Exception {
        Path spec = tempDir.resolve("missing-op.yaml");
        Files.writeString(spec, """
                openapi: 3.0.3
                info:
                  title: Missing Op
                  version: '1.0'
                paths:
                  /items: {}
                """);

        RawOpenApiDocument doc = RawOpenApiLoader.load(spec.toString()).orElseThrow();
        StatsRaw raw = new StatsRaw(doc);
        StatsPayloadRoots roots = new StatsPayloadRoots(raw, "/paths/~1items/delete");

        Assertions.assertThat(roots.request()).isEmpty();
        Assertions.assertThat(roots.response()).isEmpty();
        Assertions.assertThat(raw.issues()).contains("Authored operation not assessed at #/paths/~1items/delete");
    }
}
