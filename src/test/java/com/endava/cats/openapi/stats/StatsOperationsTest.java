package com.endava.cats.openapi.stats;

import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.callbacks.Callback;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.servers.Server;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@QuarkusTest
class StatsOperationsTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldResolveComponentRefsFallbacksCallbacksAndServerPrecedence() throws Exception {
        Path external = tempDir.resolve("ext.yaml");
        Files.writeString(external, """
                ExtParam:
                  name: extId
                  in: query
                ExtBody:
                  description: external body
                ExtResp:
                  description: external response
                ExtHeader:
                  description: external header
                BadHeader:
                  schema: "not-a-schema-object"
                """);
        Path root = tempDir.resolve("ops.yaml");
        Files.writeString(root, """
                openapi: 3.1.0
                info:
                  title: Ops
                  version: '1.0'
                servers:
                  - url: https://root.example.com
                paths:
                  /items:
                    servers:
                      - url: https://path.example.com
                    parameters:
                      - $ref: 'ext.yaml#/ExtParam'
                    post:
                      servers:
                        - url: https://op.example.com
                      requestBody:
                        $ref: 'ext.yaml#/ExtBody'
                      responses:
                        '200':
                          $ref: 'ext.yaml#/ExtResp'
                        '201':
                          description: created
                          headers:
                            X-Ext:
                              $ref: 'ext.yaml#/ExtHeader'
                            X-Bad:
                              $ref: 'ext.yaml#/BadHeader'
                            X-Missing:
                              $ref: 'ext.yaml#/DoesNotExist'
                  /path-server:
                    servers:
                      - url: https://path.example.com
                    get:
                      responses:
                        '200':
                          description: ok
                  /root-server:
                    get:
                      responses:
                        '200':
                          description: ok
                """);

        RawOpenApiDocument authored = RawOpenApiLoader.load(root.toString()).orElseThrow();

        PathItem cyclicPath = new PathItem();
        Callback cyclicCallback = new Callback();
        cyclicCallback.addPathItem("{$url}", cyclicPath);
        Operation cyclicOp = new Operation()
                .callbacks(Map.of("loop", cyclicCallback))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("ok")));
        cyclicPath.setGet(cyclicOp);

        OpenAPI api = new OpenAPI().specVersion(SpecVersion.V31)
                .servers(List.of(new Server().url("https://root.example.com")))
                .components(new Components()
                        .pathItems(Map.of("SharedPath", cyclicPath))
                        .headers(Map.of("LocalHdr", new Header().description("local header"))))
                .paths(new Paths()
                        .addPathItem("/items", new PathItem()
                                .servers(List.of(new Server().url("https://path.example.com")))
                                .post(new Operation()
                                        .servers(List.of(new Server().url("https://op.example.com")))
                                        .requestBody(new RequestBody().$ref("ext.yaml#/ExtBody"))
                                        .responses(new ApiResponses()
                                                .addApiResponse("200", new ApiResponse().$ref("ext.yaml#/ExtResp"))
                                                .addApiResponse("201", new ApiResponse().description("created")))))
                        .addPathItem("/path-server", new PathItem()
                                .servers(List.of(new Server().url("https://path.example.com")))
                                .get(new Operation().responses(new ApiResponses().addApiResponse("200", new ApiResponse()))))
                        .addPathItem("/root-server", new PathItem()
                                .get(new Operation().responses(new ApiResponses().addApiResponse("200", new ApiResponse()))))
                        .addPathItem("/ref-path", new PathItem().$ref("#/components/pathItems/SharedPath")));

        StatsOperations statsOps = new StatsOperations(new StatsSource(api, Optional.of(authored), "3.1.0", 0));
        List<StatsOperation> collected = statsOps.collect();

        StatsOperation postItems = collected.stream()
                .filter(op -> op.site().pointer().equals("/paths/~1items/post"))
                .findFirst().orElseThrow();
        Assertions.assertThat(postItems.effective().servers()).containsExactly("https://op.example.com");
        Assertions.assertThat(postItems.effective().parameters()).extracting(Parameter::getName).contains("extId");
        Assertions.assertThat(postItems.effective().body().getDescription()).isEqualTo("external body");
        Assertions.assertThat(postItems.effective().responses().get("200").getDescription()).isEqualTo("external response");

        Header resolvedLocal = statsOps.resolveHeader(postItems, "201", "X-Local",
                new Header().$ref("#/components/headers/LocalHdr"));
        Assertions.assertThat(resolvedLocal.getDescription()).isEqualTo("local header");

        Header resolvedExt = statsOps.resolveHeader(postItems, "201", "X-Ext",
                new Header().$ref("ext.yaml#/ExtHeader"));
        Assertions.assertThat(resolvedExt.getDescription()).isEqualTo("external header");

        Header unresolvedBad = new Header().$ref("ext.yaml#/BadHeader");
        Assertions.assertThat(statsOps.resolveHeader(postItems, "201", "X-Bad", unresolvedBad)).isSameAs(unresolvedBad);

        Header unresolvedMissing = new Header().$ref("ext.yaml#/DoesNotExist");
        Assertions.assertThat(statsOps.resolveHeader(postItems, "201", "X-Missing", unresolvedMissing)).isSameAs(unresolvedMissing);

        StatsOperation pathServerOp = collected.stream()
                .filter(op -> op.site().pointer().equals("/paths/~1path-server/get"))
                .findFirst().orElseThrow();
        Assertions.assertThat(pathServerOp.effective().servers()).containsExactly("https://path.example.com");

        StatsOperation rootServerOp = collected.stream()
                .filter(op -> op.site().pointer().equals("/paths/~1root-server/get"))
                .findFirst().orElseThrow();
        Assertions.assertThat(rootServerOp.effective().servers()).containsExactly("https://root.example.com");

        Assertions.assertThat(collected).anyMatch(op -> op.site().pointer().equals("/paths/~1ref-path/get"));
    }

    @Test
    void shouldDecodeComponentNamesAndBreakRefCycles() {
        Assertions.assertThat(StatsOperations.componentName("#/components/headers/My~1Hdr~0%201", "headers"))
                .isEqualTo("My/Hdr~ 1");
        Assertions.assertThat(StatsOperations.componentName("#/components/headers/a/b", "headers")).isNull();
        Assertions.assertThat(StatsOperations.componentName("external.yaml#/headers/A", "headers")).isNull();

        Header a = new Header().$ref("#/components/headers/B");
        Header b = new Header().$ref("#/components/headers/A");
        Header resolved = StatsOperations.resolve(a, Header::get$ref, Map.of("A", a, "B", b), "headers");
        Assertions.assertThat(resolved).isIn(a, b);
        Assertions.assertThat((Object) StatsOperations.resolve(null, Header::get$ref, Map.of(), "headers")).isNull();
        Assertions.assertThat(StatsOperations.resolve(a, Header::get$ref, null, "headers")).isSameAs(a);
    }
}
