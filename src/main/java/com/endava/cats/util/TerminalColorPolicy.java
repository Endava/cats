package com.endava.cats.util;

import java.io.Console;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Determines whether ANSI console colors should be enabled following standard CLI conventions
 * (explicit CLI flags, {@code NO_COLOR}, {@code FORCE_COLOR}, {@code TERM=dumb}, and TTY detection).
 */
public final class TerminalColorPolicy {
    private static final String NO_COLOR_FLAG = "--no-color";
    private static final String COLOR_FLAG = "--color";

    private TerminalColorPolicy() {
    }

    /**
     * Evaluates the effective color setting for the current terminal and process environment.
     *
     * @param args normalized CLI arguments
     * @return {@code true} if ANSI colors should be enabled
     */
    public static boolean shouldEnableColor(String[] args) {
        return shouldEnableColor(args, System.getenv(), isInteractiveTerminal());
    }

    static boolean shouldEnableColor(String[] args, Map<String, String> env, boolean interactiveTerminal) {
        return parseExplicitColorFlag(args)
                .orElseGet(() -> resolveColorFromEnvironment(env, interactiveTerminal));
    }

    private static boolean resolveColorFromEnvironment(Map<String, String> env, boolean interactiveTerminal) {
        if (isNonEmpty(env, "NO_COLOR")) {
            return false;
        }
        if (isNonEmpty(env, "FORCE_COLOR")) {
            return true;
        }
        if ("dumb".equalsIgnoreCase(env != null ? env.get("TERM") : null)) {
            return false;
        }
        return interactiveTerminal;
    }

    static Optional<Boolean> parseExplicitColorFlag(String[] args) {
        if (args == null) {
            return Optional.empty();
        }
        Optional<Boolean> resolved = Optional.empty();
        for (String arg : args) {
            if ("--".equals(arg)) {
                break;
            }
            Optional<Boolean> parsed = parseSingleColorFlag(arg);
            if (parsed.isPresent()) {
                resolved = parsed;
            }
        }
        return resolved;
    }

    /**
     * Drops every explicit color flag except the last one, so repeating {@code --color} / {@code --no-color}
     * follows the "last flag wins" rule instead of being rejected as a duplicate option.
     *
     * @param args normalized CLI arguments
     * @return the arguments with at most one explicit color flag before the {@code --} separator
     */
    public static String[] keepLastExplicitColorFlag(String[] args) {
        if (args == null || args.length == 0) {
            return args;
        }
        int optionsEnd = endOfOptions(args);
        int lastColorFlag = IntStream.range(0, optionsEnd)
                .filter(index -> parseSingleColorFlag(args[index]).isPresent())
                .reduce((_, later) -> later)
                .orElse(-1);
        return IntStream.range(0, args.length)
                .filter(index -> index >= optionsEnd || index == lastColorFlag || parseSingleColorFlag(args[index]).isEmpty())
                .mapToObj(index -> args[index])
                .toArray(String[]::new);
    }

    private static int endOfOptions(String[] args) {
        return IntStream.range(0, args.length)
                .filter(index -> "--".equals(args[index]))
                .findFirst()
                .orElse(args.length);
    }

    private static Optional<Boolean> parseSingleColorFlag(String arg) {
        if (arg == null) {
            return Optional.empty();
        }
        String lower = arg.trim().toLowerCase(Locale.ROOT);
        if (NO_COLOR_FLAG.equals(lower) || "--color=false".equals(lower) || "--no-color=true".equals(lower)) {
            return Optional.of(Boolean.FALSE);
        }
        if (COLOR_FLAG.equals(lower) || "--color=true".equals(lower) || "--no-color=false".equals(lower)) {
            return Optional.of(Boolean.TRUE);
        }
        return Optional.empty();
    }

    private static boolean isNonEmpty(Map<String, String> env, String key) {
        if (env == null) {
            return false;
        }
        String value = env.get(key);
        return value != null && !value.isEmpty();
    }

    private static boolean isInteractiveTerminal() {
        return Optional.ofNullable(System.console()).map(Console::isTerminal).orElse(false);
    }
}
