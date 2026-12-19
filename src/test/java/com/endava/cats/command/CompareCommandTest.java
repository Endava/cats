package com.endava.cats.command;

import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.endava.cats.logging.PrettyLevel;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.util.ConsoleUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.slf4j.helpers.MessageFormatter;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.endava.cats.report.ComparisonFixtures.occurrence;
import static com.endava.cats.report.ComparisonFixtures.problem;
import static com.endava.cats.report.ComparisonFixtures.report;
import static com.endava.cats.report.ComparisonFixtures.typed;

@QuarkusTest
class CompareCommandTest {
    @TempDir
    Path directory;

    @Test
    void shouldPrintSummaryByDefaultAndFullDetailsWhenVerboseIsEnabled() throws Exception {
        Problem a = problem("a", ProblemKind.STATUS_CODE, 2);
        Problem b = problem("b", ProblemKind.STATUS_CODE, 1);
        Problem c = problem("c", ProblemKind.ACCEPTED_REQUEST, 1).toBuilder()
                .occurrences(List.of(occurrence("POST /orders", 1, List.of(new Problem.FieldCount("body.note", 1, List.of("Test 0")))))).build();
        Problem d = problem("d", ProblemKind.SERVER_ERROR, 1).toBuilder().occurrences(List.of(new Problem.Occurrence(
                "GET /orders", List.of(), List.of("Test 4"), List.of(500), List.of("Absent")))).build();
        CompareCommand command = command(report(a, b), report(problem("a", ProblemKind.STATUS_CODE, 4), c, d));
        List<String> summaryLines = new ArrayList<>();
        PrettyLogger summaryLogger = capturingLogger(summaryLines);
        ReflectionTestUtils.setField(command, "logger", summaryLogger);
        command.run();
        Assertions.assertThat(command.getExitCode()).isEqualTo(1);
        Assertions.assertThat(summaryLines)
                .contains("▌New (1)", "▌Fixed (1)", "▌Not comparable (1)",
                        "1 new · 1 fixed · 1 unchanged · 1 not comparable",
                        "  ✖ [ERROR] POST /orders [body.note]  c",
                        "    baseline 0 tests · target 1 test",
                        "  ✔ [ERROR] POST /orders  b",
                        "    baseline 1 test · target 0 tests",
                        "  ? [ERROR] GET /orders  d",
                        "    baseline not observed · target 1 test · operation not run (Absent)",
                        "Why not comparable: 1 operation not run.",
                        "✖ New regressions detected.",
                        "Use cats compare -v for full per-occurrence details.")
                .doesNotContain("▌Unchanged · test counts changed (1 total) (1)");

        List<String> verboseLines = new ArrayList<>();
        PrettyLogger verboseLogger = capturingLogger(verboseLines);
        ReflectionTestUtils.setField(command, "logger", verboseLogger);
        command.verbose = true;
        command.run();
        Assertions.assertThat(command.getExitCode()).isEqualTo(1);
        Assertions.assertThat(verboseLines)
                .contains("▌Unchanged · test counts changed (1 total) (1)",
                        "  ✖ [ERROR] POST /orders  a",
                        "    baseline 2 tests · target 4 tests",
                        "    Coverage: the baseline did not test this operation.")
                .doesNotContain("Use cats compare -v for full per-occurrence details.");

        CompareCommand parsed = new CompareCommand();
        new CommandLine(parsed).parseArgs("--baseline", "a.json", "--target", "b.json", "-v");
        Assertions.assertThat(parsed.verbose).isTrue();
    }

    private static PrettyLogger capturingLogger(List<String> lines) {
        return new PrettyLogger() {
            @Override
            protected void log(PrettyLevel level, String message, Object... params) {
                lines.add(ConsoleUtils.stripAnsi(MessageFormatter.arrayFormat(message, params).getMessage()));
            }
        };
    }

    @Test
    void shouldOutputExactlyOneJsonResultWithTheApprovedFields() throws Exception {
        CompareCommand command = command(report(typed("a", "boom", "", "Svc.run@Svc.java:10")),
                report(typed("b", "boom", "", "Svc.run@Svc.java:12")));
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(command, "logger", logger);
        command.json = true;
        command.run();
        ArgumentCaptor<String> output = ArgumentCaptor.forClass(String.class);
        Mockito.verify(logger).noFormat(output.capture());
        Mockito.verifyNoMoreInteractions(logger);
        JsonObject json = JsonParser.parseString(output.getValue()).getAsJsonObject();
        Assertions.assertThat(json.keySet()).containsExactlyInAnyOrder("baseline", "target", "problemKeyVersion", "regression",
                "newOccurrences", "newVariants", "escalatedOccurrences", "fixedOccurrences", "unchangedOccurrences", "notComparable", "matchedByPattern", "policy");
        Assertions.assertThat(json.getAsJsonObject("policy").keySet())
                .containsExactlyInAnyOrder("failOnNewWarnings", "failOnNewVariants", "failOnNotComparable");
        Assertions.assertThat(json.get("regression").getAsBoolean()).isFalse();
        Assertions.assertThat(json.get("problemKeyVersion").getAsInt()).isEqualTo(Problem.KEY_VERSION);
        Assertions.assertThat(json.get("matchedByPattern").getAsInt()).isEqualTo(1);
        JsonObject delta = json.getAsJsonArray("unchangedOccurrences").get(0).getAsJsonObject();
        Assertions.assertThat(delta.keySet()).containsExactlyInAnyOrder("state", "problemId", "kind", "level", "title", "operation", "field",
                "statuses", "baselineTests", "targetTests", "matchedBy", "fuzzers", "reason", "key", "reasonDetail");
        Assertions.assertThat(delta.get("key").getAsString()).startsWith("SERVER_ERROR|[500]|").contains("frame:Svc.run@Svc.java:");
        Assertions.assertThat(delta.get("matchedBy").getAsString()).isEqualTo("PATTERN");
        Assertions.assertThat(command.getExitCode()).isZero();
    }

    @Test
    void shouldExitZeroForCountChangesFixesAndNotComparable() throws Exception {
        Problem a = problem("a", ProblemKind.STATUS_CODE, 2);
        CompareCommand changed = command(report(a), report(problem("a", ProblemKind.STATUS_CODE, 9)));
        changed.run();
        Assertions.assertThat(changed.getExitCode()).isZero();
        CompareCommand fixed = command(report(a), report());
        fixed.run();
        Assertions.assertThat(fixed.getExitCode()).isZero();
        var absent = CatsTestReport.builder().problemKeyVersion(Problem.KEY_VERSION).problems(List.of()).testCases(List.of()).build();
        CompareCommand incomparable = command(absent, report(a));
        incomparable.run();
        Assertions.assertThat(incomparable.getExitCode()).isZero();
    }

    @Test
    void shouldFailOnNewErrorsAndOptionallyWarnings() throws Exception {
        CompareCommand errors = command(report(), report(problem("a", ProblemKind.STATUS_CODE, 1)));
        errors.run();
        Assertions.assertThat(errors.getExitCode()).isEqualTo(1);
        CompareCommand warnings = command(report(), report(problem("a", ProblemKind.STATUS_CODE, 1).toBuilder().level("warn").build()));
        warnings.run();
        Assertions.assertThat(warnings.getExitCode()).isZero();
        warnings.failOnNewWarnings = true;
        warnings.run();
        Assertions.assertThat(warnings.getExitCode()).isEqualTo(1);
    }

    @Test
    void shouldFailOnNewVariantsOnlyWhenRequested() throws Exception {
        CompareCommand command = command(report(typed("a", "Unclosed group", "PatternSyntaxException", "Svc.run@Svc.java:10")),
                report(typed("a", "Unclosed group", "PatternSyntaxException", "Svc.run@Svc.java:10"),
                        typed("b", "Dangling meta character", "PatternSyntaxException", "Svc.run@Svc.java:10")));
        command.run();
        Assertions.assertThat(command.getExitCode()).isZero();
        Assertions.assertThat(command.getLastResult().newVariants()).hasSize(1);
        command.failOnNewVariants = true;
        command.run();
        Assertions.assertThat(command.getExitCode()).isEqualTo(1);
    }

    @Test
    void shouldFailOnNotComparableTargetOccurrencesOnlyWhenRequestedAndNeverOnBaselineOnlyGaps() throws Exception {
        var absent = CatsTestReport.builder().problemKeyVersion(Problem.KEY_VERSION).problems(List.of()).testCases(List.of()).build();
        Problem error = problem("a", ProblemKind.STATUS_CODE, 1);
        CompareCommand targetGap = command(absent, report(error));
        targetGap.run();
        Assertions.assertThat(targetGap.getExitCode()).isZero();
        targetGap.failOnNotComparable = true;
        targetGap.run();
        Assertions.assertThat(targetGap.getExitCode()).isEqualTo(1);
        Assertions.assertThat(targetGap.getLastResult().notComparableGate()).isTrue();

        // Baseline-only NOT_COMPARABLE (unconfirmed fix absent in target) never fails even with --failOnNotComparable.
        CompareCommand baselineGap = command(report(error), absent);
        baselineGap.failOnNotComparable = true;
        baselineGap.run();
        Assertions.assertThat(baselineGap.getExitCode()).isZero();
        Assertions.assertThat(baselineGap.getLastResult().notComparable()).hasSize(1);
        Assertions.assertThat(baselineGap.getLastResult().notComparableGate()).isFalse();

        // Target-side warning NOT_COMPARABLE requires both --failOnNotComparable and --failOnNewWarnings.
        Problem warning = error.toBuilder().level("warn").build();
        CompareCommand warnGap = command(absent, report(warning));
        warnGap.failOnNotComparable = true;
        warnGap.run();
        Assertions.assertThat(warnGap.getExitCode()).isZero();
        warnGap.failOnNewWarnings = true;
        warnGap.run();
        Assertions.assertThat(warnGap.getExitCode()).isEqualTo(1);
    }

    @Test
    void shouldExitTwoForMissingInvalidOrIncompatibleReports() throws Exception {
        for (String invalid : List.of("", "not json", "null", "{\"testCases\":[]}", "{\"problemKeyVersion\":2,\"problems\":[]}")) {
            CompareCommand command = command(report(), report());
            Files.writeString(command.target.toPath(), invalid);
            command.run();
            Assertions.assertThat(command.getExitCode()).as(invalid).isEqualTo(2);
        }
        CompareCommand missing = command(report(), report());
        Files.delete(missing.baseline.toPath());
        missing.run();
        Assertions.assertThat(missing.getExitCode()).isEqualTo(2);
        Assertions.assertThat(new CommandLine(new CompareCommand()).execute()).isEqualTo(2);
    }

    @Test
    void shouldReturnRuntimeErrorWhenAnExistingReportCannotBeRead() throws Exception {
        CompareCommand command = command(report(), report());
        Assumptions.assumeTrue(command.baseline.setReadable(false) && !Files.isReadable(command.baseline.toPath()));
        try {
            command.run();
            Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
            Assertions.assertThat(command.getLastResult()).isNull();
        } finally {
            command.baseline.setReadable(true);
        }
    }

    @Test
    void shouldAcceptReportDirectoriesAndRejectRemovedModes() throws Exception {
        CompareCommand command = command(report(), report());
        Path folder = Files.createDirectory(directory.resolve("report"));
        Files.copy(command.baseline.toPath(), folder.resolve("cats-summary-report.json"));
        command.baseline = folder.toFile();
        command.run();
        Assertions.assertThat(command.getExitCode()).isZero();
        Assertions.assertThat(new CommandLine(new CompareCommand()).execute("--compareBy", "count")).isEqualTo(2);
        Assertions.assertThat(new CommandLine(new CompareCommand()).execute("--compareScope", "operation")).isEqualTo(2);
    }

    @Test
    void shouldRenderMarkdownToStdoutAndFileAndRejectJsonPlusMarkdownStdout() throws Exception {
        Problem a = problem("a", ProblemKind.SERVER_ERROR, 2);
        Problem b = problem("b", ProblemKind.STATUS_CODE, 1).toBuilder().level("warn").build();
        CompareCommand command = command(report(a), report(a, b));
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(command, "logger", logger);
        Path mdOut = directory.resolve("out/pr-comment.md");
        command.markdown = true;
        command.markdownOut = mdOut.toFile();
        command.run();

        Assertions.assertThat(command.getExitCode()).isZero();
        ArgumentCaptor<String> output = ArgumentCaptor.forClass(String.class);
        Mockito.verify(logger).noFormat(output.capture());
        Assertions.assertThat(output.getValue())
                .contains("## CATS Regression Comparison")
                .contains("| New Errors | 0 |")
                .contains("| New Warnings | 1 |")
                .contains("| Unchanged | 1 |");
        Assertions.assertThat(Files.readString(mdOut)).isEqualTo(output.getValue());

        CompareCommand jsonAndFile = command(report(), report(a));
        Path mdOut2 = directory.resolve("pr2.md");
        jsonAndFile.json = true;
        jsonAndFile.markdownOut = mdOut2.toFile();
        jsonAndFile.run();
        Assertions.assertThat(jsonAndFile.getExitCode()).isEqualTo(1);
        Assertions.assertThat(Files.readString(mdOut2)).contains("| New Errors | 1 |");

        CompareCommand conflict = command(report(), report());
        conflict.json = true;
        conflict.markdown = true;
        conflict.run();
        Assertions.assertThat(conflict.getExitCode()).isEqualTo(CatsExitCode.USAGE);
    }

    private CompareCommand command(CatsTestReport baseline, CatsTestReport target) throws Exception {
        CompareCommand command = new CompareCommand();
        command.baseline = directory.resolve("base.json").toFile();
        command.target = directory.resolve("target.json").toFile();
        Files.writeString(command.baseline.toPath(), JsonUtils.GSON.toJson(baseline));
        Files.writeString(command.target.toPath(), JsonUtils.GSON.toJson(target));
        return command;
    }
}
