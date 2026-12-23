package com.endava.cats.model;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class FuzzingDataTest {

    @Test
    void shouldSelectExactResponseSchemaBeforeRangeAndDefault() {
        Schema<?> exactSchema = new StringSchema();
        Schema<?> rangeSchema = new NumberSchema();
        Schema<?> defaultSchema = new ObjectSchema();
        FuzzingData data = FuzzingData.builder().responseSchemaDefinitions(Map.of(
                "200", Map.of("application/json", exactSchema),
                "2XX", Map.of("application/json", rangeSchema),
                "default", Map.of("application/json", defaultSchema))).build();

        Assertions.assertThat(data.getResponseSchema("200", "2XX", "application/json")).contains(exactSchema);
        Assertions.assertThat(data.getResponseSchema("201", "2XX", "application/json")).contains(rangeSchema);
        Assertions.assertThat(data.getResponseSchema("404", "4XX", "application/json")).contains(defaultSchema);
    }

    @Test
    void shouldMatchVendorJsonResponseContentType() {
        Schema<?> schema = new ObjectSchema();
        FuzzingData data = FuzzingData.builder().responseSchemaDefinitions(
                Map.of("200", Map.of("application/json", schema))).build();

        Assertions.assertThat(data.getResponseSchema("200", "2XX", "application/vnd.cats+json; charset=utf-8"))
                .contains(schema);
    }

    @Test
    void givenASchema_whenGettingAllFieldsAsASingleSet_thenAllFieldsAreReturned() {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMap());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).reqSchema(baseSchema).requestPropertyTypes(this.getBasePropertiesMap()).build();

        Set<String> allProperties = data.getAllFieldsByHttpMethod();
        Assertions.assertThat(allProperties)
                .isNotEmpty()
                .containsExactlyInAnyOrder("firstName", "lastName");
    }

    @Test
    void givenASchemaWithSubfields_whenGettingAllFieldsAsASingleSet_thenAllFieldsAreReturned() {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields()).requestPropertyTypes(this.buildRequestPropertyTypes()).reqSchema(baseSchema).build();

        Set<String> allProperties = data.getAllFieldsByHttpMethod();
        Assertions.assertThat(allProperties)
                .isNotEmpty()
                .containsExactlyInAnyOrder("firstName", "address", "address#zipCode", "address#street");
    }

    @Test
    void shouldLimitTheNumberOfFields() {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields()).
                requestPropertyTypes(this.buildRequestPropertyTypes()).reqSchema(baseSchema)
                .limitNumberOfFields(2)
                .build();

        Set<String> allProperties = data.getAllFieldsByHttpMethod();
        Assertions.assertThat(allProperties)
                .isNotEmpty()
                .hasSize(2);
    }

    @Test
    void givenAComposedSchema_whenGettingAllFields_thenAllFieldsAreReturnedIncludingTheAllOfFields() {
        ComposedSchema composedSchema = new ComposedSchema();
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMap());
        composedSchema.allOf(Collections.singletonList(baseSchema));

        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).reqSchema(composedSchema).requestPropertyTypes(this.getBasePropertiesMap()).build();

        Set<String> allProperties = data.getAllFieldsByHttpMethod();
        Assertions.assertThat(allProperties).contains("firstName", "lastName");
    }

    @Test
    void givenAComposedSchema_whenGettingAllRequiredFields_thenAllFieldsAreReturnedIncludingTheAllOfFields() {
        ComposedSchema composedSchema = new ComposedSchema();
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesRequired());
        composedSchema.allOf(Collections.singletonList(baseSchema));
        baseSchema.setRequired(Collections.singletonList("phone"));
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesRequired()).requestPropertyTypes(this.getBasePropertiesRequired()).reqSchema(composedSchema).build();

        List<String> allProperties = data.getAllRequiredFields();
        Assertions.assertThat(allProperties)
                .isNotEmpty()
                .containsExactly("phone");
    }

    @Test
    void givenAComposedSchema_whenGettingAllRequiredFieldsWithSubfields_thenAllFieldsAreReturnedIncludingTheAllOfFields() {
        ComposedSchema composedSchema = new ComposedSchema();
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        composedSchema.allOf(Collections.singletonList(baseSchema));
        baseSchema.setRequired(Collections.singletonList("firstName"));
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields()).requestPropertyTypes(this.buildRequestPropertyTypes()).reqSchema(composedSchema).build();

        List<String> allProperties = data.getAllRequiredFields();
        Assertions.assertThat(allProperties)
                .isNotEmpty()
                .containsExactlyInAnyOrder("firstName", "address#street", "address#zipCode");
    }

    @ParameterizedTest
    @CsvSource({"number,1", "string,2"})
    void shouldIncludeBasedOnFieldType(String type, int expected) {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields())
                .requestPropertyTypes(this.buildRequestPropertyTypes())
                .reqSchema(baseSchema)
                .includeFieldTypes(List.of(type))
                .build();
        Set<CatsField> catsFields = data.getAllFieldsAsCatsFields();

        Assertions.assertThat(catsFields).hasSize(expected);
    }

    @ParameterizedTest
    @CsvSource({"number,3", "string,2"})
    void shouldExcludeBasedOnFieldType(String type, int expected) {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields())
                .requestPropertyTypes(this.buildRequestPropertyTypes())
                .reqSchema(baseSchema)
                .skipFieldTypes(List.of(type))
                .build();
        Set<CatsField> catsFields = data.getAllFieldsAsCatsFields();

        Assertions.assertThat(catsFields).hasSize(expected);
    }

    @ParameterizedTest
    @CsvSource({"street,2", "cats,0"})
    void shouldIncludeBasedOnFieldFormat(String format, int expected) {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields())
                .requestPropertyTypes(this.buildRequestPropertyTypes())
                .reqSchema(baseSchema)
                .includeFieldFormats(List.of(format))
                .build();
        Set<CatsField> catsFields = data.getAllFieldsAsCatsFields();

        Assertions.assertThat(catsFields).hasSize(expected);
    }

    @ParameterizedTest
    @CsvSource({"street,2", "cats,4"})
    void shouldExcludeBasedOnFieldFormat(String format, int expected) {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields())
                .requestPropertyTypes(this.buildRequestPropertyTypes())
                .reqSchema(baseSchema)
                .skipFieldFormats(List.of(format))
                .build();
        Set<CatsField> catsFields = data.getAllFieldsAsCatsFields();

        Assertions.assertThat(catsFields).hasSize(expected);
    }

    @ParameterizedTest
    @CsvSource({"address#street,3", "address,1", "first,4", "cats,4"})
    void shouldExcludeBasedOnFieldName(String name, int expected) {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields())
                .requestPropertyTypes(this.buildRequestPropertyTypes())
                .reqSchema(baseSchema)
                .skippedFieldsForAllFuzzers(List.of(name))
                .build();
        Set<CatsField> catsFields = data.getAllFieldsAsCatsFields();

        Assertions.assertThat(catsFields).hasSize(expected);
    }

    @Test
    void shouldGetPowerSet() {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields()).requestPropertyTypes(this.buildRequestPropertyTypes()).reqSchema(baseSchema).build();

        Set<Set<String>> setOfFields = data.getAllFields(FuzzingData.SetFuzzingStrategy.POWERSET, 3);
        Assertions.assertThat(setOfFields).hasSize(15);
    }

    @Test
    void shouldGetPairwiseSetsExcludingRequiredFieldsFromCoveringArray() {
        ObjectSchema baseSchema = new ObjectSchema();
        Map<String, Schema> props = new HashMap<>();
        props.put("id", new StringSchema());
        props.put("opt1", new StringSchema());
        props.put("opt2", new StringSchema());
        props.put("opt3", new StringSchema());
        baseSchema.setProperties(props);
        baseSchema.setRequired(List.of("id"));

        FuzzingData data = FuzzingData.builder()
                .selfReferenceDepth(4)
                .schemaMap(props)
                .requestPropertyTypes(props)
                .reqSchema(baseSchema)
                .build();

        Set<Set<String>> sets = data.getAllFields(FuzzingData.SetFuzzingStrategy.PAIRWISE, 0);

        Assertions.assertThat(sets)
                .contains(
                        Set.of("id"),
                        Set.of("opt1"),
                        Set.of("opt2"),
                        Set.of("opt3"),
                        Set.of("opt2", "opt3"),
                        Set.of("opt1", "opt3"),
                        Set.of("opt1", "opt2"))
                .hasSize(7);
        Assertions.assertThat(sets.stream().filter(s -> s.size() > 1))
                .allMatch(subset -> !subset.contains("id"));
    }

    @Test
    void shouldGetPairwiseSetsWithStrengthThree() {
        ObjectSchema baseSchema = new ObjectSchema();
        Map<String, Schema> props = new HashMap<>();
        props.put("id", new StringSchema());
        props.put("opt1", new StringSchema());
        props.put("opt2", new StringSchema());
        props.put("opt3", new StringSchema());
        baseSchema.setProperties(props);
        baseSchema.setRequired(List.of("id"));

        FuzzingData data = FuzzingData.builder()
                .selfReferenceDepth(4)
                .schemaMap(props)
                .requestPropertyTypes(props)
                .reqSchema(baseSchema)
                .build();

        Set<Set<String>> sets = data.getAllFields(FuzzingData.SetFuzzingStrategy.PAIRWISE, 0, 3);

        Assertions.assertThat(sets)
                .contains(Set.of("id"), Set.of("opt1", "opt2", "opt3"))
                .hasSize(8);
        Assertions.assertThat(sets.stream().filter(s -> s.size() > 1))
                .allMatch(subset -> !subset.contains("id"));
    }

    @ParameterizedTest
    @CsvSource({"1,4", "2,10", "3,14", "4,15"})
    void shouldGetBasedOnSize(int maxSizeToRemove, int expected) {
        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.setProperties(this.getBasePropertiesMapWithSubfields());
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).schemaMap(getBasePropertiesMapWithSubfields()).requestPropertyTypes(this.buildRequestPropertyTypes()).reqSchema(baseSchema).build();

        Set<Set<String>> setOfFields = data.getAllFields(FuzzingData.SetFuzzingStrategy.SIZE, maxSizeToRemove);
        Assertions.assertThat(setOfFields).hasSize(expected);
    }

    @Test
    void shouldReturnContentTypeWhenPresent() {
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).responseContentTypes(Map.of("200", List.of("application/json", "application/v2+json"))).build();
        List<String> contentTypes = data.getContentTypesByResponseCode("200");

        Assertions.assertThat(contentTypes).containsOnly("application/json", "application/v2+json");
    }

    @Test
    void shouldReturnDefaultContentType() {
        FuzzingData data = FuzzingData.builder().selfReferenceDepth(4).responseContentTypes(Map.of("200", List.of("application/json", "application/v2+json"))).build();
        List<String> contentTypes = data.getContentTypesByResponseCode("300");

        Assertions.assertThat(contentTypes).containsOnly("application/json");
    }

    @Test
    void shouldReturnSetOfSetsWithHalfSize() {
        Set<String> fields = Set.of("a", "b", "c", "d");
        Set<Set<String>> allSets = FuzzingData.SetFuzzingStrategy.getAllSetsWithMinSize(fields, 0);
        Assertions.assertThat(allSets).hasSize(10)
                .contains(Set.of("a"), Set.of("b"), Set.of("a", "b"))
                .doesNotContain(Set.of("a", "b", "c", "d"));
    }

    @Test
    void shouldReturnSizeOfInitialSetWhenMaxFieldToRemoveBiggerThanSize() {
        Set<String> fields = Set.of("a", "b", "c", "d");
        Set<Set<String>> allSets = FuzzingData.SetFuzzingStrategy.getAllSetsWithMinSize(fields, 10);
        Assertions.assertThat(allSets).hasSize(15).contains(Set.of("a"), Set.of("b"), Set.of("a", "b", "c", "d"));
    }

    @Test
    void shouldReturnSetsUpToMaxFieldToRemove() {
        Set<String> fields = Set.of("a", "b", "c", "d");
        Set<Set<String>> allSets = FuzzingData.SetFuzzingStrategy.getAllSetsWithMinSize(fields, 3);
        Assertions.assertThat(allSets).hasSize(14)
                .contains(Set.of("a"), Set.of("b"), Set.of("a", "b", "c"))
                .doesNotContain(Set.of("a", "b", "c", "d"));
    }

    public Map<String, Schema> getBasePropertiesRequired() {
        Map<String, Schema> schemaMap = new HashMap<>();
        schemaMap.put("address", new StringSchema());
        schemaMap.put("phone", new StringSchema());

        return schemaMap;
    }

    public Map<String, Schema> buildRequestPropertyTypes() {
        Map<String, Schema> schemaMap = new HashMap<>();
        schemaMap.put("firstName", new StringSchema().format("street"));
        schemaMap.put("lastName", new StringSchema());
        schemaMap.put("address#street", new StringSchema().format("street"));
        schemaMap.put("address#zipCode", new NumberSchema());
        schemaMap.put("address", new ObjectSchema());

        return schemaMap;
    }

    public Map<String, Schema> getBasePropertiesMapWithSubfields() {
        Map<String, Schema> schemaMap = new HashMap<>();
        schemaMap.put("firstName", new StringSchema().format("street"));

        ObjectSchema objectSchema = new ObjectSchema();
        Map<String, Schema> addressMap = new HashMap<>();
        addressMap.put("street", new StringSchema().format("street"));
        addressMap.put("zipCode", new NumberSchema());
        objectSchema.setProperties(addressMap);
        objectSchema.setRequired(Arrays.asList("zipCode", "street"));
        objectSchema.set$ref("test/address");
        schemaMap.put("address", objectSchema);

        return schemaMap;
    }


    public Map<String, Schema> getBasePropertiesMap() {
        Map<String, Schema> schemaMap = new HashMap<>();
        schemaMap.put("firstName", new StringSchema());
        schemaMap.put("lastName", new StringSchema());

        return schemaMap;
    }

    @Test
    void shouldSkipFuzzerForPathWhenMatchingExtension() {
        FuzzingData data = FuzzingData.builder()
                .skippedFuzzersForPath(List.of("BypassAuthentication", "RemoveAuthHeaders"))
                .build();

        Assertions.assertThat(data.shouldSkipFuzzerForPath("BypassAuthenticationFuzzer")).isTrue();
        Assertions.assertThat(data.shouldSkipFuzzerForPath("RemoveAuthHeadersFuzzer")).isTrue();
    }

    @Test
    void shouldNotSkipFuzzerForPathWhenNoMatch() {
        FuzzingData data = FuzzingData.builder()
                .skippedFuzzersForPath(List.of("BypassAuthentication"))
                .build();

        Assertions.assertThat(data.shouldSkipFuzzerForPath("HappyPathFuzzer")).isFalse();
    }

    @Test
    void shouldNotSkipFuzzerForPathWhenEmptyList() {
        FuzzingData data = FuzzingData.builder()
                .skippedFuzzersForPath(Collections.emptyList())
                .build();

        Assertions.assertThat(data.shouldSkipFuzzerForPath("BypassAuthenticationFuzzer")).isFalse();
    }

    @Test
    void shouldSkipFuzzerForPathCaseInsensitive() {
        FuzzingData data = FuzzingData.builder()
                .skippedFuzzersForPath(List.of("bypassauthentication"))
                .build();

        Assertions.assertThat(data.shouldSkipFuzzerForPath("BypassAuthenticationFuzzer")).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"Dog,false", "Base,true", "inline_body,true", "BaseAlias,true", "DogAlias,false"})
    void shouldReadFieldFlagsOfMappedSiblingsOnlyWhenTheBaseIsPolymorphic(String root, boolean siblingsIncluded) {
        Schema<?> base = new ObjectSchema().addProperty("kind", new StringSchema());
        base.setDiscriminator(new Discriminator().propertyName("kind")
                .mapping("base", "#/components/schemas/Base")
                .mapping("cat", "#/components/schemas/Cat").mapping("dog", "#/components/schemas/Dog"));
        Schema<?> cat = subtypeOfBase(new StringSchema().readOnly(true));
        Schema<?> dog = subtypeOfBase(new StringSchema());
        Schema<?> inline = subtypeOfBase(new StringSchema());
        Map<String, Schema> schemas = Map.of("Base", base, "Cat", cat, "Dog", dog, "inline_body", inline,
                "BaseAlias", aliasOf("Base"), "DogAlias", aliasOf("Dog"));
        FuzzingData data = FuzzingData.builder().schemaMap(schemas).reqSchema(schemas.get(root)).reqSchemaName(root)
                .requestPropertyTypes(Map.of("kind", new StringSchema(), "status", new StringSchema()))
                .selfReferenceDepth(2).payload("{\"kind\":\"dog\",\"status\":\"ok\"}").build();

        Assertions.assertThat(data.getAllFieldsAsCatsFields().stream().filter(field -> "status".equals(field.getName())))
                .isNotEmpty().extracting(CatsField::isReadOnly).satisfies(readOnly ->
                        Assertions.assertThat(readOnly.contains(true)).isEqualTo(siblingsIncluded));
    }

    private static Schema<?> aliasOf(String schemaName) {
        Schema<?> alias = new Schema<>();
        alias.setAllOf(List.of(new Schema<>().$ref("#/components/schemas/" + schemaName)));
        return alias;
    }

    private static Schema<?> subtypeOfBase(Schema<?> status) {
        Schema<?> subtype = new Schema<>();
        subtype.setAllOf(List.of(new Schema<>().$ref("#/components/schemas/Base"), new ObjectSchema().addProperty("status", status)));
        return subtype;
    }

    @Test
    void shouldCollectFieldsFromCyclicDiscriminatorAndAllOfWithProperties() {
        Schema<?> baseSchema = new Schema<>().addProperty("session", new Schema<>().type("string"));
        Discriminator discriminator = new Discriminator()
                .propertyName("method")
                .mapping("confirm", "#/components/schemas/ChildInvocation");
        baseSchema.setDiscriminator(discriminator);

        Schema<?> childSchema = new Schema<>()
                .addProperty("method", new Schema<>().type("string"))
                .addProperty("params", new Schema<>().type("string"));
        childSchema.setAllOf(List.of(new Schema<>().$ref("#/components/schemas/BaseInvocation")));
        childSchema.setDiscriminator(discriminator);

        FuzzingData data = FuzzingData.builder()
                .reqSchema(childSchema)
                .schemaMap(Map.of("BaseInvocation", baseSchema, "ChildInvocation", childSchema))
                .requestPropertyTypes(Map.of(
                        "session", new Schema<>().type("string"),
                        "method", new Schema<>().type("string"),
                        "params", new Schema<>().type("string")))
                .includeFieldTypes(List.of())
                .skipFieldTypes(List.of())
                .includeFieldFormats(List.of())
                .skipFieldFormats(List.of())
                .skippedFieldsForAllFuzzers(List.of())
                .selfReferenceDepth(2)
                .build();

        List<String> fieldNames = data.getAllFieldsAsCatsFields().stream().map(CatsField::getName).toList();
        Assertions.assertThat(fieldNames).containsExactlyInAnyOrder("session", "method", "params");
    }
    @Test
    void shouldReturnOnlyGeneratedFieldsFromCyclicAndNestedSchemas() {
        Schema<?> node = new ObjectSchema()
                .addProperty("name", new StringSchema())
                .addProperty("child", new Schema<>().$ref("#/components/schemas/Node"))
                .addProperty("other", new Schema<>().$ref("#/components/schemas/Other"));
        Schema<?> other = new ObjectSchema().addProperty("value", new StringSchema());
        Map<String, Schema> generated = Map.of(
                "name", new StringSchema(),
                "child", node,
                "child#name", new StringSchema(),
                "child#child", node,
                "other", other);
        FuzzingData data = FuzzingData.builder()
                .reqSchema(node)
                .schemaMap(Map.of("Node", node, "Other", other))
                .requestPropertyTypes(generated)
                .includeFieldTypes(List.of())
                .skipFieldTypes(List.of())
                .includeFieldFormats(List.of())
                .skipFieldFormats(List.of())
                .skippedFieldsForAllFuzzers(List.of())
                .selfReferenceDepth(4)
                .build();

        List<String> fieldNames = data.getAllFieldsAsCatsFields().stream().map(CatsField::getName).toList();
        Assertions.assertThat(fieldNames).containsExactlyInAnyOrder("name", "child", "child#name", "child#child", "other");
    }
}
