package com.endava.cats.command;

import com.endava.cats.args.CheckArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import com.endava.cats.tui.model.TestResultSnapshot;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@QuarkusTest
class SmokeCommandTest {
    private SmokeCommand smokeCommand;
    private CatsCommand catsCommand;
    private FilterArguments filterArguments;

    @BeforeEach
    void setup() {
        smokeCommand = new SmokeCommand();
        catsCommand = Mockito.mock(CatsCommand.class);
        filterArguments = Mockito.mock(FilterArguments.class);
        CheckArguments checkArguments = new CheckArguments();
        Mockito.when(filterArguments.getCheckArguments()).thenReturn(checkArguments);

        ReflectionTestUtils.setField(catsCommand, "executionEventPublisher", new CatsExecutionEventPublisher());
        ReflectionTestUtils.setField(catsCommand, "processingArguments", new ProcessingArguments());
        ReflectionTestUtils.setField(catsCommand, "runtimeResourcePool", Mockito.mock(RuntimeResourcePool.class));
        Mockito.when(catsCommand.runtimeResourcePool.unresolvedOperations()).thenReturn(List.of());

        smokeCommand.catsCommand = catsCommand;
        ReflectionTestUtils.setField(smokeCommand, "filterArguments", filterArguments);
        ReflectionTestUtils.setField(smokeCommand, "reportingArguments", new ReportingArguments());
    }

    @Test
    void shouldRunHappyPathSmokeAndReportReadyVerdictOn2xx() {
        Mockito.doAnswer(_ -> {
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(
                    Instant.now(), snapshot("GET", "/pets", 200, 12, "success")));
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(
                    Instant.now(), snapshot("POST", "/pets", 400, 18, "warning")));
            return null;
        }).when(catsCommand).run();

        smokeCommand.run();

        Mockito.verify(filterArguments).selectOnlyFuzzer("HappyPath");
        Mockito.verify(filterArguments).setSkippedHttpMethods(List.of(HttpMethod.DELETE));
        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        Assertions.assertThat(smokeCommand.getLastReport()).isNotNull();
        Assertions.assertThat(smokeCommand.getLastReport().verdict()).isEqualTo("READY");
        Assertions.assertThat(smokeCommand.getLastReport().ok2xx()).isEqualTo(1);
        Assertions.assertThat(smokeCommand.getLastReport().validation4xx()).isEqualTo(1);
    }

    @Test
    void shouldPreserveOperationScopeAndDryRunWhileSelectingHappyPath() {
        new CommandLine(smokeCommand).parseArgs("--paths=/pets", "--tags=Pets", "--operationIds=getPets",
                "--skipOperationIds=deletePets", "-X", "GET,PUT,DELETE", "--skipHttpMethods=PUT", "--dryRun");
        FilterArguments parsedFilters = smokeCommand.filterArguments;
        Mockito.doAnswer(_ -> {
            assertDryRunFilters(parsedFilters);
            return null;
        }).when(catsCommand).run();

        smokeCommand.run();

        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CatsExitCode.OK);
        Assertions.assertThat(smokeCommand.getLastReport()).isNull();
        Assertions.assertThat(parsedFilters.getSkippedHttpMethods()).containsExactly(HttpMethod.PUT);
    }

    private static void assertDryRunFilters(FilterArguments filters) {
        Assertions.assertThat(filters.isDryRun()).isTrue();
        Assertions.assertThat(filters.getSuppliedFuzzers()).containsExactly("HappyPath");
        Assertions.assertThat(filters.getPaths()).containsExactly("/pets");
        Assertions.assertThat(filters.getTags()).containsExactly("Pets");
        Assertions.assertThat(filters.getOperationIds()).containsExactly("getPets");
        Assertions.assertThat(filters.getSkipOperationIds()).containsExactly("deletePets");
        Assertions.assertThat(filters.getHttpMethods()).containsExactly(HttpMethod.GET);
    }

    @Test
    void shouldCount3xxRedirectsAndShowLocationInProbeDiagnosis() {
        TestResultSnapshot redirectTest = new TestResultSnapshot("Test 1", "trace", "scenario", "2XX", "error",
                "Unexpected behaviour 302", "details", "", "HappyPath", "/orders", "/orders", "/orders", "http://localhost", true,
                new TestResultSnapshot.RequestSnapshot("GET", "http://localhost/orders", "now", "{}", List.of()),
                new TestResultSnapshot.ResponseSnapshot(302, "GET", 10, 0, 0, false, 0, 0,
                        "text/html", "", List.of(new TestResultSnapshot.HeaderSnapshot("Location", "/login"))),
                "cats replay Test1");

        SmokeCommand.SmokeReport report = smokeCommand.buildReport(List.of(redirectTest));

        Assertions.assertThat(report.redirects3xx()).isEqualTo(1);
        Assertions.assertThat(report.operations()).singleElement()
                .extracting(SmokeCommand.OperationProbe::diagnosis)
                .isEqualTo("3XX Redirect -> /login");
    }

    @Test
    void shouldReportRedirectLoopsDetectedAndFindingsExitCodeEvenWithHealthyEndpoint() {
        TestResultSnapshot healthy = snapshot("GET", "/health", 200, 5, "success");
        TestResultSnapshot looped = new TestResultSnapshot("Test 2", "trace", "scenario", "2XX", "error",
                "Redirect loop detected", "details", "", "HappyPath", "/loop", "/loop", "/loop", "http://localhost", true,
                new TestResultSnapshot.RequestSnapshot("GET", "http://localhost/loop", "now", "{}", List.of()),
                new TestResultSnapshot.ResponseSnapshot(302, "GET", 10, 0, 0, false, 0, 0,
                        "text/html", "", List.of(new TestResultSnapshot.HeaderSnapshot("Location", "/loop")),
                        List.of("302 GET http://localhost/loop -> /b"), "Redirect loop detected"),
                "cats replay Test2");
        Mockito.doAnswer(_ -> {
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(Instant.now(), healthy));
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(Instant.now(), looped));
            return null;
        }).when(catsCommand).run();

        smokeCommand.run();

        Assertions.assertThat(smokeCommand.getLastReport().redirectLoops()).isEqualTo(1);
        Assertions.assertThat(smokeCommand.getLastReport().verdict()).isEqualTo("REDIRECT_LOOPS_DETECTED");
        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CatsExitCode.FINDINGS);
        Assertions.assertThat(smokeCommand.getLastReport().operations().get(1).diagnosis())
                .contains("Redirect loop detected", "/loop");
    }

    @Test
    void shouldFailSmokeCheckOn5xxOrTotalAuthFailureAndSupportJsonMode() {
        ReflectionTestUtils.setField(smokeCommand.reportingArguments, "jsonOutput", true);
        smokeCommand.includeDelete = true;
        Mockito.doAnswer(_ -> {
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(
                    Instant.now(), snapshot("DELETE", "/pets/{id}", 500, 35, "error")));
            return null;
        }).when(catsCommand).run();

        smokeCommand.run();

        Mockito.verify(filterArguments, Mockito.never()).setSkippedHttpMethods(Mockito.anyList());
        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CatsExitCode.FINDINGS);
        Assertions.assertThat(smokeCommand.getLastReport().verdict()).isEqualTo("SERVER_CRASHES_DETECTED");
        Assertions.assertThat(smokeCommand.getLastReport().server5xx()).isEqualTo(1);
    }

    @Test
    void shouldDiagnoseAllStatusCodeCategories() {
        Assertions.assertThat(SmokeCommand.diagnoseStatusCode(201)).isEqualTo("2XX OK");
        Assertions.assertThat(SmokeCommand.diagnoseStatusCode(302)).isEqualTo("3XX Redirect");
        Assertions.assertThat(SmokeCommand.diagnoseStatusCode(401)).isEqualTo("Auth Required / Denied");
        Assertions.assertThat(SmokeCommand.diagnoseStatusCode(403)).isEqualTo("Auth Required / Denied");
        Assertions.assertThat(SmokeCommand.diagnoseStatusCode(404)).isEqualTo("Not Found (Route / ID)");
        Assertions.assertThat(SmokeCommand.diagnoseStatusCode(422)).isEqualTo("4XX Validation Rejected");
        Assertions.assertThat(SmokeCommand.diagnoseStatusCode(503)).isEqualTo("5XX Server Crash");
        Assertions.assertThat(SmokeCommand.diagnoseStatusCode(953)).isEqualTo("I/O / Connection Error");
    }

    @Test
    void shouldCoverAllVerdictsProbeUpgradeAndUnresolvedParameters() {
        // 1. NO_OPERATIONS_EXECUTED (only skipped tests)
        SmokeCommand.SmokeReport emptyReport = smokeCommand.buildReport(List.of(
                snapshot("GET", "/pets", 200, 5, "skipped")));
        Assertions.assertThat(emptyReport.verdict()).isEqualTo("NO_OPERATIONS_EXECUTED");

        // 2. UNREACHABLE_SERVER (all I/O errors) returns RUNTIME_ERROR (3)
        Mockito.doAnswer(_ -> {
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(
                    Instant.now(), snapshot("GET", "/pets", 953, 5, "error")));
            return null;
        }).when(catsCommand).run();
        smokeCommand.run();
        Assertions.assertThat(smokeCommand.getLastReport().verdict()).isEqualTo("UNREACHABLE_SERVER");
        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);

        // 3. AUTH_FAILURE_ALL_ENDPOINTS (all 401/403)
        Mockito.doAnswer(_ -> {
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(
                    Instant.now(), snapshot("GET", "/pets", 401, 5, "error")));
            return null;
        }).when(catsCommand).run();
        smokeCommand.run();
        Assertions.assertThat(smokeCommand.getLastReport().verdict()).isEqualTo("AUTH_FAILURE_ALL_ENDPOINTS");
        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CatsExitCode.FINDINGS);

        // 4. NEEDS_SEED_OR_AUTH_CONFIG (all 404, upgrading probe when 2xx arrives later)
        SmokeCommand.SmokeReport notFoundReport = smokeCommand.buildReport(List.of(
                snapshot("GET", "/pets/" + "x".repeat(60), 404, 5, "error")));
        Assertions.assertThat(notFoundReport.verdict()).isEqualTo("NEEDS_SEED_OR_AUTH_CONFIG");

        SmokeCommand.SmokeReport upgradedReport = smokeCommand.buildReport(List.of(
                snapshot("GET", "/pets", 404, 5, "error"),
                snapshot("GET", "/pets", 200, 4, "success")));
        Assertions.assertThat(upgradedReport.ok2xx()).isEqualTo(1);

        // 5. Unresolved parameters from RuntimeResourcePool rendered in non-JSON output
        Mockito.when(catsCommand.runtimeResourcePool.unresolvedOperations()).thenReturn(List.of(
                new RuntimeResourcePool.UnresolvedOperation(
                        new RuntimeResourcePool.OperationOutcome("/pets/{id}", HttpMethod.GET, 1, 0, Map.of(404, 1)),
                        List.of(new RuntimeResourcePool.UnresolvedParameter(
                                RequestTarget.path("id"),
                                RuntimeResourcePool.UnresolvedReason.NO_VALUE_CAPTURED, null)))));
        ReflectionTestUtils.setField(smokeCommand.reportingArguments, "jsonOutput", false);
        smokeCommand.run();
        Assertions.assertThat(smokeCommand.getLastReport().unresolvedParameters())
                .containsExactly("GET /pets/{id} (missing: id)");
    }

    @Test
    void shouldPropagateUsageCancelledAndRuntimeErrorExitCodesFromParentCatsCommand() {
        Mockito.when(catsCommand.getExitCode()).thenReturn(CatsExitCode.USAGE);
        smokeCommand.run();
        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CatsExitCode.USAGE);

        Mockito.doAnswer(_ -> {
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(
                    Instant.now(), snapshot("GET", "/pets", 200, 10, "success")));
            return null;
        }).when(catsCommand).run();

        Mockito.when(catsCommand.getExitCode()).thenReturn(CatsExitCode.CANCELLED);
        smokeCommand.run();
        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CatsExitCode.CANCELLED);
        Assertions.assertThat(smokeCommand.getLastReport().verdict()).isEqualTo("CANCELLED");
        Assertions.assertThat(smokeCommand.getLastReport().ok2xx()).isEqualTo(1);

        Mockito.when(catsCommand.getExitCode()).thenReturn(CatsExitCode.RUNTIME_ERROR);
        smokeCommand.run();
        Assertions.assertThat(smokeCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @Test
    void shouldAcceptResponseStatusFieldOptionForwardToProcessingArgumentsAndRestoreAfterRun() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        processingArguments.setResponseStatusField("previous.field");
        ReflectionTestUtils.setField(smokeCommand, "processingArguments", processingArguments);
        new CommandLine(smokeCommand).parseArgs("--responseStatusField=result.providerCode");

        String[] observedDuringRun = new String[1];
        Mockito.doAnswer(_ -> {
            observedDuringRun[0] = processingArguments.getResponseStatusField();
            catsCommand.executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(
                    Instant.now(), snapshot("GET", "/pets", 200, 10, "success")));
            return null;
        }).when(catsCommand).run();

        smokeCommand.run();

        Assertions.assertThat(observedDuringRun[0]).isEqualTo("result.providerCode");
        Assertions.assertThat(processingArguments.getResponseStatusField()).isEqualTo("previous.field");
    }

    private static TestResultSnapshot snapshot(String method, String path, int code, long timeMs, String result) {
        return new TestResultSnapshot("Test 1", "trace", "scenario", "2XX", result, "reason", "details", "",
                "HappyPath", path, path, path, "http://localhost", true,
                new TestResultSnapshot.RequestSnapshot(method, "http://localhost" + path, "now", "{}", List.of()),
                new TestResultSnapshot.ResponseSnapshot(code, method, timeMs, 2, 2, false, 1, 1,
                        "application/json", "{}", List.of()),
                "cats replay Test1");
    }
}
