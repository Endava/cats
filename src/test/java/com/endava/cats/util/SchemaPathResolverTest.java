package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

@QuarkusTest
@SuppressWarnings("rawtypes")
class SchemaPathResolverTest {
    private static final Map<String, Schema> SCHEMAS = Map.of(
            "Order", new Schema<>().type("object")
                    .addProperty("items", new Schema<>().type("array").items(new Schema<>().type("array").items(ref("Item"))))
                    .addProperty("labels", new Schema<>().type("object").additionalProperties(new Schema<>().type("boolean")))
                    .addProperty("open", new Schema<>().type("object").additionalProperties(true))
                    .addProperty("self", ref("Order")),
            "Item", new Schema<>().allOf(List.of(ref("Base"))).oneOf(List.of(
                    object("kind", "integer").addProperty("only", new Schema<>().type("number")), object("kind", "string"))),
            "Base", object("id", "string"));

    private final SchemaPathResolver resolver = new SchemaPathResolver(SCHEMAS);

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "items#id,string,1", "self#self#items#id,string,1", "items#kind,-,2", "items#only,number,1", "labels#any,boolean,0",
            "open#any,-,0", "missing#id,-,0", "items#id#x,-,0"})
    void shouldFindFieldsOfReferencedComposedAndRepeatedSchemas(String path, String unambiguousType, int candidates) {
        Schema<?> root = ref("Order");

        Assertions.assertThat(resolver.findUnambiguous(root, path).map(Schema::getType).orElse(null)).isEqualTo(unambiguousType);
        Assertions.assertThat(resolver.findAll(root, path)).hasSize(candidates);
    }

    @Test
    void shouldAcceptMissingSchemasAndPaths() {
        Assertions.assertThat(resolver.findAll(null, "id")).isEmpty();
        Assertions.assertThat(resolver.findAll(ref("Base"), "")).containsExactly(SCHEMAS.get("Base"));
        Assertions.assertThat(resolver.findUnambiguous(null, "id")).isEmpty();
        Assertions.assertThat(resolver.findUnambiguous(ref("Base"), "")).isEmpty();
        Assertions.assertThat(resolver.unwrapArrayItems(null)).isNull();
    }

    private static Schema<?> ref(String name) {
        return new Schema<>().$ref("#/components/schemas/" + name);
    }

    private static Schema<?> object(String property, String type) {
        return new Schema<>().type("object").addProperty(property, new Schema<>().type(type));
    }
}
