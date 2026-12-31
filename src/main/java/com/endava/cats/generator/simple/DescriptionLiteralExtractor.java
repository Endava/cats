package com.endava.cats.generator.simple;

import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministically extracts domain literal values (codes, locales, statuses, currency symbols)
 * advertised in OpenAPI parameter or schema {@code description} text after example/allowed-value
 * cues (e.g. {@code e.g. 'en-US', 'de-DE'}, {@code values like USD, EUR}, {@code such as `ACTIVE`}).
 */
public final class DescriptionLiteralExtractor {
    static final int MAX_EXTRACTED_LITERALS = 12;
    private static final int MAX_CUE_WINDOW_CHARS = 160;

    private static final Pattern VALUE_CUE = Pattern.compile(
            "(?i)(?:\\be\\.g\\.?|\\beg\\.|for\\s+example|such\\s+as|one\\s+of|allowed\\s+values?"
                    + "|valid\\s+values?|accepted\\s+values?|possible\\s+values?|supported\\s+values?"
                    + "|values?\\s+like|can\\s+be|must\\s+be|examples?\\s*:)[:\\s,\\(\\[]*");
    private static final Pattern QUOTED_OR_BACKTICKED = Pattern.compile(
            "(?<![A-Za-z0-9])(['\"`])([A-Za-z0-9][A-Za-z0-9_.:/+\\-]{0,31})\\1(?![A-Za-z0-9])");
    private static final Pattern BARE_DELIMITER = Pattern.compile(
            "(?:\\s*[,/|]\\s*|\\s+(?:or|and)\\s+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_LITERAL = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.:/+\\-]{0,31}$");
    private static final Pattern SENTENCE_BREAK = Pattern.compile("(?<=\\S)\\.\\s+[A-Z]");
    private static final Set<String> BARE_STOP_WORDS = Set.of(
            "etc", "eg", "ie", "or", "and", "the", "true", "false", "null", "none",
            "string", "number", "integer", "boolean", "object", "array", "value", "values",
            "http", "https", "json", "xml", "utf", "iso", "rfc", "api", "url", "uri", "id", "ids");

    private DescriptionLiteralExtractor() {
    }

    public static List<String> extractLiterals(Schema<?> schema) {
        if (schema == null || StringUtils.isBlank(schema.getDescription())) {
            return List.of();
        }
        return extractFromText(schema.getDescription()).stream()
                .filter(candidate -> SemanticValidValueGenerator.matchesSchema(candidate, schema))
                .limit(MAX_EXTRACTED_LITERALS)
                .toList();
    }

    public static List<String> extractFromText(String description) {
        if (StringUtils.isBlank(description)) {
            return List.of();
        }
        LinkedHashSet<String> extracted = new LinkedHashSet<>();
        Matcher cueMatcher = VALUE_CUE.matcher(description);
        while (cueMatcher.find() && extracted.size() < MAX_EXTRACTED_LITERALS) {
            String window = sliceCueWindow(description, cueMatcher.end());
            extractFromWindow(window, extracted);
        }
        return List.copyOf(extracted);
    }

    private static String sliceCueWindow(String text, int start) {
        int end = Math.min(text.length(), start + MAX_CUE_WINDOW_CHARS);
        String slice = text.substring(start, end);
        int cut = firstBoundaryIndex(slice);
        return cut >= 0 ? slice.substring(0, cut) : slice;
    }

    private static int firstBoundaryIndex(String slice) {
        int cut = slice.length();
        for (char delimiter : new char[]{'\n', '\r', ';', ')', ']'}) {
            int idx = slice.indexOf(delimiter);
            if (idx >= 0 && idx < cut) {
                cut = idx;
            }
        }
        Matcher sentenceBreak = SENTENCE_BREAK.matcher(slice);
        if (sentenceBreak.find() && sentenceBreak.start() < cut) {
            cut = sentenceBreak.start();
        }
        return cut < slice.length() ? cut : -1;
    }

    private static void extractFromWindow(String window, LinkedHashSet<String> target) {
        if (StringUtils.isBlank(window)) {
            return;
        }
        int before = target.size();
        Matcher quoted = QUOTED_OR_BACKTICKED.matcher(window);
        while (quoted.find() && target.size() < MAX_EXTRACTED_LITERALS) {
            String candidate = quoted.group(2).trim();
            if (SAFE_LITERAL.matcher(candidate).matches()) {
                target.add(candidate);
            }
        }
        if (target.size() == before) {
            extractBareCodeTokens(window, target);
        }
    }

    private static void extractBareCodeTokens(String window, LinkedHashSet<String> target) {
        for (String raw : BARE_DELIMITER.split(window)) {
            if (target.size() >= MAX_EXTRACTED_LITERALS) {
                break;
            }
            String token = trimTrailingPunctuation(raw.trim());
            if (isCodeLikeBareToken(token)) {
                target.add(token);
            }
        }
    }

    private static String trimTrailingPunctuation(String token) {
        int end = token.length();
        while (end > 0 && ".,;:)]".indexOf(token.charAt(end - 1)) >= 0) {
            end--;
        }
        return token.substring(0, end);
    }

    private static boolean isCodeLikeBareToken(String token) {
        if (!SAFE_LITERAL.matcher(token).matches()) {
            return false;
        }
        if (BARE_STOP_WORDS.contains(token.toLowerCase(Locale.ROOT))) {
            return false;
        }
        boolean hasCodePunctuationOrDigit = false;
        boolean hasLower = false;
        int upperCount = 0;
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            if (ch == '-' || ch == '_' || Character.isDigit(ch)) {
                hasCodePunctuationOrDigit = true;
            } else if (Character.isUpperCase(ch)) {
                upperCount++;
            } else if (Character.isLowerCase(ch)) {
                hasLower = true;
            }
        }
        return hasCodePunctuationOrDigit || (upperCount >= 2 && !hasLower);
    }
}
