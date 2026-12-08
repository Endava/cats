package com.endava.cats.command;

import com.endava.cats.command.InferredPathCanary.CanaryBaseline;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.OpenAPIV3Parser;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

@QuarkusTest
class InferredPathCanaryTest {

    @ParameterizedTest
    @CsvSource({
            "/routes/{routeOwner}/rules, /routes/{routeOwner}/__cats_nonexistent_probe_9f3a__",
            "/routes/{routeOwner}, /routes/__cats_nonexistent_probe_9f3a__",
            "/routes, /__cats_nonexistent_probe_9f3a__"
    })
    void shouldBuildSiblingCanaryPathAtSameParentDepth(String candidate, String expectedCanary) {
        Assertions.assertThat(InferredPathCanary.buildSiblingCanaryPath(candidate)).isEqualTo(expectedCanary);
    }

    @Test
    void shouldMatchSoft404JsonIgnoringVolatileFieldsAndEchoedPath() {
        String canaryPath = "/routes/__cats_nonexistent_probe_9f3a__";
        CatsResponse canaryResp = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json; charset=utf-8")
                .body("""
                        {"timestamp":"2026-12-07T10:00:00Z","status":404,"error":"Not Found","path":"/routes/__cats_nonexistent_probe_9f3a__","requestId":"req-1"}
                        """)
                .build();
        CanaryBaseline canary = InferredPathCanary.fromResponse(canaryResp, canaryPath);

        CatsResponse soft404Candidate = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json")
                .body("""
                        {"timestamp":"2026-12-07T10:00:05Z","status":404,"error":"Not Found","path":"/routes/rules","requestId":"req-2"}
                        """)
                .build();
        CatsResponse realDataCandidate = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json")
                .body("""
                        [{"id":"rule-1","enabled":true}]
                        """)
                .build();

        Assertions.assertThat(InferredPathCanary.matchesCanary(soft404Candidate, "/routes/rules", canary)).isTrue();
        Assertions.assertThat(InferredPathCanary.matchesCanary(realDataCandidate, "/routes/rules", canary)).isFalse();
    }

    @Test
    void shouldFilterSpaHtmlCatchAllAndUnexpectedHtmlFallbacks() {
        CatsResponse spaCanary = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("text/html; charset=utf-8")
                .body("<!doctype html><html><head><title>App</title></head><body><div id='root'></div></body></html>")
                .build();
        CanaryBaseline canary = InferredPathCanary.fromResponse(spaCanary, "/__cats_nonexistent_probe_9f3a__");

        CatsResponse spaCandidate = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("text/html")
                .body("<!doctype html><html><head><title>App</title></head><body><div id='root'></div></body></html>")
                .build();
        Assertions.assertThat(InferredPathCanary.matchesCanary(spaCandidate, "/routes", canary)).isTrue();
        Assertions.assertThat(InferredPathCanary.isUnexpectedHtmlFallback(spaCandidate, false)).isTrue();
        Assertions.assertThat(InferredPathCanary.isUnexpectedHtmlFallback(spaCandidate, true)).isFalse();
    }

    @Test
    void shouldParseAllowHeaderExcludingOptionsHeadAndTrace() {
        List<KeyValuePair<String, String>> headers = List.of(
                new KeyValuePair<>("Content-Type", "application/json"),
                new KeyValuePair<>("Allow", "GET, POST, PUT, OPTIONS, HEAD, TRACE"));

        Assertions.assertThat(InferredPathCanary.parseAllowMethods(headers))
                .containsExactlyInAnyOrder(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT);
    }

    @Test
    void shouldDetectWhetherContractDeclaresHtmlResponses() {
        OpenAPI jsonApi = new OpenAPIV3Parser().readContents("""
                openapi: 3.0.3
                info: { title: JSON API, version: 1.0.0 }
                paths:
                  /items:
                    get:
                      responses:
                        '200':
                          description: ok
                          content:
                            application/json:
                              schema: { type: object }
                """).getOpenAPI();
        OpenAPI htmlApi = new OpenAPIV3Parser().readContents("""
                openapi: 3.0.3
                info: { title: HTML API, version: 1.0.0 }
                paths:
                  /page:
                    get:
                      responses:
                        '200':
                          description: ok
                          content:
                            text/html:
                              schema: { type: string }
                """).getOpenAPI();

        Assertions.assertThat(InferredPathCanary.contractDeclaresHtmlResponses(jsonApi)).isFalse();
        Assertions.assertThat(InferredPathCanary.contractDeclaresHtmlResponses(htmlApi)).isTrue();
    }
}
