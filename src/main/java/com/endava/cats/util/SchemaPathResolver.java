package com.endava.cats.util;

import io.swagger.v3.oas.models.media.Schema;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Finds the schemas of fields using paths such as {@code order#items#id}, following references, array items and composed schemas.
 *
 * @param schemaMap the declared schemas by name
 */
public record SchemaPathResolver(Map<String, Schema> schemaMap) {
    private static final char SEPARATOR = '#';

    private record Lookup(String propertyName, Set<Schema<?>> visited) {
        private static Lookup of(String propertyName) {
            return new Lookup(propertyName, Collections.newSetFromMap(new IdentityHashMap<>()));
        }
    }

    /**
     * Finds every schema which might apply to a field, including the ones from different {@code oneOf} and {@code anyOf} options.
     *
     * @param root the schema containing the field
     * @param path the path of the field, or blank for the root itself
     * @return the resolved schemas in the order in which they are declared
     */
    public List<Schema<?>> findAll(Schema<?> root, String path) {
        Schema<?> resolvedRoot = CatsModelUtils.resolveSchema(root, schemaMap);
        List<Schema<?>> current = resolvedRoot == null ? List.of() : List.of(resolvedRoot);
        for (String segment : segments(path)) {
            current = current.stream().flatMap(container -> declaredProperties(container, Lookup.of(segment))).toList();
        }
        return current;
    }

    /**
     * Finds the only schema which can apply to a field. Fields of maps use the schema of the map values.
     *
     * @param root the schema containing the field
     * @param path the path of the field
     * @return the schema, or empty when the field is not declared or different options declare it differently
     */
    public Optional<Schema<?>> findUnambiguous(Schema<?> root, String path) {
        Optional<Schema<?>> current = path.isEmpty() ? Optional.empty() : Optional.ofNullable(root);
        for (String segment : path.split(String.valueOf(SEPARATOR))) {
            current = current.filter(_ -> !segment.isEmpty()).flatMap(container -> unambiguousProperty(container, Lookup.of(segment)));
        }
        return current;
    }

    /**
     * Returns the schema of the items for arrays, at any level of nesting, and the resolved schema otherwise.
     *
     * @param schema the schema, possibly null
     * @return the resolved schema which is not an array with declared items, or null when it cannot be resolved
     */
    public Schema<?> unwrapArrayItems(Schema<?> schema) {
        Schema<?> current = CatsModelUtils.resolveSchema(schema, schemaMap);
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (current != null && visited.add(current) && CatsModelUtils.isArraySchema(current) && current.getItems() != null) {
            current = CatsModelUtils.resolveSchema(current.getItems(), schemaMap);
        }
        return current;
    }

    private static List<String> segments(String path) {
        return path == null ? List.of() : Stream.of(path.split(String.valueOf(SEPARATOR))).filter(segment -> !segment.isEmpty()).toList();
    }

    private Stream<Schema<?>> declaredProperties(Schema<?> container, Lookup lookup) {
        Schema<?> resolved = unwrapArrayItems(container);
        if (resolved == null || !lookup.visited().add(resolved)) {
            return Stream.empty();
        }
        Stream<Schema<?>> own = Optional.ofNullable(resolved.getProperties())
                .<Schema<?>>map(properties -> CatsModelUtils.resolveSchema(properties.get(lookup.propertyName()), schemaMap)).stream();
        Stream<Schema<?>> composed = Stream.of(resolved.getAllOf(), resolved.getOneOf(), resolved.getAnyOf()).filter(Objects::nonNull)
                .flatMap(List::stream).flatMap(branch -> declaredProperties(branch, lookup));
        return Stream.concat(own, composed);
    }

    private Optional<Schema<?>> unambiguousProperty(Schema<?> container, Lookup lookup) {
        Schema<?> resolved = unwrapArrayItems(container);
        if (resolved == null || !lookup.visited().add(resolved)) {
            return Optional.empty();
        }
        return Optional.ofNullable(resolved.getProperties()).<Schema<?>>map(properties -> properties.get(lookup.propertyName()))
                .or(() -> propertiesOf(resolved.getAllOf(), lookup).stream().findFirst())
                .or(() -> onlyOne(propertiesOf(CatsUtil.isEmpty(resolved.getOneOf()) ? resolved.getAnyOf() : resolved.getOneOf(), lookup)))
                .or(() -> resolved.getAdditionalProperties() instanceof Schema<?> values && values.getBooleanSchemaValue() == null
                        ? Optional.of(values) : Optional.empty());
    }

    private List<Schema<?>> propertiesOf(List<Schema> branches, Lookup lookup) {
        Function<Schema, Stream<Schema<?>>> property = branch -> unambiguousProperty(branch, lookup).stream();
        return branches == null ? List.of() : branches.stream().flatMap(property).toList();
    }

    private static Optional<Schema<?>> onlyOne(List<Schema<?>> candidates) {
        return candidates.isEmpty() || candidates.stream().anyMatch(candidate -> candidate != candidates.getFirst())
                ? Optional.empty() : Optional.of(candidates.getFirst());
    }
}
