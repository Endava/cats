package com.endava.cats.report;

import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.OpenApiUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.OpenAPIV3Parser;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class ResponseSchemaValidatorTest {

    @Test
    void shouldValidateOneOfResponseSchemaWithExplicitDiscriminatorMapping() {
        String openApiYaml = """
                openapi: "3.0.1"
                info:
                  title: Billing Plans API
                  version: "1.0.0"
                paths:
                  /billing-plans:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                $ref: '#/components/schemas/PlanListResponse'
                components:
                  schemas:
                    PlanListResponse:
                      type: object
                      required:
                        - items
                      properties:
                        items:
                          type: array
                          items:
                            $ref: '#/components/schemas/PlanResponse'
                    PlanResponse:
                      oneOf:
                        - $ref: '#/components/schemas/FixedPlanResponse'
                        - $ref: '#/components/schemas/MeteredPlanResponse'
                      discriminator:
                        propertyName: planType
                        mapping:
                          FIXED: '#/components/schemas/FixedPlanResponse'
                          METERED: '#/components/schemas/MeteredPlanResponse'
                    PlanResponseBase:
                      type: object
                      required:
                        - planId
                        - planType
                        - name
                      properties:
                        planId:
                          type: string
                        planType:
                          type: string
                          enum: [FIXED, METERED]
                        name:
                          type: string
                    FixedPlanResponse:
                      allOf:
                        - $ref: '#/components/schemas/PlanResponseBase'
                    MeteredPlanResponse:
                      allOf:
                        - $ref: '#/components/schemas/PlanResponseBase'
                        - type: object
                          required:
                            - billingSchedule
                          properties:
                            billingSchedule:
                              type: array
                              items:
                                type: string
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(openApiYaml, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        Schema<?> responseSchema = openAPI.getPaths().get("/billing-plans").getGet()
                .getResponses().get("200").getContent().get("application/json").getSchema();

        FuzzingData data = FuzzingData.builder()
                .openApi(openAPI)
                .schemaMap(schemas)
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", responseSchema)))
                .build();

        CatsResponse validFixedPlanResponse = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json")
                .body("{\"items\":[{\"planId\":\"plan_1\",\"planType\":\"FIXED\",\"name\":\"Standard Monthly Plan\"}]}")
                .build();

        ResponseSchemaValidator validator = new ResponseSchemaValidator();
        ResponseSchemaValidator.ValidationResult result = validator.validate(validFixedPlanResponse, data);

        Assertions.assertThat(result.performed()).isTrue();
        Assertions.assertThat(result.isValid()).isTrue();
        Assertions.assertThat(result.errors()).isEmpty();
        Assertions.assertThat(result.details()).isEmpty();

        // Second call hits compiledByIdentity cache
        Assertions.assertThat(validator.validate(validFixedPlanResponse, data).isValid()).isTrue();

        // Different Schema instance with same $ref hits compiledByKey cache
        Schema<?> sameRefSchema = new Schema<>().$ref("#/components/schemas/PlanListResponse");
        FuzzingData sameRefData = FuzzingData.builder()
                .openApi(openAPI)
                .schemaMap(schemas)
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", sameRefSchema)))
                .build();
        Assertions.assertThat(validator.validate(validFixedPlanResponse, sameRefData).isValid()).isTrue();

        // Invalid response body with > 5 errors truncates details()
        ResponseSchemaValidator.ValidationResult manyErrors = ResponseSchemaValidator.ValidationResult.invalid(
                List.of("e1", "e2", "e3", "e4", "e5", "e6", "e7"));
        Assertions.assertThat(manyErrors.details()).contains("... and 2 more validation errors");

        // Null data / missing schema / invalid JSON body
        Assertions.assertThat(validator.validate(validFixedPlanResponse, null).performed()).isFalse();
        Assertions.assertThat(validator.validate(validFixedPlanResponse, FuzzingData.builder().build()).performed()).isFalse();
        CatsResponse unmappedCodeResponse = CatsResponse.builder().responseCode(204).responseContentType("application/json").body("").build();
        Assertions.assertThat(validator.validate(unmappedCodeResponse, data).performed()).isFalse();
        CatsResponse malformedBodyResponse = CatsResponse.builder().responseCode(200).responseContentType("application/json").body("{not-json").build();
        Assertions.assertThat(validator.validate(malformedBodyResponse, data).isValid()).isFalse();
    }

    @Test
    void shouldValidateSpringDocOpenApi31OneOfWithBaseSchemaAndImplicitDiscriminatorMapping() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Pet Shelter API", "version": "1.0.0" },
                  "paths": {
                    "/pets/{petId}": {
                      "get": {
                        "responses": {
                          "200": {
                            "description": "OK",
                            "content": {
                              "application/json": {
                                "schema": { "$ref": "#/components/schemas/PetAdoptionResponse" }
                              }
                            }
                          }
                        }
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "PetAdoptionResponse": {
                        "type": "object",
                        "required": ["adoptionId", "pet"],
                        "properties": {
                          "adoptionId": { "type": "string" },
                          "pet": {
                            "oneOf": [
                              { "$ref": "#/components/schemas/Pet" },
                              { "$ref": "#/components/schemas/Cat" },
                              { "$ref": "#/components/schemas/Dog" },
                              { "$ref": "#/components/schemas/Lizard" }
                            ]
                          }
                        }
                      },
                      "Pet": {
                        "discriminator": { "propertyName": "petType" },
                        "properties": { "petType": { "type": "string" } },
                        "required": ["petType"]
                      },
                      "Cat": {
                        "allOf": [
                          { "$ref": "#/components/schemas/Pet" },
                          {
                            "type": "object",
                            "properties": {
                              "huntingSkill": { "type": "string" }
                            }
                          }
                        ]
                      },
                      "Dog": {
                        "allOf": [
                          { "$ref": "#/components/schemas/Pet" },
                          {
                            "type": "object",
                            "properties": {
                              "breed": { "type": "string" }
                            }
                          }
                        ],
                        "required": ["breed"]
                      },
                      "Puppy": {
                        "allOf": [
                          { "$ref": "#/components/schemas/Dog" },
                          {
                            "type": "object",
                            "properties": {
                              "monthsOld": { "type": "integer" }
                            }
                          }
                        ]
                      },
                      "Lizard": {
                        "allOf": [
                          { "$ref": "#/components/schemas/Pet" },
                          {
                            "type": "object",
                            "properties": {
                              "lovesRocks": { "type": "boolean" }
                            }
                          }
                        ]
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(openApiJson, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        Schema<?> responseSchema = openAPI.getPaths().get("/pets/{petId}").getGet()
                .getResponses().get("200").getContent().get("application/json").getSchema();

        FuzzingData data = FuzzingData.builder()
                .openApi(openAPI)
                .schemaMap(schemas)
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", responseSchema)))
                .build();

        CatsResponse validLizardResponse = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json")
                .body("{\"adoptionId\":\"adopt_1\",\"pet\":{\"petType\":\"LIZARD\",\"lovesRocks\":true}}")
                .build();

        ResponseSchemaValidator validator = new ResponseSchemaValidator();
        ResponseSchemaValidator.ValidationResult result = validator.validate(validLizardResponse, data);

        Assertions.assertThat(result.performed()).isTrue();
        Assertions.assertThat(result.isValid()).isTrue();
        Assertions.assertThat(result.errors()).isEmpty();

        CatsResponse validPuppyResponse = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json")
                .body("{\"adoptionId\":\"adopt_2\",\"pet\":{\"petType\":\"PUPPY\",\"breed\":\"Beagle\",\"monthsOld\":3}}")
                .build();
        ResponseSchemaValidator.ValidationResult puppyResult = validator.validate(validPuppyResponse, data);
        Assertions.assertThat(puppyResult.isValid()).isTrue();

        // Also exercise root-level error formatting and defaultMapping discriminator rewriting
        Schema<?> rootIntSchema = new Schema<>().type("integer").types(Set.of("integer"));
        Schema<?> discWithDefaultMapping = new Schema<>().type("object")
                .discriminator(new Discriminator()
                        .propertyName("kind")
                        .mapping(Map.of("cat", "Cat", "ext", "https://external.example/Dog")));
        OpenAPI rootApi = new OpenAPI();
        FuzzingData rootIntData = FuzzingData.builder()
                .openApi(rootApi)
                .schemaMap(Map.of("Poly", discWithDefaultMapping, "Cat", new Schema<>().type("object")))
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", rootIntSchema)))
                .build();
        CatsResponse stringInsteadOfInt = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json")
                .body("\"not-an-int\"")
                .build();
        ResponseSchemaValidator.ValidationResult rootErr = validator.validate(stringInsteadOfInt, rootIntData);
        Assertions.assertThat(rootErr.isValid()).isFalse();
        Assertions.assertThat(rootErr.details()).startsWith("$:");

        // Cover explicit discriminator mapping on parent schema with oneOf children (lines 209-214)
        Schema<?> parentWithExplicitMap = new Schema<>().type("object")
                .discriminator(new Discriminator()
                        .propertyName("kind")
                        .mapping(Map.of("CUSTOM_DOG", "#/components/schemas/DogChild")))
                .properties(Map.of("kind", new Schema<>().type("string")));
        Schema<?> dogChild = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/ParentWithMap"),
                new Schema<>().type("object").properties(Map.of("bark", new Schema<>().type("boolean")))));
        Schema<?> unionSchema = new Schema<>().oneOf(List.of(
                new Schema<>().$ref("#/components/schemas/ParentWithMap"),
                new Schema<>().$ref("#/components/schemas/DogChild")));
        Map<String, Schema> mapWithNullEntry = new HashMap<>();
        mapWithNullEntry.put("ParentWithMap", parentWithExplicitMap);
        mapWithNullEntry.put("DogChild", dogChild);
        mapWithNullEntry.put("UnionSchema", unionSchema);
        mapWithNullEntry.put("NullSchema", null);
        FuzzingData explicitMapData = FuzzingData.builder()
                .openApi(new OpenAPI())
                .schemaMap(mapWithNullEntry)
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", unionSchema)))
                .build();
        CatsResponse dogResp = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json")
                .body("{\"kind\":\"CUSTOM_DOG\",\"bark\":true}")
                .build();
        Assertions.assertThat(validator.validate(dogResp, explicitMapData).isValid()).isTrue();
    }

    @Test
    void shouldPruneSpringDocBaseSchemaWhenGeneratorStoredOriginalSchemaSnapshots() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Notifications API", "version": "1.0.0" },
                  "paths": {
                    "/notifications/{notificationId}": {
                      "get": {
                        "responses": {
                          "200": {
                            "description": "OK",
                            "content": { "application/json": { "schema": { "$ref": "#/components/schemas/NotificationOut" } } }
                          }
                        }
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "NotificationOut": {
                        "type": "object",
                        "required": ["notificationId", "channel"],
                        "properties": {
                          "notificationId": { "type": "string" },
                          "channel": {
                            "oneOf": [
                              { "$ref": "#/components/schemas/Channel" },
                              { "$ref": "#/components/schemas/SmsChannel" },
                              { "$ref": "#/components/schemas/EmailChannel" }
                            ]
                          }
                        }
                      },
                      "Channel": {
                        "discriminator": { "propertyName": "type" },
                        "properties": { "type": { "type": "string" } },
                        "required": ["type"]
                      },
                      "EmailChannel": {
                        "allOf": [
                          { "$ref": "#/components/schemas/Channel" },
                          { "type": "object", "properties": { "emailAddress": { "type": "string" } } }
                        ],
                        "required": ["emailAddress"]
                      },
                      "SmsChannel": {
                        "allOf": [
                          { "$ref": "#/components/schemas/Channel" },
                          { "type": "object", "properties": { "phoneNumber": { "type": "string" } } }
                        ]
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(openApiJson, null, null).getOpenAPI();
        Map<String, Schema> schemas = new HashMap<>(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));
        schemas.put("EmailChannel" + CatsModelUtils.ORIGINAL_SCHEMA_SUFFIX, schemas.get("EmailChannel"));
        Schema<?> responseSchema = openAPI.getPaths().get("/notifications/{notificationId}").getGet()
                .getResponses().get("200").getContent().get("application/json").getSchema();
        FuzzingData data = FuzzingData.builder()
                .openApi(openAPI)
                .schemaMap(schemas)
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", responseSchema)))
                .build();
        CatsResponse emailResponse = CatsResponse.builder()
                .responseCode(200)
                .responseContentType("application/json")
                .body("{\"notificationId\":\"ntf_1\",\"channel\":{\"type\":\"EMAIL_CHANNEL\",\"emailAddress\":\"jane@example.com\"}}")
                .build();

        ResponseSchemaValidator.ValidationResult result = new ResponseSchemaValidator().validate(emailResponse, data);

        Assertions.assertThat(result.isValid()).isTrue();
        Assertions.assertThat(result.errors()).isEmpty();
    }

    @Test
    void shouldValidateOneOfWithDiscriminatorWhenBranchesShareShapeAndRejectMismatchedBranch() {
        String openApiYaml = """
                openapi: "3.0.1"
                info:
                  title: Routing API
                  version: "1.0.0"
                paths:
                  /rules:
                    post:
                      responses:
                        '201':
                          description: Created
                          content:
                            application/json:
                              schema:
                                $ref: '#/components/schemas/RuleResponse'
                components:
                  schemas:
                    AtomicValueKind:
                      type: string
                      enum: [STRING_VALUE, DECIMAL_VALUE]
                    StringValue:
                      type: object
                      required: [kind, value]
                      properties:
                        kind:
                          $ref: '#/components/schemas/AtomicValueKind'
                        value:
                          type: string
                          minLength: 1
                    DecimalValue:
                      type: object
                      required: [kind, value]
                      properties:
                        kind:
                          $ref: '#/components/schemas/AtomicValueKind'
                        value:
                          type: string
                          pattern: '^-?\\d+(\\.\\d+)?$'
                    AtomicValue:
                      oneOf:
                        - $ref: '#/components/schemas/StringValue'
                        - $ref: '#/components/schemas/DecimalValue'
                      discriminator:
                        propertyName: kind
                        mapping:
                          STRING_VALUE: '#/components/schemas/StringValue'
                          DECIMAL_VALUE: '#/components/schemas/DecimalValue'
                    RuleResponse:
                      type: object
                      required: [value]
                      properties:
                        value:
                          $ref: '#/components/schemas/AtomicValue'
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(openApiYaml, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        Schema<?> responseSchema = openAPI.getPaths().get("/rules").getPost()
                .getResponses().get("201").getContent().get("application/json").getSchema();
        FuzzingData data = FuzzingData.builder()
                .openApi(openAPI)
                .schemaMap(schemas)
                .responseSchemaDefinitions(Map.of("201", Map.of("application/json", responseSchema)))
                .build();

        ResponseSchemaValidator validator = new ResponseSchemaValidator();
        CatsResponse numericStringValue = CatsResponse.builder()
                .responseCode(201).responseContentType("application/json")
                .body("{\"value\":{\"kind\":\"STRING_VALUE\",\"value\":\"20.0122\"}}")
                .build();
        CatsResponse validDecimalValue = CatsResponse.builder()
                .responseCode(201).responseContentType("application/json")
                .body("{\"value\":{\"kind\":\"DECIMAL_VALUE\",\"value\":\"20.0122\"}}")
                .build();
        CatsResponse invalidDecimalValue = CatsResponse.builder()
                .responseCode(201).responseContentType("application/json")
                .body("{\"value\":{\"kind\":\"DECIMAL_VALUE\",\"value\":\"not-a-number\"}}")
                .build();

        Assertions.assertThat(validator.validate(numericStringValue, data).isValid()).isTrue();
        Assertions.assertThat(validator.validate(validDecimalValue, data).isValid()).isTrue();
        Assertions.assertThat(validator.validate(invalidDecimalValue, data).isValid()).isFalse();
    }

    @Test
    void shouldValidatePlainTextRedirectResponseAgainstStringSchemaWithoutJsonParseError() {
        String openApiYaml = """
                openapi: "3.0.3"
                info:
                  title: Redirect Text API
                  version: "1.0.0"
                paths:
                  /short:
                    get:
                      responses:
                        '302':
                          description: Found
                          content:
                            text/plain:
                              schema:
                                type: string
                                minLength: 3
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(openApiYaml, null, null).getOpenAPI();
        Schema<?> responseSchema = openAPI.getPaths().get("/short").getGet()
                .getResponses().get("302").getContent().get("text/plain").getSchema();
        FuzzingData data = FuzzingData.builder()
                .openApi(openAPI)
                .schemaMap(Map.of())
                .responseSchemaDefinitions(Map.of("302", Map.of("text/plain", responseSchema)))
                .build();

        ResponseSchemaValidator validator = new ResponseSchemaValidator();
        CatsResponse validText = CatsResponse.builder()
                .responseCode(302).responseContentType("text/plain; charset=utf-8")
                .body("Found").build();
        CatsResponse tooShortText = CatsResponse.builder()
                .responseCode(302).responseContentType("text/plain")
                .body("No").build();

        Assertions.assertThat(validator.validate(validText, data).isValid()).isTrue();
        Assertions.assertThat(validator.validate(tooShortText, data).isValid()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"/^[a-z]+$/i,ABC,true", "/^[a-z]+$/,ABC,false", "/^[a-z]+$/g,abc,true", "^[a-z]+$,ABC,false"})
    void shouldReadPatternsOfResponsesLikeTheOnesOfRequests(String pattern, String code, boolean valid) {
        Schema<?> schema = new Schema<>().type("object").addProperty("code", new Schema<>().type("string").pattern(pattern));
        FuzzingData data = FuzzingData.builder().openApi(new OpenAPI()).schemaMap(Map.of())
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", schema))).build();
        CatsResponse response = CatsResponse.builder().responseCode(200).responseContentType("application/json")
                .body("{\"code\":\"%s\"}".formatted(code)).build();

        Assertions.assertThat(new ResponseSchemaValidator().validate(response, data).isValid()).isEqualTo(valid);
    }

    @Test
    void shouldStillRejectInvalidObjectPayloadForCustomNonJsonMediaType() {
        String openApiYaml = """
                openapi: "3.0.3"
                info:
                  title: Custom Media Type API
                  version: "1.0.0"
                paths:
                  /custom:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/vnd.company.item:
                              schema:
                                type: object
                                required: [id]
                                properties:
                                  id:
                                    type: string
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(openApiYaml, null, null).getOpenAPI();
        Schema<?> responseSchema = openAPI.getPaths().get("/custom").getGet()
                .getResponses().get("200").getContent().get("application/vnd.company.item").getSchema();
        FuzzingData data = FuzzingData.builder()
                .openApi(openAPI)
                .schemaMap(Map.of())
                .responseSchemaDefinitions(Map.of("200", Map.of("application/vnd.company.item", responseSchema)))
                .build();

        ResponseSchemaValidator validator = new ResponseSchemaValidator();
        CatsResponse missingRequiredField = CatsResponse.builder()
                .responseCode(200).responseContentType("application/vnd.company.item")
                .body("{\"name\":\"only-name\"}").build();

        Assertions.assertThat(validator.validate(missingRequiredField, data).isValid()).isFalse();
    }

    @Test
    void shouldValidateUppercaseAndContractInferredDiscriminatorValuesInOpenApi31Responses() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Parcel Dispatch API", "version": "1.0.0" },
                  "paths": {
                    "/shipments/{id}": {
                      "get": {
                        "responses": {
                          "200": {
                            "description": "OK",
                            "content": {
                              "application/json": {
                                "schema": { "$ref": "#/components/schemas/ShipmentResponse" }
                              }
                            }
                          }
                        }
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "ShipmentResponse": {
                        "type": "object",
                        "required": ["delivery"],
                        "properties": {
                          "delivery": {
                            "oneOf": [
                              { "$ref": "#/components/schemas/DeliveryMethod" },
                              { "$ref": "#/components/schemas/FedEx" },
                              { "$ref": "#/components/schemas/AirMailDeliveryMethod" }
                            ]
                          }
                        }
                      },
                      "DeliveryMethod": {
                        "discriminator": { "propertyName": "mode" },
                        "properties": { "mode": { "type": "string" } },
                        "required": ["mode"]
                      },
                      "FedEx": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryMethod" },
                          { "type": "object", "required": ["trackingCode"], "properties": { "trackingCode": { "type": "string" } } }
                        ]
                      },
                      "AirMailDeliveryMethod": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryMethod" },
                          { "type": "object", "required": ["airportCode"], "properties": { "airportCode": { "type": "string" } } }
                        ]
                      },
                      "ShipmentSummary": {
                        "type": "object",
                        "properties": {
                          "deliveryMethodMode": {
                            "type": "string",
                            "enum": ["FEDEX", "AIR_MAIL"]
                          }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(openApiJson, null, null).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        Schema<?> responseSchema = openAPI.getPaths().get("/shipments/{id}").getGet()
                .getResponses().get("200").getContent().get("application/json").getSchema();
        FuzzingData data = FuzzingData.builder()
                .openApi(openAPI)
                .schemaMap(schemas)
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", responseSchema)))
                .build();

        ResponseSchemaValidator validator = new ResponseSchemaValidator();
        CatsResponse validFedEx = CatsResponse.builder()
                .responseCode(200).responseContentType("application/json")
                .body("{\"delivery\":{\"mode\":\"FEDEX\",\"trackingCode\":\"FX-99\"}}").build();
        CatsResponse validAirMail = CatsResponse.builder()
                .responseCode(200).responseContentType("application/json")
                .body("{\"delivery\":{\"mode\":\"AIR_MAIL\",\"airportCode\":\"OTP\"}}").build();
        CatsResponse invalidMode = CatsResponse.builder()
                .responseCode(200).responseContentType("application/json")
                .body("{\"delivery\":{\"mode\":\"UNKNOWN_MODE\",\"trackingCode\":\"FX-99\"}}").build();

        Assertions.assertThat(validator.validate(validFedEx, data).isValid()).isTrue();
        Assertions.assertThat(validator.validate(validAirMail, data).isValid()).isTrue();
        Assertions.assertThat(validator.validate(invalidMode, data).isValid()).isFalse();
    }
}
