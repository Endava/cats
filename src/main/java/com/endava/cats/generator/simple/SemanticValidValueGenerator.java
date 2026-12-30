package com.endava.cats.generator.simple;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.NumericBounds;
import com.endava.cats.util.CatsRandom;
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
import java.util.stream.IntStream;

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

    private static final List<String> PROSE_SAMPLES = List.of(
            "This is a simple example sentence with two words, a date 2025-01-15, and a quick check. "
                    + "Their going too the store yesterday; however, its not open yet! Can you verify $19.95 and 3 items?",
            "The the quick brown fox jumped over a lazy dog on 2025/02/30 at 14:30. "
                    + "She dont like recieveing emails from http://example.com, and i think its very very important.",
            "Das ist ein kurzer deutscher Beispielsatz mit Zahlen 42 und Sonderzeichen. "
                    + "C'est une phrase en francais avec un accent. Esta es una frase corta en espanol.",
            "search example report status:active created>=2025-01-01 price:10..50");

    private static final List<double[]> CO_VARYING_SEEDS = List.of(
            new double[]{1, 1, 1, 1},
            new double[]{1, 2, 3, 4},
            new double[]{5, 2, 1, 0},
            new double[]{0, 1, 0.5, 2},
            new double[]{-1, 2, -0.5, 1},
            new double[]{2, -3, 1, -2},
            new double[]{-3, -2, -1, -4},
            new double[]{3, 3, 3, 3},
            new double[]{2, 2, 3, 2},
            new double[]{2, 10, 5, 10});

    private static final List<Double> SINGLE_DOMAIN_NUMBERS = List.of(
            -2.0, -1.0, 0.0, 0.5, 1.0, 1.5, 2.0, 3.0, 5.0, 10.0);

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
        Integer minLength = schema == null ? null : schema.getMinLength();
        Integer maxLength = schema == null ? null : schema.getMaxLength();
        if (maxLength != null && maxLength < 3) {
            return List.of();
        }
        if (minLength != null && maxLength != null && minLength > maxLength) {
            return List.of();
        }
        LinkedHashSet<String> fitted = new LinkedHashSet<>();
        for (String sample : PROSE_SAMPLES) {
            String adjusted = fitToLengthBounds(sample, minLength, maxLength);
            if (StringUtils.isNotBlank(adjusted)) {
                fitted.add(adjusted);
            }
        }
        return List.copyOf(fitted);
    }

    public static boolean isNumericSchema(Schema<?> schema) {
        return schema != null
                && (CatsModelUtils.isIntegerSchema(schema) || CatsModelUtils.isNumberSchema(schema))
                && (schema.getEnum() == null || schema.getEnum().isEmpty())
                && schema.getConst() == null;
    }

    public static List<List<Number>> coVaryingNumericTuples(List<Schema<?>> schemas) {
        if (schemas == null || schemas.size() < 2) {
            return List.of();
        }
        return CO_VARYING_SEEDS.stream()
                .map(seed -> IntStream.range(0, schemas.size()).mapToObj(i -> clampToSchema(seed[i % seed.length], schemas.get(i))).toList())
                .filter(tuple -> IntStream.range(0, tuple.size()).allMatch(i -> matchesSchema(tuple.get(i), schemas.get(i))))
                .distinct()
                .toList();
    }

    public static Number randomDomainNumber(Schema<?> schema) {
        double raw = SINGLE_DOMAIN_NUMBERS.get(CatsRandom.instance().nextInt(SINGLE_DOMAIN_NUMBERS.size()));
        return clampToSchema(raw, schema);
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
            return (candidate instanceof Integer || candidate instanceof Long) && isWithinLimits((Number) candidate, schema);
        }
        if (CatsModelUtils.isNumberSchema(schema)) {
            return candidate instanceof Number number && isWithinLimits(number, schema);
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
        return CatsModelUtils.isIntegerSchema(schema) ? value.longValue() : (Number) value.doubleValue();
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
        String cut = text.substring(0, maxLength).trim();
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
