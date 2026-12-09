package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.report.problem.OccurrenceDelta;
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
                newItems, List.of(), List.of(), List.of(), 0);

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
        Assertions.assertThat(md.getBytes(StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(ComparisonMarkdownRenderer.MAX_BYTES);
    }

    @Test
    void shouldEnforceStrictSixtyKilobyteUtf8Cap() {
        String huge = "é".repeat(45_000);
        String capped = ComparisonMarkdownRenderer.enforceByteCap(huge);

        Assertions.assertThat(capped.getBytes(StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(ComparisonMarkdownRenderer.MAX_BYTES);
        Assertions.assertThat(capped).contains("Output truncated to fit the 60 KB PR comment limit.");
    }
}
