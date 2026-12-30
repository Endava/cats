package com.endava.cats.report.error.mask;

import com.endava.cats.config.FingerprintingContext;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * The generic masks of error template mining: timestamps, UUIDs, hashes, URLs, paths and numbers, plus the quote
 * policy of {@link QuotedFragments}. Unquoted 24-hex MongoDB ObjectIds are masked anywhere; shorter 12 or 16-hex
 * identifiers only after a label such as {@code container} or {@code span}, since a bare one may be a rule code.
 */
public final class GenericMasks {
    private static final Pattern TIMESTAMP_CORE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}");
    private static final Pattern TIMESTAMP_FRACTION = Pattern.compile("\\.\\d++");
    private static final Pattern TIMESTAMP_OFFSET = Pattern.compile(" ?[+-]\\d{2}:?\\d{2}");
    private static final Pattern TIMESTAMP_ZONE = Pattern.compile(" ?(?:UTC|GMT|Z)\\b");
    private static final Pattern DAY_PREFIX = Pattern.compile("\\b([A-Z][a-z]{2})(,?) ");
    private static final Set<String> DAYS = Set.of("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun");
    private static final Set<String> MONTHS = Set.of(
            "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec");
    private static final Pattern REFERENCE = Pattern.compile("(?i)\\b(id[ :=]{1,4}['\"]?)(?:[a-f0-9]{16}|[a-f0-9]{24}|NUM)(?![\\w-])");
    private static final Pattern TRACE_ID = Pattern.compile(
            "(?i)\\b((?:trace|request|correlation|span)[-_ ]?id[ :=]{1,4}['\"]?)([a-z0-9_-]+)");
    private static final Pattern OBJECT_ID = Pattern.compile("(?<=[\\w$;])@(?:[a-fA-F0-9]{6,8}|NUM)\\b(?!\\.\\w)");
    private static final Pattern POINTER = Pattern.compile("(?i)\\b(?<context>object at |(?:ptr|pointer|address)[ :=]{1,4})0x[0-9a-f]{6,16}\\b");
    private static final Pattern HEX_POINTER = Pattern.compile("(?i)\\b0x(?!0+\\b)[0-9a-f]{10,16}\\b");
    private static final Pattern JWT = Pattern.compile("(?<!\\w)eyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}(?!\\w)");
    private static final Pattern UUID = Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern ULID = Pattern.compile("\\b[0-7](?:(?=\\d*[A-Z])[0-9A-HJKMNP-TV-Z]{25}|(?=\\d*[a-z])[0-9a-hjkmnp-tv-z]{25})\\b");
    private static final Pattern PREFIXED_ULID = Pattern.compile(
            "(?<![A-Za-z0-9])([a-zA-Z][a-zA-Z0-9]{0,15}[_-])([0-7][A-Za-z0-9]{25})(?![A-Za-z0-9])");
    private static final String CROCKFORD_UPPER = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final String CROCKFORD_LOWER = "0123456789abcdefghjkmnpqrstvwxyz";
    private static final Pattern IPV6 = Pattern.compile("(?i)(?<![\\w:])[0-9a-f:]+(?:\\.\\d{1,3}){0,3}(?![\\w:])");
    private static final Pattern POD = Pattern.compile("\\b([a-z0-9](?:[a-z0-9-]{0,40}[a-z0-9])?)-(?=[^-\\s]{0,9}\\d)"
            + "[bcdfghjklmnpqrstvwxz2456789]{6,10}-[a-z0-9]{5}\\b");
    private static final Pattern REFERENCE_LABEL = Pattern.compile(
            "\\b(?:txn|transaction|tx|session|handle|lock|ref|reference|job|task|execution)(?:[-_ ]?(?:id|no))?\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REFERENCE_VALUE = Pattern.compile(
            "[ :=#]{1,4}['\"(]?([a-z0-9_-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RANDOM_TOKEN = Pattern.compile("(?<![\\w-])(?=[A-Za-z0-9]*[g-zG-Z])[A-Za-z0-9]{8,64}(?![\\w-])");
    private static final Pattern PREFIXED_TOKEN = Pattern.compile("(?<![\\w-])([a-z]{2,12}[_-])([A-Za-z0-9]{8,48})(?![\\w-])");
    private static final int RANDOM_TOKEN_TRANSITIONS = 3;
    private static final Pattern MEASUREMENT = Pattern.compile("(?<![\\w.])(\\d++(?:\\.\\d++)?)([A-Za-zµ]{1,5})\\b");
    private static final Set<String> MEASUREMENT_UNITS = Set.of(
            "ns", "us", "µs", "ms", "s", "sec", "secs", "m", "min", "mins", "h", "hrs",
            "KB", "MB", "GB", "TB", "KiB", "MiB", "GiB", "TiB", "kb", "mb", "gb", "tb", "B", "bytes");
    private static final Pattern OBJECT_ID_HEX = Pattern.compile("(?i)(?<![\\w'\"])(?=\\d*+[a-f])(?=[a-f]*+\\d)[0-9a-f]{24}(?![\\w'\"])");
    private static final Pattern PREFIXED_OBJECT_ID = Pattern.compile("(?<![A-Za-z0-9])([a-z]{2,12}[_-])(?=\\d*+[a-fA-F])(?=[a-fA-F]*+\\d)[0-9a-fA-F]{24}(?![A-Za-z0-9])");
    private static final Pattern LABELLED_HEX = Pattern.compile(
            "(?i)\\b((?:container|span|trace|object|commit|image|digest|instance|node|build)(?:[-_ ]?id)?[ :=#]{1,4})([a-z0-9_-]+)");
    private static final Pattern HASH = Pattern.compile("(?i)\\b(?=\\d*+[a-f])(?=[a-f]*+\\d)[0-9a-f]{32,}+\\b");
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
        normalized = replaceIf(normalized, LABELLED_HEX, match -> isLabelledHexValue(match.group(2)), match -> match.group(1) + "HASH");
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
        normalized = maskDates(normalized);
        normalized = maskTimestamps(normalized);
        normalized = JWT.matcher(normalized).replaceAll("HASH");
        normalized = UUID.matcher(normalized).replaceAll("UUID");
        normalized = replaceIf(normalized, PREFIXED_ULID, match -> isValidUlidTail(match.group(2).substring(1)), match -> match.group(1) + "HASH");
        normalized = ULID.matcher(normalized).replaceAll("HASH");
        String ipv6Source = normalized;
        normalized = replaceIf(ipv6Source, IPV6, match -> isIpv6(ipv6Source, match), _ -> "IP");
        normalized = replaceIf(normalized, TRACE_ID, match -> isTraceIdValue(match.group(2)), match -> match.group(1) + "HASH");
        normalized = REFERENCE.matcher(normalized).replaceAll("$1HASH");
        normalized = OBJECT_ID.matcher(normalized).replaceAll("@HASH");
        normalized = POINTER.matcher(normalized).replaceAll("${context}0xHASH");
        normalized = HEX_POINTER.matcher(normalized).replaceAll("0xHASH");
        normalized = POD.matcher(normalized).replaceAll("$1-HASH");
        normalized = maskLabelledReferences(normalized);
        normalized = PREFIXED_OBJECT_ID.matcher(normalized).replaceAll("$1HASH");
        normalized = RANDOM_TOKEN.matcher(normalized).replaceAll(GenericMasks::randomToken);
        normalized = PREFIXED_TOKEN.matcher(normalized).replaceAll(GenericMasks::prefixedToken);
        normalized = replaceIf(normalized, MEASUREMENT, match -> MEASUREMENT_UNITS.contains(match.group(2)), match -> "NUM" + match.group(2));
        return QuotedFragments.maskEmbeddedReferences(normalized);
    }

    private static String maskLabelledReferences(String text) {
        Matcher label = REFERENCE_LABEL.matcher(text);
        Matcher value = REFERENCE_VALUE.matcher(text);
        StringBuilder out = null;
        int copied = 0;
        int cursor = 0;
        while (cursor <= text.length() && label.find(cursor)) {
            value.region(label.end(), text.length());
            if (value.lookingAt() && isLabelledReferenceValue(value.group(1))) {
                if (out == null) {
                    out = new StringBuilder(text.length());
                }
                out.append(text, copied, value.start(1)).append("HASH");
                copied = value.end();
                cursor = value.end();
            } else {
                cursor = label.end();
            }
        }
        return out == null ? text : out.append(text, copied, text.length()).toString();
    }

    private static String replaceIf(String text, Pattern pattern, Predicate<MatchResult> predicate,
                                    Function<MatchResult, String> replacement) {
        return replaceRanges(text, pattern, match -> predicate.test(match) ? match.end() : -1, replacement);
    }

    private static String replaceRanges(String text, Pattern pattern, ToIntFunction<MatchResult> endResolver,
                                        Function<MatchResult, String> replacement) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder result = null;
        int copied = 0;
        int searchFrom = 0;
        while (matcher.find(searchFrom)) {
            int end = endResolver.applyAsInt(matcher);
            if (end >= 0) {
                if (result == null) {
                    result = new StringBuilder(text.length());
                }
                result.append(text, copied, matcher.start()).append(replacement.apply(matcher));
                copied = end;
                searchFrom = end;
            } else {
                searchFrom = matcher.start() + 1;
            }
        }
        return result == null ? text : result.append(text, copied, text.length()).toString();
    }

    private static String maskTimestamps(String text) {
        return replaceRanges(text, TIMESTAMP_CORE, match -> timestampEnd(text, match.end()), _ -> "TIMESTAMP");
    }

    private static int timestampEnd(String text, int coreEnd) {
        int afterFraction = advanceIfPresent(text, coreEnd, TIMESTAMP_FRACTION);
        int afterOffset = advanceIfPresent(text, afterFraction, TIMESTAMP_OFFSET);
        int afterZone = advanceIfPresent(text, afterOffset, TIMESTAMP_ZONE);
        for (int candidate : new int[]{afterZone, afterOffset, afterFraction, coreEnd}) {
            if (isWordBoundaryAfterWord(text, candidate)) {
                return candidate;
            }
        }
        return -1;
    }

    private static int advanceIfPresent(String text, int start, Pattern pattern) {
        Matcher matcher = pattern.matcher(text).region(start, text.length());
        return matcher.lookingAt() ? matcher.end() : start;
    }

    private static String maskDates(String text) {
        return replaceRanges(text, DAY_PREFIX,
                match -> DAYS.contains(match.group(1)) ? dateEnd(text, match.end(), !match.group(2).isEmpty()) : -1,
                _ -> "TIMESTAMP");
    }

    private static int dateEnd(String text, int pos, boolean hasComma) {
        if (hasComma) {
            return matchRfc1123Date(text, pos);
        }
        int afterMonth = consumeWord(text, pos, MONTHS::contains);
        int afterDay = consumeWord(text, afterMonth, GenericMasks::isDayNumber);
        if (afterDay < 0) {
            return -1;
        }
        int unixEnd = matchUnixDateTail(text, afterDay);
        return unixEnd >= 0 ? unixEnd : matchJsDateTail(text, afterDay);
    }

    private static int matchRfc1123Date(String text, int pos) {
        int next = consumeWord(text, pos, GenericMasks::isDayNumber);
        next = consumeWord(text, next, MONTHS::contains);
        next = consumeWord(text, next, GenericMasks::isYear);
        next = consumeToken(text, next, GenericMasks::isTime);
        return next >= 0 ? matchZoneEnd(text, next) : -1;
    }

    private static int matchUnixDateTail(String text, int pos) {
        int afterTime = consumeToken(text, pos, GenericMasks::isTime);
        int zoneEnd = afterTime >= 0 ? matchZoneEnd(text, afterTime) : -1;
        int afterZone = skipSpace(text, zoneEnd);
        if (afterZone < 0) {
            return -1;
        }
        String year = readWord(text, afterZone);
        int end = afterZone + year.length();
        return isYear(year) && isWordBoundaryAfterWord(text, end) ? end : -1;
    }

    private static int matchJsDateTail(String text, int pos) {
        int afterYear = consumeWord(text, pos, GenericMasks::isYear);
        int gmtStart = consumeToken(text, afterYear, GenericMasks::isTime);
        if (gmtStart < 0 || !hasGmtSignPrefix(text, gmtStart)) {
            return -1;
        }
        String offset = readWord(text, gmtStart + 4);
        if (!isYear(offset)) {
            return -1;
        }
        int baseEnd = gmtStart + 4 + offset.length();
        int parenEnd = matchJsTimezoneName(text, baseEnd);
        if (parenEnd >= 0) {
            return parenEnd;
        }
        return isWordBoundaryAfterWord(text, baseEnd) ? baseEnd : -1;
    }

    private static boolean hasGmtSignPrefix(String text, int pos) {
        return text.startsWith("GMT", pos) && pos + 3 < text.length()
                && (text.charAt(pos + 3) == '+' || text.charAt(pos + 3) == '-');
    }

    private static int consumeWord(String text, int pos, Predicate<String> validator) {
        if (pos < 0) {
            return -1;
        }
        String word = readWord(text, pos);
        return validator.test(word) ? skipSpace(text, pos + word.length()) : -1;
    }

    private static int consumeToken(String text, int pos, Predicate<String> validator) {
        if (pos < 0) {
            return -1;
        }
        String token = readToken(text, pos);
        return validator.test(token) ? skipSpace(text, pos + token.length()) : -1;
    }

    private static int matchJsTimezoneName(String text, int pos) {
        if (pos + 6 > text.length() || text.charAt(pos) != ' ' || text.charAt(pos + 1) != '(') {
            return -1;
        }
        int close = text.indexOf(')', pos + 2);
        int len = close - (pos + 2);
        if (close < 0 || len < 3 || len > 48) {
            return -1;
        }
        boolean asciiWords = IntStream.range(pos + 2, close)
                .allMatch(i -> isAsciiLetter(text.charAt(i)) || text.charAt(i) == ' ');
        return asciiWords ? close + 1 : -1;
    }

    private static int matchZoneEnd(String text, int pos) {
        if (pos >= text.length()) {
            return -1;
        }
        char first = text.charAt(pos);
        if (first == '+' || first == '-') {
            if (pos + 5 <= text.length() && isDigits(text, pos + 1, 4) && isWordBoundaryAfterWord(text, pos + 5)) {
                return pos + 5;
            }
            return -1;
        }
        String word = readWord(text, pos);
        boolean upperZone = word.length() >= 2 && word.length() <= 5
                && word.chars().allMatch(ch -> ch >= 'A' && ch <= 'Z');
        int end = pos + word.length();
        return upperZone && isWordBoundaryAfterWord(text, end) ? end : -1;
    }

    private static String readWord(String text, int start) {
        if (start < 0) {
            return "";
        }
        int end = start;
        while (end < text.length() && isWordChar(text.charAt(end))) {
            end++;
        }
        return text.substring(start, end);
    }

    private static String readToken(String text, int start) {
        if (start < 0) {
            return "";
        }
        int end = start;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) {
            end++;
        }
        return text.substring(start, end);
    }

    private static int skipSpace(String text, int pos) {
        return pos >= 0 && pos < text.length() && text.charAt(pos) == ' ' ? pos + 1 : -1;
    }

    private static boolean isDayNumber(String token) {
        return "NUM".equals(token) || ((token.length() == 1 || token.length() == 2) && isDigits(token, 0, token.length()));
    }

    private static boolean isYear(String token) {
        return "NUM".equals(token) || (token.length() == 4 && isDigits(token, 0, 4));
    }

    private static boolean isTime(String token) {
        if ("NUM:NUM:NUM".equals(token)) {
            return true;
        }
        return token.length() == 8 && token.charAt(2) == ':' && token.charAt(5) == ':'
                && isDigits(token, 0, 2) && isDigits(token, 3, 2) && isDigits(token, 6, 2);
    }

    private static boolean isDigits(String text, int start, int length) {
        return IntStream.range(start, start + length).allMatch(i -> isAsciiDigit(text.charAt(i)));
    }

    private static boolean isTraceIdValue(String value) {
        if ("NUM".equalsIgnoreCase(value)) {
            return true;
        }
        if ((value.length() == 16 || value.length() == 24) && isAllHex(value)) {
            return true;
        }
        return value.length() >= 8 && value.length() <= 64 && hasDigit(value);
    }

    private static boolean isLabelledReferenceValue(String value) {
        if (value.length() < 6 || value.length() > 64 || !hasDigit(value)) {
            return false;
        }
        return !isWindowsHresult(value.toLowerCase(Locale.ROOT));
    }

    private static boolean isWindowsHresult(String lower) {
        if (lower.length() < 10 || !lower.startsWith("0x")) {
            return false;
        }
        char high = lower.charAt(2);
        boolean highBit = high == '8' || high == '9' || (high >= 'a' && high <= 'f');
        return highBit && isAllHex(lower.substring(2, 10)) && (lower.length() == 10 || lower.charAt(10) == '-');
    }

    private static boolean isLabelledHexValue(String value) {
        return (value.length() == 12 || value.length() == 16) && isAllHex(value) && hasDigit(value);
    }

    private static boolean isValidUlidTail(String tail) {
        return hasDigit(tail)
                && (isCrockfordCase(tail, CROCKFORD_UPPER, ch -> ch >= 'A' && ch <= 'Z')
                || isCrockfordCase(tail, CROCKFORD_LOWER, ch -> ch >= 'a' && ch <= 'z'));
    }

    private static boolean isCrockfordCase(String tail, String alphabet, IntPredicate letterCheck) {
        return tail.chars().allMatch(ch -> alphabet.indexOf(ch) >= 0) && tail.chars().anyMatch(letterCheck);
    }

    private static boolean isIpv6(String text, MatchResult match) {
        String candidate = match.group().toLowerCase(Locale.ROOT);
        if (candidate.length() > 39 || !hasDigitFrom(candidate, 2) || !candidate.contains(":")) {
            return false;
        }
        if (candidate.startsWith("::ffff:")) {
            return isIpv4Address(candidate.substring(7));
        }
        if (candidate.contains(".")) {
            return false;
        }
        int doubleColon = candidate.indexOf("::");
        if (doubleColon < 0) {
            return countHexGroups(candidate) == 8;
        }
        if (candidate.indexOf("::", doubleColon + 2) >= 0) {
            return false;
        }
        return isCompressedIpv6(text, match, candidate.substring(0, doubleColon), candidate.substring(doubleColon + 2));
    }

    private static boolean isCompressedIpv6(String text, MatchResult match, String left, String right) {
        int leftGroups = left.isEmpty() ? 0 : countHexGroups(left);
        int rightGroups = right.isEmpty() ? -1 : countHexGroups(right);
        if (leftGroups < 0 || rightGroups <= 0) {
            return false;
        }
        if (leftGroups >= 2 && leftGroups <= 5 && rightGroups <= 5) {
            return true;
        }
        if (leftGroups <= 1 && rightGroups >= 2 && rightGroups <= 6) {
            return true;
        }
        return leftGroups <= 1 && rightGroups == 1 && isEnclosedInBrackets(text, match.start(), match.end());
    }

    private static boolean isEnclosedInBrackets(String text, int start, int end) {
        return start > 0 && end < text.length() && text.charAt(start - 1) == '[' && text.charAt(end) == ']';
    }

    private static boolean isIpv4Address(String address) {
        String[] octets = address.split("\\.", -1);
        return octets.length == 4 && Arrays.stream(octets)
                .allMatch(octet -> !octet.isEmpty() && octet.length() <= 3 && isDigits(octet, 0, octet.length()));
    }

    private static int countHexGroups(String segment) {
        String[] groups = segment.split(":", -1);
        boolean allValid = Arrays.stream(groups)
                .allMatch(group -> !group.isEmpty() && group.length() <= 4 && isAllHex(group));
        return allValid ? groups.length : -1;
    }

    private static boolean hasDigit(String text) {
        return hasDigitFrom(text, 0);
    }

    private static boolean hasDigitFrom(String text, int startIndex) {
        return IntStream.range(startIndex, text.length()).anyMatch(i -> isAsciiDigit(text.charAt(i)));
    }

    private static boolean isAllHex(String text) {
        return text.chars().allMatch(GenericMasks::isHexDigit);
    }

    private static boolean isWordBoundaryAfterWord(String text, int index) {
        return index >= text.length() || !isWordChar(text.charAt(index));
    }

    private static boolean isWordChar(char ch) {
        return isAsciiLetter(ch) || isAsciiDigit(ch) || ch == '_';
    }

    private static boolean isAsciiLetter(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
    }

    private static boolean isAsciiDigit(char ch) {
        return ch >= '0' && ch <= '9';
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
