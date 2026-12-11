package com.endava.cats.fuzzer.contract.util;

import com.endava.cats.fuzzer.contract.util.ExampleValueValidator.Direction;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.parser.OpenAPIParser;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class ExampleValueValidatorTest {

    @Test
    @SuppressWarnings("rawtypes")
    void shouldHonorReadOnlyAndWriteOnlyRequiredRulesPerDirection() throws Exception {
        String spec = """
                openapi: 3.1.0
                info: { title: Account API, version: "1.0" }
                paths: {}
                components:
                  schemas:
                    Account:
                      type: object
                      required: [id, username, secretPin]
                      properties:
                        id:
                          type: string
                          readOnly: true
                        username:
                          type: string
                        secretPin:
                          type: string
                          writeOnly: true
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(spec, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getComponentSchemas(openAPI);
        ExampleValueValidator validator = new ExampleValueValidator(schemas);
        Schema<?> account = schemas.get("Account");

        JsonNode requestExample = Json.mapper().readTree("{\"username\":\"alice\",\"secretPin\":\"9911\"}");
        JsonNode responseExample = Json.mapper().readTree("{\"id\":\"acc_1\",\"username\":\"alice\"}");
        JsonNode missingUsername = Json.mapper().readTree("{\"secretPin\":\"9911\"}");
        JsonNode schemaExample = Json.mapper().readTree("{\"username\":\"alice\"}");

        Assertions.assertThat(validator.validate(requestExample, account, Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(responseExample, account, Direction.RESPONSE, true)).isEmpty();
        Assertions.assertThat(validator.validate(schemaExample, account, Direction.SCHEMA, false)).isEmpty();
        Assertions.assertThat(validator.validate(missingUsername, account, Direction.REQUEST, true))
                .containsExactly("value missing required property 'username'");
        Assertions.assertThat(validator.validate(requestExample, account, Direction.RESPONSE, true))
                .containsExactly("value missing required property 'id'");
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldValidateAdditionalPropertiesPropertyCountBoundsConstAndNullability() throws Exception {
        String spec = """
                openapi: 3.1.0
                info: { title: Strict Config API, version: "1.0" }
                paths: {}
                components:
                  schemas:
                    StrictConfig:
                      type: object
                      minProperties: 2
                      maxProperties: 3
                      additionalProperties: false
                      properties:
                        version:
                          type: string
                          const: "v2"
                        retries:
                          type: integer
                        label:
                          type: [string, "null"]
                    TypedMap:
                      type: object
                      additionalProperties:
                        type: integer
                        minimum: 1
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(spec, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getComponentSchemas(openAPI);
        ExampleValueValidator validator = new ExampleValueValidator(schemas);

        JsonNode invalidConfig = Json.mapper().readTree("{\"version\":\"v1\",\"retries\":null,\"extra\":true,\"fourth\":1}");
        List<String> configProblems = validator.validate(invalidConfig, schemas.get("StrictConfig"), Direction.REQUEST, true);

        Assertions.assertThat(configProblems).anySatisfy(p -> Assertions.assertThat(p).contains("more than maxProperties 3"));
        Assertions.assertThat(configProblems).anySatisfy(p -> Assertions.assertThat(p).contains("'version' \"v1\" does not match const 'v2'"));
        Assertions.assertThat(configProblems).anySatisfy(p -> Assertions.assertThat(p).contains("'retries' is null but schema is not nullable"));
        Assertions.assertThat(configProblems).anySatisfy(p -> Assertions.assertThat(p).contains("property 'extra' is not allowed"));

        JsonNode validConfig = Json.mapper().readTree("{\"version\":\"v2\",\"label\":null}");
        Assertions.assertThat(validator.validate(validConfig, schemas.get("StrictConfig"), Direction.REQUEST, true)).isEmpty();

        JsonNode invalidMap = Json.mapper().readTree("{\"ok\":2,\"bad\":0}");
        Assertions.assertThat(validator.validate(invalidMap, schemas.get("TypedMap"), Direction.REQUEST, true))
                .containsExactly("'bad' 0 is less than minimum 1");
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldValidateAllOfAndPolymorphicOneOfWithExplicitAndInferredDiscriminators() throws Exception {
        String spec = """
                openapi: 3.1.0
                info: { title: Logistics API, version: "1.0" }
                paths: {}
                components:
                  schemas:
                    DeliveryOption:
                      discriminator:
                        propertyName: mode
                      properties:
                        mode:
                          type: string
                      required: [mode]
                    FedEx:
                      allOf:
                        - $ref: '#/components/schemas/DeliveryOption'
                        - type: object
                          required: [trackingCode]
                          properties:
                            trackingCode:
                              type: string
                              minLength: 4
                    AirMail:
                      allOf:
                        - $ref: '#/components/schemas/DeliveryOption'
                        - type: object
                          required: [airportCode]
                          properties:
                            airportCode:
                              type: string
                              pattern: '^[A-Z]{3}$'
                    ShipmentSummary:
                      type: object
                      properties:
                        deliveryMode:
                          type: string
                          enum: [FEDEX, AIR_MAIL]
                    DispatchUnion:
                      oneOf:
                        - $ref: '#/components/schemas/DeliveryOption'
                        - $ref: '#/components/schemas/FedEx'
                        - $ref: '#/components/schemas/AirMail'
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(spec, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getComponentSchemas(openAPI);
        ExampleValueValidator validator = new ExampleValueValidator(schemas);
        Schema<?> union = schemas.get("DispatchUnion");

        JsonNode validFedEx = Json.mapper().readTree("{\"mode\":\"FEDEX\",\"trackingCode\":\"FX-1234\"}");
        JsonNode brokenAirMail = Json.mapper().readTree("{\"mode\":\"AIR_MAIL\",\"airportCode\":\"12\"}");
        JsonNode unknownMode = Json.mapper().readTree("{\"mode\":\"TELEPORT\",\"trackingCode\":\"FX-1234\"}");
        JsonNode missingMode = Json.mapper().readTree("{\"trackingCode\":\"FX-1234\"}");

        Assertions.assertThat(validator.validate(validFedEx, union, Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(brokenAirMail, union, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("'airportCode' does not match pattern"));
        Assertions.assertThat(validator.validate(unknownMode, union, Direction.REQUEST, true))
                .containsExactly("value discriminator 'mode' value 'TELEPORT' does not match any variant");
        Assertions.assertThat(validator.validate(missingMode, union, Direction.REQUEST, true))
                .containsExactly("value missing or non-string discriminator property 'mode'");
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldValidateAnyOfBranchesWithoutDiscriminatorAndAllowSiblingAllOfProperties() throws Exception {
        String spec = """
                openapi: 3.1.0
                info: { title: Flexible API, version: "1.0" }
                paths: {}
                components:
                  schemas:
                    Identifier:
                      anyOf:
                        - type: string
                          format: uuid
                        - type: integer
                          minimum: 1
                    BaseEntity:
                      type: object
                      properties:
                        id:
                          type: string
                          readOnly: true
                      required: [id]
                    ExtendedEntity:
                      allOf:
                        - $ref: '#/components/schemas/BaseEntity'
                        - type: object
                          additionalProperties: false
                          required: [title]
                          properties:
                            title:
                              type: string
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(spec, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getComponentSchemas(openAPI);
        ExampleValueValidator validator = new ExampleValueValidator(schemas);

        Assertions.assertThat(validator.validate(Json.mapper().readTree("42"), schemas.get("Identifier"), Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(Json.mapper().readTree("\"not-a-uuid\""), schemas.get("Identifier"), Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("does not match any anyOf variant"));

        JsonNode validExtended = Json.mapper().readTree("{\"id\":\"e-1\",\"title\":\"hello\"}");
        JsonNode validExtendedRequestWithoutReadOnlyId = Json.mapper().readTree("{\"title\":\"hello\"}");
        JsonNode disallowedExtra = Json.mapper().readTree("{\"title\":\"hello\",\"unexpected\":true}");

        Assertions.assertThat(validator.validate(validExtended, schemas.get("ExtendedEntity"), Direction.RESPONSE, true)).isEmpty();
        Assertions.assertThat(validator.validate(validExtendedRequestWithoutReadOnlyId, schemas.get("ExtendedEntity"), Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(disallowedExtra, schemas.get("ExtendedEntity"), Direction.REQUEST, true))
                .containsExactly("value property 'unexpected' is not allowed (additionalProperties is false)");
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldHandleBooleanSchemasTransitiveDiscriminatorAndStrictConstTypes() throws Exception {
        String spec = """
                openapi: 3.1.0
                info: { title: Transitive Polymorphism API, version: "1.0" }
                paths: {}
                components:
                  schemas:
                    Animal:
                      discriminator:
                        propertyName: species
                      properties:
                        species:
                          type: string
                      required: [species]
                    Canine:
                      allOf:
                        - $ref: '#/components/schemas/Animal'
                        - type: object
                          required: [packSize]
                          properties:
                            packSize:
                              type: integer
                              minimum: 1
                    Wolf:
                      allOf:
                        - $ref: '#/components/schemas/Canine'
                        - type: object
                          required: [howlDb]
                          properties:
                            howlDb:
                              type: integer
                    AnimalUnion:
                      oneOf:
                        - $ref: '#/components/schemas/Wolf'
                    UntypedConst:
                      const: 5
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(spec, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getComponentSchemas(openAPI);
        ExampleValueValidator validator = new ExampleValueValidator(schemas);

        JsonNode validWolf = Json.mapper().readTree("{\"species\":\"WOLF\",\"packSize\":4,\"howlDb\":90}");
        JsonNode badWolf = Json.mapper().readTree("{\"species\":\"WOLF\",\"packSize\":0,\"howlDb\":90}");
        JsonNode stringFive = Json.mapper().readTree("\"5\"");
        JsonNode numFive = Json.mapper().readTree("5");

        Assertions.assertThat(validator.validate(validWolf, schemas.get("AnimalUnion"), Direction.RESPONSE, true)).isEmpty();
        Assertions.assertThat(validator.validate(badWolf, schemas.get("AnimalUnion"), Direction.RESPONSE, true))
                .containsExactly("'packSize' 0 is less than minimum 1");
        Assertions.assertThat(validator.validate(stringFive, schemas.get("UntypedConst"), Direction.REQUEST, true))
                .containsExactly("value \"5\" does not match const '5'");
        Assertions.assertThat(validator.validate(numFive, schemas.get("UntypedConst"), Direction.REQUEST, true)).isEmpty();

        Schema<?> falseSchema = new Schema<>().booleanSchemaValue(false);
        Assertions.assertThat(validator.validate(numFive, falseSchema, Direction.REQUEST, true))
                .containsExactly("value is disallowed by boolean false schema");
    }
}
