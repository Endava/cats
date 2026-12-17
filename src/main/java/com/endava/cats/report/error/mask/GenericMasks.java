package com.endava.cats.report.error.mask;

import com.endava.cats.config.FingerprintingContext;

import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * The generic masks of error template mining: timestamps, UUIDs, hashes, URLs, paths and numbers, plus the quote
 * policy of {@link QuotedFragments}. Unquoted 24-hex MongoDB ObjectIds are masked anywhere; shorter 12 or 16-hex
 * identifiers only after a label such as {@code container} or {@code span}, since a bare one may be a rule code.
 */
public final class GenericMasks {
    private static final Pattern TIMESTAMP = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}"
            + "(?:\\.\\d++)?(?: ?[+-]\\d{2}:?\\d{2})?(?: ?(?:UTC|GMT|Z))?\\b");
    private static final String DAY = "(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)";
    private static final String MONTH = "(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)";
    private static final String TIME = "(?:\\d{2}:\\d{2}:\\d{2}|NUM:NUM:NUM)";
    private static final String ZONE = "(?:[A-Z]{2,5}|[+-]\\d{4})";
    private static final Pattern DATE = Pattern.compile("\\b" + DAY + "(?: " + MONTH + " (?:\\d{1,2}|NUM) " + TIME
            + " " + ZONE + " (?:\\d{4}|NUM)\\b|, (?:\\d{1,2}|NUM) " + MONTH + " (?:\\d{4}|NUM) " + TIME + " " + ZONE
            + "\\b| " + MONTH + " (?:\\d{1,2}|NUM) (?:\\d{4}|NUM) " + TIME + " GMT[+-](?:\\d{4}|NUM)(?: \\([A-Za-z ]{3,48}\\)|\\b))");
    private static final Pattern REFERENCE = Pattern.compile("(?i)\\b(id[ :=]{1,4}['\"]?)(?:[a-f0-9]{16}|[a-f0-9]{24}|NUM)(?![\\w-])");
    private static final Pattern TRACE_ID = Pattern.compile("(?i)\\b((?:trace|request|correlation|span)[-_ ]?id[ :=]{1,4}['\"]?)"
            + "(?:NUM|[a-f0-9]{16}|[a-f0-9]{24}|(?=[a-z_-]{0,63}\\d)[a-z0-9_-]{8,64})(?![\\w-])");
    private static final Pattern OBJECT_ID = Pattern.compile("(?<=[\\w$;])@(?:[a-fA-F0-9]{6,8}|NUM)\\b(?!\\.\\w)");
    private static final Pattern POINTER = Pattern.compile("(?i)\\b(?<context>object at |(?:ptr|pointer|address)[ :=]{1,4})0x[0-9a-f]{6,16}\\b");
    private static final Pattern HEX_POINTER = Pattern.compile("(?i)\\b0x(?!0+\\b)[0-9a-f]{10,16}\\b");
    private static final Pattern JWT = Pattern.compile("(?<!\\w)eyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}(?!\\w)");
    private static final Pattern UUID = Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern ULID = Pattern.compile("\\b[0-7](?:(?=[0-9]*[A-Z])[0-9A-HJKMNP-TV-Z]{25}|(?=[0-9]*[a-z])[0-9a-hjkmnp-tv-z]{25})\\b");
    private static final Pattern PREFIXED_ULID = Pattern.compile("(?<![A-Za-z0-9])([a-zA-Z][a-zA-Z0-9]{0,15}[_-])[0-7]"
            + "(?:(?=[0-9]*[A-Z])(?=[A-Z]*[0-9])[0-9A-HJKMNP-TV-Z]{25}"
            + "|(?=[0-9]*[a-z])(?=[a-z]*[0-9])[0-9a-hjkmnp-tv-z]{25})(?![A-Za-z0-9])");
    private static final Pattern IPV6 = Pattern.compile("(?i)(?<![\\w:])(?=[0-9a-f:.]{2,39}\\d)(?:"
            + "(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}"
            + "|::ffff:(?:\\d{1,3}\\.){3}\\d{1,3}"
            + "|(?:[0-9a-f]{1,4}:){2,5}:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,4}"
            + "|[0-9a-f]{1,4}::[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){1,5}"
            + "|::(?:[0-9a-f]{1,4}:){1,5}[0-9a-f]{1,4}"
            + "|(?<=\\[)(?:[0-9a-f]{1,4})?::[0-9a-f]{1,4}(?=\\]))(?![\\w:])");
    private static final Pattern POD = Pattern.compile("\\b([a-z0-9](?:[a-z0-9-]{0,40}[a-z0-9])?)-(?=[^-\\s]{0,9}\\d)"
            + "[bcdfghjklmnpqrstvwxz2456789]{6,10}-[a-z0-9]{5}\\b");
    private static final Pattern LABELLED_REFERENCE = Pattern.compile("(?i)\\b((?:txn|transaction|tx|session|handle|lock|ref"
            + "|reference|job|task|execution)(?:[-_ ]?(?:id|no))?[ :=#]{1,4}['\"(]?)(?!0x[89a-f][0-9a-f]{7}\\b)"
            + "(?=[\\w-]{0,63}\\d)(?:0x[0-9a-f]{6,16}|[a-z0-9_-]{6,64})(?![\\w-])");
    private static final Pattern RANDOM_TOKEN = Pattern.compile("(?<![\\w-])(?=[A-Za-z0-9]*[g-zG-Z])[A-Za-z0-9]{8,64}(?![\\w-])");
    private static final Pattern PREFIXED_TOKEN = Pattern.compile("(?<![\\w-])([a-z]{2,12}[_-])([A-Za-z0-9]{8,48})(?![\\w-])");
    private static final int RANDOM_TOKEN_TRANSITIONS = 3;
    private static final Pattern MEASUREMENT = Pattern.compile("(?<![\\w.])\\d++(?:\\.\\d++)?(?=(?:ns|us|µs|ms|s|sec|secs|m|min|mins|h"
            + "|hrs|[KMGT]i?B|[kmgt]b|B|bytes)\\b)");
    private static final Pattern OBJECT_ID_HEX = Pattern.compile("(?i)(?<![\\w'\"])(?=[0-9]*+[a-f])(?=[a-f]*+[0-9])[0-9a-f]{24}(?![\\w'\"])");
    private static final Pattern PREFIXED_OBJECT_ID = Pattern.compile("(?<![A-Za-z0-9])([a-z]{2,12}[_-])(?=[0-9]*+[a-fA-F])(?=[a-fA-F]*+[0-9])[0-9a-fA-F]{24}(?![A-Za-z0-9])");
    private static final Pattern LABELLED_HEX = Pattern.compile("(?i)\\b((?:container|span|trace|object|commit|image|digest|instance|node|build)"
            + "(?:[-_ ]?id)?[ :=#]{1,4})(?=[a-f]*+[0-9])(?:[0-9a-f]{16}|[0-9a-f]{12})(?![\\w-])");
    private static final Pattern HASH = Pattern.compile("(?i)\\b(?=[0-9]*+[a-f])(?=[a-f]*+[0-9])[0-9a-f]{32,}+\\b");
    private static final Pattern URL = Pattern.compile("(file|https?|ftp)://\\S+");
    // Test the slash first. The media type guard should run only at potential path separators.
    private static final Pattern PATH = Pattern.compile("(?i)/(?<!\\b(?:application|text|image|audio|video|multipart|message|font|model)/)[\\w/.%-]+");
    private static final Pattern NUM = Pattern.compile("(?<!\\w)[+-]?\\d++(?:\\.\\d++)?(?:[eE][+-]?\\d++)?(?!\\w)");

    private static final Pattern SEGMENT = Pattern.compile("(?<=/)[^/?#]+");

    private GenericMasks() {
    }

    /**
     * Replaces timestamps, UUIDs, hashes, URLs, paths and numbers by placeholders.
     *
     * @param message the message to mask
     * @return the masked message
     */
    public static String normalizeErrorMessage(String message) {
        String normalized = normalizeReferences(message);
        normalized = OBJECT_ID_HEX.matcher(normalized).replaceAll("HASH");
        normalized = LABELLED_HEX.matcher(normalized).replaceAll("$1HASH");
        normalized = HASH.matcher(normalized).replaceAll("HASH");
        normalized = URL.matcher(normalized).replaceAll("URL");
        normalized = PATH.matcher(normalized).replaceAll("PATH");
        normalized = NUM.matcher(normalized).replaceAll("NUM");
        return normalized;
    }

    /**
     * Masks generated references (dates, timestamps, JWTs, UUIDs, ULIDs, IPv6 addresses, labelled ids, pod names, random
     * tokens, measurements) but keeps plain numbers.
     *
     * @param message the text to mask
     * @return the masked text
     */
    public static String normalizeReferences(String message) {
        String normalized = FingerprintingContext.current().applyMasks(message);
        normalized = DATE.matcher(normalized).replaceAll("TIMESTAMP");
        normalized = TIMESTAMP.matcher(normalized).replaceAll("TIMESTAMP");
        normalized = JWT.matcher(normalized).replaceAll("HASH");
        normalized = UUID.matcher(normalized).replaceAll("UUID");
        normalized = PREFIXED_ULID.matcher(normalized).replaceAll("$1HASH");
        normalized = ULID.matcher(normalized).replaceAll("HASH");
        normalized = IPV6.matcher(normalized).replaceAll("IP");
        normalized = TRACE_ID.matcher(normalized).replaceAll("$1HASH");
        normalized = REFERENCE.matcher(normalized).replaceAll("$1HASH");
        normalized = OBJECT_ID.matcher(normalized).replaceAll("@HASH");
        normalized = POINTER.matcher(normalized).replaceAll("${context}0xHASH");
        normalized = HEX_POINTER.matcher(normalized).replaceAll("0xHASH");
        normalized = POD.matcher(normalized).replaceAll("$1-HASH");
        normalized = LABELLED_REFERENCE.matcher(normalized).replaceAll("$1HASH");
        normalized = PREFIXED_OBJECT_ID.matcher(normalized).replaceAll("$1HASH");
        normalized = RANDOM_TOKEN.matcher(normalized).replaceAll(GenericMasks::randomToken);
        normalized = PREFIXED_TOKEN.matcher(normalized).replaceAll(GenericMasks::prefixedToken);
        normalized = MEASUREMENT.matcher(normalized).replaceAll("NUM");
        return QuotedFragments.maskEmbeddedReferences(normalized);
    }

    /**
     * Words, versions and codes rarely alternate between letters and digits as often as generated identifiers, which
     * also rarely repeat their characters. Tokens joined by {@code -} or {@code _} are left to the labelled masks.
     */
    private static String randomToken(MatchResult match) {
        String token = match.group();
        boolean diverse = 2 * token.chars().distinct().count() >= token.length();
        return digitLetterTransitions(token) >= RANDOM_TOKEN_TRANSITIONS && diverse ? "HASH" : token;
    }

    private static String prefixedToken(MatchResult match) {
        String suffix = match.group(2);
        return isOpaqueSuffix(suffix) ? match.group(1) + "HASH" : match.group();
    }

    private static boolean isOpaqueSuffix(String suffix) {
        if (suffix.chars().noneMatch(Character::isDigit) || 2 * suffix.chars().distinct().count() < suffix.length()) {
            return false;
        }
        boolean mixedHex = suffix.length() >= 10 && suffix.chars().allMatch(GenericMasks::isHexDigit)
                && suffix.chars().anyMatch(Character::isLetter);
        boolean highCaseChurn = suffix.length() >= 14 && caseTransitions(suffix) >= 6;
        return mixedHex || highCaseChurn || digitLetterTransitions(suffix) >= RANDOM_TOKEN_TRANSITIONS;
    }

    private static long digitLetterTransitions(String token) {
        return IntStream.range(1, token.length())
                .filter(index -> Character.isDigit(token.charAt(index)) != Character.isDigit(token.charAt(index - 1))).count();
    }

    private static long caseTransitions(String token) {
        return IntStream.range(1, token.length())
                .filter(index -> Character.isLetter(token.charAt(index)) && Character.isLetter(token.charAt(index - 1))
                        && Character.isUpperCase(token.charAt(index)) != Character.isUpperCase(token.charAt(index - 1))).count();
    }

    private static boolean isHexDigit(int ch) {
        return (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
    }

    /**
     * Masks per-occurrence path segments of a problem type URI, such as an id or a reference copied into it.
     *
     * @param uri the problem type URI
     * @return the URI with each per-occurrence segment replaced by {@code {id}}
     */
    public static String stableTypeUri(String uri) {
        return SEGMENT.matcher(uri).replaceAll(match -> isStableSegment(match.group()) ? match.group() : "{id}");
    }

    private static boolean isStableSegment(String segment) {
        return normalizeReferences(segment).equals(segment) && !ErrorTypeCodes.isPerOccurrence(segment);
    }

    /**
     * Applies the generic variable masks and the quote policy of {@link QuotedFragments}.
     *
     * @param message the message to mask
     * @return the masked message
     */
    public static String normalizeForClustering(String message) {
        return QuotedFragments.maskData(normalizeErrorMessage(message));
    }
}
