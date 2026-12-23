package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import io.swagger.v3.oas.models.media.Discriminator;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Lookups of discriminator values in the explicit {@code mapping} of OpenAPI discriminators.
 */
public final class DiscriminatorMappings {

    private DiscriminatorMappings() {
    }

    /**
     * Checks whether the discriminator has an explicit mapping for the given property name, ignoring case.
     *
     * @param discriminator the discriminator, possibly null
     * @param propertyName  the discriminator property name
     * @return true if the discriminator targets the property and declares a mapping
     */
    public static boolean mapsProperty(Discriminator discriminator, String propertyName) {
        return discriminator != null && propertyName.equalsIgnoreCase(discriminator.getPropertyName())
                && discriminator.getMapping() != null;
    }

    /**
     * Finds the first mapping key whose target schema has the given simple name, ignoring case.
     *
     * @param discriminators discriminators searched in iteration order
     * @param schemaName     the simple schema name
     * @return the discriminator value mapped to the schema, if any
     */
    public static Optional<String> valueMappedToSchema(Collection<Discriminator> discriminators, String schemaName) {
        return discriminators.stream()
                .flatMap(discriminator -> discriminator.getMapping().entrySet().stream())
                .filter(entry -> CatsModelUtils.getSimpleRef(entry.getValue()).equalsIgnoreCase(schemaName))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    /**
     * Finds the first mapping key contained in the given schema name, ignoring case.
     *
     * @param discriminators discriminators searched in iteration order
     * @param schemaName     the simple schema name
     * @return the first discriminator value that is part of the schema name, if any
     */
    public static Optional<String> valueContainedInSchemaName(Collection<Discriminator> discriminators, String schemaName) {
        return discriminators.stream()
                .flatMap(discriminator -> discriminator.getMapping().keySet().stream())
                .filter(key -> schemaName.toLowerCase(Locale.ROOT).contains(key.toLowerCase(Locale.ROOT)))
                .findFirst();
    }
}
