package com.endava.cats.openapi;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.fields.RequiredOnlyPayloadGenerator;
import com.endava.cats.generator.format.api.ValidDataFormat;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.parser.OpenAPIParser;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.DateSchema;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MapSchema;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.parser.core.models.ParseOptions;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@QuarkusTest
class OpenAPIModelGeneratorV2Test {

    @Inject
    CatsGlobalContext globalContext;
    @Inject
    ValidDataFormat validDataFormat;
    @Inject
    ProcessingArguments processingArguments;

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(0);
        globalContext.getSchemaMap().clear();
        globalContext.clearDiscriminators();
        globalContext.setOpenAPI(new OpenAPI());
    }

    @Test
    void givenASimpleOpenAPIContract_whenGeneratingAPayload_thenTheExampleIsProperlyGenerated() throws Exception {
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();

        List<String> example = generator.generate("Pet");

        Assertions.assertThat(example).hasSize(2);

        Assertions.assertThat(example.stream().filter(e -> e.contains("Husky"))).hasSize(1);
        Assertions.assertThat(example.stream().filter(e -> e.contains("Labrador"))).hasSize(1);
    }

    @Test
    void shouldGenerateOneOfWhenOneOfInRoot() throws Exception {
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();

        List<String> example = generator.generate("PetType");

        Assertions.assertThat(example).hasSize(2);
        Assertions.assertThat(example.getFirst()).contains("Husky");
        Assertions.assertThat(example.getLast()).contains("Labrador");
    }

    @Test
    void shouldGenerateFromAllOfAndPreserveRootElement() throws Exception {
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        List<String> example = generator.generate("MiniPet");
        String exampleJson = example.getFirst();

        Assertions.assertThat(exampleJson).contains("color").contains("red").contains("green").contains("blue");
    }

    @Test
    void shouldGenerateScalarsUsingAllOfLengthAndNumericBounds() {
        Schema<?> label = new StringSchema().minLength(5);
        label.setAllOf(List.of(new Schema<>().minLength(7), new Schema<>().maxLength(7)));
        Schema<?> quantity = new IntegerSchema();
        quantity.setAllOf(List.of(new Schema<>().minimum(BigDecimal.valueOf(48)), new Schema<>().maximum(BigDecimal.valueOf(48))));
        Schema<?> rate = new NumberSchema();
        Schema<?> interval = new Schema<>().exclusiveMinimumValue(new BigDecimal("0.3")).exclusiveMaximumValue(new BigDecimal("0.7"));
        rate.setAllOf(List.of(interval, new Schema<>().multipleOf(new BigDecimal("0.2")), new Schema<>().multipleOf(new BigDecimal("0.3"))));
        Schema<?> root = new ObjectSchema().addProperty("label", label).addProperty("quantity", quantity).addProperty("rate", rate);
        root.setRequired(List.of("label", "quantity", "rate"));
        globalContext.putSchemaReference("ScalarConstraints", root);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        JsonObject payload = JsonParser.parseString(generator.generate("ScalarConstraints").getFirst()).getAsJsonObject();

        Assertions.assertThat(payload.keySet()).containsExactlyInAnyOrder("label", "quantity", "rate");
        Assertions.assertThat(payload.get("label").getAsString()).hasSize(7);
        Assertions.assertThat(payload.get("quantity").getAsLong()).isEqualTo(48);
        Assertions.assertThat(payload.get("rate").getAsBigDecimal()).isEqualByComparingTo("0.6");
    }

    @Test
    void shouldApplyNestedAndReferencedScalarAllOfConstraints() {
        StringSchema options = new StringSchema();
        options.setEnum(List.of("a1", "apple"));
        globalContext.putSchemaReference("Options", options);

        Schema<?> inner = new Schema<>();
        inner.setAllOf(List.of(new Schema<>().pattern("^apple$")));
        Schema<?> nested = new StringSchema();
        nested.setAllOf(List.of(new Schema<>().pattern("^[a-z]+$"), inner));
        Schema<?> referenced = new StringSchema();
        referenced.setAllOf(List.of(new Schema<>().$ref("#/components/schemas/Options"), new Schema<>().pattern("^[a-z]+$")));
        Schema<?> root = new ObjectSchema().addProperty("nested", nested).addProperty("referenced", referenced);
        root.setRequired(List.of("nested", "referenced"));
        globalContext.putSchemaReference("NestedConstraints", root);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        JsonObject payload = JsonParser.parseString(generator.generate("NestedConstraints").getFirst()).getAsJsonObject();

        Assertions.assertThat(payload).isEqualTo(JsonParser.parseString("{\"nested\":\"apple\",\"referenced\":\"apple\"}"));
    }

    @Test
    void shouldIntersectConstraintsOnSharedAllOfProperties() {
        StringSchema shared = new StringSchema();
        shared.setEnum(List.of("shared"));
        StringSchema options = new StringSchema();
        options.setEnum(List.of("shared", "wrong"));
        options.setExample("wrong");
        Schema<?> base = new ObjectSchema().addProperty("value", shared).addProperty("base", new StringSchema().pattern("^base$"));
        base.setRequired(List.of("base", "value"));
        Schema<?> extension = new ObjectSchema().addProperty("value", options).addProperty("extension", new StringSchema().pattern("^extension$"));
        extension.setRequired(List.of("extension"));
        Schema<?> composed = new Schema<>();
        composed.setAllOf(List.of(base, extension));
        globalContext.putSchemaReference("SharedProperty", composed);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, true), 2, false, 2);

        Assertions.assertThat(generator.generateWithMetadata("SharedProperty")).singleElement().satisfies(generated -> {
            Assertions.assertThat(JsonParser.parseString(generated.payload()))
                    .isEqualTo(JsonParser.parseString("{\"value\":\"shared\",\"base\":\"base\",\"extension\":\"extension\"}"));
            Assertions.assertThat(generated.requiredFields()).containsExactlyInAnyOrder("value", "base", "extension");
        });
    }

    @Test
    void shouldGeneratePatternAlternativesAndRejectOverlappingOneOfValues() {
        Schema<?> patternChoice = new StringSchema();
        patternChoice.setOneOf(List.of(new Schema<>().pattern("^apple$"), new Schema<>().pattern("^banana$")));
        Schema<?> constrainedChoice = new StringSchema().pattern("^a");
        constrainedChoice.setAnyOf(List.of(new Schema<>().pattern("^apple$"), new Schema<>().pattern("^banana$")));
        StringSchema shared = new StringSchema();
        shared.setEnum(List.of("shared"));
        StringSchema overlapping = new StringSchema();
        overlapping.setEnum(List.of("shared", "right"));
        Schema<?> exclusive = new Schema<>();
        exclusive.setOneOf(List.of(shared, overlapping));
        Schema<?> root = new ObjectSchema().addProperty("patternChoice", patternChoice)
                .addProperty("constrainedChoice", constrainedChoice).addProperty("exclusive", exclusive);
        root.setRequired(List.of("patternChoice", "constrainedChoice", "exclusive"));
        globalContext.putSchemaReference("StringChoices", root);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        Assertions.assertThat(generator.generate("StringChoices")).map(JsonParser::parseString).containsExactlyInAnyOrder(
                JsonParser.parseString("{\"patternChoice\":\"apple\",\"constrainedChoice\":\"apple\",\"exclusive\":\"right\"}"),
                JsonParser.parseString("{\"patternChoice\":\"banana\",\"constrainedChoice\":\"apple\",\"exclusive\":\"right\"}"));
    }

    @Test
    void shouldKeepValidSchemaExamplesInScalarAllOf() {
        Schema<?> stringExample = new StringSchema();
        stringExample.setExample("KEEP");
        Schema<?> label = new StringSchema();
        label.setAllOf(List.of(stringExample, new Schema<>().maxLength(12)));
        Schema<?> numericExample = new IntegerSchema();
        numericExample.setExample(7);
        Schema<?> quantity = new IntegerSchema();
        quantity.setAllOf(List.of(numericExample, new Schema<>().minimum(BigDecimal.ONE)));
        globalContext.putSchemaReference("ExampleConstraints", new ObjectSchema().addProperty("label", label).addProperty("quantity", quantity));
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, true, true), 2, false, 2);

        Assertions.assertThat(generator.generate("ExampleConstraints")).map(JsonParser::parseString)
                .containsExactly(JsonParser.parseString("{\"label\":\"KEEP\",\"quantity\":7}"));
    }

    @Test
    void shouldKeepUsingTheTypedBranchInALegacyNullableChoice() {
        Schema<?> date = new StringSchema().format("date-time");
        Schema<?> choice = new Schema<>();
        choice.setOneOf(List.of(date, new Schema<>().nullable(true)));
        globalContext.putSchemaReference("NullableChoice", new ObjectSchema().addProperty("value", choice));
        ValidDataFormat formats = Mockito.mock(ValidDataFormat.class);
        Mockito.when(formats.generate(Mockito.same(date), Mockito.anyString())).thenReturn("2022-02-20T19:41:07Z");
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, formats,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        Assertions.assertThat(generator.generate("NullableChoice")).map(JsonParser::parseString)
                .containsExactly(JsonParser.parseString("{\"value\":\"2022-02-20T19:41:07Z\"}"));
    }

    @Test
    void shouldIntersectSharedRefPropertiesAndAllOfWithParentProperties() {
        StringSchema shared = new StringSchema();
        shared.setEnum(List.of("shared"));
        StringSchema options = new StringSchema();
        options.setEnum(List.of("shared", "wrong"));
        options.setExample("wrong");
        globalContext.putSchemaReference("SharedValue", shared);
        globalContext.putSchemaReference("OptionsValue", options);

        Schema<?> base = new ObjectSchema().addProperty("value", new Schema<>().$ref("#/components/schemas/SharedValue"));
        Schema<?> extension = new ObjectSchema().addProperty("value", new Schema<>().$ref("#/components/schemas/OptionsValue"));
        Schema<?> composed = new Schema<>();
        composed.setAllOf(List.of(base, extension));
        globalContext.putSchemaReference("SharedRefProperty", composed);

        Schema<?> withParentProps = new ObjectSchema().addProperty("code", new StringSchema().pattern("^ABC$"));
        StringSchema branchCode = new StringSchema();
        branchCode.setEnum(List.of("ABC", "XYZ"));
        branchCode.setExample("XYZ");
        withParentProps.setAllOf(List.of(new ObjectSchema().addProperty("code", branchCode)));
        globalContext.putSchemaReference("ParentAndAllOfShared", withParentProps);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, true), 2, false, 2);

        Assertions.assertThat(generator.generate("SharedRefProperty")).map(JsonParser::parseString)
                .containsExactly(JsonParser.parseString("{\"value\":\"shared\"}"));
        Assertions.assertThat(generator.generate("ParentAndAllOfShared")).map(JsonParser::parseString)
                .containsExactly(JsonParser.parseString("{\"code\":\"ABC\"}"));
    }

    @Test
    void shouldSkipInvalidRegexBranchInAnyOfAndKeepValidAlternatives() {
        Schema<?> choice = new StringSchema();
        choice.setAnyOf(List.of(new Schema<>().pattern("[invalid"), new Schema<>().pattern("^banana$")));
        globalContext.putSchemaReference("AnyOfWithInvalidBranch", new ObjectSchema().addProperty("value", choice));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        Assertions.assertThat(generator.generate("AnyOfWithInvalidBranch")).map(JsonParser::parseString)
                .containsExactly(JsonParser.parseString("{\"value\":\"banana\"}"));
    }

    @Test
    void shouldGenerateExclusiveValuesForOverlappingLengthRangeOneOfAndPreserveParentRequestSchema() {
        Schema<?> choice = new StringSchema().maxLength(10);
        choice.setOneOf(List.of(
                new StringSchema().minLength(1).maxLength(5),
                new StringSchema().minLength(3).maxLength(10)));
        globalContext.putSchemaReference("OverlappingLengths", new ObjectSchema().addProperty("code", choice));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        List<String> payloads = generator.generate("OverlappingLengths");
        List<Integer> lengths = payloads.stream()
                .map(payload -> JsonParser.parseString(payload).getAsJsonObject().get("code").getAsString().length())
                .toList();

        Assertions.assertThat(lengths)
                .hasSize(2)
                .anySatisfy(len -> Assertions.assertThat(len).isBetween(1, 2))
                .anySatisfy(len -> Assertions.assertThat(len).isBetween(6, 10));
        Assertions.assertThat(generator.getRequestDataTypes().get("code")).isSameAs(choice);
    }

    @Test
    void shouldRecordGeneratedStringBranchAsRequestSchemaWhenChoiceParentHasNoType() {
        Schema<?> date = new StringSchema().format("date");
        Schema<?> dateTime = new StringSchema().format("date-time");
        Schema<?> choice = new Schema<>();
        choice.setOneOf(List.of(date, dateTime));
        globalContext.putSchemaReference("DateOrDateTime", new ObjectSchema().addProperty("createdOn", choice));

        OpenAPIModelGeneratorV2 allBranches = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);
        OpenAPIModelGeneratorV2 firstBranchOnly = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2).withMaxExamples(1);

        Assertions.assertThat(allBranches.generate("DateOrDateTime")).hasSize(2);
        Assertions.assertThat(allBranches.getRequestDataTypes().get("createdOn")).isSameAs(dateTime);
        Assertions.assertThat(firstBranchOnly.generate("DateOrDateTime")).hasSize(1);
        Assertions.assertThat(firstBranchOnly.getRequestDataTypes().get("createdOn")).isSameAs(date);
        Assertions.assertThat(CatsModelUtils.isStringSchema(firstBranchOnly.getRequestDataTypes().get("createdOn"))).isTrue();
    }

    @Test
    void shouldKeepOneOfFieldWhenBranchFormatsCannotBeValidated() {
        Schema<?> ipv4 = new StringSchema().format("ipv4");
        Schema<?> ipv6 = new StringSchema().format("ipv6");
        Schema<?> choice = new Schema<>();
        choice.setOneOf(List.of(ipv4, ipv6));
        globalContext.putSchemaReference("IpAddress", new ObjectSchema().addProperty("ipAddress", choice));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        List<String> addresses = generator.generate("IpAddress").stream()
                .map(payload -> JsonParser.parseString(payload).getAsJsonObject().get("ipAddress").getAsString())
                .toList();

        Assertions.assertThat(addresses).hasSize(2).doesNotHaveDuplicates().allMatch(Predicate.not(String::isBlank));
        Assertions.assertThat(generator.getRequestDataTypes().get("ipAddress")).isSameAs(ipv6);
    }

    @Test
    void shouldStillRejectValuesMatchingTwoDecidableOneOfBranches() {
        Schema<?> choice = new Schema<>();
        choice.setOneOf(List.of(new StringSchema().pattern("^a+$"), new StringSchema().pattern("^a{2,}$"), new StringSchema().format("hostname")));
        globalContext.putSchemaReference("OverlappingPatterns", new ObjectSchema().addProperty("code", choice));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 4);

        List<String> codes = generator.generate("OverlappingPatterns").stream()
                .map(payload -> JsonParser.parseString(payload).getAsJsonObject().get("code").getAsString())
                .toList();

        Assertions.assertThat(codes).isNotEmpty().noneMatch(code -> code.matches("^a{2,}$"));
    }

    @Test
    void shouldHandleContradictoryAndCyclicScalarAllOfConstraintsWithoutCrashing() {
        Schema<?> impossibleString = new StringSchema().minLength(10);
        impossibleString.setAllOf(List.of(new Schema<>().maxLength(5)));
        Schema<?> impossibleNumber = new IntegerSchema().minimum(BigDecimal.TEN);
        impossibleNumber.setAllOf(List.of(new Schema<>().maximum(BigDecimal.valueOf(5))));
        Schema<?> cyclicString = new StringSchema().pattern("^ok$");
        cyclicString.setAllOf(List.of(new Schema<>().$ref("#/components/schemas/CyclicScalar")));
        globalContext.putSchemaReference("CyclicScalar", cyclicString);

        Schema<?> root = new ObjectSchema()
                .addProperty("badString", impossibleString)
                .addProperty("badNumber", impossibleNumber)
                .addProperty("cyclic", new Schema<>().$ref("#/components/schemas/CyclicScalar"));
        globalContext.putSchemaReference("EdgeScalars", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        JsonObject payload = JsonParser.parseString(generator.generate("EdgeScalars").getFirst()).getAsJsonObject();
        Assertions.assertThat(payload.get("cyclic").getAsString()).isEqualTo("ok");
        Assertions.assertThat(payload.has("badNumber")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"MegaPet", "AdditionalPet", "ObjectPet"})
    void shouldGenerateAdditionalPropertiesWhenInlineDef(String modelName) throws Exception {
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        List<String> example = generator.generate(modelName);
        String exampleJson = example.getFirst();

        Assertions.assertThat(exampleJson).contains("metadata");
        Assertions.assertThat(JsonUtils.getVariableFromJson(exampleJson, "metadata#key")).isNotEqualTo("NOT_SET");
    }

    @Test
    void shouldProperlyGenerateWhenCyclicReference() throws Exception {
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        List<String> example = generator.generate("CyclicPet");
        String exampleJson = example.getFirst();

        Assertions.assertThat(JsonUtils.getVariableFromJson(exampleJson, "$#parent#parent#parent#code")).isNotEqualTo("NOT_SET");
        Assertions.assertThat(JsonUtils.getVariableFromJson(exampleJson, "$#parent#parent#parent#parent#code")).isEqualTo("NOT_SET");
    }

    @Test
    void shouldProperlyFormatDateExamples() throws Exception {
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        List<String> example = generator.generate("MegaPet");
        String exampleJson = example.getFirst();

        Assertions.assertThat(JsonUtils.getVariableFromJson(exampleJson, "$#dateOfBirth")).asString().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}");
        Assertions.assertThat(JsonUtils.getVariableFromJson(exampleJson, "$#timeOfVaccination")).asString().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}.\\d{1,16}Z");
    }

    @ParameterizedTest
    @CsvSource(value = {"null,1,1", "0,1,1", "null,null,2", "1,null,2", "2,3,2"}, nullValues = "null")
    void shouldComputeProperArrayLength(Integer min, Integer max, int expected) throws Exception {
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();

        Schema<?> schema = new Schema<>();
        schema.setMinItems(min);
        schema.setMaxItems(max);
        int result = generator.getArrayLength(schema);
        Assertions.assertThat(result).isEqualTo(expected);
    }

    @Test
    void shouldGenerateDifferentObjectsForEachNestedArrayElement() {
        ValidDataFormat sequentialDataFormat = Mockito.mock(ValidDataFormat.class);
        Mockito.when(sequentialDataFormat.generate(Mockito.any(), Mockito.anyString()))
                .thenReturn("first", "second");

        ObjectSchema itemSchema = new ObjectSchema();
        itemSchema.addProperty("name", new StringSchema());
        ArraySchema arraySchema = new ArraySchema();
        arraySchema.setItems(itemSchema);
        arraySchema.setMinItems(2);
        arraySchema.setMaxItems(2);
        ObjectSchema containerSchema = new ObjectSchema();
        containerSchema.addProperty("items", arraySchema);
        globalContext.getSchemaMap().put("ArrayContainer", containerSchema);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, sequentialDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 3, true, 2);

        String payload = generator.generate("ArrayContainer").getFirst();

        var items = JsonUtils.parseAsJsonElement(payload).getAsJsonObject().getAsJsonArray("items");
        Assertions.assertThat(items).hasSize(2);
        Assertions.assertThat(items.get(0).getAsJsonObject().get("name").getAsString()).isEqualTo("first");
        Assertions.assertThat(items.get(1).getAsJsonObject().get("name").getAsString()).isEqualTo("second");
    }

    @Test
    void shouldGenerateDifferentValuesForEachRootArrayElement() {
        ValidDataFormat sequentialDataFormat = Mockito.mock(ValidDataFormat.class);
        Mockito.when(sequentialDataFormat.generate(Mockito.any(), Mockito.anyString()))
                .thenReturn("first", "second");

        ArraySchema rootArraySchema = new ArraySchema();
        rootArraySchema.setItems(new StringSchema());
        rootArraySchema.setMinItems(2);
        rootArraySchema.setMaxItems(2);
        globalContext.getSchemaMap().put("RootArray", rootArraySchema);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, sequentialDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 3, true, 2);

        String payload = generator.generate("RootArray").getFirst();

        var items = JsonUtils.parseAsJsonElement(payload).getAsJsonArray();
        Assertions.assertThat(items).hasSize(2);
        Assertions.assertThat(items.get(0).getAsString()).isEqualTo("first");
        Assertions.assertThat(items.get(1).getAsString()).isEqualTo("second");
    }

    @Test
    void shouldGenerateMixedValuesForFreeFormArrayItems() {
        ArraySchema rootArraySchema = new ArraySchema();
        rootArraySchema.setItems(new Schema<>());
        rootArraySchema.setMinItems(6);
        rootArraySchema.setMaxItems(6);
        globalContext.getSchemaMap().put("FreeFormArray", rootArraySchema);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 3, true, 6);

        String payload = generator.generate("FreeFormArray").getFirst();

        var items = JsonUtils.parseAsJsonElement(payload).getAsJsonArray();
        Assertions.assertThat(items).hasSize(6);
        Assertions.assertThat(items.get(0).isJsonPrimitive()).isTrue();
        Assertions.assertThat(items.get(0).getAsString()).isEqualTo("cats");
        Assertions.assertThat(items.get(1).getAsInt()).isEqualTo(42);
        Assertions.assertThat(items.get(2).getAsBoolean()).isTrue();
        Assertions.assertThat(items.get(3).isJsonObject()).isTrue();
        Assertions.assertThat(items.get(4).isJsonArray()).isTrue();
        Assertions.assertThat(items.get(5).isJsonNull()).isTrue();
    }

    @Test
    void shouldRetainRepeatedValuesWhenTheItemExampleIsFixed() {
        StringSchema itemSchema = new StringSchema();
        itemSchema.setExample("fixed");
        ArraySchema rootArraySchema = new ArraySchema();
        rootArraySchema.setItems(itemSchema);
        rootArraySchema.setMinItems(2);
        rootArraySchema.setMaxItems(2);
        globalContext.getSchemaMap().put("RootArray", rootArraySchema);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        String payload = generator.generate("RootArray").getFirst();

        var items = JsonUtils.parseAsJsonElement(payload).getAsJsonArray();
        Assertions.assertThat(items.asList().stream().map(JsonElement::getAsString).toList())
                .containsExactly("fixed", "fixed");
    }

    @Test
    void shouldGenerateAnAlternativeToAFixedExampleForUniqueItems() {
        ValidDataFormat sequentialDataFormat = Mockito.mock(ValidDataFormat.class);
        Mockito.when(sequentialDataFormat.generate(Mockito.any(), Mockito.anyString())).thenReturn("generated");

        StringSchema itemSchema = new StringSchema();
        itemSchema.setExample("fixed");
        ArraySchema rootArraySchema = new ArraySchema();
        rootArraySchema.setItems(itemSchema);
        rootArraySchema.setMinItems(2);
        rootArraySchema.setMaxItems(2);
        rootArraySchema.setUniqueItems(true);
        globalContext.getSchemaMap().put("RootArray", rootArraySchema);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, sequentialDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        String payload = generator.generate("RootArray").getFirst();

        var items = JsonUtils.parseAsJsonElement(payload).getAsJsonArray();
        Assertions.assertThat(items).hasSize(2);
        Assertions.assertThat(items.asList().stream().map(JsonElement::getAsString).toList())
                .containsExactly("fixed", "generated");
    }

    @Test
    void shouldFormatDateExample() throws Exception {
        Schema<Date> schema = new Schema<>();
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        schema.setExample(Date.from(Instant.parse("2020-01-02T00:00:00Z")));
        schema.setType("string");
        schema.setFormat("date");

        Object formatted = generator.extractExampleFromSchema(schema, true);

        Assertions.assertThat(formatted).hasToString("2020-01-02");
    }

    @Test
    void shouldRemoveNewLine() throws Exception {
        Schema<String> schema = new Schema<>();
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        schema.setType("string");
        schema.setExample("This is a string\nwith a new line");

        Object formatted = generator.extractExampleFromSchema(schema, true);

        Assertions.assertThat(formatted).hasToString("This is a stringwith a new line");
    }

    @Test
    void shouldFormatDateTimeExample() throws Exception {
        Schema<Date> schema = new Schema<>();
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        schema.setExample(OffsetDateTime.of(2020, 1, 2, 0, 0, 0, 0, OffsetDateTime.now(ZoneId.of("UTC")).getOffset()));
        schema.setType("string");
        schema.setFormat("date-time");

        Object generatedExample = generator.extractExampleFromSchema(schema, true);

        Assertions.assertThat(generatedExample).hasToString("2020-01-02T00:00:00Z");
    }

    @ParameterizedTest
    @CsvSource({"binary,Y2F0c0lzQ29vbA==,catsIsCool", "byte,Y2F0c0lzQ29vbA==,catsIsCool", "binary,<binary string>,<binary string>"})
    void shouldFormatBinaryExample(String format, String value, String expected) throws Exception {
        Schema<byte[]> schema = new Schema<>();
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        schema.setFormat(format);
        schema.setType("string");
        schema.setExample(value.getBytes(StandardCharsets.UTF_8));

        Object formatted = generator.extractExampleFromSchema(schema, true);

        Assertions.assertThat(formatted).isInstanceOf(byte[].class);
        String decoded = new String((byte[]) formatted, StandardCharsets.UTF_8);
        Assertions.assertThat(decoded).isEqualTo(expected);
    }

    @Test
    void shouldReturnEmptyListWhenNullModel() throws Exception {
        OpenAPIModelGeneratorV2 generator = setupPayloadGenerator();
        List<String> example = generator.generate(null);
        Assertions.assertThat(example).isEmpty();
    }

    @Test
    void shouldGenerateOneOfWithParentPropertiesAndDiscriminator() throws Exception {
        OpenAPIParser openAPIV3Parser = new OpenAPIParser();
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        OpenAPI openAPI = openAPIV3Parser.readContents(Files.readString(Paths.get("src/test/resources/test-oneof-schema.yaml")), null, options).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        globalContext.getSchemaMap().putAll(schemas);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> examples = generator.generate("AtomicValue");

        Assertions.assertThat(examples).hasSize(2);

        String firstExample = examples.getFirst();
        Assertions.assertThat(firstExample).contains("\"kind\"").contains("\"value\"").contains("\"bubulel\"");

        String kindValue = JsonUtils.getVariableFromJson(firstExample, "$.kind").toString();
        Assertions.assertThat(kindValue).isNotEmpty().isNotEqualTo("");

        String bubulel1 = JsonUtils.getVariableFromJson(firstExample, "$.bubulel").toString();
        Assertions.assertThat(bubulel1).isNotEmpty();

        String secondExample = examples.get(1);
        Assertions.assertThat(secondExample).contains("\"kind\"").contains("\"value\"").contains("\"bubulel\"");

        String kindValue2 = JsonUtils.getVariableFromJson(secondExample, "$.kind").toString();
        Assertions.assertThat(kindValue2).isNotEmpty().isNotEqualTo("");

        String bubulel2 = JsonUtils.getVariableFromJson(secondExample, "$.bubulel").toString();
        Assertions.assertThat(bubulel2).isNotEmpty();
    }

    @Test
    void shouldGenerateAllOfWithDiscriminatorParent() throws Exception {
        OpenAPIParser openAPIV3Parser = new OpenAPIParser();
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        OpenAPI openAPI = openAPIV3Parser.readContents(Files.readString(Paths.get("src/test/resources/test-allof-discriminator-schema.yaml")), null, options).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        globalContext.getSchemaMap().putAll(schemas);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> decimalExamples = generator.generate("DecimalValue");

        Assertions.assertThat(decimalExamples).isNotEmpty();
        String decimalExample = decimalExamples.getFirst();

        Assertions.assertThat(decimalExample).contains("\"kind\"");
        Object kindValue = JsonUtils.getVariableFromJson(decimalExample, "$.kind");
        Assertions.assertThat(kindValue).isNotNull();
        Assertions.assertThat(kindValue.toString()).isNotEmpty().isNotEqualTo("")
                .isEqualTo("DECIMAL_VALUE");
    }

    @ParameterizedTest
    @CsvSource({
            "UPPER_SNAKE_CASE, DECIMAL_VALUE",
            "PascalCase, DecimalValue",
            "camelCase, decimalValue",
            "lower_snake_case, decimal_value",
            "kebab-case, decimal-value",
            "UPPERCASE, DECIMALVALUE",
            "lowercase, decimalvalue"
    })
    void shouldGenerateAllOfWithDiscriminatorParentUsingConfiguredCasing(String discriminatorCasing, String expectedKind) throws Exception {
        OpenAPIParser openAPIV3Parser = new OpenAPIParser();
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);

        OpenAPI openAPI = openAPIV3Parser
                .readContents(
                        Files.readString(Paths.get("src/test/resources/test-allof-discriminator-schema.yaml")),
                        null,
                        options)
                .getOpenAPI();

        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        globalContext.getSchemaMap().putAll(schemas);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext,
                validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true),
                3,
                true,
                2,
                discriminatorCasing
        );

        List<String> decimalExamples = generator.generate("DecimalValue");

        Assertions.assertThat(decimalExamples).isNotEmpty();

        Object kindValue = JsonUtils.getVariableFromJson(decimalExamples.getFirst(), "$.kind");

        Assertions.assertThat(kindValue).isNotNull().hasToString(expectedKind);
    }

    @Test
    void shouldGenerateOneOfDiscriminatorAsObjectNotString() throws Exception {
        OpenAPIParser openAPIV3Parser = new OpenAPIParser();
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        OpenAPI openAPI = openAPIV3Parser.readContents(Files.readString(Paths.get("src/test/resources/test-expression-node-schema.yaml")), null, options).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        globalContext.getSchemaMap().putAll(schemas);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> examples = generator.generate("TheRequest");

        Assertions.assertThat(examples).isNotEmpty();

        List<String> examplesWithValue = examples.stream()
                .filter(ex -> ex.contains("\"value\""))
                .toList();

        Assertions.assertThat(examplesWithValue).isNotEmpty();

        // Verify that value is an object with kind property, not a simple string
        for (String example : examplesWithValue) {
            Object valueObj = JsonUtils.getVariableFromJson(example, "$.expression.value");

            // Value should be an object (Map), not a string
            Assertions.assertThat(valueObj).isInstanceOf(Map.class);

            // The object should have a kind field
            Object kindValue = JsonUtils.getVariableFromJson(example, "$.expression.value.kind");
            Assertions.assertThat(kindValue).isNotNull();
            Assertions.assertThat(kindValue.toString()).isIn("STRING_VALUE", "DECIMAL_VALUE", "INT_VALUE");
        }
    }

    @Test
    void shouldUseTheMappingOfTheOwningDiscriminatorWhenSeveralShareThePropertyName() throws Exception {
        OpenAPIModelGeneratorV2 generator = generatorFor("test-oneof-shared-discriminator-property.yaml");

        // Both unions are generated so that both discriminators are recorded: whichever one a
        // lookup of the first "type" discriminator returned, the other union would previously
        // miss its mapping and fall back to the casing of its schema name, e.g. BIG_CIRCLE_SHAPE.
        List<String> shapeTypes = generator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();
        List<String> vehicleTypes = generator.generate("Vehicle").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();

        Assertions.assertThat(shapeTypes).containsExactlyInAnyOrder("BIG_CIRCLE", "SMALL_SQUARE");
        Assertions.assertThat(vehicleTypes).containsExactlyInAnyOrder("SPORTS_CAR", "CARGO_TRUCK");
    }

    @Test
    void shouldUseEachUnionsPropertyNameWhenOneVariantBelongsToUnionsWithDifferentPropertyNames() throws Exception {
        OpenAPIModelGeneratorV2 generator = generatorFor("test-oneof-shared-variant-different-property-names.yaml");

        // BigCircleShape is a variant of both unions, and each union marks a different one of its
        // properties as the discriminator. Re-generate shapes on both the same and a fresh generator
        // instance (bypassing examplesCache) to ensure nothing is cached or left mutated based on order.
        List<String> shapeShapes = generator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.shape").toString())
                .toList();
        List<String> iconTypes = generator.generate("Icon").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();
        List<String> shapeShapesAfterIcon = generator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.shape").toString())
                .toList();
        OpenAPIModelGeneratorV2 freshGenerator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<String> shapeShapesFromFreshGenerator = freshGenerator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.shape").toString())
                .toList();

        Assertions.assertThat(shapeShapes).containsExactlyInAnyOrder("BIG_CIRCLE", "SMALL_SQUARE");
        Assertions.assertThat(iconTypes).containsExactlyInAnyOrder("BIG_CIRCLE", "WARNING");
        Assertions.assertThat(shapeShapesAfterIcon).containsExactlyInAnyOrder("BIG_CIRCLE", "SMALL_SQUARE");
        Assertions.assertThat(shapeShapesFromFreshGenerator).containsExactlyInAnyOrder("BIG_CIRCLE", "SMALL_SQUARE");
        Assertions.assertThat(globalContext.getSchemaFromReference("BigCircleShape").getDiscriminator()).isNull();
    }

    @Test
    void shouldUseOwningUnionMappingWhenSharedVariantUsesDifferentMappingKeysForSamePropertyName() throws Exception {
        OpenAPIModelGeneratorV2 generator = generatorFor("test-oneof-shared-variant-different-mapping-keys.yaml");

        List<String> shapeTypes = generator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();
        List<String> iconTypes = generator.generate("Icon").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();
        OpenAPIModelGeneratorV2 freshGenerator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<String> shapeTypesFromFreshGenerator = freshGenerator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();

        Assertions.assertThat(shapeTypes).containsExactlyInAnyOrder("BIG_CIRCLE", "SMALL_SQUARE");
        Assertions.assertThat(iconTypes).containsExactlyInAnyOrder("CIRCLE_ICON", "WARNING_ICON");
        Assertions.assertThat(shapeTypesFromFreshGenerator).containsExactlyInAnyOrder("BIG_CIRCLE", "SMALL_SQUARE");
    }

    @Test
    void shouldMatchMappingKeyContainedInSchemaNameAcrossMultipleDiscriminatorsWithSamePropertyName() throws Exception {
        OpenAPIModelGeneratorV2 generator = generatorFor("test-oneof-discriminator-key-substring-fallback.yaml");

        List<String> shapeTypes = generator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();
        List<String> vehicleTypes = generator.generate("Vehicle").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();

        Assertions.assertThat(shapeTypes).containsExactly("BigCircle");
        Assertions.assertThat(vehicleTypes).containsExactly("SportsCar");
    }

    @Test
    void shouldResolveOneOfDiscriminatorMappingWhenVariantsInheritDiscriminatorPropertyViaAllOf() throws Exception {
        OpenAPIModelGeneratorV2 generator = generatorFor("test-oneof-discriminator-allof-variants.yaml");

        List<String> shapeTypes = generator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();

        Assertions.assertThat(shapeTypes).containsExactlyInAnyOrder("BIG_CIRCLE", "SMALL_SQUARE");
        Assertions.assertThat(globalContext.getSchemaFromReference("BaseShape").getDiscriminator()).isNull();
    }

    @Test
    void shouldDetectCasingFromOwningUnionPartialMappingWhenUnionsShareDiscriminatorPropertyName() throws Exception {
        OpenAPIModelGeneratorV2 generator = generatorFor("test-oneof-partial-mapping-casing.yaml");

        List<String> vehicleTypes = generator.generate("Vehicle").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();
        List<String> shapeTypes = generator.generate("Shape").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.type").toString())
                .toList();

        Assertions.assertThat(vehicleTypes).containsExactly("SPORTS_CAR");
        Assertions.assertThat(shapeTypes).containsExactlyInAnyOrder("big-circle", "small-square-shape");
    }

    @Test
    void shouldGenerateFromExtensibleEnumAndNormalizeNumericPairs() {
        StringSchema opSchema = new StringSchema();
        opSchema.addExtension("x-extensible-enum", List.of("UNKNOWN", "SET"));
        IntegerSchema bedsSchema = new IntegerSchema();
        bedsSchema.setDefault(15);
        IntegerSchema availSchema = new IntegerSchema();
        availSchema.setDefault(55);
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("operation", opSchema);
        schema.addProperty("beds", bedsSchema);
        schema.addProperty("availableBeds", availSchema);
        globalContext.getSchemaMap().put("HospitalConfig", schema);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 3, true, 2);
        String json = generator.generate("HospitalConfig").getFirst();

        Assertions.assertThat(JsonUtils.getVariableFromJson(json, "$.operation")).hasToString("SET");
        int beds = Integer.parseInt(JsonUtils.getVariableFromJson(json, "$.beds").toString());
        int availableBeds = Integer.parseInt(JsonUtils.getVariableFromJson(json, "$.availableBeds").toString());
        Assertions.assertThat(availableBeds).isLessThanOrEqualTo(beds);
    }

    @Test
    void shouldGenerateDeeplyNestedDeterministicObjectArraysWithoutExponentialBacktracking() {
        StringSchema fixedEnum = new StringSchema();
        fixedEnum.setEnum(List.of("ONLY_VALUE"));
        Schema<?> current = new ObjectSchema().addProperty("kind", fixedEnum);
        for (int depth = 1; depth <= 5; depth++) {
            ArraySchema arraySchema = new ArraySchema();
            arraySchema.setItems(current);
            current = new ObjectSchema()
                    .addProperty("kind", fixedEnum)
                    .addProperty("items" + depth, arraySchema);
        }
        globalContext.getSchemaMap().put("NestedRoot", current);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        long startNanos = System.nanoTime();
        List<String> generated = generator.generate("NestedRoot");
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;

        Assertions.assertThat(generated).isNotEmpty();
        Assertions.assertThat(generated.getFirst()).contains("ONLY_VALUE", "items5");
        Assertions.assertThat(elapsedMs).isLessThan(500L);
    }

    @Test
    void shouldNotThrowStackOverflowErrorOnCyclicOneOfAndAllOfSchemas() {
        Schema<?> parent = new Schema<>();
        parent.setOneOf(List.of(new Schema<>().$ref("#/components/schemas/ChildTrue")));
        ObjectSchema child = new ObjectSchema();
        child.addProperty("operator", new StringSchema()._default("isTrue"));
        child.setAllOf(List.of(new Schema<>().$ref("#/components/schemas/ParentBoolean")));
        globalContext.getSchemaMap().put("ParentBoolean", parent);
        globalContext.getSchemaMap().put("ChildTrue", child);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 2, "UPPER_SNAKE_CASE").withMaxExamples(5);
        List<String> generated = generator.generate("ParentBoolean");

        Assertions.assertThat(generated).isNotEmpty();
        Assertions.assertThat(generated.getFirst()).contains("isTrue");
    }

    @Test
    void shouldGenerateSmallPositiveQuantityAndIsoTimestampsForUnformattedFromToFields() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("quantity", new IntegerSchema());
        schema.addProperty("from", new StringSchema());
        schema.addProperty("to", new StringSchema());
        globalContext.getSchemaMap().put("FilterQuery", schema);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, true, 2);
        String json = generator.generate("FilterQuery").getFirst();

        Assertions.assertThat(JsonUtils.getVariableFromJson(json, "$.quantity")).hasToString("1");
        Assertions.assertThat(JsonUtils.getVariableFromJson(json, "$.from")).hasToString("2026-01-01T00:00:00Z");
        Assertions.assertThat(JsonUtils.getVariableFromJson(json, "$.to")).hasToString("2026-01-02T00:00:00Z");
    }

    @Test
    void shouldSkipPolymorphicBaseSchemaInOneOfAndPropagateTopLevelAllOfRequiredFields() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Pet Shelter API", "version": "1.0.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "PetAdoptionRequest": {
                        "type": "object",
                        "required": ["pet"],
                        "properties": {
                          "pet": {
                            "oneOf": [
                              { "$ref": "#/components/schemas/Pet" },
                              { "$ref": "#/components/schemas/Dog" },
                              { "$ref": "#/components/schemas/Cat" }
                            ]
                          }
                        }
                      },
                      "Pet": {
                        "discriminator": { "propertyName": "petType" },
                        "properties": { "petType": { "type": "string" } },
                        "required": ["petType"]
                      },
                      "Dog": {
                        "allOf": [
                          { "$ref": "#/components/schemas/Pet" },
                          {
                            "type": "object",
                            "properties": {
                              "packSize": { "type": "integer", "example": 4 },
                              "bark": { "type": "boolean", "example": true },
                              "breed": { "type": "string", "example": "Husky" },
                              "nickname": { "type": "string", "example": "Rex" }
                            }
                          }
                        ],
                        "required": ["packSize", "bark", "breed"]
                      },
                      "Cat": {
                        "allOf": [
                          { "$ref": "#/components/schemas/Pet" },
                          {
                            "type": "object",
                            "properties": {
                              "huntingSkill": { "type": "string", "example": "adventurous" }
                            }
                          }
                        ]
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<OpenAPIModelGeneratorV2.GeneratedPayload> payloads = generator.generateWithMetadata("PetAdoptionRequest");

        Assertions.assertThat(payloads)
                .hasSize(2)
                .noneSatisfy(gp -> Assertions.assertThat(gp.payload()).contains("\"petType\":\"PET\""));

        OpenAPIModelGeneratorV2.GeneratedPayload dogPayload = payloads.stream()
                .filter(gp -> gp.payload().contains("\"petType\":\"DOG\""))
                .findFirst()
                .orElseThrow();
        Assertions.assertThat(dogPayload.requiredFields())
                .contains("pet", "pet#petType", "pet#packSize", "pet#bark", "pet#breed")
                .doesNotContain("pet#nickname");

        OpenAPIModelGeneratorV2.GeneratedPayload catPayload = payloads.stream()
                .filter(gp -> gp.payload().contains("\"petType\":\"CAT\""))
                .findFirst()
                .orElseThrow();
        Assertions.assertThat(catPayload.requiredFields())
                .contains("pet", "pet#petType")
                .doesNotContain("pet#packSize", "pet#bark", "pet#breed");
        Assertions.assertThat(globalContext.getSchemaMap().get("Pet").getRequired())
                .containsExactly("petType");
    }

    @Test
    void shouldRecordResolvedPrimitiveSchemaWhenPropertyUsesRef() {
        StringSchema petStatus = new StringSchema();
        petStatus.setEnum(List.of("AVAILABLE", "PENDING", "ADOPTED"));
        ObjectSchema adoptionRequest = new ObjectSchema();
        adoptionRequest.addProperty("status", new Schema<>().$ref("#/components/schemas/PetStatus")._default("PENDING"));

        globalContext.getSchemaMap().put("PetStatus", petStatus);
        globalContext.getSchemaMap().put("AdoptionRequest", adoptionRequest);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        generator.generateWithMetadata("AdoptionRequest");

        Schema<?> recorded = generator.getRequestDataTypes().get("status");
        Assertions.assertThat(recorded).isNotNull();
        Assertions.assertThat(recorded.getType()).isEqualTo("string");
        Assertions.assertThat(recorded.getDefault()).isEqualTo("PENDING");
        Assertions.assertThat((List<?>) recorded.getEnum()).isEqualTo(List.of("AVAILABLE", "PENDING", "ADOPTED"));
        Assertions.assertThat(petStatus.getExtensions()).isNull();
    }

    @Test
    void shouldCoverOffsetLatLonAdditionalPropertiesRefAndRandomNumberBranches() {
        ObjectSchema geoSchema = new ObjectSchema();
        geoSchema.addProperty("pageOffset", new IntegerSchema());
        geoSchema.addProperty("latitude", new NumberSchema());
        geoSchema.addProperty("longitude", new NumberSchema().format("float"));
        Schema<?> mapWithRef = new ObjectSchema().additionalProperties(new Schema<>().$ref("#/components/schemas/TagVal"));
        Schema<?> namedMap = new ObjectSchema().name("namedEntry").additionalProperties(new StringSchema());
        geoSchema.addProperty("refMap", mapWithRef);
        geoSchema.addProperty("namedMap", namedMap);

        globalContext.getSchemaMap().put("TagVal", new StringSchema()._default("v"));
        globalContext.getSchemaMap().put("GeoQuery", geoSchema);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 1, true, 2);
        List<String> generated = generator.generate("GeoQuery");
        Assertions.assertThat(generated).isNotEmpty();
        Assertions.assertThat(generated.getFirst()).contains("pageOffset", "latitude", "longitude", "refMap", "namedMap");
        // Calling getExampleFromAdditionalPropertiesSchema a second time hits the globalContext cache
        Assertions.assertThat(generator.getExampleFromAdditionalPropertiesSchema("refMap", mapWithRef)).isNotEmpty();

        Assertions.assertThat(generator.randomNumber(5.0, 5.0)).isEqualTo(5.0);
        Assertions.assertThat(generator.randomNumber(null, 0.0)).isZero();
        Assertions.assertThat(generator.randomNumber(null, 10.0)).isBetween(0.0, 10.0);
        Assertions.assertThat(generator.randomNumber(null, -10.0)).isLessThanOrEqualTo(-10.0);
        Assertions.assertThat(generator.generateAndRecordIfExceptionThrown("prop", "[a-z]", () -> {
            throw new IllegalStateException("fail");
        })).isEqualTo(OpenAPIModelGeneratorV2.DEFAULT_STRING_WHEN_GENERATION_FAILS);

        // Cover collectRequiredFields edge cases, recordRequestSchema with null, and fallbackStringItemValue
        ReflectionTestUtils.invokeMethod(generator, "recordRequestSchema", "p", (Schema<?>) null);
        Assertions.assertThat((Set<?>) ReflectionTestUtils.invokeMethod(
                generator, "collectRequiredFields", (Schema<?>) null, "", new HashSet<>())).isEmpty();
        Assertions.assertThat((Set<?>) ReflectionTestUtils.invokeMethod(
                generator, "collectRequiredFields", new Schema<>().$ref("#/components/schemas/Missing"), "", new HashSet<>())).isEmpty();
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(
                OpenAPIModelGeneratorV2.class, "getFreeFormArrayItem", 10)).isEqualTo("cats10");
    }

    @Test
    void shouldIgnoreDefaultValueThatViolatesPatternConstraint() {
        Schema<?> urlParam = new Schema<>().type("string")._default("").pattern("^https://[a-z]+\\.example\\.com$");
        Schema<?> container = new Schema<>().type("object").addProperty("url", urlParam);
        globalContext.getSchemaMap().put("UrlQuery", container);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 2);
        List<String> generated = generator.generate("UrlQuery");

        Assertions.assertThat(generated).isNotEmpty();
        String urlVal = String.valueOf(JsonUtils.getVariableFromJson(generated.getFirst(), "url"));
        Assertions.assertThat(urlVal).matches("^https://[a-z]+\\.example\\.com$");
    }

    @Test
    void shouldPreserveSinglePropertyObjectArrayItemsUnwrapMapArrayValuesCoerceExamplesAndRespectDiscriminatorEnums() {
        Schema<?> itemObj = new Schema<>().type("object").addProperty("workspaceId", new Schema<>().type("string"));
        globalContext.getSchemaMap().put("TerminateRequest", itemObj);
        Schema<?> namedArr = new Schema<>().type("array").items(new Schema<>().$ref("#/components/schemas/TerminateRequest"));
        globalContext.getSchemaMap().put("TerminateRequests", namedArr);

        Schema<?> mapOfArrays = new Schema<>().type("object")
                .additionalProperties(new Schema<>().type("array").items(new Schema<>().type("string")));

        Schema<?> stringArrayWithBadExample = new Schema<>().type("array")
                .items(new Schema<>().type("string"))
                .example("['MY_GROUP1', 'MY_GROUP2']");
        Schema<?> intWithStringExample = new Schema<>().type("integer").example("14");
        Schema<?> objWithJsonExample = new Schema<>().type("object").example("{\"k\":\"v\"}");

        Schema<?> discObj = new Schema<>().type("object")
                .discriminator(new io.swagger.v3.oas.models.media.Discriminator().propertyName("type"))
                .addProperty("type", new Schema<>().type("string")._enum(List.of("STRING", "THRESHOLD")));

        Schema<?> root = new Schema<>().type("object")
                .addProperty("requests", new Schema<>().$ref("#/components/schemas/TerminateRequests"))
                .addProperty("actions", mapOfArrays)
                .addProperty("groups", stringArrayWithBadExample)
                .addProperty("petId", intWithStringExample)
                .addProperty("metadata", objWithJsonExample)
                .addProperty("condition", discObj);
        globalContext.getSchemaMap().put("ComplianceRoot", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 2);
        List<String> generated = generator.generate("ComplianceRoot");
        Assertions.assertThat(generated).isNotEmpty();
        var rootObj = JsonUtils.parseAsJsonElement(generated.getFirst()).getAsJsonObject();

        Assertions.assertThat(rootObj.getAsJsonArray("requests").get(0).isJsonObject()).isTrue();
        Assertions.assertThat(rootObj.getAsJsonArray("requests").get(0).getAsJsonObject().has("workspaceId")).isTrue();
        Assertions.assertThat(rootObj.getAsJsonObject("actions").get("key").isJsonArray()).isTrue();
        Assertions.assertThat(rootObj.get("groups").isJsonArray()).isTrue();
        Assertions.assertThat(rootObj.get("petId").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(rootObj.get("petId").getAsInt()).isEqualTo(14);
        Assertions.assertThat(rootObj.get("metadata").isJsonObject()).isTrue();
        Assertions.assertThat(rootObj.getAsJsonObject("condition").get("type").getAsString()).isIn("STRING", "THRESHOLD");

        Schema<?> synthUuidArray = new Schema<>().type("array").items(new Schema<>().type("string").format("uuid"));
        globalContext.getSchemaMap().put(OpenAPIModelGeneratorV2.SYNTH_SCHEMA_NAME + "Uuids", synthUuidArray);
        List<String> uuidPayloads = generator.generate(OpenAPIModelGeneratorV2.SYNTH_SCHEMA_NAME + "Uuids");
        Assertions.assertThat(uuidPayloads).isNotEmpty();
        String firstUuid = JsonUtils.parseAsJsonElement(uuidPayloads.getFirst()).getAsJsonArray().get(0).getAsString();
        Assertions.assertThat(java.util.UUID.fromString(firstUuid)).isNotNull();
    }

    @Test
    void shouldPopulateFreeFormObjectPreserveSameNameChildObjectAndAvoidFloatIntSwap() {
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, true, 2);

        Schema<?> resourceSchema = new Schema<>().type("object")
                .required(List.of("name", "configuration"))
                .addProperty("name", new Schema<>().type("string"))
                .addProperty("configuration", new Schema<>().type("object"));
        globalContext.getSchemaMap().put("GraviteeResource", resourceSchema);
        JsonObject resourceJson = JsonUtils.parseAsJsonElement(generator.generate("GraviteeResource").getFirst()).getAsJsonObject();
        Assertions.assertThat(resourceJson.has("configuration")).isTrue();
        Assertions.assertThat(resourceJson.get("configuration").isJsonObject()).isTrue();

        Schema<?> innerSig = new Schema<>().type("object")
                .required(List.of("signature"))
                .addProperty("signature", new Schema<>().type("string"));
        Schema<?> outerSig = new Schema<>().type("object")
                .addProperty("signature", innerSig);
        globalContext.getSchemaMap().put("ConsentArtifact", outerSig);
        JsonObject consentJson = JsonUtils.parseAsJsonElement(generator.generate("ConsentArtifact").getFirst()).getAsJsonObject();
        Assertions.assertThat(consentJson.get("signature").isJsonObject()).isTrue();
        Assertions.assertThat(consentJson.getAsJsonObject("signature").get("signature").isJsonPrimitive()).isTrue();

        Schema<?> styleInfo = new Schema<>().type("object")
                .addProperty("pixelFontSize", new Schema<>().type("number").minimum(BigDecimal.valueOf(1000)).maximum(BigDecimal.valueOf(2000)))
                .addProperty("fontSize", new Schema<>().type("integer").format("int32").minimum(BigDecimal.valueOf(10)).maximum(BigDecimal.valueOf(20)));
        globalContext.getSchemaMap().put("StyleInfo", styleInfo);
        JsonObject styleJson = JsonUtils.parseAsJsonElement(generator.generate("StyleInfo").getFirst()).getAsJsonObject();
        Assertions.assertThat(styleJson.get("fontSize").getAsBigDecimal().stripTrailingZeros().scale()).isLessThanOrEqualTo(0);

        Schema<?> stopSchema = new Schema<>().type("object").addProperty("id", new Schema<>().type("string"));
        globalContext.getSchemaMap().put("RouteStop", stopSchema);
        Schema<?> routeSchema = new Schema<>().type("object")
                .addProperty("stops", new Schema<>().type("array").items(
                        new Schema<>().oneOf(List.of(new Schema<>().$ref("#/components/schemas/RouteStop")))));
        globalContext.getSchemaMap().put("RouteContainer", routeSchema);
        JsonObject routeJson = JsonUtils.parseAsJsonElement(generator.generate("RouteContainer").getFirst()).getAsJsonObject();
        Assertions.assertThat(routeJson.getAsJsonArray("stops").get(0).getAsJsonObject().has("stops.items")).isFalse();
        Assertions.assertThat(routeJson.getAsJsonArray("stops").get(0).getAsJsonObject().has("id")).isTrue();

        Schema<?> costSchema = new Schema<>().type("object")
                .addProperty("duty", new Schema<>().type("number").multipleOf(new BigDecimal("0.01")).minimum(BigDecimal.ONE).maximum(BigDecimal.TEN));
        globalContext.getSchemaMap().put("CostModel", costSchema);
        BigDecimal duty = JsonUtils.parseAsJsonElement(generator.generate("CostModel").getFirst())
                .getAsJsonObject().get("duty").getAsBigDecimal();
        Assertions.assertThat(duty.remainder(new BigDecimal("0.01"))).isEqualByComparingTo(BigDecimal.ZERO);

        Schema<?> invoiceSchema = new Schema<>().type("object")
                .addProperty("amount", new Schema<>().type("string").format("number"))
                .addProperty("capped", new Schema<>().type("string").format("number").minimum(BigDecimal.ONE).maximum(BigDecimal.TEN))
                .addProperty("total", new Schema<>().type("number").format("number"));
        globalContext.getSchemaMap().put("InvoiceModel", invoiceSchema);
        JsonObject invoiceJson = JsonUtils.parseAsJsonElement(generator.generate("InvoiceModel").getFirst()).getAsJsonObject();
        Assertions.assertThat(invoiceJson.getAsJsonPrimitive("amount").isString()).isTrue();
        Assertions.assertThat(invoiceJson.get("amount").getAsString()).matches("-?\\d+(\\.\\d+)?");
        Assertions.assertThat(invoiceJson.getAsJsonPrimitive("capped").isString()).isTrue();
        Assertions.assertThat(new BigDecimal(invoiceJson.get("capped").getAsString())).isBetween(BigDecimal.ONE, BigDecimal.TEN);
        Assertions.assertThat(invoiceJson.getAsJsonPrimitive("total").isNumber()).isTrue();

        Schema<?> nameAndKind = new Schema<>().type("object")
                .addProperty("name", new Schema<>().type("string"))
                .addProperty("kind", new Schema<>().type("string"));
        Schema<?> metricUpdate = new Schema<>().type("object").addProperty("name", nameAndKind);
        globalContext.getSchemaMap().put("MetricUpdate", metricUpdate);
        Assertions.assertThat(JsonUtils.parseAsJsonElement(generator.generate("MetricUpdate").getFirst())
                .getAsJsonObject().get("name").isJsonObject()).isTrue();

        Schema<?> scalarAnyOf = new Schema<>().anyOf(List.of(
                new Schema<>().type("string"), new Schema<>().type("integer"), new Schema<>().type("boolean")));
        Schema<?> paramsMap = new Schema<>().type("object").additionalProperties(scalarAnyOf);
        Schema<?> pipelineReq = new Schema<>().type("object").addProperty("parameters", paramsMap);
        globalContext.getSchemaMap().put("PipelineReq", pipelineReq);
        JsonObject pipeJson = JsonUtils.parseAsJsonElement(generator.generate("PipelineReq").getFirst()).getAsJsonObject();
        Assertions.assertThat(pipeJson.getAsJsonObject("parameters").get("key").isJsonPrimitive()).isTrue();

        Schema<?> untypedValueItem = new Schema<>().type("object")
                .required(List.of("name", "value"))
                .addProperty("name", new Schema<>().type("string"))
                .addProperty("value", new Schema<>().example("v"));
        Schema<?> articleSchema = new Schema<>().type("object")
                .addProperty("custom_fields_list", new Schema<>().type("array").minItems(2).maxItems(2).items(untypedValueItem));
        globalContext.getSchemaMap().put("ArticleCreate", articleSchema);
        var fieldsArr = JsonUtils.parseAsJsonElement(generator.generate("ArticleCreate").getFirst())
                .getAsJsonObject().getAsJsonArray("custom_fields_list");
        Assertions.assertThat(fieldsArr).hasSize(2);
        Assertions.assertThat(fieldsArr.get(0).getAsJsonObject().has("value")).isTrue();
        Assertions.assertThat(fieldsArr.get(1).getAsJsonObject().has("value")).isTrue();

        Schema<?> pagingSchema = new Schema<>().type("object")
                .addProperty("page", new Schema<>().type("integer")._default(1))
                .addProperty("per_page", new Schema<>().type("integer")._enum(List.of(10, 20, 50)));
        globalContext.getSchemaMap().put("PagingParams", pagingSchema);
        JsonObject pagingJson = JsonUtils.parseAsJsonElement(generator.generate("PagingParams").getFirst()).getAsJsonObject();
        Assertions.assertThat(pagingJson.get("per_page").getAsInt()).isIn(10, 20, 50);
    }

    @Test
    void shouldHandleTypelessByteFalsePropExclusiveMinBadPatternAndNullEnum() {
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, true, 2);

        Schema<?> typelessByte = new Schema<>().type("object")
                .addProperty("pubKey", new Schema<>().format("byte"));
        globalContext.getSchemaMap().put("TypelessByte", typelessByte);
        String pubKey = JsonUtils.parseAsJsonElement(generator.generate("TypelessByte").getFirst())
                .getAsJsonObject().get("pubKey").getAsString();
        Assertions.assertThatNoException().isThrownBy(() -> java.util.Base64.getDecoder().decode(pubKey));

        Schema<?> withFalseProp = new Schema<>().type("object")
                .addProperty("allowed", new Schema<>().type("string"))
                .addProperty("forbidden", new Schema<>().booleanSchemaValue(false));
        globalContext.getSchemaMap().put("WithFalseProp", withFalseProp);
        JsonObject falseJson = JsonUtils.parseAsJsonElement(generator.generate("WithFalseProp").getFirst()).getAsJsonObject();
        Assertions.assertThat(falseJson.has("forbidden")).isFalse();

        Schema<?> exMinMult = new Schema<>().type("object")
                .addProperty("step", new Schema<>().type("number").multipleOf(BigDecimal.TEN)
                        .exclusiveMinimumValue(BigDecimal.ZERO).maximum(BigDecimal.valueOf(20)));
        globalContext.getSchemaMap().put("ExMinMult", exMinMult);
        BigDecimal stepVal = JsonUtils.parseAsJsonElement(generator.generate("ExMinMult").getFirst())
                .getAsJsonObject().get("step").getAsBigDecimal();
        Assertions.assertThat(stepVal).isGreaterThan(BigDecimal.ZERO);
        Assertions.assertThat(stepVal.remainder(BigDecimal.TEN)).isEqualByComparingTo(BigDecimal.ZERO);

        Schema<?> badPatternExample = new Schema<>().type("object")
                .addProperty("orderBy", new Schema<>().type("string")
                        .pattern("^-?\\w+(,-?\\w+)*$").example("-companyName,address.houseNumber"));
        globalContext.getSchemaMap().put("BadPatternEx", badPatternExample);
        String orderBy = JsonUtils.parseAsJsonElement(generator.generate("BadPatternEx").getFirst())
                .getAsJsonObject().get("orderBy").getAsString();
        Assertions.assertThat(orderBy).matches("^-?\\w+(,-?\\w+)*$");

        Schema<?> zeroMaxLen = new Schema<>().type("object")
                .addProperty("emptyField", new Schema<>().type("string").maxLength(0));
        globalContext.getSchemaMap().put("ZeroMaxLen", zeroMaxLen);
        Assertions.assertThat(JsonUtils.parseAsJsonElement(generator.generate("ZeroMaxLen").getFirst())
                .getAsJsonObject().get("emptyField").getAsString()).isEmpty();

        globalContext.getSchemaMap().put("AwsString", new Schema<>().type("string"));
        Schema<?> ec2Array = new Schema<>().type("object")
                .addProperty("AddAllowedPrincipals", new Schema<>().type("array").items(
                        new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/AwsString"), new Schema<>()))));
        globalContext.getSchemaMap().put("Ec2Req", ec2Array);
        Assertions.assertThat(JsonUtils.parseAsJsonElement(generator.generate("Ec2Req").getFirst())
                .getAsJsonObject().getAsJsonArray("AddAllowedPrincipals").get(0).isJsonPrimitive()).isTrue();

        Schema<?> nullEnum = new Schema<>().type("object");
        nullEnum.setEnum(java.util.Collections.singletonList(null));
        globalContext.getSchemaMap().put("NullEnum", nullEnum);
        globalContext.getSchemaMap().put("ThemeEnum", new Schema<>().type("string")._enum(List.of("light", "dark")));
        Schema<?> patchedUser = new Schema<>().type("object")
                .addProperty("theme_mode", new Schema<>().oneOf(List.of(
                        new Schema<>().$ref("#/components/schemas/NullEnum"),
                        new Schema<>().$ref("#/components/schemas/ThemeEnum"))));
        globalContext.getSchemaMap().put("PatchedUser", patchedUser);
        Assertions.assertThat(generator.generate("PatchedUser"))
                .allSatisfy(p -> Assertions.assertThat(JsonUtils.parseAsJsonElement(p)
                        .getAsJsonObject().get("theme_mode").isJsonPrimitive()).isTrue());

        Schema<?> freeformMapArray = new Schema<>().type("object")
                .addProperty("details", new Schema<>().type("array")
                        .items(new Schema<>().additionalProperties(new Schema<>().type("string"))));
        globalContext.getSchemaMap().put("ErrorDetails", freeformMapArray);
        Assertions.assertThat(JsonUtils.parseAsJsonElement(generator.generate("ErrorDetails").getFirst())
                .getAsJsonObject().getAsJsonArray("details").get(0).isJsonObject()).isTrue();
    }

    @Test
    void shouldResolveRequiredFieldsForImplicitDiscriminatorAndRootDiscriminatorExamples() {
        Schema<?> baseEvent = new Schema<>().type("object")
                .required(List.of("eventType"))
                .addProperty("eventType", new Schema<>().type("string"))
                .discriminator(new io.swagger.v3.oas.models.media.Discriminator().propertyName("eventType"));
        Schema<?> metricEvent = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/BaseEvent"),
                new Schema<>().type("object")
                        .required(List.of("value", "unit"))
                        .addProperty("value", new Schema<>().type("number"))
                        .addProperty("unit", new Schema<>().type("string"))));
        Schema<?> pingEvent = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/BaseEvent"),
                new Schema<>().type("object")
                        .addProperty("seq", new Schema<>().type("integer"))));

        globalContext.getSchemaMap().put("BaseEvent", baseEvent);
        globalContext.getSchemaMap().put("MetricEvent", metricEvent);
        globalContext.getSchemaMap().put("PingEvent", pingEvent);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 2);

        List<String> metricReq = generator.getRequiredFields("BaseEvent",
                "{\"eventType\":\"MetricEvent\",\"value\":10,\"unit\":\"ms\"}");
        List<String> pingReq = generator.getRequiredFields("BaseEvent",
                "{\"eventType\":\"PingEvent\",\"seq\":1}");
        List<String> unknownReq = generator.getRequiredFields("BaseEvent",
                "{\"eventType\":\"UnknownEvent\"}");

        Assertions.assertThat(metricReq).containsExactlyInAnyOrder("eventType", "value", "unit");
        Assertions.assertThat(pingReq).containsExactlyInAnyOrder("eventType");
        Assertions.assertThat(unknownReq).containsExactlyInAnyOrder("eventType");
        Assertions.assertThat(globalContext.getSchemaMap()).doesNotContainKey("UnknownEvent");
    }

    @Test
    void shouldResolveOneOfConstVariantAndFreeFormRequiredPropertiesForExample() {
        Schema<?> bookVariant = new Schema<>().type("object")
                .required(List.of("category", "isbn"))
                .addProperty("category", new Schema<>().type("string")._const("BOOK"))
                .addProperty("isbn", new Schema<>().type("string"));
        Schema<?> movieVariant = new Schema<>().type("object")
                .required(List.of("category", "runtime"))
                .addProperty("category", new Schema<>().type("string")._const("MOVIE"))
                .addProperty("runtime", new Schema<>().type("integer"));
        Schema<?> catalogOneOf = new Schema<>().oneOf(List.of(bookVariant, movieVariant));
        Schema<?> freeFormReq = new Schema<>().type("object").required(List.of("tenantId"));

        globalContext.getSchemaMap().put("CatalogOneOf", catalogOneOf);
        globalContext.getSchemaMap().put("FreeFormReq", freeFormReq);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 2);

        Assertions.assertThat(generator.getRequiredFields("CatalogOneOf", "{\"category\":\"MOVIE\",\"runtime\":120}"))
                .containsExactlyInAnyOrder("category", "runtime");
        Assertions.assertThat(generator.getRequiredFields("FreeFormReq", "{\"tenantId\":\"t1\"}"))
                .containsExactly("tenantId");
    }

    @Test
    void shouldInferMixedDiscriminatorValuesFromContractEnumWhenMappingIsMissing() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Parcel Dispatch API", "version": "1.0.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "DispatchRequest": {
                        "type": "object",
                        "properties": {
                          "delivery": {
                            "oneOf": [
                              { "$ref": "#/components/schemas/DeliveryOption" },
                              { "$ref": "#/components/schemas/Bike" },
                              { "$ref": "#/components/schemas/AirMail" },
                              { "$ref": "#/components/schemas/FedEx" },
                              { "$ref": "#/components/schemas/SeaFreight" }
                            ]
                          }
                        }
                      },
                      "DeliveryOption": {
                        "discriminator": { "propertyName": "mode" },
                        "properties": { "mode": { "type": "string" } },
                        "required": ["mode"]
                      },
                      "Bike": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "riderZone": { "type": "string" } } }
                        ]
                      },
                      "AirMail": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "airportCode": { "type": "string" } } }
                        ]
                      },
                      "FedEx": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "serviceTier": { "type": "string" } } }
                        ]
                      },
                      "SeaFreight": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "vesselId": { "type": "string" } } }
                        ]
                      },
                      "ParcelSummary": {
                        "type": "object",
                        "properties": {
                          "deliveryMode": {
                            "type": "string",
                            "enum": ["BIKE", "AIR_MAIL", "FEDEX", "SEA_FREIGHT"]
                          }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> modes = generator.generate("DispatchRequest").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.delivery.mode").toString())
                .toList();

        Assertions.assertThat(modes).containsExactlyInAnyOrder("BIKE", "AIR_MAIL", "FEDEX", "SEA_FREIGHT");
    }

    @Test
    void shouldInferMixedDiscriminatorValuesFromParentDescriptionWhenNoEnumExists() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Parcel Dispatch API", "version": "1.0.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "DispatchRequest": {
                        "type": "object",
                        "properties": {
                          "delivery": {
                            "oneOf": [
                              { "$ref": "#/components/schemas/DeliveryOption" },
                              { "$ref": "#/components/schemas/Bike" },
                              { "$ref": "#/components/schemas/AirMail" },
                              { "$ref": "#/components/schemas/FedEx" }
                            ]
                          }
                        }
                      },
                      "DeliveryOption": {
                        "description": "Delivery option discriminated by `mode`: - **BIKE**: courier - **AIR_MAIL**: air freight - **FEDEX**: FedEx overnight",
                        "discriminator": { "propertyName": "mode" },
                        "properties": { "mode": { "type": "string" } },
                        "required": ["mode"]
                      },
                      "Bike": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "riderZone": { "type": "string" } } }
                        ]
                      },
                      "AirMail": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "airportCode": { "type": "string" } } }
                        ]
                      },
                      "FedEx": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "serviceTier": { "type": "string" } } }
                        ]
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> modes = generator.generate("DispatchRequest").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.delivery.mode").toString())
                .toList();

        Assertions.assertThat(modes).containsExactlyInAnyOrder("BIKE", "AIR_MAIL", "FEDEX");
    }

    @Test
    void shouldMatchDirectDiscriminatorEnumUsingNormalizedEqualityBeforeSubstring() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Mail API", "version": "1.0.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "Envelope": {
                        "type": "object",
                        "properties": {
                          "carrier": {
                            "oneOf": [
                              { "$ref": "#/components/schemas/Mail" },
                              { "$ref": "#/components/schemas/AirMail" }
                            ]
                          }
                        }
                      },
                      "CarrierBase": {
                        "discriminator": { "propertyName": "kind" },
                        "properties": {
                          "kind": {
                            "type": "string",
                            "enum": ["MAIL", "AIR_MAIL"]
                          }
                        },
                        "required": ["kind"]
                      },
                      "Mail": {
                        "allOf": [
                          { "$ref": "#/components/schemas/CarrierBase" },
                          { "type": "object", "properties": { "stamp": { "type": "string" } } }
                        ]
                      },
                      "AirMail": {
                        "allOf": [
                          { "$ref": "#/components/schemas/CarrierBase" },
                          { "type": "object", "properties": { "flightNo": { "type": "string" } } }
                        ]
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> kinds = generator.generate("Envelope").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.carrier.kind").toString())
                .toList();

        Assertions.assertThat(kinds).containsExactlyInAnyOrder("MAIL", "AIR_MAIL");
    }

    @Test
    void shouldInferDiscriminatorValueWhenGeneratingStandaloneAllOfChildAndRespectExplicitMappingPrecedence() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Parcel Dispatch API", "version": "1.0.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "DeliveryOption": {
                        "discriminator": { "propertyName": "mode" },
                        "properties": { "mode": { "type": "string" } },
                        "required": ["mode"]
                      },
                      "FedEx": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "tier": { "type": "string" } } }
                        ]
                      },
                      "AirMail": {
                        "allOf": [
                          { "$ref": "#/components/schemas/DeliveryOption" },
                          { "type": "object", "properties": { "airport": { "type": "string" } } }
                        ]
                      },
                      "ParcelSummary": {
                        "type": "object",
                        "properties": {
                          "deliveryOptionMode": {
                            "type": "string",
                            "enum": ["FEDEX", "AIR_MAIL"]
                          }
                        }
                      },
                      "MappedUnion": {
                        "oneOf": [
                          { "$ref": "#/components/schemas/AlphaBox" },
                          { "$ref": "#/components/schemas/BetaBox" }
                        ],
                        "discriminator": {
                          "propertyName": "boxType",
                          "mapping": {
                            "alpha-custom": "#/components/schemas/AlphaBox"
                          }
                        }
                      },
                      "AlphaBox": {
                        "type": "object",
                        "properties": { "boxType": { "type": "string" } },
                        "required": ["boxType"]
                      },
                      "BetaBox": {
                        "type": "object",
                        "properties": { "boxType": { "type": "string" } },
                        "required": ["boxType"]
                      },
                      "BoxSummary": {
                        "type": "object",
                        "properties": {
                          "boxType": {
                            "type": "string",
                            "enum": ["ALPHA_BOX", "BETA_BOX"]
                          }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        String fedExMode = JsonUtils.getVariableFromJson(generator.generate("FedEx").getFirst(), "$.mode").toString();
        String airMailMode = JsonUtils.getVariableFromJson(generator.generate("AirMail").getFirst(), "$.mode").toString();
        List<String> mappedBoxTypes = generator.generate("MappedUnion").stream()
                .map(example -> JsonUtils.getVariableFromJson(example, "$.boxType").toString())
                .toList();

        Assertions.assertThat(fedExMode).isEqualTo("FEDEX");
        Assertions.assertThat(airMailMode).isEqualTo("AIR_MAIL");
        Assertions.assertThat(mappedBoxTypes).containsExactlyInAnyOrder("alpha-custom", "beta-box");
    }

    @Test
    void shouldFallbackWhenObjectSchemaExampleHasInvalidNestedFieldsOrAdditionalProperties() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "Example Validation", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "TimeEntry": {
                        "type": "object",
                        "additionalProperties": false,
                        "required": ["activityNumber", "date", "employeeNumber"],
                        "properties": {
                          "activityNumber": { "type": "integer" },
                          "date": { "type": "string", "format": "date" },
                          "employeeNumber": { "type": "integer" }
                        },
                        "example": {
                          "Description": "stale pascal case example",
                          "Id": 42
                        }
                      },
                      "ZuoraJob": {
                        "type": "object",
                        "required": ["contractEffectiveDate", "effectiveStartDate", "orgIds"],
                        "properties": {
                          "contractEffectiveDate": { "type": "string", "format": "date" },
                          "effectiveStartDate": { "type": "string", "format": "date-time" },
                          "orgIds": {
                            "type": "array",
                            "items": { "type": "string", "format": "uuid", "minLength": 36 }
                          }
                        },
                        "example": {
                          "contractEffectiveDate": "2013-1-15",
                          "effectiveStartDate": "2024-01-01 00:00:00",
                          "orgIds": ["402891a25a02e11c015a02f3c6100003"]
                        }
                      },
                      "ValidEntry": {
                        "type": "object",
                        "required": ["code"],
                        "properties": {
                          "code": { "type": "string" }
                        },
                        "example": { "code": "OK-123" }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        String timeEntry = generator.generate("TimeEntry").getFirst();
        Assertions.assertThat(timeEntry)
                .doesNotContain("Description")
                .contains("activityNumber")
                .contains("employeeNumber");

        String zuoraJob = generator.generate("ZuoraJob").getFirst();
        Assertions.assertThat(zuoraJob)
                .doesNotContain("2013-1-15")
                .doesNotContain("2024-01-01 00:00:00")
                .doesNotContain("402891a25a02e11c015a02f3c6100003");
        String effectiveDate = JsonUtils.getVariableFromJson(zuoraJob, "$.contractEffectiveDate").toString();
        String startDate = JsonUtils.getVariableFromJson(zuoraJob, "$.effectiveStartDate").toString();
        String firstOrgId = JsonUtils.getVariableFromJson(zuoraJob, "$.orgIds[0]").toString();
        Assertions.assertThat(effectiveDate).matches("\\d{4}-\\d{2}-\\d{2}");
        Assertions.assertThat(startDate).contains("T");
        Assertions.assertThat(firstOrgId).hasSize(36).contains("-");

        String validEntry = generator.generate("ValidEntry").getFirst();
        Assertions.assertThat(JsonUtils.getVariableFromJson(validEntry, "$.code")).hasToString("OK-123");
    }

    @Test
    void shouldRespectCaseSensitivePatternOnFormattedUuid() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "Pattern + Format", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "LoketAnnouncement": {
                        "type": "object",
                        "required": ["id"],
                        "properties": {
                          "id": {
                            "type": "string",
                            "format": "uuid",
                            "example": "b14acd0d-75d7-4fc8-8b22-4a3924585cab",
                            "pattern": "^[{(]?[0-9A-F]{8}[-]?([0-9A-F]{4}[-]?){3}[0-9A-F]{12}[)}]?$"
                          }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        String announcement = generator.generate("LoketAnnouncement").getFirst();
        String id = JsonUtils.getVariableFromJson(announcement, "$.id").toString();
        Assertions.assertThat(id)
                .matches("^[{(]?[0-9A-F]{8}[-]?([0-9A-F]{4}[-]?){3}[0-9A-F]{12}[)}]?$");
        Assertions.assertThatCode(() -> UUID.fromString(id)).doesNotThrowAnyException();
    }

    @Test
    void shouldPreservePrimitiveTypesInAnyOfAndRespectMaxLengthZeroOnTemporalFieldNames() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "AnyOf Primitives", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "StripeSubscriptionUpdate": {
                        "type": "object",
                        "properties": {
                          "billing_thresholds": {
                            "anyOf": [
                              {
                                "type": "object",
                                "properties": {
                                  "amount_gte": { "type": "integer" },
                                  "reset_billing_cycle_anchor": { "type": "boolean" }
                                }
                              },
                              { "type": "string", "enum": [""] }
                            ]
                          },
                          "cancel_at": {
                            "anyOf": [
                              { "type": "integer" },
                              { "type": "string", "enum": [""] }
                            ]
                          }
                        }
                      },
                      "RadixProfile": {
                        "type": "object",
                        "required": ["expiration_datetime"],
                        "properties": {
                          "expiration_datetime": {
                            "anyOf": [
                              { "type": "string", "format": "date-time" },
                              { "type": "string", "maxLength": 0 }
                            ]
                          }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> stripePayloads = generator.generate("StripeSubscriptionUpdate");
        Assertions.assertThat(stripePayloads).isNotEmpty();
        for (String payload : stripePayloads) {
            JsonObject root = JsonParser.parseString(payload).getAsJsonObject();
            JsonElement bt = root.get("billing_thresholds");
            if (bt.isJsonObject()) {
                JsonObject btObj = bt.getAsJsonObject();
                Assertions.assertThat(btObj.get("amount_gte").getAsJsonPrimitive().isNumber()).isTrue();
                Assertions.assertThat(btObj.get("reset_billing_cycle_anchor").getAsJsonPrimitive().isBoolean()).isTrue();
            } else {
                Assertions.assertThat(bt.getAsString()).isEmpty();
            }
            JsonElement cancelAt = root.get("cancel_at");
            Assertions.assertThat(cancelAt.getAsJsonPrimitive().isNumber() || cancelAt.getAsString().isEmpty()).isTrue();
        }

        List<String> radixPayloads = generator.generate("RadixProfile");
        Assertions.assertThat(radixPayloads).isNotEmpty();
        for (String payload : radixPayloads) {
            String exp = JsonParser.parseString(payload).getAsJsonObject().get("expiration_datetime").getAsString();
            Assertions.assertThat(exp.isEmpty() || CatsModelUtils.isValueMatchingFormat(
                    new Schema<>().type("string").format("date-time"), exp))
                    .as("Expected empty string or valid ISO date-time, got: %s", exp)
                    .isTrue();
        }
    }

    @Test
    void shouldNotEmitDegenerateEmptyObjectsForUnionExamplesOrEmptySchemaExamples() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "Non-Empty HappyPath", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "MatrixRequest": {
                        "properties": {
                          "vehicle": { "type": "string" },
                          "from_points": { "type": "array", "items": { "type": "string" } }
                        },
                        "example": {
                          "vehicle": "car",
                          "from_points": ["A", "B"]
                        }
                      },
                      "SymMatrixRequest": {
                        "properties": {
                          "vehicle": { "type": "string" },
                          "points": { "type": "array", "items": { "type": "string" } }
                        },
                        "example": {
                          "vehicle": "bike",
                          "points": ["X", "Y"]
                        }
                      },
                      "MatrixUnion": {
                        "oneOf": [
                          { "$ref": "#/components/schemas/MatrixRequest" },
                          { "$ref": "#/components/schemas/SymMatrixRequest" }
                        ]
                      },
                      "MatrixList": {
                        "type": "array",
                        "items": { "$ref": "#/components/schemas/MatrixRequest" }
                      },
                      "UpdateSubscription": {
                        "type": "object",
                        "example": {},
                        "properties": {
                          "status": { "type": "string", "enum": ["active", "disabled"] }
                        }
                      },
                      "FreeFormPatch": {
                        "type": "object",
                        "example": {}
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        List<String> unionPayloads = generator.generate("MatrixUnion");
        Assertions.assertThat(unionPayloads)
                .hasSize(2)
                .noneMatch(p -> p.equals("{}"));
        Assertions.assertThat(unionPayloads.get(0)).contains("\"vehicle\":\"car\"");
        Assertions.assertThat(unionPayloads.get(1)).contains("\"vehicle\":\"bike\"");

        String listPayload = generator.generate("MatrixList").getFirst();
        Assertions.assertThat(listPayload).isNotEqualTo("{}").contains("\"vehicle\":\"car\"");

        String subPayload = generator.generate("UpdateSubscription").getFirst();
        Assertions.assertThat(subPayload).isNotEqualTo("{}").contains("\"status\"");

        String freeForm = generator.generate("FreeFormPatch").getFirst();
        Assertions.assertThat(freeForm).isEqualTo("{}");
    }

    @Test
    void shouldRecordEffectiveScalarConstraintsInRequestDataTypesForUntypedAllOfWrapper() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "AWS AllOf Wrapper", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "DirectoryId": {
                        "type": "string",
                        "pattern": "^d-[0-9a-f]{8,63}$",
                        "minLength": 10,
                        "maxLength": 65
                      },
                      "CreateConnectClientAddInRequest": {
                        "type": "object",
                        "required": ["ResourceId"],
                        "properties": {
                          "ResourceId": {
                            "allOf": [
                              { "$ref": "#/components/schemas/DirectoryId" },
                              { "description": "The directory identifier." }
                            ]
                          }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        String payload = generator.generate("CreateConnectClientAddInRequest").getFirst();
        Assertions.assertThat(payload).containsPattern("\"ResourceId\":\"d-[0-9a-f]{8,63}\"");

        Schema<?> recorded = generator.getRequestDataTypes().get("ResourceId");
        Assertions.assertThat(recorded).isNotNull();
        Assertions.assertThat(recorded.getType()).isEqualTo("string");
        Assertions.assertThat(recorded.getPattern()).isEqualTo("^d-[0-9a-f]{8,63}$");
        Assertions.assertThat(recorded.getMinLength()).isEqualTo(10);
        Assertions.assertThat(recorded.getMaxLength()).isEqualTo(65);
    }

    @Test
    void shouldPreserveExplicitNullValuesInValidObjectNodeSchemaExamples() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "Nullable Required Example", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "Matcher": {
                        "type": "object",
                        "required": ["MatcherId", "UpdatesNotificationEndpoint"],
                        "properties": {
                          "MatcherId": { "type": "string" },
                          "UpdatesNotificationEndpoint": { "type": "string", "nullable": true }
                        }
                      },
                      "SaveConfigRequest": {
                        "type": "object",
                        "properties": {
                          "Matchers": {
                            "type": "array",
                            "items": { "$ref": "#/components/schemas/Matcher" }
                          }
                        },
                        "example": {
                          "Matchers": [
                            {
                              "MatcherId": "vtex-matcher",
                              "UpdatesNotificationEndpoint": null
                            }
                          ]
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        String payload = generator.generate("SaveConfigRequest").getFirst();
        Assertions.assertThat(payload).contains("\"UpdatesNotificationEndpoint\":null");
    }

    @Test
    void shouldNotUnwrapValidObjectExampleWhenPropertyMatchesSchemaName() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "Record Schema", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "record": {
                        "type": "object",
                        "properties": {
                          "record": { "type": "string" }
                        },
                        "example": {
                          "record": "sample"
                        }
                      },
                      "generatedRecord": {
                        "type": "object",
                        "properties": {
                          "generatedRecord": { "type": "string" }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        String recordPayload = generator.generate("record").getFirst();
        Assertions.assertThat(JsonUtils.parseAsJsonElement(recordPayload).isJsonObject()).isTrue();
        Assertions.assertThat(recordPayload).isEqualTo("{\"record\":\"sample\"}");


        String generatedPayload = generator.generate("generatedRecord").getFirst();
        Assertions.assertThat(JsonUtils.parseAsJsonElement(generatedPayload).isJsonObject()).isTrue();
        Assertions.assertThat(JsonUtils.parseAsJsonElement(generatedPayload).getAsJsonObject().has("generatedRecord")).isTrue();
    }

    @Test
    void shouldPreserveEmptyObjectSchemaExampleWhenMaxPropertiesIsZero() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "Empty Only Schema", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "EmptyOnly": {
                        "type": "object",
                        "maxProperties": 0,
                        "properties": {
                          "note": { "type": "string" }
                        },
                        "example": {}
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        Assertions.assertThat(generator.generate("EmptyOnly").getFirst()).isEqualTo("{}");
    }

    @Test
    void shouldPreserveExplicitNullValuesInArrayMapSchemaExamples() {
        Schema<?> itemSchema = new Schema<>().type("object")
                .required(List.of("x"))
                .addProperty("x", new Schema<>().type("string").nullable(true));
        Map<String, Object> itemWithNull = new HashMap<>();
        itemWithNull.put("x", null);
        Schema<?> arraySchema = new Schema<>().type("array")
                .items(itemSchema)
                .example(List.of(itemWithNull));
        globalContext.getSchemaMap().put("NullableArrayItems", arraySchema);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        String payload = generator.generate("NullableArrayItems").getFirst();
        Assertions.assertThat(payload).isEqualTo("[{\"x\":null}]");
    }

    @Test
    void shouldPreserveObjectShapeForReferencedOneOfBranchWhosePropertyMatchesSchemaName() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "OneOf Record Branch", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "Record": {
                        "type": "object",
                        "properties": {
                          "Record": { "type": "string" },
                          "version": { "type": "integer" }
                        },
                        "example": {
                          "Record": "sample",
                          "version": 1
                        }
                      },
                      "Wrapper": {
                        "type": "object",
                        "properties": {
                          "selection": {
                            "oneOf": [
                              { "$ref": "#/components/schemas/Record" }
                            ]
                          }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        String payload = generator.generate("Wrapper").getFirst();
        JsonObject root = JsonUtils.parseAsJsonElement(payload).getAsJsonObject();
        Assertions.assertThat(root.get("selection").isJsonObject()).isTrue();
        Assertions.assertThat(root.getAsJsonObject("selection").get("Record").getAsString()).isEqualTo("sample");
        Assertions.assertThat(root.getAsJsonObject("selection").get("version").getAsInt()).isEqualTo(1);
    }

    @Test
    void shouldPreserveRequiredSiblingsWhenNestedObjectHasPropertyMatchingItsOwnName() {
        String openApiJson = """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "Nested Same Name", "version": "1.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "Container": {
                        "type": "object",
                        "required": ["label"],
                        "properties": {
                          "label": {
                            "type": "object",
                            "required": ["label", "enabled"],
                            "properties": {
                              "label": {
                                "type": "object",
                                "required": ["text"],
                                "properties": {
                                  "text": { "type": "string" }
                                }
                              },
                              "enabled": { "type": "boolean" }
                            }
                          }
                        }
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiJson, null, null).getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        String payload = generator.generate("Container").getFirst();
        JsonObject root = JsonUtils.parseAsJsonElement(payload).getAsJsonObject();
        Assertions.assertThat(root.has("label")).isTrue();
        JsonObject outerLabel = root.getAsJsonObject("label");
        Assertions.assertThat(outerLabel.has("enabled")).isTrue();
        Assertions.assertThat(outerLabel.has("label")).isTrue();
        Assertions.assertThat(outerLabel.getAsJsonObject("label").has("text")).isTrue();
    }

    @Test
    void shouldPreserveTargetAndSiblingPropertyConstraintsOnObjectRef() {
        Schema<?> targetCode = new Schema<>().type("string")._enum(List.of("AB"));
        Schema<?> targetExtra = new Schema<>().type("string")._enum(List.of("keep"));
        Schema<?> entryBase = new Schema<>().type("object")
                .properties(Map.of("code", targetCode, "extra", targetExtra))
                .required(List.of("code", "extra"));

        Schema<?> siblingCode = new Schema<>().minLength(1);
        Schema<?> entryRefWithSibling = new Schema<>()
                .$ref("#/components/schemas/EntryBase")
                .properties(Map.of("code", siblingCode));

        Schema<?> wrapper = new Schema<>().type("object")
                .properties(Map.of("entry", entryRefWithSibling))
                .required(List.of("entry"))
                .example(Map.of("entry", Map.of("code", "A", "extra", "keep")));

        globalContext.getSchemaMap().put("EntryBase", entryBase);
        globalContext.getSchemaMap().put("Wrapper", wrapper);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> payloads = generator.generate("Wrapper");

        Assertions.assertThat(payloads).isNotEmpty();
        Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.entry.code")).isEqualTo("AB");
        Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.entry.extra")).isEqualTo("keep");
    }

    @Test
    void shouldPreserveYamlConstNullAndObjectRefSiblingConstraintsViaReadLocation() throws IOException {
        String yaml = """
                openapi: 3.1.0
                info:
                  title: File-backed OAS 3.1 Constraints
                  version: 1.0.0
                paths:
                  /items:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/Payload'
                      responses:
                        '200':
                          description: ok
                components:
                  schemas:
                    MarkerBox:
                      type: object
                      required: [marker]
                      properties:
                        marker:
                          type: ['null', string]
                          const: null
                    EntryBase:
                      type: object
                      required: [code, extra]
                      properties:
                        code:
                          type: string
                          enum: [AB]
                        extra:
                          type: string
                          enum: [keep]
                    Payload:
                      type: object
                      required: [box, entry]
                      example:
                        box:
                          marker: wrong
                        entry:
                          code: A
                          extra: keep
                      properties:
                        box:
                          $ref: '#/components/schemas/MarkerBox'
                        entry:
                          $ref: '#/components/schemas/EntryBase'
                          properties:
                            code:
                              minLength: 1
                """;
        Path specFile = Files.createTempFile("cats-oas31-yaml-constraints", ".yaml");
        try {
            Files.writeString(specFile, yaml);
            ParseOptions options = new ParseOptions();
            options.setResolve(true);
            options.setFlatten(true);
            OpenAPI openAPI = new OpenAPIParser().readLocation(specFile.toAbsolutePath().toString(), null, options).getOpenAPI();
            globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

            OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                    globalContext, validDataFormat,
                    new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

            List<String> payloads = generator.generate("Payload");

            Assertions.assertThat(payloads).isNotEmpty();
            Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.box.marker")).isNull();
            Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.entry.code")).isEqualTo("AB");
            Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.entry.extra")).isEqualTo("keep");
        } finally {
            Files.deleteIfExists(specFile);
        }
    }

    @Test
    void shouldNotShareMutableFieldMetadataAcrossPrimitiveRefProperties() {
        Schema<?> sharedText = new Schema<>().type("string").pattern("^https?://.*").minLength(5).maxLength(50);
        Map<String, Schema> props = new LinkedHashMap<>();
        props.put("primaryUrl", new Schema<>().$ref("#/components/schemas/SharedText"));
        props.put("secondaryValue", new Schema<>().$ref("#/components/schemas/SharedText"));
        Schema<?> container = new Schema<>().type("object")
                .properties(props)
                .required(List.of("primaryUrl", "secondaryValue"));

        globalContext.getSchemaMap().put("SharedText", sharedText);
        globalContext.getSchemaMap().put("Container", container);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> payloads = generator.generate("Container");

        Assertions.assertThat(payloads).isNotEmpty();
        Schema<?> primarySchema = generator.getRequestDataTypes().get("primaryUrl");
        Schema<?> secondarySchema = generator.getRequestDataTypes().get("secondaryValue");
        Assertions.assertThat(primarySchema).isNotSameAs(secondarySchema).isNotSameAs(sharedText);
        Assertions.assertThat(primarySchema.getExtensions())
                .containsEntry(CatsModelUtils.X_CATS_FIELD_NAME, "primaryUrl");
        Assertions.assertThat(secondarySchema.getExtensions())
                .containsEntry(CatsModelUtils.X_CATS_FIELD_NAME, "secondaryValue");
        Assertions.assertThat(sharedText.getExtensions()).isNullOrEmpty();
        Assertions.assertThat(CatsModelUtils.isComplexRegex(primarySchema)).isTrue();
        Assertions.assertThat(CatsModelUtils.isComplexRegex(secondarySchema)).isFalse();
    }

    @Test
    void shouldEnforceRequiredWriteOnlyFieldsInRequestSchemaExamplesButAllowOmissionInResponses() {
        Schema<?> mode = new Schema<>().type("string")._enum(List.of("sample"));
        Schema<?> entryCode = new Schema<>().type("string").writeOnly(true)._enum(List.of("SECRET-1"));
        Schema<?> requestSchema = new Schema<>().type("object")
                .properties(Map.of("mode", mode, "entryCode", entryCode))
                .required(List.of("mode", "entryCode"))
                .example(Map.of("mode", "sample"));

        globalContext.getSchemaMap().put("WriteOnlyBody", requestSchema);

        OpenAPIModelGeneratorV2 requestGenerator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<String> requestPayloads = requestGenerator.generate("WriteOnlyBody");

        Assertions.assertThat(requestPayloads).isNotEmpty();
        Assertions.assertThat(JsonUtils.getVariableFromJson(requestPayloads.getFirst(), "$.mode")).isEqualTo("sample");
        Assertions.assertThat(JsonUtils.getVariableFromJson(requestPayloads.getFirst(), "$.entryCode")).isEqualTo("SECRET-1");
    }

    @Test
    void shouldOmitDisallowedSiblingPropertiesInClosedAllOfBranch() {
        Schema<?> closedBranch = new Schema<>().type("object")
                .properties(Map.of("code", new Schema<>().type("string")._enum(List.of("OK"))))
                .required(List.of("code"))
                .additionalProperties(false);
        Schema<?> optionalFlagBranch = new Schema<>().type("object")
                .properties(Map.of("flag", new Schema<>().type("boolean")));
        Schema<?> composedWithExample = new Schema<>()
                .allOf(List.of(closedBranch, optionalFlagBranch))
                .example(Map.of("code", "OK", "flag", true));

        globalContext.getSchemaMap().put("ClosedAllOf", composedWithExample);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> payloads = generator.generate("ClosedAllOf");

        Assertions.assertThat(payloads).isNotEmpty();
        Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.code")).isEqualTo("OK");
        Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.flag")).isEqualTo("NOT_SET");
    }

    @Test
    void shouldPruneOptionalAllOfBranchPropertyWhenEnclosingSchemaIsClosed() {
        Schema<?> optionalFlagBranch = new Schema<>().type("object")
                .properties(Map.of("flag", new Schema<>().type("boolean")));
        Schema<?> enclosingClosed = new Schema<>().type("object")
                .properties(Map.of("code", new Schema<>().type("string")._enum(List.of("OK"))))
                .required(List.of("code"))
                .additionalProperties(false)
                .allOf(List.of(optionalFlagBranch))
                .example(Map.of("code", "OK", "flag", true));

        globalContext.getSchemaMap().put("ClosedEnclosingAllOf", enclosingClosed);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> payloads = generator.generate("ClosedEnclosingAllOf");

        Assertions.assertThat(payloads).isNotEmpty();
        Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.code")).isEqualTo("OK");
        Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.flag")).isEqualTo("NOT_SET");
    }

    @Test
    void shouldRejectInvalidPatternPropertyExample() {
        Schema<?> options = new Schema<>().type("object")
                .patternProperties(Map.of("^x-", new Schema<>().type("integer")))
                .additionalProperties(false);
        Schema<?> root = new Schema<>().type("object")
                .properties(Map.of("options", options))
                .required(List.of("options"))
                .example(Map.of("options", Map.of("x-count", "wrong")));

        globalContext.getSchemaMap().put("PatternPropsBody", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> payloads = generator.generate("PatternPropsBody");

        Assertions.assertThat(payloads).isNotEmpty();
        Assertions.assertThat(JsonUtils.getVariableFromJson(payloads.getFirst(), "$.options.x-count")).isEqualTo("NOT_SET");
    }

    @Test
    void shouldNotChangeSharedSchemasWhenExpandingADiscriminatorMapping() throws Exception {
        generateReseeded("GrandChild");
        Map<String, Schema> schemasBefore = Map.copyOf(globalContext.getSchemaMap());
        String definitionsBefore = definitions(schemasBefore);

        generateReseeded("BaseHolder");

        Assertions.assertThat(definitions(schemasBefore)).isEqualTo(definitionsBefore);
        Assertions.assertThat(globalContext.getSchemaMap().keySet()).noneMatch(name -> name.contains("CatsChanged"));
        Assertions.assertThat(JsonParser.parseString(generateReseeded("GrandChild").getFirst()).getAsJsonObject().keySet())
                .containsExactlyInAnyOrder("id", "kind", "middleProp", "grandProp");
    }

    @Test
    void shouldGenerateEveryMappedSubtypeWithInheritedPropertiesWhenTheBaseIsReferenced() throws Exception {
        for (String holder : List.of("BaseHolder", "NullableBaseHolder", "BaseAliasHolder")) {
            List<JsonObject> items = generateReseeded(holder).stream().map(OpenAPIModelGeneratorV2Test::item).toList();

            Assertions.assertThat(items).extracting(item -> item.get("kind").getAsString())
                    .containsOnly("middle", "grand", "other").contains("middle", "grand", "other");
            Assertions.assertThat(items).filteredOn(item -> "middle".equals(item.get("kind").getAsString()))
                    .isNotEmpty().allSatisfy(item -> Assertions.assertThat(item.keySet()).containsExactlyInAnyOrder("id", "kind", "middleProp"));
            Assertions.assertThat(items).filteredOn(item -> "grand".equals(item.get("kind").getAsString()))
                    .isNotEmpty().allSatisfy(item -> Assertions.assertThat(item.keySet()).containsExactlyInAnyOrder("id", "kind", "middleProp", "grandProp"));
        }
    }

    @ParameterizedTest
    @CsvSource({"PropertyHolder", "WrapperHolder", "GrandChildAliasHolder", "ArrayHolder", "MapHolder"})
    void shouldGenerateTheReferencedSubtypeInsteadOfItsSiblings(String holder) throws Exception {
        List<String> payloads = generateReseeded(holder);

        Assertions.assertThat(payloads).hasSize(1);
        JsonElement item = JsonParser.parseString(payloads.getFirst()).getAsJsonObject().get("item");
        List<JsonElement> subtypes = switch (holder) {
            case "ArrayHolder" -> item.getAsJsonArray().asList();
            case "MapHolder" -> List.of(item.getAsJsonObject().get("key"));
            default -> List.of(item);
        };
        Assertions.assertThat(subtypes).isNotEmpty().allSatisfy(subtype -> {
            Assertions.assertThat(subtype.getAsJsonObject().keySet()).containsExactlyInAnyOrder("id", "kind", "middleProp", "grandProp");
            Assertions.assertThat(subtype.getAsJsonObject().get("kind").getAsString()).isEqualTo("grand");
        });
    }

    @Test
    void shouldExpandASeparateComposedHierarchyInsideAMappedSubtype() throws IOException {
        OpenAPIModelGeneratorV2 generator = generatorFor("test-discriminator-mapping-hierarchy.yaml");
        Schema<?> subtype = globalContext.getSchemaFromReference("ImplicitSub");
        subtype.getAllOf().getLast().addProperty("detail", new Schema<>().$ref("#/components/schemas/ComposedBase"));

        List<JsonObject> details = generator.generate("ImplicitHolder").stream()
                .map(payload -> item(payload).getAsJsonObject("detail")).toList();

        Assertions.assertThat(details).extracting(detail -> detail.get("kind").getAsString()).containsExactlyInAnyOrder("one", "two");
        Assertions.assertThat(details).filteredOn(detail -> detail.has("oneProp")).hasSize(1);
        Assertions.assertThat(details).filteredOn(detail -> detail.has("twoProp")).hasSize(1);
    }

    @Test
    void shouldExpandAMappingDeclaredInsideTheAllOfOfTheReferencedSchema() throws Exception {
        List<JsonObject> items = generateReseeded("ComposedBaseHolder").stream().map(OpenAPIModelGeneratorV2Test::item).toList();

        Assertions.assertThat(items).extracting(item -> item.get("kind").getAsString()).containsExactly("one", "two");
        Assertions.assertThat(items.getFirst().keySet()).containsExactlyInAnyOrder("id", "kind", "oneProp");
        Assertions.assertThat(items.getLast().keySet()).containsExactlyInAnyOrder("id", "kind", "twoProp");
        List<String> subtype = generateReseeded("ComposedOneHolder");
        Assertions.assertThat(subtype).hasSize(1);
        Assertions.assertThat(item(subtype.getFirst()).keySet()).containsExactlyInAnyOrder("id", "kind", "oneProp");
    }

    @Test
    void shouldExpandAComposedBaseOnlyToItselfAndItsDescendants() throws Exception {
        List<JsonObject> items = generateReseeded("RepeatedMappingHolder").stream().map(OpenAPIModelGeneratorV2Test::item).toList();

        Assertions.assertThat(items).extracting(item -> item.get("kind").getAsString()).containsExactlyInAnyOrder("repeated", "leaf");
        Assertions.assertThat(items).filteredOn(item -> item.has("leafProp")).singleElement()
                .satisfies(item -> Assertions.assertThat(item.keySet()).containsExactlyInAnyOrder("id", "kind", "middleProp", "leafProp"));
    }

    @Test
    void shouldTreatUnmappedAliasesAsTheSchemaTheyReference() throws Exception {
        Assertions.assertThat(generateReseeded("BaseAlias")).map(payload -> JsonParser.parseString(payload).getAsJsonObject().get("kind").getAsString())
                .containsOnly("middle", "grand", "other").contains("middle", "grand", "other");
        List<String> payloads = generateReseeded("PlainSubtypeHolder");
        Assertions.assertThat(payloads).hasSize(1);
        Assertions.assertThat(item(payloads.getFirst()).get("kind").getAsString()).isEqualTo("plain");
    }

    @Test
    void shouldUseTheSchemaNameForSubtypesMissingFromTheMapping() throws Exception {
        List<String> payloads = generateReseeded("UnmappedHolder");

        Assertions.assertThat(payloads).hasSize(1);
        Assertions.assertThat(item(payloads.getFirst()).keySet()).containsExactlyInAnyOrder("id", "kind", "unmappedProp");
        Assertions.assertThat(item(payloads.getFirst()).get("kind").getAsString()).isEqualToIgnoringCase("unmapped");
    }

    @Test
    void shouldExpandAMappingWhoseDiscriminatorPropertyIsNotDeclared() throws Exception {
        JsonObject item = item(generateReseeded("ImplicitHolder").getFirst());

        Assertions.assertThat(item.keySet()).containsExactlyInAnyOrder("id", "kind", "subProp");
        Assertions.assertThat(item.get("kind").getAsString()).isEqualTo("sub");
    }

    @Test
    void shouldGenerateTheBaseWhenNoMappedSchemaExists() throws Exception {
        Assertions.assertThat(item(generateReseeded("DanglingHolder").getFirst()).keySet()).contains("id", "kind");
        Assertions.assertThat(globalContext.getSchemaMap()).doesNotContainKey("DoesNotExist");
    }

    @Test
    void shouldKeepCacheKeysShortWhenAMappingListsManySchemas() throws Exception {
        List<String> expected = generateReseeded("BaseHolder");
        OpenAPIModelGeneratorV2 generator = generatorFor("test-discriminator-mapping-hierarchy.yaml");
        Map<String, String> mapping = globalContext.getSchemaFromReference("Base").getDiscriminator().getMapping();
        IntStream.range(0, 2_000).forEach(index -> mapping.put("missing" + index, "#/components/schemas/Missing" + index));

        List<String> payloads = generator.generate("BaseHolder");

        Assertions.assertThat(payloads).extracting(payload -> item(payload).keySet())
                .containsExactlyInAnyOrderElementsOf(expected.stream().map(payload -> item(payload).keySet()).toList());
        Map<String, ?> examplesCache = (Map<String, ?>) ReflectionTestUtils.getField(generator, "examplesCache");
        Assertions.assertThat(examplesCache.keySet()).isNotEmpty().allSatisfy(key -> Assertions.assertThat(key).hasSizeLessThan(200));
    }

    @Test
    void shouldRecordTheMappingValuesAsTheDiscriminatorEnum() throws Exception {
        OpenAPIModelGeneratorV2 generator = generatorFor("test-discriminator-mapping-hierarchy.yaml");

        generator.generate("BaseHolder");

        Assertions.assertThat((List<Object>) generator.getRequestDataTypes().get("item#kind").getEnum()).containsExactly("middle", "grand", "other");
        Assertions.assertThat(((Schema<?>) globalContext.getSchemaFromReference("Base").getProperties().get("kind")).getEnum()).isNull();
    }

    private List<String> generateReseeded(String schemaName) throws IOException {
        if (!globalContext.getSchemaMap().containsKey("GrandChild")) {
            generatorFor("test-discriminator-mapping-hierarchy.yaml");
        }
        CatsRandom.initRandom(0);
        return new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2).generate(schemaName);
    }

    private static String definitions(Map<String, Schema> schemas) {
        return Json.pretty(schemas).replaceAll(",?\\s*\"%s\" : \"[^\"]*\"".formatted(CatsModelUtils.X_CATS_FIELD_NAME), "");
    }

    private static JsonObject item(String payload) {
        return JsonParser.parseString(payload).getAsJsonObject().getAsJsonObject("item");
    }

    private OpenAPIModelGeneratorV2 generatorFor(String testResource) throws IOException {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        OpenAPI openAPI = new OpenAPIParser()
                .readContents(Files.readString(Paths.get("src/test/resources", testResource)), null, options)
                .getOpenAPI();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));
        return new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
    }

    @ParameterizedTest
    @CsvSource({"oneOf,true", "oneOf,false", "anyOf,true", "anyOf,false"})
    void shouldKeepRequiredSiblingsWhenComposingObjectAlternatives(String keyword, boolean commonFirst) {
        Schema<?> common = requiredObject("accountId");
        Schema<?> choice = new Schema<>();
        List<Schema> alternatives = List.of(requiredObject("card"), requiredObject("bank"));
        if ("oneOf".equals(keyword)) {
            choice.setOneOf(alternatives);
        } else {
            choice.setAnyOf(alternatives);
        }
        Schema<?> base = new Schema<>().$ref("#/components/schemas/Account");
        globalContext.putSchemaReference("Account", common);
        globalContext.putSchemaReference("Payment", new Schema<>().type("object")
                .allOf(commonFirst ? List.of(base, choice) : List.of(choice, base)));

        assertPaymentVariants();
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void shouldCombineReferencedVariantsAtTheSameObjectLevelAsTheirSiblings(boolean commonFirst) {
        globalContext.putSchemaReference("Card", requiredObject("card"));
        globalContext.putSchemaReference("Bank", requiredObject("bank"));
        Schema<?> common = requiredObject("accountId");
        Schema<?> choice = new Schema<>().oneOf(List.of(new Schema<>().$ref("#/components/schemas/Card"),
                new Schema<>().$ref("#/components/schemas/Bank")));
        Schema<?> payment = new Schema<>().type("object")
                .allOf(commonFirst ? List.of(common, choice) : List.of(choice, common));
        globalContext.putSchemaReference("Payment", payment);
        assertPaymentVariants();
        globalContext.putSchemaReference("Checkout", new Schema<>().type("object").addProperty("payment", payment));
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 3, true, 2);

        Assertions.assertThat(generator.generate("Checkout")).isNotEmpty().allSatisfy(json ->
                Assertions.assertThat(JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("payment").keySet())
                        .contains("accountId").containsAnyOf("card", "bank"));
    }

    @Test
    void shouldCombineNestedRequiredPropertiesFromSeparateAllOfBranches() {
        Schema<?> left = new Schema<>().type("object").required(List.of("payment"))
                .addProperty("payment", requiredObject("accountId"));
        Schema<?> right = new Schema<>().type("object").required(List.of("payment"))
                .addProperty("payment", requiredObject("card"));
        globalContext.putSchemaReference("Invoice", new Schema<>().type("object").allOf(List.of(left, right)));
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 3, true, 2);

        JsonObject invoice = JsonParser.parseString(generator.generate("Invoice").getFirst()).getAsJsonObject();

        Assertions.assertThat(invoice.getAsJsonObject("payment").keySet()).contains("accountId", "card");
    }

    private static Schema<?> requiredObject(String field) {
        return new Schema<>().type("object").addProperty(field, new Schema<>().type("string")).required(List.of(field));
    }

    private void assertPaymentVariants() {
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 3, true, 2);

        Assertions.assertThat(generator.generate("Payment")).isNotEmpty().allSatisfy(json -> {
            Set<String> keys = JsonParser.parseString(json).getAsJsonObject().keySet();
            Assertions.assertThat(keys).contains("accountId").containsAnyOf("card", "bank");
        });
    }

    @ParameterizedTest
    @CsvSource({"270000,true", "16,false"})
    void shouldPreservePropertiesRequiredByAnotherAllOfBranch(int size, boolean compact) {
        registerComposedLeaves(size);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        JsonObject payload = JsonParser.parseString(generator.generate("Root").getFirst()).getAsJsonObject();

        Assertions.assertThat(payload.getAsJsonObject("first").keySet()).contains("id", "big");
        Assertions.assertThat(payload.getAsJsonObject("second").keySet()).contains("id");
        JsonObject second = payload.getAsJsonObject("second");
        Assertions.assertThat(second.has("big")).isEqualTo(!compact);
        Assertions.assertThat(second.getAsJsonObject("child").has("id")).isEqualTo(!compact);
    }

    private void registerComposedLeaves(int size) {
        Schema<?> child = new Schema<>().type("object").addProperty("id", new Schema<>().type("string"))
                .addProperty("name", new Schema<>().type("string")).required(List.of("name"));
        Schema<?> base = new Schema<>().type("object").required(List.of("child"))
                .addProperty("child", child).addProperty("id", new Schema<>().type("string"))
                .addProperty("big", new Schema<>().type("string").example("a".repeat(size)));
        Schema<?> leaf = new Schema<>().type("object").allOf(List.of(new Schema<>().$ref("#/components/schemas/Base"),
                new Schema<>().type("object").required(List.of("id"))));
        Schema<?> root = new Schema<>().type("object").required(List.of("first", "second"))
                .addProperty("first", new Schema<>().$ref("#/components/schemas/Leaf"))
                .addProperty("second", new Schema<>().$ref("#/components/schemas/Leaf"));
        globalContext.putSchemaReference("Base", base);
        globalContext.putSchemaReference("Leaf", leaf);
        globalContext.putSchemaReference("Root", root);
    }

    @ParameterizedTest
    @CsvSource({"30,30", "60,60"})
    void shouldExpandEachSchemaOnceWhenTheCompleteSampleIsTooLarge(int rootProperties, int midProperties) {
        registerWideNestedSchemas(rootProperties, midProperties);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        List<String> payloads = generator.generate("WideRoot");

        Assertions.assertThat(payloads).hasSize(1);
        String payload = payloads.getFirst();
        Assertions.assertThat(payload.length()).isLessThan(512 * 1024);
        Assertions.assertThat(payload).contains("\"leafValue0\"", "\"leafValue29\"", "\"midLeaf0\"", "\"midLeaf" + (midProperties - 1) + "\"");
        JsonObject root = JsonParser.parseString(payload).getAsJsonObject();
        Assertions.assertThat(root.keySet()).hasSize(rootProperties);
        JsonObject firstMid = root.getAsJsonArray("rootMids0").get(0).getAsJsonObject();
        Assertions.assertThat(firstMid.getAsJsonObject("midLeaf0").keySet()).hasSize(31);
        Assertions.assertThat(firstMid.getAsJsonObject("midLeaf1").keySet()).containsExactly("leafId");
        Assertions.assertThat(root.getAsJsonArray("rootMids1")).allSatisfy(mid -> Assertions.assertThat(mid.getAsJsonObject().keySet()).isEmpty());
        Assertions.assertThat(generator.getRequestDataTypes()).hasSizeLessThan(5_000);
        Assertions.assertThat(globalContext.getRecordedErrors()).anySatisfy(error ->
                Assertions.assertThat(error.message()).contains("Generated sample for WideRoot was too large to serialize"));
    }

    @Test
    void shouldExpandEachUnionVariantOnceWhenTheCompleteSampleIsTooLarge() {
        globalContext.getRecordedErrors().clear();
        registerWideNestedSchemas(1, 1);
        globalContext.putSchemaReference("WideMid", objectWithNullableReferences("midLeaf", "WideLeaf"));
        globalContext.putSchemaReference("WideRoot", objectWithNullableReferences("rootMid", "WideMid"));
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2).withMaxExamples(1);

        JsonObject root = JsonParser.parseString(generator.generate("WideRoot").getFirst()).getAsJsonObject();

        Assertions.assertThat(root.keySet()).hasSize(60);
        JsonObject firstMid = root.getAsJsonObject("rootMid0");
        Assertions.assertThat(firstMid.getAsJsonObject("midLeaf0").keySet()).hasSize(31);
        Assertions.assertThat(firstMid.getAsJsonObject("midLeaf1").keySet()).containsExactly("leafId");
        Assertions.assertThat(root.getAsJsonObject("rootMid1").keySet()).isEmpty();
        Assertions.assertThat(globalContext.getRecordedErrors()).noneSatisfy(error ->
                Assertions.assertThat(error.message()).contains("exceeded the serialization limit"));
    }

    private static Schema<?> objectWithNullableReferences(String propertyPrefix, String schemaName) {
        Schema<?> object = new ObjectSchema();
        IntStream.range(0, 60).forEach(index -> {
            Schema<?> nullableReference = new Schema<>();
            nullableReference.setAnyOf(List.of(new Schema<>().$ref("#/components/schemas/" + schemaName), new ObjectSchema().nullable(true)));
            object.addProperty(propertyPrefix + index, nullableReference);
        });
        return object;
    }

    @Test
    void shouldKeepRepeatedSchemasWithMinPropertiesFullyExpandedInCompactSamples() {
        registerWideNestedSchemas(30, 30);
        globalContext.getSchemaFromReference("WideLeaf").setMinProperties(2);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        JsonObject root = JsonParser.parseString(generator.generate("WideRoot").getFirst()).getAsJsonObject();

        JsonObject firstMid = root.getAsJsonArray("rootMids0").get(0).getAsJsonObject();
        Assertions.assertThat(firstMid.getAsJsonObject("midLeaf1").keySet()).hasSize(31);
        Assertions.assertThat(root.getAsJsonArray("rootMids1")).allSatisfy(mid -> Assertions.assertThat(mid.getAsJsonObject().keySet()).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldEndRequiredRecursionWithAnEmptyObject(boolean wrapped) {
        Schema<?> node = new Schema<>().$ref("#/components/schemas/Node");
        globalContext.putSchemaReference("Node", new Schema<>().type("object").required(List.of("child")).addProperty("id", new Schema<>().type("string"))
                .addProperty("child", wrapped ? new Schema<>().allOf(List.of(node, new Schema<>().description("The next node"))) : node));
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        JsonObject current = JsonParser.parseString(generator.generate("Node").getFirst()).getAsJsonObject();
        while (current.has("id")) {
            Assertions.assertThat(current.has("child")).isTrue();
            current = current.getAsJsonObject("child");
        }

        Assertions.assertThat(current.keySet()).isEmpty();
    }

    @Test
    void shouldKeepTheCompleteSampleWhenItFitsTheSerializationLimit() throws Exception {
        globalContext.getRecordedErrors().clear();
        registerWideNestedSchemas(2, 2);
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat,
                new ProcessingArguments.ExamplesFlags(false, false, false, false), 2, false, 2);

        JsonObject root = JsonParser.parseString(generator.generate("WideRoot").getFirst()).getAsJsonObject();

        Assertions.assertThat(root.getAsJsonArray("rootMids1")).hasSize(2)
                .allSatisfy(mid -> Assertions.assertThat(mid.getAsJsonObject().getAsJsonObject("midLeaf1").keySet()).hasSize(31));
        Assertions.assertThat(setupPayloadGenerator().generate("Pet")).hasSize(2);
        Assertions.assertThat(globalContext.getRecordedErrors()).noneSatisfy(error ->
                Assertions.assertThat(error.message()).contains("too large to serialize"));
    }

    @Test
    void shouldKeepAllPropertiesWhenAnyOfOptionsOnlyListRequiredOnes() throws IOException {
        registerProfile(new Schema<>().anyOf(requiredOnlyOptions()));

        List<OpenAPIModelGeneratorV2.GeneratedPayload> payloads = setupPayloadGenerator().generateWithMetadata("Profile");

        Assertions.assertThat(payloads).singleElement().satisfies(payload -> {
            Assertions.assertThat(keysOf(payload)).containsExactlyInAnyOrder("name", "description", "files");
            Assertions.assertThat(payload.requiredFields()).containsExactlyInAnyOrder("name", "description");
        });
    }

    @Test
    void shouldSatisfyExactlyOneOptionWhenOneOfOptionsOnlyListRequiredOnes() throws IOException {
        registerProfile(new Schema<>().oneOf(requiredOnlyOptions()));

        List<OpenAPIModelGeneratorV2.GeneratedPayload> payloads = setupPayloadGenerator().generateWithMetadata("Profile");

        Assertions.assertThat(payloads).extracting(this::keysOf)
                .containsExactlyInAnyOrder(Set.of("name", "description"), Set.of("name", "files"));
        Assertions.assertThat(payloads).allSatisfy(payload ->
                Assertions.assertThat(payload.requiredFields()).containsExactlyInAnyOrderElementsOf(keysOf(payload)));
    }

    @Test
    void shouldKeepParentRequiredPropertiesListedByAnotherOption() throws IOException {
        registerProfile(new Schema<>().oneOf(List.of(new Schema<>().required(List.of("name", "description")),
                new Schema<>().required(List.of("files")))));

        Assertions.assertThat(setupPayloadGenerator().generateWithMetadata("Profile")).extracting(this::keysOf)
                .containsExactlyInAnyOrder(Set.of("name", "description"), Set.of("name", "files"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "anyOf|{\"name\":\"n\",\"files\":\"f\"}|name,files",
            "anyOf|{\"name\":\"n\",\"files\":\"f\",\"description\":\"d\"}|name,files,description",
            "oneOf|{\"name\":\"n\",\"files\":\"f\"}|name,files",
            "oneOf|{\"name\":\"n\"}|name",
            "anyOf||name"
    })
    void shouldCollectRequiredFieldsOfTheOptionAnExampleSatisfies(String kind, String example, String expected) throws IOException {
        registerProfile("oneOf".equals(kind) ? new Schema<>().oneOf(requiredOnlyOptions()) : new Schema<>().anyOf(requiredOnlyOptions()));

        Assertions.assertThat(setupPayloadGenerator().getRequiredFields("Profile", example))
                .containsExactlyInAnyOrder(expected.split(","));
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void shouldPreferOptionsWhoseRequiredPropertiesAreDeclared(boolean oneOf) throws IOException {
        List<Schema> options = List.of(new Schema<>().required(List.of("undeclared")), new Schema<>().required(List.of("files")));
        registerProfile(oneOf ? new Schema<>().oneOf(options) : new Schema<>().anyOf(options));

        Assertions.assertThat(setupPayloadGenerator().generateWithMetadata("Profile")).singleElement()
                .satisfies(payload -> Assertions.assertThat(payload.requiredFields()).containsExactlyInAnyOrder("name", "files"));
    }

    @Test
    void shouldKeepPropertiesWhenNoOptionCanBeSatisfied() throws IOException {
        registerProfile(new Schema<>().anyOf(List.of(new Schema<>().required(List.of("undeclared")))));

        Assertions.assertThat(setupPayloadGenerator().generateWithMetadata("Profile")).singleElement()
                .satisfies(payload -> Assertions.assertThat(keysOf(payload)).containsExactlyInAnyOrder("name", "description", "files"));
    }

    @Test
    void shouldKeepTheDiscriminatorWhenOptionsOnlyListRequiredProperties() throws IOException {
        Schema<?> profile = new Schema<>().anyOf(requiredOnlyOptions()).discriminator(new Discriminator().propertyName("name"));
        registerProfile(profile);

        Assertions.assertThat(setupPayloadGenerator().generateWithMetadata("Profile")).isNotEmpty()
                .allSatisfy(payload -> Assertions.assertThat(keysOf(payload)).contains("name", "description", "files"));
    }

    @Test
    void shouldStillMergeOptionsThatDeclareProperties() throws IOException {
        registerProfile(new Schema<>().oneOf(List.of(
                new Schema<>().type("object").addProperty("extra", new Schema<>().type("string")).required(List.of("extra")),
                new Schema<>().required(List.of("files")))));

        Assertions.assertThat(setupPayloadGenerator().generateWithMetadata("Profile")).extracting(this::keysOf)
                .containsExactly(Set.of("name", "description", "files", "extra"));
    }

    @Test
    void shouldApplyRequiredOnlyOptionsToNestedObjects() throws IOException {
        registerProfile(new Schema<>().anyOf(requiredOnlyOptions()));
        globalContext.getSchemaMap().put("Account", new Schema<>().type("object").required(List.of("owner"))
                .addProperty("owner", new Schema<>().$ref("#/components/schemas/Profile")));

        List<OpenAPIModelGeneratorV2.GeneratedPayload> payloads = setupPayloadGenerator().generateWithMetadata("Account");

        Assertions.assertThat(payloads).singleElement().satisfies(payload -> {
            JsonObject owner = JsonParser.parseString(payload.payload()).getAsJsonObject().getAsJsonObject("owner");
            Assertions.assertThat(owner.keySet()).containsExactlyInAnyOrder("name", "description", "files");
            Assertions.assertThat(payload.requiredFields()).containsExactlyInAnyOrder("owner", "owner#name", "owner#description");
        });
    }

    @Test
    void shouldEmitJsonArrayWhenArraySchemaAlsoCarriesExtraneousProperties() throws IOException {
        Schema<?> categories = new Schema<>().type("array")
                .items(new Schema<>().type("integer").format("int64"))
                .addProperty("empty", new Schema<>().type("boolean"));
        globalContext.getSchemaMap().put("CategoriesDTO", categories);

        List<String> payloads = setupPayloadGenerator().generate("CategoriesDTO");

        Assertions.assertThat(payloads).isNotEmpty().allSatisfy(payload ->
                Assertions.assertThat(JsonParser.parseString(payload).isJsonArray()).isTrue());
    }

    @Test
    void shouldKeepSinglePropertyObjectsInsideAnyOfArrayItems() throws IOException {
        Schema<?> byValue = new Schema<>().type("object").required(List.of("value"))
                .addProperty("value", new Schema<>().type("string").example("smart tag"));
        Schema<?> byId = new Schema<>().type("object").required(List.of("id"))
                .addProperty("id", new Schema<>().type("integer").example(55));
        Schema<?> smartTags = new Schema<>().type("array")
                .items(new Schema<>().anyOf(List.of(byValue, byId)));
        globalContext.getSchemaMap().put("SmartTagsRequest", smartTags);

        List<String> payloads = setupPayloadGenerator().generate("SmartTagsRequest");

        Assertions.assertThat(payloads).isNotEmpty().allSatisfy(payload -> {
            JsonElement parsed = JsonParser.parseString(payload);
            Assertions.assertThat(parsed.isJsonArray()).isTrue();
            Assertions.assertThat(parsed.getAsJsonArray().asList()).allSatisfy(element ->
                    Assertions.assertThat(element.isJsonObject()).isTrue());
        });
    }

    private static List<Schema> requiredOnlyOptions() {
        return List.of(new Schema<>().title("Text").required(List.of("description")), new Schema<>().required(List.of("files")));
    }

    private void registerProfile(Schema<?> options) {
        options.type("object").required(List.of("name"))
                .addProperty("name", new Schema<>().type("string"))
                .addProperty("description", new Schema<>().type("string"))
                .addProperty("files", new Schema<>().type("string"));
        globalContext.getSchemaMap().put("Profile", options);
    }

    private Set<String> keysOf(OpenAPIModelGeneratorV2.GeneratedPayload payload) {
        return Set.copyOf(JsonParser.parseString(payload.payload()).getAsJsonObject().keySet());
    }

    @Test
    void shouldUnwrapScalarRefVariantWithExampleInAnyOfAndOneOf() {
        Schema<?> textData = new StringSchema().example("https://linqr.app");
        Schema<?> intId = new IntegerSchema().example(42);
        globalContext.putSchemaReference("TextDataRef", textData);
        globalContext.putSchemaReference("IntIdRef", intId);

        Schema<?> holder = new ObjectSchema()
                .addProperty("data", new Schema<>().anyOf(List.of(new Schema<>().$ref("#/components/schemas/TextDataRef"))))
                .addProperty("videoId", new Schema<>().oneOf(List.of(new Schema<>().$ref("#/components/schemas/IntIdRef"))));
        globalContext.putSchemaReference("ScalarVariantHolder", holder);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<String> generated = generator.generate("ScalarVariantHolder");

        Assertions.assertThat(generated).isNotEmpty();
        var root = JsonParser.parseString(generated.getFirst()).getAsJsonObject();
        Assertions.assertThat(root.get("data").isJsonPrimitive()).isTrue();
        Assertions.assertThat(root.get("data").getAsString()).isEqualTo("https://linqr.app");
        Assertions.assertThat(root.get("videoId").isJsonPrimitive()).isTrue();
        Assertions.assertThat(root.get("videoId").getAsInt()).isEqualTo(42);
    }

    @Test
    void shouldNotPruneScalarSyntheticWrapperWhenAllOfDeclaresAdditionalPropertiesFalse() {
        Schema<?> iconsEnum = new StringSchema()._enum(List.of("icon://appstore", "icon://github"));
        globalContext.putSchemaReference("IconsEnumRef", iconsEnum);

        Schema<?> iconSchema = new Schema<>()
                .allOf(List.of(new Schema<>().$ref("#/components/schemas/IconsEnumRef")))
                .additionalProperties(false);
        globalContext.putSchemaReference("IconRef", iconSchema);

        Schema<?> image = new ObjectSchema()
                .addProperty("uri", new Schema<>().anyOf(List.of(new Schema<>().$ref("#/components/schemas/IconRef"))));
        image.setRequired(List.of("uri"));
        globalContext.putSchemaReference("EmbeddedImageRef", image);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<String> generated = generator.generate("EmbeddedImageRef");

        Assertions.assertThat(generated).isNotEmpty();
        var root = JsonParser.parseString(generated.getFirst()).getAsJsonObject();
        Assertions.assertThat(root.get("uri").isJsonPrimitive()).isTrue();
        Assertions.assertThat(root.get("uri").getAsString()).isIn("icon://appstore", "icon://github");
    }

    @Test
    void shouldPreserveChildNestedObjectPropertiesWhenAllOfParentDeclaresEmptyObject() {
        Schema<?> parent = new ObjectSchema()
                .addProperty("method", new StringSchema())
                .addProperty("params", new ObjectSchema().nullable(true))
                .addProperty("session", new ObjectSchema().addProperty("id", new StringSchema()));
        parent.setRequired(List.of("method", "params"));
        globalContext.putSchemaReference("BaseInvocation", parent);

        Schema<?> intent = new ObjectSchema().addProperty("class", new StringSchema()._enum(List.of("AddMediaIntent")));
        intent.setRequired(List.of("class"));
        Schema<?> refinedParams = new ObjectSchema().addProperty("intent", intent);
        refinedParams.setRequired(List.of("intent"));

        Schema<?> child = new ObjectSchema()
                .allOf(List.of(new Schema<>().$ref("#/components/schemas/BaseInvocation")))
                .addProperty("method", new StringSchema()._enum(List.of("AddMediaIntentHandling.handle")))
                .addProperty("params", refinedParams);
        globalContext.putSchemaReference("AddMediaInvocation", child);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<String> generated = generator.generate("AddMediaInvocation");

        Assertions.assertThat(generated).isNotEmpty();
        var root = JsonParser.parseString(generated.getFirst()).getAsJsonObject();
        Assertions.assertThat(root.getAsJsonObject("params").has("intent")).isTrue();
        Assertions.assertThat(root.getAsJsonObject("params").getAsJsonObject("intent").get("class").getAsString())
                .isEqualTo("AddMediaIntent");
        Assertions.assertThat(root.has("session")).isTrue();
    }

    @Test
    void shouldCollectRequiredFieldsForNestedPolymorphicObjectVariantOverScalarAlternative() {
        globalContext.putSchemaReference("AddressIdRef", new StringSchema().pattern("^adr_[a-zA-Z0-9]+$"));

        Schema<?> usAddress = new ObjectSchema()
                .addProperty("address_line1", new StringSchema())
                .addProperty("name", new StringSchema())
                .addProperty("company", new StringSchema());
        usAddress.setRequired(List.of("address_line1"));
        usAddress.setAnyOf(List.of(
                new Schema<>().required(List.of("name")),
                new Schema<>().required(List.of("company"))));
        globalContext.putSchemaReference("UsAddressRef", usAddress);

        Schema<?> inlineAddress = new Schema<>().oneOf(List.of(new Schema<>().$ref("#/components/schemas/UsAddressRef")));
        globalContext.putSchemaReference("InlineAddressRef", inlineAddress);

        Schema<?> letter = new ObjectSchema()
                .addProperty("to", new Schema<>().oneOf(List.of(
                        new Schema<>().$ref("#/components/schemas/AddressIdRef"),
                        new Schema<>().$ref("#/components/schemas/InlineAddressRef"))));
        letter.setRequired(List.of("to"));
        globalContext.putSchemaReference("LetterRequestRef", letter);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        String exampleJson = """
                {"to":{"name":"Harry","address_line1":"210 King St"}}
                """;
        List<String> required = generator.getRequiredFields("LetterRequestRef", exampleJson);

        Assertions.assertThat(required).contains("to", "to#address_line1", "to#name");
    }

    @Test
    void shouldRetainSiblingRequiredFieldsDeclaredAlongsideRef() {
        Schema<?> baseAck = new ObjectSchema()
                .addProperty("disclosureID", new StringSchema())
                .addProperty("signedAt", new StringSchema())
                .addProperty("note", new StringSchema());
        globalContext.putSchemaReference("BaseAckRef", baseAck);

        Schema<?> createAck = new Schema<>().$ref("#/components/schemas/BaseAckRef");
        createAck.setRequired(List.of("disclosureID", "signedAt"));
        globalContext.putSchemaReference("CreateAckInputRef", createAck);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<OpenAPIModelGeneratorV2.GeneratedPayload> generated = generator.generateWithMetadata("CreateAckInputRef");

        Assertions.assertThat(generated).isNotEmpty();
        Assertions.assertThat(generated.getFirst().requiredFields()).contains("disclosureID", "signedAt");
        Assertions.assertThat(generator.getRequiredFields("CreateAckInputRef", generated.getFirst().payload()))
                .contains("disclosureID", "signedAt");
    }

    @Test
    void shouldGenerateOpenAdditionalPropertiesTrueObjectsAndImplicitPropertyObjectsWithFormat() {
        Schema<?> openLogic = new Schema<>().type("object").additionalProperties(true);
        Schema<?> quota = new ObjectSchema()
                .addProperty("Name", new StringSchema())
                .addProperty("Logic", openLogic);
        quota.setRequired(List.of("Name", "Logic"));
        globalContext.putSchemaReference("QuotaRef", quota);

        Schema<?> implicitContact = new Schema<>().format("object")
                .addProperty("id", new IntegerSchema())
                .addProperty("type", new StringSchema()._enum(List.of("organization", "person")));
        implicitContact.setRequired(List.of("id", "type"));
        Schema<?> mergeParams = new ObjectSchema()
                .addProperty("contacts", new ArraySchema().items(implicitContact));
        mergeParams.setRequired(List.of("contacts"));
        globalContext.putSchemaReference("MergeContactsRef", mergeParams);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        JsonObject quotaJson = JsonParser.parseString(generator.generate("QuotaRef").getFirst()).getAsJsonObject();
        Assertions.assertThat(quotaJson.has("Logic")).isTrue();
        Assertions.assertThat(quotaJson.get("Logic").isJsonObject()).isTrue();

        JsonObject mergeJson = JsonParser.parseString(generator.generate("MergeContactsRef").getFirst()).getAsJsonObject();
        Assertions.assertThat(mergeJson.getAsJsonArray("contacts")).isNotEmpty();
        JsonObject firstContact = mergeJson.getAsJsonArray("contacts").get(0).getAsJsonObject();
        Assertions.assertThat(firstContact.has("id")).isTrue();
        Assertions.assertThat(firstContact.get("type").getAsString()).isIn("organization", "person");
    }

    @Test
    void shouldHonorConstNumericBoundsPropertyPatternAndUntypedScalarAllOf() {
        Schema<?> constSchema = new Schema<>();
        constSchema.setConst("end_user");

        Schema<?> pageSchema = new IntegerSchema().minimum(BigDecimal.ONE);
        pageSchema.setDefault(1);
        Schema<?> perPageSchema = new IntegerSchema().minimum(BigDecimal.TEN).maximum(BigDecimal.valueOf(100));
        perPageSchema.setDefault(20);

        Schema<?> flowArnSchema = new StringSchema().pattern("^arn:.+:mediaconnect.+:flow:.+$");

        Schema<?> bankIdBase = new StringSchema().pattern("^bank_[a-zA-Z0-9]+$");
        globalContext.putSchemaReference("BankIdBaseRef", bankIdBase);
        Schema<?> bankIdAllOf = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/BankIdBaseRef"),
                new StringSchema().description("Bank identifier")));

        Schema<?> emailDefaultEmpty = new StringSchema().format("email");
        emailDefaultEmpty.setDefault("");

        Schema<?> root = new ObjectSchema()
                .addProperty("user_type", constSchema)
                .addProperty("page", pageSchema)
                .addProperty("per_page", perPageSchema)
                .addProperty("FlowArn", flowArnSchema)
                .addProperty("bank_id", bankIdAllOf)
                .addProperty("email_address", emailDefaultEmpty);
        globalContext.putSchemaReference("CategoryEChecksRef", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        JsonObject json = JsonParser.parseString(generator.generate("CategoryEChecksRef").getFirst()).getAsJsonObject();

        Assertions.assertThat(json.get("user_type").getAsString()).isEqualTo("end_user");
        Assertions.assertThat(json.get("page").getAsInt()).isEqualTo(1);
        Assertions.assertThat(json.get("per_page").getAsInt()).isEqualTo(20);
        Assertions.assertThat(json.get("FlowArn").getAsString()).matches("^arn:.+:mediaconnect.+:flow:.+$");
        Assertions.assertThat(json.get("bank_id").getAsString()).matches("^bank_[a-zA-Z0-9]+$");
        Assertions.assertThat(json.get("email_address").getAsString()).contains("@");
    }

    @Test
    void shouldPreserveEarlierAllOfBranchEnumWhenLaterBranchRedeclaresUnconstrainedProperty() {
        Schema<?> baseSub = new ObjectSchema()
                .addProperty("name", new StringSchema())
                .addProperty("periodicity", new StringSchema())
                .addProperty("price", new NumberSchema());
        globalContext.putSchemaReference("BaseSubRef", baseSub);

        Schema<?> constraints = new ObjectSchema()
                .addProperty("app_id", new IntegerSchema())
                .addProperty("name", new StringSchema()._enum(List.of("Free Tier", "Premium")))
                .addProperty("periodicity", new StringSchema()._enum(List.of("month", "year")));
        Schema<?> createSub = new Schema<>().allOf(List.of(
                constraints,
                new Schema<>().$ref("#/components/schemas/BaseSubRef")));
        globalContext.putSchemaReference("CreateSubRef", createSub);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        JsonObject json = JsonParser.parseString(generator.generate("CreateSubRef").getFirst()).getAsJsonObject();

        Assertions.assertThat(json.get("name").getAsString()).isIn("Free Tier", "Premium");
        Assertions.assertThat(json.get("periodicity").getAsString()).isIn("month", "year");
    }

    @Test
    void shouldUnwrapScalarAnyOfArrayItemsEvenWhenSiblingBranchDeclaresSamePropertyName() {
        Schema<?> queryField = new ObjectSchema()
                .addProperty("key", new StringSchema())
                .addProperty("queries", new ArraySchema().items(new StringSchema()))
                .required(List.of("key", "queries"));
        Schema<?> itemChoice = new Schema<>().anyOf(List.of(
                new StringSchema(),
                new Schema<>().$ref("#/components/schemas/QueryFieldRef")));
        Schema<?> searchQuery = new ObjectSchema()
                .addProperty("queries", new ArraySchema().items(itemChoice));
        globalContext.putSchemaReference("QueryFieldRef", queryField);
        globalContext.putSchemaReference("SearchQueryRef", searchQuery);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<String> payloads = generator.generate("SearchQueryRef");

        Assertions.assertThat(payloads).isNotEmpty();
        JsonObject first = JsonParser.parseString(payloads.getFirst()).getAsJsonObject();
        Assertions.assertThat(first.getAsJsonArray("queries"))
                .isNotEmpty()
                .allSatisfy(elem -> Assertions.assertThat(elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString()).isTrue());
    }

    @Test
    void shouldNotEmitNullForNonNullableStringWithAllNullEnumFallback() {
        Schema<?> brokenUuidEnum = new StringSchema().format("uuid");
        brokenUuidEnum.setEnum(Arrays.asList(null, null));
        Schema<?> payout = new ObjectSchema().addProperty("payout_fee_party", brokenUuidEnum);
        globalContext.putSchemaReference("PayoutReqRef", payout);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        JsonObject json = JsonParser.parseString(generator.generate("PayoutReqRef").getFirst()).getAsJsonObject();

        Assertions.assertThat(json.get("payout_fee_party").isJsonPrimitive()).isTrue();
        Assertions.assertThat(json.get("payout_fee_party").getAsJsonPrimitive().isString()).isTrue();
    }

    @Test
    void shouldHandleMapSchemasInsideAllOfHybridObjectMapsOpenMapRefsUntypedConstsUndeclaredRequiredMaxPropertiesAndUnsatisfiableClosedUnions() {
        // 1. allOf wrapping a $ref MapSchema with minProperties: 1 (honeycode/dynamodb pattern)
        Schema<?> cellInput = new ObjectSchema().addProperty("fact", new StringSchema());
        globalContext.putSchemaReference("CellInputRef", cellInput);
        Schema<?> rowDataInput = new MapSchema().minProperties(1)
                .additionalProperties(new Schema<>().$ref("#/components/schemas/CellInputRef"));
        globalContext.putSchemaReference("RowDataInputRef", rowDataInput);
        Schema<?> createRow = new ObjectSchema()
                .addProperty("cellsToCreate", new Schema<>().allOf(List.of(
                        new Schema<>().$ref("#/components/schemas/RowDataInputRef"),
                        new Schema<>().description("row cells"))));
        createRow.setRequired(List.of("cellsToCreate"));
        globalContext.putSchemaReference("CreateRowRef", createRow);

        // 2. Hybrid object with BOTH declared properties AND additionalProperties: Schema (datafactory pattern)
        Schema<?> datasetProps = new ObjectSchema()
                .addProperty("type", new StringSchema())
                .addProperty("linkedServiceName", new StringSchema())
                .additionalProperties(new ObjectSchema());
        datasetProps.setRequired(List.of("type", "linkedServiceName"));
        Schema<?> datasetRes = new ObjectSchema().addProperty("properties", datasetProps);
        datasetRes.setRequired(List.of("properties"));
        globalContext.putSchemaReference("DatasetResRef", datasetRes);

        // 3. Array of $ref MapSchema with additionalProperties: true (qualtrics SurveyElement pattern)
        Schema<?> openMapElement = new MapSchema().additionalProperties(true);
        globalContext.putSchemaReference("SurveyElementRef", openMapElement);
        Schema<?> surveyQsf = new ObjectSchema()
                .addProperty("SurveyElements", new ArraySchema().items(new Schema<>().$ref("#/components/schemas/SurveyElementRef")));
        surveyQsf.setRequired(List.of("SurveyElements"));
        globalContext.putSchemaReference("SurveyQsfRef", surveyQsf);

        // 4. Untyped const branches inside oneOf (vercel pattern)
        Schema<?> createConst = new Schema<>();
        createConst.setConst("create");
        Schema<?> updateConst = new Schema<>();
        updateConst.setConst("update");
        Schema<?> patchItem = new ObjectSchema()
                .addProperty("operation", new Schema<>().oneOf(List.of(createConst, updateConst)))
                .addProperty("key", new StringSchema());
        patchItem.setRequired(List.of("operation", "key"));
        globalContext.putSchemaReference("PatchItemRef", patchItem);

        // 5. Undeclared required property in allOf + non-standard scalar type with example (realcube + peoplehr patterns)
        Schema<?> basePolicy = new ObjectSchema().addProperty("name", new StringSchema())
                .addProperty("durationType", new Schema<>().type("byte").example("1"));
        globalContext.putSchemaReference("BasePolicyRef", basePolicy);
        Schema<?> createPolicy = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/BasePolicyRef"),
                new Schema<>().required(List.of("name", "currency", "durationType"))));
        globalContext.putSchemaReference("CreatePolicyRef", createPolicy);

        // 6. maxProperties enforcement (jira JsonNode pattern)
        ObjectSchema wideNode = new ObjectSchema();
        wideNode.setMaxProperties(3);
        IntStream.range(0, 8).forEach(i -> wideNode.addProperty("p" + i, new StringSchema()));
        wideNode.setRequired(List.of("p5", "p7"));
        globalContext.putSchemaReference("WideNodeRef", wideNode);

        // 7. Unsatisfiable closed union branch skipped when a satisfiable branch exists (linqr Gradient pattern)
        Schema<?> linearGrad = new ObjectSchema().addProperty("type", new StringSchema()).addProperty("angle", new IntegerSchema());
        Schema<?> unsatisfiableGradient = new Schema<>().additionalProperties(false).anyOf(List.of(linearGrad));
        globalContext.putSchemaReference("UnsatisfiableGradRef", unsatisfiableGradient);
        Schema<?> styleSchema = new ObjectSchema().addProperty("color", new Schema<>().anyOf(List.of(
                new StringSchema().format("color"),
                new Schema<>().$ref("#/components/schemas/UnsatisfiableGradRef"))));
        globalContext.putSchemaReference("StyleColorRef", styleSchema);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        JsonObject rowJson = JsonParser.parseString(generator.generate("CreateRowRef").getFirst()).getAsJsonObject();
        Assertions.assertThat(rowJson.getAsJsonObject("cellsToCreate").size()).isGreaterThanOrEqualTo(1);
        Assertions.assertThat(rowJson.getAsJsonObject("cellsToCreate").getAsJsonObject("key").has("fact")).isTrue();

        JsonObject dsJson = JsonParser.parseString(generator.generate("DatasetResRef").getFirst()).getAsJsonObject();
        Assertions.assertThat(dsJson.getAsJsonObject("properties").has("type")).isTrue();
        Assertions.assertThat(dsJson.getAsJsonObject("properties").has("linkedServiceName")).isTrue();

        JsonObject qsfJson = JsonParser.parseString(generator.generate("SurveyQsfRef").getFirst()).getAsJsonObject();
        Assertions.assertThat(qsfJson.has("SurveyElements")).isTrue();
        Assertions.assertThat(qsfJson.getAsJsonArray("SurveyElements")).isNotEmpty();

        JsonObject patchJson = JsonParser.parseString(generator.generate("PatchItemRef").getFirst()).getAsJsonObject();
        Assertions.assertThat(patchJson.get("operation").getAsString()).isIn("create", "update");

        OpenAPIModelGeneratorV2.GeneratedPayload policyPayload = generator.generateWithMetadata("CreatePolicyRef").getFirst();
        JsonObject policyJson = JsonParser.parseString(policyPayload.payload()).getAsJsonObject();
        Assertions.assertThat(policyJson.has("currency")).isTrue();
        Assertions.assertThat(policyJson.get("durationType").getAsString()).isEqualTo("1");
        Assertions.assertThat(policyPayload.requiredFields()).contains("currency");

        JsonObject wideJson = JsonParser.parseString(generator.generate("WideNodeRef").getFirst()).getAsJsonObject();
        Assertions.assertThat(wideJson.size()).isLessThanOrEqualTo(3);
        Assertions.assertThat(wideJson.has("p5")).isTrue();
        Assertions.assertThat(wideJson.has("p7")).isTrue();

        List<String> stylePayloads = generator.generate("StyleColorRef");
        Assertions.assertThat(stylePayloads).isNotEmpty().allSatisfy(p ->
                Assertions.assertThat(JsonParser.parseString(p).getAsJsonObject().get("color").isJsonPrimitive()).isTrue());

        // 8. String schema with stray properties stays a string (jobadder date-time pattern)
        Schema<?> stringWithStrayProps = new StringSchema().format("date-time")
                .addProperty("timeOfDay", new Schema<>().format("time"));
        Schema<?> placement = new ObjectSchema().addProperty("startDate", stringWithStrayProps);
        globalContext.putSchemaReference("PlacementDateRef", placement);
        JsonObject placementJson = JsonParser.parseString(generator.generate("PlacementDateRef").getFirst()).getAsJsonObject();
        Assertions.assertThat(placementJson.get("startDate").isJsonPrimitive()).isTrue();
        Assertions.assertThat(placementJson.get("startDate").getAsJsonPrimitive().isString()).isTrue();
    }

    @Test
    void shouldFilterEnumCandidatesByDeclaredNumericAndStringConstraints() {
        Schema<?> weight = new NumberSchema()
                .minimum(BigDecimal.ONE)
                .maximum(BigDecimal.ONE)
                ._enum(List.of(BigDecimal.valueOf(-1), BigDecimal.ONE));
        Schema<?> code = new StringSchema()
                .minLength(3)
                .pattern("^[A-Z]+$")
                ._enum(List.of("ab", "123", "USD"));
        Schema<?> contradictory = new StringSchema()
                .format("uuid")
                ._enum(List.of("user", "platform"));
        Schema<?> container = new ObjectSchema()
                .addProperty("weight", weight)
                .addProperty("code", code)
                .addProperty("party", contradictory);
        globalContext.putSchemaReference("FilteredEnumRef", container);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        for (int i = 0; i < 15; i++) {
            JsonObject json = JsonParser.parseString(generator.generate("FilteredEnumRef").getFirst()).getAsJsonObject();
            Assertions.assertThat(json.get("weight").getAsBigDecimal()).isEqualByComparingTo(BigDecimal.ONE);
            Assertions.assertThat(json.get("code").getAsString()).isEqualTo("USD");
            Assertions.assertThat(json.get("party").getAsString()).isIn("user", "platform");
        }
    }

    private void registerWideNestedSchemas(int rootProperties, int midProperties) {
        Schema<?> leaf = new ObjectSchema().addProperty("leafId", new StringSchema());
        IntStream.range(0, 30).forEach(index -> leaf.addProperty("leafValue" + index, new IntegerSchema()));
        leaf.setRequired(List.of("leafId"));
        Schema<?> mid = new ObjectSchema();
        IntStream.range(0, midProperties).forEach(index -> mid.addProperty("midLeaf" + index, new Schema<>().$ref("#/components/schemas/WideLeaf")));
        Schema<?> root = new ObjectSchema();
        IntStream.range(0, rootProperties).forEach(index -> root.addProperty("rootMids" + index,
                new ArraySchema().items(new Schema<>().$ref("#/components/schemas/WideMid"))));
        globalContext.putSchemaReference("WideLeaf", leaf);
        globalContext.putSchemaReference("WideMid", mid);
        globalContext.putSchemaReference("WideRoot", root);
    }

    @Test
    void shouldHonorMaxItemsZeroArrayEnumExclusiveBoundsAndUnsatisfiableUnionPatterns() {
        Schema<?> emptyArray = new ArraySchema().items(new StringSchema()).maxItems(0);
        Schema<?> cappedEnumArray = new ArraySchema()
                .items(new StringSchema()._enum(List.of("a", "b", "c", "d")))
                .maxItems(1);
        Schema<Object> arrayWithEnum = new Schema<>();
        arrayWithEnum.setType("array");
        arrayWithEnum.setItems(new StringSchema());
        arrayWithEnum.setEnum(List.of(List.of("abuse"), List.of("bounce")));

        Schema<?> exclusiveInt30 = new IntegerSchema().minimum(BigDecimal.ZERO).exclusiveMinimum(true).maximum(BigDecimal.valueOf(2));
        Schema<?> exclusiveInt31 = new IntegerSchema().exclusiveMinimumValue(BigDecimal.ZERO).exclusiveMaximumValue(BigDecimal.valueOf(3));
        Schema<?> exclusiveNum31 = new NumberSchema().exclusiveMinimumValue(BigDecimal.ZERO).exclusiveMaximumValue(BigDecimal.ONE);

        Schema<?> dispositionAction = new Schema<>().anyOf(List.of(
                new StringSchema()._enum(List.of("permanently_delete", "remove_retention")),
                new StringSchema().pattern(".^")));

        Schema<?> root = new ObjectSchema()
                .addProperty("emptyArr", emptyArray)
                .addProperty("cappedArr", cappedEnumArray)
                .addProperty("enumArr", arrayWithEnum)
                .addProperty("exInt30", exclusiveInt30)
                .addProperty("exInt31", exclusiveInt31)
                .addProperty("exNum31", exclusiveNum31)
                .addProperty("disposition_action", dispositionAction);
        globalContext.putSchemaReference("Batch3ChecksRef", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        List<String> payloads = generator.generate("Batch3ChecksRef");
        Assertions.assertThat(payloads).isNotEmpty().allSatisfy(payload -> {
            JsonObject json = JsonParser.parseString(payload).getAsJsonObject();
            Assertions.assertThat(json.getAsJsonArray("emptyArr")).isEmpty();
            Assertions.assertThat(json.getAsJsonArray("cappedArr")).hasSize(1);
            Assertions.assertThat(json.getAsJsonArray("enumArr").asList())
                    .extracting(JsonElement::getAsString)
                    .hasSize(1)
                    .allMatch(v -> v.equals("abuse") || v.equals("bounce"));
            Assertions.assertThat(json.get("exInt30").getAsInt()).isBetween(1, 2);
            Assertions.assertThat(json.get("exInt31").getAsInt()).isBetween(1, 2);
            Assertions.assertThat(json.get("exNum31").getAsDouble()).isGreaterThan(0.0).isLessThan(1.0);
            Assertions.assertThat(json.get("disposition_action").getAsString()).isIn("permanently_delete", "remove_retention");
        });
    }

    @Test
    void shouldRecordMergedAllOfEnumConstraintInRequestDataTypes() {
        Schema<?> baseSub = new ObjectSchema().addProperty("name", new StringSchema());
        globalContext.putSchemaReference("BaseMergedAllOfRef", baseSub);

        Schema<?> constraints = new ObjectSchema()
                .addProperty("name", new StringSchema()._enum(List.of("Free Tier", "Premium")));
        Schema<?> createSub = new Schema<>().allOf(List.of(
                constraints,
                new Schema<>().$ref("#/components/schemas/BaseMergedAllOfRef")));
        globalContext.putSchemaReference("CreateMergedAllOfRef", createSub);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        generator.generate("CreateMergedAllOfRef");

        Schema<?> recorded = generator.getRequestDataTypes().get("name");
        Assertions.assertThat(recorded).isNotNull();
        Assertions.assertThat(recorded.getEnum().stream().map(String::valueOf).toList())
                .containsExactlyInAnyOrder("Free Tier", "Premium");
    }

    @ParameterizedTest
    @MethodSource("inlineScalarAllOfVariants")
    void shouldRecordTypeAndMergedConstraintsOfInlineScalarAllOf(Schema<?> field, Consumer<Schema<?>> expected) {
        globalContext.putSchemaReference("InlineScalarAllOf", new ObjectSchema().addProperty("field", field));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        generator.generate("InlineScalarAllOf");

        Schema<?> recorded = generator.getRequestDataTypes().get("field");
        Assertions.assertThat(recorded).isNotNull();
        expected.accept(recorded);
    }

    @Test
    void shouldKeepAccessExampleAndDefaultDeclaredNextToScalarAllOf() {
        globalContext.putSchemaReference("Code", new Schema<>().type("string").minLength(2).example("AB"));
        Schema<?> readOnlyCode = new Schema<>().readOnly(true).example("CD")._default("EF").allOf(List.of(new Schema<>().$ref("#/components/schemas/Code")));
        Schema<?> writeOnlyCode = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Code"), new Schema<>().writeOnly(true)));
        globalContext.putSchemaReference("CodeHolder", new ObjectSchema().addProperty("first", readOnlyCode).addProperty("second", writeOnlyCode));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(false, false, false, false), 3, true, 2);
        generator.generate("CodeHolder");

        Schema<?> first = generator.getRequestDataTypes().get("first");
        Schema<?> second = generator.getRequestDataTypes().get("second");
        Assertions.assertThat(first.getReadOnly()).isTrue();
        Assertions.assertThat(first.getExample()).isEqualTo("CD");
        Assertions.assertThat(first.getDefault()).isEqualTo("EF");
        Assertions.assertThat(second.getWriteOnly()).isTrue();
        Assertions.assertThat(second.getReadOnly()).isNotEqualTo(true);
        Assertions.assertThat(second.getExample()).isEqualTo("AB");
        Assertions.assertThat(globalContext.getSchemaMap().get("Code").getReadOnly()).isNull();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "integer,-5,-,-", "integer,0,true,-", "integer,-6,-,5", "integer,3,-,-", "integer,-,-,-",
            "number,-5,-,-", "number,-5,true,-", "number,-0.5,-,0.25", "number,0,-,-", "number,3,-,-"})
    void shouldGenerateNumbersWithinAMaximumWithoutMinimum(String type, BigDecimal maximum, Boolean exclusive, BigDecimal step) {
        Schema<?> field = new Schema<>().type(type).maximum(maximum).exclusiveMaximum(exclusive).multipleOf(step);
        globalContext.putSchemaReference("OnlyMaximum", new ObjectSchema().addProperty("field", field));

        for (int seed = 0; seed < 20; seed++) {
            CatsRandom.initRandom(seed);
            OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                    globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
            BigDecimal value = JsonParser.parseString(generator.generate("OnlyMaximum").getFirst()).getAsJsonObject().get("field").getAsBigDecimal();

            Assertions.assertThat(CatsModelUtils.isWithinNumericConstraints(field, value)).as("%s for %s", value, field).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "integer,50,0,60,-,-", "integer,0,50,60,-,-", "integer,0,-,5,100,-", "integer,0,-,100,5,-", "integer,0.5,-,1.5,-,-", "integer,50,0,60,-,7",
            "number,50,0,60,-,-", "number,0,50,60,-,-", "number,0,-,5,100,-", "number,0,-,100,5,-", "number,50,0,60,100,0.3", "number,0,0,1,1,-",
            "string,50,0,60,-,-", "string,0,50,60,-,-", "string,0,-,5,100,-", "string,-,-,-,-5,-", "string,-,0.5,-,0.505,-"})
    void shouldRespectInclusiveAndExclusiveBoundsDeclaredTogether(String type, BigDecimal minimum, BigDecimal exclusiveMinimum,
                                                                   BigDecimal maximum, BigDecimal exclusiveMaximum, BigDecimal step) {
        Schema<?> field = new Schema<>().type(type).minimum(minimum).maximum(maximum).multipleOf(step)
                .exclusiveMinimumValue(exclusiveMinimum).exclusiveMaximumValue(exclusiveMaximum).format("string".equals(type) ? "number" : null);
        globalContext.putSchemaReference("BothBounds", new ObjectSchema().addProperty("field", field));

        for (int seed = 0; seed < 20; seed++) {
            CatsRandom.initRandom(seed);
            OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                    globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
            BigDecimal value = JsonParser.parseString(generator.generate("BothBounds").getFirst()).getAsJsonObject().get("field").getAsBigDecimal();

            Assertions.assertThat(CatsModelUtils.isWithinNumericConstraints(field, value)).as("%s for %s", value, field).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldNotDropStringsWhichAlwaysMatchSeveralOneOfOptions(boolean examples) {
        Schema<?> overlapping = new Schema<>().oneOf(List.of(new Schema<>().type("string").example(examples ? "acc_1" : null),
                new Schema<>().type("string").example(examples ? "part_1" : null)));
        globalContext.putSchemaReference("Overlap", new ObjectSchema().addProperty("origin", overlapping)
                .addProperty("optional", overlapping).addProperty("list", new ArraySchema().items(overlapping)).required(List.of("origin", "list")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        JsonObject generated = JsonParser.parseString(generator.generate("Overlap").getFirst()).getAsJsonObject();

        Assertions.assertThat(generated.get("origin").getAsString()).isNotEmpty();
        Assertions.assertThat(generated.getAsJsonArray("list")).isNotEmpty();
        Assertions.assertThat(generated.has("optional")).isFalse();
        Assertions.assertThat(globalContext.getRecordedErrors()).anyMatch(error -> error.toString().contains("more than one oneOf alternative"));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"jane_doe,jane_doe", "Jane Doe,-", "-,-"})
    void shouldMergePatternsWrittenAsJavaScriptLiterals(String example, String expected) {
        Schema<?> username = new Schema<>().type("string").minLength(1).maxLength(50).pattern("/^[a-z0-9._]+$/").example(example);
        Schema<?> field = new Schema<>().allOf(List.of(username, new Schema<>().description("The name")));
        globalContext.putSchemaReference("Literal", new ObjectSchema().addProperty("username", field));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        String value = JsonParser.parseString(generator.generate("Literal").getFirst()).getAsJsonObject().get("username").getAsString();

        Assertions.assertThat(value).matches("[a-z0-9._]{1,50}").matches(text -> expected == null || expected.equals(text));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"false|1", "true|\"E\"", "false|{\"a\":\"EX\"}", "true|{\"a\":\"EX\"}"})
    void shouldKeepAnExampleWhosePropertyIsNamedLikeItsSchema(boolean map, String value) throws Exception {
        String example = "{\"count\":%s}".formatted(value);
        Schema<?> schema = map ? new MapSchema().additionalProperties(new Schema<>()) : new Schema<>().type("object");
        globalContext.putSchemaReference("count", schema.example(JsonUtils.getSimpleObjectMapper().readTree(example)));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        Assertions.assertThat(JsonParser.parseString(generator.generate("count").getFirst())).isEqualTo(JsonParser.parseString(example));
    }

    @Test
    void shouldNotSwapRelatedNumbersOfDifferentTypesDeclaredThroughAllOf() {
        globalContext.putSchemaReference("Whole", new Schema<>().type("integer").minimum(BigDecimal.ZERO));
        globalContext.putSchemaReference("Fraction", new Schema<>().type("number"));
        globalContext.putSchemaReference("Settings", new ObjectSchema()
                .addProperty("Bitrate", new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Whole"), new Schema<>().description("total"))))
                .addProperty("NullPacketBitrate", new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Fraction"), new Schema<>().description("extra")))));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        JsonObject settings = JsonParser.parseString(generator.generate("Settings").getFirst()).getAsJsonObject();

        Assertions.assertThat(settings.get("Bitrate").getAsBigDecimal().stripTrailingZeros().scale()).isLessThanOrEqualTo(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldNotSwapRelatedNumbersOutsideTheAlternativesOfNullableFields(boolean oneOf) {
        Schema<?> lower = nullableNumber(50, 90, oneOf);
        Schema<?> upper = nullableNumber(1, 40, oneOf);
        globalContext.putSchemaReference("Range", new ObjectSchema().addProperty("minLevel", lower).addProperty("maxLevel", upper));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        JsonObject range = JsonParser.parseString(generator.generate("Range").getFirst()).getAsJsonObject();

        Assertions.assertThat(range.get("minLevel").getAsInt()).isBetween(50, 90);
        Assertions.assertThat(range.get("maxLevel").getAsInt()).isBetween(1, 40);
    }

    private static Schema<?> nullableNumber(int min, int max, boolean oneOf) {
        List<Schema> alternatives = List.of(new Schema<>().type("integer").minimum(BigDecimal.valueOf(min)).maximum(BigDecimal.valueOf(max)), new Schema<>().type("null"));
        return oneOf ? new Schema<>().oneOf(alternatives) : new Schema<>().anyOf(alternatives);
    }

    @Test
    void shouldKeepArrayItemsWithMapExamplesNamedLikeTheirSchema() throws Exception {
        globalContext.putSchemaReference("Me", new MapSchema().additionalProperties(new Schema<>().type("string"))
                .example(JsonUtils.getSimpleObjectMapper().readTree("{\"Me\":\"E\"}")));
        globalContext.putSchemaReference("Many", new ObjectSchema().addProperty("list", new ArraySchema().items(new Schema<>().$ref("#/components/schemas/Me"))));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        Assertions.assertThat(JsonParser.parseString(generator.generate("Many").getFirst()).getAsJsonObject().getAsJsonArray("list"))
                .allMatch(JsonElement::isJsonObject).first().isEqualTo(JsonParser.parseString("{\"Me\":\"E\"}"));
    }

    @Test
    void shouldPropagateSiblingRequiredFieldsOnRefAndSkipUnsatisfiableClosedComposedSchemas() {
        globalContext.putSchemaReference("BaseProfile", new ObjectSchema()
                .addProperty("name", new StringSchema())
                .addProperty("email", new StringSchema()));
        Schema<?> refWithSiblingRequired = new Schema<>()
                .$ref("#/components/schemas/BaseProfile")
                .required(List.of("name", "email"));
        globalContext.putSchemaReference("ProfileWrapper", new ObjectSchema()
                .addProperty("profile", refWithSiblingRequired)
                .required(List.of("profile")));

        Schema<?> closedComposed = new Schema<>()
                .additionalProperties(false)
                .allOf(List.of(new ObjectSchema().addProperty("x", new StringSchema()).required(List.of("x"))));
        Schema<?> unsatisfiablePattern = new StringSchema().pattern(".^");
        Schema<?> validBranch = new ObjectSchema().addProperty("ok", new StringSchema()).required(List.of("ok"));
        Schema<?> union = new Schema<>().oneOf(List.of(closedComposed, unsatisfiablePattern, validBranch));
        globalContext.putSchemaReference("WithUnsatisfiable", union);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> profileExamples = generator.generate("ProfileWrapper");
        Assertions.assertThat(profileExamples).isNotEmpty();
        JsonObject profileObj = JsonParser.parseString(profileExamples.getFirst()).getAsJsonObject().getAsJsonObject("profile");
        Assertions.assertThat(profileObj.has("name")).isTrue();
        Assertions.assertThat(profileObj.has("email")).isTrue();

        List<String> unsatExamples = generator.generate("WithUnsatisfiable");
        Assertions.assertThat(unsatExamples).isNotEmpty()
                .allSatisfy(json -> Assertions.assertThat(JsonParser.parseString(json).getAsJsonObject().has("ok")).isTrue());
    }

    private static Stream<Arguments> inlineScalarAllOfVariants() {
        Consumer<Schema<?>> boundedInteger = recorded -> {
            Assertions.assertThat(CatsModelUtils.isIntegerSchema(recorded)).isTrue();
            Assertions.assertThat(recorded.getMinimum()).isEqualByComparingTo("1");
            Assertions.assertThat(recorded.getMaximum()).isEqualByComparingTo("100");
            Assertions.assertThat(recorded.getExclusiveMaximum()).isTrue();
            Assertions.assertThat(recorded.getMultipleOf()).isEqualByComparingTo("5");
        };
        Schema<?> integer = new Schema<>().type("integer").minimum(BigDecimal.ONE);
        Schema<?> limits = new Schema<>().maximum(BigDecimal.valueOf(100)).exclusiveMaximum(true).multipleOf(BigDecimal.valueOf(5));
        return Stream.of(
                Arguments.of(new Schema<>().allOf(List.of(integer, limits)), boundedInteger),
                Arguments.of(new Schema<>().allOf(List.of(limits, integer)), boundedInteger),
                Arguments.of(new Schema<>().type("integer").allOf(List.of(integer, limits)), boundedInteger),
                Arguments.of(new Schema<>().allOf(List.of(
                                new Schema<>().type("string")._enum(List.of("a", "b")), new Schema<>().type("string")._enum(List.of("b", "c")))),
                        (Consumer<Schema<?>>) recorded -> Assertions.assertThat(List.<Object>copyOf(recorded.getEnum())).containsExactly("b")),
                Arguments.of(new Schema<>().allOf(List.of(
                                new Schema<>().type("string").minLength(3).maxLength(9), new Schema<>().pattern("^[a-z]+$"))),
                        (Consumer<Schema<?>>) recorded -> {
                            Assertions.assertThat(CatsModelUtils.isStringSchema(recorded)).isTrue();
                            Assertions.assertThat(recorded.getMinLength()).isEqualTo(3);
                            Assertions.assertThat(recorded.getMaxLength()).isEqualTo(9);
                            Assertions.assertThat(recorded.getPattern()).isEqualTo("^[a-z]+$");
                        }));
    }

    @Test
    void shouldKeepOptionalPropertiesAfterManyReferencesToTheEnclosingUnion() {
        Schema<?> node = new ObjectSchema().addProperty("kind", new StringSchema()).addProperty("note", new StringSchema());
        node.setDiscriminator(new Discriminator().propertyName("kind"));
        node.setOneOf(List.of(new Schema<>().$ref("#/components/schemas/Branch")));
        Schema<?> branch = new ObjectSchema();
        IntStream.range(0, OpenAPIModelGeneratorV2.REQUEST_TOTAL_DEPTH + 10)
                .forEach(index -> branch.addProperty("child" + index, new Schema<>().$ref("#/components/schemas/Node")));
        branch.addProperty("tail", new StringSchema());
        globalContext.putSchemaReference("Node", node);
        globalContext.putSchemaReference("Branch", branch);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        Assertions.assertThat(JsonUtils.isFieldInJson(generator.generate("Node").getFirst(), "tail")).isTrue();
    }

    @Test
    void shouldFormatDateSchemaDefaultAsIsoDateNotDateTime() {
        DateSchema dateWithDateDefault = new DateSchema();
        dateWithDateDefault.setDefault(Date.from(Instant.parse("2020-06-20T00:00:00Z")));
        Schema<?> root = new ObjectSchema().addProperty("fromDate", dateWithDateDefault);
        globalContext.putSchemaReference("DateDefaultRef", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
        JsonObject json = JsonParser.parseString(generator.generate("DateDefaultRef").getFirst()).getAsJsonObject();

        Assertions.assertThat(json.get("fromDate").getAsString()).matches("\\d{4}-\\d{2}-\\d{2}");
    }

    @Test
    void shouldPreserveParentDiscriminatorAndSiblingPropertiesOnNestedOneOfAndAnyOfBranches() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Search Operators", "version": "1.0.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "SeriesSearch": {
                        "type": "object",
                        "required": ["condition"],
                        "properties": {
                          "condition": { "$ref": "#/components/schemas/SearchCondition" },
                          "fullTextSearch": { "type": "string" }
                        }
                      },
                      "SearchCondition": {
                        "oneOf": [
                          { "$ref": "#/components/schemas/SearchConditionAnyOf" },
                          { "$ref": "#/components/schemas/SearchConditionAllOf" },
                          { "$ref": "#/components/schemas/SearchConditionLibraryId" },
                          { "$ref": "#/components/schemas/SearchConditionDeleted" },
                          { "$ref": "#/components/schemas/SearchConditionTitle" }
                        ]
                      },
                      "SearchConditionAnyOf": {
                        "properties": {
                          "anyOf": {
                            "type": "array",
                            "items": { "$ref": "#/components/schemas/SearchCondition" }
                          }
                        },
                        "required": ["anyOf"]
                      },
                      "SearchConditionAllOf": {
                        "properties": {
                          "allOf": {
                            "type": "array",
                            "items": { "$ref": "#/components/schemas/SearchCondition" }
                          }
                        },
                        "required": ["allOf"]
                      },
                      "SearchConditionLibraryId": {
                        "properties": {
                          "libraryId": { "$ref": "#/components/schemas/SearchOperatorEqualityString" }
                        },
                        "required": ["libraryId"]
                      },
                      "SearchConditionDeleted": {
                        "properties": {
                          "deleted": { "$ref": "#/components/schemas/SearchOperatorBoolean" }
                        },
                        "required": ["deleted"]
                      },
                      "SearchConditionTitle": {
                        "properties": {
                          "title": { "$ref": "#/components/schemas/SearchOperatorString" }
                        },
                        "required": ["title"]
                      },
                      "SearchOperatorEqualityString": {
                        "discriminator": {
                          "propertyName": "operator",
                          "mapping": {
                            "is": "#/components/schemas/SearchOperatorIs",
                            "isNot": "#/components/schemas/SearchOperatorIsNot"
                          }
                        },
                        "oneOf": [
                          { "$ref": "#/components/schemas/SearchOperatorIs" },
                          { "$ref": "#/components/schemas/SearchOperatorIsNot" }
                        ],
                        "properties": {
                          "operator": { "type": "string" },
                          "caseSensitive": { "type": "boolean" },
                          "label": { "type": "string" }
                        },
                        "required": ["operator", "caseSensitive"]
                      },
                      "SearchOperatorString": {
                        "discriminator": {
                          "propertyName": "operator",
                          "mapping": {
                            "beginsWith": "#/components/schemas/SearchOperatorBeginsWith",
                            "eq": "#/components/schemas/SearchOperatorIs"
                          }
                        },
                        "anyOf": [
                          { "$ref": "#/components/schemas/SearchOperatorBeginsWith" },
                          { "$ref": "#/components/schemas/SearchOperatorIs" }
                        ],
                        "properties": {
                          "operator": { "type": "string" }
                        },
                        "required": ["operator"]
                      },
                      "SearchOperatorBoolean": {
                        "discriminator": {
                          "propertyName": "operator",
                          "mapping": {
                            "isTrue": "#/components/schemas/SearchOperatorIsTrue",
                            "isFalse": "#/components/schemas/SearchOperatorIsFalse"
                          }
                        },
                        "oneOf": [
                          { "$ref": "#/components/schemas/SearchOperatorIsTrue" },
                          { "$ref": "#/components/schemas/SearchOperatorIsFalse" }
                        ],
                        "properties": {
                          "operator": { "type": "string" }
                        },
                        "required": ["operator"]
                      },
                      "SearchOperatorIs": {
                        "properties": { "value": {} },
                        "required": ["value"]
                      },
                      "SearchOperatorIsNot": {
                        "properties": { "value": {} },
                        "required": ["value"]
                      },
                      "SearchOperatorBeginsWith": {
                        "properties": { "value": { "type": "string" } },
                        "required": ["value"]
                      },
                      "SearchOperatorIsTrue": {
                        "allOf": [{ "$ref": "#/components/schemas/SearchOperatorBoolean" }]
                      },
                      "SearchOperatorIsFalse": {
                        "allOf": [{ "$ref": "#/components/schemas/SearchOperatorBoolean" }]
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = parseOpenApi(openApiJson);
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 2);
        List<OpenAPIModelGeneratorV2.GeneratedPayload> payloads = generator.generateWithMetadata("SeriesSearch");

        Assertions.assertThat(payloads).hasSize(8);

        JsonObject anyOfCondition = JsonParser.parseString(payloads.get(0).payload()).getAsJsonObject().getAsJsonObject("condition");
        Assertions.assertThat(anyOfCondition.has("anyOf")).isTrue();
        Assertions.assertThat(anyOfCondition.getAsJsonArray("anyOf")).isEmpty();
        JsonObject anyOfRequiredOnly = JsonParser.parseString(
                RequiredOnlyPayloadGenerator.generate(payloads.get(0).payload(), payloads.get(0).requiredFields())).getAsJsonObject();
        Assertions.assertThat(anyOfRequiredOnly.has("fullTextSearch")).isFalse();
        Assertions.assertThat(anyOfRequiredOnly.getAsJsonObject("condition").has("anyOf")).isTrue();

        JsonObject allOfCondition = JsonParser.parseString(payloads.get(1).payload()).getAsJsonObject().getAsJsonObject("condition");
        Assertions.assertThat(allOfCondition.has("allOf")).isTrue();
        Assertions.assertThat(allOfCondition.getAsJsonArray("allOf")).isEmpty();

        List<JsonObject> libraryConditions = payloads.subList(2, 4).stream()
                .map(p -> JsonParser.parseString(p.payload()).getAsJsonObject().getAsJsonObject("condition").getAsJsonObject("libraryId"))
                .toList();
        Assertions.assertThat(libraryConditions).extracting(obj -> obj.get("operator").getAsString())
                .containsExactly("is", "isNot");
        Assertions.assertThat(libraryConditions).allSatisfy(obj -> {
            Assertions.assertThat(obj.has("value")).isTrue();
            Assertions.assertThat(obj.has("caseSensitive")).isTrue();
            Assertions.assertThat(obj.has("label")).isTrue();
        });

        JsonObject libraryRequiredOnly = JsonParser.parseString(
                RequiredOnlyPayloadGenerator.generate(payloads.get(2).payload(), payloads.get(2).requiredFields()))
                .getAsJsonObject().getAsJsonObject("condition").getAsJsonObject("libraryId");
        Assertions.assertThat(libraryRequiredOnly.keySet()).containsExactlyInAnyOrder("operator", "caseSensitive", "value");
        Assertions.assertThat(libraryRequiredOnly.get("operator").getAsString()).isEqualTo("is");

        List<String> booleanOperators = payloads.subList(4, 6).stream()
                .map(p -> JsonParser.parseString(p.payload()).getAsJsonObject()
                        .getAsJsonObject("condition").getAsJsonObject("deleted").get("operator").getAsString())
                .toList();
        Assertions.assertThat(booleanOperators).containsExactly("isTrue", "isFalse");

        List<String> titleOperators = payloads.subList(6, 8).stream()
                .map(p -> JsonParser.parseString(p.payload()).getAsJsonObject()
                        .getAsJsonObject("condition").getAsJsonObject("title").get("operator").getAsString())
                .toList();
        Assertions.assertThat(titleOperators).containsExactly("beginsWith", "eq");
        Assertions.assertThat(globalContext.getDiscriminatorValues().get("condition#libraryId#operator"))
                .containsExactlyInAnyOrder("is", "isNot");
        Assertions.assertThat(globalContext.getDiscriminatorValues().get("condition#deleted#operator"))
                .containsExactlyInAnyOrder("isTrue", "isFalse");
    }

    @Test
    void shouldPopulateImplicitDiscriminatorAndTerminalRecursiveUnionWhenMinItemsRequired() {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Recursive Union", "version": "1.0.0" },
                  "paths": {},
                  "components": {
                    "schemas": {
                      "ImplicitUnion": {
                        "discriminator": { "propertyName": "kind" },
                        "oneOf": [
                          { "$ref": "#/components/schemas/AlphaBranch" },
                          { "$ref": "#/components/schemas/BetaBranch" }
                        ],
                        "properties": {
                          "kind": { "type": "string", "enum": ["AlphaBranch", "BetaBranch"] }
                        },
                        "required": ["kind"]
                      },
                      "AlphaBranch": {
                        "properties": { "a": { "type": "string" } },
                        "required": ["a"]
                      },
                      "BetaBranch": {
                        "properties": { "b": { "type": "integer" } },
                        "required": ["b"]
                      },
                      "Expr": {
                        "oneOf": [
                          { "$ref": "#/components/schemas/GroupExpr" },
                          { "$ref": "#/components/schemas/LiteralExpr" }
                        ]
                      },
                      "GroupExpr": {
                        "properties": {
                          "anyOf": {
                            "type": "array",
                            "minItems": 1,
                            "items": { "$ref": "#/components/schemas/Expr" }
                          }
                        },
                        "required": ["anyOf"]
                      },
                      "LiteralExpr": {
                        "properties": { "val": { "type": "string" } },
                        "required": ["val"]
                      },
                      "TreeNode": {
                        "type": "object",
                        "properties": {
                          "id": { "type": "string" },
                          "children": {
                            "type": "array",
                            "items": { "$ref": "#/components/schemas/TreeNode" }
                          }
                        },
                        "required": ["id", "children"]
                      }
                    }
                  }
                }
                """;
        OpenAPI openAPI = parseOpenApi(openApiJson);
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 1);

        List<String> implicitPayloads = generator.generate("ImplicitUnion");
        Assertions.assertThat(implicitPayloads)
                .extracting(p -> JsonParser.parseString(p).getAsJsonObject().get("kind").getAsString())
                .containsExactly("AlphaBranch", "BetaBranch");

        List<String> exprPayloads = generator.generate("Expr");
        Assertions.assertThat(exprPayloads).hasSize(2);
        JsonObject groupObj = JsonParser.parseString(exprPayloads.getFirst()).getAsJsonObject();
        Assertions.assertThat(groupObj.getAsJsonArray("anyOf")).hasSize(1);
        Assertions.assertThat(groupObj.getAsJsonArray("anyOf").get(0).getAsJsonObject().has("val")).isTrue();

        JsonObject tree = JsonParser.parseString(generator.generate("TreeNode").getFirst()).getAsJsonObject();
        JsonObject leaf = tree.getAsJsonArray("children").get(0).getAsJsonObject()
                .getAsJsonArray("children").get(0).getAsJsonObject();
        Assertions.assertThat(leaf.has("id")).isTrue();
        Assertions.assertThat(leaf.has("children")).isTrue();
        Assertions.assertThat(leaf.getAsJsonArray("children")).isEmpty();
    }

    @Test
    void shouldRejectStringExampleOnEmptyObjectSchemaInvalidDefaultsAndNonBase64ByteExamples() {
        Schema<?> emptyObjWithProseExample = new Schema<>().type("object").example("filter[name]=Example");
        Schema<?> emptyObjWithJsonExample = new Schema<>().type("object").example("{\"field\":\"ok\"}");
        Schema<?> untypedWithStringExample = new Schema<>().example("freeform-text");
        Schema<?> intWithOutOfRangeDefault = new Schema<>().type("integer").minimum(BigDecimal.TEN)._default(2);
        Schema<?> objWithStringDefault = new Schema<>().type("object")._default("not-an-object");
        Schema<?> byteWithInvalidExample = new Schema<>().type("string").format("byte").example("not valid base64!@#");
        Schema<?> stringWithEmptyProps = new Schema<>().type("string");
        stringWithEmptyProps.setProperties(new LinkedHashMap<>());

        Schema<?> root = new Schema<>().type("object")
                .addProperty("filter", emptyObjWithProseExample)
                .addProperty("jsonFilter", emptyObjWithJsonExample)
                .addProperty("anyVal", untypedWithStringExample)
                .addProperty("limit", intWithOutOfRangeDefault)
                .addProperty("meta", objWithStringDefault)
                .addProperty("payload", byteWithInvalidExample)
                .addProperty("content", stringWithEmptyProps);
        globalContext.putSchemaReference("DefensiveExampleRoot", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 2);
        List<String> generated = generator.generate("DefensiveExampleRoot");
        Assertions.assertThat(generated).isNotEmpty();

        JsonObject obj = JsonParser.parseString(generated.getFirst()).getAsJsonObject();
        Assertions.assertThat(obj.get("filter").isJsonObject()).isTrue();
        Assertions.assertThat(obj.getAsJsonObject("jsonFilter").get("field").getAsString()).isEqualTo("ok");
        Assertions.assertThat(obj.get("anyVal").getAsString()).isEqualTo("freeform-text");
        Assertions.assertThat(obj.get("limit").getAsInt()).isGreaterThanOrEqualTo(10);
        Assertions.assertThat(obj.get("meta").isJsonObject()).isTrue();
        Assertions.assertThat(obj.get("content").isJsonPrimitive() && obj.get("content").getAsJsonPrimitive().isString()).isTrue();
        String byteVal = obj.get("payload").getAsString();
        Assertions.assertThat(byteVal).isNotEqualTo("not valid base64!@#");
        Assertions.assertThat(byteVal.length() % 4).isZero();
        Assertions.assertThatNoException().isThrownBy(() -> Base64.getDecoder().decode(byteVal));
    }

    @Test
    void shouldSkipUnconstrainedEmptyUnionBranchWhenPopulatedBranchesExist() {
        String openApiYaml = """
                openapi: 3.0.1
                info:
                  title: Empty Union Branch
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    UpdateAuth:
                      type: object
                      required: [psuData]
                      properties:
                        psuData:
                          type: string
                    SelectMethod:
                      type: object
                      required: [authenticationMethodId]
                      properties:
                        authenticationMethodId:
                          type: string
                    AuthorisationBody:
                      oneOf:
                        - {}
                        - $ref: '#/components/schemas/UpdateAuth'
                        - $ref: '#/components/schemas/SelectMethod'
                """;
        OpenAPI openAPI = parseOpenApi(openApiYaml);
        globalContext.getSchemaMap().clear();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        List<String> examples = generator.generate("AuthorisationBody");
        Assertions.assertThat(examples)
                .hasSize(2)
                .noneMatch(json -> "{}".equals(json.trim()));
    }

    @Test
    void shouldHonorPropertyNamesForAdditionalPropertiesAndEmitObjectForImplicitPropertiesSchema() {
        Schema<?> mapSchema = new Schema<>().type("object")
                .propertyNames(new Schema<>().pattern("^[A-Z]{3}-[0-9]{2}$"))
                .additionalProperties(new Schema<>().type("string"));
        Schema<?> implicitObject = new Schema<>()
                .addProperty("completed", new Schema<>().type("boolean"));
        Schema<?> root = new Schema<>().type("object")
                .addProperty("items", mapSchema)
                .addProperty("balance", implicitObject);
        globalContext.putSchemaReference("PropertyNamesRoot", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 2, true, 2);
        List<String> generated = generator.generate("PropertyNamesRoot");
        Assertions.assertThat(generated).isNotEmpty();

        JsonObject obj = JsonParser.parseString(generated.getFirst()).getAsJsonObject();
        JsonObject items = obj.getAsJsonObject("items");
        Assertions.assertThat(items.keySet())
                .isNotEmpty()
                .allSatisfy(key -> Assertions.assertThat(key).matches("^[A-Z]{3}-[0-9]{2}$"));
        Assertions.assertThat(obj.get("balance").isJsonObject()).isTrue();
    }

    @Test
    void shouldPreferSubstantiveOneOfBranchesOverSiblingItems() {
        Schema<?> valueWithSiblingItems = new ArraySchema()
                .items(new ObjectSchema())
                .oneOf(List.of(
                        new ArraySchema().items(new StringSchema()),
                        new ArraySchema().items(new NumberSchema())));
        Schema<?> filter = new ObjectSchema()
                .addProperty("filter_on", new StringSchema())
                .addProperty("value", valueWithSiblingItems)
                .required(List.of("filter_on", "value"));
        globalContext.putSchemaReference("FilterWithSiblingItems", filter);
        globalContext.putSchemaReference("TopLevelArrayChoice", valueWithSiblingItems);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        List<String> filterPayloads = generator.generate("FilterWithSiblingItems");
        Assertions.assertThat(filterPayloads).isNotEmpty().allSatisfy(payload -> {
            JsonArray arr = JsonParser.parseString(payload).getAsJsonObject().getAsJsonArray("value");
            Assertions.assertThat(arr).isNotEmpty();
            Assertions.assertThat(arr.get(0).isJsonPrimitive()).isTrue();
        });

        List<String> topLevelPayloads = generator.generate("TopLevelArrayChoice");
        Assertions.assertThat(topLevelPayloads).isNotEmpty().allSatisfy(payload -> {
            JsonArray arr = JsonParser.parseString(payload).getAsJsonArray();
            Assertions.assertThat(arr).isNotEmpty();
            Assertions.assertThat(arr.get(0).isJsonPrimitive()).isTrue();
        });
    }

    @Test
    void shouldMergeAllOfWithSiblingOneOfAndAnyOfBranches() {
        Schema<?> rateOptions = new ObjectSchema()
                .addProperty("rate_options", new ObjectSchema().addProperty("currency", new StringSchema()))
                .required(List.of("rate_options"));
        Schema<?> byShipmentIds = new ObjectSchema()
                .addProperty("shipment_ids", new ArraySchema().items(new StringSchema()))
                .required(List.of("shipment_ids"));
        Schema<?> byShipments = new ObjectSchema()
                .addProperty("shipments", new ArraySchema().items(new ObjectSchema().addProperty("id", new StringSchema())))
                .required(List.of("shipments"));
        globalContext.putSchemaReference("RateOptionsPart", rateOptions);
        globalContext.putSchemaReference("ByShipmentIdsPart", byShipmentIds);
        globalContext.putSchemaReference("ByShipmentsPart", byShipments);

        Schema<?> combined = new ObjectSchema();
        combined.setAllOf(List.of(new Schema<>().$ref("#/components/schemas/RateOptionsPart")));
        combined.setOneOf(List.of(
                new Schema<>().$ref("#/components/schemas/ByShipmentIdsPart"),
                new Schema<>().$ref("#/components/schemas/ByShipmentsPart")));
        combined.setRequired(List.of("rate_options"));
        globalContext.putSchemaReference("BulkRatesRequest", combined);

        Schema<?> nestedHolder = new ObjectSchema()
                .addProperty("request", new Schema<>()
                        .allOf(List.of(new Schema<>().$ref("#/components/schemas/RateOptionsPart")))
                        .anyOf(List.of(
                                new Schema<>().$ref("#/components/schemas/ByShipmentIdsPart"),
                                new Schema<>().$ref("#/components/schemas/ByShipmentsPart"))));
        globalContext.putSchemaReference("NestedBulkRatesHolder", nestedHolder);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        List<OpenAPIModelGeneratorV2.GeneratedPayload> payloads = generator.generateWithMetadata("BulkRatesRequest");
        Assertions.assertThat(payloads).hasSize(2);
        JsonObject first = JsonParser.parseString(payloads.get(0).payload()).getAsJsonObject();
        JsonObject second = JsonParser.parseString(payloads.get(1).payload()).getAsJsonObject();
        Assertions.assertThat(first.has("rate_options")).isTrue();
        Assertions.assertThat(first.has("shipment_ids")).isTrue();
        Assertions.assertThat(payloads.get(0).requiredFields()).contains("rate_options", "shipment_ids");
        Assertions.assertThat(second.has("rate_options")).isTrue();
        Assertions.assertThat(second.has("shipments")).isTrue();
        Assertions.assertThat(payloads.get(1).requiredFields()).contains("rate_options", "shipments");

        Assertions.assertThat(generator.getRequiredFields("BulkRatesRequest", payloads.get(0).payload()))
                .contains("rate_options", "shipment_ids")
                .doesNotContain("shipments");

        List<String> nestedPayloads = generator.generate("NestedBulkRatesHolder");
        Assertions.assertThat(nestedPayloads).isNotEmpty().anySatisfy(payload -> {
            JsonObject req = JsonParser.parseString(payload).getAsJsonObject().getAsJsonObject("request");
            Assertions.assertThat(req.has("rate_options")).isTrue();
            Assertions.assertThat(req.has("shipment_ids") || req.has("shipments")).isTrue();
        });
    }

    @Test
    void shouldFilterMixedTypeEnumCandidatesToDeclaredType() {
        Schema<Object> mixedString = new Schema<>();
        mixedString.setType("string");
        mixedString.setEnum(List.of("none", 1, List.of("a", "b"), "latest"));
        Schema<Object> mixedInt = new Schema<>();
        mixedInt.setType("integer");
        mixedInt.setEnum(List.of("bad", 42, 3.5));
        Schema<?> root = new ObjectSchema()
                .addProperty("level", mixedString)
                .addProperty("count", mixedInt);
        globalContext.putSchemaReference("MixedTypeEnumRef", root);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);

        for (int i = 0; i < 15; i++) {
            JsonObject json = JsonParser.parseString(generator.generate("MixedTypeEnumRef").getFirst()).getAsJsonObject();
            Assertions.assertThat(json.get("level").getAsString()).isIn("none", "latest");
            Assertions.assertThat(json.get("count").getAsInt()).isEqualTo(42);
        }
    }

    @Test
    void shouldApplyOpenApi31IfThenElseConditionalSchemas() {
        String openApiYaml = """
                openapi: 3.1.0
                info:
                  title: Conditional Payment
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    ConditionalPayment:
                      type: object
                      properties:
                        user_id:
                          type: string
                          format: uuid
                        customer_id:
                          type: string
                          format: uuid
                        amount:
                          type: integer
                          minimum: 1
                        platform:
                          type: string
                          enum: [ach]
                        account_id:
                          type: string
                        ach_info:
                          type: object
                          properties:
                            routing_number:
                              type: string
                        metadata:
                          type: object
                      required: [amount, platform]
                      oneOf:
                        - required: [user_id]
                        - required: [customer_id]
                      if:
                        properties:
                          platform:
                            const: ach
                      then:
                        oneOf:
                          - required: [account_id]
                          - required: [ach_info]
                    ElseBranchExample:
                      type: object
                      properties:
                        kind:
                          type: string
                          enum: [card]
                        card_token:
                          type: string
                        bank_iban:
                          type: string
                      required: [kind]
                      if:
                        properties:
                          kind:
                            const: bank
                      then:
                        required: [bank_iban]
                      else:
                        required: [card_token]
                """;
        OpenAPI openAPI = parseOpenApi(openApiYaml);
        globalContext.getSchemaMap().clear();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        List<OpenAPIModelGeneratorV2.GeneratedPayload> paymentPayloads = generator.generateWithMetadata("ConditionalPayment");
        Assertions.assertThat(paymentPayloads).isNotEmpty().allSatisfy(generated -> {
            JsonObject obj = JsonParser.parseString(generated.payload()).getAsJsonObject();
            Assertions.assertThat(obj.has("user_id") ^ obj.has("customer_id")).isTrue();
            Assertions.assertThat(obj.has("account_id") ^ obj.has("ach_info")).isTrue();
            if (obj.has("account_id")) {
                Assertions.assertThat(generated.requiredFields()).contains("account_id").doesNotContain("ach_info");
                Assertions.assertThat(generator.getRequiredFields("ConditionalPayment", generated.payload()))
                        .contains("amount", "platform", "account_id")
                        .doesNotContain("ach_info");
            } else {
                Assertions.assertThat(generated.requiredFields()).contains("ach_info").doesNotContain("account_id");
                Assertions.assertThat(generator.getRequiredFields("ConditionalPayment", generated.payload()))
                        .contains("amount", "platform", "ach_info")
                        .doesNotContain("account_id");
            }
        });

        List<OpenAPIModelGeneratorV2.GeneratedPayload> elsePayloads = generator.generateWithMetadata("ElseBranchExample");
        Assertions.assertThat(elsePayloads).isNotEmpty().allSatisfy(generated -> {
            Assertions.assertThat(generated.requiredFields()).contains("kind", "card_token").doesNotContain("bank_iban");
            Assertions.assertThat(generator.getRequiredFields("ElseBranchExample", generated.payload()))
                    .contains("kind", "card_token")
                    .doesNotContain("bank_iban");
        });
    }

    @Test
    void shouldApplyAllOfNestedConditionalSchemasAndPreserveUuidEnumCandidates() {
        String openApiYaml = """
                openapi: 3.1.0
                info:
                  title: AllOf Conditional
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    BaseTransfer:
                      type: object
                      properties:
                        rail:
                          type: string
                          enum: [wire]
                        swift_code:
                          type: string
                        iban:
                          type: string
                      required: [rail]
                    ConditionalTransfer:
                      allOf:
                        - $ref: '#/components/schemas/BaseTransfer'
                        - if:
                            properties:
                              rail:
                                const: wire
                          then:
                            oneOf:
                              - required: [swift_code]
                              - required: [iban]
                """;
        OpenAPI openAPI = parseOpenApi(openApiYaml);
        globalContext.getSchemaMap().clear();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));

        Schema<Object> uuidEnumSchema = new Schema<>();
        uuidEnumSchema.setType("string");
        uuidEnumSchema.setFormat("uuid");
        UUID expectedUuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        uuidEnumSchema.setEnum(List.of(expectedUuid, 999));
        Schema<Object> holder = new Schema<>();
        holder.setType("object");
        holder.setProperties(Map.of("id", uuidEnumSchema));
        globalContext.getSchemaMap().put("UuidEnumHolder", holder);

        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        List<OpenAPIModelGeneratorV2.GeneratedPayload> transferPayloads = generator.generateWithMetadata("ConditionalTransfer");
        Assertions.assertThat(transferPayloads).isNotEmpty().allSatisfy(generated -> {
            JsonObject obj = JsonParser.parseString(generated.payload()).getAsJsonObject();
            Assertions.assertThat(obj.has("swift_code") ^ obj.has("iban")).isTrue();
        });

        for (int i = 0; i < 10; i++) {
            JsonObject uuidObj = JsonParser.parseString(generator.generate("UuidEnumHolder").getFirst()).getAsJsonObject();
            Assertions.assertThat(uuidObj.get("id").getAsString()).isEqualTo(expectedUuid.toString());
        }
    }

    @Test
    void shouldSkipEmptyObjectUnionBranchWhenSafe() {
        String openApiYaml = """
                openapi: 3.0.1
                info:
                  title: Empty Object Union
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    StripeOptions:
                      type: object
                      properties:
                        konbini:
                          anyOf:
                            - type: object
                              properties: {}
                            - type: string
                              enum: [""]
                        interac:
                          oneOf:
                            - type: object
                              properties: {}
                            - type: string
                              enum: [""]
                        anyOfPopulated:
                          anyOf:
                            - type: object
                              properties: {}
                            - type: object
                              properties:
                                code:
                                  type: string
                    OneOfEmptyAndPopulatedObject:
                      oneOf:
                        - type: object
                          properties: {}
                        - type: object
                          required: [code]
                          properties:
                            code:
                              type: string
                """;
        OpenAPI openAPI = parseOpenApi(openApiYaml);
        globalContext.getSchemaMap().clear();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 2);

        List<String> stripePayloads = generator.generate("StripeOptions");
        Assertions.assertThat(stripePayloads).isNotEmpty().allSatisfy(payload -> {
            JsonObject obj = JsonParser.parseString(payload).getAsJsonObject();
            Assertions.assertThat(obj.get("konbini").isJsonPrimitive()).isTrue();
            Assertions.assertThat(obj.get("konbini").getAsString()).isEmpty();
            Assertions.assertThat(obj.get("interac").isJsonPrimitive()).isTrue();
            Assertions.assertThat(obj.get("interac").getAsString()).isEmpty();
            Assertions.assertThat(obj.getAsJsonObject("anyOfPopulated").has("code")).isTrue();
        });

        List<String> oneOfObjectPayloads = generator.generate("OneOfEmptyAndPopulatedObject");
        Assertions.assertThat(oneOfObjectPayloads)
                .anyMatch(payload -> JsonParser.parseString(payload).getAsJsonObject().isEmpty());
    }

    @Test
    void shouldHonorDeclaredEnumOverContradictingDiscriminatorMappingAndEcma262PhonePattern() {
        String openApiYaml = """
                openapi: 3.0.1
                info:
                  title: Discriminator Enum and Phone Pattern
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    InvoiceTax:
                      type: object
                      discriminator:
                        propertyName: calculator
                        mapping:
                          manual: '#/components/schemas/ManualTax'
                          rebilly: '#/components/schemas/rebilly-taxjar'
                      required: [calculator]
                      properties:
                        calculator:
                          type: string
                          enum: [manual, rebilly-taxjar]
                    ManualTax:
                      allOf:
                        - $ref: '#/components/schemas/InvoiceTax'
                        - type: object
                          properties:
                            note:
                              type: string
                    rebilly-taxjar:
                      allOf:
                        - $ref: '#/components/schemas/InvoiceTax'
                        - type: object
                          properties:
                            code:
                              type: string
                    CustomerContact:
                      type: object
                      properties:
                        tax:
                          $ref: '#/components/schemas/InvoiceTax'
                        mobilePhone:
                          type: string
                          pattern: '(^$)|^(((\\+|00)(4[987654310]|1)([[:space:]]?))?([\\d]{4}\\d{1,9})$)'
                """;
        OpenAPI openAPI = parseOpenApi(openApiYaml);
        globalContext.getSchemaMap().clear();
        globalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application/json")));
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(
                globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 5, true, 4);

        List<String> payloads = generator.generate("CustomerContact");
        Assertions.assertThat(payloads).isNotEmpty().allSatisfy(payload -> {
            JsonObject obj = JsonParser.parseString(payload).getAsJsonObject();
            Assertions.assertThat(obj.getAsJsonObject("tax").get("calculator").getAsString())
                    .isIn("manual", "rebilly-taxjar");
            String phone = obj.get("mobilePhone").getAsString();
            Assertions.assertThat(CatsModelUtils.isValueMatchingPattern(
                    "(^$)|^(((\\+|00)(4[987654310]|1)([[:space:]]?))?([\\d]{4}\\d{1,9})$)", phone)).isTrue();
            Assertions.assertThat(phone).doesNotStartWith("+442");
        });
    }

    private static OpenAPI parseOpenApi(String openApiJson) {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        return new OpenAPIParser().readContents(openApiJson, null, options).getOpenAPI();
    }

    private OpenAPIModelGeneratorV2 setupPayloadGenerator() throws IOException {
        OpenAPIParser openAPIV3Parser = new OpenAPIParser();
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        OpenAPI openAPI = openAPIV3Parser.readContents(Files.readString(Paths.get("src/test/resources/petstore.yml")), null, options).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application/json"));
        globalContext.getSchemaMap().putAll(schemas);
        return new OpenAPIModelGeneratorV2(globalContext, validDataFormat, new ProcessingArguments.ExamplesFlags(true, true, true, true), 3, true, 2);
    }
}
