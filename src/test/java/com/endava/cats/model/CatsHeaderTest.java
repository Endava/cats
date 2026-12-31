package com.endava.cats.model;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonObject;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.apache.commons.lang3.StringUtils;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@QuarkusTest
class CatsHeaderTest {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldUseTheOnlyIntegerBetweenExclusiveHeaderBounds(boolean legacyBooleanBounds) {
        IntegerSchema schema = new IntegerSchema();
        if (legacyBooleanBounds) {
            schema.setMinimum(BigDecimal.valueOf(40));
            schema.setMaximum(BigDecimal.valueOf(42));
            schema.setExclusiveMinimum(true);
            schema.setExclusiveMaximum(true);
        } else {
            schema.setExclusiveMinimumValue(BigDecimal.valueOf(40));
            schema.setExclusiveMaximumValue(BigDecimal.valueOf(42));
        }

        CatsHeader header = CatsHeader.fromHeaderParameter(new Parameter().name("X-Count").schema(schema));

        Assertions.assertThat(header.getValue()).isEqualTo("41");
    }

    @Test
    void shouldUseHeaderNameWhenSchemaIsMissing() {
        CatsHeader header = CatsHeader.fromHeaderParameter(new Parameter().name("X-Label"));

        Assertions.assertThat(header.getValue()).isEqualTo("X-Label");
    }

    @ParameterizedTest
    @CsvSource({"email,cats@endava.com", "uri,https://cats.example.com"})
    void shouldUseValuesMatchingDeclaredHeaderFormats(String format, String expected) {
        CatsHeader header = CatsHeader.fromHeaderParameter(new Parameter().name("X-Value").schema(new StringSchema().format(format)));

        Assertions.assertThat(header.getValue()).isEqualTo(expected);
    }

    @Test
    void givenAUUIDParameter_whenCreatingANewCatsHeaderInstance_thenTheCatsHeaderInstanceIsProperlyCreatedAccordingToTheParameterData() {
        Parameter parameter = new Parameter();
        StringSchema schema = new StringSchema();
        schema.setFormat("uuid");
        parameter.setName("header");
        parameter.setSchema(schema);

        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.getName()).isEqualTo("header");
        Assertions.assertThat(UUID.fromString(header.getValue())).isNotNull();
    }

    @Test
    void givenADateTimeParameter_whenCreatingANewCatsHeaderInstance_thenTheCatsHeaderInstanceIsProperlyCreatedAccordingToTheParameterData() {
        Parameter parameter = new Parameter();
        StringSchema schema = new StringSchema();
        schema.setFormat("date-time");
        parameter.setName("header");
        parameter.setSchema(schema);

        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.getName()).isEqualTo("header");
        Assertions.assertThat(OffsetDateTime.parse(header.getValue())).isNotNull();
    }

    @Test
    void givenAStringParameter_whenCreatingANewCatsHeaderInstance_thenTheCatsHeaderInstanceIsProperlyCreatedAccordingToTheParameterData() {
        Parameter parameter = new Parameter();
        StringSchema schema = new StringSchema();
        schema.setFormat("string");
        parameter.setName("header");
        parameter.setSchema(schema);

        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.getName()).isEqualTo("header");
        Assertions.assertThat(header.getValue()).isNotNull();
    }

    @Test
    void givenAStringParameterWithPattern_whenCreatingANewCatsHeaderInstance_thenTheCatsHeaderInstanceIsProperlyCreatedAccordingToTheParameterData() {
        Parameter parameter = new Parameter();
        ObjectSchema schema = new ObjectSchema();
        schema.setPattern("[A-Z]");
        parameter.setName("header");
        parameter.setSchema(schema);

        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.getName()).isEqualTo("header");
        Assertions.assertThat(header.getValue()).isNotNull();
    }

    @Test
    void givenAStringParameterWithExample_whenCreatingANewCatsHeaderInstance_thenTheCatsHeaderInstanceIsProperlyCreatedAccordingToTheParameterData() {
        Parameter parameter = new Parameter();
        StringSchema schema = new StringSchema();
        schema.setExample("headerValue");
        parameter.setName("header");
        parameter.setSchema(schema);

        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.getName()).isEqualTo("header");
        Assertions.assertThat(header.getValue()).isEqualTo("headerValue");
    }

    @Test
    void givenASimpleParameter_whenCreatingANewCatsHeaderInstance_thenTheCatsHeaderInstanceIsProperlyCreatedAccordingToTheParameterData() {
        Parameter parameter = new Parameter();
        ObjectSchema schema = new ObjectSchema();
        parameter.setName("header");
        parameter.setSchema(schema);

        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.getName()).isEqualTo("header");
        Assertions.assertThat(header.getValue()).isEqualTo("header");
    }

    @ParameterizedTest
    @CsvSource(value = {"true, true", "false, false", "null,false"}, nullValues = "null")
    void shouldMakeCatsHeaderRequired(Boolean required, boolean expected) {
        Parameter parameter = new Parameter();
        parameter.setRequired(required);
        parameter.setSchema(new NumberSchema());
        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.isRequired()).isEqualTo(expected);
    }

    @Test
    void shouldTruncateValue() {
        CatsHeader header = CatsHeader.builder().value(StringUtils.repeat("a", 51)).build();
        Assertions.assertThat(header.getTruncatedValue()).isEqualTo("aaaaaaaaaaaaaaaaaaaa...[Total length:51]");
    }

    @Test
    void shouldNotTruncateValue() {
        CatsHeader header = CatsHeader.builder().value(StringUtils.repeat("a", 50)).build();
        Assertions.assertThat(header.getTruncatedValue()).isEqualTo(StringUtils.repeat("a", 50));
    }

    @Test
    void shouldReturnTruncatedValueAsNull() {
        CatsHeader header = CatsHeader.builder().value(null).build();
        Assertions.assertThat(header.getTruncatedValue()).isNull();
    }

    @Test
    void shouldGetValueMinLengthAsHalfOfMaxLengthWhenMinLengthZero() {
        Parameter parameter = new Parameter();
        StringSchema schema = new StringSchema();
        schema.setMaxLength(10);
        parameter.setName("header");
        parameter.setSchema(schema);

        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);
        Assertions.assertThat(header.getValue()).hasSizeLessThanOrEqualTo(10).hasSizeGreaterThanOrEqualTo(1);
    }

    @Test
    void shouldGenerateValueBasedOnPattern() {
        Parameter parameter = new Parameter();
        Schema schema = new Schema();
        schema.setPattern("[A-Z]+");
        parameter.setName("header");
        parameter.setSchema(schema);
        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.getValue()).matches("[A-Z]+").isNotEmpty();
    }

    @Test
    void shouldGetNameAndValue() {
        Parameter parameter = new Parameter();
        StringSchema schema = new StringSchema();
        schema.setMaxLength(20);
        parameter.setName("header");
        parameter.setSchema(schema);
        CatsHeader header = CatsHeader.fromHeaderParameter(parameter);

        Assertions.assertThat(header.toString()).contains("header", "required", "{", "}", "=");
    }

    @Test
    void shouldRespectEnumConstDefaultBooleanAndNumericHeaderSchemas() {
        Parameter enumParam = new Parameter().name("X-Amz-Target")
                .schema(new Schema<>().type("string")._enum(List.of("WorkspacesService.DescribeWorkspaces")));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(enumParam).getValue())
                .isEqualTo("WorkspacesService.DescribeWorkspaces");

        Parameter constParam = new Parameter().name("X-Api-Version")
                .schema(new Schema<>().type("string")._const("v2"));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(constParam).getValue()).isEqualTo("v2");

        Parameter boolParam = new Parameter().name("x-request-intercepted")
                .schema(new Schema<>().type("boolean"));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(boolParam).getValue()).isIn("true", "false");

        Parameter intParam = new Parameter().name("Latest-Version-Number")
                .schema(new Schema<>().type("integer").minimum(java.math.BigDecimal.valueOf(5)).maximum(java.math.BigDecimal.valueOf(10)));
        Assertions.assertThat(Long.parseLong(CatsHeader.fromHeaderParameter(intParam).getValue())).isBetween(5L, 10L);

        Parameter defaultParam = new Parameter().name("X-Mode")
                .schema(new Schema<>().type("string")._default("strict"));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(defaultParam).getValue()).isEqualTo("strict");

        Parameter mixedAsciiEnum = new Parameter().name("status")
                .schema(new Schema<>().type("string")._enum(List.of("FERDIG", "MANUELL_OPPFØLGING", "AVVIKSHÅNDTERT")));
        for (int i = 0; i < 10; i++) {
            Assertions.assertThat(CatsHeader.fromHeaderParameter(mixedAsciiEnum).getValue()).isEqualTo("FERDIG");
        }

        String uuidPattern = "^[{(]?[0-9a-f]{8}[-]?([0-9a-f]{4}[-]?){3}[0-9a-f]{12}[)}]?$";
        Parameter uuidPatternHeader = new Parameter().name("x-ms-client-request-id")
                .schema(new Schema<>().type("string").pattern(uuidPattern));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(uuidPatternHeader).getValue()).matches(uuidPattern);

        Parameter byteHeader = new Parameter().name("TPP-Signature-Certificate")
                .schema(new Schema<>().type("string").format("byte"));
        String byteVal = CatsHeader.fromHeaderParameter(byteHeader).getValue();
        Assertions.assertThatNoException().isThrownBy(() -> java.util.Base64.getDecoder().decode(byteVal));

        Parameter ipv4Header = new Parameter().name("PSU-IP-Address").schema(new Schema<>().type("string").format("ipv4"));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(ipv4Header).getValue()).isEqualTo("192.0.2.1");
        Parameter ipv6Header = new Parameter().name("PSU-IP-V6").schema(new Schema<>().type("string").format("ipv6"));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(ipv6Header).getValue()).isEqualTo("2001:db8::1");
    }

    @Test
    void shouldSerializeObjectHeaderWithPropertiesAsJsonAndRejectInvalidHeaderExamples() {
        Schema<?> requesterSchema = new Schema<>().type("object")
                .addProperty("email", new Schema<>().type("string").format("email"))
                .addProperty("retries", new Schema<>().type("integer").minimum(BigDecimal.ONE).maximum(BigDecimal.TEN))
                .addProperty("active", new Schema<>().type("boolean"))
                .addProperty("roles", new Schema<>().type("array").items(new Schema<>().type("string")));
        requesterSchema.setRequired(List.of("email"));
        CatsHeader objectHeader = CatsHeader.fromHeaderParameter(new Parameter().name("requester").schema(requesterSchema));
        Assertions.assertThat(objectHeader.getValue()).doesNotContain("\n").doesNotContain("\r");
        JsonObject parsed = JsonUtils.parseAsJsonElement(objectHeader.getValue()).getAsJsonObject();
        Assertions.assertThat(parsed.get("email").getAsString()).isEqualTo("cats@endava.com");
        Assertions.assertThat(parsed.get("retries").getAsInt()).isBetween(1, 10);
        Assertions.assertThat(parsed.get("active").getAsJsonPrimitive().isBoolean()).isTrue();
        Assertions.assertThat(parsed.get("roles").isJsonArray()).isTrue();

        CatsHeader multilineJsonHeader = CatsHeader.fromHeaderParameter(new Parameter().name("X-Meta")
                .schema(new Schema<>().type("object").example("{\n  \"k\": \"v\"\n}")));
        Assertions.assertThat(multilineJsonHeader.getValue()).isEqualTo("{\"k\":\"v\"}").doesNotContain("\n");

        CatsHeader badIntExample = CatsHeader.fromHeaderParameter(new Parameter().name("X-Count")
                .schema(new Schema<>().type("integer").minimum(BigDecimal.valueOf(5)).maximum(BigDecimal.valueOf(9)).example("not-a-number")));
        Assertions.assertThat(Long.parseLong(badIntExample.getValue())).isBetween(5L, 9L);

        CatsHeader outOfRangeDefault = CatsHeader.fromHeaderParameter(new Parameter().name("X-Page")
                .schema(new Schema<>().type("integer").minimum(BigDecimal.valueOf(10)).maximum(BigDecimal.valueOf(20))._default(2)));
        Assertions.assertThat(Long.parseLong(outOfRangeDefault.getValue())).isBetween(10L, 20L);

        CatsHeader badUuidExample = CatsHeader.fromHeaderParameter(new Parameter().name("X-Correlation-Id")
                .schema(new Schema<>().type("string").format("uuid").example("not-a-uuid")));
        Assertions.assertThatCode(() -> UUID.fromString(badUuidExample.getValue())).doesNotThrowAnyException();

        CatsHeader badPatternExample = CatsHeader.fromHeaderParameter(new Parameter().name("X-Code")
                .schema(new Schema<>().type("string").pattern("^[A-Z]{4}$").example("12345")));
        Assertions.assertThat(badPatternExample.getValue()).matches("^[A-Z]{4}$");
    }

    @Test
    void shouldNotUseNumericExampleWhichIsNotAMultiple() {
        Schema<?> schema = new Schema<>().type("number").minimum(BigDecimal.TEN).maximum(BigDecimal.valueOf(20)).multipleOf(BigDecimal.valueOf(5));

        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-Size").schema(schema.example(12))).getValue()).isEqualTo("15");
        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-Size").schema(schema.example(20))).getValue()).isEqualTo("20");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "integer,-5,-,-", "integer,0,true,-", "integer,-,-,0", "integer,1,-,-",
            "number,-5,-,-", "number,0,true,-", "number,-,-,0", "number,-,-,5"})
    void shouldGenerateNumbersWithinAMaximumWithoutMinimum(String type, BigDecimal maximum, Boolean exclusive, BigDecimal exclusiveValue) {
        Schema<?> schema = new Schema<>().type(type).maximum(maximum).exclusiveMaximum(exclusive);
        schema.setExclusiveMaximumValue(exclusiveValue);

        String value = CatsHeader.fromHeaderParameter(new Parameter().name("X-Limit").schema(schema)).getValue();

        Assertions.assertThat(CatsModelUtils.isWithinNumericConstraints(schema, new BigDecimal(value))).as(value).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "integer,50,0,60,100", "integer,0,50,60,100", "integer,0,-1,100,5", "integer,0.5,0,1.5,2", "integer,0,0.5,2,1.5",
            "number,50,0,60,100", "number,0,50,60,100", "number,0,-1,100,5", "number,0,0,1,1"})
    void shouldRespectInclusiveAndExclusiveBoundsDeclaredTogether(String type, BigDecimal minimum, BigDecimal exclusiveMinimum,
                                                                   BigDecimal maximum, BigDecimal exclusiveMaximum) {
        Schema<?> schema = new Schema<>().type(type).minimum(minimum).maximum(maximum)
                .exclusiveMinimumValue(exclusiveMinimum).exclusiveMaximumValue(exclusiveMaximum);

        for (int seed = 0; seed < 10; seed++) {
            CatsRandom.initRandom(seed);
            String value = CatsHeader.fromHeaderParameter(new Parameter().name("X-Limit").schema(schema)).getValue();
            Assertions.assertThat(CatsModelUtils.isWithinNumericConstraints(schema, new BigDecimal(value))).as(value).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "integer,-,-,5", "integer,3,17,5", "integer,-,-5,5", "integer,12,15,5",
            "number,1,2,0.3", "number,-,-,7", "number,-,-1,0.25"})
    void shouldGenerateMultiplesForNumericHeaders(String type, BigDecimal minimum, BigDecimal maximum, BigDecimal step) {
        Schema<?> schema = new Schema<>().type(type).minimum(minimum).maximum(maximum).multipleOf(step);

        for (int seed = 0; seed < 10; seed++) {
            CatsRandom.initRandom(seed);
            String value = CatsHeader.fromHeaderParameter(new Parameter().name("X-Step").schema(schema)).getValue();
            Assertions.assertThat(CatsModelUtils.isWithinNumericConstraints(schema, new BigDecimal(value))).as(value).isTrue();
        }
    }

    @Test
    void shouldKeepBoundsWhenNoMultipleFits() {
        Schema<?> schema = new Schema<>().type("integer").minimum(BigDecimal.valueOf(11)).maximum(BigDecimal.valueOf(14)).multipleOf(BigDecimal.TEN);

        Assertions.assertThat(Long.parseLong(CatsHeader.fromHeaderParameter(new Parameter().name("X-Step").schema(schema)).getValue())).isBetween(11L, 14L);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"0,9223372036854775807", "-9223372036854775808,9223372036854775807", "-,9223372036854775807", "0,99999999999999999999999"})
    void shouldGenerateIntegersFromVeryLargeRanges(BigDecimal minimum, BigDecimal maximum) {
        Schema<?> schema = new Schema<>().type("integer").format("int64").minimum(minimum).maximum(maximum);

        String value = CatsHeader.fromHeaderParameter(new Parameter().name("X-Since").schema(schema)).getValue();

        Assertions.assertThat(CatsModelUtils.isWithinNumericConstraints(schema, new BigDecimal(value))).as(value).isTrue();
    }

    @Test
    void shouldCoverArraysNestedObjectsFormatsCopyWithValueAndExampleValidationEdgeCases() {
        CatsHeader custom = CatsHeader.from("X-Custom", "v1", null, "uuid");
        custom.withValue("v2");
        CatsHeader copied = custom.copy();
        Assertions.assertThat(copied.getName()).isEqualTo("X-Custom");
        Assertions.assertThat(copied.getValue()).isEqualTo("v2");
        Assertions.assertThat(copied.isRequired()).isFalse();
        Assertions.assertThat(copied.getFormat()).isEqualTo("uuid");

        Parameter resolvedParam = new Parameter().name("X-Date").schema(new Schema<>().type("string"));
        CatsHeader dateHeader = CatsHeader.fromHeaderParameter(resolvedParam, new Schema<>().type("string").format("date"));
        Assertions.assertThatNoException().isThrownBy(() -> LocalDate.parse(dateHeader.getValue()));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(resolvedParam, null).getName()).isEqualTo("X-Date");

        CatsHeader emptyItemsArray = CatsHeader.fromHeaderParameter(new Parameter().name("X-Arr")
                .schema(new Schema<>().type("array")));
        Assertions.assertThat(emptyItemsArray.getValue()).isEqualTo("X-Arr");

        Schema<?> multiItemsArray = new Schema<>().type("array").items(new Schema<>().type("string")).minItems(2);
        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-Tags").schema(multiItemsArray)).getValue())
                .contains(",");

        Schema<?> mapExampleObj = new Schema<>().type("object").example(Map.of("k", "v"));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-Obj").schema(mapExampleObj)).getValue())
                .isEqualTo("{\"k\":\"v\"}");

        Schema<?> invalidObjExample = new Schema<>().type("object").example("not-json")
                .addProperty("nested", new Schema<>().type("object").addProperty("num", new Schema<>().type("number")))
                .addProperty("ro", new Schema<>().type("string").readOnly(true))
                .addProperty("arr", new Schema<>().type("array").minItems(2).items(new Schema<>().type("integer")));
        Map<String, Schema> propsWithNull = new LinkedHashMap<>(invalidObjExample.getProperties());
        propsWithNull.put("nullProp", null);
        invalidObjExample.setProperties(propsWithNull);
        String objJson = CatsHeader.fromHeaderParameter(new Parameter().name("X-Obj2").schema(invalidObjExample)).getValue();
        Assertions.assertThat(objJson).contains("\"nested\"", "\"num\"", "\"nullProp\":\"X-Obj2\"").doesNotContain("\"ro\"");

        CatsHeader crlfExample = CatsHeader.fromHeaderParameter(new Parameter().name("X-Crlf")
                .schema(new Schema<>().type("string").example("bad\r\nvalue")));
        Assertions.assertThat(crlfExample.getValue()).doesNotContain("\r", "\n");

        CatsHeader badBoolExample = CatsHeader.fromHeaderParameter(new Parameter().name("X-Bool")
                .schema(new Schema<>().type("boolean").example("maybe")));
        Assertions.assertThat(badBoolExample.getValue()).isIn("true", "false");
        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-Bool2")
                .schema(new Schema<>().type("boolean").example("true"))).getValue()).isEqualTo("true");

        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-ArrEx")
                .schema(new Schema<>().type("array").items(new Schema<>().type("string")).example("a,b"))).getValue()).isEqualTo("a,b");
        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-ArrEmptyEx")
                .schema(new Schema<>().type("array").items(new Schema<>().type("string")).example(""))).getValue()).isNotEmpty();

        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-MinMax")
                .schema(new Schema<>().type("string").minLength(4).maxLength(6).example("ab"))).getValue()).hasSizeBetween(4, 6);
        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-Max")
                .schema(new Schema<>().type("string").minLength(2).maxLength(4).example("toolong"))).getValue()).hasSizeBetween(2, 4);

        Schema<String> nonAsciiEnum = new StringSchema();
        nonAsciiEnum.setEnum(List.of("ÅÄÖ"));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-Enum").schema(nonAsciiEnum)).getValue())
                .isEqualTo("ÅÄÖ");

        Schema<String> nullOnlyEnum = new StringSchema();
        nullOnlyEnum.setEnum(Collections.singletonList(null));
        Assertions.assertThat(CatsHeader.fromHeaderParameter(new Parameter().name("X-NullEnum").schema(nullOnlyEnum)).getValue())
                .isNotBlank();

        Schema<?> zeroStep = new Schema<>().type("integer").minimum(BigDecimal.ONE).maximum(BigDecimal.TEN).multipleOf(BigDecimal.ZERO);
        Assertions.assertThat(Long.parseLong(CatsHeader.fromHeaderParameter(new Parameter().name("X-ZeroStep").schema(zeroStep)).getValue()))
                .isBetween(1L, 10L);
    }
}
