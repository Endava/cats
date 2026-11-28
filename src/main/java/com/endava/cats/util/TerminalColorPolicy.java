package com.endava.cats.util;

import java.io.Console;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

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
        Optional<Boolean> explicitFlag = parseExplicitColorFlag(args);
        if (explicitFlag.isPresent()) {
            return explicitFlag.get();
        }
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
        Boolean resolved = null;
        for (String arg : args) {
            if ("--".equals(arg)) {
                break;
            }
            Boolean parsed = parseSingleColorFlag(arg);
            if (parsed != null) {
                resolved = parsed;
            }
        }
        return Optional.ofNullable(resolved);
    }

    private static Boolean parseSingleColorFlag(String arg) {
        if (arg == null) {
            return null;
        }
        String lower = arg.trim().toLowerCase(Locale.ROOT);
        if (NO_COLOR_FLAG.equals(lower) || "--color=false".equals(lower) || "--no-color=true".equals(lower)) {
            return Boolean.FALSE;
        }
        if (COLOR_FLAG.equals(lower) || "--color=true".equals(lower) || "--no-color=false".equals(lower)) {
            return Boolean.TRUE;
        }
        return null;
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
