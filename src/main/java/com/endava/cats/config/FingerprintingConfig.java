package com.endava.cats.config;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Immutable user-defined fingerprinting extensions loaded from the {@code fingerprinting:} section of {@code cats.yml}.
 * Allows teams to adapt CATS error fingerprinting to proprietary frameworks, internal identifier formats, custom JSON
 * metadata fields, and catch-all error codes without modifying CATS.
 */
public final class FingerprintingConfig {
    public static final String DEFAULT_MASK_REPLACEMENT = "HASH";
    public static final FingerprintingConfig EMPTY = new FingerprintingConfig(List.of(), List.of(), Set.of(), Set.of());

    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^A-Za-z0-9]");
    private static final Pattern NAMESPACE = Pattern.compile(".*[.$:\\\\/]");

    private final List<MaskRule> masks;
    private final List<String> libraryFrames;
    private final Set<String> ignoreFields;
    private final Set<String> genericCodes;

    private final Set<String> maskReplacements;
    private final List<String> normalizedLibraryFrames;
    private final Set<String> normalizedIgnoreFields;
    private final Set<String> normalizedGenericCodes;
    private final List<String> genericProblemTypePrefixes;

    public FingerprintingConfig(
            List<MaskRule> masks,
            List<String> libraryFrames,
            Set<String> ignoreFields,
            Set<String> genericCodes) {
        this.masks = masks == null ? List.of() : List.copyOf(masks);
        this.libraryFrames = libraryFrames == null ? List.of() : List.copyOf(libraryFrames);
        this.ignoreFields = copyOrderedSet(ignoreFields);
        this.genericCodes = copyOrderedSet(genericCodes);

        this.maskReplacements = this.masks.stream().map(MaskRule::replacement).collect(Collectors.toUnmodifiableSet());
        this.normalizedLibraryFrames = this.libraryFrames.stream().map(entry -> entry.replace('\\', '/')).toList();
        this.normalizedIgnoreFields = this.ignoreFields.stream().map(FingerprintingConfig::normalizeFieldKey)
                .collect(Collectors.toUnmodifiableSet());
        this.normalizedGenericCodes = this.genericCodes.stream()
                .filter(entry -> !isUriEntry(entry))
                .flatMap(entry -> Stream.of(normalizeCode(entry), normalizeCode(simpleName(entry))))
                .filter(code -> !code.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        this.genericProblemTypePrefixes = this.genericCodes.stream()
                .filter(FingerprintingConfig::isUriEntry)
                .map(entry -> entry.toLowerCase(Locale.ROOT))
                .toList();
    }

    /**
     * A compiled regex mask rule replacing matching substrings with a stable placeholder.
     *
     * @param patternText     original regex string from configuration
     * @param compiledPattern pre-compiled pattern
     * @param replacement     literal placeholder inserted in place of matches
     */
    public record MaskRule(String patternText, Pattern compiledPattern, String replacement) {
        public MaskRule {
            Objects.requireNonNull(patternText, "patternText must not be null");
            Objects.requireNonNull(compiledPattern, "compiledPattern must not be null");
            replacement = (replacement == null || replacement.isBlank()) ? DEFAULT_MASK_REPLACEMENT : replacement.strip();
        }

        public String apply(String text) {
            return compiledPattern.matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof MaskRule rule
                    && patternText.equals(rule.patternText)
                    && replacement.equals(rule.replacement);
        }

        @Override
        public int hashCode() {
            return Objects.hash(patternText, replacement);
        }
    }

    public List<MaskRule> masks() {
        return masks;
    }

    public List<String> libraryFrames() {
        return libraryFrames;
    }

    public Set<String> ignoreFields() {
        return ignoreFields;
    }

    public Set<String> genericCodes() {
        return genericCodes;
    }

    public boolean isEmpty() {
        return masks.isEmpty() && libraryFrames.isEmpty() && ignoreFields.isEmpty() && genericCodes.isEmpty();
    }

    public String applyMasks(String text) {
        if (masks.isEmpty() || text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        for (MaskRule rule : masks) {
            result = rule.apply(result);
        }
        return result;
    }

    public boolean isCustomReplacement(String value) {
        return !maskReplacements.isEmpty() && value != null && maskReplacements.contains(value);
    }

    public boolean isLibraryFrame(String location) {
        if (normalizedLibraryFrames.isEmpty() || location == null || location.isEmpty()) {
            return false;
        }
        int at = location.indexOf('@');
        String function;
        String file;
        if (at >= 0) {
            function = location.substring(0, at);
            file = location.substring(at + 1).replace('\\', '/');
        } else if (location.contains("/") || location.contains("\\")) {
            function = "";
            file = location.replace('\\', '/');
        } else {
            function = location;
            file = location;
        }
        String fileLower = file.toLowerCase(Locale.ROOT);
        return normalizedLibraryFrames.stream().anyMatch(entry -> matchesLibraryFrame(entry, function, fileLower));
    }

    public boolean isIgnoredField(String fieldName) {
        return !normalizedIgnoreFields.isEmpty() && fieldName != null
                && normalizedIgnoreFields.contains(normalizeFieldKey(fieldName));
    }

    public boolean isGenericCode(String value) {
        if ((normalizedGenericCodes.isEmpty() && genericProblemTypePrefixes.isEmpty()) || value == null || value.isBlank()) {
            return false;
        }
        if (isUriEntry(value) && isGenericProblemType(value)) {
            return true;
        }
        return normalizedGenericCodes.contains(normalizeCode(value))
                || normalizedGenericCodes.contains(normalizeCode(simpleName(value)));
    }

    public boolean isGenericProblemType(String uri) {
        if (genericProblemTypePrefixes.isEmpty() || uri == null || uri.isBlank()) {
            return false;
        }
        String lower = uri.toLowerCase(Locale.ROOT);
        return genericProblemTypePrefixes.stream().anyMatch(prefix -> matchesUriPrefix(lower, prefix));
    }

    private static boolean matchesUriPrefix(String uri, String prefix) {
        if (!uri.startsWith(prefix)) {
            return false;
        }
        if (uri.length() == prefix.length() || prefix.endsWith("/") || prefix.endsWith(":")) {
            return true;
        }
        char next = uri.charAt(prefix.length());
        return next == '/' || next == '?' || next == '#' || next == ':';
    }

    private static boolean matchesLibraryFrame(String entry, String function, String fileLower) {
        String entryLower = entry.toLowerCase(Locale.ROOT);
        if (entry.contains("/")) {
            return fileLower.contains(entryLower);
        }
        return matchesPrefixWithBoundary(function, entry)
                || fileLower.equals(entryLower)
                || fileLower.endsWith("/" + entryLower);
    }

    private static boolean matchesPrefixWithBoundary(String target, String prefix) {
        if (!target.startsWith(prefix)) {
            return false;
        }
        if (target.length() == prefix.length()) {
            return true;
        }
        char lastPrefixChar = prefix.charAt(prefix.length() - 1);
        if (isBoundaryChar(lastPrefixChar)) {
            return true;
        }
        return isBoundaryChar(target.charAt(prefix.length()));
    }

    private static boolean isBoundaryChar(char ch) {
        return ch == '.' || ch == ':' || ch == '/' || ch == '$' || ch == '<' || ch == '#';
    }

    private static String normalizeFieldKey(String key) {
        return key.replace("-", "").replace("_", "").toLowerCase(Locale.ROOT);
    }

    private static String normalizeCode(String value) {
        return NON_ALPHANUMERIC.matcher(value).replaceAll("").toUpperCase(Locale.ROOT);
    }

    private static String simpleName(String value) {
        return NAMESPACE.matcher(value).replaceFirst("");
    }

    private static boolean isUriEntry(String entry) {
        String lower = entry.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("urn:");
    }

    private static Set<String> copyOrderedSet(Set<String> source) {
        if (source == null || source.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(source));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof FingerprintingConfig that
                && masks.equals(that.masks)
                && libraryFrames.equals(that.libraryFrames)
                && ignoreFields.equals(that.ignoreFields)
                && genericCodes.equals(that.genericCodes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(masks, libraryFrames, ignoreFields, genericCodes);
    }

    @Override
    public String toString() {
        return "FingerprintingConfig[masks=%d, libraryFrames=%d, ignoreFields=%d, genericCodes=%d]"
                .formatted(masks.size(), libraryFrames.size(), ignoreFields.size(), genericCodes.size());
    }
}
