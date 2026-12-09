package com.endava.cats.logging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.Objects;

/**
 * {@link PrettyLogger} implementation backed by an SLF4J {@link Logger}.
 * Emits clean, bracket-free output outside active tests, a compact muted {@code #id fuzzer} prefix
 * during detailed test execution ({@code -vv}/{@code -vvv}), and the short logger class name on
 * {@code DEBUG}/{@code TRACE} lines ({@code -vvv}).
 */
final class Slf4jPrettyLogger extends PrettyLogger {
    private static final Object[] EMPTY_ARGS = new Object[0];
    private static final String MDC_TEST_ID = "id";
    private static final String MDC_FUZZER = "fuzzer";
    private static final String ANSI_DIM = "\u001B[2m";
    private static final String ANSI_RESET = "\u001B[0m";

    private final Logger slf4jLogger;
    private final String shortLoggerName;

    Slf4jPrettyLogger(Class<?> clazz) {
        this(LoggerFactory.getLogger(Objects.requireNonNull(clazz, "clazz must not be null")));
    }

    Slf4jPrettyLogger(Logger slf4jLogger) {
        this.slf4jLogger = Objects.requireNonNull(slf4jLogger, "slf4jLogger must not be null");
        this.shortLoggerName = extractShortName(slf4jLogger.getName());
    }

    @Override
    protected void log(PrettyLevel level, String message, Object... params) {
        if (!isLevelEnabled(level) || !slf4jLogger.isEnabledForLevel(level.slf4jLevel())) {
            return;
        }
        boolean color = isColorEnabled();
        String prefixedMessage = formatContextPrefix(level, color)
                + level.formatPrefix(color)
                + formatDebugSourcePrefix(level, color)
                + Objects.toString(message, "");
        Object[] safeParams = params == null ? EMPTY_ARGS : params;
        delegate(level, prefixedMessage, safeParams);
    }

    private static String formatContextPrefix(PrettyLevel level, boolean color) {
        if (level == PrettyLevel.NONE) {
            return "";
        }
        String testId = sanitizeMdcValue(MDC.get(MDC_TEST_ID));
        String fuzzer = sanitizeMdcValue(MDC.get(MDC_FUZZER));
        if (testId.isEmpty() && fuzzer.isEmpty()) {
            return "";
        }
        String raw;
        if (!testId.isEmpty() && !fuzzer.isEmpty()) {
            raw = "#%-4s %-6s ".formatted(testId, fuzzer);
        } else if (!testId.isEmpty()) {
            raw = "#%-4s ".formatted(testId);
        } else {
            raw = "%-6s ".formatted(fuzzer);
        }
        return color ? ANSI_DIM + raw + ANSI_RESET : raw;
    }

    private String formatDebugSourcePrefix(PrettyLevel level, boolean color) {
        if ((level != PrettyLevel.DEBUG && level != PrettyLevel.TRACE) || shortLoggerName.isEmpty()) {
            return "";
        }
        String tag = shortLoggerName + " · ";
        return color ? ANSI_DIM + tag + ANSI_RESET : tag;
    }

    private static String sanitizeMdcValue(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String stripped = value.strip();
        return stripped.startsWith("*") && stripped.endsWith("*") ? "" : stripped;
    }

    private static String extractShortName(String loggerName) {
        if (loggerName == null || loggerName.isBlank()) {
            return "";
        }
        int lastDot = loggerName.lastIndexOf('.');
        return lastDot >= 0 && lastDot + 1 < loggerName.length()
                ? loggerName.substring(lastDot + 1)
                : loggerName;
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
