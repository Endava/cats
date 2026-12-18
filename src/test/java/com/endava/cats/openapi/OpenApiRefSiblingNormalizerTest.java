package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.OpenApiUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

@QuarkusTest
class OpenApiRefSiblingNormalizerTest {

    private static final String SPEC = """
            openapi: %s
            info: { title: Siblings, version: '1.0' }
            paths:
              /items:
                post:
                  parameters:
                    - name: code
                      in: query
                      schema: { $ref: '#/components/schemas/Code', enum: [AC] }
                  requestBody:
                    content:
                      application/json:
                        schema:
                          $ref: '#/components/schemas/Target'
                          properties: { count: { type: integer } }
                          additionalProperties: false
                  responses: { '200': { description: ok } }
            components:
              schemas:
                Code: { type: string, enum: [AB, AC] }
                Target: { type: object, properties: { extra: { type: string } } }
                Holder:
                  type: object
                  properties:
                    bounded: { $ref: '#/components/schemas/Count', minimum: 12 }
                    described: { $ref: '#/components/schemas/Count', description: annotation only, example: 3 }
                Count: { type: integer, minimum: 1 }
            """;

    @Test
    void shouldMoveRefWithAssertionSiblingsIntoAllOfForOpenApi31() {
        OpenAPI openAPI = parse("3.1.0");

        OpenApiRefSiblingNormalizer.normalize(openAPI);

        Schema<?> bodyRef = openAPI.getPaths().get("/items").getPost().getRequestBody().getContent().get("application/json").getSchema();
        Schema<?> body = openAPI.getComponents().getSchemas().get(bodyRef.get$ref().substring(bodyRef.get$ref().lastIndexOf('/') + 1));
        Assertions.assertThat(body.get$ref()).isNull();
        Assertions.assertThat(body.getAllOf()).singleElement().extracting(Schema::get$ref).isEqualTo("#/components/schemas/Target");
        Assertions.assertThat(body.getProperties()).containsOnlyKeys("count");
        Assertions.assertThat(body.getAdditionalProperties()).isNotNull();

        Schema<?> param = openAPI.getPaths().get("/items").getPost().getParameters().getFirst().getSchema();
        Assertions.assertThat(param.get$ref()).isNull();
        Assertions.assertThat(CatsModelUtils.getPrimaryType(param)).isEqualTo("string");
        Assertions.assertThat(param.getAllOf()).singleElement().extracting(Schema::get$ref).isEqualTo("#/components/schemas/Code");

        Schema<?> bounded = (Schema<?>) openAPI.getComponents().getSchemas().get("Holder").getProperties().get("bounded");
        Assertions.assertThat(CatsModelUtils.getPrimaryType(bounded)).isEqualTo("integer");
        Assertions.assertThat(bounded.getMinimum()).isEqualByComparingTo(BigDecimal.valueOf(12));
        Assertions.assertThat(bounded.getAllOf()).singleElement().extracting(Schema::get$ref).isEqualTo("#/components/schemas/Count");
    }

    @Test
    void shouldLeaveAnnotationOnlySiblingsUntouched() {
        OpenAPI openAPI = parse("3.1.0");

        OpenApiRefSiblingNormalizer.normalize(openAPI);

        Schema<?> described = (Schema<?>) openAPI.getComponents().getSchemas().get("Holder").getProperties().get("described");
        Assertions.assertThat(described.get$ref()).isEqualTo("#/components/schemas/Count");
        Assertions.assertThat(described.getAllOf()).isNull();
    }

    @Test
    void shouldNotNormalizeOpenApi30WhereRefSiblingsAreIgnored() {
        OpenAPI openAPI = parse("3.0.3");

        OpenApiRefSiblingNormalizer.normalize(openAPI);

        Schema<?> bounded = (Schema<?>) openAPI.getComponents().getSchemas().get("Holder").getProperties().get("bounded");
        Assertions.assertThat(bounded.get$ref()).isEqualTo("#/components/schemas/Count");
        Assertions.assertThat(bounded.getAllOf()).isNull();
    }

    @Test
    void shouldIgnoreNullDocument() {
        Assertions.assertThatCode(() -> OpenApiRefSiblingNormalizer.normalize(null)).doesNotThrowAnyException();
    }

    private static OpenAPI parse(String version) {
        return OpenApiUtils.readOpenApiFromContents(SPEC.formatted(version));
    }
}
