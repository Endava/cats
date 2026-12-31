package com.endava.cats.openapi;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class AdditionalPropertiesPrunerTest {

    @Test
    void shouldPruneDisallowedKeysHandlePatternPropertiesNullValuesAndCycles() {
        Schema<?> intOnly = new Schema<>().type("integer");
        Schema<?> patternAndSchemaBranch = new Schema<>()
                .addProperty("kept", new Schema<>().type("string"))
                .patternProperties(Map.of("^x-", new Schema<>().type("string")))
                .additionalProperties(intOnly);

        Schema<?> invalidPatternSchema = new Schema<>()
                .patternProperties(Map.of("[invalid", new Schema<>().type("string")))
                .additionalProperties(false);

        Schema<?> closedBoolSchema = new Schema<>();
        closedBoolSchema.setBooleanSchemaValue(false);
        Schema<?> closedBranch = new Schema<>()
                .addProperty("kept", new Schema<>().type("string"))
                .additionalProperties(closedBoolSchema);

        Schema<?> cyclic = new Schema<>();
        cyclic.setAllOf(List.of(patternAndSchemaBranch, new Schema<>().$ref("#/components/schemas/Cyclic")));
        Map<String, Schema<?>> refs = Map.of("#/components/schemas/Cyclic", cyclic);

        ExampleValueValidator validator = ExampleValueValidator.strict(Map.of());
        AdditionalPropertiesPruner pruner = new AdditionalPropertiesPruner(refs::get, validator, ExampleValueValidator.Direction.REQUEST);

        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("kept", "a");
        sample.put("x-ext", "b");
        sample.put("validInt", 7);
        sample.put("badNull", null);
        sample.put("badStr", "nope");
        sample.put("reqExtra", "keep-required");

        Map<String, Object> pruned = pruner.prune(cyclic, sample, Set.of("reqExtra"));
        Assertions.assertThat(pruned).containsKeys("kept", "x-ext", "validInt", "reqExtra")
                .doesNotContainKeys("badNull", "badStr");

        Map<String, Object> onlyAllowed = Map.of("kept", "a");
        Assertions.assertThat(pruner.prune(closedBranch, onlyAllowed, Set.of())).isSameAs(onlyAllowed);

        Map<String, Object> closedPruned = pruner.prune(closedBranch, Map.of("kept", "a", "extra", "drop"), Set.of());
        Assertions.assertThat(closedPruned).containsOnlyKeys("kept");

        Map<String, Object> invalidPatInput = Map.of("anything", "stays");
        Assertions.assertThat(pruner.prune(invalidPatternSchema, invalidPatInput, Set.of())).isSameAs(invalidPatInput);
    }
}
