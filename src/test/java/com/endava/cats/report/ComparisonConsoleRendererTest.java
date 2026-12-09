package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.MatchedBy;
import com.endava.cats.report.problem.OccurrenceDelta.State;
import com.endava.cats.util.ConsoleUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.MessageFormatter;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static com.endava.cats.report.ComparisonFixtures.problem;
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
    void shouldDistinguishTheChangedCountsFromTheTotalUnchangedOccurrences() {
        CapturingLogger logger = new CapturingLogger();
        var unchanged = List.of(delta(State.UNCHANGED, 1, 1), delta(State.UNCHANGED, 2, 4));

        ComparisonConsoleRenderer.render(logger, result(List.of(), List.of(), unchanged, List.of()), null);

        Assertions.assertThat(logger.plainLines())
                .contains("Unchanged · test counts changed (2 total) (1)")
                .contains("    baseline 2 tests · target 4 tests");
    }

    @Test
    void shouldExplainMissingSavedCoverageAndKeepRemainingTargetFindingsVisible() {
        CapturingLogger logger = new CapturingLogger();
        var baseline = report(problem("p", ProblemKind.STATUS_CODE, 4));
        var target = CatsTestReport.builder().problems(List.of()).errors(4).warnings(346).skippedFromReporting(19_647).build();
        var reports = new BaselineComparisonEngine.Reports("baseline", "target", baseline, target);

        ComparisonConsoleRenderer.render(logger, result(List.of(), List.of(), List.of(), List.of(delta(State.NOT_COMPARABLE, 4, 0))), reports);

        Assertions.assertThat(logger.plainLines())
                .contains("    baseline 4 tests · target not observed")
                .contains("    Coverage: no saved target results for RemoveFields.")
                .contains("1 occurrence could not be assessed.")
                .contains("Reporting filters omitted results: baseline 0, target 19647. Coverage uses saved tests.")
                .contains("Target findings  4 errors · 346 warnings")
                .contains("✔ No new regressions detected.");
    }

    @Test
    void shouldExplainCoverageWithoutReportMetadataForTheRuntimeBaselineGate() {
        CapturingLogger logger = new CapturingLogger();
        var incomparable = List.of(delta(State.NOT_COMPARABLE, 1, 0), delta(State.NOT_COMPARABLE, 0, 2));

        BaselineComparisonEngine.renderToConsole(logger, result(List.of(), List.of(), List.of(), incomparable));

        Assertions.assertThat(logger.plainLines())
                .contains("    Coverage: no saved target results for this occurrence's fuzzers.")
                .contains("    Coverage: no saved baseline results for this occurrence's fuzzers.")
                .contains("2 occurrences could not be assessed.");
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

    private static ComparisonResult result(List<OccurrenceDelta> added, List<OccurrenceDelta> fixed,
                                           List<OccurrenceDelta> unchanged, List<OccurrenceDelta> incomparable) {
        return new ComparisonResult("baseline", "target", 1, added.stream().anyMatch(OccurrenceDelta::isError),
                added, fixed, unchanged, incomparable, 0);
    }

    private static OccurrenceDelta delta(State state, int baseline, int target) {
        return new OccurrenceDelta(state, "p", ProblemKind.STATUS_CODE, "error", "Synthetic problem", "POST /orders", "",
                List.of(400), baseline, target, state == State.UNCHANGED ? MatchedBy.ID : null);
    }

    private static final class CapturingLogger extends PrettyLogger {
        private final List<String> lines = new ArrayList<>();

        @Override
        protected void log(com.endava.cats.logging.PrettyLevel level, String message, Object... params) {
            String formatted = MessageFormatter.arrayFormat(message, params).getMessage();
            lines.add(ConsoleUtils.stripAnsi(formatted));
        }

        List<String> plainLines() {
            return List.copyOf(lines);
        }
    }
}
