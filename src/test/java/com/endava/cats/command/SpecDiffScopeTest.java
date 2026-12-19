package com.endava.cats.command;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.NamingArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.fields.OnlyRequiredFieldsFuzzer;
import com.endava.cats.fuzzer.http.HappyPathFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.diff.SpecDiffModels.BreakingChange;
import com.endava.cats.openapi.diff.SpecDiffModels.ChangeType;
import com.endava.cats.openapi.diff.SpecDiffModels.OperationChange;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffResult;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.ConsoleUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.mockito.ArgumentMatcher;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@QuarkusTest
class SpecDiffScopeTest {

    @Inject
    TestCaseListener realTestCaseListener;

    @Inject
    ExecutionStatisticsListener realExecutionStatisticsListener;

    @Inject
    NamingArguments realNamingArguments;

    @Inject
    CatsCommand realCatsCommand;

    @Inject
    ApiArguments realApiArguments;

    @Inject
    FilterArguments realFilterArguments;

    @Inject
    ReportingArguments realReportingArguments;

    @Inject
    FilesArguments realFilesArguments;

    @Inject
    ProcessingArguments realProcessingArguments;

    @TempDir
    Path tempDir;

    @FieldFuzzer
    static class RecordingNegativeFuzzer implements Fuzzer {
        private final List<String> events;

        RecordingNegativeFuzzer(List<String> events) {
            this.events = events;
        }

        @Override
        public void fuzz(FuzzingData data) {
            events.add("NEGATIVE:" + data.getMethod() + " " + data.getPath());
        }

        @Override
        public String description() {
            return "recording negative fuzzer";
        }
    }

    @SecondPhaseFuzzer(triggers = SecondPhaseFuzzer.Trigger.RUN_COMPLETED)
    static class RecordingSecondPhaseFuzzer implements Fuzzer {
        private final List<String> events;

        RecordingSecondPhaseFuzzer(List<String> events) {
            this.events = events;
        }

        @Override
        public void fuzz(FuzzingData data) {
            events.add("SECOND_PHASE:" + data.getMethod() + " " + data.getPath());
        }

        @Override
        public String description() {
            return "recording second phase fuzzer";
        }
    }

    @Test
    void shouldScopeChangedRefOperationPullUpstreamProducerAsSeedOnlyAndSkipUnrelated() {
        String baseYaml = """
                openapi: 3.0.3
                info: { title: Orders, version: "1.0.0" }
                paths:
                  /orders:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema:
                              type: object
                              properties:
                                customerName: { type: string }
                      responses:
                        '201': { description: Created }
                  /orders/{orderId}:
                    put:
                      parameters:
                        - name: orderId
                          in: path
                          required: true
                          schema: { type: string }
                      requestBody:
                        content:
                          application/json:
                            schema: { $ref: '#/components/schemas/OrderUpdate' }
                      responses:
                        '200': { description: OK }
                  /health:
                    get:
                      responses:
                        '200': { description: OK }
                components:
                  schemas:
                    Address:
                      type: object
                      properties:
                        zip: { type: string, minLength: 5 }
                    OrderUpdate:
                      type: object
                      properties:
                        shippingAddress: { $ref: '#/components/schemas/Address' }
                """;
        String targetYaml = baseYaml.replace("minLength: 5", "minLength: 6");

        OpenAPI baseApi = OpenApiUtils.readOpenApiFromContents(baseYaml);
        OpenAPI targetApi = OpenApiUtils.readOpenApiFromContents(targetYaml);

        SpecDiffScope scope = SpecDiffScope.fromApis("base.yml", baseApi, targetApi);

        Assertions.assertThat(scope.changedPaths()).containsExactly("/orders/{orderId}");
        Assertions.assertThat(scope.seedOnlyProducerPaths()).containsExactly("/orders");
        Assertions.assertThat(scope.isPathInScope("/health")).isFalse();
        Assertions.assertThat(scope.isSeedOnlyOperation(HttpMethod.POST, "/orders")).isTrue();
        Assertions.assertThat(scope.isChangedOperation(HttpMethod.PUT, "/orders/{orderId}")).isTrue();

        List<String> events = new ArrayList<>();
        HappyPathFuzzer happyPath = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happyPath.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happyPath.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            events.add("HAPPY:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(happyPath).fuzz(Mockito.any());

        OnlyRequiredFieldsFuzzer onlyReq = Mockito.mock(OnlyRequiredFieldsFuzzer.class);
        Mockito.when(onlyReq.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(onlyReq.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            events.add("ONLY_REQ:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(onlyReq).fuzz(Mockito.any());

        Fuzzer negativeFuzzer = new RecordingNegativeFuzzer(events);
        Fuzzer secondPhaseFuzzer = new RecordingSecondPhaseFuzzer(events);

        CatsCommand cmd = new CatsCommand();
        FilterArguments filterArguments = Mockito.mock(FilterArguments.class);
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        FuzzingDataFactory fuzzingDataFactory = Mockito.mock(FuzzingDataFactory.class);
        TestCaseListener testCaseListener = Mockito.mock(TestCaseListener.class);
        CatsExecutionEventPublisher eventPublisher = Mockito.mock(CatsExecutionEventPublisher.class);
        ReflectionTestUtils.setField(cmd, "filterArguments", filterArguments);
        ReflectionTestUtils.setField(cmd, "processingArguments", processingArguments);
        ReflectionTestUtils.setField(cmd, "filesArguments", filesArguments);
        ReflectionTestUtils.setField(cmd, "reportingArguments", reportingArguments);
        ReflectionTestUtils.setField(cmd, "stopArguments", stopArguments);
        ReflectionTestUtils.setField(cmd, "fuzzingDataFactory", fuzzingDataFactory);
        ReflectionTestUtils.setField(cmd, "testCaseListener", testCaseListener);
        ReflectionTestUtils.setField(cmd, "executionEventPublisher", eventPublisher);

        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(List.of("/orders", "/orders/{orderId}", "/health"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.isDryRun()).thenReturn(false);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.anySet(), Mockito.anyString()))
                .thenReturn(List.of(happyPath, onlyReq, negativeFuzzer));
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of(secondPhaseFuzzer));
        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(true);
        Mockito.when(processingArguments.isPreseedCollectionGets()).thenReturn(false);
        Mockito.when(processingArguments.matchesXxxSelection(Mockito.any())).thenReturn(true);
        Mockito.when(filesArguments.getPathsOrder()).thenReturn(List.of());

        FuzzingData postOrders = FuzzingData.builder().path("/orders").contractPath("/orders")
                .method(HttpMethod.POST).selectedRequestContentType("application/json").payload("{}").build();
        FuzzingData putOrder = FuzzingData.builder().path("/orders/{orderId}").contractPath("/orders/{orderId}")
                .method(HttpMethod.PUT).selectedRequestContentType("application/json").payload("{}").build();
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/orders"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postOrders));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/orders/{orderId}"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(putOrder));

        FuzzerWaveExecutor executor = new FuzzerWaveExecutor(cmd, PrettyLoggerFactory.getLogger(SpecDiffScopeTest.class));
        executor.startFuzzing(targetApi, scope);

        Assertions.assertThat(events)
                .contains("HAPPY:POST /orders", "ONLY_REQ:POST /orders",
                        "HAPPY:PUT /orders/{orderId}", "ONLY_REQ:PUT /orders/{orderId}",
                        "NEGATIVE:PUT /orders/{orderId}", "SECOND_PHASE:PUT /orders/{orderId}")
                .doesNotContain("NEGATIVE:POST /orders", "SECOND_PHASE:POST /orders")
                .noneMatch(e -> e.contains("/health"));

        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).setDiagnosticOnlyMode(true);
        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).setDiagnosticOnlyMode(false);
    }

    @Test
    void shouldReportSpecDiffAndFailOnBreakingChangesInAnalyzeCommand() throws Exception {
        Path baseFile = tempDir.resolve("base.yml");
        Path targetFile = tempDir.resolve("target.yml");
        Files.writeString(baseFile, """
                openapi: 3.0.3
                info: { title: Shop, version: "1.0.0" }
                paths:
                  /orders:
                    post:
                      responses: { '201': { description: Created } }
                  /orders/{id}:
                    get:
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema: { type: string }
                      responses: { '200': { description: OK } }
                  /legacy:
                    get:
                      responses: { '200': { description: OK } }
                """);
        Files.writeString(targetFile, """
                openapi: 3.0.3
                info: { title: Shop, version: "2.0.0" }
                paths:
                  /orders:
                    post:
                      responses: { '201': { description: Created } }
                  /orders/{id}:
                    get:
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema: { type: string }
                        - name: tenant
                          in: query
                          required: true
                          schema: { type: string }
                      responses: { '200': { description: OK } }
                """);

        AnalyzeCommand analyze = new AnalyzeCommand();
        analyze.contract = targetFile.toString();
        analyze.changedSince = baseFile.toString();
        analyze.failOnBreakingChanges = true;
        analyze.json = true;
        analyze.run();

        Assertions.assertThat(analyze.getExitCode()).isEqualTo(CatsExitCode.FINDINGS);
        Assertions.assertThat(analyze.getLastReport()).isNotNull();
        Assertions.assertThat(analyze.getLastReport().specDiff()).isNotNull();
        Assertions.assertThat(analyze.getLastReport().specDiff().modified()).containsExactly("GET /orders/{id}");
        Assertions.assertThat(analyze.getLastReport().specDiff().removed()).containsExactly("GET /legacy");
        Assertions.assertThat(analyze.getLastReport().specDiff().seedOnlyProducers()).containsExactly("/orders");
        Assertions.assertThat(analyze.getLastReport().specDiff().breakingChanges()).hasSize(2);
    }

    @Test
    void shouldDowngradeSeedOnlyProducerFailuresToDiagnosticInfoWithoutFailingGate() throws Exception {
        boolean previousStrict = realNamingArguments.isStrict();
        String previousOutputFolder = realReportingArguments.getOutputReportFolder();
        ReflectionTestUtils.setField(realNamingArguments, "strict", true);
        ReflectionTestUtils.setField(realReportingArguments, "outputReportFolder", tempDir.resolve("diag-report").toString());
        try {
            realTestCaseListener.startSession();
            realTestCaseListener.initReportingPath();
            realTestCaseListener.beforeFuzz(HappyPathFuzzer.class, "/orders", "POST");
            FuzzingData data = FuzzingData.builder().path("/orders").contractPath("/orders")
                    .method(HttpMethod.POST).selectedRequestContentType("application/json").payload("{}").build();
            realTestCaseListener.setDiagnosticOnlyMode(true);
            realTestCaseListener.createAndExecuteTest(PrettyLoggerFactory.getLogger(SpecDiffScopeTest.class),
                    Mockito.mock(HappyPathFuzzer.class), () -> {
                        realTestCaseListener.addResponse(CatsResponse.builder().responseCode(400).body("{\"error\":\"bad\"}").build());
                        realTestCaseListener.reportResultError(PrettyLoggerFactory.getLogger(SpecDiffScopeTest.class), data,
                                "Unexpected response code: 400", "Seed producer failed");
                    }, data);
            realTestCaseListener.createAndExecuteTest(PrettyLoggerFactory.getLogger(SpecDiffScopeTest.class),
                    Mockito.mock(HappyPathFuzzer.class), () -> {
                        realTestCaseListener.addResponse(CatsResponse.builder().responseCode(422).body("{\"error\":\"warn\"}").build());
                        realTestCaseListener.reportResultWarn(PrettyLoggerFactory.getLogger(SpecDiffScopeTest.class), data,
                                "Undocumented response code", "Seed producer warning");
                    }, data);
            realTestCaseListener.afterFuzz("/orders");
            realTestCaseListener.endSession();

            Assertions.assertThat(realExecutionStatisticsListener.getErrors()).isZero();
            Assertions.assertThat(realExecutionStatisticsListener.getWarns()).isZero();
            Assertions.assertThat(realTestCaseListener.getLastProblems()).isEmpty();
        } finally {
            realTestCaseListener.setDiagnosticOnlyMode(false);
            ReflectionTestUtils.setField(realNamingArguments, "strict", previousStrict);
            ReflectionTestUtils.setField(realReportingArguments, "outputReportFolder", previousOutputFolder);
        }
    }

    @Test
    void shouldExitZeroCleanlyWithValidSpecDiffSummaryWhenChangedSinceMatchesIdenticalSpec() throws Exception {
        Path specFile = tempDir.resolve("same.yml");
        Files.writeString(specFile, """
                openapi: 3.0.3
                info: { title: Same, version: "1.0.0" }
                paths:
                  /ping:
                    get:
                      responses:
                        '200': { description: OK }
                """);

        String prevContract = realApiArguments.getContract();
        String prevServer = realApiArguments.getServer();
        var prevOverlays = realApiArguments.getOverlays();
        boolean prevStrictOverlay = realApiArguments.isStrictOverlay();
        String prevChangedSince = realFilterArguments.getChangedSince();
        boolean prevFailBreaking = realFilterArguments.isFailOnBreakingChanges();
        boolean prevJson = realReportingArguments.isJsonOutput();
        var prevFlowFile = realFilesArguments.getFunctionalFlowFile();
        boolean prevInferPaths = realProcessingArguments.isInferUndocumentedPaths();
        try {
            realApiArguments.setContract(specFile.toString());
            realApiArguments.setServer("http://localhost:8080");
            realApiArguments.setOverlays(List.of());
            realApiArguments.setStrictOverlay(false);
            realFilesArguments.setFunctionalFlowFile(null);
            realFilterArguments.setChangedSince(specFile.toString());
            realFilterArguments.setFailOnBreakingChanges(false);
            ReflectionTestUtils.setField(realProcessingArguments, "inferUndocumentedPaths", false);
            ReflectionTestUtils.setField(realReportingArguments, "jsonOutput", true);

            long t0 = System.currentTimeMillis();
            realCatsCommand.run();
            long elapsedMs = System.currentTimeMillis() - t0;

            Assertions.assertThat(realCatsCommand.getExitCode()).isZero();
            Assertions.assertThat(realCatsCommand.isSkippedDueToNoSpecChanges()).isTrue();
            Assertions.assertThat(realCatsCommand.getLastSpecDiffSummary()).isNotNull();
            Assertions.assertThat(realCatsCommand.getLastSpecDiffSummary().changedOperations()).isZero();
            Assertions.assertThat(elapsedMs).isLessThan(2000L);

            // Fail closed with exit code 2 when --changedSince is combined with --inferUndocumentedPaths
            ReflectionTestUtils.setField(realProcessingArguments, "inferUndocumentedPaths", true);
            realCatsCommand.run();
            Assertions.assertThat(realCatsCommand.getExitCode()).isEqualTo(CatsExitCode.USAGE);

            // Missing --changedSince base returns exit code 2 (not 3) from root CatsCommand
            ReflectionTestUtils.setField(realProcessingArguments, "inferUndocumentedPaths", false);
            realFilterArguments.setChangedSince(tempDir.resolve("does-not-exist.yml").toString());
            realCatsCommand.run();
            Assertions.assertThat(realCatsCommand.getExitCode()).isEqualTo(CatsExitCode.USAGE);
        } finally {
            realApiArguments.setContract(prevContract);
            realApiArguments.setServer(prevServer);
            realApiArguments.setOverlays(prevOverlays);
            realApiArguments.setStrictOverlay(prevStrictOverlay);
            realFilesArguments.setFunctionalFlowFile(prevFlowFile);
            realFilterArguments.setChangedSince(prevChangedSince);
            realFilterArguments.setFailOnBreakingChanges(prevFailBreaking);
            ReflectionTestUtils.setField(realProcessingArguments, "inferUndocumentedPaths", prevInferPaths);
            ReflectionTestUtils.setField(realReportingArguments, "jsonOutput", prevJson);
        }
    }

    @Test
    void shouldRetainUnchangedPostProducerWhenSiblingGetOnSamePathChangedAndExcludeSeedOnlyFromSmoke() {
        String baseYaml = """
                openapi: 3.0.3
                info: { title: Orders, version: "1.0.0" }
                paths:
                  /orders:
                    post:
                      responses: { '201': { description: Created } }
                    get:
                      responses: { '200': { description: OK } }
                  /orders/{orderId}:
                    put:
                      parameters:
                        - name: orderId
                          in: path
                          required: true
                          schema: { type: string }
                      responses: { '200': { description: OK } }
                """;
        String targetYaml = baseYaml
                .replace("get:\n      responses: { '200': { description: OK } }",
                        "get:\n      parameters: [{ name: status, in: query, schema: { type: string } }]\n      responses: { '200': { description: OK } }")
                .replace("put:\n      parameters:",
                        "put:\n      responses: { '204': { description: Updated } }\n      parameters:")
                .replace("\n      responses: { '200': { description: OK } }\n", "\n");
        OpenAPI baseApi = OpenApiUtils.readOpenApiFromContents(baseYaml);
        OpenAPI targetApi = OpenApiUtils.readOpenApiFromContents(targetYaml);

        SpecDiffScope scope = SpecDiffScope.fromApis("base.yml", baseApi, targetApi);
        Assertions.assertThat(scope.isChangedOperation(HttpMethod.GET, "/orders")).isTrue();
        Assertions.assertThat(scope.isChangedOperation(HttpMethod.PUT, "/orders/{orderId}")).isTrue();
        Assertions.assertThat(scope.isSeedOnlyOperation(HttpMethod.POST, "/orders")).isTrue();
        Assertions.assertThat(scope.summary().seedOnlyProducers()).containsExactly("/orders");

        SmokeCommand smoke = new SmokeCommand();
        var seedFailure = new com.endava.cats.tui.model.TestResultSnapshot(
                "Test 1", "t1", "seed", "2XX", "success", "Server error", "500", "SEED_ONLY",
                "HappyPath", "/orders", "/orders", "http://localhost/orders", "http://localhost", true,
                new com.endava.cats.tui.model.TestResultSnapshot.RequestSnapshot("POST", "http://localhost/orders", "0", "{}", List.of()),
                new com.endava.cats.tui.model.TestResultSnapshot.ResponseSnapshot(500, "POST", 10, 0, 0, false, 0, 0, "application/json", "{}", List.of()),
                "cats replay Test 1");
        var changedOk = new com.endava.cats.tui.model.TestResultSnapshot(
                "Test 2", "t2", "changed", "2XX", "success", "All Good!", "200", null,
                "HappyPath", "/orders/{orderId}", "/orders/{orderId}", "http://localhost/orders/1", "http://localhost", true,
                new com.endava.cats.tui.model.TestResultSnapshot.RequestSnapshot("PUT", "http://localhost/orders/1", "0", "{}", List.of()),
                new com.endava.cats.tui.model.TestResultSnapshot.ResponseSnapshot(200, "PUT", 10, 0, 0, false, 0, 0, "application/json", "{}", List.of()),
                "cats replay Test 2");

        SmokeCommand.SmokeReport report = smoke.buildReport(List.of(seedFailure, changedOk));
        Assertions.assertThat(report.totalOperations()).isEqualTo(1);
        Assertions.assertThat(report.server5xx()).isZero();
        Assertions.assertThat(report.verdict()).isEqualTo("READY");
    }

    @Test
    void shouldLogAddedModifiedRemovedAndSeedOnlyOperations() {
        var added = new OperationChange("GET", "/new", ChangeType.ADDED, List.of());
        var modified = new OperationChange("PUT", "/orders/{id}", ChangeType.MODIFIED, List.of("requestBody"));
        var removed = new OperationChange("GET", "/old", ChangeType.REMOVED, List.of());
        var breaking = new BreakingChange("GET", "/old", "REMOVED_OPERATION", "Operation removed");
        var diff = new SpecDiffResult("base.yml", List.of(added, modified, removed), List.of(breaking));
        var seeds = List.of("/orders");
        var scope = new SpecDiffScope(diff, diff.changedOperationKeys(), diff.changedPaths(), Set.copyOf(seeds),
                diff.toSummary(seeds));
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);

        scope.logSummary(logger);

        Mockito.verify(logger).info(Mockito.eq("  {}  {}"), Mockito.contains("Added"), Mockito.argThat(plainEquals("GET /new")));
        Mockito.verify(logger).info(Mockito.eq("  {}  {}"), Mockito.contains("Modified"), Mockito.argThat(plainEquals("PUT /orders/{id}")));
        Mockito.verify(logger).warning(Mockito.eq("  {}  {}"), Mockito.contains("Removed"), Mockito.argThat(plainEquals("GET /old")));
        Mockito.verify(logger).info(Mockito.eq("  {}  {}"), Mockito.contains("Seed-only"), Mockito.argThat(plainEquals("/orders")));
        Mockito.verify(logger).warning("Detected {} potential breaking contract {}:", 1, "change");
        Mockito.verify(logger).warning(Mockito.eq("  {} {}  {}"), Mockito.contains("REMOVED_OPERATION"),
                Mockito.argThat(plainEquals("GET /old")), Mockito.eq("Operation removed"));
        Assertions.assertThat(scope.isPathInScope("/orders")).isTrue();
        Assertions.assertThat(scope.isPathInScope("/old")).isFalse();
        Assertions.assertThat(scope.shouldIncludeOperation(HttpMethod.PUT, "/orders/{id}")).isTrue();
        Assertions.assertThat(scope.shouldIncludeOperation(HttpMethod.GET, "/orders")).isTrue();
        Assertions.assertThat(scope.shouldIncludeOperation(HttpMethod.PATCH, "/orders")).isFalse();
        Assertions.assertThat(scope.shouldIncludeOperation(null, "/orders")).isFalse();
        Assertions.assertThat(scope.isSeedOnlyOperation(HttpMethod.PUT, "/orders/{id}")).isFalse();
    }

    @Test
    void shouldOmitEmptyChangeGroupsAndUsePluralForMultipleBreakingChanges() {
        var breaks = List.of(new BreakingChange("GET", "/a", "REMOVED_OPERATION", "First"),
                new BreakingChange("GET", "/b", "REMOVED_OPERATION", "Second"));
        var diff = new SpecDiffResult("base.yml", List.of(), breaks);
        var scope = new SpecDiffScope(diff, Set.of(), Set.of(), Set.of(), diff.toSummary(List.of()));
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);

        scope.logSummary(logger);

        Mockito.verify(logger, Mockito.never()).info(Mockito.anyString(), Mockito.any(), Mockito.any());
        Mockito.verify(logger, Mockito.never()).warning(Mockito.eq("  {}  {}"), Mockito.any(), Mockito.any());
        Mockito.verify(logger).warning("Detected {} potential breaking contract {}:", 2, "changes");
    }

    @Test
    void shouldSeedAnUnchangedGetCollectionForAChangedChildOperation() {
        String base = """
                openapi: 3.0.3
                info: { title: Inventory, version: "1.0" }
                paths:
                  /items:
                    get:
                      responses: { '200': { description: OK } }
                  /items/{itemId}:
                    put:
                      parameters:
                        - { in: path, name: itemId, required: true, schema: { type: string } }
                      responses: { '200': { description: Updated } }
                """;
        String target = base.replace("'200': { description: Updated }", "'202': { description: Queued }");

        var scope = SpecDiffScope.fromApis("base", OpenApiUtils.readOpenApiFromContents(base),
                OpenApiUtils.readOpenApiFromContents(target));

        Assertions.assertThat(scope.changedPaths()).containsExactly("/items/{itemId}");
        Assertions.assertThat(scope.seedOnlyProducerPaths()).containsExactly("/items");
        Assertions.assertThat(scope.isSeedOnlyOperation(HttpMethod.GET, "/items")).isTrue();
    }

    private static ArgumentMatcher<Object> plainEquals(String expected) {
        return actual -> expected.equals(ConsoleUtils.stripAnsi(String.valueOf(actual)));
    }
}
