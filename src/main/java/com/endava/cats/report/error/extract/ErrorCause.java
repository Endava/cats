package com.endava.cats.report.error.extract;

import com.endava.cats.report.error.fields.ErrorTypeFields.ErrorType;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

/**
 * The root cause extracted from an error response body, before any masking.
 *
 * @param type       error type with its structured identity, if available
 * @param messages   the error messages, including distinct validation rules
 * @param stackFrame the first application stack frame as {@code function@file:line}, or empty
 */
public record ErrorCause(ErrorType type, List<String> messages, String stackFrame) {
    static final ErrorCause EMPTY = new ErrorCause("", List.of(), "");

    public ErrorCause {
        messages = messages.stream().map(String::strip).filter(StringUtils::isNotEmpty).toList();
    }

    public ErrorCause(String errorType, List<String> messages, String stackFrame) {
        this(new ErrorType(errorType, false, "", ""), messages, stackFrame);
    }

    public String errorType() {
        return type.value();
    }

    static ErrorCause of(String errorType, String message, String stackFrame) {
        return new ErrorCause(errorType, List.of(message), stackFrame);
    }

    boolean isEmpty() {
        return errorType().isEmpty() && messages.isEmpty();
    }

    /**
     * Returns the messages in their original order, without duplicates, joined with {@code "; "}.
     *
     * @param maxMessages the maximum number of messages to keep
     * @return the joined messages
     */
    String detail(int maxMessages) {
        return String.join("; ", messages.stream().distinct().limit(maxMessages).toList());
    }
}
