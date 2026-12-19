package com.endava.cats.util;

import org.apache.commons.lang3.StringUtils;
import org.fusesource.jansi.Ansi;
import picocli.CommandLine;

import java.util.Collection;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;

/**
 * Utility class for console-related operations.
 */
public abstract class ConsoleUtils {
    private static final String QUARKUS_PROXY_SUFFIX = "_Subclass";
    private static final String REGEX_TO_REMOVE_FROM_FUZZER_NAMES = "Fuzzer";

    private static final Pattern ANSI_REMOVE_PATTERN = Pattern.compile("\u001B\\[[;\\d]*[A-Za-z]|\u001B]8;;[^\u001B\u0007]*(?:\u001B\\\\|\u0007)");
    public static final String SEPARATOR = "  ";

    private static final int DEFAULT_TERMINAL_WIDTH = 80;

    /**
     * The width of the terminal.
     * <p>
     * Size is cached, so it won't reach to width changes during run.
     */
    private static int terminalWidth = DEFAULT_TERMINAL_WIDTH;

    /**
     * Deferred terminal width detection registered for commands that do not detect eagerly; resolved at most once,
     * on the first {@link #getTerminalWidth()} call, so commands that never need the width never pay the detection cost.
     */
    private static final AtomicReference<IntSupplier> PENDING_WIDTH_SOURCE = new AtomicReference<>();

    private ConsoleUtils() {
        //ntd
    }

    /**
     * Initialize the terminal width.
     *
     * @param spec The command spec.
     */
    public static synchronized void initTerminalWidth(CommandLine.Model.CommandSpec spec) {
        PENDING_WIDTH_SOURCE.set(null);
        terminalWidth = detectWidth(() -> spec.usageMessage().width());
    }

    /**
     * Registers lazy terminal width detection: nothing is detected now; the width is detected once, the first time
     * {@link #getTerminalWidth()} is called. An eager {@link #initTerminalWidth(CommandLine.Model.CommandSpec)} call
     * discards the pending detection.
     *
     * @param spec The command spec.
     */
    public static synchronized void registerTerminalWidthSource(CommandLine.Model.CommandSpec spec) {
        PENDING_WIDTH_SOURCE.set(() -> spec.usageMessage().width());
    }

    /**
     * Get the width of the terminal, resolving a pending lazy detection on first use.
     *
     * @return the terminal width in columns
     */
    public static int getTerminalWidth() {
        if (PENDING_WIDTH_SOURCE.get() != null) {
            resolvePendingWidth();
        }
        return terminalWidth;
    }

    private static synchronized void resolvePendingWidth() {
        IntSupplier source = PENDING_WIDTH_SOURCE.getAndSet(null);
        if (source != null) {
            terminalWidth = detectWidth(source);
        }
    }

    private static int detectWidth(IntSupplier source) {
        try {
            return source.getAsInt();
        } catch (RuntimeException _) {
            return DEFAULT_TERMINAL_WIDTH;
        }
    }

    /**
     * Center a string with ANSI color, applying padding and using the specified color.
     *
     * @param str     The input string.
     * @param padding The padding size.
     * @param color   The ANSI color to apply.
     * @return The centered string with ANSI color.
     */
    public static String centerWithAnsiColor(String str, int padding, Ansi.Color color) {
        String strAnsi = AnsiUtils.boldColor(str, color);
        int paddingLength = strAnsi.length() - str.length() + padding;
        return StringUtils.center(strAnsi, paddingLength, "*");
    }

    /**
     * Sanitize a fuzzer name by removing a specific suffix.
     *
     * @param currentName The current fuzzer name.
     * @return The sanitized fuzzer name.
     */
    public static String sanitizeFuzzerName(String currentName) {
        return currentName.replace(QUARKUS_PROXY_SUFFIX, "");
    }

    /**
     * Remove the {@code Fuzzer} suffix from a fuzzer name.
     *
     * @param currentName The current fuzzer name.
     * @return The modified fuzzer name.
     */
    public static String removeFuzzerSuffix(String currentName) {
        return currentName.replace(REGEX_TO_REMOVE_FROM_FUZZER_NAMES, "");
    }

    /**
     * Returns the canonical short fuzzer name for the given fuzzer class (for example {@code "HappyPath"} for {@code HappyPathFuzzer.class}).
     *
     * @param fuzzerClass the fuzzer class
     * @return the canonical short fuzzer name
     */
    public static String simpleFuzzerName(Class<?> fuzzerClass) {
        if (fuzzerClass == null) {
            return "";
        }
        return removeFuzzerSuffix(sanitizeFuzzerName(fuzzerClass.getSimpleName()));
    }

    /**
     * Checks whether a reported or CLI fuzzer name matches the given fuzzer class after normalizing suffixes.
     *
     * @param candidateName the candidate fuzzer name string
     * @param fuzzerClass   the target fuzzer class
     * @return {@code true} if the normalized names match case-insensitively
     */
    public static boolean matchesFuzzer(String candidateName, Class<?> fuzzerClass) {
        if (StringUtils.isBlank(candidateName) || fuzzerClass == null) {
            return false;
        }
        String normalizedCandidate = removeFuzzerSuffix(sanitizeFuzzerName(candidateName.trim()));
        return normalizedCandidate.equalsIgnoreCase(simpleFuzzerName(fuzzerClass));
    }

    /**
     * Checks whether a reported or CLI fuzzer name matches any of the given fuzzer classes.
     *
     * @param candidateName the candidate fuzzer name string
     * @param fuzzerClasses the collection of fuzzer classes to test against
     * @return {@code true} if the candidate matches at least one class
     */
    public static boolean matchesAnyFuzzer(String candidateName, Collection<Class<?>> fuzzerClasses) {
        if (StringUtils.isBlank(candidateName) || fuzzerClasses == null || fuzzerClasses.isEmpty()) {
            return false;
        }
        String normalizedCandidate = removeFuzzerSuffix(sanitizeFuzzerName(candidateName.trim()));
        return fuzzerClasses.stream()
                .anyMatch(clazz -> normalizedCandidate.equalsIgnoreCase(simpleFuzzerName(clazz)));
    }

    /**
     * Get the type of the terminal.
     *
     * @return The terminal type or "unknown" if unable to determine.
     */
    public static String getTerminalType() {
        String terminalType = System.getenv("TERM");
        if (terminalType != null && !terminalType.isEmpty()) {
            return terminalType;
        }

        return "unknown";
    }

    /**
     * Get the user's shell environment variable.
     *
     * @return The shell or "unknown" if the environment variable is not set.
     */
    public static String getShell() {
        return Optional.ofNullable(System.getenv("SHELL")).orElse("unknown");
    }

    /**
     * Render a progress row on the same console row.
     *
     * @param path     The path being processed.
     * @param progress The progress character to be displayed.
     */
    public static void renderSameRow(String path, char progress) {
        renderRow("\r", path, progress);
    }

    /**
     * Render a progress row on a new console row.
     *
     * @param path     The path being processed.
     * @param progress The progress character to be displayed.
     */
    public static void renderNewRow(String path, char progress) {
        renderRow(System.lineSeparator(), path, progress);
    }

    /**
     * Strips ANSI CSI escape sequences from the given text.
     *
     * @param text the input text, possibly containing ANSI escape sequences
     * @return plain text with ANSI sequences removed
     */
    public static String stripAnsi(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return ANSI_REMOVE_PATTERN.matcher(text).replaceAll("");
    }

    /**
     * Returns the visible character length of a string after stripping ANSI CSI escape sequences.
     *
     * @param text the input text, possibly containing ANSI escape sequences
     * @return the number of visible characters
     */
    public static int visibleLength(String text) {
        return stripAnsi(text).length();
    }

    /**
     * Render a pre-formatted progress row directly to stderr with the given prefix (e.g. {@code "\r"} or line separator).
     *
     * @param prefix line prefix controlling overwrite vs new line
     * @param row    pre-styled row content
     */
    @SuppressWarnings("java:S106")
    public static void renderRawRow(String prefix, String row) {
        String clearToEnd = Ansi.isEnabled() ? "\033[K" : "";
        System.err.print(prefix + row + clearToEnd);
        System.err.flush();
    }

    /**
     * Render a progress row with a specific prefix.
     *
     * @param prefix The prefix for the progress row.
     * @param path   The path being processed.
     */
    @SuppressWarnings("java:S106")
    public static void renderRow(String prefix, String path, char progressChar) {
        int visible = visibleLength(path);
        int dots = Math.max(getTerminalWidth() - visible - 2, 1);
        int separatorIndex = path.lastIndexOf(SEPARATOR);
        String firstPart = path.substring(0, separatorIndex);
        String secondPart = path.substring(separatorIndex + 1);
        String toPrint = AnsiUtils.bold(prefix + firstPart + " " + ".".repeat(dots) + secondPart + " " + progressChar);

        // write progress to stderr so stdout remains clean for machine-readable output
        System.err.print(toPrint);
        System.err.flush();
    }

    /**
     * Get the number of console columns, subtracting a specified value.
     *
     * @param toSubtract The value to subtract from the total number of columns.
     * @return The adjusted number of columns.
     */
    public static int getConsoleColumns(int toSubtract) {
        return getTerminalWidth() - toSubtract;
    }

    /**
     * Render a header in the console with surrounding equals signs.
     *
     * @param header The header text to be rendered.
     */
    @SuppressWarnings("java:S106")
    public static void renderHeader(String header) {
        System.err.println();
        int equalsNo = (getTerminalWidth() - header.length()) / 2;
        System.err.println(AnsiUtils.bold("=".repeat(equalsNo) + header + "=".repeat(equalsNo)));
    }

    /**
     * Prints the given message to the console on the same row and then moves the cursor to a new line.
     *
     * @param message the message
     */
    @SuppressWarnings("java:S106")
    public static void renderSameRowAndMoveToNextLine(String message) {
        int spacesToAdd = Math.max(getConsoleColumns(message.length()), 0);

        // write progress to stderr so stdout remains clean for machine-readable output
        System.err.print("\r" + message + " ".repeat(spacesToAdd) + "\n");
    }

    /**
     * Print a single plain line to stderr (keeping stdout clean for machine-readable output).
     *
     * @param message the line to print
     */
    @SuppressWarnings("java:S106")
    public static void renderLine(String message) {
        System.err.println(message);
    }

    /**
     * Print an empty line to the console.
     */
    @SuppressWarnings("java:S106")
    public static void emptyLine() {
        System.err.println();
    }

    /**
     * Returns the canonical dimmed middle-dot separator ({@code " · "}) used across CATS console output.
     *
     * @return styled separator string
     */
    public static String dotSeparator() {
        return " " + AnsiUtils.dim("·") + " ";
    }

    /**
     * Returns a subtle dimmed horizontal hairline of the given width.
     *
     * @param width number of hairline cells
     * @return styled hairline string
     */
    public static String hairline(int width) {
        return AnsiUtils.dim("─".repeat(Math.max(width, 1)));
    }

    /**
     * Formats an integer with US/root thousands separators (e.g. {@code 56,061}) for scannable console summaries.
     *
     * @param value the count to format
     * @return formatted integer string
     */
    public static String formatNumber(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    /**
     * Formats a count with thousands separators and simple English singular/plural noun agreement
     * (e.g. {@code 1 path}, {@code 223 paths}, {@code 1,200 tests}).
     *
     * @param count    the numeric count
     * @param singular singular noun form
     * @return formatted count and noun
     */
    public static String pluralize(long count, String singular) {
        return "%s %s%s".formatted(formatNumber(count), singular, count == 1L ? "" : "s");
    }

    /**
     * Formats an elapsed duration in milliseconds using compact human-readable precision
     * ({@code 240ms}, {@code 13.6s}, {@code 18m54s}, {@code 1h10m}).
     *
     * @param elapsedMillis elapsed duration in milliseconds
     * @return formatted duration string
     */
    public static String formatDurationMillis(long elapsedMillis) {
        long millis = Math.max(0L, elapsedMillis);
        if (millis < 1_000L) {
            return "%dms".formatted(millis);
        }
        long tenths = Math.round(millis / 100.0);
        if (tenths < 600) {
            return String.format(Locale.ROOT, "%.1fs", tenths / 10.0);
        }
        long totalSeconds = Math.round(millis / 1_000.0);
        if (totalSeconds >= 3_600) {
            return "%dh%02dm".formatted(totalSeconds / 3_600, (totalSeconds % 3_600) / 60);
        }
        return "%dm%02ds".formatted(totalSeconds / 60, totalSeconds % 60);
    }

    /**
     * Renders a compact hairline gauge bar matching the wave progress visual language
     * (heavy {@code ━} filled cells colored by ratio, muted light {@code ─} remaining cells).
     *
     * @param value current value
     * @param max   maximum value
     * @param cells total number of cells in the bar
     * @return styled hairline gauge string
     */
    public static String scoreBar(int value, int max, int cells) {
        int safeCells = Math.max(cells, 1);
        if (max <= 0) {
            return AnsiUtils.dim("─".repeat(safeCells));
        }
        double ratio = Math.clamp((double) value / max, 0.0, 1.0);
        int filled = (int) Math.round(ratio * safeCells);
        Ansi.Color color = scoreColor(value, max);
        StringBuilder bar = new StringBuilder(safeCells * 8);
        if (filled > 0) {
            String heavy = "━".repeat(filled);
            bar.append(color == Ansi.Color.GREEN ? AnsiUtils.green(heavy) : AnsiUtils.boldColor(heavy, color));
        }
        if (filled < safeCells) {
            bar.append(AnsiUtils.dim("─".repeat(safeCells - filled)));
        }
        return bar.toString();
    }

    /**
     * Returns the semantic color of a score ratio shared by every CATS gauge: green from 70%, yellow from 55%, red below.
     *
     * @param value the score
     * @param max   the maximum score
     * @return the score color
     */
    public static Ansi.Color scoreColor(long value, long max) {
        double ratio = max <= 0 ? 0.0 : Math.clamp((double) value / max, 0.0, 1.0);
        if (ratio >= 0.70) {
            return Ansi.Color.GREEN;
        }
        return ratio >= 0.55 ? Ansi.Color.YELLOW : Ansi.Color.RED;
    }
}
