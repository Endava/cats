package com.endava.cats.report.error.mask;

import com.endava.cats.config.FingerprintingContext;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Recognizes error codes such as {@code USR-001}, {@code err-01}, {@code E_42}, {@code auth.token.expired} or
 * {@code ERR:12}. They identify the error, so error templates keep them verbatim instead of masking their digits.
 * <p>
 * A code is a single token of letters and digits, optionally joined by {@code - _ . :}. Per-occurrence values that
 * look alike are not codes, otherwise every order id would become its own template: UUIDs, hashes (32 or more hex
 * digits), timestamps and anything holding a run of {@value #MAX_DIGIT_RUN} or more digits ({@code ORD-83749213}).
 * Explicit hexadecimal codes such as HRESULTs are an exception to the digit-run rule.
 */
public final class ErrorTypeCodes {
    private static final int MAX_LENGTH = 64;
    private static final int MAX_DIGIT_RUN = 6;
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9]+(?:[-_.:][A-Za-z0-9]+)*+");
    private static final Pattern HEX_CODE = Pattern.compile("0[xX][0-9a-fA-F]{1,8}");
    private static final Pattern LETTER = Pattern.compile("[A-Za-z]");
    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^A-Za-z0-9]");
    private static final Pattern GENERIC_PROBLEM_TYPE = Pattern.compile(
            "(?i)^https?://(?:www\\.)?(?:tools\\.ietf\\.org|datatracker\\.ietf\\.org|rfc-editor\\.org|developer\\.mozilla\\.org|httpstatuses\\.\\w+)/");
    private static final Set<String> GENERIC_CODES = Set.of("ERROR", "ERRORS", "EXCEPTION", "FAILURE", "FAILED", "UNKNOWN", "UNKNOWNERROR",
            "INTERNAL", "INTERNALERROR", "INTERNALSERVERERROR", "SERVERERROR", "GENERALERROR", "GENERICERROR", "SYSTEMERROR",
            "UNEXPECTEDERROR", "UNEXPECTEDEXCEPTION", "UNHANDLEDERROR", "UNHANDLEDEXCEPTION", "TECHNICALERROR", "APPLICATIONERROR",
            "RUNTIMEERROR", "FATALERROR", "CRITICALERROR",
            "BADREQUEST", "INVALIDREQUEST", "VALIDATIONERROR", "VALIDATIONFAILED", "VALIDATIONEXCEPTION", "UNAUTHORIZED",
            "UNAUTHENTICATED", "FORBIDDEN", "PERMISSIONDENIED", "NOTFOUND", "METHODNOTALLOWED", "NOTACCEPTABLE", "CONFLICT", "GONE",
            "UNSUPPORTEDMEDIATYPE", "UNPROCESSABLEENTITY", "UNPROCESSABLECONTENT", "TOOMANYREQUESTS", "NOTIMPLEMENTED",
            "BADGATEWAY", "SERVICEUNAVAILABLE", "GATEWAYTIMEOUT", "UNAVAILABLE", "DEADLINEEXCEEDED");
    private static final List<Pattern> PER_OCCURRENCE = List.of(
            Pattern.compile("\\d{%d,}".formatted(MAX_DIGIT_RUN)),
            Pattern.compile("[0-9a-fA-F]{32,}"),
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"),
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}"));

    private ErrorTypeCodes() {
    }

    static boolean isHexCode(String value) {
        return value.startsWith("0") && HEX_CODE.matcher(value).matches();
    }

    /**
     * Tells whether a value is an error code that identifies the error.
     *
     * @param value an error type read from a code or type field
     * @return {@code true} if the value must be kept as it is
     */
    static boolean isCode(String value) {
        if (isHexCode(value)) {
            return true;
        }
        return value.length() <= MAX_LENGTH && CODE.matcher(value).matches() && LETTER.matcher(value).find()
                && !isPerOccurrence(value);
    }

    /**
     * Tells whether a code only restates an HTTP status or a broad category, so it cannot tell failures apart.
     *
     * @param value an error code or exception class
     * @return {@code true} for codes such as {@code INTERNAL_SERVER_ERROR}, {@code BadRequest} or {@code VALIDATION_ERROR}
     */
    static boolean isGeneric(String value) {
        return GENERIC_CODES.contains(NON_ALPHANUMERIC.matcher(value).replaceAll("").toUpperCase(Locale.ROOT))
                || FingerprintingContext.current().isGenericCode(value);
    }

    /**
     * Tells whether a problem type URI is a generic reference to an HTTP status, such as the RFC 9110 section links that
     * ASP.NET Core uses for every validation error.
     *
     * @param uri the problem type URI, or empty
     * @return {@code true} for a status reference
     */
    static boolean isGenericProblemType(String uri) {
        return GENERIC_PROBLEM_TYPE.matcher(uri).find()
                || FingerprintingContext.current().isGenericProblemType(uri);
    }

    static boolean isPerOccurrence(String value) {
        return PER_OCCURRENCE.stream().anyMatch(pattern -> pattern.matcher(value).find());
    }
}
