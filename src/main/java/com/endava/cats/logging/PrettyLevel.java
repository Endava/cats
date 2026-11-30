package com.endava.cats.logging;

import org.slf4j.event.Level;

/**
 * Semantic log levels supported by CATS, mapping each level to its underlying SLF4J level,
 * Unicode indicator symbol, and ANSI foreground color code.
 */
public enum PrettyLevel {
    TIMER(Level.INFO, "⏱", "32"),
    CONFIG(Level.INFO, "⚙", "90"),
    COMPLETE(Level.INFO, "☑", "32"),
    DEBUG(Level.DEBUG, "◯", "35"),
    ERROR(Level.ERROR, "✖", "31"),
    FAV(Level.INFO, "❤️", "35"),
    FATAL(Level.ERROR, "‼", "31"),
    INFO(Level.INFO, "ℹ", "34"),
    NOTE(Level.INFO, "●", "34"),
    STAR(Level.INFO, "★", "33"),
    START(Level.INFO, "▶", "32"),
    STOP(Level.INFO, "■", "31"),
    SKIP(Level.INFO, "≫", "34"),
    SUCCESS(Level.INFO, "✔", "32"),
    WARNING(Level.WARN, "⚠", "33"),
    TRACE(Level.TRACE, "👣", "37"),
    NONE(Level.INFO, "", "");

    private static final String ANSI_BOLD_PREFIX = "\u001B[1;";
    private static final String ANSI_RESET = "\u001B[0m";

    private final Level slf4jLevel;
    private final String symbol;
    private final String ansiColorCode;
    private final String coloredPrefix;
    private final String plainPrefix;

    PrettyLevel(Level slf4jLevel, String symbol, String ansiColorCode) {
        this.slf4jLevel = slf4jLevel;
        this.symbol = symbol;
        this.ansiColorCode = ansiColorCode;
        this.coloredPrefix = symbol.isEmpty() ? "" : "%s%sm%s%s ".formatted(ANSI_BOLD_PREFIX, ansiColorCode, symbol, ANSI_RESET);
        this.plainPrefix = symbol.isEmpty() ? "" : symbol + " ";
    }

    public Level slf4jLevel() {
        return slf4jLevel;
    }

    public String symbol() {
        return symbol;
    }

    public String ansiColorCode() {
        return ansiColorCode;
    }

    public String formatPrefix(boolean colorEnabled) {
        return colorEnabled ? coloredPrefix : plainPrefix;
    }
}
