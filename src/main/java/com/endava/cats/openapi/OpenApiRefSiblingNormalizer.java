package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.media.Schema;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Rewrites OpenAPI 3.1 {@code $ref} schemas carrying assertion siblings into the equivalent
 * {@code allOf: [{$ref}]} + siblings form. In JSON Schema 2020-12, {@code $ref} is an applicator
 * evaluated alongside its siblings exactly like an {@code allOf} branch, so every consumer that already
 * understands {@code allOf} (generator, example validator, fuzzers) handles sibling constraints without
 * special cases. Annotation-only siblings ({@code description}, {@code example}, ...) are left untouched.
 */
@SuppressWarnings("rawtypes")
public final class OpenApiRefSiblingNormalizer {

    private OpenApiRefSiblingNormalizer() {
    }

    /**
     * Normalizes all {@code $ref} + assertion sibling schemas of an OpenAPI 3.1 document in place.
     * OpenAPI 3.0 and Swagger 2.0 documents are left untouched as {@code $ref} siblings are ignored there.
     *
     * @param openAPI the parsed OpenAPI document
     */
    public static void normalize(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getSpecVersion() != SpecVersion.V31) {
            return;
        }
        Map<String, Schema> components = Optional.ofNullable(openAPI.getComponents()).map(Components::getSchemas).orElse(Map.of());
        DeclaredSchemas.forEach(openAPI, schema -> moveRefIntoAllOf(schema, components));
    }

    @SuppressWarnings("unchecked")
    private static void moveRefIntoAllOf(Schema schema, Map<String, Schema> components) {
        if (schema.get$ref() == null || !CatsModelUtils.hasRefAssertionSiblings(schema)) {
            return;
        }
        inheritPrimitiveType(schema, components.get(CatsModelUtils.getSimpleRef(schema.get$ref())));
        List<Schema> allOf = new ArrayList<>();
        allOf.add(new Schema<>().$ref(schema.get$ref()));
        allOf.addAll(Optional.ofNullable(schema.getAllOf()).orElse(List.of()));
        schema.set$ref(null);
        schema.setAllOf(allOf);
    }

    /**
     * An untyped holder of a primitive target inherits the target type (already implied by the {@code allOf} branch)
     * so scalar sibling constraints such as {@code minimum} or {@code enum} are intersected with the target ones.
     */
    @SuppressWarnings("unchecked")
    private static void inheritPrimitiveType(Schema holder, Schema<?> target) {
        if (target == null || holder.getType() != null || !CatsUtil.isEmpty(holder.getTypes()) || !CatsModelUtils.isPrimitiveSchema(target)) {
            return;
        }
        holder.setType(target.getType());
        holder.setTypes(target.getTypes() == null ? null : new LinkedHashSet<>(target.getTypes()));
    }
}
