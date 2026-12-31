package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.DateTimeSchema;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

@QuarkusTest
class CatsModelUtilsTest {

    @Test
    void shouldIdentifyFreeFormSchemas() {
        Schema<?> emptyWithMetadata = new Schema<>().description("any JSON value");
        emptyWithMetadata.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, "items");

        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new Schema<>())).isTrue();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(emptyWithMetadata)).isTrue();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new Schema<>().booleanSchemaValue(true))).isTrue();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new Schema<>().booleanSchemaValue(false))).isFalse();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new StringSchema())).isFalse();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new Schema<>()._enum(List.of("only")))).isFalse();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new Schema<>().pattern("[a-z]+"))).isFalse();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new Schema<>().maxLength(10))).isFalse();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new Schema<>().minContains(1))).isFalse();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(new Schema<>().additionalProperties(false))).isFalse();
        Assertions.assertThat(CatsModelUtils.isFreeFormSchema(null)).isFalse();
    }

    @ParameterizedTest
    @CsvSource(value = {
            "date;2024-02-29;true", "date;2024-13-45;false",
            "date-time;2024-02-29T10:15:30Z;true", "date-time;2024-02-29T10:15:30+0000;false", "date-time;Current datetime;false",
            "uuid;4f553d2e-e328-420f-9458-bd7120fce0d9;true", "uuid;4f553d2e-e328-420f-9458-bd7120fce0d9 ;false",
            "email;not-validated;true", "ipv4;not-validated;true", "null;anything;true"}, delimiter = ';', nullValues = "null", ignoreLeadingAndTrailingWhitespace = false)
    void shouldCheckValueMatchesWellKnownFormat(String format, String value, boolean expected) {
        Schema<?> schema = new StringSchema().format(format);

        Assertions.assertThat(CatsModelUtils.isValueMatchingFormat(schema, value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(value = {"null,true", "date,true", "date-time,true", "uuid,true", "email,false", "ipv4,false", "hostname,false"}, nullValues = "null")
    void shouldTellWhetherFormatIsValidated(String format, boolean expected) {
        Schema<?> schema = new StringSchema().format(format);

        Assertions.assertThat(CatsModelUtils.isFormatValidated(schema)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(value = {
            "#/components/schemas/SomeSchema, SomeSchema",
            "#/components/schemas/AnotherSchema, AnotherSchema",
            "#/components/schemas/YetAnotherSchema, YetAnotherSchema",
            "null,null", "#/paths/path1,#/paths/path1"}, nullValues = "null")
    void shouldReturnSimpleReference(String ref, String expected) {
        String result = CatsModelUtils.getSimpleRef(ref);

        Assertions.assertThat(result).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(value = {"email;[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,};true",
            "email;[A-Z]+;false",
            "uri;^(?:[a-z]+:)?//[^\\s]*;true",
            "wrong;^(?:[a-z]+:)?//[^\\\\s]*;false",
            "url;null;false",
            "password;[a-zA-Z0-9._%+\\-\\!#\\?]+;true",
            "wrong;[a-zA-Z0-9._%+\\-\\!#\\?]+;false",
            "password;[a-zA-Z0-9._%+\\-\\!#]+;false",
            "wrong;wrong;false"},
            delimiter = ';', nullValues = "null")
    void shouldTestEmailAndUrlNameMatches(String name, String pattern, boolean expected) {
        Schema<?> schema = new Schema<>();
        schema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, name);
        schema.setPattern(pattern);
        boolean result = CatsModelUtils.isComplexRegex(schema);

        Assertions.assertThat(result).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{index} => {0}")
    @MethodSource("provideSchemasForEmptyObjectCheck")
    void isEmptyObjectSchema_shouldMatchExpected(String description,
                                                 Schema<?> schema,
                                                 boolean expected) {
        boolean actual = CatsModelUtils.isEmptyObjectSchema(schema);
        assertThat(actual)
                .as(description)
                .isEqualTo(expected);
    }

    private static List<Object[]> provideSchemasForEmptyObjectCheck() {
        return List.of(
                new Object[]{
                        "Type='object', no props, no ref, no composition",
                        new Schema<>().type("object"),
                        true
                },
                new Object[]{
                        "Type='OBJECT' (case‐insensitive)",
                        new Schema<>().type("OBJECT"),
                        true
                },
                new Object[]{
                        "Type=null, empty properties map",
                        new Schema<>().properties(new LinkedHashMap<>()),
                        true
                },
                new Object[]{
                        "Type=null, non‐empty properties map",
                        new Schema<>().properties(Map.of("x", new Schema<>())),
                        false
                },
                new Object[]{
                        "Object with $ref set",
                        new Schema<>().type("object").$ref("#/ref"),
                        false
                },
                new Object[]{
                        "Object with allOf non‐empty",
                        new Schema<>().type("object").allOf(List.of(new Schema<>())),
                        false
                },
                new Object[]{
                        "Object with anyOf non‐empty",
                        new Schema<>().type("object").anyOf(List.of(new Schema<>())),
                        false
                },
                new Object[]{
                        "Object with oneOf non‐empty",
                        new Schema<>().type("object").oneOf(List.of(new Schema<>())),
                        false
                },
                new Object[]{
                        "Type≠object, no other markers",
                        new Schema<>().type("string"),
                        false
                },
                new Object[]{
                        "Object with additionalProperties schema (map)",
                        new Schema<>().type("object").additionalProperties(new StringSchema()),
                        false
                },
                new Object[]{
                        "Object with additionalProperties=true",
                        new Schema<>().type("object").additionalProperties(true),
                        false
                },
                new Object[]{
                        "Object with additionalProperties=false and no properties",
                        new Schema<>().type("object").additionalProperties(false),
                        true
                }
        );
    }

    @Test
    void shouldIgnoreSyntheticCatsGetSchemaNames() {
        Assertions.assertThat(CatsModelUtils.isNotGeneratedPattern("CatsGetSchemaAbCdE")).isFalse();
        Assertions.assertThat(CatsModelUtils.isNotGeneratedPattern("UserResponse")).isTrue();
    }

    @Test
    void shouldCopyOpenApi31JsonSchemaAndOpenApi30DateTimeSchemaWithoutFailing() {
        Assertions.assertThat(CatsModelUtils.copySchema(null)).isNotNull();

        JsonSchema itemsSchema = new JsonSchema();
        itemsSchema.setSpecVersion(SpecVersion.V31);
        itemsSchema.setTypes(Set.of("string"));
        itemsSchema.setEnum(List.of("CAT", "DOG"));

        JsonSchema arraySchema = new JsonSchema();
        arraySchema.setSpecVersion(SpecVersion.V31);
        arraySchema.setTypes(Set.of("array"));
        arraySchema.setItems(itemsSchema);

        Schema<?> copied31 = CatsModelUtils.copySchema(arraySchema);
        Assertions.assertThat(CatsModelUtils.isArraySchema(copied31)).isTrue();
        Assertions.assertThat(CatsModelUtils.isStringSchema(copied31.getItems())).isTrue();
        Assertions.assertThat(CatsModelUtils.isObjectSchema(copied31.getItems())).isFalse();

        DateTimeSchema dateTime30 = new DateTimeSchema();
        dateTime30.setSpecVersion(SpecVersion.V30);
        dateTime30.setTypes(Set.of("string"));
        Schema<?> copied30 = CatsModelUtils.copySchema(dateTime30);
        Assertions.assertThat(CatsModelUtils.isDateTimeSchema(copied30)).isTrue();
    }

    @Test
    void shouldFindAllOfParentsAndChildrenAndFilterPolymorphicBaseSchemas() {
        Schema<?> baseSchema = new Schema<>().type("object");
        Schema<?> dogSchema = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Pet")));
        Schema<?> catSchema = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Pet")));
        Map<String, Schema> schemaMap = Map.of(
                "Pet", baseSchema,
                "Dog", dogSchema,
                "Cat", catSchema);

        Assertions.assertThat(CatsModelUtils.findAllOfParents(dogSchema)).containsExactly("Pet");
        Assertions.assertThat(CatsModelUtils.findAllOfChildrenByParent(schemaMap))
                .containsEntry("Pet", Set.of("Dog", "Cat"));

        List<Schema> oneOfSchemas = List.of(
                new Schema<>().$ref("#/components/schemas/Pet"),
                new Schema<>().$ref("#/components/schemas/Dog"),
                new Schema<>().$ref("#/components/schemas/Cat"));
        List<Schema> filtered = CatsModelUtils.filterPolymorphicBaseSchemas(
                oneOfSchemas, ref -> schemaMap.get(CatsModelUtils.getSimpleRef(ref)));

        Assertions.assertThat(filtered)
                .extracting(Schema::get$ref)
                .containsExactly("#/components/schemas/Dog", "#/components/schemas/Cat");
    }

    @Test
    void shouldIgnoreOriginalSchemaSnapshotsWhenFindingAllOfChildren() {
        Schema<?> dogSchema = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Pet")));
        Map<String, Schema> schemaMap = Map.of(
                "Pet", new Schema<>().type("object"),
                "Dog", dogSchema,
                "Dog" + CatsModelUtils.ORIGINAL_SCHEMA_SUFFIX, dogSchema,
                "petOriginal", dogSchema);

        Assertions.assertThat(CatsModelUtils.findDirectAllOfChildrenByParent(schemaMap))
                .containsExactly(Map.entry("Pet", Set.of("Dog")));
    }

    @Test
    void shouldEvaluateSecurityRequirementAndResponseCodeHelpers() {
        Assertions.assertThat(CatsModelUtils.hasNonEmptySecurityRequirement(null)).isFalse();
        Assertions.assertThat(CatsModelUtils.hasNonEmptySecurityRequirement(List.of(new SecurityRequirement()))).isFalse();
        Assertions.assertThat(CatsModelUtils.hasNonEmptySecurityRequirement(
                List.of(new SecurityRequirement(), new SecurityRequirement().addList("bearerAuth")))).isTrue();

        Assertions.assertThat(CatsModelUtils.hasSecuritySchemes(null)).isFalse();
        Assertions.assertThat(CatsModelUtils.hasSecuritySchemes(new OpenAPI())).isFalse();
        Assertions.assertThat(CatsModelUtils.hasSecuritySchemes(new OpenAPI().components(new Components()))).isFalse();
        Assertions.assertThat(CatsModelUtils.hasSecuritySchemes(new OpenAPI().components(
                new Components().addSecuritySchemes("bearerAuth", new SecurityScheme())))).isTrue();

        Assertions.assertThat(CatsModelUtils.isExplicitlyPublic(null)).isFalse();
        Assertions.assertThat(CatsModelUtils.isExplicitlyPublic(new Operation())).isFalse();
        Assertions.assertThat(CatsModelUtils.isExplicitlyPublic(new Operation().security(List.of()))).isTrue();
        Assertions.assertThat(CatsModelUtils.isExplicitlyPublic(
                new Operation().security(List.of(new SecurityRequirement())))).isTrue();
        Assertions.assertThat(CatsModelUtils.isExplicitlyPublic(
                new Operation().security(List.of(new SecurityRequirement().addList("bearerAuth"))))).isFalse();

        Assertions.assertThat(CatsModelUtils.declares401(null)).isFalse();
        Assertions.assertThat(CatsModelUtils.declares401(Set.of("200", "403", "default"))).isFalse();
        Assertions.assertThat(CatsModelUtils.declares401(Set.of("200", "401"))).isTrue();
        Assertions.assertThat(CatsModelUtils.declares401(Set.of("200", "4XX"))).isTrue();
        Assertions.assertThat(CatsModelUtils.declares401(Set.of("200", "4xx"))).isTrue();
    }

    @Test
    void shouldPreserveExactBigDecimalBoundsWhenCopyingSchema() {
        Schema<?> original30 = new Schema<>()
                .type("integer")
                .format("int32")
                .minimum(new java.math.BigDecimal("100"))
                .maximum(new java.math.BigDecimal("1000"));
        original30.setSpecVersion(SpecVersion.V30);

        Schema<?> copied30 = CatsModelUtils.copySchema(original30);
        Assertions.assertThat(copied30.getMinimum()).hasToString("100");
        Assertions.assertThat(copied30.getMaximum()).hasToString("1000");

        JsonSchema original31 = new JsonSchema();
        original31.setSpecVersion(SpecVersion.V31);
        original31.setTypes(Set.of("integer"));
        original31.setMinimum(new java.math.BigDecimal("10"));
        original31.setMaximum(new java.math.BigDecimal("10000"));

        Schema<?> copied31 = CatsModelUtils.copySchema(original31);
        Assertions.assertThat(copied31.getMinimum()).hasToString("10");
        Assertions.assertThat(copied31.getMaximum()).hasToString("10000");
    }

    @ParameterizedTest
    @CsvSource({
            "2026-01-01, 2025-12-31",
            "2024-02-29, 2020-06-15",
            "1999-07-04, 2030-11-20"
    })
    void shouldPreserveDateExampleAndDefaultWhenCopyingSchema(String exampleDate, String defaultDate) {
        java.util.Date ex = java.util.Date.from(java.time.LocalDate.parse(exampleDate).atStartOfDay(java.time.ZoneOffset.UTC).toInstant());
        java.util.Date def = java.util.Date.from(java.time.LocalDate.parse(defaultDate).atStartOfDay(java.time.ZoneOffset.UTC).toInstant());
        Schema<Object> original = new Schema<>();
        original.type("string").format("date").example(ex)._default(def);

        Schema<?> copied = CatsModelUtils.copySchema(original);

        Assertions.assertThat(copied.getExample()).isNotNull();
        Assertions.assertThat(copied.getDefault()).isNotNull();
    }

    @Test
    void shouldPreserveDateExampleAndDefaultInsideComposedAndAdditionalPropertiesSchemas() {
        java.util.Date date = java.util.Date.from(java.time.LocalDate.parse("2026-03-15").atStartOfDay(java.time.ZoneOffset.UTC).toInstant());
        Schema<Object> branch = new Schema<>();
        branch.type("string").format("date").example(date)._default(date);
        Schema<Object> addProp = new Schema<>();
        addProp.type("string").format("date").example(date)._default(date);

        Schema<Object> composed = new Schema<>();
        composed.allOf(List.of(branch));
        Schema<?> copiedComposed = CatsModelUtils.copySchema(composed);
        Schema<?> copiedBranch = (Schema<?>) copiedComposed.getAllOf().getFirst();
        Assertions.assertThat(copiedBranch.getExample()).isNotNull();
        Assertions.assertThat(copiedBranch.getDefault()).isNotNull();

        Schema<Object> mapSchema = new Schema<>();
        mapSchema.type("object").additionalProperties(addProp);
        Schema<?> copiedMap = CatsModelUtils.copySchema(mapSchema);
        Schema<?> copiedAddProp = (Schema<?>) copiedMap.getAdditionalProperties();
        Assertions.assertThat(copiedAddProp.getExample()).isNotNull();
        Assertions.assertThat(copiedAddProp.getDefault()).isNotNull();
    }

    @Test
    void shouldRecognizeOptionsThatOnlyListRequiredProperties() {
        Schema<?> email = new Schema<>().title("Email").description("by email").required(List.of("email"));
        Schema<?> phone = new Schema<>().type("object").required(List.of("phone"));

        Assertions.assertThat(CatsModelUtils.hasOnlyRequiredOptions(new Schema<>().anyOf(List.of(email, phone)))).isTrue();
        Assertions.assertThat(CatsModelUtils.hasOnlyRequiredOptions(new Schema<>().oneOf(List.of(email, phone)))).isTrue();
        Assertions.assertThat(CatsModelUtils.hasOnlyRequiredOptions(new Schema<>())).isFalse();
        Assertions.assertThat(CatsModelUtils.hasOnlyRequiredOptions(new Schema<>().oneOf(List.of(email)).anyOf(List.of(phone)))).isFalse();
    }

    @Test
    void shouldNotTreatOptionsWithOtherConstraintsAsRequiredOnly() {
        List<Schema<?>> others = List.of(new Schema<>(), new Schema<>().$ref("#/components/schemas/Other"),
                new Schema<>().required(List.of("a")).addProperty("a", new Schema<>().type("string")),
                new Schema<>().type("string").required(List.of("a")), new Schema<>().required(List.of("a")).minProperties(2),
                new Schema<>().required(List.of("a")).not(new Schema<>().required(List.of("b"))),
                new Schema<>().required(List.of("a")).additionalProperties(false),
                new Schema<>().required(List.of("a")).allOf(List.of(new Schema<>().required(List.of("b")))));

        Assertions.assertThat(others).isNotEmpty().allSatisfy(other -> Assertions.assertThat(CatsModelUtils.hasOnlyRequiredOptions(
                new Schema<>().anyOf(List.of(new Schema<>().required(List.of("a")), other)))).isFalse());
    }

    @Test
    void shouldNotTreatArraySchemaInstanceWithExplicitNonArrayTypeAsArray() {
        ArraySchema stringWithExtraneousItems = new ArraySchema();
        stringWithExtraneousItems.setType("string");
        stringWithExtraneousItems.setItems(new Schema<>());

        Assertions.assertThat(CatsModelUtils.isArraySchema(stringWithExtraneousItems)).isFalse();
        Assertions.assertThat(CatsModelUtils.isStringSchema(stringWithExtraneousItems)).isTrue();
        Assertions.assertThat(CatsModelUtils.isArraySchema(new ArraySchema())).isTrue();
    }

    @Test
    void shouldValidateExtendedFormatsInIsValueMatchingSchemaFormat() {
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("email"), "user@example.com")).isTrue();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("email"), "")).isFalse();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("email"), "not-an-email")).isFalse();
        Assertions.assertThat(CatsModelUtils.isValueMatchingFormat(new Schema<>().format("email"), "somevalue")).isTrue();
        for (String localDomain : List.of("admin@localhost", "root@mail-server", "user@[192.168.0.1]", "user@xn--bcher-kva.example")) {
            Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("email"), localDomain)).as(localDomain).isTrue();
        }
        for (String invalid : List.of("a@@b.c", "@b.c", "a@", "a b@c.d", "a@.c", "a@b.", "a@b..c")) {
            Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("email"), invalid)).as(invalid).isFalse();
        }

        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("uri"), "https://example.com/a")).isTrue();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("uri"), "not a uri")).isFalse();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("uri"), "/relative")).isFalse();

        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("time"), "18:20:00Z")).isTrue();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("time"), "18:20:00")).isTrue();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("time"), "66000")).isFalse();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("time"), "23:59:60Z")).isTrue();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("time"), "18:20")).isTrue();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("time"), "24:00:00")).isFalse();

        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("duration"), "PT30M")).isTrue();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("duration"), "P2W")).isTrue();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("duration"), "PT")).isFalse();
        Assertions.assertThat(CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format("duration"), "invalid")).isFalse();
        Assertions.assertThat(CatsModelUtils.isSchemaFormatValidated(new Schema<>().format("email"))).isTrue();
        Assertions.assertThat(CatsModelUtils.isSchemaFormatValidated(new Schema<>().format("uri"))).isTrue();
        Assertions.assertThat(CatsModelUtils.isSchemaFormatValidated(new Schema<>().format("time"))).isTrue();
        Assertions.assertThat(CatsModelUtils.isSchemaFormatValidated(new Schema<>().format("duration"))).isTrue();
        Assertions.assertThat(CatsModelUtils.isSchemaFormatValidated(new Schema<>().format("hostname"))).isFalse();
    }

    @Test
    void shouldNotTreatExplicitNonObjectSchemaWithPropertiesAsObjectUsingOAT() {
        Schema<?> stringWithEmptyProps = new Schema<>().type("string");
        stringWithEmptyProps.setProperties(new LinkedHashMap<>());

        Assertions.assertThat(CatsModelUtils.isObjectSchema(stringWithEmptyProps)).isFalse();
        Assertions.assertThat(CatsModelUtils.isObjectSchemaUsingOAT(stringWithEmptyProps)).isFalse();
        Assertions.assertThat(CatsModelUtils.isStringSchema(stringWithEmptyProps)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"/^[a-z]+$/,abc,true", "/^[a-z]+$/,ABC,false", "/^[a-z]+$/i,ABC,true", "^/[a-z]+/$,/abc/,true", "/v1/,a/v1/b,true",
            "/^[a-z]+/,abc,true", "/^a$/x,a,false", "[a-z,1,true"})
    void shouldReadPatternsWrittenAsJavaScriptLiterals(String pattern, String value, boolean expected) {
        Assertions.assertThat(CatsModelUtils.isValueMatchingPattern(pattern, value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "^(\\+44([[:space:]]?))?(\\d{5,13})$|+442068179729|false",
            "^(\\+44([[:space:]]?))?(\\d{5,13})$|+44s2068179729|true",
            "^(\\+44([[:space:]]?))?(\\d{5,13})$|2068179729|true",
            "^[a-z[0-9]]$|a]|true",
            "^[a-z[0-9]]$|a|false",
            "^[\\[]$|[|true"
    })
    void shouldMatchCharacterClassesWithLiteralOpenBracketLikeEcma262(String pattern, String value, boolean expected) {
        Assertions.assertThat(CatsModelUtils.isValueMatchingPattern(pattern, value)).isEqualTo(expected);
    }

    @Test
    void shouldNotChangeTheTextOfEnumsAndDefaultsInCopies() {
        Schema<?> date = new Schema<>().type("string").format("date");
        ReflectionTestUtils.setField(date, "_enum", List.of("2020-01-01"));
        date.setDefault("2020-01-01");
        Schema<?> uuid = new Schema<>().type("string").format("uuid");
        ReflectionTestUtils.setField(uuid, "_enum", List.of("6F9619FF-8B86-D011-B42D-00C04FC964FF"));

        Schema<?> copy = CatsModelUtils.copySchema(new Schema<>().type("object").addProperty("list", new Schema<>().type("array").items(date)).addProperty("id", uuid));

        Schema<?> copiedDate = ((Schema<?>) copy.getProperties().get("list")).getItems();
        Assertions.assertThat(copiedDate.getEnum()).hasToString("[2020-01-01]");
        Assertions.assertThat(copiedDate.getDefault()).isEqualTo("2020-01-01");
        Assertions.assertThat(((Schema<?>) copy.getProperties().get("id")).getEnum()).hasToString("[6F9619FF-8B86-D011-B42D-00C04FC964FF]");
    }
}
