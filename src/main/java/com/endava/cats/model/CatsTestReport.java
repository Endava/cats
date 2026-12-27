package com.endava.cats.model;

import com.endava.cats.util.LongTypeSerializer;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.annotations.SerializedName;
import lombok.Builder;
import lombok.Getter;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Represents a report summarizing the results of CATS tests.
 * This report includes information about the number of warnings, errors, and successful tests.
 */
@Getter
@Builder
public class CatsTestReport {
    private final List<CatsTestCaseSummary> testCases;
    @SerializedName(value = "reportedResults", alternate = "totalTests")
    private final long reportedResults;
    /** Total number of tests executed, including those omitted from the report due to reporting options. */
    private final long totalTestsExecuted;
    @SerializedName(value = "requestsAttempted", alternate = "totalRequests")
    private final long requestsAttempted;
    private final long skippedFromReporting;
    private final int authErrors;
    private final int ioErrors;
    private final long success;
    private final long warnings;
    private final long errors;
    private final long executionTime;
    private final String timestamp;
    private final String catsVersion;
    private final String profile;
    private final String runStatus;
    private final String runStatusDetails;
    private final boolean qualityGatePassed;
    private final String qualityGateDescription;
    @JsonAdapter(LongTypeSerializer.class)
    private final long randomSeed;
    private final boolean successfulResourceReuseEnabled;
    private final long stopAfterTests;
    private final long stopAfterErrors;
    private final long stopAfterTimeInSec;
    private final Long stopAfterConsecutiveUnavailable;
    private final long throttledRequests;
    private final long throttledRequestsRetried;
    private final int throttledOperations;
    private final int effectiveRequestsPerMinute;
    private final String throttlingSummary;
    private final List<String> rateLimitedOperations;
    private final List<ProcessingError> processingErrors;
    /** The version of the problem key rules that produced {@link #problems}; see {@link Problem#KEY_VERSION}. */
    private final int problemKeyVersion;
    /** The failing and warning tests grouped into ranked problems. */
    private final List<Problem> problems;
    /** Volatile response JSON paths observed or detected per operation path. */
    private final Map<String, List<String>> volatileFields;
    /** Operations known to be newly added (from {@code --changedSince}), so findings on them fail baseline gates. */
    private final List<String> addedOperations;
    /** Operations declared in the OpenAPI contract ({@code METHOD /path}), so comparisons distinguish new endpoints from skipped ones. */
    private final List<String> contractOperations;
    /** Whether the run was configured not to write the {@code Test*.json} files, which are needed for triage and replay. */
    private final boolean testFilesOmitted;

    public List<JunitTestSuite> getTestSuites() {
        List<CatsTestCaseSummary> safeCases = safeTestCases();
        Map<String, List<CatsTestCaseSummary>> groupedByFuzzer = safeCases.stream()
                .collect(Collectors.groupingBy(
                        tc -> Optional.ofNullable(tc.getFuzzer()).orElse(""),
                        LinkedHashMap::new,
                        Collectors.toList()));

        return groupedByFuzzer.entrySet().stream()
                .map(entry -> buildJunitSuite(entry.getKey(), entry.getValue()))
                .toList();
    }

    private static JunitTestSuite buildJunitSuite(String fuzzer, List<CatsTestCaseSummary> cases) {
        int failuresPerFuzzer = (int) cases.stream().filter(CatsTestCaseSummary::isJunitFailure).count();
        int errorsPerFuzzer = (int) cases.stream().filter(CatsTestCaseSummary::isJunitError).count();
        int warningsPerFuzzer = (int) cases.stream().filter(CatsTestCaseSummary::getWarning).count();
        double totalTime = cases.stream().mapToDouble(CatsTestCaseSummary::getTimeToExecuteInSec).sum();
        List<JunitTestCase> junitCases = cases.stream().map(JunitTestCase::from).toList();

        JunitTestSuite junitTestSuite = new JunitTestSuite();
        junitTestSuite.fuzzer = sanitizeXml10(fuzzer);
        junitTestSuite.totalTests = cases.size();
        junitTestSuite.failures = failuresPerFuzzer;
        junitTestSuite.warnings = warningsPerFuzzer;
        junitTestSuite.errors = errorsPerFuzzer;
        junitTestSuite.time = formatJunitTime(totalTime);
        junitTestSuite.testCases = junitCases;
        return junitTestSuite;
    }

    /**
     * Retrieves the number of JUnit {@code <failure>} test cases (contract/validation/assertion/linter failures).
     *
     * @return The number of failed tests.
     */
    public int getFailuresJunit() {
        return (int) safeTestCases().stream()
                .filter(CatsTestCaseSummary::isJunitFailure)
                .count();
    }

    /**
     * Retrieves the number of JUnit {@code <error>} test cases (5XX server crashes and transport/I/O errors).
     *
     * @return The number of error tests.
     */
    public int getErrorsJunit() {
        return (int) safeTestCases().stream()
                .filter(CatsTestCaseSummary::isJunitError)
                .count();
    }

    /**
     * Retrieves the number of JUnit {@code <skipped>} test cases (warnings).
     *
     * @return The number of skipped tests.
     */
    public int getWarningsJunit() {
        return (int) safeTestCases().stream()
                .filter(CatsTestCaseSummary::getWarning)
                .count();
    }

    /**
     * Retrieves the exact number of JUnit {@code <testcase>} elements emitted.
     *
     * @return The total number of test cases included in the JUnit report.
     */
    public int getTestsJunit() {
        return safeTestCases().size();
    }

    private List<CatsTestCaseSummary> safeTestCases() {
        return Optional.ofNullable(testCases).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Formats an execution duration in seconds using locale-independent dot decimal notation.
     *
     * @param seconds duration in seconds
     * @return formatted decimal string valid in JUnit XML
     */
    public static String formatJunitTime(double seconds) {
        DecimalFormat decimalFormat = new DecimalFormat("0.###", DecimalFormatSymbols.getInstance(Locale.ROOT));
        return decimalFormat.format(Math.max(0d, seconds));
    }

    /**
     * Strips characters that are illegal in XML 1.0 (control characters except TAB/LF/CR, unpaired UTF-16 surrogates,
     * and non-characters U+FFFE/U+FFFF).
     *
     * @param input raw string (may be {@code null})
     * @return XML 1.0 safe string (never {@code null})
     */
    public static String sanitizeXml10(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length());
        int len = input.length();
        int i = 0;
        while (i < len) {
            char c = input.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < len && Character.isLowSurrogate(input.charAt(i + 1))) {
                    out.append(c).append(input.charAt(i + 1));
                    i += 2;
                    continue;
                }
            } else if (!Character.isLowSurrogate(c) && isValidXml10BmpChar(c)) {
                out.append(c);
            }
            i++;
        }
        return out.toString();
    }

    private static boolean isValidXml10BmpChar(char c) {
        return c == 0x9 || c == 0xA || c == 0xD
                || (c >= 0x20 && c <= 0xD7FF)
                || (c >= 0xE000 && c <= 0xFFFD);
    }

    /**
     * XML-1.0-sanitized view of a {@link CatsTestCaseSummary} rendered in {@code junit.xml}.
     */
    public record JunitTestCase(String key, String displayName, String path, String fuzzer, String timeToExecuteInSec,
                                String result, String failureType, String resultReason, String resultDetails,
                                String detailMessage, String skippedHeader, String skippedMessage,
                                boolean warning, boolean junitError, boolean junitFailure) {
        static JunitTestCase from(CatsTestCaseSummary summary) {
            String key = sanitizeXml10(summary.getKey());
            String path = sanitizeXml10(summary.getPath());
            String reason = sanitizeXml10(summary.getResultReason());
            String details = sanitizeXml10(summary.getResultDetails());
            String detailMessage = joinNonBlank(reason, details);
            String skippedHeader = reason.isBlank() ? "WARN" : "WARN - " + reason;
            String skippedMessage = detailMessage.isEmpty() ? "WARN" : "WARN - " + detailMessage;
            return new JunitTestCase(
                    key,
                    formatDisplayName(key, summary.getHttpMethod(), path),
                    path,
                    sanitizeXml10(summary.getFuzzer()),
                    formatJunitTime(summary.getTimeToExecuteInSec()),
                    sanitizeXml10(summary.getResult()),
                    classifyFailureType(summary),
                    reason,
                    details,
                    detailMessage,
                    skippedHeader,
                    skippedMessage,
                    summary.getWarning(),
                    summary.isJunitError(),
                    summary.isJunitFailure());
        }

        private static String formatDisplayName(String key, String rawMethod, String path) {
            String method = sanitizeXml10(rawMethod).trim();
            boolean validMethod = !method.isEmpty() && !"####".equals(method) && !"N/A".equalsIgnoreCase(method);
            return validMethod
                    ? "%s - %s %s".formatted(key, method.toUpperCase(Locale.ROOT), path)
                    : "%s - %s".formatted(key, path);
        }

        static String classifyFailureType(CatsTestCaseSummary summary) {
            if (summary.isOfflineLinterTest()) {
                return "CONTRACT_LINT";
            }
            return SecurityFindingType.fromReason(summary.getResultReason())
                    .map(Enum::name)
                    .orElseGet(() -> classifyNonSecurityFailureType(summary));
        }

        private static String classifyNonSecurityFailureType(CatsTestCaseSummary summary) {
            if (summary.is5xxResponse()) {
                return "SERVER_ERROR_5XX";
            }
            if (summary.is9xxResponse() || summary.getHttpResponseCode() <= 0) {
                return "TRANSPORT_ERROR";
            }
            return classifyAssertionReason(summary.getResultReason());
        }

        private static String classifyAssertionReason(String reason) {
            if (reason == null || reason.isBlank()) {
                return "ASSERTION_FAILURE";
            }
            String lower = reason.toLowerCase(Locale.ROOT);
            if (lower.contains("schema") || lower.contains("content-type") || lower.contains("not matching")) {
                return "SCHEMA_VALIDATION_FAILURE";
            }
            if (lower.contains("response code")) {
                return "UNEXPECTED_RESPONSE_CODE";
            }
            if (lower.contains("behaviour") || lower.contains("behavior")) {
                return "UNEXPECTED_BEHAVIOUR";
            }
            if (lower.contains("response time")) {
                return "PERFORMANCE_THRESHOLD_EXCEEDED";
            }
            if (lower.contains("redirect loop")) {
                return "REDIRECT_LOOP";
            }
            if (lower.contains("max redirects") || lower.contains("redirect")) {
                return "MAX_REDIRECTS_EXCEEDED";
            }
            return "ASSERTION_FAILURE";
        }

        private static String joinNonBlank(String reason, String details) {
            boolean hasReason = !reason.isBlank();
            boolean hasDetails = !details.isBlank();
            if (hasReason && hasDetails) {
                return reason + " - " + details;
            }
            return hasReason ? reason : details;
        }
    }

    public static class JunitTestSuite {
        String fuzzer;
        int totalTests;
        int failures;
        int errors;
        int warnings;
        String time;
        List<JunitTestCase> testCases;
    }
}
