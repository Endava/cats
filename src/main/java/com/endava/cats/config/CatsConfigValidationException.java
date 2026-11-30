package com.endava.cats.config;

/**
 * Thrown when a CATS project configuration file ({@code cats.yml} / {@code cats.yaml}) is missing,
 * uses the retired {@code .properties} format, cannot be parsed as YAML, or fails JSON Schema validation.
 */
public class CatsConfigValidationException extends RuntimeException {

    public CatsConfigValidationException(String message) {
        super(message);
    }

    public CatsConfigValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
