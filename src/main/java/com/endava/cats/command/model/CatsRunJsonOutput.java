package com.endava.cats.command.model;

import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.util.JsonUtils;
import com.google.gson.Gson;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;

import java.util.List;

/**
 * Structured JSON summary emitted to {@code stdout} when {@code -j} / {@code --json} is passed
 * to the root {@code cats} command (including {@code lint}, {@code run}, and {@code random}).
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
        List<Problem> problems) {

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
        String status = summary != null && summary.outcome() != null && summary.outcome().status() != null
                ? summary.outcome().status().name()
                : (exitCode == 0 ? "COMPLETED" : "FAILED");
        long requestsAttempted = summary != null ? summary.requestsAttempted() : 0L;
        long reportedResults = summary != null ? summary.reportedResults() : 0L;
        long success = summary != null ? summary.success() : 0L;
        long warnings = summary != null ? summary.warnings() : 0L;
        long errors = summary != null ? summary.errors() : 0L;
        long skipped = summary != null ? summary.skippedFromReporting() : 0L;
        boolean gatePassed = summary != null && summary.qualityGatePassed() && exitCode == 0;
        String gateDesc = summary != null ? summary.qualityGateDescription() : "";
        return new CatsRunJsonOutput(exitCode, status, reportPath, requestsAttempted, reportedResults,
                success, warnings, errors, skipped, gatePassed, gateDesc,
                problems == null ? List.of() : List.copyOf(problems));
    }
}
