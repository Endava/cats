package com.endava.cats.command;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.fuzzer.http.HappyPathFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.tui.model.TestResultSnapshot;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import jakarta.inject.Inject;
import lombok.Getter;
import org.fusesource.jansi.Ansi;
import picocli.CommandLine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Runs a fast 1-request-per-operation contract-vs-live-server health, route, and authentication smoke check.
 */
@CommandLine.Command(
        name = "smoke",
        aliases = {"probe"},
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Fast 1-request-per-operation health, route, and authentication check against a live server.",
        abbreviateSynopsis = true,
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Smoke check passed (server reachable and no 5XX crashes)",
                "@|bold 1|@:Smoke check detected 5XX server crashes or complete authentication failure",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: server unreachable, I/O failures, or no operations executed"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Run a fast smoke check against a staging server:",
                "    cats smoke -c openapi.yml -s https://staging.example.com -H \"Authorization=Bearer $$TOKEN\"",
                "", "  Output the smoke check report as JSON:",
                "    cats smoke -c openapi.yml -s http://localhost:8080 -j"},
        synopsisHeading = "%nUsage: ",
        versionProvider = VersionProvider.class)
@Unremovable
public class SmokeCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();

    @CommandLine.Mixin
    ConfigOptions configOptions;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline API Options:|@%n", exclusive = false)
    ApiArguments apiArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Authentication Options:|@%n", exclusive = false)
    AuthArguments authArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Files Options:|@%n", exclusive = false)
    FilesArguments filesArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Filter Options:|@%n", exclusive = false)
    FilterArguments filterArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Reporting Options:|@%n", exclusive = false)
    ReportingArguments reportingArguments;

    @Inject
    ProcessingArguments processingArguments;

    @CommandLine.Option(names = {"--includeDelete"},
            description = "Include DELETE operations during the smoke check. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    boolean includeDelete;

    @CommandLine.Option(names = {"--responseStatusField"},
            description = "Dot-separated JSON response field (e.g. @|bold result.providerCode|@) containing the effective HTTP status code (100-599) when an API wraps errors inside HTTP 200 envelopes.")
    String responseStatusField;

    @CommandLine.ParentCommand
    CatsCommand catsCommand;

    @Getter
    private int exitCode = CatsExitCode.OK;

    @Getter
    private SmokeReport lastReport;

    @Override
    public void run() {
        lastReport = null;
        finishSmoke(runHappyPath());
    }

    private List<TestResultSnapshot> runHappyPath() {
        String previousResponseStatusField = processingArguments != null ? processingArguments.getResponseStatusField() : null;
        boolean previousPreseed = processingArguments != null && processingArguments.isPreseedCollectionGets();
        List<HttpMethod> skippedMethods = filterArguments.getSkippedHttpMethods();
        configureSmokeExecution(skippedMethods);
        List<TestResultSnapshot> capturedTests = new ArrayList<>();
        catsCommand.setSuppressJsonSummary(true);
        try (var _ = catsCommand.executionEventPublisher.subscribe(event -> {
            if (event instanceof CatsExecutionEvent.TestCompleted(_, var test)) {
                capturedTests.add(test);
            }
        })) {
            catsCommand.run();
        } finally {
            restoreSmokeExecution(skippedMethods, previousResponseStatusField, previousPreseed);
        }
        return capturedTests;
    }

    private void finishSmoke(List<TestResultSnapshot> capturedTests) {
        int parentExitCode = catsCommand.getExitCode();
        if (parentExitCode == CatsExitCode.USAGE || filterArguments.isDryRun()) {
            exitCode = parentExitCode;
            return;
        }
        if (parentExitCode != CatsExitCode.CANCELLED && catsCommand.isSkippedDueToNoSpecChanges()) {
            lastReport = new SmokeReport(List.of(), 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), "NO_CHANGES_DETECTED");
            exitCode = parentExitCode;
        } else {
            lastReport = buildReport(capturedTests, parentExitCode == CatsExitCode.CANCELLED);
            exitCode = resolveSmokeExitCode(parentExitCode, lastReport);
        }
        renderReport(lastReport);
    }

    private static int resolveSmokeExitCode(int parentExitCode, SmokeReport report) {
        if (parentExitCode == CatsExitCode.RUNTIME_ERROR || parentExitCode == CatsExitCode.CANCELLED) {
            return parentExitCode;
        }
        int computed = computeExitCode(report);
        return computed == CatsExitCode.OK && parentExitCode == CatsExitCode.FINDINGS
                ? CatsExitCode.FINDINGS : computed;
    }

    private void configureSmokeExecution(List<HttpMethod> skippedMethods) {
        filterArguments.selectOnlyFuzzer(ConsoleUtils.simpleFuzzerName(HappyPathFuzzer.class));
        if (!includeDelete) {
            filterArguments.setSkippedHttpMethods(Stream.concat(skippedMethods.stream(), Stream.of(HttpMethod.DELETE))
                    .distinct().toList());
        }
        if (processingArguments != null) {
            processingArguments.setPreseedCollectionGets(false);
            if (responseStatusField != null) {
                processingArguments.setResponseStatusField(responseStatusField);
            }
        }
    }

    private void restoreSmokeExecution(List<HttpMethod> skippedMethods, String previousResponseStatusField, boolean previousPreseed) {
        catsCommand.setSuppressJsonSummary(false);
        if (!includeDelete) {
            filterArguments.setSkippedHttpMethods(skippedMethods);
        }
        if (processingArguments != null) {
            processingArguments.setPreseedCollectionGets(previousPreseed);
            if (responseStatusField != null) {
                processingArguments.setResponseStatusField(previousResponseStatusField);
            }
        }
    }

    SmokeReport buildReport(List<TestResultSnapshot> tests) {
        return buildReport(tests, false);
    }

    private SmokeReport buildReport(List<TestResultSnapshot> tests, boolean cancelled) {
        Map<String, OperationProbe> byOperation = new LinkedHashMap<>();
        for (TestResultSnapshot test : tests) {
            if (!isSkippedResult(test.result()) && !"SEED_ONLY".equals(test.resultIgnoreDetails())) {
                OperationProbe probe = toOperationProbe(test);
                String key = probe.method() + " " + probe.path();
                OperationProbe existing = byOperation.get(key);
                if (shouldReplaceProbe(existing, probe.statusCode())) {
                    byOperation.put(key, probe);
                }
            }
        }
        List<OperationProbe> probes = List.copyOf(byOperation.values());
        int ok2xx = (int) probes.stream().filter(p -> ResponseCodeFamily.is2xxCode(p.statusCode())).count();
        int redirects3xx = (int) probes.stream().filter(p -> ResponseCodeFamily.is3xxCode(p.statusCode())).count();
        int redirectLoops = (int) probes.stream().filter(p -> p.diagnosis() != null && p.diagnosis().contains("Redirect loop detected")).count();
        int authErrors = (int) probes.stream().filter(p -> p.statusCode() == 401 || p.statusCode() == 403).count();
        int notFound404 = (int) probes.stream().filter(p -> p.statusCode() == 404).count();
        int validation4xx = (int) probes.stream()
                .filter(p -> ResponseCodeFamily.is4xxCode(p.statusCode()) && p.statusCode() != 401
                        && p.statusCode() != 403 && p.statusCode() != 404)
                .count();
        int server5xx = (int) probes.stream().filter(p -> ResponseCodeFamily.is5xxCode(p.statusCode())).count();
        int ioErrors = (int) probes.stream()
                .filter(p -> !ResponseCodeFamily.isValidCode(String.valueOf(p.statusCode())))
                .count();
        List<String> unresolved = collectUnresolvedParameters();
        String verdict = cancelled ? "CANCELLED" : determineVerdict(probes.size(), ok2xx, redirectLoops, authErrors, server5xx, ioErrors);
        return new SmokeReport(probes, probes.size(), ok2xx, redirects3xx, redirectLoops, authErrors, notFound404,
                validation4xx, server5xx, ioErrors, unresolved, verdict);
    }

    private static boolean isSkippedResult(String result) {
        return "skip_reporting".equalsIgnoreCase(result) || "skipped".equalsIgnoreCase(result);
    }

    private static OperationProbe toOperationProbe(TestResultSnapshot test) {
        String method = test.request() != null && test.request().httpMethod() != null ? test.request().httpMethod() : "GET";
        String path = test.contractPath() != null ? test.contractPath() : test.path();
        int code = test.response() != null ? test.response().responseCode() : 0;
        long timeMs = test.response() != null ? test.response().responseTimeInMs() : 0;
        String diagnosis = diagnoseStatusCode(code);
        if (ResponseCodeFamily.is3xxCode(code) && test.response() != null) {
            String stopReason = test.response().redirectStopReason();
            if (stopReason != null && !stopReason.isBlank()) {
                diagnosis = diagnosis + " (" + stopReason + ")";
            }
            String location = test.response().headers().stream()
                    .filter(h -> "Location".equalsIgnoreCase(h.name()) && h.value() != null && !h.value().isBlank())
                    .map(TestResultSnapshot.HeaderSnapshot::value)
                    .findFirst()
                    .orElse("");
            if (!location.isEmpty()) {
                diagnosis = diagnosis + " -> " + location;
            }
        }
        return new OperationProbe(method, path, code, timeMs, diagnosis);
    }

    private static boolean shouldReplaceProbe(OperationProbe existing, int newCode) {
        return existing == null || (!ResponseCodeFamily.is2xxCode(existing.statusCode()) && ResponseCodeFamily.is2xxCode(newCode));
    }

    private List<String> collectUnresolvedParameters() {
        if (catsCommand == null || catsCommand.runtimeResourcePool == null) {
            return List.of();
        }
        return catsCommand.runtimeResourcePool.unresolvedOperations().stream()
                .map(op -> "%s %s (missing: %s)".formatted(
                        op.outcome().method(), op.outcome().path(),
                        op.parameters().stream()
                                .map(p -> p.target().name())
                                .collect(Collectors.joining(", "))))
                .toList();
    }

    static String diagnoseStatusCode(int code) {
        if (ResponseCodeFamily.is2xxCode(code)) {
            return "2XX OK";
        }
        if (ResponseCodeFamily.is3xxCode(code)) {
            return "3XX Redirect";
        }
        if (code == 401 || code == 403) {
            return "Auth Required / Denied";
        }
        if (code == 404) {
            return "Not Found (Route / ID)";
        }
        if (ResponseCodeFamily.is4xxCode(code)) {
            return "4XX Validation Rejected";
        }
        if (ResponseCodeFamily.is5xxCode(code)) {
            return "5XX Server Crash";
        }
        return "I/O / Connection Error";
    }

    private static String determineVerdict(int total, int ok2xx, int redirectLoops, int authErrors, int server5xx, int ioErrors) {
        if (total == 0) {
            return "NO_OPERATIONS_EXECUTED";
        }
        if (ioErrors == total) {
            return "UNREACHABLE_SERVER";
        }
        if (authErrors == total) {
            return "AUTH_FAILURE_ALL_ENDPOINTS";
        }
        if (server5xx > 0) {
            return "SERVER_CRASHES_DETECTED";
        }
        if (redirectLoops > 0) {
            return "REDIRECT_LOOPS_DETECTED";
        }
        if (ok2xx > 0) {
            return "READY";
        }
        return "NEEDS_SEED_OR_AUTH_CONFIG";
    }

    private static int computeExitCode(SmokeReport report) {
        if (report.totalOperations() == 0 || report.ioErrors() > 0) {
            return CatsExitCode.RUNTIME_ERROR;
        }
        if (report.server5xx() > 0 || report.redirectLoops() > 0 || report.authErrors() == report.totalOperations()) {
            return CatsExitCode.FINDINGS;
        }
        return CatsExitCode.OK;
    }

    private void renderReport(SmokeReport report) {
        if (reportingArguments != null && reportingArguments.isJsonOutput()) {
            logger.noFormat(JsonUtils.GSON.toJson(report));
            return;
        }
        logger.noFormat("");
        logger.noFormat(ConsoleStyleUtils.sectionTitle("Smoke check"));
        if (!report.operations().isEmpty()) {
            logger.noFormat(AnsiUtils.dim("%-7s  %-44s  %-6s  %7s  %s".formatted("METHOD", "PATH", "STATUS", "LATENCY", "DIAGNOSIS")));
            logger.noFormat(ConsoleUtils.hairline(Math.min(ConsoleUtils.getTerminalWidth(), 92)));
            report.operations().forEach(this::renderProbeRow);
            logger.noFormat("");
        }
        logger.noFormat(formatSummaryLine(report));
        logger.noFormat(formatVerdict(report.verdict()));
        if (report.redirects3xx() > 0) {
            logger.noFormat(ConsoleStyleUtils.commandHintsIn("Note: CATS does not follow redirects by default; inspect 3XX Location targets or pass --followRedirects.", AnsiUtils::dim));
        }
        if (!report.unresolvedParameters().isEmpty()) {
            logger.noFormat("");
            logger.noFormat(ConsoleStyleUtils.sectionTitle("Unresolved operations") + " "
                    + ConsoleStyleUtils.commandHintsIn("(consider --urlParams or cats init)", AnsiUtils::dim));
            report.unresolvedParameters().forEach(line -> logger.noFormat("  {} {}", AnsiUtils.dim("·"), ConsoleStyleUtils.routesIn(line)));
        }
    }

    private void renderProbeRow(OperationProbe probe) {
        String methodAndPath = ConsoleStyleUtils.httpMethod(probe.method(), 7) + "  "
                + ConsoleStyleUtils.padVisible(ConsoleStyleUtils.pathTemplate(truncate(probe.path(), 44)), 44);
        String status = ConsoleStyleUtils.padVisible(ConsoleStyleUtils.statusCode(probe.statusCode()), 6);
        String latency = AnsiUtils.dim("%7s".formatted(probe.responseTimeMs() + "ms"));
        String diagnosis = colorizeStatus(probe.statusCode(), probe.diagnosis());
        logger.noFormat("{}  {}  {}  {}", methodAndPath, status, latency, diagnosis);
    }

    private static String colorizeStatus(int code, String text) {
        if (ResponseCodeFamily.is2xxCode(code)) {
            return AnsiUtils.green(text);
        }
        if (ResponseCodeFamily.is3xxCode(code)) {
            return AnsiUtils.color(text, Ansi.Color.CYAN);
        }
        if (ResponseCodeFamily.is4xxCode(code)) {
            return AnsiUtils.boldColor(text, Ansi.Color.YELLOW);
        }
        return AnsiUtils.boldRed(text);
    }

    private static String formatSummaryLine(SmokeReport report) {
        List<String> parts = new ArrayList<>();
        parts.add(report.totalOperations() + (report.totalOperations() == 1 ? " operation" : " operations"));
        if (report.ok2xx() > 0) {
            parts.add(AnsiUtils.green("✔ " + report.ok2xx() + " ok"));
        }
        if (report.redirects3xx() > 0) {
            parts.add(AnsiUtils.color(report.redirects3xx() + " redirect", Ansi.Color.CYAN));
        }
        if (report.authErrors() > 0) {
            parts.add(AnsiUtils.boldColor("⚠ " + report.authErrors() + " auth", Ansi.Color.YELLOW));
        }
        if (report.notFound404() > 0) {
            parts.add(AnsiUtils.boldColor("⚠ " + report.notFound404() + " not found", Ansi.Color.YELLOW));
        }
        if (report.validation4xx() > 0) {
            parts.add(AnsiUtils.boldColor("⚠ " + report.validation4xx() + " validation", Ansi.Color.YELLOW));
        }
        if (report.server5xx() > 0) {
            parts.add(AnsiUtils.boldRed("✖ " + report.server5xx() + " crash"));
        }
        if (report.ioErrors() > 0) {
            parts.add(AnsiUtils.boldRed("✖ " + report.ioErrors() + " i/o"));
        }
        return String.join(ConsoleUtils.dotSeparator(), parts);
    }

    private static String formatVerdict(String verdict) {
        Ansi.Color color = switch (verdict) {
            case "READY" -> Ansi.Color.GREEN;
            case "SERVER_CRASHES_DETECTED", "UNREACHABLE_SERVER",
                 "AUTH_FAILURE_ALL_ENDPOINTS", "REDIRECT_LOOPS_DETECTED" -> Ansi.Color.RED;
            default -> Ansi.Color.YELLOW;
        };
        return AnsiUtils.badge(verdict, color);
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen - 3) + "...";
    }

    /**
     * Per-operation smoke probe outcome.
     */
    public record OperationProbe(String method, String path, int statusCode, long responseTimeMs, String diagnosis) {
    }

    /**
     * Aggregated smoke check report.
     */
    public record SmokeReport(List<OperationProbe> operations, int totalOperations, int ok2xx, int redirects3xx,
                              int redirectLoops, int authErrors, int notFound404, int validation4xx, int server5xx,
                              int ioErrors, List<String> unresolvedParameters, String verdict) {
    }
}
