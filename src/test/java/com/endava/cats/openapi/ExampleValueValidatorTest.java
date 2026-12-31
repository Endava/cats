package com.endava.cats.openapi;

import com.endava.cats.openapi.ExampleValueValidator.Direction;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.parser.OpenAPIParser;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

        Assertions.assertThat(configProblems)
                .anySatisfy(p -> Assertions.assertThat(p).contains("more than maxProperties 3"))
                .anySatisfy(p -> Assertions.assertThat(p).contains("'version' \"v1\" does not match const 'v2'"))
                .anySatisfy(p -> Assertions.assertThat(p).contains("'retries' is null but schema is not nullable"))
                .anySatisfy(p -> Assertions.assertThat(p).contains("property 'extra' is not allowed"));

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
        Schema<?> trueSchema = new Schema<>().booleanSchemaValue(true);
        Assertions.assertThat(validator.validate(numFive, trueSchema, Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(null, trueSchema, Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(numFive, null, Direction.REQUEST, true)).isEmpty();
    }

    private static final String FULL_VALIDATOR_SPEC = """
            openapi: 3.1.0
            info: { title: Full Validator API, version: "1.0" }
            paths: {}
            components:
              schemas:
                CardPay:
                  type: object
                  required: [kind, last4]
                  properties:
                    kind: { type: string, const: card }
                    last4: { type: string, minLength: 4, maxLength: 4, pattern: '^[0-9]{4}$' }
                BankPay:
                  type: object
                  required: [kind, iban]
                  properties:
                    kind: { type: string, enum: [bank] }
                    iban: { type: string }
                MappedUnion:
                  oneOf:
                    - $ref: '#/components/schemas/CardPay'
                    - $ref: '#/components/schemas/BankPay'
                    - type: "null"
                  discriminator:
                    propertyName: kind
                    mapping:
                      card: '#/components/schemas/CardPay'
                      bank: '#/components/schemas/BankPay'
                ConstUnion:
                  oneOf:
                    - $ref: '#/components/schemas/CardPay'
                    - $ref: '#/components/schemas/BankPay'
                  discriminator:
                    propertyName: kind
                AmbiguousOneOf:
                  oneOf:
                    - type: integer
                      minimum: 0
                    - type: number
                      maximum: 100
                BoundedTypes:
                  type: object
                  minProperties: 2
                  properties:
                    n:
                      type: number
                      exclusiveMinimum: 10
                      exclusiveMaximum: 20
                      multipleOf: 2.5
                    i:
                      type: integer
                      minimum: 0
                      exclusiveMinimum: true
                      maximum: 10
                      exclusiveMaximum: true
                    tags:
                      type: array
                      minItems: 2
                      maxItems: 3
                      uniqueItems: true
                      items: { type: string }
                    email:
                      type: string
                      format: email
                    secret:
                      type: string
                      writeOnly: true
                    id:
                      type: string
                      readOnly: true
                  required: [id, secret]
                NullableByEnum:
                  type: string
                  enum: [A, null]
                NullableByOneOf:
                  oneOf:
                    - type: string
                    - type: "null"
            """;

    @Test
    @SuppressWarnings("rawtypes")
    void shouldValidateExplicitDiscriminatorMappingConstUnionAndAmbiguousOneOf() throws Exception {
        OpenAPI openAPI = new OpenAPIParser().readContents(FULL_VALIDATOR_SPEC, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getComponentSchemas(openAPI);
        ExampleValueValidator validator = new ExampleValueValidator(schemas);

        Assertions.assertThat(validator.validate(Json.mapper().readTree("{\"kind\":\"card\",\"last4\":\"1234\"}"),
                schemas.get("MappedUnion"), Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(Json.mapper().readTree("{\"kind\":\"crypto\"}"),
                schemas.get("MappedUnion"), Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("does not match any variant"));
        Assertions.assertThat(validator.validate(Json.mapper().readTree("null"),
                schemas.get("MappedUnion"), Direction.REQUEST, true)).isEmpty();

        Assertions.assertThat(validator.validate(Json.mapper().readTree("{\"kind\":\"bank\",\"iban\":\"DE123\"}"),
                schemas.get("ConstUnion"), Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(Json.mapper().readTree("{\"kind\":\"card\",\"last4\":\"12\"}"),
                schemas.get("ConstUnion"), Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("less than minLength 4"));

        Assertions.assertThat(validator.validate(Json.mapper().readTree("5"),
                schemas.get("AmbiguousOneOf"), Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(Json.mapper().readTree("\"not-a-number\""),
                schemas.get("AmbiguousOneOf"), Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("does not match any oneOf variant"));
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldValidateNumericArrayObjectBoundsAndNullability() throws Exception {
        OpenAPI openAPI = new OpenAPIParser().readContents(FULL_VALIDATOR_SPEC, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getComponentSchemas(openAPI);
        ExampleValueValidator validator = new ExampleValueValidator(schemas);

        JsonNode badBounded = Json.mapper().readTree(
                "{\"n\":10,\"tags\":[\"a\",\"a\",\"b\",\"c\"]}");
        List<String> boundedProblems = validator.validate(badBounded, schemas.get("BoundedTypes"), Direction.SCHEMA, true);
        Assertions.assertThat(boundedProblems)
                .anySatisfy(p -> Assertions.assertThat(p).contains("exclusiveMinimum 10"))
                .anySatisfy(p -> Assertions.assertThat(p).contains("more than maxItems 3"))
                .anySatisfy(p -> Assertions.assertThat(p).contains("duplicate items"));

        JsonNode underBounded = Json.mapper().readTree("{\"n\":20,\"tags\":[\"only\"]}");
        List<String> underProblems = validator.validate(underBounded, schemas.get("BoundedTypes"), Direction.RESPONSE, true);
        Assertions.assertThat(underProblems)
                .anySatisfy(p -> Assertions.assertThat(p).contains("exclusiveMaximum 20"))
                .anySatisfy(p -> Assertions.assertThat(p).contains("less than minItems 2"))
                .anySatisfy(p -> Assertions.assertThat(p).contains("missing required property 'id'"));

        Schema<?> oas30Exclusive = new Schema<>().type("integer")
                .minimum(BigDecimal.ZERO).exclusiveMinimum(true)
                .maximum(BigDecimal.TEN).exclusiveMaximum(true);
        Assertions.assertThat(validator.validate(Json.mapper().readTree("0"), oas30Exclusive, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("exclusive minimum 0"));
        Assertions.assertThat(validator.validate(Json.mapper().readTree("10"), oas30Exclusive, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("exclusive maximum 10"));

        Assertions.assertThat(validator.validate(Json.mapper().readTree("{\"n\":11.1}"),
                schemas.get("BoundedTypes"), Direction.SCHEMA, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("not a multiple of 2.5"))
                .anySatisfy(p -> Assertions.assertThat(p).contains("minProperties 2"));

        Assertions.assertThat(validator.validate(Json.mapper().readTree("null"),
                schemas.get("NullableByEnum"), Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(validator.validate(Json.mapper().readTree("null"),
                schemas.get("NullableByOneOf"), Direction.REQUEST, true)).isEmpty();
    }

    @Test
    void shouldRejectCoercibleScalarsAndAmbiguousOneOfInStrictMode() throws Exception {
        Schema<?> stringProp = new Schema<>().type("string");
        ExampleValueValidator lenient = new ExampleValueValidator(Map.of());
        ExampleValueValidator strict = ExampleValueValidator.strict(Map.of());

        JsonNode numericNode = Json.mapper().readTree("866");
        Assertions.assertThat(lenient.validate(numericNode, stringProp, Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(strict.validate(numericNode, stringProp, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("is integer but schema type is [string]"));

        Schema<?> overlappingOneOf = new Schema<>().oneOf(List.of(
                new Schema<>().type("object").addProperty("name", new Schema<>().type("string")),
                new Schema<>().type("object").addProperty("name", new Schema<>().type("string"))));
        JsonNode ambiguous = Json.mapper().readTree("{\"name\":\"tag\"}");
        Assertions.assertThat(lenient.validate(ambiguous, overlappingOneOf, Direction.REQUEST, true)).isEmpty();
        Assertions.assertThat(strict.validate(ambiguous, overlappingOneOf, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("matches 2 oneOf variants"));
    }

    @Test
    void shouldRejectEmbeddedJsonStringsAndValidateSiblingKeywordsAlongsideUnionsInStrictMode() throws Exception {
        ExampleValueValidator strict = ExampleValueValidator.strict(Map.of());

        Schema<?> optionsSchema = new Schema<>().type("object")
                .addProperty("options", new Schema<>().type("object")
                        .addProperty("count", new Schema<>().type("integer")));
        JsonNode stringifiedOptions = Json.mapper().readTree("{\"options\":\"{\\\"count\\\":12}\"}");
        Assertions.assertThat(strict.validate(stringifiedOptions, optionsSchema, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("is string but schema type is [object]"));

        Schema<?> unionWithSiblingRequired = new Schema<>()
                .type("object")
                .required(List.of("common"))
                .addProperty("common", new Schema<>().type("string"))
                .oneOf(List.of(
                        new Schema<>().type("object").required(List.of("a"))
                                .addProperty("a", new Schema<>().type("string")),
                        new Schema<>().type("object").required(List.of("b"))
                                .addProperty("b", new Schema<>().type("integer"))));
        JsonNode missingSibling = Json.mapper().readTree("{\"a\":\"ok\"}");
        Assertions.assertThat(strict.validate(missingSibling, unionWithSiblingRequired, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("missing required property 'common'"));

        JsonNode withSibling = Json.mapper().readTree("{\"common\":\"yes\",\"a\":\"ok\"}");
        Assertions.assertThat(strict.validate(withSibling, unionWithSiblingRequired, Direction.REQUEST, true)).isEmpty();
    }

    @Test
    void shouldEnforceStrictOneOfCardinalityAndEnumChecksForExplicitNull() throws Exception {
        ExampleValueValidator strict = ExampleValueValidator.strict(Map.of());
        JsonNode nullNode = Json.mapper().readTree("null");

        Schema<?> nullableString = new Schema<>();
        nullableString.setTypes(Set.of("string", "null"));
        Schema<?> nullOnly = new Schema<>();
        nullOnly.setTypes(Set.of("null"));
        Schema<?> ambiguousNullOneOf = new Schema<>().oneOf(List.of(nullableString, nullOnly));
        Assertions.assertThat(strict.validate(nullNode, ambiguousNullOneOf, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("matches 2 oneOf variants"));

        Schema<?> unambiguousNullOneOf = new Schema<>().oneOf(List.of(nullableString, new Schema<>().type("integer")));
        Assertions.assertThat(strict.validate(nullNode, unambiguousNullOneOf, Direction.REQUEST, true)).isEmpty();

        Schema<String> enumExcludingNull = new Schema<>();
        enumExcludingNull.setTypes(Set.of("string", "null"));
        enumExcludingNull.setEnum(List.of("a", "b"));
        Assertions.assertThat(strict.validate(nullNode, enumExcludingNull, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("is not one of"));

        Schema<String> enumIncludingNull = new Schema<>();
        enumIncludingNull.setTypes(Set.of("string", "null"));
        enumIncludingNull.setEnum(Arrays.asList("a", null));
        Assertions.assertThat(strict.validate(nullNode, enumIncludingNull, Direction.REQUEST, true)).isEmpty();
    }

    @Test
    void shouldValidateNormalizedRefSiblingConstraintsNullOnlyOneOfAndConstNullInStrictMode() throws Exception {
        Schema<?> minOne = new Schema<>().type("integer").minimum(BigDecimal.ONE);
        Schema<?> refWithSiblingMin = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/MinOne")))
                .minimum(BigDecimal.valueOf(12));
        ExampleValueValidator strict = ExampleValueValidator.strict(Map.of("MinOne", minOne));

        Assertions.assertThat(strict.validate(Json.mapper().readTree("2"), refWithSiblingMin, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("minimum 12"));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("12"), refWithSiblingMin, Direction.REQUEST, true))
                .isEmpty();

        Schema<?> nullOnlyBranch = new Schema<>();
        nullOnlyBranch.setTypes(Set.of("null"));
        Schema<?> nullOnlyOneOf = new Schema<>().oneOf(List.of(nullOnlyBranch));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("12"), nullOnlyOneOf, Direction.REQUEST, true))
                .isNotEmpty();
        Assertions.assertThat(strict.validate(Json.mapper().readTree("null"), nullOnlyOneOf, Direction.REQUEST, true))
                .isEmpty();

        Schema<?> constNull = new Schema<>();
        constNull.setConst(Json.mapper().nullNode());
        Assertions.assertThat(strict.validate(Json.mapper().readTree("\"wrong\""), constNull, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("does not match const"));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("\"null\""), constNull, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("does not match const"));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("{}"), constNull, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("does not match const"));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("null"), constNull, Direction.REQUEST, true))
                .isEmpty();
    }

    @Test
    void shouldRejectSiblingAllOfPropertiesOnClosedBranchInStrictMode() throws Exception {
        Schema<?> closedBranch = new Schema<>().type("object")
                .properties(Map.of("code", new Schema<>().type("string")))
                .required(List.of("code"))
                .additionalProperties(false);
        Schema<?> optionalFlagBranch = new Schema<>().type("object")
                .properties(Map.of("flag", new Schema<>().type("boolean")));
        Schema<?> composed = new Schema<>().allOf(List.of(closedBranch, optionalFlagBranch));

        ExampleValueValidator strict = ExampleValueValidator.strict(Map.of());
        Assertions.assertThat(strict.validate(Json.mapper().readTree("{\"code\":\"ok\",\"flag\":true}"), composed, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("property 'flag' is not allowed"));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("{\"code\":\"ok\"}"), composed, Direction.REQUEST, true))
                .isEmpty();
    }

    @Test
    void shouldValidatePatternPropertiesValueSchemas() throws Exception {
        Schema<?> options = new Schema<>().type("object")
                .patternProperties(Map.of("^x-", new Schema<>().type("integer")))
                .additionalProperties(false);

        ExampleValueValidator strict = ExampleValueValidator.strict(Map.of());
        Assertions.assertThat(strict.validate(Json.mapper().readTree("{\"x-count\":\"wrong\"}"), options, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("x-count"));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("{\"x-count\":42}"), options, Direction.REQUEST, true))
                .isEmpty();
        Assertions.assertThat(strict.validate(Json.mapper().readTree("{\"other\":1}"), options, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("property 'other' is not allowed"));
    }

    @Test
    void shouldRejectDegenerateEmptyExampleForOneOfWithWritablePropertiesAndValidateDeepAllOfNulls() throws Exception {
        Schema<?> union = new Schema<>().oneOf(List.of(
                new Schema<>(),
                new Schema<>().type("object").addProperty("psuData", new Schema<>().type("string"))));
        ExampleValueValidator strict = ExampleValueValidator.strict(Map.of());
        Assertions.assertThat(strict.acceptsExample(Json.mapper().readTree("{}"), union, Direction.REQUEST)).isFalse();

        Schema<?> taxItem = new Schema<>().allOf(List.of(
                new Schema<>().type("object").addProperty("taxCode", new Schema<>().type("string"))));
        Schema<?> memoItem = new Schema<>().allOf(List.of(
                new Schema<>().type("object").addProperty("taxItems", new Schema<>().type("array").items(taxItem))));
        Schema<?> creditMemo = new Schema<>().allOf(List.of(
                new Schema<>().type("object").addProperty("items", new Schema<>().type("array").items(memoItem))));

        Assertions.assertThat(strict.validate(
                        Json.mapper().readTree("{\"items\":[{\"taxItems\":[{\"taxCode\":null}]}]}"),
                        creditMemo, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("taxCode"));
    }

    @Test
    void shouldResolveChainedCustomReferencesNullableRefToOneOfAndUnresolvedRefs() throws Exception {
        Schema<?> nullableStr = new Schema<>();
        nullableStr.setTypes(Set.of("string", "null"));
        Schema<?> nullOnly = new Schema<>();
        nullOnly.setTypes(Set.of("null"));
        Schema<?> leaf = new Schema<>().oneOf(List.of(nullableStr, nullOnly));
        Schema<?> mid = new Schema<>().$ref("ext://leaf");
        Schema<?> cycleA = new Schema<>().$ref("ext://cycleB");
        Schema<?> cycleB = new Schema<>().$ref("ext://cycleA");
        Map<String, Schema<?>> external = Map.of(
                "ext://mid", mid,
                "ext://leaf", leaf,
                "ext://cycleA", cycleA,
                "ext://cycleB", cycleB);

        ExampleValueValidator strict = ExampleValueValidator.strict(Map.of(), external::get);

        Schema<?> nullableRefToMid = new Schema<>().$ref("ext://mid").nullable(true);
        Assertions.assertThat(strict.validate(Json.mapper().readTree("null"), nullableRefToMid, Direction.REQUEST, true))
                .isNotEmpty();

        Schema<String> nullableRefWithEnum = new Schema<>();
        nullableRefWithEnum.set$ref("ext://leaf");
        nullableRefWithEnum.setNullable(true);
        nullableRefWithEnum.setEnum(List.of("only"));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("null"), nullableRefWithEnum, Direction.REQUEST, true))
                .isNotEmpty();

        Assertions.assertThat(strict.validate(Json.mapper().readTree("\"ok\""), new Schema<>().$ref("ext://missing"), Direction.REQUEST, true))
                .isEmpty();
        Assertions.assertThat(strict.validate(Json.mapper().readTree("\"ok\""), new Schema<>().$ref("ext://cycleA"), Direction.REQUEST, true))
                .isEmpty();

        Schema<?> boolFalse = new Schema<>();
        boolFalse.setBooleanSchemaValue(false);
        Schema<?> boolTrue = new Schema<>();
        boolTrue.setBooleanSchemaValue(true);
        Assertions.assertThat(strict.validate(Json.mapper().readTree("\"x\""), boolFalse, Direction.REQUEST, true))
                .anySatisfy(p -> Assertions.assertThat(p).contains("disallowed by boolean false schema"));
        Assertions.assertThat(strict.validate(Json.mapper().readTree("\"x\""), boolTrue, Direction.REQUEST, true))
                .isEmpty();
    }
}
