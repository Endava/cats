package com.endava.cats.report;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.Problem;
import com.endava.cats.report.problem.ProblemCatalog;
import com.endava.cats.report.problem.ResponseSchemaNames;
import com.endava.cats.report.wfc.WfcFaultClassifier;
import com.endava.cats.util.KeyValuePair;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

@QuarkusTest
class BaselineFailureRegistryTest {

    @Test
    void shouldRequireAnIdentifiableBaselineWithAnHttpResponse() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        CatsTestCase unnamed = testCase("", "HappyPath", "error", "GET", "/orders", 500, "", "Database down");
        CatsTestCase noResponse = testCase("Test 1", "HappyPath", "error", "GET", "/orders", 500, "", "Database down");
        noResponse.setResponse(null);
        CatsTestCase warning = testCase("Test 3", "RemoveFields", "warning", "GET", "/orders", 500, "", "Database down");

        registry.recordOrAnnotate(null);
        registry.recordOrAnnotate(unnamed);
        registry.recordOrAnnotate(noResponse);
        registry.recordOrAnnotate(warning);
        Assertions.assertThat(warning.getSameErrorAsBaselineTest()).isNull();

        registry.recordOrAnnotate(testCase("Test 2", "HappyPath", "error", "GET", "/orders", 500, "", "Database down"));
        registry.recordOrAnnotate(warning);
        Assertions.assertThat(warning.getSameErrorAsBaselineTest()).isEqualTo("Test 2");
    }

    @Test
    void shouldAnnotateFuzzedTestMatchingBaselineOperationStatusAndSignature() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        CatsTestCase baseline = testCase("Test 3", "HappyPath", "error", "POST", "/orders", 500,
                "{\"customerId\":\"c-100\"}", "{\"message\":\"Customer 'c-100' does not exist\"}");
        CatsTestCase fuzzed = testCase("Test 12", "RemoveFields", "error", "POST", "/orders", 500,
                "{\"customerId\":\"c-100\",\"note\":\"x\"}", "{\"message\":\"Customer 'c-100' does not exist\"}");

        registry.recordOrAnnotate(baseline);
        registry.recordOrAnnotate(fuzzed);

        Assertions.assertThat(baseline.hasSameErrorAsBaseline()).isFalse();
        Assertions.assertThat(baseline.getSameErrorAsBaselineTest()).isNull();
        Assertions.assertThat(fuzzed.hasSameErrorAsBaseline()).isTrue();
        Assertions.assertThat(fuzzed.getSameErrorAsBaselineTest()).isEqualTo("Test 3");
        Assertions.assertThat(fuzzed.getSameErrorAsBaselineFuzzer()).isEqualTo("HappyPath");
        Assertions.assertThat(fuzzed.getSameErrorAsBaselineTestPage()).isEqualTo("Test3.html");
        Assertions.assertThat(fuzzed.getTestKey()).isEqualTo("Test12");
    }

    @Test
    void shouldNeverAnnotateSeedTestsEvenWhenAnotherSeedTestFailedFirst() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        CatsTestCase happyPath = testCase("Test 1", "HappyPathFuzzer", "error", "POST", "/orders", 500,
                "{}", "{\"message\":\"Database down\"}");
        CatsTestCase onlyRequired = testCase("Test 2", "OnlyRequiredFieldsFuzzer", "error", "POST", "/orders", 500,
                "{}", "{\"message\":\"Database down\"}");

        registry.recordOrAnnotate(happyPath);
        registry.recordOrAnnotate(onlyRequired);

        Assertions.assertThat(happyPath.getSameErrorAsBaselineTest()).isNull();
        Assertions.assertThat(onlyRequired.getSameErrorAsBaselineTest()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
            "GET, /orders, 500, {\"message\":\"Database down\"}",
            "POST, /payments, 500, {\"message\":\"Database down\"}",
            "POST, /orders, 502, {\"message\":\"Database down\"}",
            "POST, /orders, 500, {\"message\":\"NullPointerException in OrderService\"}"
    })
    void shouldNotAnnotateWhenOperationStatusOrSignatureDiffers(String method, String path, int status, String body) {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        registry.recordOrAnnotate(testCase("Test 1", "HappyPath", "error", "POST", "/orders", 500,
                "{}", "{\"message\":\"Database down\"}"));

        CatsTestCase fuzzed = testCase("Test 9", "RemoveFields", "error", method, path, status, "{}", body);
        registry.recordOrAnnotate(fuzzed);

        Assertions.assertThat(fuzzed.getSameErrorAsBaselineTest()).isNull();
        Assertions.assertThat(fuzzed.getSameErrorAsBaselineFuzzer()).isNull();
    }

    @Test
    void shouldNotAnnotateWhenTheFindingDiffersEvenIfTheEchoedBodyMatchesTheBaseline() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        String echoedResource = "{\"token\":\"abc123\",\"label\":\"x\",\"state\":\"ACTIVE\"}";
        CatsTestCase baseline = testCase("Test 1", "HappyPath", "warn", "POST", "/tokens", 201, "{}", echoedResource);
        baseline.setResultReason("Not matching response schema");
        CatsTestCase sameFinding = testCase("Test 2", "RemoveFields", "warn", "POST", "/tokens", 201, "{}", echoedResource);
        sameFinding.setResultReason("Not matching response schema");
        CatsTestCase otherFinding = testCase("Test 3", "XssInjectionInStringFields", "warn", "POST", "/tokens", 201, "{}", echoedResource);
        otherFinding.setResultReason("XSS payload reflected in response");

        registry.recordOrAnnotate(baseline);
        registry.recordOrAnnotate(sameFinding);
        registry.recordOrAnnotate(otherFinding);

        Assertions.assertThat(sameFinding.getSameErrorAsBaselineTest()).isEqualTo("Test 1");
        Assertions.assertThat(otherFinding.getSameErrorAsBaselineTest()).isNull();
    }

    @Test
    void shouldCorrelateServerErrorsWhateverTheirResultReasonWording() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        String crash = "{\"error\":\"Database connection pool exhausted\"}";
        CatsTestCase seed = testCase("Test 1", "HappyPath", "error", "POST", "/orders", 500, "{}", crash);
        seed.setResultReason("Unexpected response code: 500");
        CatsTestCase fuzzed = testCase("Test 2", "RemoveFields", "error", "POST", "/orders", 500, "{}", crash);
        fuzzed.setResultReason("Server error");

        registry.recordOrAnnotate(seed);
        registry.recordOrAnnotate(fuzzed);

        Assertions.assertThat(fuzzed.getSameErrorAsBaselineTest()).isEqualTo("Test 1");
        Assertions.assertThat(fuzzed.getSameErrorAsBaselineFuzzer()).isEqualTo("HappyPath");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
            "NULL",
            "''",
            "'   '",
            "[Empty response body]"
    })
    void shouldNeverRecordOrAnnotateEmptyBodies(String emptyBody) {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        CatsTestCase baseline = testCase("Test 1", "HappyPath", "error", "GET", "/orders", 500, "", emptyBody);
        CatsTestCase fuzzed = testCase("Test 2", "ExtraHeaders", "error", "GET", "/orders", 500, "", emptyBody);

        registry.recordOrAnnotate(baseline);
        registry.recordOrAnnotate(fuzzed);

        Assertions.assertThat(fuzzed.getSameErrorAsBaselineTest()).isNull();
    }

    @Test
    void shouldAnnotateEmptyBody3xxRedirectsMatchingBaselineLocation() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        CatsTestCase baseline = testCase("Test 1", "HappyPath", "error", "GET", "/orders", 302, "", "");
        baseline.setResultReason("Unexpected behaviour 302");
        baseline.setResponse(CatsResponse.builder().responseCode(302).body("")
                .headers(List.of(new KeyValuePair<>("Location", "/login?next=%2Forders"))).build());

        CatsTestCase sameRedirect = testCase("Test 2", "DummyRequestHeaders", "error", "GET", "/orders", 302, "", "");
        sameRedirect.setResultReason("Unexpected behaviour 302");
        sameRedirect.setResponse(CatsResponse.builder().responseCode(302).body("")
                .headers(List.of(new KeyValuePair<>("Location", "/login?next=%2Fother"))).build());

        CatsTestCase differentRedirect = testCase("Test 3", "BypassAuthentication", "error", "GET", "/orders", 302, "", "");
        differentRedirect.setResultReason("Unexpected behaviour 302");
        differentRedirect.setResponse(CatsResponse.builder().responseCode(302).body("")
                .headers(List.of(new KeyValuePair<>("Location", "/maintenance"))).build());

        registry.recordOrAnnotate(baseline);
        registry.recordOrAnnotate(sameRedirect);
        registry.recordOrAnnotate(differentRedirect);

        Assertions.assertThat(sameRedirect.getSameErrorAsBaselineTest()).isEqualTo("Test 1");
        Assertions.assertThat(sameRedirect.getSameErrorAsBaselineFuzzer()).isEqualTo("HappyPath");
        Assertions.assertThat(differentRedirect.getSameErrorAsBaselineTest()).isNull();

        CatsTestCase noLocationSeed = testCase("Test 4", "HappyPath", "error", "GET", "/no-loc", 302, "", "");
        CatsTestCase noLocationOther = testCase("Test 5", "RemoveFields", "error", "GET", "/no-loc", 302, "", "");
        registry.recordOrAnnotate(noLocationSeed);
        registry.recordOrAnnotate(noLocationOther);
        Assertions.assertThat(noLocationOther.getSameErrorAsBaselineTest()).isEqualTo("Test 4");
    }

    @Test
    void shouldClearRecordedBaselineFailuresBetweenRuns() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        registry.recordOrAnnotate(testCase("Test 1", "HappyPath", "error", "POST", "/orders", 500,
                "{}", "{\"message\":\"Database down\"}"));
        registry.clear();

        CatsTestCase nextRunTest = testCase("Test 5", "RemoveFields", "error", "POST", "/orders", 500,
                "{}", "{\"message\":\"Database down\"}");
        registry.recordOrAnnotate(nextRunTest);

        Assertions.assertThat(nextRunTest.getSameErrorAsBaselineTest()).isNull();
    }

    @Test
    void shouldNotChangeResultsCountsBaselineComparisonOrWfcFaultsWhenAnnotated() {
        CatsTestCase unannotated = testCase("Test 10", "RemoveFields", "error", "POST", "/orders", 500,
                "{\"name\":\"x\"}", "{\"message\":\"Database down\"}");
        unannotated.setResultReason("Unexpected response code: 500");

        CatsTestCase annotated = testCase("Test 10", "RemoveFields", "error", "POST", "/orders", 500,
                "{\"name\":\"x\"}", "{\"message\":\"Database down\"}");
        annotated.setResultReason("Unexpected response code: 500");

        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        CatsTestCase baseline = testCase("Test 1", "HappyPath", "error", "POST", "/orders", 500,
                "{\"name\":\"x\"}", "{\"message\":\"Database down\"}");
        baseline.setResultReason("Unexpected response code: 500");
        registry.recordOrAnnotate(baseline);
        registry.recordOrAnnotate(annotated);

        CatsTestCaseSummary summaryBefore = CatsTestCaseSummary.fromCatsTestCase(unannotated);
        CatsTestCaseSummary summaryAfter = CatsTestCaseSummary.fromCatsTestCase(annotated);

        Assertions.assertThat(annotated.getResult()).isEqualTo(unannotated.getResult());
        Assertions.assertThat(annotated.getResultReason()).isEqualTo(unannotated.getResultReason());
        Assertions.assertThat(summaryAfter.getSameErrorAsBaselineTest()).isEqualTo("Test 1");
        Assertions.assertThat(summaryAfter.getSameErrorAsBaselineFuzzer()).isEqualTo("HappyPath");

        ClusterCompute.assignErrorTemplates(List.of(summaryBefore));
        ClusterCompute.assignErrorTemplates(List.of(summaryAfter));
        var schemas = new ResponseSchemaNames(null);
        var before = CatsTestReport.builder().problemKeyVersion(Problem.KEY_VERSION).testCases(List.of(summaryBefore))
                .problems(ProblemCatalog.build(List.of(summaryBefore), schemas)).build();
        var after = CatsTestReport.builder().problemKeyVersion(Problem.KEY_VERSION).testCases(List.of(summaryAfter))
                .problems(ProblemCatalog.build(List.of(summaryAfter), schemas)).build();
        var comparison = BaselineComparisonEngine.compare(new BaselineComparisonEngine.Reports("before", "after", before, after), new ComparisonPolicy(true, false));
        Assertions.assertThat(comparison.regression()).isFalse();
        Assertions.assertThat(comparison.unchangedOccurrences()).hasSize(1);

        Assertions.assertThat(WfcFaultClassifier.classify(summaryAfter, annotated))
                .isEqualTo(WfcFaultClassifier.classify(summaryBefore, unannotated));
    }

    @Test
    void shouldHandleBlankFuzzerInvalidOperationJsonBodyFallbackAndSeedTestDetection() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        registry.recordOrAnnotate(null);

        CatsTestCase blankFuzzer = testCase("Test 1", "   ", "error", "GET", "/items", 500, "{}", "{\"err\":\"boom\"}");
        registry.recordOrAnnotate(blankFuzzer);

        CatsTestCase placeholderOp = testCase("Test 2", "HappyPath", "error", "####", "####", 500, "{}", "{\"err\":\"boom\"}");
        registry.recordOrAnnotate(placeholderOp);

        CatsTestCase noResponse = testCase("Test 3", "HappyPath", "error", "GET", "/items", 500, "{}", "{\"err\":\"boom\"}");
        noResponse.setResponse(null);
        registry.recordOrAnnotate(noResponse);

        CatsTestCase jsonBodyOnlySeed = new CatsTestCase();
        jsonBodyOnlySeed.setTestId("Test 4");
        jsonBodyOnlySeed.setFuzzer("HappyPathFuzzer");
        jsonBodyOnlySeed.setResult("warning");
        jsonBodyOnlySeed.setPath("/json-only");
        jsonBodyOnlySeed.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost:8080/json-only").payload("{}").build());
        jsonBodyOnlySeed.setResponse(CatsResponse.builder().responseCode(500).body("")
                .jsonBody(JsonParser.parseString("{\"error\":\"db failure\"}")).build());
        registry.recordOrAnnotate(jsonBodyOnlySeed);

        CatsTestCase matchingNonSeed = new CatsTestCase();
        matchingNonSeed.setTestId("Test 5");
        matchingNonSeed.setFuzzer("RemoveFieldsFuzzer");
        matchingNonSeed.setResult("warning");
        matchingNonSeed.setPath("/json-only");
        matchingNonSeed.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost:8080/json-only").payload("{}").build());
        matchingNonSeed.setResponse(CatsResponse.builder().responseCode(500).body("")
                .jsonBody(JsonParser.parseString("{\"error\":\"db failure\"}")).build());
        registry.recordOrAnnotate(matchingNonSeed);
        Assertions.assertThat(matchingNonSeed.getSameErrorAsBaselineTest()).isEqualTo("Test 4");

        Assertions.assertThat(BaselineFailureRegistry.isSeedTestCase(null)).isFalse();
        Assertions.assertThat(BaselineFailureRegistry.isSeedTestCase(jsonBodyOnlySeed)).isTrue();
        Assertions.assertThat(BaselineFailureRegistry.isSeedTestCase(matchingNonSeed)).isFalse();
    }

    @Test
    void shouldUnwrapNotAJsonEnvelopeWhenAnnotatingDeserializedReportTestCases() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        String xml = "<error><message>Invalid field value</message></error>";
        CatsTestCase seed = new CatsTestCase();
        seed.setTestId("Test 1");
        seed.setFuzzer("HappyPath");
        seed.setResult("error");
        seed.setContractPath("/movies");
        seed.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost:8080/movies").payload("{}").build());
        seed.setResponse(CatsResponse.builder().responseCode(500).body("")
                .jsonBody(JsonParser.parseString("{\"notAJson\":\"" + xml + "\"}")).build());

        CatsTestCase fuzzed = testCase("Test 2", "RemoveFields", "error", "POST", "/movies", 500, "{}", xml);

        registry.recordOrAnnotate(seed);
        registry.recordOrAnnotate(fuzzed);

        Assertions.assertThat(fuzzed.getSameErrorAsBaselineTest()).isEqualTo("Test 1");
        Assertions.assertThat(fuzzed.getSameErrorAsBaselineFuzzer()).isEqualTo("HappyPath");
    }

    @Test
    void shouldUseOccurrenceKeyTypedPrecedenceWhenCorrelatingSeedFailures() {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        CatsTestCase frameSeed = testCase("Test 1", "HappyPath", "error", "GET", "/regex", 500, "{}",
                "java.util.regex.PatternSyntaxException: Unclosed group near index 4\n\tat com.acme.RegexService.compile(RegexService.java:42)");
        CatsTestCase frameFuzzed = testCase("Test 2", "RemoveFields", "error", "GET", "/regex", 500, "{}",
                "java.util.regex.PatternSyntaxException: Dangling meta character near index 1\n\tat com.acme.RegexService.compile(RegexService.java:42)");
        registry.recordOrAnnotate(frameSeed);
        registry.recordOrAnnotate(frameFuzzed);
        Assertions.assertThat(frameFuzzed.getSameErrorAsBaselineTest()).isEqualTo("Test 1");

        CatsTestCase clientCodeSeed = testCase("Test 7", "HappyPath", "error", "POST", "/orders", 409, "{}",
                "{\"code\":\"ORD-17\",\"message\":\"Order locked\"}");
        CatsTestCase clientCodeFuzzed = testCase("Test 8", "RemoveFields", "error", "POST", "/orders", 409, "{}",
                "{\"code\":\"ORD-17\",\"message\":\"Order archived\"}");
        registry.recordOrAnnotate(clientCodeSeed);
        registry.recordOrAnnotate(clientCodeFuzzed);
        Assertions.assertThat(clientCodeFuzzed.getSameErrorAsBaselineTest()).isEqualTo("Test 7");

        CatsTestCase noFrame500Seed = testCase("Test 3", "HappyPath", "error", "POST", "/items", 500, "{}",
                "{\"exception\":\"PatternSyntaxException\",\"message\":\"Unclosed group near index 4\"}");
        CatsTestCase noFrame500Other = testCase("Test 4", "RemoveFields", "error", "POST", "/items", 500, "{}",
                "{\"exception\":\"PatternSyntaxException\",\"message\":\"Dangling meta character near index 1\"}");
        registry.recordOrAnnotate(noFrame500Seed);
        registry.recordOrAnnotate(noFrame500Other);
        Assertions.assertThat(noFrame500Other.getSameErrorAsBaselineTest()).isNull();

        CatsTestCase genericTitleSeed = testCase("Test 5", "HappyPath", "error", "GET", "/orders/{id}", 404, "{}",
                "{\"title\":\"Not Found\",\"detail\":\"user 5 missing\"}");
        CatsTestCase genericTitleOther = testCase("Test 6", "InvalidValuesInPathFuzzer", "error", "GET", "/orders/{id}", 404, "{}",
                "{\"title\":\"Not Found\",\"detail\":\"order 9 missing\"}");
        registry.recordOrAnnotate(genericTitleSeed);
        registry.recordOrAnnotate(genericTitleOther);
        Assertions.assertThat(genericTitleOther.getSameErrorAsBaselineTest()).isNull();
    }

    private static CatsTestCase testCase(String id, String fuzzer, String result, String method, String path,
                                         int statusCode, String payload, String responseBody) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId(id);
        tc.setFuzzer(fuzzer);
        tc.setResult(result);
        tc.setContractPath(path);
        tc.setPath(path);
        tc.setRequest(CatsRequest.builder().httpMethod(method).url("http://localhost:8080" + path).payload(payload).build());
        tc.setResponse(CatsResponse.builder().responseCode(statusCode).body(responseBody).build());
        return tc;
    }
}
