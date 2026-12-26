package com.endava.cats.util;

import com.endava.cats.exception.CatsUsageException;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class OpenApiUtilsTest {

    @Test
    void shouldFollowEscapedLocalPathReferencesAndStopAtCycles() {
        PathItem orders = new PathItem().get(new Operation());
        PathItem alias = new PathItem().$ref("#/components/pathItems/Orders");
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/orders", alias))
                .components(new Components().addPathItem("Orders", orders));

        Assertions.assertThat(OpenApiUtils.resolvePathItem(api, "#/paths/~1orders")).isSameAs(orders);
        Assertions.assertThatCode(() -> OpenApiUtils.requireOperationPaths(api)).doesNotThrowAnyException();

        orders.set$ref("#/paths/~1orders");
        Assertions.assertThat(OpenApiUtils.resolvePathItem(api, "#/paths/~1orders")).isNull();
        Assertions.assertThatThrownBy(() -> OpenApiUtils.requireOperationPaths(api)).isInstanceOf(CatsUsageException.class);
    }

    @Test
    void shouldRejectMissingOpenApiAndPaths() {
        OpenAPI apiWithoutPaths = new OpenAPI();
        Assertions.assertThatThrownBy(() -> OpenApiUtils.requireOperationPaths(null))
                .isInstanceOf(IllegalArgumentException.class);
        Assertions.assertThatThrownBy(() -> OpenApiUtils.requireOperationPaths(apiWithoutPaths))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldReadFromHttpLocationAndReturnNll() throws Exception {
        String location = "http://google.com/opn.yml";

        OpenAPI openAPI = OpenApiUtils.readOpenApi(location);
        Assertions.assertThat(openAPI).isNull();
    }

    @Test
    void shouldReturnProvidedContentType() {
        Content content = Mockito.mock(Content.class);
        MediaType mediaType = Mockito.mock(MediaType.class);
        Mockito.when(content.get("app/json")).thenReturn(mediaType);

        MediaType result = OpenApiUtils.getMediaTypeFromContent(content, "app/json");
        Assertions.assertThat(result).isEqualTo(mediaType);
    }

    @Test
    void shouldReturnDefaultContentType() {
        Content content = Mockito.mock(Content.class);
        MediaType mediaType = Mockito.mock(MediaType.class);
        Mockito.when(content.get("app/json")).thenReturn(mediaType);

        MediaType result = OpenApiUtils.getMediaTypeFromContent(content, "non-app/json");
        Assertions.assertThat(result).isNull();
    }

    @Test
    void shouldReturnContentTypeWhenContainingCharset() {
        Content content = Mockito.mock(Content.class);
        MediaType mediaType = Mockito.mock(MediaType.class);
        MediaType mediaTypeCharset = Mockito.mock(MediaType.class);

        Mockito.when(content.get("app/json")).thenReturn(mediaType);
        Mockito.when(content.entrySet()).thenReturn(Set.of(new AbstractMap.SimpleEntry<>("app/json2", mediaTypeCharset)));
        MediaType actual = OpenApiUtils.getMediaTypeFromContent(content, "app/json2");
        Assertions.assertThat(actual).isSameAs(mediaTypeCharset).isNotSameAs(mediaType);
    }

    @Test
    void shouldReturnTrueWhenContentTypeWithCharset() {
        Content content = Mockito.mock(Content.class);
        Mockito.when(content.keySet()).thenReturn(Set.of("application/json;charset=UTF-8", "application/v1+json"));

        boolean actual = OpenApiUtils.hasContentType(content, List.of("application/v1+json", "application\\/.*\\+?json;?.*"));
        Assertions.assertThat(actual).isTrue();
    }

    @Test
    void shouldReturnFalseWhenContentTypeWithCharset() {
        Content content = Mockito.mock(Content.class);
        Mockito.when(content.keySet()).thenReturn(Set.of("application/hml"));

        boolean actual = OpenApiUtils.hasContentType(content, List.of("application/v1+json", "application\\/.*\\+?json;?.*"));
        Assertions.assertThat(actual).isFalse();
    }

    @Test
    void shouldNotParseContentType() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/petstore-invalid-content.yml");
        Map<String, Schema> schemaMap = OpenApiUtils.getSchemas(openAPI, List.of("application\\/.*\\+?json;?.*"));
        Assertions.assertThat(schemaMap).containsKey("ThePet");

        Schema<?> badRequest = schemaMap.get("BadRequest");
        Assertions.assertThat(badRequest).isNotNull();
        Assertions.assertThat(badRequest.getProperties()).isNull();
    }

    @Test
    void shouldReturnRequestBodies() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> requestBodies = OpenApiUtils.getRequestBodies(openAPI);

        Assertions.assertThat(requestBodies).containsExactly("UserArray", "PetB");
    }

    @Test
    void shouldReturnComponentsSchemas() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> requestBodies = OpenApiUtils.getSchemas(openAPI);

        Assertions.assertThat(requestBodies).containsExactly("Order", "Category", "User", "Tag", "Pet", "ApiResponse", "body", "body_1");
    }

    @Test
    void shouldReturnResponses() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/petstore.yml");
        Set<String> requestBodies = OpenApiUtils.getResponses(openAPI);

        Assertions.assertThat(requestBodies).containsExactly("BadRequest");
    }

    @Test
    void shouldReturnSecuritySchemas() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> requestBodies = OpenApiUtils.getSecuritySchemes(openAPI);

        Assertions.assertThat(requestBodies).containsExactly("petstore_auth", "api_key");
    }

    @Test
    void shouldReturnAllParameters() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> requestBodies = OpenApiUtils.getParameters(openAPI);

        Assertions.assertThat(requestBodies).containsExactly("offsetParam");
    }

    @Test
    void shouldReturnHeadersFromComponents() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> requestBodies = OpenApiUtils.getHeaders(openAPI);

        Assertions.assertThat(requestBodies).containsExactly("Custom-Header", "Another-Header");
    }

    @Test
    void shouldReturnServers() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/petstore.yml");
        Set<String> requestBodies = OpenApiUtils.getServers(openAPI);

        Assertions.assertThat(requestBodies).containsExactly("http://petstore.swagger.io/api - missing description");
    }

    @Test
    void shouldReturnDeprecatedHeaders() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> requestBodies = OpenApiUtils.getDeprecatedHeaders(openAPI);

        Assertions.assertThat(requestBodies).containsExactly("X-Header-Dep");
    }

    @Test
    void shouldGetInfo() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Info info = OpenApiUtils.getInfo(openAPI);

        Assertions.assertThat(info.getTitle()).isEqualTo("OpenAPI Petstore");
    }

    @Test
    void shouldDocumentationUrl() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        String url = OpenApiUtils.getDocumentationUrl(openAPI);

        Assertions.assertThat(url).isEqualTo("https://openapi-generator.tech");
    }

    @Test
    void shouldGetExtensions() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getExtensions(openAPI);

        Assertions.assertThat(extensions).containsExactly("x-vendor");
    }

    @Test
    void shouldReturnDeprecatedOperations() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getDeprecatedOperations(openAPI);

        Assertions.assertThat(extensions).containsExactly("findPetsByTags");
    }

    @ParameterizedTest
    @CsvSource({"petstore.yml,0", "openapi.yml,1"})
    void shouldReturnMonitoringEndpoints(String contract, int endpoints) throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/" + contract);
        Set<String> extensions = OpenApiUtils.getMonitoringEndpoints(openAPI);

        Assertions.assertThat(extensions).hasSize(endpoints);
    }

    @ParameterizedTest
    @CsvSource({"/status,true", "/v1/health,true", "/api/healthz,true", "/monitoring,true", "/pets,false", "/health/pets,false"})
    void shouldDetectMonitoringEndpoint(String path, boolean expected) {
        Assertions.assertThat(OpenApiUtils.isMonitoringEndpoint(path)).isEqualTo(expected);
    }

    @Test
    void shouldReturnMissingPaginationSupport() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getPathsMissingPaginationSupport(openAPI);

        Assertions.assertThat(extensions).containsExactly("/pet/findByStatus", "/user/login", "/pet/findByTags");
    }

    @Test
    void shouldReturnAllProducesHeaders() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getAllProducesHeaders(openAPI);

        Assertions.assertThat(extensions).containsExactly("application/xml", "application/json");
    }

    @Test
    void shouldReturnAllConsumesHeaders() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getAllConsumesHeaders(openAPI);

        Assertions.assertThat(extensions).containsExactly("application/json", "multipart/form-data", "application/x-www-form-urlencoded");
    }

    @Test
    void shouldReturnAllResponseCodes() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getAllResponseCodes(openAPI);

        Assertions.assertThat(extensions).containsExactly("200", "400", "404", "405", "default");
    }

    @Test
    void shouldReturnAllHttpMethods() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getUsedHttpMethods(openAPI);

        Assertions.assertThat(extensions).containsExactly("DELETE", "POST", "GET", "PUT", "PATCH");
    }

    @Test
    void shouldSearchHeaders() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.searchHeader(openAPI, "apikey", "none");

        Assertions.assertThat(extensions).containsExactly("api_key");
    }

    @Test
    void shouldGetAllTags() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getAllTags(openAPI);

        Assertions.assertThat(extensions).containsExactly("store", "user", "pet");
    }

    @Test
    void shouldGetApiVersions() throws Exception {
        OpenAPI openAPI = OpenApiUtils.readOpenApi("src/test/resources/openapi.yml");
        Set<String> extensions = OpenApiUtils.getApiVersions(openAPI);

        Assertions.assertThat(extensions).containsExactly("v3");
    }

    @ParameterizedTest
    @CsvSource({"/pets/{id},id", "/pets/{id}/status,id", "/pets/{id}/status/{status},id|status"})
    void shouldGetPathVariables(String path, String variables) {
        Set<String> pathVariables = OpenApiUtils.getPathVariables(path);

        Assertions.assertThat(pathVariables).containsExactlyInAnyOrder(variables.split("\\|"));
    }

    @Test
    void shouldResolveComponentParametersRequestBodiesAndApiResponses() {
        Parameter targetParam = new Parameter().name("limit").in("query");
        RequestBody targetBody = new RequestBody().description("resolvedBody");
        ApiResponse targetResp = new ApiResponse().description("resolvedResp");

        OpenAPI api = new OpenAPI().components(new Components()
                .addParameters("LimitParam", targetParam)
                .addRequestBodies("OrderBody", targetBody)
                .addResponses("OkResp", targetResp));

        Parameter refParam = new Parameter().$ref("#/components/parameters/LimitParam");
        RequestBody refBody = new RequestBody().$ref("#/components/requestBodies/OrderBody");
        ApiResponse refResp = new ApiResponse().$ref("#/components/responses/OkResp");

        Assertions.assertThat(OpenApiUtils.resolveParameter(refParam, api)).isSameAs(targetParam);
        Assertions.assertThat(OpenApiUtils.resolveRequestBody(refBody, api)).isSameAs(targetBody);
        Assertions.assertThat(OpenApiUtils.resolveApiResponse(refResp, api)).isSameAs(targetResp);

        PathItem pathItem = new PathItem().addParametersItem(refParam);
        Operation op = new Operation().addParametersItem(targetParam);
        Assertions.assertThat(OpenApiUtils.collectPathAndOperationParameters(pathItem, op, api)).hasSize(2);
    }

    @Test
    void shouldDefaultSwagger2NonFileFormDataToFormUrlEncodedWhilePreservingMultipartAndFiles(@TempDir Path tempDir) throws Exception {
        Path spec = tempDir.resolve("swagger2-form.json");
        Files.writeString(spec, """
                {
                  "swagger": "2.0",
                  "info": { "title": "Form Test", "version": "1.0" },
                  "parameters": {
                    "SharedDesc": { "name": "description", "in": "formData", "type": "string" }
                  },
                  "paths": {
                    "/plain": {
                      "put": {
                        "parameters": [
                          { "name": "description", "in": "formData", "type": "string" }
                        ],
                        "responses": { "200": { "description": "ok" } }
                      }
                    },
                    "/ref-plain": {
                      "post": {
                        "parameters": [
                          { "$ref": "#/parameters/SharedDesc" }
                        ],
                        "responses": { "200": { "description": "ok" } }
                      }
                    },
                    "/upload": {
                      "post": {
                        "parameters": [
                          { "name": "file", "in": "formData", "type": "file" },
                          { "name": "note", "in": "formData", "type": "string" }
                        ],
                        "responses": { "200": { "description": "ok" } }
                      }
                    },
                    "/explicit-multipart": {
                      "post": {
                        "consumes": ["multipart/form-data"],
                        "parameters": [
                          { "name": "description", "in": "formData", "type": "string" }
                        ],
                        "responses": { "200": { "description": "ok" } }
                      }
                    }
                  }
                }
                """);

        OpenAPI openAPI = OpenApiUtils.readOpenApi(spec.toString());

        Assertions.assertThat(openAPI.getPaths().get("/plain").getPut().getRequestBody().getContent().keySet())
                .containsExactly("application/x-www-form-urlencoded");
        Assertions.assertThat(openAPI.getPaths().get("/ref-plain").getPost().getRequestBody().getContent().keySet())
                .containsExactly("application/x-www-form-urlencoded");
        Assertions.assertThat(openAPI.getPaths().get("/upload").getPost().getRequestBody().getContent().keySet())
                .containsExactly("multipart/form-data");
        Assertions.assertThat(openAPI.getPaths().get("/explicit-multipart").getPost().getRequestBody().getContent().keySet())
                .containsExactly("multipart/form-data");
    }

    @Test
    void shouldReparseOpenApiV3SpecWithDuplicateJsonKeysWithoutFallingBackToSwagger2(@TempDir Path tempDir) throws Exception {
        Path spec = tempDir.resolve("duplicate-keys.json");
        Files.writeString(spec, """
                {
                  "openapi": "3.0.0",
                  "info": { "title": "Blog", "version": "1.0" },
                  "paths": {
                    "/api/albums": {
                      "get": { "responses": { "200": { "description": "first" } } },
                      "get": { "responses": { "200": { "description": "second" } } },
                      "post": {
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {
                                "type": "object",
                                "properties": { "title": { "type": "string" } }
                              }
                            }
                          }
                        },
                        "responses": { "201": { "description": "created" } }
                      }
                    }
                  }
                }
                """);

        OpenApiParseResult parseResult = OpenApiUtils.readAsParseResult(spec.toString());
        OpenAPI openAPI = parseResult.getSwaggerParseResult().getOpenAPI();

        Assertions.assertThat(parseResult.getVersion()).isEqualTo(OpenApiParseResult.OpenApiVersion.V30);
        Assertions.assertThat(openAPI.getPaths().get("/api/albums").getPost().getRequestBody()).isNotNull();
        Assertions.assertThat(openAPI.getPaths().get("/api/albums").getPost().getRequestBody().getContent())
                .containsKey("application/json");
    }

    @Test
    void shouldReadSwagger2YamlBeyondTheDefaultSizeLimit(@TempDir Path tempDir) throws Exception {
        Path spec = tempDir.resolve("large-swagger.yaml");
        String padding = ("# " + "x".repeat(1024) + "\n").repeat(3_200);
        Files.writeString(spec, padding + """
                swagger: '2.0'
                info:
                  title: Large contract
                  version: '1'
                paths:
                  /status:
                    get:
                      responses:
                        '200':
                          description: OK
                """);

        OpenApiParseResult result = OpenApiUtils.readAsParseResult(spec.toString());
        Assertions.assertThat(result.getVersion()).isEqualTo(OpenApiParseResult.OpenApiVersion.V20);
        Assertions.assertThat(result.getSwaggerParseResult().getOpenAPI().getPaths()).containsKey("/status");
    }

    @Test
    void shouldPreserveSwagger2AllOfRequiredAndExtractPathVarsBeforeFragmentAndSuffix(@TempDir Path tempDir) throws Exception {
        Path spec = tempDir.resolve("swagger2-allof.yaml");
        Files.writeString(spec, """
                swagger: "2.0"
                info:
                  title: RouteFilter
                  version: "1.0"
                paths:
                  /filters/{name}:
                    put:
                      parameters:
                        - name: name
                          in: path
                          required: true
                          type: string
                        - name: body
                          in: body
                          required: true
                          schema:
                            $ref: '#/definitions/RouteFilter'
                      responses:
                        "200":
                          description: ok
                definitions:
                  RouteFilter:
                    allOf:
                      - properties:
                          location:
                            type: string
                    properties:
                      etag:
                        type: string
                    required:
                      - location
                """);

        OpenAPI openAPI = OpenApiUtils.readAsParseResult(spec.toString()).getSwaggerParseResult().getOpenAPI();
        Assertions.assertThat(openAPI.getComponents().getSchemas().get("RouteFilter").getRequired()).contains("location");
        Assertions.assertThat(OpenApiUtils.getPathVariables("/tags/{ResourceArn}#tagKeys")).containsExactly("ResourceArn");
        Assertions.assertThat(OpenApiUtils.getPathVariables("/{year}/{month}.json?filter={ignored}")).containsExactly("year", "month");

        Path legacyOas3 = tempDir.resolve("legacy-inline-param.yaml");
        Files.writeString(legacyOas3, """
                openapi: 3.0.0
                info:
                  title: LegacyParam
                  version: "1.0"
                paths:
                  /groups/{site_id}:
                    get:
                      parameters:
                        - name: site_id
                          in: path
                          required: true
                          type: integer
                      responses:
                        "200":
                          description: ok
                """);
        OpenAPI oas3 = OpenApiUtils.readAsParseResult(legacyOas3.toString()).getSwaggerParseResult().getOpenAPI();
        Assertions.assertThat(oas3.getPaths().get("/groups/{site_id}").getGet().getParameters().getFirst().getSchema().getType())
                .isEqualTo("integer");
    }

    @Test
    void shouldExtractOnlyLocalResponseComponentReferencesAndDeclaredSchemaNames(@TempDir Path tempDir)
            throws Exception {
        Path spec = Files.writeString(tempDir.resolve("helpers.json"), """
                {
                  "paths": {
                    "/ignored": null,
                    "/items": {"GET": {"responses": {
                      "200": {"$ref":"#/components/responses/Items"},
                      "201": {"$ref":"shared.json#/components/responses/Items"},
                      "204": {"description":"No Content"}
                    }}}
                  },
                  "components": {"schemas": {"Item":{"type":"object"},"Name":{"type":"string"}}}
                }
                """);

        Assertions.assertThat(OpenApiUtils.readComponentResponseRefs(spec.toString()))
                .containsOnlyKeys(String.join("\0", "/items", "get", "200")).containsValue("Items");
        Assertions.assertThat(OpenApiUtils.readDeclaredComponentSchemas(spec.toString()))
                .containsExactlyInAnyOrder("Item", "Name");

        String missing = tempDir.resolve("missing.yml").toString();
        Assertions.assertThat(OpenApiUtils.readComponentResponseRefs(missing)).isEmpty();
        Assertions.assertThat(OpenApiUtils.readDeclaredComponentSchemas(missing)).isEmpty();
        Assertions.assertThat(OpenApiUtils.readComponentResponseRefs(null)).isEmpty();
        Assertions.assertThat(OpenApiUtils.readDeclaredComponentSchemas("https://example.test/api.yml")).isEmpty();
    }

    @Test
    void shouldLetOperationParameterOverridePathLevelRefParameter(@TempDir Path tempDir) throws Exception {
        Path spec = Files.writeString(tempDir.resolve("path-ref-param-override.yaml"), """
                openapi: 3.0.0
                info:
                  title: OverrideTest
                  version: "1.0"
                paths:
                  /query:
                    parameters:
                      - $ref: '#/components/parameters/Action'
                      - $ref: '#/components/parameters/Version'
                    get:
                      parameters:
                        - name: Action
                          in: query
                          required: true
                          schema:
                            type: string
                            enum: [Select]
                      responses:
                        "200":
                          description: ok
                components:
                  parameters:
                    Action:
                      name: Action
                      in: query
                      schema:
                        type: string
                    Version:
                      name: Version
                      in: query
                      schema:
                        type: string
                """);

        OpenAPI openAPI = OpenApiUtils.readOpenApi(spec.toString());
        var params = openAPI.getPaths().get("/query").getGet().getParameters();

        Assertions.assertThat(params).hasSize(2);
        Assertions.assertThat(params).filteredOn(p -> "Action".equals(p.getName())).singleElement()
                .satisfies(p -> Assertions.assertThat(p.getSchema().getEnum()).containsExactly("Select"));
        Assertions.assertThat(params).extracting("name").containsExactlyInAnyOrder("Action", "Version");
    }

    @Test
    void shouldPreserveExplicitSchemaTypeWhenMismatchedStructureKeywordIsPresent() {
        String spec = """
                openapi: 3.0.1
                info:
                  title: Mismatched Structure Keywords
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    ObjectWithItems:
                      type: object
                      items:
                        type: string
                    StringWithItems:
                      type: string
                      items:
                        type: object
                    ArrayWithProperties:
                      type: array
                      items:
                        type: string
                      properties:
                        schema:
                          type: object
                    UntypedArray:
                      items:
                        type: string
                """;

        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(spec);
        var schemas = openAPI.getComponents().getSchemas();

        Assertions.assertThat(schemas.get("ObjectWithItems").getType()).isEqualTo("object");
        Assertions.assertThat(schemas.get("ObjectWithItems").getItems()).isNull();
        Assertions.assertThat(schemas.get("StringWithItems").getType()).isEqualTo("string");
        Assertions.assertThat(schemas.get("StringWithItems").getItems()).isNull();
        Assertions.assertThat(schemas.get("ArrayWithProperties").getType()).isEqualTo("array");
        Assertions.assertThat(schemas.get("ArrayWithProperties").getProperties()).isNullOrEmpty();
        Assertions.assertThat(schemas.get("UntypedArray").getType()).isEqualTo("array");
        Assertions.assertThat(schemas.get("UntypedArray").getItems()).isNotNull();
    }

    @Test
    void shouldPreserveNonTemporalEnumOnDateTimeStringSchema() {
        String spec = """
                openapi: 3.0.1
                info:
                  title: Temporal Enum Conflict
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    ScheduleRequest:
                      type: object
                      required: [send_at]
                      properties:
                        send_at:
                          type: string
                          format: date-time
                          enum:
                            - now
                        valid_date:
                          type: string
                          format: date
                          enum:
                            - '2025-01-15'
                        choice:
                          oneOf:
                            - format: date-time
                              enum:
                                - immediately
                """;

        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(spec);
        var props = openAPI.getComponents().getSchemas().get("ScheduleRequest").getProperties();
        Schema<?> sendAt = (Schema<?>) props.get("send_at");
        Schema<?> validDate = (Schema<?>) props.get("valid_date");
        Schema<?> choiceBranch = ((Schema<?>) props.get("choice")).getOneOf().getFirst();

        Assertions.assertThat(sendAt.getEnum().stream().map(Object::toString).toList()).containsExactly("now");
        Assertions.assertThat(sendAt.getFormat()).isNull();
        Assertions.assertThat(validDate.getFormat()).isEqualTo("date");
        Assertions.assertThat(validDate.getEnum()).isNotEmpty();
        Assertions.assertThat(choiceBranch.getEnum().stream().map(Object::toString).toList()).containsExactly("immediately");
        Assertions.assertThat(choiceBranch.getFormat()).isNull();
    }
}
