package com.endava.cats.report.error.mask;

import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.http.HttpMethod;

import java.util.Arrays;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The quote policy of error-template masking. A quoted fragment is kept when it looks like a code identifier and
 * masked to {@code 'STR'} / {@code "STR"} otherwise, with the same rule for both quote styles:
 * <ul>
 *     <li>Java names the failing code in double quotes: {@code Cannot invoke "String.length()" because "val" is null};</li>
 *     <li>JavaScript, Python, Go and Fastify name it in single quotes: {@code (reading 'id')}, {@code KeyError: 'name'},
 *     {@code Field validation for 'Name' failed on the 'required' tag}.</li>
 * </ul>
 * Quoted identifiers are also <em>pinned</em>: the template miner never turns them into a wildcard, because two
 * messages that only differ by such an identifier come from two different crash sites or validation rules.
 * <p>
 * Sent values are masked to {@code <INPUT>} before this policy applies, so an identifier-like value echoed back by the
 * server is not kept. HTTP method names (all methods CATS sends, WebDAV included) are request data, not code, and are
 * masked.
 */
public final class QuotedFragments {
    static final String MASKED = "STR";
    private static final Pattern SINGLE_QUOTED = Pattern.compile("(?<![\\w'])'([^'\\n]{1,120})'(?![\\w'])");
    private static final Pattern DOUBLE_QUOTED = Pattern.compile("(?<![\\w\"])\"([^\"\\n]{1,200})\"(?![\\w\"])");
    private static final Pattern QUOTED_TOKEN = Pattern.compile("[^'\"`]*(['\"`])([^'\"`]+)\\1[^'\"`]*");
    private static final String HEX = "[a-fA-F0-9]{16}(?:[a-fA-F0-9]{8})?";
    private static final Pattern HEX_IDENTIFIER = Pattern.compile(HEX);
    private static final Pattern EMBEDDED_HEX = Pattern.compile("(\\p{L}\\h+)(['\"])(" + HEX + ")\\2(?=\\h+\\p{L})");
    private static final Pattern FINAL_HEX = Pattern.compile("(\\p{L}\\h+[\\p{L}\\p{M}]+[:=]?\\h+)(['\"])(" + HEX
            + ")\\2(?=[.!?…]*\\h*$)");
    private static final Pattern IDENTIFIER_HEAD = Pattern.compile("[\\p{L}_$][\\p{L}\\p{M}\\p{N}_$-]*|<[\\w$]+>");
    private static final Pattern IDENTIFIER_PART = Pattern.compile("[\\w$]+|<[\\w$]+>");
    private static final Pattern ARGUMENTS = Pattern.compile("\\([\\w$.,\\[\\] ]*\\)");
    private static final int MIN_IDENTIFIER_LENGTH = 1;
    private static final int MAX_IDENTIFIER_LENGTH = 64;
    private static final Set<String> HTTP_METHODS = Arrays.stream(HttpMethod.values()).map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());
    private static final Set<String> PLACEHOLDERS = Set.of(MASKED, "NUM", "PATH", "URL", "UUID", "HASH", "0xHASH", "IP", "TIMESTAMP");

    private QuotedFragments() {
    }

    /** Keep a terse label plus identifier literal. Two words of context can also precede a final reference. */
    static String maskEmbeddedReferences(String text) {
        if (text.indexOf('\'') < 0 && text.indexOf('"') < 0) {
            return text;
        }
        return maskHex(maskHex(text, EMBEDDED_HEX), FINAL_HEX);
    }

    private static String maskHex(String text, Pattern pattern) {
        return pattern.matcher(text).replaceAll(match -> isMixedHex(match.group(3))
                ? match.group(1) + match.group(2) + "HASH" + match.group(2) : match.group());
    }

    private static boolean isMixedHex(String value) {
        return value.chars().anyMatch(Character::isDigit) && value.chars().anyMatch(Character::isLetter);
    }

    /**
     * Masks every quoted fragment that is not a code identifier.
     *
     * @param text the text to mask
     * @return the text with {@code 'STR'} / {@code "STR"} in place of quoted data
     */
    static String maskData(String text) {
        return maskData(maskData(text, SINGLE_QUOTED, "'"), DOUBLE_QUOTED, "\"");
    }

    private static String maskData(String text, Pattern quoted, String quote) {
        return quoted.matcher(text).replaceAll(match -> Matcher.quoteReplacement(
                isCodeIdentifier(match.group(1)) || isPlaceholder(match.group(1)) ? match.group() : quote + MASKED + quote));
    }

    /**
     * Tells whether a token holds a quoted code identifier, e.g. {@code 'id')} or {@code "String.length()"}. Masking
     * placeholders such as {@code '<INPUT>'} or {@code 'NUM'} are not pinned.
     *
     * @param token a masked message token
     * @return {@code true} if the template miner must never generalize the token
     */
    public static boolean isPinned(String token) {
        Matcher matcher = QUOTED_TOKEN.matcher(token);
        int qualifier = token.indexOf('.');
        if (ErrorTypeCodes.isHexCode(token) || (qualifier > 0 && qualifier < token.indexOf('(') && isCodeIdentifier(token))) {
            return true;
        }
        return matcher.matches() && isCodeIdentifier(matcher.group(2)) && !isPlaceholder(matcher.group(2));
    }

    /**
     * Tells whether a token holds a quoted code expression — a qualified name ({@code 'java.lang.Double'}) or a call
     * ({@code "String.length()"}). Code expressions stay pinned even if a request field shares a substring.
     *
     * @param token a message token
     * @return {@code true} if the token is a quoted qualified name or method call
     */
    public static boolean isCodeExpression(String token) {
        Matcher matcher = QUOTED_TOKEN.matcher(token);
        if (!matcher.matches()) {
            return false;
        }
        String quoted = matcher.group(2);
        return quoted.indexOf('.') >= 0 || quoted.indexOf('(') >= 0;
    }

    private static boolean isCodeIdentifier(String quoted) {
        return quoted.length() >= MIN_IDENTIFIER_LENGTH && quoted.length() <= MAX_IDENTIFIER_LENGTH
                && !HTTP_METHODS.contains(quoted) && (matchesCodeIdentifier(quoted) || HEX_IDENTIFIER.matcher(quoted).matches()
                || ErrorTypeCodes.isHexCode(quoted));
    }

    private static boolean matchesCodeIdentifier(String quoted) {
        int arguments = quoted.indexOf('(');
        if (arguments >= 0 && !ARGUMENTS.matcher(quoted.substring(arguments)).matches()) {
            return false;
        }
        String name = arguments < 0 ? quoted : quoted.substring(0, arguments);
        String[] parts = name.split("\\.", -1);
        return IDENTIFIER_HEAD.matcher(parts[0]).matches()
                && Arrays.stream(parts).skip(1).allMatch(part -> IDENTIFIER_PART.matcher(part).matches());
    }

    static boolean isPlaceholder(String identifier) {
        return identifier.startsWith("<") || PLACEHOLDERS.contains(identifier)
                || FingerprintingContext.current().isCustomReplacement(identifier);
    }
}
