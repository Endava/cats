package com.endava.cats.logging;

import org.slf4j.helpers.FormattingTuple;
import org.slf4j.helpers.MessageFormatter;

/**
 * Abstract semantic logger used across CATS to emit icon-prefixed, color-aware messages.
 */
public abstract class PrettyLogger {
    protected PrettyLogger() {
        // Allow subclassing and Mockito spies/mocks
    }

    public static void enableLevels(PrettyLevel... levels) {
        PrettyLogConfig.enableLevels(levels);
    }

    public static void disableLevels(PrettyLevel... levels) {
        PrettyLogConfig.disableLevels(levels);
    }

    public static void enableColors() {
        PrettyLogConfig.enableColors();
    }

    public static void disableColors() {
        PrettyLogConfig.disableColors();
    }

    public static boolean isColorEnabled() {
        return PrettyLogConfig.isColorEnabled();
    }

    public static boolean isLevelEnabled(PrettyLevel level) {
        return PrettyLogConfig.isLevelEnabled(level);
    }

    public void noFormat(String message, Object... params) {
        log(PrettyLevel.NONE, message, params);
    }

    public void trace(String message, Object... params) {
        log(PrettyLevel.TRACE, message, params);
    }

    public void debug(String message, Object... params) {
        log(PrettyLevel.DEBUG, message, params);
    }

    public void info(String message, Object... params) {
        log(PrettyLevel.INFO, message, params);
    }

    public void note(String message, Object... params) {
        log(PrettyLevel.NOTE, message, params);
    }

    public void config(String message, Object... params) {
        log(PrettyLevel.CONFIG, message, params);
    }

    public void timer(String message, Object... params) {
        log(PrettyLevel.TIMER, message, params);
    }

    public void start(String message, Object... params) {
        log(PrettyLevel.START, message, params);
    }

    public void stop(String message, Object... params) {
        log(PrettyLevel.STOP, message, params);
    }

    public void complete(String message, Object... params) {
        log(PrettyLevel.COMPLETE, message, params);
    }

    public void star(String message, Object... params) {
        log(PrettyLevel.STAR, message, params);
    }

    public void fav(String message, Object... params) {
        log(PrettyLevel.FAV, message, params);
    }

    public void success(String message, Object... params) {
        log(PrettyLevel.SUCCESS, message, params);
    }

    public void skip(String message, Object... params) {
        log(PrettyLevel.SKIP, message, params);
    }

    public void warn(String message, Object... params) {
        log(PrettyLevel.WARNING, message, params);
    }

    public void warning(String message, Object... params) {
        log(PrettyLevel.WARNING, message, params);
    }

    public void error(String message, Object... params) {
        log(PrettyLevel.ERROR, message, params);
    }

    public void fatal(String message, Object... params) {
        log(PrettyLevel.FATAL, message, params);
    }

    protected abstract void log(PrettyLevel level, String message, Object... params);

    protected static FormattingTuple format(String message, Object... params) {
        return MessageFormatter.arrayFormat(message, params);
    }
}
