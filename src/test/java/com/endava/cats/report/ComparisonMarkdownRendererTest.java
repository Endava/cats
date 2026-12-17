package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.NotComparableReason;
import com.endava.cats.report.problem.OccurrenceDelta.State;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.IntStream;

@QuarkusTest
class ComparisonMarkdownRendererTest {

    @Test
    void shouldRenderSummaryTableAndTopTenNewProblemsRankedErrorsFirst() {
        List<OccurrenceDelta> newItems = IntStream.range(0, 12)
                .mapToObj(i -> new OccurrenceDelta(
                        State.NEW,
                        "p" + i,
                        i < 2 ? ProblemKind.SERVER_ERROR : ProblemKind.STATUS_CODE,
                        i < 2 ? "error" : "warn",
                        "Reason | line " + i + "\nnext",
                        "GET /items/" + i,
                        "",
                        List.of(i < 2 ? 500 : 400),
                        0,
                        i + 1,
                        null))
                .toList();
        ComparisonResult result = new ComparisonResult("base-report", "pr-report", 1, true,
                newItems, List.of(), List.of(), List.of(), List.of(), List.of(), 0, null);

        String md = ComparisonMarkdownRenderer.render(result);

        Assertions.assertThat(md)
                .contains("## CATS Regression Comparison")
                .contains("**FAILED**")
                .contains("| New Errors | 2 |")
                .contains("| New Warnings | 10 |")
                .contains("| Fixed | 0 |")
                .contains("| Unchanged | 0 |")
                .contains("Showing top 10 of 12 new problem occurrences")
                .contains("Reason \\| line");
        Assertions.assertThat(md.indexOf("`p1`")).isLessThan(md.indexOf("`p11`"));
        Assertions.assertThat(md.getBytes(StandardCharsets.UTF_8))
                .hasSizeLessThanOrEqualTo(ComparisonMarkdownRenderer.MAX_BYTES);
    }

    @Test
    void shouldNeverRenderGapsAsACleanPass() {
        List<OccurrenceDelta> incomparable = List.of(incomparable(NotComparableReason.PRECONDITION_NOT_MET),
                incomparable(NotComparableReason.DIFFERENT_REQUEST), incomparable(NotComparableReason.PRECONDITION_NOT_MET));
        ComparisonResult result = new ComparisonResult("base", "pr", 1, false, List.of(), List.of(), List.of(), List.of(), List.of(), incomparable, 0, null);

        Assertions.assertThat(ComparisonMarkdownRenderer.render(result))
                .contains("**PASSED WITH GAPS** — No new regressions among comparable occurrences; 3 could not be assessed")
                .contains("| Not Comparable | 3 |")
                .contains("3 occurrence(s) could not be assessed: 1 different request, 2 precondition not met.")
                .contains("the same `--seed` for both runs makes that likelier")
                .doesNotContain("**PASSED** —");
        ComparisonResult clean = new ComparisonResult("base", "pr", 1, false, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), 0, null);
        Assertions.assertThat(ComparisonMarkdownRenderer.render(clean)).contains("**PASSED** — No new regressions detected").doesNotContain("--seed");
    }

    private static OccurrenceDelta incomparable(NotComparableReason reason) {
        return new OccurrenceDelta(State.NOT_COMPARABLE, "p", ProblemKind.SERVER_ERROR, "error", "boom", "GET /items/{id}", "",
                List.of(500), 0, 1, null, List.of("RemoveFields"), reason);
    }

    @Test
    void shouldListEscalatedOccurrencesWhenOnlyEscalationsFailedTheRun() {
        var escalated = new OccurrenceDelta(State.ESCALATED, "esc1", ProblemKind.ACCEPTED_REQUEST, "error",
                "Unexpectedly accepted request", "POST /orders", "body.total", List.of(200), 1, 2, null);
        var result = new ComparisonResult("base", "pr", 1, true, List.of(), List.of(), List.of(escalated), List.of(), List.of(), List.of(), 0, null);

        Assertions.assertThat(ComparisonMarkdownRenderer.render(result))
                .contains("**FAILED** — New regressions detected")
                .contains("| Escalated To Error | 1 |")
                .contains("### Escalated To Error")
                .contains("| `esc1` | ERROR | `POST /orders [body.total]` | Unexpectedly accepted request | 2 |")
                .doesNotContain("### Top New Problems");
    }

    @Test
    void shouldListGatingNewVariantsAndShowWarningFooterOnlyWhenWarningsPass() {
        var variant = new OccurrenceDelta(State.NEW_VARIANT, "v1", ProblemKind.SERVER_ERROR, "error",
                "PatternSyntaxException: Unclosed group", "GET /jobs", "", List.of(500), 0, 2, null);
        var warning = new OccurrenceDelta(State.NEW, "w1", ProblemKind.STATUS_CODE, "warn",
                "Warning", "POST /orders", "", List.of(400), 0, 1, null);
        var result = new ComparisonResult("base", "pr", 1, true, List.of(warning), List.of(variant), List.of(),
                List.of(), List.of(), List.of(), 0, new ComparisonPolicy(false, true));

        Assertions.assertThat(ComparisonMarkdownRenderer.render(result))
                .contains("**FAILED** — New regressions detected")
                .contains("### New Variants")
                .contains("| `v1` | ERROR | `GET /jobs` | PatternSyntaxException: Unclosed group | 2 |")
                .contains("New warnings do not fail this comparison unless `--failOnNewWarnings` is enabled.")
                .doesNotContain("unless `--failOnNewVariants` is enabled");

        var strict = new ComparisonResult("base", "pr", 1, true, List.of(warning), List.of(), List.of(),
                List.of(), List.of(), List.of(), 0, new ComparisonPolicy(true, false));
        Assertions.assertThat(ComparisonMarkdownRenderer.render(strict))
                .doesNotContain("unless `--failOnNewWarnings` is enabled");
    }

    @Test
    void shouldIncludeRunMetadataAndScopeMismatchInHeaderWhenReportsAreProvided() {
        var baseline = CatsTestReport.builder().profile("quick").totalTestsExecuted(100).errors(1).warnings(0)
                .testCases(List.of(ComparisonFixtures.ran("HappyPath"))).build();
        var target = CatsTestReport.builder().profile("ci").totalTestsExecuted(500).errors(2).warnings(3)
                .testCases(List.of(ComparisonFixtures.ran("HappyPath"), ComparisonFixtures.ran("XssInjectionInStringFields"))).build();
        var reports = new BaselineComparisonEngine.Reports("base-rep", "ci-rep", baseline, target);
        var result = new ComparisonResult("base-rep", "ci-rep", 1, false, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), 0, null);

        String md = ComparisonMarkdownRenderer.render(result, reports);

        Assertions.assertThat(md)
                .contains("- **Baseline:** `base-rep` (profile: quick · 100 tests · 1 fuzzer · 1 error · 0 warnings)")
                .contains("- **Target:** `ci-rep` (profile: ci · 500 tests · 2 fuzzers · 2 errors · 3 warnings)")
                .contains("- **Scope:** 1 fuzzer in common · 1 only in target · profiles quick vs ci");
    }

    @Test
    void shouldExplainUnstableScenariosAndDifferentSeedsInMarkdownFooter() {
        var baseline = CatsTestReport.builder().problems(List.of()).randomSeed(1001L).build();
        var target = CatsTestReport.builder().problems(List.of()).randomSeed(2002L).build();
        var reports = new BaselineComparisonEngine.Reports("base", "pr", baseline, target);
        var result = new ComparisonResult("base", "pr", 1, false, List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(incomparable(NotComparableReason.UNSTABLE_SCENARIO)), 0, null);

        Assertions.assertThat(ComparisonMarkdownRenderer.render(result, reports))
                .contains("1 occurrence(s) could not be assessed: 1 unstable scenario.")
                .contains("Unstable scenarios returned different HTTP status codes in the baseline")
                .contains("Runs used different random seeds (baseline: `1001`, target: `2002`)")
                .contains("Unassessed target occurrences do not fail this comparison unless `--failOnNotComparable` is enabled.");
    }

    @Test
    void shouldFailAndListOnlyTargetGatingOccurrencesWhenFailOnNotComparableTriggers() {
        var targetGap = new OccurrenceDelta(State.NOT_COMPARABLE, "t1", ProblemKind.SERVER_ERROR, "error", "Unhandled crash",
                "POST /orders", "", List.of(500), 0, 3, null, List.of("HappyPath"), NotComparableReason.OPERATION_NOT_RUN);
        var baselineOnlyGap = new OccurrenceDelta(State.NOT_COMPARABLE, "b1", ProblemKind.SERVER_ERROR, "error", "Baseline crash",
                "GET /legacy", "", List.of(500), 2, 0, null, List.of("HappyPath"), NotComparableReason.DIFFERENT_REQUEST);
        var result = new ComparisonResult("base", "pr", 1, true, List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(targetGap, baselineOnlyGap), 0, new ComparisonPolicy(false, false, true));

        String md = ComparisonMarkdownRenderer.render(result);

        Assertions.assertThat(md)
                .contains("**FAILED** — Unassessed target occurrences failed the comparison (`--failOnNotComparable`)")
                .contains("### Not Comparable (Target)")
                .contains("| `t1` | ERROR | `POST /orders` | Unhandled crash | 3 |")
                .doesNotContain("| `b1` |")
                .doesNotContain("unless `--failOnNotComparable` is enabled");
    }

    @Test
    void shouldEnforceStrictSixtyKilobyteUtf8Cap() {
        String huge = "é".repeat(45_000);
        String capped = ComparisonMarkdownRenderer.enforceByteCap(huge);

        Assertions.assertThat(capped.getBytes(StandardCharsets.UTF_8))
                .hasSizeLessThanOrEqualTo(ComparisonMarkdownRenderer.MAX_BYTES);
        Assertions.assertThat(capped).contains("Output truncated to fit the 60 KB PR comment limit.");
    }
}
