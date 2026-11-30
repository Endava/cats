package com.endava.cats.logging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * {@link PrettyLogger} implementation backed by an SLF4J {@link Logger}.
 */
final class Slf4jPrettyLogger extends PrettyLogger {
    private static final Object[] EMPTY_ARGS = new Object[0];
    private final Logger slf4jLogger;

    Slf4jPrettyLogger(Class<?> clazz) {
        this(LoggerFactory.getLogger(Objects.requireNonNull(clazz, "clazz must not be null")));
    }

    Slf4jPrettyLogger(Logger slf4jLogger) {
        this.slf4jLogger = Objects.requireNonNull(slf4jLogger, "slf4jLogger must not be null");
    }

    @Override
    protected void log(PrettyLevel level, String message, Object... params) {
        if (!isLevelEnabled(level) || !slf4jLogger.isEnabledForLevel(level.slf4jLevel())) {
            return;
        }
        String prefixedMessage = level.formatPrefix(isColorEnabled()) + Objects.toString(message, "");
        Object[] safeParams = params == null ? EMPTY_ARGS : params;
        delegate(level, prefixedMessage, safeParams);
    }

    private void delegate(PrettyLevel level, String prefixedMessage, Object[] params) {
        switch (level.slf4jLevel()) {
            case TRACE -> slf4jLogger.trace(prefixedMessage, params);
            case DEBUG -> slf4jLogger.debug(prefixedMessage, params);
            case INFO -> slf4jLogger.info(prefixedMessage, params);
            case WARN -> slf4jLogger.warn(prefixedMessage, params);
            case ERROR -> slf4jLogger.error(prefixedMessage, params);
        }
    }
}
