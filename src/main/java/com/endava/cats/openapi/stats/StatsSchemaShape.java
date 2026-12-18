package com.endava.cats.openapi.stats;

import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

final class StatsSchemaShape {
    @SuppressWarnings("rawtypes")
    private final Map<String, Schema> components;

    StatsSchemaShape(OpenAPI api) {
        this.components = OpenApiUtils.getComponentSchemas(api);
    }

    List<Schema<?>> alternatives(Schema<?> root) {
        return resolve(root, schema -> Stream.concat(conjuncts(schema), choices(schema)));
    }

    List<List<Schema<?>>> surfaces(Schema<?> root) {
        List<Schema<?>> base = resolve(root, StatsSchemaShape::conjuncts);
        var variants = base.stream().flatMap(StatsSchemaShape::choices)
                .map(choice -> resolve(choice, StatsSchemaShape::conjuncts))
                .map(branch -> Stream.concat(base.stream(), branch.stream()).toList()).toList();
        return variants.isEmpty() ? List.of(base) : variants;
    }

    private List<Schema<?>> resolve(Schema<?> root, Function<Schema<?>, Stream<Schema<?>>> children) {
        if (root == null) {
            return List.of();
        }
        var pending = new ArrayDeque<Schema<?>>();
        pending.add(root);
        Set<Schema<?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Schema<?>> resolved = new ArrayList<>();
        while (!pending.isEmpty()) {
            Schema<?> schema = StatsOperations.resolve(pending.removeFirst(), Schema::get$ref, components, "schemas");
            if (seen.add(schema) && schema.get$ref() == null) {
                resolved.add(schema);
                children.apply(schema).forEach(pending::addLast);
            }
        }
        return resolved;
    }

    private static Stream<Schema<?>> conjuncts(Schema<?> schema) {
        return StatsOperations.values(schema.getAllOf()).map(child -> child);
    }

    private static Stream<Schema<?>> choices(Schema<?> schema) {
        return Stream.of(schema.getAnyOf(), schema.getOneOf()).flatMap(StatsOperations::values).map(child -> child);
    }
}
