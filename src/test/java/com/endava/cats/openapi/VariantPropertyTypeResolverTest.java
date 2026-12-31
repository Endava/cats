package com.endava.cats.openapi;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class VariantPropertyTypeResolverTest {

    private static VariantPropertyTypeResolver resolver(Map<String, Schema> schemaMap) {
        ExampleValueValidator validator = ExampleValueValidator.strict(schemaMap, ref -> lookup(schemaMap, ref));
        return new VariantPropertyTypeResolver(schemaMap, ref -> lookup(schemaMap, ref), validator);
    }

    private static Schema<?> lookup(Map<String, Schema> schemaMap, String ref) {
        if (ref == null) {
            return null;
        }
        String key = ref.startsWith("#/components/schemas/") ? ref.substring("#/components/schemas/".length()) : ref;
        return schemaMap.get(key);
    }

    @Test
    void shouldResolveOneOfEnumAndUnconstrainedBranchesWithoutLeakingEnum() {
        Schema<?> enumBranch = new Schema<>().type("object")
                .addProperty("mode", new Schema<>().type("string")._enum(List.of("STRICT")))
                .addProperty("code", new Schema<>().type("string")._enum(List.of("A", "B")));
        Schema<?> openBranch = new Schema<>().type("object")
                .addProperty("mode", new Schema<>().type("string")._enum(List.of("FREE")))
                .addProperty("code", new Schema<>().type("string"));
        Schema<?> root = new Schema<>().oneOf(List.of(enumBranch, openBranch));

        Map<String, Schema> base = new LinkedHashMap<>();
        base.put("code", enumBranch.getProperties().get("code"));

        Map<String, Schema> freeResolved = resolver(Map.of()).resolve(root, "{\"mode\":\"FREE\",\"code\":\"custom\"}", base);
        Assertions.assertThat(freeResolved.get("code").getEnum()).isNullOrEmpty();

        Map<String, Schema> strictResolved = resolver(Map.of()).resolve(root, "{\"mode\":\"STRICT\",\"code\":\"A\"}", base);
        Assertions.assertThat(strictResolved.get("code").getEnum()).containsExactly("A", "B");
    }

    @Test
    void shouldResolveDiscriminatorMappingAndAllOfConstraintsInsideVariant() {
        Schema<?> basePart = new Schema<>().type("object")
                .addProperty("kind", new Schema<>().type("string"))
                .addProperty("score", new Schema<>().type("integer").minimum(BigDecimal.ONE));
        Schema<?> upperPart = new Schema<>().type("object")
                .addProperty("score", new Schema<>().type("integer").maximum(BigDecimal.TEN));
        Schema<?> alpha = new Schema<>().allOf(List.of(basePart, upperPart));
        Schema<?> beta = new Schema<>().type("object")
                .addProperty("kind", new Schema<>().type("string"))
                .addProperty("score", new Schema<>().type("integer").minimum(BigDecimal.valueOf(100)).maximum(BigDecimal.valueOf(200)));

        Discriminator discriminator = new Discriminator()
                .propertyName("kind")
                .mapping(Map.of("alpha", "#/components/schemas/Alpha", "beta", "#/components/schemas/Beta"));
        Schema<?> root = new Schema<>().discriminator(discriminator)
                .oneOf(List.of(new Schema<>().$ref("#/components/schemas/Alpha"), new Schema<>().$ref("#/components/schemas/Beta")));

        Map<String, Schema> schemas = Map.of("Alpha", alpha, "Beta", beta);
        Map<String, Schema> baseTypes = new LinkedHashMap<>();
        baseTypes.put("kind", new Schema<>().type("string")._enum(List.of("alpha", "beta")));
        baseTypes.put("score", beta.getProperties().get("score"));

        Map<String, Schema> resolved = resolver(schemas).resolve(root, "{\"kind\":\"alpha\",\"score\":5}", baseTypes);
        Assertions.assertThat(resolved.get("score").getMinimum()).isEqualByComparingTo("1");
        Assertions.assertThat(resolved.get("score").getMaximum()).isEqualByComparingTo("10");
        Assertions.assertThat(resolved.get("kind").getEnum()).containsExactly("alpha", "beta");
    }

    @Test
    void shouldResolveArrayItemsOneOfAndOas31NullBranchAndCyclicRefSafely() {
        Schema<?> nullBranch = new Schema<>();
        nullBranch.setTypes(Set.of("null"));
        Schema<?> intBranch = new Schema<>().type("integer").minimum(BigDecimal.ONE).maximum(BigDecimal.valueOf(5));
        Schema<?> strBranch = new Schema<>().type("string").minLength(4);
        Schema<?> itemSchema = new Schema<>().type("object")
                .addProperty("val", new Schema<>().oneOf(List.of(nullBranch, intBranch, strBranch)));
        Schema<?> root = new Schema<>().type("object")
                .addProperty("items", new Schema<>().type("array").items(itemSchema));

        Map<String, Schema> resolvedInt = resolver(Map.of()).resolve(root, "{\"items\":[{\"val\":3}]}", Map.of());
        Assertions.assertThat(resolvedInt.get("items#val").getType()).isEqualTo("integer");
        Assertions.assertThat(resolvedInt.get("items#val").getMaximum()).isEqualByComparingTo("5");

        Map<String, Schema> resolvedStr = resolver(Map.of()).resolve(root, "{\"items\":[{\"val\":\"abcd\"}]}", Map.of());
        Assertions.assertThat(resolvedStr.get("items#val").getType()).isEqualTo("string");
        Assertions.assertThat(resolvedStr.get("items#val").getMinLength()).isEqualTo(4);

        Map<String, Schema> cyclicMap = new LinkedHashMap<>();
        Schema<?> cyclic = new Schema<>().oneOf(List.of(
                new Schema<>().$ref("#/components/schemas/Cyclic"),
                new Schema<>().type("object").addProperty("leaf", new Schema<>().type("string"))));
        cyclicMap.put("Cyclic", cyclic);
        Map<String, Schema> cyclicResolved = resolver(cyclicMap).resolve(cyclic, "{\"leaf\":\"ok\"}", Map.of());
        Assertions.assertThat(cyclicResolved.get("leaf").getType()).isEqualTo("string");
    }

    @Test
    void shouldReturnBaseUnchangedWhenNoPolymorphicChoiceOrInvalidJson() {
        Schema<?> plain = new Schema<>().type("object").addProperty("name", new Schema<>().type("string"));
        Map<String, Schema> base = Map.of("name", plain.getProperties().get("name"));

        Assertions.assertThat(resolver(Map.of()).resolve(plain, "{\"name\":\"a\"}", base)).isSameAs(base);
        Assertions.assertThat(resolver(Map.of()).resolve(new Schema<>().oneOf(List.of(plain)), "not-json", base)).isSameAs(base);
        Assertions.assertThat(resolver(Map.of()).resolve(null, "{}", base)).isSameAs(base);
    }

    @Test
    void shouldHandleFreshCopyCyclicRefsAndDisjointAnyOfBranchesWithoutDegenerateBounds() {
        Schema<?> refSelf = new Schema<>().$ref("#/components/schemas/Loop");
        VariantPropertyTypeResolver freshCopyResolver = new VariantPropertyTypeResolver(
                Map.of(),
                ref -> new Schema<>().type("object").addProperty("next", new Schema<>().$ref("#/components/schemas/Loop")),
                new ExampleValueValidator(Map.of()));
        Assertions.assertThat(freshCopyResolver.resolve(refSelf, "{}", Map.of())).isEmpty();

        Schema<?> low = new Schema<>().type("object").addProperty("val",
                new Schema<>().type("integer").minimum(BigDecimal.ONE).maximum(BigDecimal.valueOf(5)));
        Schema<?> high = new Schema<>().type("object").addProperty("val",
                new Schema<>().type("integer").minimum(BigDecimal.TEN).maximum(BigDecimal.valueOf(20)));
        Schema<?> anyOfRoot = new Schema<>().anyOf(List.of(low, high));

        Map<String, Schema> resolvedHigh = resolver(Map.of()).resolve(anyOfRoot, "{\"val\":15}", Map.of());
        Assertions.assertThat(resolvedHigh.get("val").getMinimum()).isEqualByComparingTo("10");
        Assertions.assertThat(resolvedHigh.get("val").getMaximum()).isEqualByComparingTo("20");

        Map<String, Schema> resolvedLow = resolver(Map.of()).resolve(anyOfRoot, "{\"val\":3}", Map.of());
        Assertions.assertThat(resolvedLow.get("val").getMinimum()).isEqualByComparingTo("1");
        Assertions.assertThat(resolvedLow.get("val").getMaximum()).isEqualByComparingTo("5");
    }
}
