package com.endava.cats.report.sarif;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.openapi.handler.index.SpecPositionIndex;
import com.endava.cats.report.problem.OccurrenceKey;
import com.endava.cats.report.sarif.SarifModels.SarifLog;
import com.endava.cats.report.sarif.SarifModels.SarifResult;
import com.endava.cats.report.sarif.SarifModels.SarifRule;
import com.endava.cats.report.sarif.SarifReportBuilder.SarifBuildContext;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.SensitiveDataPolicy;
import com.endava.cats.report.wfc.WfcFaultClassifier;
import com.webfuzzing.commons.faults.DefinedFaultCategory;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class SarifReportBuilderTest {

    @Test
    void shouldBuildValidSarif210WithDeduplicatedRulesFingerprintsSeveritiesAndSpecPositions() throws Exception {
        SpecPositionIndex index = new SpecPositionIndex();
        index.parseSpecs(Path.of("src/test/resources/petstore.yml"));

        CatsTestCaseSummary pass = summary("Test 1", "HappyPathFuzzer", "/pets", "GET", "success", 200,
                "All good", "", null, null);
        CatsTestCaseSummary authBypass = summary("Test 2", "BypassAuthenticationFuzzer", "/pets", "POST", "error", 200,
                "Unexpected behaviour: 200", "Endpoint accepted unauthenticated POST", FindingConfidence.CONFIRMED, "prob1234");
        CatsTestCaseSummary crash1 = summary("Test 3", "SqlInjectionInStringFieldsFuzzer", "/pets", "POST", "error", 500,
                "Unexpected response code: 500", "Server crashed", null, null);
        CatsTestCaseSummary crash2 = summary("Test 4", "SqlInjectionInStringFieldsFuzzer", "/pets/{id}", "GET", "error", 500,
                "Unexpected response code: 500", "Server crashed again", null, null);
        CatsTestCaseSummary linterError = summary("Test 5", "PathCaseLinter", "/pets", "####", "error", 999,
                "Path not following naming", "Linter error", null, null);
        CatsTestCaseSummary warning = summary("Test 6", "RecommendedHttpCodesLinter", "/pets", "GET", "warn", 400,
                "Undocumented response code", "Missing 400", null, null);

        SarifBuildContext context = new SarifBuildContext("15.1.0", "src/test/resources/petstore.yml", index, new ReportingArguments());
        SarifLog log = SarifReportBuilder.build(List.of(pass, authBypass, crash1, crash2, linterError, warning), context);

        Assertions.assertThat(log.schema()).isEqualTo("https://json.schemastore.org/sarif-2.1.0.json");
        Assertions.assertThat(log.version()).isEqualTo("2.1.0");
        Assertions.assertThat(log.runs()).hasSize(1);

        var driver = log.runs().getFirst().tool().driver();
        Assertions.assertThat(driver.name()).isEqualTo("CATS");
        Assertions.assertThat(driver.version()).isEqualTo("15.1.0");
        Assertions.assertThat(driver.informationUri()).isEqualTo("https://endava.github.io/cats/");

        // Deduplicated and sorted by normalized rule id (4 unique fuzzers/linters across 5 findings)
        Assertions.assertThat(driver.rules())
                .extracting(SarifRule::id)
                .containsExactly("BypassAuthentication", "PathCaseLinter", "RecommendedHttpCodesLinter", "SqlInjectionInStringFields");

        SarifRule bypassRule = driver.rules().get(0);
        Assertions.assertThat(bypassRule.properties()).containsEntry("security-severity", "9.0");
        Assertions.assertThat(bypassRule.properties().get("tags"))
                .asInstanceOf(InstanceOfAssertFactories.list(String.class))
                .contains("api-testing", "security", "owasp");

        SarifRule linterRule = driver.rules().get(1);
        Assertions.assertThat(linterRule.properties()).containsEntry("security-severity", "5.0");
        Assertions.assertThat(linterRule.properties().get("tags"))
                .asInstanceOf(InstanceOfAssertFactories.list(String.class))
                .contains("api-testing", "contract-lint");

        SarifRule warnRule = driver.rules().get(2);
        Assertions.assertThat(warnRule.properties()).containsEntry("security-severity", "3.0");

        SarifRule sqliRule = driver.rules().get(3);
        Assertions.assertThat(sqliRule.properties()).containsEntry("security-severity", "7.0");

        // Results exclude success test
        List<SarifResult> results = log.runs().getFirst().results();
        Assertions.assertThat(results).hasSize(5);

        SarifResult first = results.getFirst();
        Assertions.assertThat(first.ruleId()).isEqualTo("BypassAuthentication");
        Assertions.assertThat(first.level()).isEqualTo("error");
        Assertions.assertThat(first.partialFingerprints().get("primaryLocationLineHash")).matches("[0-9a-f]{64}");
        Assertions.assertThat(first.locations()).hasSize(1);
        var phys = first.locations().getFirst().physicalLocation();
        Assertions.assertThat(phys.artifactLocation().uri()).isEqualTo("src/test/resources/petstore.yml");
        Assertions.assertThat(phys.region().startLine()).isGreaterThan(1);
        var logical = first.locations().getFirst().logicalLocations().getFirst();
        Assertions.assertThat(logical.name()).isEqualTo("POST /pets");
        Assertions.assertThat(logical.kind()).isEqualTo("operation");
        Assertions.assertThat(first.properties()).containsEntry("testId", "Test 2")
                .containsEntry("httpMethod", "POST")
                .containsEntry("path", "/pets")
                .containsEntry("httpStatusCode", 200)
                .containsEntry("problemId", "prob1234");
        Assertions.assertThat(first.properties()).containsKey("wfcFaultCode");
    }

    @Test
    void shouldKeepTheSamePropertyOrderInEveryRun() {
        CatsTestCaseSummary finding = summary("Test 2", "BypassAuthenticationFuzzer", "/pets", "POST", "error", 200,
                "Unexpected behaviour: 200", "Endpoint accepted unauthenticated POST", FindingConfidence.CONFIRMED, "prob1234");

        SarifLog log = SarifReportBuilder.build(List.of(finding), new SarifBuildContext("1", null, null, new ReportingArguments()));

        Assertions.assertThat(log.runs().getFirst().tool().driver().rules().getFirst().properties().keySet())
                .containsExactly("tags", "security-severity");
        Assertions.assertThat(log.runs().getFirst().results().getFirst().properties().keySet())
                .containsExactly("testId", "httpMethod", "path", "httpStatusCode", "resultReason", "wfcFaultCode", "problemId");
    }

    @Test
    void shouldReportTheSameFaultCodeInEveryRunWhenATestHasSeveralFaults() {
        CatsTestCaseSummary finding = summary("Test 2", "CheckSecurityHeadersFuzzer", "/pets", "GET", "error", 201,
                "Missing recommended security headers", "", null, null);
        Assertions.assertThat(WfcFaultClassifier.classify(finding, null)).hasSizeGreaterThan(1);

        SarifLog log = SarifReportBuilder.build(List.of(finding), new SarifBuildContext("1", null, null, new ReportingArguments()));

        Assertions.assertThat(log.runs().getFirst().results().getFirst().properties())
                .containsEntry("wfcFaultCode", DefinedFaultCategory.HTTP_STATUS_NO_201_IF_GET.getCode());
    }

    @Test
    void shouldMaskSecretsInMessagesAndReasons() {
        ReportingArguments reportingArguments = new ReportingArguments();
        reportingArguments.registerSensitiveField("apiKey", "SERVICE_KEY", "super-secret-value-999");

        CatsTestCaseSummary leak = summary("Test 1", "HappyPathFuzzer", "/pets", "GET", "error", 500,
                "Failed with super-secret-value-999",
                "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig at https://api.test/pets?apiKey=mysecret&page=1",
                null, null);

        SarifBuildContext context = new SarifBuildContext("15.1.0", null, null, reportingArguments);
        SarifLog log = SarifReportBuilder.build(List.of(leak), context);

        SarifResult result = log.runs().getFirst().results().getFirst();
        Assertions.assertThat(result.message().text())
                .doesNotContain("super-secret-value-999", "eyJhbGciOiJIUzI1NiJ9", "mysecret")
                .contains("[REDACTED]");
        Assertions.assertThat(result.locations().getFirst().physicalLocation().artifactLocation().uri())
                .isEqualTo("openapi.yaml");
        Assertions.assertThat(result.locations().getFirst().physicalLocation().region().startLine())
                .isEqualTo(1);
    }

    @Test
    void shouldMaskRuntimeSensitiveHeaderAndQueryParamSecretsInMessages() {
        ReportingArguments reportingArguments = new ReportingArguments();
        reportingArguments.registerSensitiveHeaders(Set.of("X-Api-Key"));
        reportingArguments.registerSensitiveQueryParams(Set.of("api_key"));

        // Also simulate SensitiveDataPolicy.sanitize capturing raw values from a request
        CatsTestCase sanitizedSource = new CatsTestCase();
        sanitizedSource.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://api.test/pets?api_key=raw-query-secret-888")
                .headers(List.of(new KeyValuePair<>("X-Api-Key", "raw-header-secret-777")))
                .build());
        sanitizedSource.setResponse(CatsResponse.builder().responseCode(500).body("{}").build());
        SensitiveDataPolicy.sanitize(sanitizedSource, reportingArguments);

        CatsTestCaseSummary leak = summary("Test 1", "HappyPathFuzzer", "/pets", "GET", "error", 500,
                "Rejected X-Api-Key: inline-header-secret and api_key=inline-query-secret",
                "Echoed raw-header-secret-777 and raw-query-secret-888 in error body",
                null, null);

        SarifLog log = SarifReportBuilder.build(List.of(leak), new SarifBuildContext("15.1.0", null, null, reportingArguments));
        String message = log.runs().getFirst().results().getFirst().message().text();

        Assertions.assertThat(message)
                .doesNotContain("inline-header-secret", "inline-query-secret", "raw-header-secret-777", "raw-query-secret-888")
                .contains("[REDACTED]");
    }

    @Test
    void shouldIgnoreFuzzNoiseAndCapRuntimeSensitiveValues() {
        ReportingArguments reportingArguments = new ReportingArguments();
        reportingArguments.registerSensitiveValue("super-secret-api-key-99");
        reportingArguments.registerSensitiveValue("true");
        reportingArguments.registerSensitiveValue("false");
        reportingArguments.registerSensitiveValue("null");
        reportingArguments.registerSensitiveValue("undefined");
        reportingArguments.registerSensitiveValue("error");
        reportingArguments.registerSensitiveValue("short");
        reportingArguments.registerSensitiveValue("aaaaaaaaaa");
        reportingArguments.registerSensitiveValue("x".repeat(40_000));
        reportingArguments.registerSensitiveValue("valid-long-" + "a".repeat(600));

        Assertions.assertThat(reportingArguments.getRuntimeSensitiveValues())
                .containsExactly("super-secret-api-key-99");

        CatsTestCaseSummary finding = summary("Test 1", "HappyPathFuzzer", "/pets", "GET", "error", 500,
                "Expected true not null", "Leaked super-secret-api-key-99 with aaaaaaaaaa", null, null);
        SarifLog log = SarifReportBuilder.build(List.of(finding), new SarifBuildContext("15.1.0", null, null, reportingArguments));
        String message = log.runs().getFirst().results().getFirst().message().text();

        Assertions.assertThat(message)
                .contains("Expected true not null", "aaaaaaaaaa", "[REDACTED]")
                .doesNotContain("super-secret-api-key-99");

        for (int i = 0; i < 300; i++) {
            reportingArguments.registerSensitiveValue("unique-secret-value-" + i);
        }
        Assertions.assertThat(reportingArguments.getRuntimeSensitiveValues()).hasSize(256);
    }

    @Test
    void shouldEncodeSpacesAndExternalAbsolutePathsAsValidRfc3986ArtifactUris() {
        String relativeWithSpaces = SarifReportBuilder.normalizeArtifactUri("specs/my api.yml");
        Assertions.assertThat(relativeWithSpaces).isEqualTo("specs/my%20api.yml");
        Assertions.assertThatCode(() -> URI.create(relativeWithSpaces)).doesNotThrowAnyException();

        Path externalPath = Path.of(System.getProperty("java.io.tmpdir"), "cats-external-spec", "my api.yml")
                .toAbsolutePath().normalize();
        String externalUri = SarifReportBuilder.normalizeArtifactUri(externalPath.toString());
        Assertions.assertThat(externalUri).startsWith("file://").contains("my%20api.yml").doesNotContain(" ");
        Assertions.assertThatCode(() -> URI.create(externalUri)).doesNotThrowAnyException();
    }

    @Test
    void shouldResolveProblemIdFromProblemsListWhenSummaryProblemIdIsUnset() {
        CatsTestCaseSummary withoutProblemId = summary("Test 2", "SqlInjectionFuzzer", "/pets", "POST", "error", 500,
                "Unexpected response code: 500", "Crash", null, null);
        CatsTestCaseSummary withProblemId = summary("Test 2", "SqlInjectionFuzzer", "/pets", "POST", "error", 500,
                "Unexpected response code: 500", "Crash", null, "deadbeef");
        Problem problem = Problem.builder()
                .id("deadbeef")
                .kind(ProblemKind.SERVER_ERROR)
                .title("Server error")
                .level("error")
                .reasons(List.of("Unexpected response code: 500"))
                .testCount(1)
                .occurrences(List.of(new Problem.Occurrence("POST /pets", List.of(), List.of("Test 2"), List.of(500), List.of("SqlInjection"))))
                .build();

        SarifBuildContext ctx = new SarifBuildContext("15.1.0", null, null, new ReportingArguments());
        SarifResult fromProblems = SarifReportBuilder.build(List.of(withoutProblemId), List.of(problem), ctx)
                .runs().getFirst().results().getFirst();
        SarifResult fromSummary = SarifReportBuilder.build(List.of(withProblemId), List.of(), ctx)
                .runs().getFirst().results().getFirst();

        Assertions.assertThat(fromProblems.properties()).containsEntry("problemId", "deadbeef");
        Assertions.assertThat(fromProblems.partialFingerprints()).isEqualTo(fromSummary.partialFingerprints());
    }

    @Test
    void shouldKeepSarifFingerprintsStableOnLibraryFrameLineShiftsWhileSeparatingDistinctMessages() {
        String lib1 = "com.fasterxml.jackson.databind.ObjectMapper.readValue@ObjectMapper.java:3566";
        String lib2 = "com.fasterxml.jackson.databind.ObjectMapper.readValue@ObjectMapper.java:3570";
        CatsTestCaseSummary s1 = summary("Test 1", "HappyPath", "/pets", "POST", "error", 500, "Server error", "Crash", null, "p1");
        CatsTestCaseSummary s2 = summary("Test 2", "HappyPath", "/pets", "POST", "error", 500, "Server error", "Crash", null, "p2");
        CatsTestCaseSummary s3 = summary("Test 3", "HappyPath", "/pets", "POST", "error", 500, "Server error", "Crash", null, "p3");
        Problem p1 = serverErrorProblem("p1", "Test 1", "IllegalArgumentException: Cannot deserialize LocalDate @ " + lib1, lib1);
        Problem p2 = serverErrorProblem("p2", "Test 2", "IllegalArgumentException: Cannot deserialize LocalDate @ " + lib2, lib2);
        Problem p3 = serverErrorProblem("p3", "Test 3", "IllegalArgumentException: Unexpected end-of-input @ " + lib1, lib1);

        SarifBuildContext ctx = new SarifBuildContext("15.6.1", null, null, new ReportingArguments());
        var r1 = sarifFor(s1, p1, ctx);
        var r2 = sarifFor(s2, p2, ctx);
        var r3 = sarifFor(s3, p3, ctx);

        Assertions.assertThat(r1.partialFingerprints()).isEqualTo(r2.partialFingerprints());
        Assertions.assertThat(r1.partialFingerprints()).isNotEqualTo(r3.partialFingerprints());
    }

    private static SarifResult sarifFor(CatsTestCaseSummary summary, Problem problem, SarifBuildContext ctx) {
        Problem.Occurrence occurrence = problem.occurrences().getFirst();
        Problem.MessageVariant variant = occurrence.messageVariants().getFirst();
        OccurrenceKey key = OccurrenceKey.typed(problem, occurrence, variant)
                .orElseGet(() -> OccurrenceKey.message(problem, occurrence, variant, variant.message()));
        var findings = new SarifReportBuilder.SarifFindings(List.of(problem), Map.of(summary.getId(), key));
        return SarifReportBuilder.build(List.of(summary), findings, ctx).runs().getFirst().results().getFirst();
    }

    private static Problem serverErrorProblem(String id, String testId, String message, String frame) {
        var variant = new Problem.MessageVariant(message, "IllegalArgumentException", frame, List.of(testId), List.of("HappyPath"), "error", null);
        return Problem.builder().id(id).kind(ProblemKind.SERVER_ERROR).title(message).level("error")
                .reasons(List.of("Server error")).testCount(1)
                .occurrences(List.of(new Problem.Occurrence("POST /pets", List.of(), List.of(testId), List.of(500), List.of("HappyPath"), List.of(variant))))
                .build();
    }

    @Test
    void shouldProduceValidEmptySarifLogWhenNoErrorsOrWarningsExist() {
        CatsTestCaseSummary pass = summary("Test 1", "HappyPathFuzzer", "/pets", "GET", "success", 200,
                Reason.ALL_GOOD.value(), "", null, null);

        SarifBuildContext context = new SarifBuildContext("", "https://example.com/openapi.json", null, null);
        SarifLog log = SarifReportBuilder.build(List.of(pass), context);

        Assertions.assertThat(log.version()).isEqualTo("2.1.0");
        Assertions.assertThat(log.runs().getFirst().tool().driver().version()).isEqualTo("1.0.0");
        Assertions.assertThat(log.runs().getFirst().tool().driver().rules()).isEmpty();
        Assertions.assertThat(log.runs().getFirst().results()).isEmpty();
    }

    @Test
    void shouldHandleNullInputsMessageFallbacksUriFormsAndShowSecrets() {
        SarifLog emptyFromNull = SarifReportBuilder.build(null, (List<Problem>) null, new SarifBuildContext(null, null, null, null));
        Assertions.assertThat(emptyFromNull.runs().getFirst().results()).isEmpty();
        Assertions.assertThat(SarifReportBuilder.build(null, (SarifReportBuilder.SarifFindings) null, new SarifBuildContext(null, null, null, null))
                .runs().getFirst().results()).isEmpty();

        Assertions.assertThat(SarifReportBuilder.normalizeRuleId(null)).isEqualTo("UnknownFuzzer");
        Assertions.assertThat(SarifReportBuilder.normalizeRuleId("Fuzzer")).isEqualTo("Fuzzer");
        Assertions.assertThat(SarifReportBuilder.normalizeArtifactUri(null)).isEqualTo("openapi.yaml");
        Assertions.assertThat(SarifReportBuilder.normalizeArtifactUri("https://api.example.com/my spec.yml"))
                .isEqualTo("https://api.example.com/my%20spec.yml");
        Assertions.assertThat(SarifReportBuilder.normalizeArtifactUri("file:///tmp/my spec.yml"))
                .isEqualTo("file:///tmp/my%20spec.yml");

        CatsTestCaseSummary detailsOnly = summary("Test 10", "CustomFuzzer", "/pets", "N/A", "error", 400,
                "", "Only details present", null, null);
        CatsTestCase scenarioTc = new CatsTestCase();
        scenarioTc.setTestId("Test 11");
        scenarioTc.setFuzzer("CustomFuzzer");
        scenarioTc.setContractPath("/pets");
        scenarioTc.setPath("/pets");
        scenarioTc.setResult("warn");
        scenarioTc.setResultReason("");
        scenarioTc.setResultDetails("");
        scenarioTc.setScenario("Scenario fallback text");
        scenarioTc.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost:8080/pets").build());
        scenarioTc.setResponse(CatsResponse.builder().responseCode(400).responseTimeInMs(10).body("{}").build());
        CatsTestCaseSummary scenarioOnly = CatsTestCaseSummary.fromCatsTestCase(scenarioTc);
        CatsTestCaseSummary ruleIdFallback = summary("Test 12", "CustomFuzzer", "/pets", "GET", "warn", 400,
                "", "", null, null);
        CatsTestCaseSummary tentativeAuth = summary("Test 13", "BypassAuthenticationFuzzer", "/pets", "POST", "error", 200,
                "Unexpected behaviour: 200", "{\"password\":\"secret-json-val\"}", FindingConfidence.TENTATIVE, null);

        ReportingArguments showSecrets = new ReportingArguments();
        new CommandLine(showSecrets).parseArgs("--showSecrets");
        SarifLog unmaskedLog = SarifReportBuilder.build(List.of(tentativeAuth),
                new SarifBuildContext("15.1.0", "src/test/resources/petstore.yml", null, showSecrets));
        Assertions.assertThat(unmaskedLog.runs().getFirst().results().getFirst().message().text())
                .contains("secret-json-val");

        ReportingArguments maskedArgs = new ReportingArguments();
        new CommandLine(maskedArgs).parseArgs("--maskFields", "password");
        SarifLog maskedLog = SarifReportBuilder.build(
                List.of(detailsOnly, scenarioOnly, ruleIdFallback, tentativeAuth),
                new SarifBuildContext("15.1.0", "src/test/resources/petstore.yml", null, maskedArgs));
        List<SarifResult> results = maskedLog.runs().getFirst().results();
        Assertions.assertThat(results.get(0).message().text()).isEqualTo("Only details present");
        Assertions.assertThat(results.get(1).message().text()).isEqualTo("Scenario fallback text");
        Assertions.assertThat(results.get(2).message().text()).isEqualTo("Custom");
        Assertions.assertThat(results.get(3).message().text()).doesNotContain("secret-json-val").contains("[REDACTED]");
    }

    private static CatsTestCaseSummary summary(String id, String fuzzer, String path, String method,
                                               String result, int status, String reason, String details,
                                               FindingConfidence confidence, String problemId) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId(id);
        tc.setFuzzer(fuzzer);
        tc.setContractPath(path);
        tc.setPath(path);
        tc.setResult(result);
        tc.setResultReason(reason);
        tc.setResultDetails(details);
        tc.setConfidence(confidence);
        tc.setRequest(CatsRequest.builder().httpMethod(method).url("http://localhost:8080" + path).build());
        tc.setResponse(CatsResponse.builder().responseCode(status).responseTimeInMs(10).body("{}").build());
        CatsTestCaseSummary summary = CatsTestCaseSummary.fromCatsTestCase(tc);
        if (problemId != null) {
            summary.assignProblem(problemId);
        }
        return summary;
    }
}
