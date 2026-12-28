package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

@QuarkusTest
class SchemaTreeNormalizerTest {
    private static final String PET = """
            type: object
            properties:
              kind: {type: string, const: cat}
              size: {type: [integer, 'null']}
              when: {type: string, format: date, enum: [today, tomorrow]}
              tag: {type: string, items: {type: string}}
              owner:
                $ref: '%s'
                required: [name]
            """;
    private static final String OWNER = "type: object\nproperties:\n  name: {type: string}\n";

    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(strings = {
            "- $ref: '#/components/schemas/Base'\n  required: [name]",
            "- required: [name]\n  $ref: '#/components/schemas/Base'",
            "-   $ref: '#/components/schemas/Base'\n    required:\n      - name",
            "- {$ref: '#/components/schemas/Base', required: [name]}"})
    void shouldKeepRequiredNextToRefInsideYamlLists(String branch) throws IOException {
        Schema<?> child = schemas(read("list.yaml", openApi30("""
                Base:
                  type: object
                  properties:
                    name: {type: string}
                Child:
                  allOf:
                """ + branch.indent(4)))).get("Child");

        Schema<?> first = child.getAllOf().getFirst();
        Assertions.assertThat(first.get$ref()).isNull();
        Assertions.assertThat(first.getRequired()).containsExactly("name");
        Assertions.assertThat(first.getAllOf()).extracting(Schema::get$ref).containsExactly("#/components/schemas/Base");
    }

    @Test
    void shouldStripKeywordsOfOtherTypesInsideYamlLists() throws IOException {
        Schema<?> union = schemas(read("union.yaml", openApi30("""
                Union:
                  oneOf:
                    - type: string
                      items: {type: string}
                    - type: array
                      items: {type: string}
                      properties:
                        name: {type: string}
                """))).get("Union");

        Assertions.assertThat(union.getOneOf()).extracting(Schema::getType).containsExactly("string", "array");
        Assertions.assertThat(union.getOneOf().getFirst().getItems()).isNull();
        Assertions.assertThat(union.getOneOf().getLast().getProperties()).isNull();
    }

    @Test
    void shouldNormalizeSchemasOfReferencedFiles() throws IOException {
        write("models.yaml", "Pet:\n" + PET.formatted("#/Owner").indent(2) + "Owner:\n" + OWNER.indent(2));
        write("pet.yaml", PET.formatted("owner.yaml"));
        write("owner.yaml", OWNER);
        write("models.json", """
                {"Pet": {"type": "object", "properties": {
                  "kind": {"type": "string", "const": "cat"},
                  "size": {"type": ["integer", "null"]},
                  "when": {"type": "string", "format": "date", "enum": ["today", "tomorrow"]},
                  "tag": {"type": "string", "items": {"type": "string"}},
                  "owner": {"$ref": "#/Owner", "required": ["name"]}}},
                 "Owner": {"type": "object", "properties": {"name": {"type": "string"}}}}
                """);

        for (String ref : List.of("models.yaml#/Pet", "pet.yaml", "models.json#/Pet")) {
            OpenAPI openAPI = read("root.yaml", withBody("$ref: '" + ref + "'"));
            Map<String, Schema> properties = resolve(openAPI, body(openAPI)).getProperties();

            Assertions.assertThat(properties.get("kind").getConst()).as(ref).isEqualTo("cat");
            Assertions.assertThat(properties.get("kind").getExtensions()).as(ref).isNull();
            Assertions.assertThat(properties.get("size").getType()).as(ref).isEqualTo("integer");
            Assertions.assertThat(properties.get("size").getNullable()).as(ref).isTrue();
            Assertions.assertThat(List.<Object>copyOf(properties.get("when").getEnum())).as(ref).containsExactly("today", "tomorrow");
            Assertions.assertThat(properties.get("tag").getType()).as(ref).isEqualTo("string");
            Assertions.assertThat(properties.get("owner").getRequired()).as(ref).isEqualTo(List.of("name"));
            Assertions.assertThat(((Schema<?>) resolve(openAPI, (Schema<?>) properties.get("owner").getAllOf().getFirst())).getProperties())
                    .as(ref).containsKey("name");
        }
    }

    @Test
    void shouldNotChangeReferencedExamples() throws IOException {
        write("example.yaml", "value:\n  type: [string, 'null']\n  const: sample\n");

        OpenAPI openAPI = read("root.yaml", withBody("type: object") + "            examples:\n              pet: {$ref: 'example.yaml'}\n");

        String example = CatsModelUtils.getSimpleRef(mediaType(openAPI).getExamples().get("pet").get$ref());
        Assertions.assertThat(String.valueOf(openAPI.getComponents().getExamples().get(example).getValue()))
                .contains("null", "sample").doesNotContain("x-cats");
    }

    @Test
    void shouldRestoreConstInsideCallbacksAndEncodingHeaders() throws IOException {
        OpenAPI openAPI = read("callbacks.yaml", """
                openapi: 3.0.3
                info: {title: callbacks, version: '1'}
                paths:
                  /pets:
                    post:
                      requestBody:
                        content:
                          multipart/form-data:
                            schema: {type: object, properties: {file: {type: string}}}
                            encoding:
                              file:
                                headers:
                                  X-Kind: {schema: {type: string, const: header}}
                      responses: {'200': {description: ok}}
                      callbacks:
                        changed:
                          '{$request.body#/url}':
                            post:
                              parameters:
                                - {name: kind, in: query, schema: {type: string, const: event}}
                              responses: {'200': {description: ok}}
                """);

        var post = openAPI.getPaths().get("/pets").getPost();
        Schema<?> parameter = post.getCallbacks().get("changed").values().iterator().next().getPost().getParameters().getFirst().getSchema();
        Schema<?> header = post.getRequestBody().getContent().get("multipart/form-data").getEncoding().get("file").getHeaders().get("X-Kind").getSchema();

        Assertions.assertThat(parameter.getConst()).isEqualTo("event");
        Assertions.assertThat(parameter.getExtensions()).isNull();
        Assertions.assertThat(header.getConst()).isEqualTo("header");
        Assertions.assertThat(header.getExtensions()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.0", "'3.0'", "3.0.4", "3.0.0-rc2"})
    void shouldNormalizeEveryAcceptedOpenApi30Version(String version) throws IOException {
        Schema<?> pet = schemas(read("version.yaml", openApi30("Pet:\n" + PET.replace("$ref: '%s'", "type: object").indent(2))
                .replace("3.0.3", version))).get("Pet");

        Schema<?> kind = pet.getProperties().get("kind");
        Assertions.assertThat(kind.getConst()).isEqualTo("cat");
        Schema<?> size = pet.getProperties().get("size");
        Assertions.assertThat(size.getType()).isEqualTo("integer");
    }

    @Test
    void shouldLeaveOpenApi31SchemasUnchanged() throws IOException {
        Schema<?> pet = schemas(read("v31.yaml", openApi30("""
                Pet:
                  type: [string, 'null']
                  const: cat
                """).replace("3.0.3", "3.1.0"))).get("Pet");

        Assertions.assertThat(pet.getTypes()).containsExactlyInAnyOrder("string", "null");
        Assertions.assertThat(pet.getConst()).isEqualTo("cat");
        Assertions.assertThat(pet.getExtensions()).isNull();
    }

    @Test
    void shouldStripKeywordsOfOtherTypesInsideYamlListsOfSwagger2Contracts() throws IOException {
        write("models.yaml", "Name:\n  allOf:\n    - type: string\n      items: {type: string}\n");
        Map<String, Schema> schemas = schemas(read("swagger2.yaml", """
                swagger: '2.0'
                info: {title: lists, version: '1'}
                paths:
                  /names:
                    post:
                      parameters:
                        - {name: body, in: body, schema: {$ref: '#/definitions/Holder'}}
                      responses: {'200': {description: ok}}
                definitions:
                  Holder:
                    type: object
                    properties:
                      external: {$ref: 'models.yaml#/Name'}
                      local: {$ref: '#/definitions/Local'}
                  Local:
                    allOf:
                      - type: object
                        items: {type: string}
                        properties:
                          name: {type: string}
                """));

        Assertions.assertThat(schemas.get("Local").getAllOf()).extracting(branch -> ((Schema<?>) branch).getType()).containsExactly("object");
        Assertions.assertThat(schemas.get("Name").getAllOf()).extracting(branch -> ((Schema<?>) branch).getType()).containsExactly("string");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{allOf: [{$ref: '#/definitions/Base'}], properties: {own: {type: string}}, required: [own]}|base,own|own",
            "{type: object, allOf: [{properties: {base: {type: string}}, required: [base]}], properties: {own: {type: string}}}|base,own|base",
            "{allOf: [{allOf: [{$ref: '#/definitions/Base'}], properties: {mid: {type: string}}, required: [mid]}], properties: {own: {type: string}}}|base,mid,own|mid",
            "{$ref: '#/definitions/Base', required: [base]}|base|base"})
    void shouldKeepPropertiesDeclaredNextToAllOfInSwagger2(String declared, String properties, String required) throws IOException {
        String holder = "{type: object, properties: {direct: %1$s, list: {type: array, items: %1$s}, map: {type: object, additionalProperties: %1$s}}}".formatted(declared);
        OpenAPI openAPI = read("composed.yaml", """
                swagger: '2.0'
                info: {title: composed, version: '1'}
                paths:
                  /inline: {post: {parameters: [{name: body, in: body, schema: %s}], responses: {'200': {description: ok}}}}
                definitions:
                  Base: {type: object, properties: {base: {type: string}}}
                  Holder: %s
                """.formatted(declared, holder));
        Schema<?> holderSchema = openAPI.getComponents().getSchemas().get("Holder");
        Schema<?> list = holderSchema.getProperties().get("list");
        Schema<?> map = holderSchema.getProperties().get("map");
        Schema<?> inline = openAPI.getPaths().get("/inline").getPost().getRequestBody().getContent().values().iterator().next().getSchema();

        for (Schema<?> schema : List.of(holderSchema.getProperties().get("direct"), list.getItems(), (Schema<?>) map.getAdditionalProperties(), inline)) {
            Set<String> foundProperties = new TreeSet<>();
            Set<String> foundRequired = new TreeSet<>();
            collect(schema, openAPI, foundProperties, foundRequired);
            Assertions.assertThat(String.join(",", foundProperties)).isEqualTo(properties);
            Assertions.assertThat(String.join(",", foundRequired)).isEqualTo(required);
        }
    }

    private static void collect(Schema<?> schema, OpenAPI openAPI, Set<String> properties, Set<String> required) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(schema, openAPI.getComponents().getSchemas());
        required.addAll(Optional.ofNullable(resolved.getRequired()).orElse(List.of()));
        properties.addAll(Optional.ofNullable(resolved.getProperties()).orElse(Map.of()).keySet());
        Optional.ofNullable(resolved.getAllOf()).orElse(List.of()).forEach(branch -> collect(branch, openAPI, properties, required));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{type: string, format: uuid, enum: [user, platform]}|[user, platform]", "{type: string, format: byte, enum: [a-, b_]}|[a-, b_]",
            "{type: string, format: date, enum: [a, b]}|[a, b]", "{type: string, format: email, enum: [a, b]}|[a, b]"})
    void shouldKeepEnumsWhichDoNotMatchTheFormat(String declared, String expected) throws IOException {
        for (String version : List.of("openapi: 3.0.3", "openapi: 3.1.0")) {
            OpenAPI openAPI = read("enums.yaml", version + "\ninfo: {title: t, version: '1'}\npaths: {}\ncomponents: {schemas: {Holder: {type: object, properties: {field: %s}}}}".formatted(declared));

            Schema<?> field = (Schema<?>) openAPI.getComponents().getSchemas().get("Holder").getProperties().get("field");

            Assertions.assertThat(String.valueOf(field.getEnum())).as(version).isEqualTo(expected);
        }
        OpenAPI swagger = read("enums2.yaml", "swagger: '2.0'\ninfo: {title: t, version: '1'}\npaths: {}\ndefinitions: {Holder: {type: object, properties: {field: %s}}}".formatted(declared));
        Schema<?> field = (Schema<?>) swagger.getComponents().getSchemas().get("Holder").getProperties().get("field");
        Assertions.assertThat(String.valueOf(field.getEnum())).as("swagger 2.0").isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"string", "integer", "number", "boolean"})
    void shouldKeepScalarTypesNextToEmptyPropertiesInSwagger2(String type) throws IOException {
        OpenAPI openAPI = read("scalars.yaml", """
                swagger: '2.0'
                info: {title: t, version: '1'}
                paths: {}
                definitions: {Holder: {type: object, properties: {field: {type: %1$s, properties: {}}, list: {type: array, items: {type: %1$s, properties: {}}}}}}
                """.formatted(type));
        Schema<?> holder = openAPI.getComponents().getSchemas().get("Holder");

        Assertions.assertThat(((Schema<?>) holder.getProperties().get("field")).getType()).isEqualTo(type);
        Assertions.assertThat(((Schema<?>) holder.getProperties().get("list")).getItems().getType()).isEqualTo(type);
    }

    private OpenAPI read(String file, String contents) throws IOException {
        return OpenApiUtils.readOpenApi(write(file, contents).toString());
    }

    private Path write(String file, String contents) throws IOException {
        return Files.writeString(directory.resolve(file), contents);
    }

    private static String openApi30(String schemas) {
        return "openapi: 3.0.3\ninfo: {title: schemas, version: '1'}\npaths: {}\ncomponents:\n  schemas:\n" + schemas.indent(4);
    }

    private static String withBody(String schema) {
        return """
                openapi: 3.0.3
                info: {title: body, version: '1'}
                paths:
                  /pets:
                    post:
                      responses: {'200': {description: ok}}
                      requestBody:
                        content:
                          application/json:
                            schema: {%s}
                """.formatted(schema);
    }

    private static MediaType mediaType(OpenAPI openAPI) {
        return openAPI.getPaths().get("/pets").getPost().getRequestBody().getContent().get("application/json");
    }

    private static Schema<?> body(OpenAPI openAPI) {
        return mediaType(openAPI).getSchema();
    }

    private static Map<String, Schema> schemas(OpenAPI openAPI) {
        return openAPI.getComponents().getSchemas();
    }

    private static Schema<?> resolve(OpenAPI openAPI, Schema<?> schema) {
        return schema.get$ref() == null ? schema : schemas(openAPI).get(CatsModelUtils.getSimpleRef(schema.get$ref()));
    }
}
