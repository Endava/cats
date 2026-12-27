package com.endava.cats.command.triage;

import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.Problem;
import com.endava.cats.report.BaselineComparisonEngine;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Prevents partial or unreadable saved evidence from being interpreted as a clean report. */
public final class ReportCompleteness {
    private ReportCompleteness() {
    }

    static void validate(CatsTestReport summary, List<TriageTestCase> tests) {
        validate(summary, tests, Set.of());
    }

    static void validate(CatsTestReport summary, List<TriageTestCase> tests, Set<String> verifiedPassingIds) {
        Set<String> present = tests.stream()
                .map(test -> test.testCase().getTestId())
                .collect(Collectors.toCollection(HashSet::new));
        present.addAll(verifiedPassingIds);
        List<String> missing = referencedIds(summary).filter(StringUtils::isNotBlank)
                .distinct().filter(id -> !present.contains(id)).sorted().toList();
        if (missing.isEmpty()) {
            return;
        }
        throw omittedTestFilesReason(summary).map(UnsupportedReportException::new).orElseGet(() -> incompleteReport(missing));
    }

    /**
     * Explains why a report has no test files, when the run was configured not to write them.
     *
     * @param reportFolder the folder of the report
     * @return the explanation, or empty when the report should have test files or cannot be read
     */
    public static Optional<String> omittedTestFilesReason(Path reportFolder) {
        try {
            return omittedTestFilesReason(BaselineComparisonEngine.loadReport(reportFolder));
        } catch (IOException | UnsupportedReportException _) {
            return Optional.empty();
        }
    }

    private static Optional<String> omittedTestFilesReason(CatsTestReport summary) {
        if (!summary.isTestFilesOmitted()) {
            return Optional.empty();
        }
        return Optional.of(isLintReport(summary)
                ? "This report was created by cats lint, which does not write the Test*.json files needed for triage and replay. "
                + "Run cats lint again with --reportFormat HTML_JS,HAR to include them."
                : "This report was created with --summaryOnly, which does not write the Test*.json files needed for triage and replay. "
                + "Run CATS again without --summaryOnly to include them.");
    }

    private static boolean isLintReport(CatsTestReport summary) {
        return summary.getRequestsAttempted() == 0 && Optional.ofNullable(summary.getTestCases()).orElse(List.of()).stream()
                .map(CatsTestCaseSummary::getFuzzer).filter(Objects::nonNull).anyMatch(fuzzer -> fuzzer.endsWith("Linter"));
    }

    static UnsupportedReportException incompleteReport(List<String> missing) {
        String sample = String.join(", ", missing.stream().limit(10).map(id -> normalized(id) + ".json").toList());
        String suffix = missing.size() > 10 ? ", ..." : "";
        return new UnsupportedReportException(
                "Incomplete report: %d referenced test file(s) are missing, unreadable or lack request/response data: %s%s. "
                        .formatted(missing.size(), sample, suffix)
                        + "Copy the complete report including Test*.json, or re-run CATS. No triage or exports were produced.");
    }

    private static Stream<String> referencedIds(CatsTestReport summary) {
        Stream<String> tests = Optional.ofNullable(summary.getTestCases()).orElse(List.of()).stream().map(CatsTestCaseSummary::getId);
        Stream<String> problems = summary.getProblems().stream().flatMap(problem -> problem.occurrences().stream())
                .map(Problem.Occurrence::testIds).flatMap(List::stream);
        return Stream.concat(tests, problems);
    }

    private static String normalized(String id) {
        return StringUtils.deleteWhitespace(StringUtils.defaultString(id));
    }
}
