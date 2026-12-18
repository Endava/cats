package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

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
        Set<Schema> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Stream.concat(componentSchemas(openAPI.getComponents()), values(openAPI.getPaths()).flatMap(OpenApiRefSiblingNormalizer::pathItemSchemas))
                .forEach(schema -> normalizeTree(schema, components, visited));
    }

    private static void normalizeTree(Schema<?> schema, Map<String, Schema> components, Set<Schema> visited) {
        if (!visited.add(schema)) {
            return;
        }
        moveRefIntoAllOf(schema, components);
        children(schema).forEach(child -> normalizeTree(child, components, visited));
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

    private static Stream<Schema> children(Schema<?> schema) {
        return Stream.of(values(schema.getProperties()), values(schema.getPatternProperties()), values(schema.getDependentSchemas()),
                        list(schema.getAllOf()), list(schema.getAnyOf()), list(schema.getOneOf()), list(schema.getPrefixItems()),
                        Stream.of(schema.getItems(), schema.getNot(), schema.getIf(), schema.getThen(), schema.getElse(),
                                schema.getContains(), schema.getPropertyNames(), asSchema(schema.getAdditionalProperties()),
                                asSchema(schema.getUnevaluatedProperties())))
                .flatMap(Function.identity())
                .filter(Objects::nonNull);
    }

    private static Schema asSchema(Object value) {
        return value instanceof Schema<?> schema ? schema : null;
    }

    private static Stream<Schema> componentSchemas(Components components) {
        if (components == null) {
            return Stream.empty();
        }
        return Stream.of(values(components.getSchemas()),
                        values(components.getParameters()).flatMap(OpenApiRefSiblingNormalizer::parameterSchemas),
                        values(components.getRequestBodies()).map(RequestBody::getContent).flatMap(OpenApiRefSiblingNormalizer::contentSchemas),
                        values(components.getResponses()).flatMap(OpenApiRefSiblingNormalizer::responseSchemas),
                        values(components.getHeaders()).flatMap(OpenApiRefSiblingNormalizer::headerSchemas),
                        values(components.getPathItems()).flatMap(OpenApiRefSiblingNormalizer::pathItemSchemas))
                .flatMap(Function.identity());
    }

    private static Stream<Schema> pathItemSchemas(PathItem pathItem) {
        return Stream.concat(list(pathItem.getParameters()).flatMap(OpenApiRefSiblingNormalizer::parameterSchemas),
                pathItem.readOperations().stream().flatMap(OpenApiRefSiblingNormalizer::operationSchemas));
    }

    private static Stream<Schema> operationSchemas(Operation operation) {
        return Stream.of(list(operation.getParameters()).flatMap(OpenApiRefSiblingNormalizer::parameterSchemas),
                        Stream.ofNullable(operation.getRequestBody()).map(RequestBody::getContent).flatMap(OpenApiRefSiblingNormalizer::contentSchemas),
                        values(operation.getResponses()).flatMap(OpenApiRefSiblingNormalizer::responseSchemas),
                        values(operation.getCallbacks()).flatMap(callback -> values(callback).flatMap(OpenApiRefSiblingNormalizer::pathItemSchemas)))
                .flatMap(Function.identity());
    }

    private static Stream<Schema> parameterSchemas(Parameter parameter) {
        return Stream.concat(Stream.ofNullable(parameter.getSchema()), contentSchemas(parameter.getContent()));
    }

    private static Stream<Schema> headerSchemas(Header header) {
        return Stream.concat(Stream.ofNullable(header.getSchema()), contentSchemas(header.getContent()));
    }

    private static Stream<Schema> responseSchemas(ApiResponse response) {
        return Stream.concat(contentSchemas(response.getContent()), values(response.getHeaders()).flatMap(OpenApiRefSiblingNormalizer::headerSchemas));
    }

    private static Stream<Schema> contentSchemas(Content content) {
        return values(content).map(MediaType::getSchema).filter(Objects::nonNull);
    }

    private static <T> Stream<T> values(Map<?, T> map) {
        return map == null ? Stream.empty() : map.values().stream().filter(Objects::nonNull);
    }

    private static <T> Stream<T> list(Collection<T> collection) {
        return collection == null ? Stream.empty() : collection.stream().filter(Objects::nonNull);
    }
}
