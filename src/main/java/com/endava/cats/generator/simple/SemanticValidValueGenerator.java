package com.endava.cats.generator.simple;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.NumericBounds;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Generates domain-rich valid values for free-text prose fields and co-varying multi-parameter
 * numeric boundary tuples while strictly honoring declared OpenAPI schema constraints.
 */
public final class SemanticValidValueGenerator {
    private static final Set<String> PROSE_FIELD_NAMES = Set.of(
            "text", "content", "body", "message", "description", "comment", "summary", "note", "notes",
            "title", "query", "sentence", "article", "document", "review", "feedback", "bio", "reason",
            "details", "prompt", "input", "caption", "excerpt", "paragraph", "subject", "search", "q",
            "memo", "remark", "remarks", "statement", "abstract");
    private static final Set<String> FREE_TEXT_FORMATS = Set.of("text", "markdown", "plain", "string");
    private static final Set<String> QUERY_FIELD_NAMES = Set.of("query", "q", "search", "filter");
    private static final Set<String> MARKUP_FIELD_NAMES = Set.of(
            "body", "content", "comment", "description", "note", "notes", "markdown",
            "article", "document", "details", "review", "feedback", "memo", "remark", "remarks");
    private static final int MAX_OBSERVED_FREE_TEXT_PROBES = 2;

    enum ProseEquivalenceClass {
        NATURAL_LANGUAGE_AND_ENTITIES(
                "This is a simple example sentence with a date 2025-01-15, a URL https://example.org/status, and a quick check. "
                        + "Their going too the store yesterday; however, its not open yet! Can you verify $19.95 and 3 items?"),
        MULTILINGUAL_UNICODE(
                "Caf\u00e9 \u00fcber r\u00e9sum\u00e9 \u2014 \u201cna\u00efve\u201d fa\u00e7ade, ma\u00f1ana, \u0141\u00f3d\u017a, "
                        + "and \u6771\u4eac (\u65e5\u672c\u8a9e) collation test with 42 items."),
        STRUCTURED_QUERY(
                "search example report status:active created>=2025-01-01 price:10..50 \"priority support\""),
        RICH_MARKUP(
                "# Summary\n\n- **Status**: approved (see [docs](https://example.org/spec))\n- `ref`: `v2.1` \u2014 ready for review.");

        private final String sample;

        ProseEquivalenceClass(String sample) {
            this.sample = sample;
        }

        String sample() {
            return sample;
        }
    }

    private SemanticValidValueGenerator() {
    }

    public static boolean isProseField(String fieldPath, Schema<?> schema) {
        if (!isUnconstrainedFreeTextSchema(schema)) {
            return false;
        }
        String leaf = normalizedLeaf(fieldPath);
        if (PROSE_FIELD_NAMES.contains(leaf)) {
            return true;
        }
        return leaf.endsWith("text") || leaf.endsWith("message") || leaf.endsWith("description")
                || leaf.endsWith("comment") || leaf.endsWith("content") || leaf.endsWith("summary")
                || leaf.endsWith("query") || leaf.endsWith("title") || leaf.endsWith("sentence");
    }

    public static boolean isUnconstrainedFreeTextSchema(Schema<?> schema) {
        if (schema == null) {
            return true;
        }
        if (!CatsModelUtils.isStringSchema(schema)) {
            return false;
        }
        if (schema.getEnum() != null && !schema.getEnum().isEmpty()) {
            return false;
        }
        if (StringUtils.isNotBlank(schema.getPattern()) || schema.getConst() != null) {
            return false;
        }
        String format = schema.getFormat();
        return StringUtils.isBlank(format) || FREE_TEXT_FORMATS.contains(format.toLowerCase(Locale.ROOT));
    }

    public static List<String> proseSamplesFor(Schema<?> schema) {
        return proseSamplesFor("", schema, List.of());
    }

    public static List<String> proseSamplesFor(String fieldName, Schema<?> schema) {
        return proseSamplesFor(fieldName, schema, List.of());
    }

    public static List<String> proseSamplesFor(String fieldName, Schema<?> schema, List<String> observedFreeText) {
        Integer minLength = schema == null ? null : schema.getMinLength();
        Integer maxLength = schema == null ? null : schema.getMaxLength();
        if (maxLength != null && maxLength < 3) {
            return List.of();
        }
        if (minLength != null && maxLength != null && minLength > maxLength) {
            return List.of();
        }
        LinkedHashSet<String> fitted = new LinkedHashSet<>();
        for (ProseEquivalenceClass proseClass : orderedProseClasses(fieldName)) {
            addFittedSample(proseClass.sample(), minLength, maxLength, fitted);
        }
        if (observedFreeText != null) {
            int addedObserved = 0;
            for (String observed : observedFreeText) {
                if (addedObserved >= MAX_OBSERVED_FREE_TEXT_PROBES) {
                    break;
                }
                if (addFittedSample(observed, minLength, maxLength, fitted)) {
                    addedObserved++;
                }
            }
        }
        return List.copyOf(fitted);
    }

    private static List<ProseEquivalenceClass> orderedProseClasses(String fieldName) {
        String leaf = normalizedLeaf(fieldName);
        if (QUERY_FIELD_NAMES.contains(leaf) || leaf.endsWith("query") || leaf.endsWith("search")) {
            return List.of(
                    ProseEquivalenceClass.STRUCTURED_QUERY,
                    ProseEquivalenceClass.NATURAL_LANGUAGE_AND_ENTITIES,
                    ProseEquivalenceClass.MULTILINGUAL_UNICODE,
                    ProseEquivalenceClass.RICH_MARKUP);
        }
        if (MARKUP_FIELD_NAMES.contains(leaf) || leaf.endsWith("description") || leaf.endsWith("comment")
                || leaf.endsWith("content") || leaf.endsWith("markdown")) {
            return List.of(
                    ProseEquivalenceClass.RICH_MARKUP,
                    ProseEquivalenceClass.NATURAL_LANGUAGE_AND_ENTITIES,
                    ProseEquivalenceClass.MULTILINGUAL_UNICODE,
                    ProseEquivalenceClass.STRUCTURED_QUERY);
        }
        return List.of(ProseEquivalenceClass.values());
    }

    private static boolean addFittedSample(String sample, Integer minLength, Integer maxLength, LinkedHashSet<String> target) {
        if (StringUtils.isBlank(sample)) {
            return false;
        }
        String adjusted = fitToLengthBounds(sample, minLength, maxLength);
        return StringUtils.isNotBlank(adjusted) && target.add(adjusted);
    }

    public static boolean isNumericSchema(Schema<?> schema) {
        return schema != null
                && (CatsModelUtils.isIntegerSchema(schema) || CatsModelUtils.isNumberSchema(schema))
                && (schema.getEnum() == null || schema.getEnum().isEmpty())
                && schema.getConst() == null;
    }

    public static List<List<Number>> coVaryingNumericTuples(List<Schema<?>> schemas) {
        return NumericOrderTypeGenerator.generateTuples(schemas);
    }

    public static Number randomDomainNumber(Schema<?> schema) {
        return NumericOrderTypeGenerator.randomDomainNumber(schema);
    }

    public static boolean matchesSchema(Object candidate, Schema<?> schema) {
        if (candidate == null) {
            return false;
        }
        if (schema == null) {
            return true;
        }
        if ((schema.getEnum() != null && !schema.getEnum().isEmpty()) || schema.getConst() != null) {
            return false;
        }
        if (CatsModelUtils.isStringSchema(schema)) {
            return matchesStringSchema(candidate, schema);
        }
        if (CatsModelUtils.isIntegerSchema(schema)) {
            return isIntegralNumber(candidate) && isWithinLimits((Number) candidate, schema);
        }
        if (CatsModelUtils.isNumberSchema(schema)) {
            return candidate instanceof Number number && isWithinLimits(number, schema);
        }
        return false;
    }

    private static boolean isIntegralNumber(Object candidate) {
        if (candidate instanceof Integer || candidate instanceof Long || candidate instanceof Short || candidate instanceof Byte) {
            return true;
        }
        if (candidate instanceof BigDecimal decimal) {
            BigDecimal normalized = decimal.stripTrailingZeros();
            return normalized.scale() <= 0
                    && normalized.compareTo(BigDecimal.valueOf(Long.MIN_VALUE)) >= 0
                    && normalized.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) <= 0;
        }
        return false;
    }

    public static <T> List<T> selectStratified(List<T> items, int maxCount) {
        if (items == null || items.isEmpty() || maxCount <= 0) {
            return List.of();
        }
        if (items.size() <= maxCount) {
            return List.copyOf(items);
        }
        if (maxCount == 1) {
            return List.of(items.getFirst());
        }
        List<T> selected = new ArrayList<>(maxCount);
        int last = items.size() - 1;
        for (int i = 0; i < maxCount; i++) {
            int idx = (int) Math.round((double) i * last / (maxCount - 1));
            selected.add(items.get(idx));
        }
        return List.copyOf(selected);
    }

    private static boolean matchesStringSchema(Object candidate, Schema<?> schema) {
        if (!(candidate instanceof String text)) {
            return false;
        }
        Integer min = schema.getMinLength();
        Integer max = schema.getMaxLength();
        if ((min != null && text.length() < min) || (max != null && text.length() > max)) {
            return false;
        }
        String format = schema.getFormat();
        if (StringUtils.isNotBlank(format) && !FREE_TEXT_FORMATS.contains(format.toLowerCase(Locale.ROOT))) {
            return false;
        }
        String pattern = schema.getPattern();
        if (StringUtils.isNotBlank(pattern)) {
            try {
                return Pattern.compile(pattern).matcher(text).matches();
            } catch (PatternSyntaxException _) {
                return false;
            }
        }
        return true;
    }

    /**
     * Gets a valid number close to the candidate. When there is no valid number, the result does not match the schema.
     */
    static Number clampToSchema(double candidate, Schema<?> schema) {
        if (schema == null) {
            return candidate;
        }
        NumericBounds bounds = NumericBounds.of(schema);
        BigDecimal closest = bounds.closestTo(BigDecimal.valueOf(candidate));
        BigDecimal value = hasStep(schema) ? bounds.multipleNextTo(closest, schema.getMultipleOf()).orElse(closest) : closest;
        if (CatsModelUtils.isIntegerSchema(schema)) {
            BigDecimal clamped = value.max(BigDecimal.valueOf(Long.MIN_VALUE)).min(BigDecimal.valueOf(Long.MAX_VALUE));
            return clamped.longValue();
        }
        return value.doubleValue();
    }

    private static boolean isWithinLimits(Number candidate, Schema<?> schema) {
        if (!Double.isFinite(candidate.doubleValue())) {
            return false;
        }
        BigDecimal value = new BigDecimal(candidate.toString());
        boolean fitsFormat = !CatsModelUtils.isIntegerSchema(schema) || !CatsModelUtils.isShortIntegerSchema(schema) || value.longValue() == value.intValue();
        return fitsFormat && NumericBounds.of(schema).contains(value)
                && (!hasStep(schema) || value.remainder(schema.getMultipleOf()).signum() == 0);
    }

    private static boolean hasStep(Schema<?> schema) {
        return schema.getMultipleOf() != null && schema.getMultipleOf().signum() > 0;
    }

    private static String fitToLengthBounds(String sample, Integer minLength, Integer maxLength) {
        String result = sample;
        if (maxLength != null && result.length() > maxLength) {
            result = truncateAtWordBoundary(result, maxLength);
        }
        if (minLength != null && result.length() < minLength) {
            result = padToLength(result, minLength, maxLength);
        }
        return result;
    }

    private static String truncateAtWordBoundary(String text, int maxLength) {
        int end = Math.min(maxLength, text.length());
        if (end > 0 && end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        String cut = text.substring(0, end).trim();
        int lastSpace = cut.lastIndexOf(' ');
        if (lastSpace >= Math.max(3, maxLength / 2)) {
            return cut.substring(0, lastSpace).trim();
        }
        return cut;
    }

    private static String padToLength(String text, int minLength, Integer maxLength) {
        StringBuilder padded = new StringBuilder(text);
        while (padded.length() < minLength) {
            padded.append(" example");
        }
        if (maxLength != null && padded.length() > maxLength) {
            padded.setLength(maxLength);
        }
        String trimmed = padded.toString().trim();
        if (trimmed.length() < minLength) {
            StringBuilder exact = new StringBuilder(trimmed);
            while (exact.length() < minLength) {
                exact.append('a');
            }
            return exact.toString();
        }
        return trimmed;
    }

    private static String normalizedLeaf(String fieldPath) {
        if (StringUtils.isBlank(fieldPath)) {
            return "";
        }
        int cut = Math.max(fieldPath.lastIndexOf('#'), fieldPath.lastIndexOf('.'));
        String leaf = cut >= 0 ? fieldPath.substring(cut + 1) : fieldPath;
        return leaf.replace("[]", "").replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }
}
