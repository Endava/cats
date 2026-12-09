package com.endava.cats.logging;

import org.slf4j.event.Level;

/**
 * Semantic log levels supported by CATS, mapping each level to its underlying SLF4J level,
 * Unicode indicator symbol, and ANSI foreground color code.
 */
public enum PrettyLevel {
    TIMER(Level.INFO, "◦", "1;32"),
    CONFIG(Level.INFO, "·", "2"),
    COMPLETE(Level.INFO, "✔", "1;32"),
    DEBUG(Level.DEBUG, "◦", "2"),
    ERROR(Level.ERROR, "✖", "1;31"),
    FAV(Level.INFO, "◆", "1;36"),
    FATAL(Level.ERROR, "✖", "1;31"),
    INFO(Level.INFO, "ℹ", "1;34"),
    NOTE(Level.INFO, "·", "2"),
    STAR(Level.INFO, "★", "1;33"),
    START(Level.INFO, "▶", "1;32"),
    STOP(Level.INFO, "■", "1;31"),
    SKIP(Level.INFO, "»", "2"),
    SUCCESS(Level.INFO, "✔", "1;32"),
    WARNING(Level.WARN, "⚠", "1;33"),
    TRACE(Level.TRACE, "·", "2"),
    NONE(Level.INFO, "", "");

    private static final String ANSI_CSI_PREFIX = "\u001B[";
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
        this.coloredPrefix = symbol.isEmpty() ? "" : "%s%sm%s%s ".formatted(ANSI_CSI_PREFIX, ansiColorCode, symbol, ANSI_RESET);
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
