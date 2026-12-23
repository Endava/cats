package com.endava.cats.command;

import picocli.CommandLine;

/**
 * Semantic exit codes returned across all CATS CLI commands.
 * <ul>
 *     <li>{@code 0} — Execution completed and passed (quality gate, validation, or comparison passed).</li>
 *     <li>{@code 1} — Execution completed cleanly, but API/spec findings or regressions failed the check or quality gate.</li>
 *     <li>{@code 2} — CLI usage, configuration, or invalid/incompatible input error.</li>
 *     <li>{@code 3} — Runtime, infrastructure, I/O, or unexpected internal execution error.</li>
 *     <li>{@code 130} — Execution cancelled by the user (SIGINT, SIGTERM or terminal interface cancel).</li>
 * </ul>
 */
public final class CatsExitCode {
    public static final int OK = CommandLine.ExitCode.OK;
    public static final int FINDINGS = 1;
    public static final int USAGE = CommandLine.ExitCode.USAGE;
    public static final int RUNTIME_ERROR = 3;
    public static final int CANCELLED = 130;

    private CatsExitCode() {
    }
}
