package com.endava.cats.fuzzer.fields;

import com.endava.cats.model.PayloadFormat;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class RequiredOnlyPayloadGeneratorTest {

    @Test
    void shouldPreserveFormMultipartLeavesAndUniqueArrayMinItems() {
        RequiredOnlyPayloadGenerator.GenerationContext multipartCtx = new RequiredOnlyPayloadGenerator.GenerationContext(
                "/upload", true, null,
                Map.of("meta", new Schema<>().type("string").example("ok")),
                Map.of(), true, PayloadFormat.MULTIPART);

        String formWithEmptyNestedAndNulls = "{\"requiredGroup\":{\"emptyArr\":[null],\"nested\":{\"leaf\":\"val\"}},\"meta\":\"x\"}";
        String retained = RequiredOnlyPayloadGenerator.generate(
                formWithEmptyNestedAndNulls, List.of("requiredGroup"), multipartCtx);
        Assertions.assertThat(retained).contains("requiredGroup").contains("leaf");

        String formWithOnlyEmptyRequiredObj = "{\"requiredGroup\":{\"empty\":null},\"meta\":\"fallback\"}";
        String withFallback = RequiredOnlyPayloadGenerator.generate(
                formWithOnlyEmptyRequiredObj, List.of("requiredGroup"), multipartCtx);
        Assertions.assertThat(withFallback).contains("requiredGroup").contains("meta");

        Schema<?> itemSchema = new Schema<>().type("object")
                .addProperty("id", new Schema<>().type("string"))
                .addProperty("tag", new Schema<>().type("string"));
        Schema<?> arraySchema = new Schema<>().type("array")
                .items(itemSchema)
                .uniqueItems(true)
                .minItems(2);
        Schema<?> rootSchema = new Schema<>().type("object")
                .addProperty("items", arraySchema);
        RequiredOnlyPayloadGenerator.GenerationContext uniqueCtx = new RequiredOnlyPayloadGenerator.GenerationContext(
                "/items", true, rootSchema, Map.of(), Map.of(), true, PayloadFormat.JSON);

        String dupAfterStrip = "{\"items\":[{\"id\":\"1\",\"tag\":\"a\"},{\"id\":\"1\",\"tag\":\"b\"}]}";
        String uniqueResult = RequiredOnlyPayloadGenerator.generate(
                dupAfterStrip, List.of("items", "items#id"), uniqueCtx);
        Assertions.assertThat(uniqueResult).contains("\"tag\":\"a\"").contains("\"tag\":\"b\"");

        String blankKeyPayload = "{\" \":\"keep\",\"id\":\"drop\",\"name\":\"alice\"}";
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generate(blankKeyPayload, List.of(), "/users", true))
                .contains("\" \":\"keep\"").contains("\"name\":\"alice\"").doesNotContain("\"id\"");
    }
}
