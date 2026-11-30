package com.endava.cats.model;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Locale;

@QuarkusTest
class CatsTestReportTest {

    @ParameterizedTest
    @CsvSource({
            "error, 500, POST, HappyPathFuzzer, true, false",
            "error, 503, GET, HappyPathFuzzer, true, false",
            "error, 953, GET, HappyPathFuzzer, true, false",
            "error, 999, POST, HappyPathFuzzer, true, false",
            "error, 0, GET, HappyPathFuzzer, true, false",
            "error, 400, POST, HappyPathFuzzer, false, true",
            "error, 200, POST, RemoveFieldsFuzzer, false, true",
            "error, 999, ####, PathCaseLinter, false, true",
            "warn, 400, GET, HappyPathFuzzer, false, false",
            "success, 200, GET, HappyPathFuzzer, false, false"
    })
    void shouldClassifyJunitErrorVsFailureMutuallyExclusively(String result, int status, String method, String fuzzer,
                                                             boolean expectedError, boolean expectedFailure) {
        CatsTestCaseSummary summary = createSummary("Test 1", result, status, method, fuzzer, 10);

        Assertions.assertThat(summary.isJunitError()).isEqualTo(expectedError);
        Assertions.assertThat(summary.isJunitFailure()).isEqualTo(expectedFailure);
        Assertions.assertThat(summary.isJunitError() && summary.isJunitFailure()).isFalse();
    }

    @Test
    void shouldComputeExactJunitCountsAndRootLocaleTimes() {
        List<CatsTestCaseSummary> cases = List.of(
                createSummary("Test 1", "error", 500, "POST", "FuzzerA", 1250),
                createSummary("Test 2", "error", 400, "POST", "FuzzerA", 250),
                createSummary("Test 3", "warn", 200, "GET", "FuzzerB", 100),
                createSummary("Test 4", "success", 200, "GET", "FuzzerB", 50));

        CatsTestReport report = CatsTestReport.builder().testCases(cases).build();

        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            Assertions.assertThat(report.getErrorsJunit()).isEqualTo(1);
            Assertions.assertThat(report.getFailuresJunit()).isEqualTo(1);
            Assertions.assertThat(report.getWarningsJunit()).isEqualTo(1);
            Assertions.assertThat(report.getTestsJunit()).isEqualTo(4);
            Assertions.assertThat(report.getTestSuites()).hasSize(2);
            Assertions.assertThat(report.getTestSuites().getFirst().time).isEqualTo("1.5");
            Assertions.assertThat(CatsTestReport.formatJunitTime(1.2346)).isEqualTo("1.235");
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void shouldSanitizeIllegalXml10CharactersWhilePreservingValidTextAndEmoji() {
        String raw = "ok\t\n\r\u0000\u0008\u000B\u000C\u001F\uD800x\uDC00\uFFFE\uFFFF😀end";
        Assertions.assertThat(CatsTestReport.sanitizeXml10(raw)).isEqualTo("ok\t\n\rx😀end");
        Assertions.assertThat(CatsTestReport.sanitizeXml10(null)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "500, POST, HappyPathFuzzer, Unexpected response code: 500, SERVER_ERROR_5XX",
            "953, GET, HappyPathFuzzer, Connection refused, TRANSPORT_ERROR",
            "999, ####, PathCaseLinter, Path not kebab-case, CONTRACT_LINT",
            "200, POST, SqlInjectionInStringFieldsFuzzer, SQL injection vulnerability detected, SQL_INJECTION",
            "200, GET, HappyPathFuzzer, Response does not match schema, SCHEMA_VALIDATION_FAILURE",
            "400, POST, HappyPathFuzzer, Unexpected response code: 400, UNEXPECTED_RESPONSE_CODE",
            "200, POST, RemoveFieldsFuzzer, Unexpected behaviour: 200, UNEXPECTED_BEHAVIOUR",
            "200, GET, HappyPathFuzzer, Response time exceeds max, CALL_TIMEOUT",
            "400, GET, HappyPathFuzzer, Custom error reason, ASSERTION_FAILURE"
    })
    void shouldClassifySemanticJunitFailureTypes(int status, String method, String fuzzer, String reason, String expectedType) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setResult("error");
        tc.setResultReason(reason);
        tc.setFuzzer(fuzzer);
        tc.setContractPath("/pets");
        tc.setRequest(CatsRequest.builder().httpMethod(method).build());
        tc.setResponse(CatsResponse.builder().responseCode(status).responseTimeInMs(10).body("{}").build());

        CatsTestCaseSummary summary = CatsTestCaseSummary.fromCatsTestCase(tc);
        Assertions.assertThat(CatsTestReport.JunitTestCase.classifyFailureType(summary)).isEqualTo(expectedType);
    }

    private static CatsTestCaseSummary createSummary(String id, String result, int status, String method, String fuzzer, long ms) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId(id);
        tc.setResult(result);
        tc.setFuzzer(fuzzer);
        tc.setContractPath("/pets");
        tc.setRequest(CatsRequest.builder().httpMethod(method).build());
        tc.setResponse(CatsResponse.builder().responseCode(status).responseTimeInMs(ms).body("{}").build());
        return CatsTestCaseSummary.fromCatsTestCase(tc);
    }
}
