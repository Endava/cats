package com.endava.cats.generator.format.api;

import com.endava.cats.util.CatsModelUtils;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * A subclass of {@link DataFormat} that represents a valid data format.
 */
@Singleton
public class ValidDataFormat extends DataFormat<ValidDataFormatGenerator> {
    private static final int MAX_CACHED_PATTERNS = 512;
    private final Map<String, Pattern> patternCache = new ConcurrentHashMap<>();

    /**
     * Injects an {@link Instance} of {@link ValidDataFormatGenerator} into the constructor.
     *
     * @param generators An {@link Instance} of {@link ValidDataFormatGenerator}
     */
    @Inject
    public ValidDataFormat(Instance<ValidDataFormatGenerator> generators) {
        super(generators);
    }

    /**
     * Generates data for the given schema and property name. If no suitable generator is found, it uses a {@link VoidGenerator}.
     * When the schema defines a {@code pattern}, verifies that the generated value satisfies the regex using
     * ECMA-262 / JSON Schema substring semantics ({@link java.util.regex.Matcher#find()}); otherwise returns {@code null}
     * so callers fall back to pattern-driven string generation.
     *
     * @param schema       The schema for the property
     * @param propertyName The name of the property
     * @return The generated data, or {@code null} if no format generator matches the schema pattern
     */
    public Object generate(Schema<?> schema, String propertyName) {
        Object generated = super.getGenerators(schema, propertyName)
                .stream()
                .findFirst()
                .orElse(new VoidGenerator())
                .generate(schema);
        if (generated != null && schema != null && schema.getPattern() != null) {
            try {
                if (!compilePattern(schema.getPattern()).matcher(String.valueOf(generated)).find()) {
                    return null;
                }
            } catch (RuntimeException _) {
                // ignore invalid regex
            }
        }
        return generated;
    }

    /**
     * Attempts to generate a format-valid value of the exact requested length using registered
     * {@link ValidDataFormatGenerator} beans (such as currency or country code generators).
     *
     * @param schema       the property schema
     * @param propertyName optional explicit property name (falls back to {@code x-cats-field-name})
     * @param exactLength  the required exact string length
     * @return a generated string matching {@code exactLength} and {@code schema.getPattern()}, or empty
     */
    public Optional<String> generateExactLength(Schema<?> schema, String propertyName, int exactLength) {
        if (schema == null || exactLength <= 0) {
            return Optional.empty();
        }
        String resolvedName = resolvePropertyName(schema, propertyName);
        if (StringUtils.isBlank(resolvedName) && StringUtils.isBlank(schema.getFormat())) {
            return Optional.empty();
        }
        Schema<?> exactLengthSchema = copyWithExactLength(schema, exactLength);
        Object generated = generate(exactLengthSchema, resolvedName);
        if (generated == null) {
            return Optional.empty();
        }
        String candidate = String.valueOf(generated);
        if (candidate.length() != exactLength || !matchesFullPattern(candidate, schema.getPattern())) {
            return Optional.empty();
        }
        return Optional.of(candidate);
    }

    private static String resolvePropertyName(Schema<?> schema, String propertyName) {
        if (StringUtils.isNotBlank(propertyName)) {
            return propertyName;
        }
        if (schema.getExtensions() == null) {
            return "";
        }
        Object extName = schema.getExtensions().get(CatsModelUtils.X_CATS_FIELD_NAME);
        return extName == null ? "" : extName.toString();
    }

    private static Schema<?> copyWithExactLength(Schema<?> schema, int exactLength) {
        Schema<?> copy = new Schema<>();
        copy.setType(schema.getType());
        copy.setFormat(schema.getFormat());
        copy.setPattern(schema.getPattern());
        copy.setMinLength(exactLength);
        copy.setMaxLength(exactLength);
        copy.setExtensions(schema.getExtensions());
        return copy;
    }

    private boolean matchesFullPattern(String candidate, String pattern) {
        if (StringUtils.isBlank(pattern)) {
            return true;
        }
        try {
            return compilePattern(pattern).matcher(candidate).matches();
        } catch (RuntimeException _) {
            return false;
        }
    }

    private Pattern compilePattern(String regex) {
        if (patternCache.size() >= MAX_CACHED_PATTERNS) {
            patternCache.clear();
        }
        return patternCache.computeIfAbsent(regex, Pattern::compile);
    }
}
