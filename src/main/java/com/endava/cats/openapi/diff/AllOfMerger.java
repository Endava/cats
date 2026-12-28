package com.endava.cats.openapi.diff;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.NumericBounds;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Combines the {@code allOf} parts of a schema, so that contracts can be compared field by field however they compose them.
 */
final class AllOfMerger {
    private AllOfMerger() {
    }

    /**
     * @param openAPI the contract declaring the schema
     * @param schema  the schema or a reference to it
     * @return the resolved schema, including everything declared by its parts, or null when it cannot be resolved
     */
    static Schema<?> merge(OpenAPI openAPI, Schema<?> schema) {
        Schema<?> resolved = SchemaFingerprinter.resolveSchema(openAPI, schema);
        if (resolved == null || CatsUtil.isEmpty(resolved.getAllOf())) {
            return resolved;
        }
        Schema<?> merged = new Schema<>();
        mergeInto(merged, openAPI, resolved, Collections.newSetFromMap(new IdentityHashMap<>()));
        return merged;
    }

    private static void mergeInto(Schema<?> merged, OpenAPI openAPI, Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> part = SchemaFingerprinter.resolveSchema(openAPI, schema);
        if (part == null || !visited.add(part)) {
            return;
        }
        addDeclaredKeywords(merged, part);
        if (part.getAllOf() != null) {
            part.getAllOf().forEach(branch -> mergeInto(merged, openAPI, branch, visited));
        }
    }

    private static void addDeclaredKeywords(Schema<?> merged, Schema<?> part) {
        copyMissing(merged, part, CatsModelUtils::getPrimaryType, Schema::setType);
        addAcceptedValues(merged, part.getEnum());
        copyMissing(merged, part, Schema::getPattern, Schema::setPattern);
        copyMissing(merged, part, Schema::getItems, Schema::setItems);
        stricter(merged.getMinLength(), part.getMinLength(), Math::max).ifPresent(merged::setMinLength);
        stricter(merged.getMaxLength(), part.getMaxLength(), Math::min).ifPresent(merged::setMaxLength);
        stricter(merged.getMinItems(), part.getMinItems(), Math::max).ifPresent(merged::setMinItems);
        stricter(merged.getMaxItems(), part.getMaxItems(), Math::min).ifPresent(merged::setMaxItems);
        addStricterBounds(merged, NumericBounds.of(part));
        if (part.getProperties() != null) {
            Map<String, Schema> properties = new LinkedHashMap<>(Optional.ofNullable(merged.getProperties()).orElse(Map.of()));
            part.getProperties().forEach((name, property) -> properties.merge(name, property,
                    (previous, next) -> previous == next ? previous : new Schema<>().allOf(List.of(previous, next))));
            merged.setProperties(properties);
        }
        if (part.getRequired() != null) {
            part.getRequired().stream().filter(field -> merged.getRequired() == null || !merged.getRequired().contains(field)).forEach(merged::addRequiredItem);
        }
    }

    private static void addStricterBounds(Schema<?> merged, NumericBounds part) {
        NumericBounds current = NumericBounds.of(merged);
        if (part.isMinStricterThan(current)) {
            merged.minimum(part.min()).exclusiveMinimum(part.minExclusive());
        }
        if (part.isMaxStricterThan(current)) {
            merged.maximum(part.max()).exclusiveMaximum(part.maxExclusive());
        }
    }

    @SuppressWarnings("unchecked")
    private static void addAcceptedValues(Schema<?> merged, List<?> values) {
        if (values != null) {
            List<?> accepted = merged.getEnum() == null ? values : merged.getEnum().stream().filter(values::contains).toList();
            ((Schema<Object>) merged).setEnum(new ArrayList<>(accepted));
        }
    }

    private static Optional<Integer> stricter(Integer current, Integer added, BinaryOperator<Integer> selector) {
        return Stream.of(Optional.ofNullable(current), Optional.ofNullable(added)).flatMap(Optional::stream).reduce(selector);
    }

    private static <T> void copyMissing(Schema<?> merged, Schema<?> part, Function<Schema<?>, T> getter, BiConsumer<Schema<?>, T> setter) {
        T value = getter.apply(part);
        if (value != null && getter.apply(merged) == null) {
            setter.accept(merged, value);
        }
    }
}
