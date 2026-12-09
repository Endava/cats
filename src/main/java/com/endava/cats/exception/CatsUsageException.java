package com.endava.cats.exception;

/**
 * Indicates an invalid user input or CLI configuration error that should terminate with exit code {@code 2}.
 */
public class CatsUsageException extends RuntimeException {

    public CatsUsageException(String message) {
        super(message);
    }

    public CatsUsageException(String message, Throwable cause) {
        super(message, cause);
    }
}
