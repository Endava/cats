package com.endava.cats.report.problem;

import com.endava.cats.config.FingerprintingContext;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Base and runtime exception classes of common platforms. Without a stack frame such a class names a whole category of
 * failures, so error trackers key it together with its message, the way Sentry groups by type and value when an event
 * has no stack trace. Specific classes such as {@code PatternSyntaxException} identify the failure on their own.
 */
final class GenericExceptions {
    private static final Pattern NAMESPACE = Pattern.compile(".*[.$:\\\\/]");
    private static final Set<String> NAMES = Set.of(
            "NullPointerException", "IllegalArgumentException", "IllegalStateException", "RuntimeException", "Exception", "Throwable",
            "UnsupportedOperationException", "ClassCastException", "IndexOutOfBoundsException", "ArithmeticException",
            "NumberFormatException", "IOException", "SQLException", "ServletException", "NestedServletException",
            "WebApplicationException", "DataAccessException", "DataIntegrityViolationException", "PersistenceException",
            "HttpMessageNotReadableException", "HttpMessageConversionException", "MethodArgumentTypeMismatchException",
            "ConversionFailedException", "TypeMismatchException", "JsonMappingException", "JsonParseException", "JsonProcessingException",
            "NullReferenceException", "ArgumentException", "ArgumentNullException", "InvalidOperationException", "SystemException",
            "TypeError", "ValueError", "KeyError", "AttributeError", "IndexError", "RuntimeError", "AssertionError",
            "Error", "RangeError", "ReferenceError", "NoMethodError", "StandardError", "ArgumentError");

    private GenericExceptions() {
    }

    /**
     * Tells whether a typed code is only a generic exception class, matched by its simple name.
     *
     * @param code the typed code of a message variant
     * @return {@code true} for codes such as {@code java.lang.NullPointerException} or {@code TypeError}
     */
    static boolean isGeneric(String code) {
        if (code.isBlank()) {
            return false;
        }
        if (FingerprintingContext.current().isGenericCode(code)) {
            return true;
        }
        return code.chars().noneMatch(Character::isWhitespace) && NAMES.contains(NAMESPACE.matcher(code).replaceFirst(""));
    }
}
