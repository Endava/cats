package com.endava.cats.util;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Determines whether the current terminal renders OSC 8 hyperlinks, so links are only emitted where they are clickable
 * and never leak escape sequences into terminals, pipes, or CI logs that do not support them.
 * {@code FORCE_HYPERLINK=1} / {@code FORCE_HYPERLINK=0} override the detection.
 */
public final class TerminalHyperlinkPolicy {
    private static final String FORCE_HYPERLINK = "FORCE_HYPERLINK";
    private static final int MIN_VTE_VERSION = 5000;
    private static final Set<String> SUPPORTING_TERM_PROGRAMS = Set.of(
            "iterm.app", "wezterm", "vscode", "hyper", "ghostty", "tabby", "rio", "warpterminal");
    private static final Set<String> SUPPORTING_SESSION_VARIABLES = Set.of(
            "WT_SESSION", "KITTY_WINDOW_ID", "KONSOLE_VERSION", "DOMTERM");
    private static final Set<String> SUPPORTING_TERM_FRAGMENTS = Set.of("kitty", "ghostty", "wezterm", "foot");

    private TerminalHyperlinkPolicy() {
    }

    /**
     * Evaluates hyperlink support for the current process environment.
     * The environment is read on every call (never cached in a static field) so GraalVM build-time class
     * initialization cannot freeze the build machine's terminal.
     *
     * @return {@code true} if OSC 8 hyperlinks should be emitted
     */
    public static boolean isSupported() {
        return isSupported(System.getenv());
    }

    static boolean isSupported(Map<String, String> env) {
        if (env == null) {
            return false;
        }
        return forcedValue(env).orElseGet(() -> detect(env));
    }

    private static Optional<Boolean> forcedValue(Map<String, String> env) {
        String forced = env.get(FORCE_HYPERLINK);
        if (forced == null || forced.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(!"0".equals(forced.strip()));
    }

    private static boolean detect(Map<String, String> env) {
        String term = lower(env.get("TERM"));
        if ("dumb".equals(term) || env.containsKey("TMUX") || env.containsKey("STY")) {
            return false;
        }
        return SUPPORTING_TERM_PROGRAMS.contains(lower(env.get("TERM_PROGRAM")))
                || SUPPORTING_SESSION_VARIABLES.stream().anyMatch(env::containsKey)
                || SUPPORTING_TERM_FRAGMENTS.stream().anyMatch(term::contains)
                || vteVersion(env) >= MIN_VTE_VERSION;
    }

    private static int vteVersion(Map<String, String> env) {
        try {
            return Integer.parseInt(Optional.ofNullable(env.get("VTE_VERSION")).orElse("0").strip());
        } catch (NumberFormatException _) {
            return 0;
        }
    }

    private static String lower(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }
}
