package com.endava.cats.util;

import org.fusesource.jansi.Ansi;

import static org.fusesource.jansi.Ansi.ansi;

/**
 * Utility methods for ANSI-formatted console output.
 * Provides consistent styling across the application.
 */
public abstract class AnsiUtils {

    private AnsiUtils() {
        // Utility class
    }

    /**
     * Formats text in green color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String green(Object value) {
        return ansi().fgGreen().a(value).reset().toString();
    }

    /**
     * Formats text in yellow color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String yellow(Object value) {
        return ansi().fgYellow().a(value).reset().toString();
    }

    /**
     * Formats text in blue color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String blue(Object value) {
        return ansi().fg(Ansi.Color.BLUE).a(value).reset().toString();
    }

    /**
     * Formats text in red color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String red(Object value) {
        return ansi().fg(Ansi.Color.RED).a(value).reset().toString();
    }

    /**
     * Formats text in cyan, the CATS accent color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String cyan(Object value) {
        return ansi().fgCyan().a(value).reset().toString();
    }

    /**
     * Formats text in bold cyan, the CATS accent color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String boldCyan(Object value) {
        return ansi().bold().fgCyan().a(value).reset().toString();
    }

    /**
     * Formats text in magenta.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String magenta(Object value) {
        return ansi().fgMagenta().a(value).reset().toString();
    }

    /**
     * Formats text in bright blue (readable on both dark and light terminal themes).
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String brightBlue(Object value) {
        return ansi().fgBrightBlue().a(value).reset().toString();
    }

    /**
     * Formats text as a compact inverse badge ({@code " FAIL "}) with bold black text on the given background color.
     * When colors are disabled the text is rendered as {@code [FAIL]} so it stays readable in plain logs.
     *
     * @param text       the badge text
     * @param background the badge background color
     * @return ANSI-formatted badge
     */
    public static String badge(String text, Ansi.Color background) {
        if (!Ansi.isEnabled()) {
            return "[" + text + "]";
        }
        return ansi().bold().fg(Ansi.Color.BLACK).bg(background).a(" " + text + " ").reset().toString();
    }

    /**
     * Formats text in bold.
     *
     * @param text the text to format
     * @return ANSI-formatted string
     */
    public static String bold(String text) {
        return ansi().bold().a(text).reset().toString();
    }

    /**
     * Formats text in bold blue color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String boldBlue(Object value) {
        return ansi().bold().fg(Ansi.Color.BLUE).a(value).reset().toString();
    }

    /**
     * Formats text in bold bright blue color.
     *
     * @param text the text to format
     * @return ANSI-formatted string
     */
    public static String boldBrightBlue(String text) {
        return ansi().bold().fgBrightBlue().a(text).reset().toString();
    }

    /**
     * Formats text in bold yellow color (theme-adaptive across dark and light terminals).
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String boldYellow(Object value) {
        return ansi().bold().fgYellow().a(value).reset().toString();
    }

    /**
     * Formats text in bold green color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String boldGreen(Object value) {
        return ansi().bold().fgGreen().a(value).reset().toString();
    }

    /**
     * Formats text in bold red color.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String boldRed(Object value) {
        return ansi().bold().fgRed().a(value).reset().toString();
    }

    /**
     * Formats text with a specific Ansi.Color (regular weight).
     *
     * @param value the value to format
     * @param color the Ansi color
     * @return ANSI-formatted string
     */
    public static String color(Object value, Ansi.Color color) {
        return ansi().fg(color).a(value).reset().toString();
    }

    /**
     * Formats text using SGR faint/dim ({@code \u001B[2m}), which adapts cleanly to both dark and light terminal themes.
     *
     * @param value the value to format
     * @return ANSI-formatted string
     */
    public static String dim(Object value) {
        return ansi().a(Ansi.Attribute.INTENSITY_FAINT).a(value).reset().toString();
    }

    /**
     * Formats text in bold with specific Ansi.Color.
     *
     * @param value the value to format
     * @param color the Ansi color
     * @return ANSI-formatted string
     */
    public static String boldColor(Object value, Ansi.Color color) {
        return ansi().bold().fg(color).a(value).reset().toString();
    }
}
