package com.endava.cats.command;

import com.endava.cats.command.UndocumentedPathInferrer.InferenceKind;
import com.endava.cats.command.UndocumentedPathInferrer.InferredPathCandidate;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

@QuarkusTest
class UndocumentedPathInferrerTest {

    @Test
    void shouldInferPartialAncestorPathsAndInheritPathParameters() {
        OpenAPI openAPI = parse("""
                openapi: 3.0.3
                info: { title: Routes API, version: 1.0.0 }
                paths:
                  /routes/{routeOwner}/rules/{ruleId}:
                    parameters:
                      - $ref: '#/components/parameters/RouteOwnerParam'
                      - name: X-Tenant
                        in: header
                        schema: { type: string }
                    get:
                      parameters:
                        - name: ruleId
                          in: path
                          required: true
                          schema: { type: string, format: uuid }
                      responses: { '200': { description: ok } }
                components:
                  parameters:
                    RouteOwnerParam:
                      name: routeOwner
                      in: path
                      required: true
                      schema: { type: string, pattern: '^[a-z0-9-]+$' }
                """);

        List<InferredPathCandidate> candidates = UndocumentedPathInferrer.infer(openAPI, List.of(), 25);

        Assertions.assertThat(candidates)
                .extracting(InferredPathCandidate::path, InferredPathCandidate::sourcePath, InferredPathCandidate::kind)
                .containsExactly(
                        Assertions.tuple("/routes/{routeOwner}/rules", "/routes/{routeOwner}/rules/{ruleId}", InferenceKind.ANCESTOR_PATH),
                        Assertions.tuple("/routes/{routeOwner}", "/routes/{routeOwner}/rules/{ruleId}", InferenceKind.ANCESTOR_PATH),
                        Assertions.tuple("/routes", "/routes/{routeOwner}/rules/{ruleId}", InferenceKind.ANCESTOR_PATH));

        InferredPathCandidate rulesCandidate = candidates.getFirst();
        Assertions.assertThat(rulesCandidate.inheritedParameters())
                .extracting(p -> p.getName() + ":" + p.getIn())
                .containsExactly("routeOwner:path", "X-Tenant:header");
        Assertions.assertThat(rulesCandidate.inheritedParameters().getFirst().getSchema().getPattern())
                .isEqualTo("^[a-z0-9-]+$");

        InferredPathCandidate rootCandidate = candidates.getLast();
        Assertions.assertThat(rootCandidate.inheritedParameters())
                .extracting(p -> p.getName() + ":" + p.getIn())
                .containsExactly("X-Tenant:header");
    }

    @Test
    void shouldExcludeDocumentedPathsIncludingTemplateEquivalentsAndFilteredOutPaths() {
        OpenAPI openAPI = parse("""
                openapi: 3.0.3
                info: { title: Routes API, version: 1.0.0 }
                paths:
                  /routes:
                    get: { responses: { '200': { description: ok } } }
                  /routes/{owner}:
                    get: { responses: { '200': { description: ok } } }
                  /routes/{routeOwner}/rules/{ruleId}:
                    get: { responses: { '200': { description: ok } } }
                """);

        List<InferredPathCandidate> candidates = UndocumentedPathInferrer.infer(
                openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 25);

        Assertions.assertThat(candidates)
                .extracting(InferredPathCandidate::path)
                .containsExactly("/routes/{routeOwner}/rules");
    }

    @Test
    void shouldSkipBoilerplateAndSharedApiBasePrefixesWhileKeepingDomainCollections() {
        OpenAPI openAPI = parse("""
                openapi: 3.0.3
                info: { title: PetClinic API, version: 1.0.0 }
                paths:
                  /petclinic/api/owners/{ownerId}/pets/{petId}:
                    get: { responses: { '200': { description: ok } } }
                  /petclinic/api/vets/{vetId}:
                    get: { responses: { '200': { description: ok } } }
                """);

        List<InferredPathCandidate> candidates = UndocumentedPathInferrer.infer(openAPI, List.of(), 25);

        Assertions.assertThat(candidates)
                .extracting(InferredPathCandidate::path)
                .containsExactlyInAnyOrder(
                        "/petclinic/api/owners/{ownerId}/pets",
                        "/petclinic/api/owners/{ownerId}",
                        "/petclinic/api/owners",
                        "/petclinic/api/vets")
                .doesNotContain("/petclinic", "/petclinic/api");
    }

    @Test
    void shouldInferPreviousVersionPathsAfterAncestorsAndRespectMaxLimit() {
        OpenAPI openAPI = parse("""
                openapi: 3.0.3
                info: { title: Versioned API, version: 2.0.0 }
                paths:
                  /api/v2/orders/{orderId}:
                    get: { responses: { '200': { description: ok } } }
                  /api/v1/health:
                    get: { responses: { '200': { description: ok } } }
                """);

        List<InferredPathCandidate> all = UndocumentedPathInferrer.infer(openAPI, List.of(), 25);
        Assertions.assertThat(all)
                .extracting(InferredPathCandidate::path, InferredPathCandidate::kind)
                .containsExactly(
                        Assertions.tuple("/api/v2/orders", InferenceKind.ANCESTOR_PATH),
                        Assertions.tuple("/api/v1/orders/{orderId}", InferenceKind.PREVIOUS_VERSION));

        List<InferredPathCandidate> capped = UndocumentedPathInferrer.infer(openAPI, List.of(), 1);
        Assertions.assertThat(capped)
                .extracting(InferredPathCandidate::path)
                .containsExactly("/api/v2/orders");
    }

    @Test
    void shouldSynthesizeFallbackStringPathParameterWhenSpecOmitsParameterDefinition() {
        OpenAPI openAPI = parse("""
                openapi: 3.0.3
                info: { title: Minimal API, version: 1.0.0 }
                paths:
                  /routes/{owner}/rules/{id}:
                    get: { responses: { '200': { description: ok } } }
                """);

        List<InferredPathCandidate> candidates = UndocumentedPathInferrer.infer(openAPI, List.of(), 10);

        InferredPathCandidate ownerRules = candidates.getFirst();
        Assertions.assertThat(ownerRules.path()).isEqualTo("/routes/{owner}/rules");
        Assertions.assertThat(ownerRules.inheritedParameters())
                .hasSize(1)
                .allSatisfy(p -> {
                    Assertions.assertThat(p.getName()).isEqualTo("owner");
                    Assertions.assertThat(p.getIn()).isEqualTo("path");
                    Assertions.assertThat(p.getSchema().getType()).isEqualTo("string");
                });
    }

    @ParameterizedTest
    @CsvSource({
            "/routes/{routeOwner}/rules/, /routes/{}/rules",
            "routes/{id}, /routes/{}",
            "/, /",
            "'', /"
    })
    void shouldNormalizePathTemplatesDeterministically(String input, String expected) {
        Assertions.assertThat(UndocumentedPathInferrer.normalizeTemplate(input)).isEqualTo(expected);
    }

    @Test
    void shouldReturnEmptyWhenContractIsEmptyOrLimitIsZero() {
        OpenAPI openAPI = parse("""
                openapi: 3.0.3
                info: { title: Empty, version: 1.0.0 }
                paths:
                  /items/{id}:
                    get: { responses: { '200': { description: ok } } }
                """);
        Assertions.assertThat(UndocumentedPathInferrer.infer(null, List.of(), 10)).isEmpty();
        Assertions.assertThat(UndocumentedPathInferrer.infer(openAPI, List.of(), 0)).isEmpty();
    }

    private static OpenAPI parse(String yaml) {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        return new OpenAPIV3Parser().readContents(yaml, null, options).getOpenAPI();
    }
}
