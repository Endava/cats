package com.endava.cats.generator.format.api;

import com.endava.cats.dsl.impl.ShorthandFunctionParser;
import com.endava.cats.util.CatsModelUtils;
import io.quarkus.runtime.Startup;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A subclass of {@link DataFormat} that represents a valid data format.
 */
@Startup
@Singleton
public class ValidDataFormat extends DataFormat<ValidDataFormatGenerator> {
    private static final int MAX_CACHED_PATTERNS = 512;
    private static final Pattern FORMAT_TOKEN_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9_-]*");
    private final Map<String, Pattern> patternCache = new ConcurrentHashMap<>();
    private final AtomicReference<Map<String, FormatBinding>> shorthandIndex = new AtomicReference<>();

    private record FormatBinding(ValidDataFormatGenerator generator, String canonicalFormat) {
    }

    /**
     * Injects an {@link Instance} of {@link ValidDataFormatGenerator} into the constructor.
     *
     * @param generators An {@link Instance} of {@link ValidDataFormatGenerator}
     */
    @Inject
    public ValidDataFormat(Instance<ValidDataFormatGenerator> generators) {
        super(generators);
    }

    @PostConstruct
    void registerShorthandResolver() {
        ShorthandFunctionParser.registerFormatResolver(this::generateByFormatName);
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
        return adaptValueToPattern(schema, generated);
    }

    private Object adaptValueToPattern(Schema<?> schema, Object generated) {
        if (generated == null || schema == null || schema.getPattern() == null) {
            return generated;
        }
        try {
            Pattern compiled = compilePattern(schema.getPattern());
            String text = String.valueOf(generated);
            if (compiled.matcher(text).find()) {
                return generated;
            }
            if (generated instanceof String str) {
                for (String candidate : List.of(str.toUpperCase(Locale.ROOT), str.toLowerCase(Locale.ROOT))) {
                    if (compiled.matcher(candidate).find() && CatsModelUtils.isValueMatchingFormat(schema, candidate)) {
                        return candidate;
                    }
                }
            }
            return null;
        } catch (PatternSyntaxException _) {
            return generated;
        }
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
        return candidate.length() == exactLength ? Optional.of(candidate) : Optional.empty();
    }

    /**
     * Generates a valid value by OpenAPI format name or generator shorthand alias (e.g. {@code cardnumber},
     * {@code card-number}, {@code iban}, {@code bic}). Matching is case- and punctuation-insensitive via
     * {@link PropertySanitizer#sanitize(String)}.
     *
     * @param formatName the requested format or shorthand alias
     * @return a generated string value, or empty if no registered generator matches or produces a value
     */
    public Optional<String> generateByFormatName(String formatName) {
        if (StringUtils.isBlank(formatName)) {
            return Optional.empty();
        }
        String trimmed = formatName.trim();
        if (!FORMAT_TOKEN_PATTERN.matcher(trimmed).matches()) {
            return Optional.empty();
        }
        String key = PropertySanitizer.sanitize(trimmed);
        FormatBinding binding = getOrBuildShorthandIndex().get(key);
        if (binding == null) {
            return Optional.empty();
        }
        Schema<?> schema = new Schema<>().type("string").format(binding.canonicalFormat());
        return formatGeneratedValue(binding.generator().generate(schema));
    }

    /**
     * Returns all sanitized shorthand format keys automatically registered from CDI {@link ValidDataFormatGenerator} beans.
     *
     * @return unmodifiable set of registered sanitized format keys
     */
    public Set<String> getRegisteredShorthandFormats() {
        return getOrBuildShorthandIndex().keySet();
    }

    private Map<String, FormatBinding> getOrBuildShorthandIndex() {
        Map<String, FormatBinding> existing = shorthandIndex.get();
        if (existing != null) {
            return existing;
        }
        Map<String, FormatBinding> built = buildShorthandIndex();
        return shorthandIndex.compareAndSet(null, built) ? built : shorthandIndex.get();
    }

    private Map<String, FormatBinding> buildShorthandIndex() {
        if (generators == null) {
            return Map.of();
        }
        Map<String, FormatBinding> index = new LinkedHashMap<>();
        generators.stream()
                .sorted(Comparator.comparing(g -> g.getClass().getSimpleName()))
                .forEach(generator -> indexGeneratorFormats(generator, index));
        return Map.copyOf(index);
    }

    private static void indexGeneratorFormats(ValidDataFormatGenerator generator, Map<String, FormatBinding> index) {
        List<String> formats = generator instanceof OpenAPIFormat openApiFormat && openApiFormat.matchingFormats() != null
                ? openApiFormat.matchingFormats() : List.of();
        String defaultFormat = formats.isEmpty() ? "" : formats.getFirst();
        formats.stream()
                .filter(StringUtils::isNotBlank)
                .forEach(fmt -> indexAlias(fmt, fmt, generator, index));
        List<String> aliases = Optional.ofNullable(generator.shorthandAliases()).orElseGet(List::of);
        aliases.stream()
                .filter(StringUtils::isNotBlank)
                .forEach(alias -> indexAlias(alias, defaultFormat.isEmpty() ? alias : defaultFormat, generator, index));
    }

    private static void indexAlias(String alias, String canonicalFormat, ValidDataFormatGenerator generator,
                                   Map<String, FormatBinding> index) {
        String key = PropertySanitizer.sanitize(alias);
        if (!key.isEmpty()) {
            index.putIfAbsent(key, new FormatBinding(generator, canonicalFormat));
        }
    }

    private static Optional<String> formatGeneratedValue(Object generated) {
        if (generated == null) {
            return Optional.empty();
        }
        if (generated instanceof byte[] bytes) {
            return Optional.of(Base64.getEncoder().encodeToString(bytes));
        }
        return Optional.of(String.valueOf(generated));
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

    private Pattern compilePattern(String regex) {
        if (patternCache.size() >= MAX_CACHED_PATTERNS) {
            patternCache.clear();
        }
        return patternCache.computeIfAbsent(regex, Pattern::compile);
    }
}
