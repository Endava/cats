package com.endava.cats.context;

import com.endava.cats.openapi.DiscriminatorMappings;
import io.swagger.v3.oas.models.media.Discriminator;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Discriminators recorded while generating payloads, together with the values seen for each discriminator property path.
 * Lookups derived from them are cached and discarded whenever a new discriminator or property path is recorded.
 */
final class DiscriminatorRegistry {
    private final Set<Discriminator> discriminators = new HashSet<>();
    private final Map<String, Set<Object>> valuesByPath = new HashMap<>();
    private final Map<String, List<Discriminator>> mappedByProperty = new HashMap<>();
    private final Map<SchemaLookup, String> valueMappedToSchema = new HashMap<>();
    private final Map<SchemaLookup, String> valueContainedInSchemaName = new HashMap<>();
    private final AtomicLong pathsVersion = new AtomicLong();
    private Set<String> pathsSnapshot = Set.of();

    private record SchemaLookup(String propertyName, String schemaName) {
    }

    synchronized Set<Object> register(String path, Discriminator discriminator) {
        Set<Object> values = valuesByPath.get(path);
        if (values == null) {
            values = new HashSet<>();
            valuesByPath.put(path, values);
            pathsChanged();
        }
        if (discriminators.add(discriminator)) {
            clearLookups();
        }
        return values;
    }

    synchronized void clear() {
        discriminators.clear();
        valuesByPath.clear();
        clearLookups();
        pathsChanged();
    }

    Set<Discriminator> discriminators() {
        return discriminators;
    }

    Map<String, Set<Object>> valuesByPath() {
        return valuesByPath;
    }

    long pathsVersion() {
        return pathsVersion.get();
    }

    synchronized Set<String> paths() {
        Set<String> snapshot = pathsSnapshot;
        if (snapshot == null) {
            snapshot = Set.copyOf(valuesByPath.keySet());
            pathsSnapshot = snapshot;
        }
        return snapshot;
    }

    synchronized String valueMappedToSchema(String propertyName, String schemaName) {
        return valueMappedToSchema.computeIfAbsent(new SchemaLookup(propertyName, schemaName),
                _ -> DiscriminatorMappings.valueMappedToSchema(mappedTo(propertyName), schemaName).orElse(""));
    }

    synchronized String valueContainedInSchemaName(String propertyName, String schemaName) {
        return valueContainedInSchemaName.computeIfAbsent(new SchemaLookup(propertyName, schemaName),
                _ -> DiscriminatorMappings.valueContainedInSchemaName(mappedTo(propertyName), schemaName).orElse(""));
    }

    private List<Discriminator> mappedTo(String propertyName) {
        return mappedByProperty.computeIfAbsent(propertyName, name -> discriminators.stream()
                .filter(discriminator -> DiscriminatorMappings.mapsProperty(discriminator, name))
                .toList());
    }

    private void clearLookups() {
        mappedByProperty.clear();
        valueMappedToSchema.clear();
        valueContainedInSchemaName.clear();
    }

    private void pathsChanged() {
        pathsSnapshot = null;
        pathsVersion.incrementAndGet();
    }
}
