package com.endava.cats.logging;

import org.slf4j.event.Level;
import org.slf4j.helpers.FormattingTuple;

import java.io.PrintStream;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * {@link PrettyLogger} implementation writing directly to standard output and standard error.
 * Calls to {@link #noFormat(String, Object...)} bypass level filtering so structured outputs
 * such as {@code --json} are always emitted to stdout.
 */
final class ConsolePrettyLogger extends PrettyLogger {
    static final ConsolePrettyLogger INSTANCE = new ConsolePrettyLogger();

    private final Supplier<PrintStream> out;
    private final Supplier<PrintStream> err;

    @SuppressWarnings("java:S106")
    private ConsolePrettyLogger() {
        this(() -> System.out, () -> System.err);
    }

    ConsolePrettyLogger(Supplier<PrintStream> out, Supplier<PrintStream> err) {
        this.out = Objects.requireNonNull(out, "out supplier must not be null");
        this.err = Objects.requireNonNull(err, "err supplier must not be null");
    }

    @Override
    protected void log(PrettyLevel level, String message, Object... params) {
        if (level != PrettyLevel.NONE && !isLevelEnabled(level)) {
            return;
        }
        PrintStream target = isStderrLevel(level) ? err.get() : out.get();
        target.println(renderLine(level, message, params));
    }

    private static boolean isStderrLevel(PrettyLevel level) {
        Level slf4jLevel = level.slf4jLevel();
        return slf4jLevel == Level.ERROR || slf4jLevel == Level.WARN;
    }

    private String renderLine(PrettyLevel level, String message, Object... params) {
        String prefix = level.formatPrefix(isColorEnabled());
        FormattingTuple tuple = format(message, params);
        String rendered = Objects.toString(tuple.getMessage(), "");
        Throwable throwable = tuple.getThrowable();
        if (throwable == null) {
            return prefix + rendered;
        }
        return rendered.isEmpty()
                ? prefix + throwable
                : "%s%s: %s".formatted(prefix, rendered, throwable);
    }
}
