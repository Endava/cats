package com.endava.cats.logging;

/**
 * Factory for creating {@link PrettyLogger} instances backed by SLF4J or standard console streams.
 */
public final class PrettyLoggerFactory {
    private PrettyLoggerFactory() {
        // Factory class
    }

    public static PrettyLogger getLogger(Class<?> clazz) {
        return new Slf4jPrettyLogger(clazz);
    }

    public static PrettyLogger getConsoleLogger() {
        return ConsolePrettyLogger.INSTANCE;
    }
}
