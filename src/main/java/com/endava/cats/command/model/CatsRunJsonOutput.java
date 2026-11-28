package com.endava.cats.command.model;

import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;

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
