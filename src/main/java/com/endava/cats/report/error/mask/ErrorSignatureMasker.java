package com.endava.cats.report.error.mask;

import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.report.error.contract.ErrorResponseContract;
import com.endava.cats.report.error.extract.EmptyBody;
import com.endava.cats.report.error.extract.ErrorBodyExtraction;
import com.endava.cats.report.error.extract.ErrorCause;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Turns an error response into an {@link ErrorSignature}: extracts the root cause ({@link ErrorBodyExtraction}),
 * masks request data echoed back by the server ({@code <INPUT>} for sent values, {@code <FIELD>} for sent field
 * names), applies the generic variable masks (timestamps, UUIDs, hashes, URLs, paths, numbers, bracketed lists) and
 * the quote policy of {@link QuotedFragments}, and splits the result into tokens.
 * <p>
 * Quoted code identifiers are deliberately not masked: in messages such as
 * {@code Cannot invoke "String.length()" because "val" is null} or {@code (reading 'id')} they name the failing code
 * and are what tells two crashes apart.
 */
public final class ErrorSignatureMasker {
    public static final String EMPTY_TYPE = "EMPTY";
    static final String INPUT = "<INPUT>";
    static final String FIELD = "<FIELD>";
    private static final int MAX_TOKENS = 40;
    private static final int MAX_MESSAGES = 5;
    private static final Pattern GENERIC_PLACEHOLDER = Pattern.compile("NUM|UUID|HASH|0xHASH|IP|URL|PATH|TIMESTAMP");
    private static final int MIN_FRAGMENT_LENGTH = 3;
    private static final Pattern DOUBLE_QUOTED = Pattern.compile("\"([^\"]{1,200})\"");
    private static final Pattern SINGLE_QUOTED = Pattern.compile("'([^']{1,200})'");
    private static final Pattern CHARACTER_AT_OFFSET = Pattern.compile(
            "(?i)(['\"])(.)\\1((?:\\h+\\p{L}{1,16})?\\h+(?:position|index|offset)\\h+(\\d{1,6})\\b)");
    private static final Pattern GO_VALIDATOR = Pattern.compile(
            "Key: '[^'\\s]+' Error:Field validation for '([^'\\s]+)' failed on the '([^'\\s]+)' tag");
    private static final Pattern BRACKETED = Pattern.compile("\\[[^\\[\\]]{1,200}]");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Comparator<String> LONGEST_FIRST = Comparator.comparingInt(String::length).reversed()
            .thenComparing(Comparator.naturalOrder());

    private ErrorSignatureMasker() {
    }

    /**
     * Builds the signature of an error response.
     *
     * @param responseBody    the response body
     * @param fallbackDetails text used when the body is empty, or {@code null} to group all empty bodies together
     * @param vocabulary      the vocabulary of the request that produced the response
     * @return the masked signature
     */
    public static ErrorSignature signatureOf(String responseBody, String fallbackDetails, RequestVocabulary vocabulary) {
        return signatureOf(responseBody, fallbackDetails, vocabulary, ErrorResponseContract.NONE);
    }

    /**
     * Builds the signature of an error response, reading JSON fields by the roles the contract declares when the body
     * matches the error schema it declares for the response.
     *
     * @param responseBody    the response body
     * @param fallbackDetails text used when the body is empty, or {@code null} to group all empty bodies together
     * @param vocabulary      the vocabulary of the request that produced the response
     * @param contract        what the OpenAPI contract declares about the error body
     * @return the masked signature
     */
    public static ErrorSignature signatureOf(String responseBody, String fallbackDetails, RequestVocabulary vocabulary,
                                      ErrorResponseContract contract) {
        RequestVocabulary safeVocabulary = vocabulary == null ? RequestVocabulary.EMPTY : vocabulary;
        if (EmptyBody.isEmpty(responseBody)) {
            List<String> fallbackTokens = tokens(StringUtils.defaultString(fallbackDetails), safeVocabulary);
            return new ErrorSignature(EMPTY_TYPE, fallbackTokens, "");
        }
        ErrorCause cause = ErrorBodyExtraction.extract(responseBody, contract);
        List<String> tokens = messageTokens(cause.messages(), safeVocabulary, responseBody);
        boolean withoutFrame = cause.stackFrame().isEmpty();
        var field = withoutFrame ? RequestFields.candidate(tokens, safeVocabulary) : null;
        var mentions = withoutFrame ? RequestFields.mentions(tokens, safeVocabulary) : List.<ErrorSignature.Field>of();
        return new ErrorSignature(maskErrorType(cause, safeVocabulary), tokens, cause.stackFrame(), identityCode(cause, safeVocabulary),
                field, mentions);
    }

    /**
     * The typed identity of an error, which comparison prefers over its free-text message: an exception class or code
     * read from a code field, an accompanying application code, and a specific problem type. Free text never yields one.
     */
    private static String identityCode(ErrorCause cause, RequestVocabulary vocabulary) {
        String type = isKeptCode(cause, vocabulary) || (cause.type().fromCodeField() && StringUtils.isNumeric(cause.errorType()))
                ? cause.errorType() : "";
        String problemType = ErrorTypeCodes.isGenericProblemType(cause.type().problemType()) ? "" : problemTypeId(cause).orElse("");
        return Stream.of(type, additionalCode(cause, vocabulary), problemType).filter(StringUtils::isNotEmpty)
                .filter(Predicate.not(ErrorTypeCodes::isGeneric)).collect(Collectors.joining(" "));
    }

    private static String additionalCode(ErrorCause cause, RequestVocabulary vocabulary) {
        String code = cause.type().additionalCode();
        boolean identifying = (ErrorTypeCodes.isCode(code) || StringUtils.isNumeric(code)) && !vocabulary.values().contains(code);
        return identifying ? code : "";
    }

    // Never expose arbitrary URLs in a template, even when they identify a distinct problem.
    private static Optional<String> problemTypeId(ErrorCause cause) {
        String problemType = cause.type().problemType();
        return problemType.isEmpty() ? Optional.empty()
                : Optional.of("type-" + DigestUtils.sha256Hex(GenericMasks.stableTypeUri(problemType)).substring(0, 12));
    }

    /**
     * Error types are partition keys, so variable parts must be masked (e.g. {@code {"error": "User 123 not found"}}),
     * but numeric error codes such as {@code 404} or {@code 1001} identify the error and are kept, and so are codes
     * such as {@code USR-001} that a code or type field holds, see {@link ErrorTypeCodes}.
     */
    private static String maskErrorType(ErrorCause cause, RequestVocabulary vocabulary) {
        String errorType = cause.errorType();
        String masked = StringUtils.isNumeric(errorType) || isKeptCode(cause, vocabulary) ? errorType : maskText(errorType, vocabulary).strip();
        String type = Stream.of(masked, additionalCode(cause, vocabulary)).filter(StringUtils::isNotEmpty).collect(Collectors.joining(" "));
        return problemTypeId(cause).map(id -> type + " [" + id + "]").orElse(type);
    }

    private static boolean isKeptCode(ErrorCause cause, RequestVocabulary vocabulary) {
        return cause.type().fromCodeField() && ErrorTypeCodes.isCode(cause.errorType()) && !vocabulary.values().contains(cause.errorType());
    }

    /**
     * Masks every message on its own, then keeps at most {@value #MAX_MESSAGES} distinct masked messages in sorted
     * order: the same validation rule gives the same template whatever the order or number of violating fields.
     */
    private static List<String> messageTokens(List<String> messages, RequestVocabulary vocabulary, String body) {
        String input = soleInput(vocabulary, body);
        String masked = messages.stream().flatMap(ErrorSignatureMasker::validatorMessages)
                .map(message -> maskIndexedCharacters(message, input))
                .map(message -> String.join(" ", tokens(message, vocabulary)))
                .filter(StringUtils::isNotEmpty).distinct().sorted().limit(MAX_MESSAGES)
                .collect(Collectors.joining("; "));
        return WHITESPACE.splitAsStream(masked).filter(StringUtils::isNotEmpty).limit(MAX_TOKENS).toList();
    }

    /**
     * Applies the value and generic masks to free text, without tokenizing it.
     *
     * @param text       the text to mask
     * @param vocabulary the vocabulary of the request whose echoed values should be masked
     * @return the masked text
     */
    static String maskText(String text, RequestVocabulary vocabulary) {
        String withoutInput = maskQuotedFragments(maskSentValues(text, vocabulary), vocabulary.values());
        String normalized = GenericMasks.normalizeForClustering(withoutInput);
        return BRACKETED.matcher(normalized).replaceAll(match ->
                Matcher.quoteReplacement(RequestFields.bracketed(match.group(), vocabulary)));
    }

    /**
     * Masks quoted text that is part of a sent value: servers often echo a transformed fragment of the input, e.g.
     * {@code For input string: "a14f5"} for a sent {@code 0xa14f5}.
     */
    private static String maskQuotedFragments(String text, Set<String> values) {
        if (values.isEmpty()) {
            return text;
        }
        return maskQuotedFragments(maskQuotedFragments(text, values, DOUBLE_QUOTED, "\""), values, SINGLE_QUOTED, "'");
    }

    // go-playground/validator repeats the field in a struct namespace. Each violation becomes a located message.
    private static Stream<String> validatorMessages(String message) {
        List<String> violations = GO_VALIDATOR.matcher(message).results()
                .map(match -> "%s: Field validation failed on the '%s' tag".formatted(match.group(1), match.group(2))).toList();
        return violations.isEmpty() ? Stream.of(message) : violations.stream();
    }

    // Validation items carry their own input. Never second-guess them with an unrelated request value.
    private static String soleInput(RequestVocabulary vocabulary, String body) {
        if (vocabulary.values().size() != 1 || vocabulary.fieldNames().size() > 1 || body.contains("\"input\"")) {
            return "";
        }
        return vocabulary.values().iterator().next();
    }

    private static String maskIndexedCharacters(String message, String input) {
        if (input.isEmpty()) {
            return message;
        }
        return CHARACTER_AT_OFFSET.matcher(message).replaceAll(match -> Matcher.quoteReplacement(
                input.startsWith(match.group(2), Integer.parseInt(match.group(4)))
                        ? match.group(1) + INPUT + match.group(1) + match.group(3) : match.group()));
    }

    private static String maskQuotedFragments(String text, Set<String> values, Pattern quoted, String quote) {
        return quoted.matcher(text).replaceAll(match -> Matcher.quoteReplacement(
                maskedFragment(match.group(1), text, values, quote)));
    }

    private static String maskedFragment(String fragment, String text, Set<String> values, String quote) {
        if (fragment.length() == 1 && values.size() == 1 && values.iterator().next().startsWith(fragment)
                && text.contains(quote + fragment + quote + ", \"<INPUT>\"")) {
            return quote + QuotedFragments.MASKED + quote;
        }
        return quote + (isSentFragment(fragment, values) ? INPUT : fragment) + quote;
    }

    /**
     * A fragment must cover at least half of the sent value, so a quoted word that merely occurs inside a longer value
     * (the validator tag {@code 'email'} for a sent {@code not-an-email}) is not mistaken for echoed input.
     */
    private static boolean isSentFragment(String quoted, Set<String> values) {
        return quoted.strip().length() >= MIN_FRAGMENT_LENGTH
                && values.stream().anyMatch(value -> value.contains(quoted) && 2 * quoted.length() >= value.length());
    }

    static List<String> tokens(String text, RequestVocabulary vocabulary) {
        List<String> rawTokens = WHITESPACE.splitAsStream(maskText(text, vocabulary).strip())
                .filter(StringUtils::isNotEmpty)
                .limit(MAX_TOKENS)
                .toList();
        return RequestFields.maskLocations(rawTokens, vocabulary);
    }

    /**
     * Masks sent values the generic masks would not fully mask. Values the generic masks already recognize (numbers,
     * UUIDs, timestamps...) are left to them, so the same message gets the same template whether or not the value
     * happened to be sent.
     */
    private static String maskSentValues(String text, RequestVocabulary vocabulary) {
        if (vocabulary.values().isEmpty()) {
            return text;
        }
        String first = Strings.CS.removeEnd(StringUtils.substringBefore(text, " "), ":");
        boolean namesField = vocabulary.fieldNames().contains(first);
        String masked = text;
        List<String> values = vocabulary.values().stream().map(String::strip)
                .filter(value -> isFreeText(value) || repeatedEcho(text, value)).sorted(LONGEST_FIRST).toList();
        for (String value : values) {
            masked = maskValue(masked, value, namesField && !value.equals(first));
        }
        return masked;
    }

    /**
     * A value the generic masks turn into a single placeholder (a number, a UUID, a timestamp...) is left to them.
     * Any other value, including attack payloads such as {@code ' OR '1'='1} that the generic masks would only
     * partially rewrite, is masked as a whole.
     */
    private static boolean isFreeText(String value) {
        if (value.isEmpty()) {
            return false;
        }
        String normalized = GenericMasks.normalizeErrorMessage(value);
        return !GENERIC_PLACEHOLDER.matcher(normalized).matches()
                && !FingerprintingContext.current().isCustomReplacement(normalized);
    }

    // A quoted echo and the same value inside an assignment should not become <INPUT> and NUM respectively.
    private static boolean repeatedEcho(String text, String value) {
        return value.length() >= MIN_FRAGMENT_LENGTH && text.contains("=" + value)
                && (text.contains("'" + value + "'") || text.contains("\"" + value + "\""));
    }

    private static String maskValue(String text, String value, boolean namesField) {
        // A short lower-case enum can coincide with ordinary prose. Look for a delimiter or a leading request field.
        boolean ambiguous = !namesField && !text.equals(value) && value.length() <= 8 && value.codePoints().allMatch(Character::isLowerCase);
        String masked = replaceLiteral(text, value, ambiguous);
        // A server-side string may end at NUL. Only trust the exact prefix next to an opening quote.
        int nul = value.indexOf('\0');
        if (nul >= 2) {
            String prefix = value.substring(0, nul);
            return Pattern.compile("(?U)(?<=['\"])" + Pattern.quote(prefix) + "(?!\\w)").matcher(masked).replaceAll(INPUT);
        }
        // Only try case conversions for distinctive data. A common word can name an unrelated rule.
        if (value.length() < 4 || value.codePoints().allMatch(Character::isLetter)) {
            return masked;
        }
        String upper = value.toUpperCase(Locale.ROOT);
        String lower = value.toLowerCase(Locale.ROOT);
        if (!upper.equals(value)) {
            masked = replaceLiteral(masked, upper, false);
        }
        return lower.equals(value) ? masked : replaceLiteral(masked, lower, false);
    }

    private static String replaceLiteral(String text, String value, boolean ambiguous) {
        if (!text.contains(value)) {
            return text;
        }
        String boundary = ambiguous ? "(?<=['\"`:=]|[:=] )" : "(?<!\\w)";
        Pattern standalone = Pattern.compile("(?U)" + boundary + Pattern.quote(value) + "(?!\\w)");
        return standalone.matcher(text).replaceAll(Matcher.quoteReplacement(INPUT));
    }
}
