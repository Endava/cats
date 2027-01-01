package com.endava.cats.report;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;

@QuarkusTest
class ComparisonRunSummaryTest {

    private static CatsTestCaseSummary summaryWithFuzzer(String fuzzer) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setFuzzer(fuzzer);
        tc.setRequest(CatsRequest.builder().httpMethod("GET").build());
        tc.setResponse(CatsResponse.builder().responseCode(200).build());
        return CatsTestCaseSummary.fromCatsTestCase(tc);
    }

    @Test
    void shouldExtractMetadataWithFallbackTestCountsAndBlankProfileNormalization() {
        Assertions.assertThat(ComparisonRunSummary.from(null)).isEqualTo(ComparisonRunSummary.EMPTY);
        Assertions.assertThat(ComparisonRunSummary.EMPTY.hasMetadata()).isFalse();
        Assertions.assertThat(ComparisonRunSummary.EMPTY.formatParts(" | ")).isEqualTo("0 errors | 0 warnings");

        CatsTestReport fromSaved = CatsTestReport.builder()
                .profile("  ci\r\nprofile ")
                .testCases(Arrays.asList(summaryWithFuzzer(" HappyPathFuzzer "), summaryWithFuzzer("   "), null))
                .errors(2)
                .warnings(1)
                .build();
        ComparisonRunSummary savedSummary = ComparisonRunSummary.from(fromSaved);
        Assertions.assertThat(savedSummary.profile()).isEqualTo("ci  profile");
        Assertions.assertThat(savedSummary.tests()).isEqualTo(2);
        Assertions.assertThat(savedSummary.fuzzers()).containsExactly("HappyPathFuzzer");
        Assertions.assertThat(savedSummary.hasMetadata()).isTrue();
        Assertions.assertThat(savedSummary.formatParts(", "))
                .isEqualTo("profile: ci  profile, 2 tests, 1 fuzzer, 2 errors, 1 warning");

        CatsTestReport fromReported = CatsTestReport.builder()
                .profile("   ")
                .reportedResults(7)
                .build();
        Assertions.assertThat(ComparisonRunSummary.from(fromReported).profile()).isNull();
        Assertions.assertThat(ComparisonRunSummary.from(fromReported).tests()).isEqualTo(7);

        CatsTestReport fromExecuted = CatsTestReport.builder()
                .totalTestsExecuted(42)
                .reportedResults(7)
                .build();
        Assertions.assertThat(ComparisonRunSummary.from(fromExecuted).tests()).isEqualTo(42);
    }

    @Test
    void shouldDescribeScopeOverlapAcrossMatchingAndMismatchedRuns() {
        ComparisonRunSummary noFuzzersA = new ComparisonRunSummary("security", 0, Set.of(), 0, 0);
        ComparisonRunSummary noFuzzersB = new ComparisonRunSummary("ci", 0, Set.of(), 0, 0);
        ComparisonRunSummary noFuzzersSame = new ComparisonRunSummary("SECURITY", 0, Set.of(), 0, 0);

        var diffProfilesOnly = ComparisonRunSummary.ScopeOverlap.of(noFuzzersA, noFuzzersB);
        Assertions.assertThat(diffProfilesOnly.hasFuzzers()).isFalse();
        Assertions.assertThat(diffProfilesOnly.mismatch()).isTrue();
        Assertions.assertThat(diffProfilesOnly.describe(", ")).isEqualTo("different profiles (security vs ci)");

        var sameProfilesNoFuzzers = ComparisonRunSummary.ScopeOverlap.of(noFuzzersA, noFuzzersSame);
        Assertions.assertThat(sameProfilesNoFuzzers.mismatch()).isFalse();
        Assertions.assertThat(sameProfilesNoFuzzers.describe(", ")).isEmpty();

        ComparisonRunSummary base = new ComparisonRunSummary("ci", 10, Set.of("F1", "F2"), 0, 0);
        ComparisonRunSummary sameTarget = new ComparisonRunSummary("ci", 10, Set.of("F1", "F2"), 0, 0);
        ComparisonRunSummary diffTarget = new ComparisonRunSummary("security", 10, Set.of("F2", "F3"), 1, 0);

        var matching = ComparisonRunSummary.ScopeOverlap.of(base, sameTarget);
        Assertions.assertThat(matching.mismatch()).isFalse();
        Assertions.assertThat(matching.describe(", ")).isEqualTo("2 fuzzers in common (matching scope)");

        var mismatched = ComparisonRunSummary.ScopeOverlap.of(base, diffTarget);
        Assertions.assertThat(mismatched.mismatch()).isTrue();
        Assertions.assertThat(mismatched.describe("; "))
                .isEqualTo("1 fuzzer in common; 1 only in baseline; 1 only in target; profiles ci vs security");
    }

    @Test
    void shouldCheckIndividualHasMetadataConditions() {
        Assertions.assertThat(new ComparisonRunSummary("p", 0, Set.of(), 0, 0).hasMetadata()).isTrue();
        Assertions.assertThat(new ComparisonRunSummary(null, 1, Set.of(), 0, 0).hasMetadata()).isTrue();
        Assertions.assertThat(new ComparisonRunSummary(null, 0, Set.of("F"), 0, 0).hasMetadata()).isTrue();
        Assertions.assertThat(new ComparisonRunSummary(null, 0, Set.of(), 1, 0).hasMetadata()).isTrue();
        Assertions.assertThat(new ComparisonRunSummary(null, 0, Set.of(), 0, 1).hasMetadata()).isTrue();
    }
}
