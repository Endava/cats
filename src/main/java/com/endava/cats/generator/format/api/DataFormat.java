package com.endava.cats.generator.format.api;

import com.endava.cats.util.AddressDomainClassifier;
import com.endava.cats.util.CatsModelUtils;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.enterprise.inject.Instance;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.PatternSyntaxException;

/**
 * An abstract class that represents a data format.
 *
 * @param <T> The type of {@code DataFormatGenerator} associated with this data format.
 */
public abstract class DataFormat<T extends DataFormatGenerator> {

    private static final int MAX_CACHED_LOOKUPS = 4096;
    private static final Comparator<DataFormatGenerator> GENERATOR_ORDER = Comparator.comparing(generator -> generator.getClass().getName());

    private record LookupKey(String format, String propertyName, String type, int enumCount, String pattern,
                             Integer minLength, Integer maxLength, String description, String example,
                             String defaultValue, String domainContext) {
    }

    final Instance<T> generators;
    private final AtomicReference<List<T>> orderedGenerators = new AtomicReference<>();
    private final Map<LookupKey, List<T>> generatorLookupCache = new ConcurrentHashMap<>();

    /**
     * Constructs a new data format with the specified set of data format generators.
     *
     * @param generators The set of data format generators for this data format
     */
    protected DataFormat(Instance<T> generators) {
        this.generators = generators;
    }

    /**
     * Finds the data format generator that is appropriate for the given schema and property name.
     *
     * @param schema       The schema for the property
     * @param propertyName The name of the property
     * @return An optional containing the data format generator for the property, if it exists
     */
    List<T> getGenerators(Schema<?> schema, String propertyName) {
        String format = schema == null ? "" : Optional.ofNullable(schema.getFormat()).orElse("");
        String name = Optional.ofNullable(propertyName).orElse("");
        LookupKey key = buildLookupKey(format, name, schema);
        List<T> cached = generatorLookupCache.get(key);
        if (cached != null) {
            return cached;
        }
        List<T> resolved = resolveGenerators(format, name, schema);
        if (generatorLookupCache.size() >= MAX_CACHED_LOOKUPS) {
            generatorLookupCache.clear();
        }
        generatorLookupCache.put(key, resolved);
        return resolved;
    }

    private static LookupKey buildLookupKey(String format, String name, Schema<?> schema) {
        if (schema == null) {
            return new LookupKey(format, name, "", 0, "", null, null, "", "", "", "");
        }
        return new LookupKey(
                format,
                name,
                Optional.ofNullable(schema.getType()).orElse(""),
                schema.getEnum() == null ? 0 : schema.getEnum().size(),
                Optional.ofNullable(schema.getPattern()).orElse(""),
                schema.getMinLength(),
                schema.getMaxLength(),
                Optional.ofNullable(schema.getDescription()).orElse(""),
                schema.getExample() == null ? "" : String.valueOf(schema.getExample()),
                schema.getDefault() == null ? "" : String.valueOf(schema.getDefault()),
                AddressDomainClassifier.readDomainExtension(schema));
    }

    private List<T> resolveGenerators(String format, String name, Schema<?> schema) {
        List<T> matching = orderedGenerators().stream()
                .filter(generator -> generator.appliesTo(format, name, schema))
                .toList();
        if (!format.isBlank() && matching.size() > 1) {
            List<T> explicitFormatMatches = matching.stream()
                    .filter(generator -> generator.appliesTo(format, "", schema))
                    .toList();
            if (!explicitFormatMatches.isEmpty()) {
                return explicitFormatMatches;
            }
        }
        return matching;
    }

    /**
     * Returns the registered generators in a fixed order, so the first matching generator is the same in every run.
     *
     * @return the generators sorted by class name
     */
    List<T> orderedGenerators() {
        List<T> ordered = orderedGenerators.get();
        if (ordered == null) {
            ordered = generators == null ? List.of() : generators.stream().sorted(GENERATOR_ORDER).toList();
            orderedGenerators.compareAndSet(null, ordered);
            return orderedGenerators.get();
        }
        return ordered;
    }

    public static Object matchesPatternOrNull(Schema<?> schema, Object generated) {
        String text = String.valueOf(generated);
        if (matchesDeclaredPattern(schema.getPattern(), text)
                && (schema.getMaxLength() == null || text.length() <= schema.getMaxLength())) {
            return generated;
        }

        return null;
    }

    private static boolean matchesDeclaredPattern(String pattern, String value) {
        if (pattern == null) {
            return true;
        }
        try {
            return CatsModelUtils.compilePattern(pattern).matcher(value).matches();
        } catch (PatternSyntaxException _) {
            return true;
        }
    }

    public static Object matchesPatternOrNullWithCombinations(Schema<?> schema, String generated) {
        Object attempt = null;

        for (String variant : List.of(generated, generated.replace(" ", ""), generated.replace(" ", "-"))) {
            attempt = DataFormat.matchesPatternOrNull(schema, variant);
            if (attempt != null) {
                break;
            }
        }

        return attempt;
    }

    /**
     * Tries multiple generated values and returns the first one that matches the schema pattern.
     * Useful for generators that support multiple regional formats.
     *
     * @param schema     The schema to validate against
     * @param candidates List of candidate values to try
     * @return The first matching value, or null if none match
     */
    public static Object matchesPatternOrNullFromList(Schema<?> schema, List<String> candidates) {
        for (String candidate : candidates) {
            Object attempt = DataFormat.matchesPatternOrNullWithCombinations(schema, candidate);
            if (attempt != null) {
                return attempt;
            }
        }
        return null;
    }
}
