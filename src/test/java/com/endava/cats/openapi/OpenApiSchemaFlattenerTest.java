package com.endava.cats.openapi;

import com.endava.cats.openapi.OpenApiSchemaFlattener.FlattenedObjectSchema;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class OpenApiSchemaFlattenerTest {

    @Test
    @SuppressWarnings("rawtypes")
    void shouldFlattenAllOfRefsHandleCyclesAndDetectClosedOrTypedMapPostures() {
        Schema<?> base = new Schema<>().type("object")
                .required(List.of("id"))
                .additionalProperties(false)
                .addProperty("id", new Schema<>().type("string"));
        Schema<?> child = new Schema<>()
                .allOf(List.of(
                        new Schema<>().$ref("#/components/schemas/Base"),
                        new Schema<>().type("object")
                                .required(List.of("name"))
                                .addProperty("name", new Schema<>().type("string"))));
        Schema<?> cyclic = new Schema<>().type("object").addProperty("self", new Schema<>().type("string"));
        cyclic.setAllOf(List.of(cyclic));
        Schema<?> dict = new Schema<>().type("object")
                .addProperty("key", new Schema<>().type("string"))
                .additionalProperties(new Schema<>().type("string"));

        Map<String, Schema> components = Map.of("Base", base, "Child", child, "Cyclic", cyclic, "Dict", dict);

        FlattenedObjectSchema flattenedChild = OpenApiSchemaFlattener.flatten(child, components);
        Assertions.assertThat(flattenedChild.properties()).containsOnlyKeys("id", "name");
        Assertions.assertThat(flattenedChild.required()).containsExactlyInAnyOrder("id", "name");
        Assertions.assertThat(flattenedChild.isClosed()).isTrue();
        Assertions.assertThat(flattenedChild.isTypedMap()).isFalse();

        FlattenedObjectSchema flattenedCycle = OpenApiSchemaFlattener.flatten(cyclic, components);
        Assertions.assertThat(flattenedCycle.properties()).containsOnlyKeys("self");
        Assertions.assertThat(flattenedCycle.isClosed()).isFalse();

        FlattenedObjectSchema flattenedDict = OpenApiSchemaFlattener.flatten(dict, components);
        Assertions.assertThat(flattenedDict.isTypedMap()).isTrue();

        FlattenedObjectSchema flattenedNull = OpenApiSchemaFlattener.flatten(null, components);
        Assertions.assertThat(flattenedNull.properties()).isEmpty();
    }
}
