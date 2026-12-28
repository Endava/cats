package com.endava.cats.command.triage;

import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.fuzzer.rules.LintRuleEngine;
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
     * Explains why the tests of a report cannot be replayed.
     *
     * @param reportFolder the folder of the report
     * @param missingFiles whether some of the selected tests have no file
     * @return the explanation, or empty when the tests should be in the report or the report cannot be read
     */
    public static Optional<String> replayObstacle(Path reportFolder, boolean missingFiles) {
        try {
            CatsTestReport summary = BaselineComparisonEngine.loadReport(reportFolder);
            if (isLintReport(summary)) {
                return Optional.of("This report was created by cats lint, which checks the contract without sending any requests to replay.");
            }
            return missingFiles ? omittedTestFilesReason(summary) : Optional.empty();
        } catch (IOException | UnsupportedReportException _) {
            return Optional.empty();
        }
    }

    private static Optional<String> omittedTestFilesReason(CatsTestReport summary) {
        if (isLintReport(summary)) {
            return Optional.of("This report was created by cats lint, which does not write the Test*.json files needed for triage. "
                    + "Run cats lint again with --reportFormat HTML_JS,HAR to include them.");
        }
        return summary.isTestFilesOmitted()
                ? Optional.of("This report was created with --summaryOnly, which does not write the Test*.json files needed for triage and replay. "
                + "Run CATS again without --summaryOnly to include them.") : Optional.empty();
    }

    private static boolean isLintReport(CatsTestReport summary) {
        return summary.getRequestsAttempted() == 0 && Optional.ofNullable(summary.getTestCases()).orElse(List.of()).stream()
                .map(CatsTestCaseSummary::getFuzzer).filter(Objects::nonNull).anyMatch(fuzzer -> fuzzer.endsWith("Linter") || fuzzer.startsWith(LintRuleEngine.CUSTOM_RULE_PREFIX));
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
