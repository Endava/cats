package com.endava.cats.report;

import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.util.OpenApiUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.inject.Instance;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

@QuarkusTest
class TestCaseExporterSarifTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldWriteValidSarif210StandaloneAndPreserveTestJsonFiles() throws Exception {
        ReportingArguments reportingArguments = new ReportingArguments();
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);

        CatsGlobalContext globalContext = new CatsGlobalContext();
        CatsConfiguration config = new CatsConfiguration("15.1.0", "src/test/resources/petstore.yml",
                "http://localhost:8080", List.of(HttpMethod.GET, HttpMethod.POST), 10, 100, 2, 2);
        globalContext.init(OpenApiUtils.readOpenApi("src/test/resources/petstore.yml"),
                List.of("application/json"), new Properties(), config, Set.of(), Set.of());

        ReportingArguments spyReportingArgs = Mockito.spy(reportingArguments);
        Mockito.when(spyReportingArgs.getReportFormat()).thenReturn(List.of(ReportingArguments.ReportFormat.SARIF));

        TestCaseExporterSarif sarifExporter = new TestCaseExporterSarif(
                spyReportingArgs, globalContext, processingArguments, stopArguments);
        sarifExporter.appVersion = "15.1.0";

        @SuppressWarnings("unchecked")
        Instance<TestCaseExporter> exporters = Mockito.mock(Instance.class);
        Mockito.when(exporters.stream()).thenAnswer(_ -> Stream.of(sarifExporter));

        TestReportsGenerator generator = new TestReportsGenerator(exporters, spyReportingArgs);
        generator.initPath(tempDir.toString());
        generator.writeHelperFiles();
        spyReportingArgs.registerSensitiveField("secret", "API_SECRET", "top-secret-token-123");

        CatsTestCase tc1 = new CatsTestCase();
        tc1.setTestId("Test 1");
        tc1.setScenario("Happy path GET /pets");
        tc1.setResult("success");
        tc1.setResultReason("All good");
        tc1.setFuzzer("HappyPath");
        tc1.setContractPath("/pets");
        tc1.setPath("/pets");
        tc1.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost:8080/pets").build());
        tc1.setResponse(CatsResponse.builder().responseCode(200).responseTimeInMs(12).body("[]").build());

        CatsTestCase tc2 = new CatsTestCase();
        tc2.setTestId("Test 2");
        tc2.setScenario("SQLi POST /pets");
        tc2.setResult("error");
        tc2.setResultReason("Unexpected response code: 500");
        tc2.setResultDetails("Leaked top-secret-token-123 in stack trace");
        tc2.setFuzzer("SqlInjectionInStringFieldsFuzzer");
        tc2.setContractPath("/pets");
        tc2.setPath("/pets");
        tc2.setIdentity("alice");
        tc2.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost:8080/pets").payload("{}").build());
        tc2.setResponse(CatsResponse.builder().responseCode(500).responseTimeInMs(33).body("{\"err\":\"fail\"}").build());

        generator.writeTestCase(tc1);
        generator.writeTestCase(tc2);

        List<CatsTestCaseSummary> summaries = List.of(
                CatsTestCaseSummary.fromCatsTestCase(tc1),
                CatsTestCaseSummary.fromCatsTestCase(tc2));
        ExecutionSummary execSummary = new ExecutionSummary(
                2, 2, 1, 0, 0, 1, 0, 0,
                Map.of(200, 1, 500, 1), Map.of("/pets", 1L),
                false, "fail on error", RunOutcome.completed());

        Problem problem = Problem.builder()
                .id("a1b2c3d4")
                .kind(ProblemKind.SERVER_ERROR)
                .title("Server error")
                .level("error")
                .reasons(List.of("Unexpected response code: 500"))
                .testCount(1)
                .occurrences(List.of(new Problem.Occurrence("POST /pets", List.of(), List.of("Test 2"), List.of(500), List.of("SqlInjectionInStringFields"))))
                .build();

        generator.writeSummary(summaries, execSummary, List.of(problem));

        Assertions.assertThat(tempDir.resolve("Test1.json")).exists();
        Assertions.assertThat(tempDir.resolve("Test2.json")).exists();

        Path sarifPath = tempDir.resolve(TestCaseExporterSarif.SARIF_REPORT_FILE);
        Assertions.assertThat(sarifPath).exists();
        String sarifJson = Files.readString(sarifPath, StandardCharsets.UTF_8);
        Assertions.assertThat(sarifJson).doesNotContain("top-secret-token-123");

        JsonObject root = JsonParser.parseString(sarifJson).getAsJsonObject();
        Assertions.assertThat(root.get("$schema").getAsString()).isEqualTo("https://json.schemastore.org/sarif-2.1.0.json");
        Assertions.assertThat(root.get("version").getAsString()).isEqualTo("2.1.0");
        JsonObject run = root.getAsJsonArray("runs").get(0).getAsJsonObject();
        JsonArray results = run.getAsJsonArray("results");
        Assertions.assertThat(results).hasSize(1);
        JsonObject firstResult = results.get(0).getAsJsonObject();
        Assertions.assertThat(firstResult.getAsJsonObject("properties").get("problemId").getAsString())
                .isEqualTo("a1b2c3d4");
        Assertions.assertThat(firstResult.getAsJsonObject("properties").get("identity").getAsString())
                .isEqualTo("alice");
        JsonObject region = firstResult
                .getAsJsonArray("locations").get(0).getAsJsonObject()
                .getAsJsonObject("physicalLocation")
                .getAsJsonObject("region");
        Assertions.assertThat(region.get("startLine").getAsInt()).isGreaterThan(1);
        Assertions.assertThat(sarifExporter.getSpecificHelperFiles()).isEmpty();
        Assertions.assertThat(sarifExporter.getSummaryReportTitle()).isEqualTo(TestCaseExporterSarif.SARIF_REPORT_FILE);

        FilterArguments lintFilter = new FilterArguments();
        lintFilter.setTotalCountType(FilterArguments.TotalCountType.LINTERS);
        sarifExporter.setFilterArguments(lintFilter);
        CatsTestCase tc3 = new CatsTestCase();
        tc3.setTestId("Test 3");
        tc3.setScenario("Lint check");
        tc3.setResult("error");
        tc3.setRequest(CatsRequest.builder().httpMethod("GET").url("http://empty/pets").build());
        tc3.setResponse(CatsResponse.builder().responseCode(999).body("{}").build());
        sarifExporter.writeTestCase(tc3);
        Assertions.assertThat(tempDir.resolve("Test3.json")).doesNotExist();
    }

    @Test
    void shouldExportWfc304305307AndIdentityIntoSarifAndSupportBlackboxFor307() throws Exception {
        ReportingArguments reportingArguments = new ReportingArguments();
        CatsGlobalContext globalContext = new CatsGlobalContext();
        CatsConfiguration config = new CatsConfiguration("15.1.0", "src/test/resources/petstore.yml",
                "http://localhost:8080", List.of(HttpMethod.GET), 10, 100, 1, 1);
        globalContext.init(OpenApiUtils.readOpenApi("src/test/resources/petstore.yml"),
                List.of("application/json"), new Properties(), config, Set.of(), Set.of());

        CatsTestCase tc304 = accessPolicyTestCase("Test 1", "warn",
                com.endava.cats.model.CatsResultFactory.Reason.RESOURCE_EXISTENCE_LEAKED.value(),
                "ResourceExistenceLeakageFuzzer", 403, "bob", null);
        CatsTestCase tc305 = accessPolicyTestCase("Test 2", "warn",
                com.endava.cats.model.CatsResultFactory.Reason.AUTHENTICATED_REJECTED_AS_ANONYMOUS.value(),
                "AuthenticatedRejectedAsAnonymousFuzzer", 401, "alice", null);
        CatsTestCase tc307 = accessPolicyTestCase("Test 3", "error",
                com.endava.cats.model.CatsResultFactory.Reason.ANONYMOUS_ACCESS_WHERE_DENIED.value(),
                "AnonymousAccessWhereDeniedFuzzer", 200, "anonymous", com.endava.cats.model.FindingConfidence.CONFIRMED);

        List<CatsTestCaseSummary> summaries = List.of(
                CatsTestCaseSummary.fromCatsTestCase(tc304),
                CatsTestCaseSummary.fromCatsTestCase(tc305),
                CatsTestCaseSummary.fromCatsTestCase(tc307));

        var sarifLog = com.endava.cats.report.sarif.SarifReportBuilder.build(
                summaries,
                new com.endava.cats.report.sarif.SarifReportBuilder.SarifBuildContext(
                        "15.1.0", "src/test/resources/petstore.yml", null, reportingArguments));

        var results = sarifLog.runs().getFirst().results();
        Assertions.assertThat(results).hasSize(3);
        Assertions.assertThat(results).extracting(r -> r.properties().get("wfcFaultCode"))
                .containsExactlyInAnyOrder(304, 305, 307);
        Assertions.assertThat(results).extracting(r -> r.properties().get("identity"))
                .containsExactlyInAnyOrder("bob", "alice", "anonymous");
        Assertions.assertThat(com.endava.cats.report.security.SecurityFindingClassifier.isHighSeverity(
                com.endava.cats.model.FindingEvidence.from(CatsTestCaseSummary.fromCatsTestCase(tc307)))).isTrue();
    }

    private static CatsTestCase accessPolicyTestCase(String id, String result, String reason, String fuzzer,
                                                     int status, String identity,
                                                     com.endava.cats.model.FindingConfidence confidence) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId(id);
        tc.setScenario(reason);
        tc.setResult(result);
        tc.setResultReason(reason);
        tc.setFuzzer(fuzzer);
        tc.setContractPath("/pets/{id}");
        tc.setPath("/pets/{id}");
        tc.setIdentity(identity);
        tc.setConfidence(confidence);
        tc.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost:8080/pets/1").build());
        tc.setResponse(CatsResponse.builder().responseCode(status).responseTimeInMs(5).body("{}").build());
        return tc;
    }
}
