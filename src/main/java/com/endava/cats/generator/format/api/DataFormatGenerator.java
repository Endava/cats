package com.endava.cats.generator.format.api;

import io.swagger.v3.oas.models.media.Schema;

/**
 * This interface defines an abstract class for data format generators.
 * A data format generator is responsible for generating data in a specific format.
 */
public interface DataFormatGenerator {
    /**
     * Returns a Predicate to check if the Generator applies to the given format or propertyName
     *
     * @param format       the OpenAPI format
     * @param propertyName the name of tje property
     * @return true if the Generator can be applied to the given input
     */
    boolean appliesTo(String format, String propertyName);

    /**
     * Schema-aware overload allowing format generators to disambiguate ambiguous property names
     * using schema constraints, descriptions, examples, and domain context extensions.
     *
     * @param format       the OpenAPI format
     * @param propertyName the property name or path
     * @param schema       the property schema, or {@code null} when unavailable
     * @return true if the Generator can be applied to the given schema and property
     */
    default boolean appliesTo(String format, String propertyName, Schema<?> schema) {
        return appliesTo(format, propertyName);
    }

}
