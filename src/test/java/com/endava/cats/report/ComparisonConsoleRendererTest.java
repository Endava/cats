package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.MatchedBy;
import com.endava.cats.report.problem.OccurrenceDelta.NotComparableReason;
import com.endava.cats.report.problem.OccurrenceDelta.State;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.fusesource.jansi.Ansi;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.MessageFormatter;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static com.endava.cats.report.ComparisonFixtures.problem;
import static com.endava.cats.report.ComparisonFixtures.ran;
import static com.endava.cats.report.ComparisonFixtures.report;

@QuarkusTest
class ComparisonConsoleRendererTest {
    @Test
    void shouldShowAllUnchangedOccurrencesWithoutPrintingUnchangedDetailsOrEmptySections() {
        CapturingLogger logger = new CapturingLogger();
        var unchanged = IntStream.range(0, 45).mapToObj(_ -> delta(State.UNCHANGED, 1, 1)).toList();

        BaselineComparisonEngine.renderToConsole(logger, result(List.of(), List.of(), unchanged, List.of()));

        Assertions.assertThat(logger.plainLines()).containsExactly(
                "Baseline  baseline",
                "Target    target",
                "",
                "0 new · 0 fixed · 45 unchanged · 0 not comparable",
                "",
                "✔ No new regressions detected.");
    }

    @Test
    void shouldDistinguishTheChangedCountsFromTheTotalUnchangedOccurrencesInVerboseModeOnly() {
        var unchanged = List.of(delta(State.UNCHANGED, 1, 1), delta(State.UNCHANGED, 2, 4));
        var comparison = result(List.of(), List.of(), unchanged, List.of());

        CapturingLogger summaryLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(summaryLogger, comparison, null, false);
        Assertions.assertThat(summaryLogger.plainLines())
                .doesNotContain("Unchanged · test counts changed (2 total) (1)")
                .contains("Use cats compare -v for full per-occurrence details.");

        CapturingLogger verboseLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(verboseLogger, comparison, null, true);
        Assertions.assertThat(verboseLogger.plainLines())
                .contains("▌Unchanged · test counts changed (2 total) (1)")
                .contains("    baseline 2 tests · target 4 tests")
                .doesNotContain("Use cats compare -v for full per-occurrence details.");
    }

    @Test
    void shouldExplainMissingSavedCoverageAndKeepRemainingTargetFindingsVisible() {
        var baseline = report(problem("p", ProblemKind.STATUS_CODE, 4));
        var target = CatsTestReport.builder().problems(List.of()).errors(4).warnings(346).skippedFromReporting(19_647).build();
        var reports = new BaselineComparisonEngine.Reports("baseline", "target", baseline, target);
        var comparison = result(List.of(), List.of(), List.of(),
                List.of(incomparable(4, 0, NotComparableReason.DIFFERENT_REQUEST)));

        CapturingLogger summaryLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(summaryLogger, comparison, reports, false);
        Assertions.assertThat(summaryLogger.plainLines())
                .contains("    baseline 4 tests · target not observed · different request (RemoveFields)")
                .contains("Why not comparable: 1 different request.")
                .contains("Fixes and new transport failures need the same request in both runs; the same --seed for both runs makes that likelier.")
                .contains("Reporting filters omitted results: baseline 0, target 19647. Coverage uses saved tests.")
                .contains("Target findings  4 errors · 346 warnings")
                .contains("⚠ No new regressions among comparable occurrences; 1 occurrence could not be assessed.")
                .contains("Use cats compare -v for full per-occurrence details.")
                .doesNotContain("✔ No new regressions detected.");

        CapturingLogger verboseLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(verboseLogger, comparison, reports, true);
        Assertions.assertThat(verboseLogger.plainLines())
                .contains("    baseline 4 tests · target not observed")
                .contains("    Coverage: the target ran the same scenario of RemoveFields with a different request; confirming this difference needs the same request.")
                .doesNotContain("Use cats compare -v for full per-occurrence details.");
    }

    @Test
    void shouldExplainCoverageWithoutReportMetadataForTheRuntimeBaselineGate() {
        var incomparable = List.of(incomparable(1, 0, NotComparableReason.SCENARIO_NOT_RUN), incomparable(0, 2, NotComparableReason.PRECONDITION_NOT_MET),
                incomparable(0, 1, NotComparableReason.PRECONDITION_NOT_MET));
        var comparison = result(List.of(), List.of(), List.of(), incomparable);

        CapturingLogger summaryLogger = new CapturingLogger();
        BaselineComparisonEngine.renderToConsole(summaryLogger, comparison);
        Assertions.assertThat(summaryLogger.plainLines())
                .contains("▌Not comparable (3 occurrences in 2 groups)")
                .contains("    baseline not observed · target 3 tests · precondition not met (RemoveFields)")
                .contains("    baseline 1 test · target not observed · scenario not run (RemoveFields)")
                .contains("⚠ No new regressions among comparable occurrences; 3 occurrences could not be assessed.")
                .contains("Why not comparable: 1 scenario not run · 2 precondition not met.")
                .noneMatch(line -> line.contains("--seed"));

        CapturingLogger verboseLogger = new CapturingLogger();
        BaselineComparisonEngine.renderToConsole(verboseLogger, comparison, null, true);
        Assertions.assertThat(verboseLogger.plainLines())
                .contains("    Coverage: the target ran RemoveFields on this operation, but not the same scenario.")
                .contains("    Coverage: the baseline ran the same scenario of RemoveFields, but it was blocked before reaching the endpoint logic (404/401/403/429/503/9xx).");
    }

    @Test
    void shouldRenderRunScopeMetadataGroupMultiFieldOccurrencesAndCapNotComparableInSummaryMode() {
        var baseline = CatsTestReport.builder()
                .profile("quick")
                .totalTestsExecuted(1_031)
                .errors(3)
                .warnings(0)
                .problems(List.of())
                .testCases(List.of(ran("HappyPath"), ran("RemoveFields")))
                .build();
        var target = CatsTestReport.builder()
                .profile("ci")
                .totalTestsExecuted(9_533)
                .errors(284)
                .warnings(263)
                .problems(List.of())
                .testCases(List.of(ran("HappyPath"), ran("NumericValuesInStringFields"), ran("XssInjectionInStringFields")))
                .build();
        var reports = new BaselineComparisonEngine.Reports("baseline", "target", baseline, target);

        List<OccurrenceDelta> newFields = List.of(
                new OccurrenceDelta(State.NEW, "n1", ProblemKind.ACCEPTED_REQUEST, "error", "Numeric accepted", "POST /tokens", "body.label", List.of(201), 0, 10, null),
                new OccurrenceDelta(State.NEW, "n1", ProblemKind.ACCEPTED_REQUEST, "error", "Numeric accepted", "POST /tokens", "body.firstName", List.of(201), 0, 6, null),
                new OccurrenceDelta(State.NEW, "n1", ProblemKind.ACCEPTED_REQUEST, "error", "Numeric accepted", "POST /tokens", "body.lastName", List.of(201), 0, 4, null));
        List<OccurrenceDelta> manyNotComparable = IntStream.range(0, 12)
                .mapToObj(i -> new OccurrenceDelta(State.NOT_COMPARABLE, "nc" + i, ProblemKind.ACCEPTED_REQUEST, "warn",
                        "XSS accepted", "POST /ep/" + i, "body.f", List.of(201), 0, i + 1, null,
                        List.of("XssInjectionInStringFields"), NotComparableReason.FUZZER_NOT_RUN))
                .toList();
        var comparison = result(newFields, List.of(), List.of(), manyNotComparable);

        CapturingLogger summaryLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(summaryLogger, comparison, reports, false);
        Assertions.assertThat(summaryLogger.plainLines())
                .contains("Baseline  baseline  (profile: quick · 1,031 tests · 2 fuzzers · 3 errors · 0 warnings)")
                .contains("Target    target  (profile: ci · 9,533 tests · 3 fuzzers · 284 errors · 263 warnings)")
                .contains("Scope     ⚠ 1 fuzzer in common · 1 only in baseline · 2 only in target · profiles quick vs ci")
                .contains("▌New (3 occurrences in 1 group)")
                .contains("  ✖ [ERROR] POST /tokens [3 fields]  n1")
                .contains("    baseline 0 tests · target 20 tests  (body.label, body.firstName, +1 more)")
                .contains("  ... and 2 more groups (2 occurrences omitted)")
                .contains("Use cats compare -v for full per-occurrence details.");

        CapturingLogger verboseLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(verboseLogger, comparison, reports, true);
        Assertions.assertThat(verboseLogger.plainLines())
                .contains("▌New (3)")
                .contains("  ✖ [ERROR] POST /tokens [body.label]  n1")
                .contains("  ✖ [ERROR] POST /tokens [body.lastName]  n1")
                .contains("▌Not comparable (12)")
                .noneMatch(line -> line.contains("omitted"))
                .doesNotContain("Use cats compare -v for full per-occurrence details.");
    }

    @Test
    void shouldExplainWhyNewWarningsDoNotFailTheSelectedGate() {
        CapturingLogger logger = new CapturingLogger();
        var warning = new OccurrenceDelta(State.NEW, "p", ProblemKind.STATUS_CODE, "warn", "Warning", "POST /orders", "",
                List.of(400), 0, 1, null);

        ComparisonConsoleRenderer.render(logger, result(List.of(warning), List.of(), List.of(), List.of()), null);

        Assertions.assertThat(logger.plainLines())
                .contains("  ⚠ [WARN] POST /orders  p")
                .contains("✔ No new regressions detected.")
                .contains("New warnings do not fail this comparison unless --failOnNewWarnings is enabled.");
    }

    @Test
    void shouldNotSuggestCoverageLossWhenFilteringDidNotHideAnOccurrence() {
        CapturingLogger logger = new CapturingLogger();
        var target = CatsTestReport.builder().problems(List.of()).errors(1).warnings(0).skippedFromReporting(100).build();
        var reports = new BaselineComparisonEngine.Reports("baseline", "target", report(), target);

        ComparisonConsoleRenderer.render(logger, result(List.of(), List.of(), List.of(), List.of()), reports);

        Assertions.assertThat(logger.plainLines())
                .contains("Target findings  1 error · 0 warnings")
                .noneMatch(line -> line.startsWith("Reporting filters omitted"));
    }

    @Test
    void shouldExplainCoverageWithTheFuzzersOfTheComparedMessageVariant() {
        var variant = new OccurrenceDelta(State.NOT_COMPARABLE, "p", ProblemKind.SERVER_ERROR, "error", "backend ledger failed", "POST /orders", "",
                List.of(500), 0, 1, null, List.of("Other"));
        var comparison = result(List.of(), List.of(), List.of(), List.of(variant));

        CapturingLogger summaryLogger = new CapturingLogger();
        BaselineComparisonEngine.renderToConsole(summaryLogger, comparison);
        Assertions.assertThat(summaryLogger.plainLines()).contains("    baseline not observed · target 1 test · no equivalent test (Other)");

        CapturingLogger verboseLogger = new CapturingLogger();
        BaselineComparisonEngine.renderToConsole(verboseLogger, comparison, null, true);
        Assertions.assertThat(verboseLogger.plainLines()).contains("    Coverage: the baseline has no equivalent test of Other.");
    }

    @Test
    void shouldListNewVariantsAndExplainThatTheyDoNotGateByDefault() {
        CapturingLogger logger = new CapturingLogger();
        var variant = new OccurrenceDelta(State.NEW_VARIANT, "p", ProblemKind.SERVER_ERROR, "error", "PatternSyntaxException: Unclosed group",
                "GET /jobs", "", List.of(500), 0, 2, null, List.of("RegexFuzzer"));
        var result = new ComparisonResult("baseline", "target", 1, false, List.of(), List.of(variant), List.of(), List.of(),
                List.of(delta(State.UNCHANGED, 3, 5)), List.of(), 0, null);

        BaselineComparisonEngine.renderToConsole(logger, result);

        Assertions.assertThat(logger.plainLines())
                .contains("0 new · 1 new variants · 0 fixed · 1 unchanged · 0 not comparable")
                .contains("▌New variants of unchanged occurrences (1)")
                .contains("    PatternSyntaxException: Unclosed group")
                .contains("New variants do not fail this comparison unless --failOnNewVariants is enabled.");
    }

    @Test
    void shouldKeepWarningOnlyNewCountYellowWhenEscalationCausedFailure() {
        CapturingLogger logger = new CapturingLogger();
        var warning = new OccurrenceDelta(State.NEW, "w1", ProblemKind.STATUS_CODE, "warn", "Warning", "POST /orders", "",
                List.of(400), 0, 1, null);
        var escalated = new OccurrenceDelta(State.ESCALATED, "e1", ProblemKind.ACCEPTED_REQUEST, "error", "Accepted", "POST /orders", "",
                List.of(200), 1, 2, MatchedBy.ID);
        var result = new ComparisonResult("baseline", "target", 1, true, List.of(warning), List.of(), List.of(escalated),
                List.of(), List.of(), List.of(), 0, null);

        BaselineComparisonEngine.renderToConsole(logger, result);

        Assertions.assertThat(logger.plainLines())
                .contains("1 new · 1 escalated · 0 fixed · 0 unchanged · 0 not comparable")
                .contains("▌Escalated from warning to error (1)")
                .contains("✖ New regressions detected.");
        Assertions.assertThat(logger.rawLines().get(3))
                .contains(AnsiUtils.boldColor("1 new", Ansi.Color.YELLOW))
                .contains(AnsiUtils.boldColor("1 escalated", Ansi.Color.RED));
    }

    @Test
    void shouldColorNewWarningsByThePolicyEvenWhenAnEscalationAlsoFails() {
        CapturingLogger logger = new CapturingLogger();
        var warning = new OccurrenceDelta(State.NEW, "w1", ProblemKind.STATUS_CODE, "warn", "Warning", "POST /orders", "",
                List.of(400), 0, 1, null);
        var escalated = new OccurrenceDelta(State.ESCALATED, "e1", ProblemKind.ACCEPTED_REQUEST, "error", "Accepted", "POST /orders", "",
                List.of(200), 1, 2, MatchedBy.ID);
        var result = new ComparisonResult("baseline", "target", 1, true, List.of(warning), List.of(), List.of(escalated),
                List.of(), List.of(), List.of(), 0, new ComparisonPolicy(true, false));

        BaselineComparisonEngine.renderToConsole(logger, result);

        Assertions.assertThat(logger.rawLines().get(3)).contains(AnsiUtils.boldRed("1 new"));
        Assertions.assertThat(logger.plainLines()).noneMatch(line -> line.startsWith("New warnings do not fail"));
    }

    @Test
    void shouldExplainPassingNewWarningsAndVariantsEvenWhenAnErrorFails() {
        CapturingLogger logger = new CapturingLogger();
        var warning = new OccurrenceDelta(State.NEW, "w1", ProblemKind.STATUS_CODE, "warn", "Warning", "POST /orders", "",
                List.of(400), 0, 1, null);
        var variant = new OccurrenceDelta(State.NEW_VARIANT, "v1", ProblemKind.SERVER_ERROR, "error", "Other message", "GET /jobs", "",
                List.of(500), 0, 1, null);
        var result = new ComparisonResult("baseline", "target", 1, true, List.of(warning, delta(State.NEW, 0, 1)), List.of(variant), List.of(),
                List.of(), List.of(), List.of(), 0, ComparisonPolicy.ERRORS_ONLY);

        BaselineComparisonEngine.renderToConsole(logger, result);

        Assertions.assertThat(logger.plainLines()).contains("✖ New regressions detected.",
                "New warnings do not fail this comparison unless --failOnNewWarnings is enabled.",
                "New variants do not fail this comparison unless --failOnNewVariants is enabled.");
    }

    @Test
    void shouldColorGatingNewVariantsRedAndWarnOnlyVariantsYellowWithWarningNote() {
        CapturingLogger gatingLogger = new CapturingLogger();
        var errorVariant = new OccurrenceDelta(State.NEW_VARIANT, "v1", ProblemKind.SERVER_ERROR, "error", "Other crash", "GET /jobs", "",
                List.of(500), 0, 1, null);
        var gatingResult = new ComparisonResult("baseline", "target", 1, true, List.of(), List.of(errorVariant), List.of(),
                List.of(), List.of(), List.of(), 0, new ComparisonPolicy(false, true));

        BaselineComparisonEngine.renderToConsole(gatingLogger, gatingResult);

        Assertions.assertThat(gatingLogger.rawLines().get(3)).contains(AnsiUtils.boldColor("1 new variants", Ansi.Color.RED));
        Assertions.assertThat(gatingLogger.plainLines()).noneMatch(line -> line.startsWith("New variants do not fail"));

        CapturingLogger warnLogger = new CapturingLogger();
        var warnVariant = new OccurrenceDelta(State.NEW_VARIANT, "v2", ProblemKind.ERROR_MESSAGE, "warn", "Other warning", "GET /jobs", "",
                List.of(400), 0, 1, null);
        var warnResult = new ComparisonResult("baseline", "target", 1, false, List.of(), List.of(warnVariant), List.of(),
                List.of(), List.of(), List.of(), 0, new ComparisonPolicy(false, true));

        BaselineComparisonEngine.renderToConsole(warnLogger, warnResult);

        Assertions.assertThat(warnLogger.rawLines().get(3)).contains(AnsiUtils.boldColor("1 new variants", Ansi.Color.YELLOW));
        Assertions.assertThat(warnLogger.plainLines())
                .contains("New warnings do not fail this comparison unless --failOnNewWarnings is enabled.")
                .noneMatch(line -> line.startsWith("New variants do not fail"));
    }

    @Test
    void shouldExplainAndGateTargetNotComparableOccurrencesAccordingToPolicy() {
        var targetGap = new OccurrenceDelta(State.NOT_COMPARABLE, "p1", ProblemKind.SERVER_ERROR, "error", "Crash",
                "POST /orders", "", List.of(500), 0, 2, null, List.of("HappyPath"), NotComparableReason.OPERATION_NOT_RUN);
        var baselineOnlyGap = new OccurrenceDelta(State.NOT_COMPARABLE, "p2", ProblemKind.SERVER_ERROR, "error", "Old crash",
                "POST /orders", "", List.of(500), 2, 0, null, List.of("HappyPath"), NotComparableReason.DIFFERENT_REQUEST);

        CapturingLogger defaultLogger = new CapturingLogger();
        var defaultResult = new ComparisonResult("baseline", "target", 1, false, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(targetGap), 0, ComparisonPolicy.ERRORS_ONLY);
        BaselineComparisonEngine.renderToConsole(defaultLogger, defaultResult);
        Assertions.assertThat(defaultLogger.rawLines().get(3)).contains(AnsiUtils.boldColor("1 not comparable", Ansi.Color.YELLOW));
        Assertions.assertThat(defaultLogger.plainLines())
                .contains("Unassessed target occurrences do not fail this comparison unless --failOnNotComparable is enabled.");

        CapturingLogger baselineOnlyLogger = new CapturingLogger();
        var baselineOnlyResult = new ComparisonResult("baseline", "target", 1, false, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(baselineOnlyGap), 0, ComparisonPolicy.ERRORS_ONLY);
        BaselineComparisonEngine.renderToConsole(baselineOnlyLogger, baselineOnlyResult);
        Assertions.assertThat(baselineOnlyLogger.plainLines())
                .noneMatch(line -> line.contains("--failOnNotComparable"));

        CapturingLogger strictLogger = new CapturingLogger();
        var strictResult = new ComparisonResult("baseline", "target", 1, true, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(targetGap), 0, new ComparisonPolicy(false, false, true));
        BaselineComparisonEngine.renderToConsole(strictLogger, strictResult);
        Assertions.assertThat(strictLogger.rawLines().get(3)).contains(AnsiUtils.boldColor("1 not comparable", Ansi.Color.RED));
        Assertions.assertThat(strictLogger.plainLines())
                .contains("✖ Unassessed target occurrences failed the comparison (--failOnNotComparable).")
                .noneMatch(line -> line.contains("New regressions detected"));
    }

    @Test
    void shouldExplainUnstableScenariosWithDetailedBreakdownAndDifferentRandomSeeds() {
        var baseline = CatsTestReport.builder().problems(List.of()).randomSeed(-2015888703084546990L).build();
        var target = CatsTestReport.builder().problems(List.of()).randomSeed(7184672758337227324L).build();
        var reports = new BaselineComparisonEngine.Reports("quick-2", "quick-1", baseline, target);
        var unstable = new OccurrenceDelta(State.NOT_COMPARABLE, "p", ProblemKind.STATUS_CODE, "error", "Supplied token null",
                "POST /tokens/batch", "", List.of(400), 0, 6, null, List.of("OnlyRequiredFields"),
                NotComparableReason.UNSTABLE_SCENARIO, "p",
                "baseline got mixed HTTP statuses [201, 400] across 4 tests for the same scenario of OnlyRequiredFields, so only the same request in the baseline can confirm it");
        var comparison = result(List.of(), List.of(), List.of(), List.of(unstable));

        CapturingLogger summaryLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(summaryLogger, comparison, reports, false);
        Assertions.assertThat(summaryLogger.plainLines())
                .contains("Why not comparable: 1 unstable scenario.")
                .contains("Unstable scenarios returned different HTTP status codes in the baseline, so CATS requires matching requests; using the same --seed for both runs makes that likelier.")
                .contains("Runs used different random seeds (baseline: -2015888703084546990, target: 7184672758337227324); re-run with the same --seed to compare identical requests.");

        CapturingLogger verboseLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(verboseLogger, comparison, reports, true);
        Assertions.assertThat(verboseLogger.plainLines())
                .contains("    Coverage: baseline got mixed HTTP statuses [201, 400] across 4 tests for the same scenario of OnlyRequiredFields, so only the same request in the baseline can confirm it.");

        var sameSeedReports = new BaselineComparisonEngine.Reports("a", "b",
                CatsTestReport.builder().problems(List.of()).randomSeed(42L).build(),
                CatsTestReport.builder().problems(List.of()).randomSeed(42L).build());
        CapturingLogger sameSeedLogger = new CapturingLogger();
        ComparisonConsoleRenderer.render(sameSeedLogger, comparison, sameSeedReports, false);
        Assertions.assertThat(sameSeedLogger.plainLines())
                .noneMatch(line -> line.contains("Runs used different random seeds"));
    }

    private static ComparisonResult result(List<OccurrenceDelta> added, List<OccurrenceDelta> fixed,
                                           List<OccurrenceDelta> unchanged, List<OccurrenceDelta> incomparable) {
        return new ComparisonResult("baseline", "target", 1, added.stream().anyMatch(OccurrenceDelta::isError),
                added, List.of(), List.of(), fixed, unchanged, incomparable, 0, null);
    }

    private static OccurrenceDelta incomparable(int baseline, int target, NotComparableReason reason) {
        return new OccurrenceDelta(State.NOT_COMPARABLE, "p", ProblemKind.STATUS_CODE, "error", "Synthetic problem", "POST /orders", "",
                List.of(400), baseline, target, null, List.of("RemoveFields"), reason);
    }

    private static OccurrenceDelta delta(State state, int baseline, int target) {
        return new OccurrenceDelta(state, "p", ProblemKind.STATUS_CODE, "error", "Synthetic problem", "POST /orders", "",
                List.of(400), baseline, target, state == State.UNCHANGED ? MatchedBy.ID : null, List.of("RemoveFields"));
    }

    private static final class CapturingLogger extends PrettyLogger {
        private final List<String> lines = new ArrayList<>();
        private final List<String> raw = new ArrayList<>();

        @Override
        protected void log(com.endava.cats.logging.PrettyLevel level, String message, Object... params) {
            String formatted = MessageFormatter.arrayFormat(message, params).getMessage();
            raw.add(formatted);
            lines.add(ConsoleUtils.stripAnsi(formatted));
        }

        List<String> plainLines() {
            return List.copyOf(lines);
        }

        List<String> rawLines() {
            return List.copyOf(raw);
        }
    }
}
