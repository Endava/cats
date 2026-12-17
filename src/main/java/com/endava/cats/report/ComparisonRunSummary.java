package com.endava.cats.report;

import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.util.ConsoleUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Concise run-scope metadata extracted from a persisted {@link CatsTestReport} for comparison summaries. */
record ComparisonRunSummary(String profile, long tests, Set<String> fuzzers, long errors, long warnings) {
    static final ComparisonRunSummary EMPTY = new ComparisonRunSummary(null, 0, Set.of(), 0, 0);

    static ComparisonRunSummary from(CatsTestReport report) {
        if (report == null) {
            return EMPTY;
        }
        List<CatsTestCaseSummary> safeCases = Optional.ofNullable(report.getTestCases()).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .toList();
        Set<String> fuzzers = safeCases.stream()
                .map(CatsTestCaseSummary::getFuzzer)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(Predicate.not(String::isEmpty))
                .collect(Collectors.toUnmodifiableSet());
        long tests = resolveTestCount(report, safeCases.size());
        String profile = normalizeBlank(report.getProfile());
        return new ComparisonRunSummary(profile, tests, fuzzers, report.getErrors(), report.getWarnings());
    }

    boolean hasMetadata() {
        return profile != null || tests > 0 || !fuzzers.isEmpty() || errors > 0 || warnings > 0;
    }

    String formatParts(String separator) {
        List<String> parts = new ArrayList<>();
        if (profile != null) {
            parts.add("profile: " + profile);
        }
        if (tests > 0) {
            parts.add(ConsoleUtils.pluralize(tests, "test"));
        }
        if (!fuzzers.isEmpty()) {
            parts.add(ConsoleUtils.pluralize(fuzzers.size(), "fuzzer"));
        }
        parts.add(ConsoleUtils.pluralize(errors, "error"));
        parts.add(ConsoleUtils.pluralize(warnings, "warning"));
        return String.join(separator, parts);
    }

    private static long resolveTestCount(CatsTestReport report, int savedCount) {
        if (report.getTotalTestsExecuted() > 0) {
            return report.getTotalTestsExecuted();
        }
        return report.getReportedResults() > 0 ? report.getReportedResults() : savedCount;
    }

    private static String normalizeBlank(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.replace('\r', ' ').replace('\n', ' ').trim();
    }

    /** Fuzzer and profile overlap between baseline and target runs. */
    record ScopeOverlap(int commonFuzzers, int baselineOnlyFuzzers, int targetOnlyFuzzers,
                        String baselineProfile, String targetProfile) {
        static ScopeOverlap of(ComparisonRunSummary baseline, ComparisonRunSummary target) {
            int common = (int) baseline.fuzzers().stream().filter(target.fuzzers()::contains).count();
            int baselineOnly = baseline.fuzzers().size() - common;
            int targetOnly = target.fuzzers().size() - common;
            return new ScopeOverlap(common, baselineOnly, targetOnly, baseline.profile(), target.profile());
        }

        boolean hasFuzzers() {
            return commonFuzzers > 0 || baselineOnlyFuzzers > 0 || targetOnlyFuzzers > 0;
        }

        boolean profilesDiffer() {
            return baselineProfile != null && targetProfile != null && !baselineProfile.equalsIgnoreCase(targetProfile);
        }

        boolean mismatch() {
            return baselineOnlyFuzzers > 0 || targetOnlyFuzzers > 0 || profilesDiffer();
        }

        String describe(String separator) {
            if (!hasFuzzers()) {
                return profilesDiffer() ? "different profiles (%s vs %s)".formatted(baselineProfile, targetProfile) : "";
            }
            List<String> parts = new ArrayList<>();
            parts.add(ConsoleUtils.pluralize(commonFuzzers, "fuzzer") + " in common");
            if (baselineOnlyFuzzers > 0) {
                parts.add(ConsoleUtils.formatNumber(baselineOnlyFuzzers) + " only in baseline");
            }
            if (targetOnlyFuzzers > 0) {
                parts.add(ConsoleUtils.formatNumber(targetOnlyFuzzers) + " only in target");
            }
            if (parts.size() == 1 && !profilesDiffer()) {
                return parts.getFirst() + " (matching scope)";
            }
            if (profilesDiffer()) {
                parts.add("profiles %s vs %s".formatted(baselineProfile, targetProfile));
            }
            return String.join(separator, parts);
        }
    }
}
