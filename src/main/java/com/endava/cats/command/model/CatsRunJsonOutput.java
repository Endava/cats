package com.endava.cats.command.model;

import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffSummary;
import com.endava.cats.util.JsonUtils;
import com.google.gson.Gson;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;

import java.util.List;

/**
 * Structured JSON summary emitted to {@code stdout} when {@code -j} / {@code --json} is passed
 * to the root {@code cats} command (including {@code lint}, {@code run}, and {@code random}). {@code baselineComparison} is
 * the {@code --baseline} comparison when one ran, otherwise {@code null}.
 */
public record CatsRunJsonOutput(
        int exitCode,
        String status,
        String reportPath,
        long requestsAttempted,
        long reportedResults,
        long success,
        long warnings,
        long errors,
        long skippedFromReporting,
        boolean qualityGatePassed,
        String qualityGateDescription,
        List<Problem> problems,
        SpecDiffSummary specDiff,
        ComparisonResult baselineComparison) {

    private static final Gson NUMERIC_COUNTERS_GSON = JsonUtils.GSON.newBuilder()
            .registerTypeAdapter(Long.class, (JsonSerializer<Long>) (value, _, _) -> new JsonPrimitive(value))
            .create();

    /**
     * Serializes this summary to JSON, emitting every counter as a JSON number so consumers can compare
     * them numerically (for example {@code jq '.errors > 0'}).
     *
     * @return the pretty-printed JSON document
     */
    public String toJson() {
        return NUMERIC_COUNTERS_GSON.toJson(this);
    }

    public static CatsRunJsonOutput from(int exitCode, ExecutionSummary summary, String reportPath, List<Problem> problems) {
        return from(exitCode, summary, reportPath, problems, null);
    }

    public static CatsRunJsonOutput from(int exitCode, ExecutionSummary summary, String reportPath,
                                         List<Problem> problems, SpecDiffSummary specDiff) {
        List<Problem> safeProblems = problems == null ? List.of() : List.copyOf(problems);
        if (summary == null) {
            return new CatsRunJsonOutput(exitCode, fallbackStatus(exitCode), reportPath,
                    0L, 0L, 0L, 0L, 0L, 0L, false, "", safeProblems, specDiff, null);
        }
        return new CatsRunJsonOutput(exitCode, resolveStatus(exitCode, summary), reportPath,
                summary.requestsAttempted(), summary.reportedResults(), summary.success(),
                summary.warnings(), summary.errors(), summary.skippedFromReporting(),
                summary.qualityGatePassed() && exitCode == 0, summary.qualityGateDescription(), safeProblems, specDiff, null);
    }

    /**
     * Returns this summary with the result of the {@code --baseline} comparison, so JSON consumers see new, escalated
     * and not comparable occurrences instead of only the quality gate verdict.
     *
     * @param comparison the baseline comparison, or {@code null} without {@code --baseline}
     * @return the summary
     */
    public CatsRunJsonOutput withBaselineComparison(ComparisonResult comparison) {
        return new CatsRunJsonOutput(exitCode, status, reportPath, requestsAttempted, reportedResults, success, warnings, errors,
                skippedFromReporting, qualityGatePassed, qualityGateDescription, problems, specDiff, comparison);
    }

    private static String resolveStatus(int exitCode, ExecutionSummary summary) {
        return summary.outcome() != null
                ? summary.outcome().status().name()
                : fallbackStatus(exitCode);
    }

    private static String fallbackStatus(int exitCode) {
        return exitCode == 0 ? "COMPLETED" : "FAILED";
    }
}
