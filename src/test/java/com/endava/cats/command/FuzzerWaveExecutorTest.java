package com.endava.cats.command;

import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.exception.CatsExecutionLimitReachedException;
import com.endava.cats.execution.ExecutionStopController;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.fields.OnlyRequiredFieldsFuzzer;
import com.endava.cats.fuzzer.http.HappyPathFuzzer;
import com.endava.cats.fuzzer.special.ContinuousFuzzingScheduler;
import com.endava.cats.fuzzer.special.RandomFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceData;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

@QuarkusTest
class FuzzerWaveExecutorTest {

    @SecondPhaseFuzzer(triggers = SecondPhaseFuzzer.Trigger.RUN_COMPLETED)
    static class RecordingRunCompletedFuzzer implements Fuzzer {
        private final List<String> events;

        RecordingRunCompletedFuzzer(List<String> events) {
            this.events = events;
        }

        @Override
        public void fuzz(FuzzingData data) {
            events.add("RUN_COMPLETED:" + data.getMethod() + " " + data.getPath());
        }

        @Override
        public String description() {
            return "test run completed fuzzer";
        }
    }

    @Test
    void shouldDispatchRunCompletedOnceAfterAllPathsAndBeforeDeferredDeletes() {
        List<String> events = new ArrayList<>();
        HappyPathFuzzer happyPath = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happyPath.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happyPath.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            events.add("HAPPY:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(happyPath).fuzz(Mockito.any());

        Fuzzer runCompletedFuzzer = new RecordingRunCompletedFuzzer(events);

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

        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(List.of("/orders", "/orders/{id}"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.isDryRun()).thenReturn(false);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.anySet(), Mockito.anyString()))
                .thenReturn(List.of(happyPath));
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of(runCompletedFuzzer));
        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(true);
        Mockito.when(processingArguments.isPreseedCollectionGets()).thenReturn(false);
        Mockito.when(processingArguments.matchesXxxSelection(Mockito.any())).thenReturn(true);
        Mockito.when(filesArguments.getPathsOrder()).thenReturn(List.of("/orders", "/orders/{id}"));

        FuzzingData postOrders = FuzzingData.builder().path("/orders").contractPath("/orders").method(HttpMethod.POST).payload("{}").build();
        FuzzingData getOrder = FuzzingData.builder().path("/orders/{id}").contractPath("/orders/{id}").method(HttpMethod.GET).payload("").build();
        FuzzingData deleteOrder = FuzzingData.builder().path("/orders/{id}").contractPath("/orders/{id}").method(HttpMethod.DELETE).payload("").build();

        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/orders", new PathItem().post(new Operation()))
                .addPathItem("/orders/{id}", new PathItem().get(new Operation()).delete(new Operation())));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/orders"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postOrders));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/orders/{id}"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(getOrder, deleteOrder));

        FuzzerWaveExecutor executor = new FuzzerWaveExecutor(cmd, PrettyLoggerFactory.getLogger(FuzzerWaveExecutorTest.class));
        executor.startFuzzing(openAPI);

        int lastSeedIdx = Math.max(events.indexOf("HAPPY:POST /orders"), events.indexOf("HAPPY:GET /orders/{id}"));
        int firstRunCompletedIdx = events.indexOf("RUN_COMPLETED:POST /orders");
        int deleteIdx = events.indexOf("HAPPY:DELETE /orders/{id}");

        Assertions.assertThat(lastSeedIdx).isGreaterThanOrEqualTo(0);
        Assertions.assertThat(firstRunCompletedIdx).isGreaterThan(lastSeedIdx);
        Assertions.assertThat(deleteIdx).isGreaterThan(firstRunCompletedIdx);
        Assertions.assertThat(events.stream().filter(e -> e.startsWith("RUN_COMPLETED:")).toList())
                .containsExactly("RUN_COMPLETED:POST /orders", "RUN_COMPLETED:GET /orders/{id}", "RUN_COMPLETED:DELETE /orders/{id}");
    }

    @Test
    void shouldRunDeferredDisruptiveOperationsBeforeContinuousRandomFillsTimeBudget() {
        List<String> events = new ArrayList<>();
        HappyPathFuzzer happyPath = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happyPath.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happyPath.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData data = inv.getArgument(0);
            events.add("HAPPY:" + data.getMethod() + " " + data.getPath());
            return null;
        }).when(happyPath).fuzz(Mockito.any());

        Fuzzer crashFuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(crashFuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(crashFuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData data = inv.getArgument(0);
            events.add("CRASH:" + data.getMethod() + " " + data.getPath());
            return null;
        }).when(crashFuzzer).fuzz(Mockito.any());

        RandomFuzzer randomFuzzer = Mockito.mock(RandomFuzzer.class);
        Mockito.doAnswer(inv -> {
            events.add("RANDOM");
            throw new CatsExecutionLimitReachedException("time budget reached");
        }).when(randomFuzzer).fuzzContinuous(Mockito.any());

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
        ReflectionTestUtils.setField(cmd, "randomFuzzer", randomFuzzer);

        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(List.of("/sessions", "/sessions/{id}"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.isDryRun()).thenReturn(false);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.anySet(), Mockito.anyString()))
                .thenReturn(List.of(happyPath, crashFuzzer));
        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(true);
        Mockito.when(processingArguments.isPreseedCollectionGets()).thenReturn(false);
        Mockito.when(processingArguments.matchesXxxSelection(Mockito.any())).thenReturn(true);
        Mockito.when(filesArguments.getPathsOrder()).thenReturn(List.of());
        Mockito.when(stopArguments.getStopAfterTimeInSec()).thenReturn(60L);
        Mockito.when(stopArguments.isFillTimeBudget()).thenReturn(true);

        FuzzingData postSession = FuzzingData.builder().path("/sessions").contractPath("/sessions")
                .method(HttpMethod.POST).payload("{\"name\":\"s1\"}").build();
        FuzzingData deleteSession = FuzzingData.builder().path("/sessions/{id}").contractPath("/sessions/{id}")
                .method(HttpMethod.DELETE).payload("{\"id\":\"1\"}").build();

        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/sessions", new PathItem().post(new Operation()))
                .addPathItem("/sessions/{id}", new PathItem().delete(new Operation())));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/sessions"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postSession));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/sessions/{id}"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(deleteSession));

        FuzzerWaveExecutor executor = new FuzzerWaveExecutor(cmd, PrettyLoggerFactory.getLogger(FuzzerWaveExecutorTest.class));
        Assertions.assertThatThrownBy(() -> executor.startFuzzing(openAPI))
                .isInstanceOf(CatsExecutionLimitReachedException.class);

        Assertions.assertThat(events).containsExactly(
                "HAPPY:POST /sessions",
                "CRASH:POST /sessions",
                "HAPPY:DELETE /sessions/{id}",
                "CRASH:DELETE /sessions/{id}",
                "RANDOM");
    }

    @Test
    void shouldDeferOnlyRequiredFieldsForSucceededSeedsWhileKeepingImmediateFallbackForFailedProducers() {
        List<String> events = new ArrayList<>();
        ProcessingArguments realProcessing = new ProcessingArguments();
        FilesArguments realFiles = new FilesArguments();
        RuntimeResourcePool realPool = new RuntimeResourcePool(realProcessing, realFiles);

        HappyPathFuzzer happyPath = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happyPath.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happyPath.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            events.add("HAPPY:" + d.getMethod() + " " + d.getPath());
            if ("/user/createWithList".equals(d.getPath()) || "/user".equals(d.getPath())) {
                ServiceData sd = ServiceData.builder()
                        .relativePath(d.getPath()).contractPath(d.getContractPath())
                        .httpMethod(d.getMethod()).payload(d.getPayload()).contentType("application/json").build();
                realPool.observe(sd, CatsRequest.builder().httpMethod(d.getMethod().name())
                        .url("http://localhost" + d.getPath()).payload(d.getPayload()).build(),
                        CatsResponse.from(200, "{\"username\":\"theUser\"}", "", 0));
            }
            return null;
        }).when(happyPath).fuzz(Mockito.any());

        OnlyRequiredFieldsFuzzer onlyRequired = Mockito.mock(OnlyRequiredFieldsFuzzer.class);
        Mockito.when(onlyRequired.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(onlyRequired.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            events.add("REQUIRED:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(onlyRequired).fuzz(Mockito.any());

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
        ReflectionTestUtils.setField(cmd, "runtimeResourcePool", realPool);

        List<String> pathOrder = List.of("/user/createWithList", "/orders", "/user");
        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(pathOrder);
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.isDryRun()).thenReturn(false);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.anySet(), Mockito.anyString()))
                .thenReturn(List.of(happyPath, onlyRequired));
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of());
        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(true);
        Mockito.when(processingArguments.isPreseedCollectionGets()).thenReturn(false);
        Mockito.when(processingArguments.matchesXxxSelection(Mockito.any())).thenReturn(true);
        Mockito.when(filesArguments.getPathsOrder()).thenReturn(pathOrder);

        FuzzingData createList = FuzzingData.builder().path("/user/createWithList").contractPath("/user/createWithList")
                .method(HttpMethod.POST).payload("[{\"username\":\"u\"}]").build();
        FuzzingData postOrder = FuzzingData.builder().path("/orders").contractPath("/orders")
                .method(HttpMethod.POST).payload("{\"item\":\"x\"}").build();
        FuzzingData postUser = FuzzingData.builder().path("/user").contractPath("/user")
                .method(HttpMethod.POST).payload("{\"username\":\"u\"}").build();

        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/user/createWithList", new PathItem().post(new Operation()))
                .addPathItem("/orders", new PathItem().post(new Operation()))
                .addPathItem("/user", new PathItem().post(new Operation())));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/user/createWithList"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(createList));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/orders"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postOrder));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/user"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postUser));

        FuzzerWaveExecutor executor = new FuzzerWaveExecutor(cmd, PrettyLoggerFactory.getLogger(FuzzerWaveExecutorTest.class));
        executor.startFuzzing(openAPI);

        Assertions.assertThat(events).containsExactly(
                "HAPPY:POST /user/createWithList",
                "HAPPY:POST /orders",
                "REQUIRED:POST /orders",
                "HAPPY:POST /user",
                "REQUIRED:POST /user/createWithList",
                "REQUIRED:POST /user");
    }

    @Test
    void shouldNumberOnlyActiveWavesWhenSubsetOfFuzzersIsSelected() {
        Fuzzer crashFuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(crashFuzzer.toString()).thenReturn("RandomResources");
        Mockito.when(crashFuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(crashFuzzer.isApplicableTo(Mockito.any())).thenReturn(true);

        Fuzzer fullFuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(fullFuzzer.toString()).thenReturn("LargeNumberOfRandomAlphanumericHeaders");
        Mockito.when(fullFuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(fullFuzzer.isApplicableTo(Mockito.any())).thenReturn(true);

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

        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(true);
        Mockito.when(processingArguments.matchesXxxSelection(Mockito.any())).thenReturn(true);
        Mockito.when(filesArguments.getPathsOrder()).thenReturn(List.of());
        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(List.of("/payments"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.getSuppliedFuzzers()).thenReturn(List.of("Random"));
        Mockito.when(filterArguments.getProfileLoader()).thenReturn(new ProfileLoader());
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of());
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.eq("/payments")))
                .thenReturn(List.of(crashFuzzer, fullFuzzer));

        OpenAPI openAPI = new OpenAPI().paths(new Paths().addPathItem("/payments", new PathItem().post(new Operation())));
        FuzzingData postPayments = FuzzingData.builder()
                .path("/payments").contractPath("/payments").method(HttpMethod.POST).payload("{\"amount\":10}").build();
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/payments"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postPayments));

        List<CatsExecutionEvent> published = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            published.add(inv.getArgument(0));
            return null;
        }).when(eventPublisher).publish(Mockito.any());

        FuzzerWaveExecutor executor = new FuzzerWaveExecutor(cmd, PrettyLoggerFactory.getLogger(FuzzerWaveExecutorTest.class));
        executor.startFuzzing(openAPI);

        List<CatsExecutionEvent.WaveStarted> waves = published.stream()
                .filter(CatsExecutionEvent.WaveStarted.class::isInstance)
                .map(CatsExecutionEvent.WaveStarted.class::cast)
                .toList();
        Assertions.assertThat(waves)
                .extracting(CatsExecutionEvent.WaveStarted::waveIndex, CatsExecutionEvent.WaveStarted::totalWaves,
                        CatsExecutionEvent.WaveStarted::waveName)
                .containsExactly(
                        Assertions.tuple(1, 2, "Crash"),
                        Assertions.tuple(2, 2, "Full"));
        Assertions.assertThat(published).anyMatch(CatsExecutionEvent.PathStarted.class::isInstance)
                .anyMatch(CatsExecutionEvent.PathCompleted.class::isInstance);
    }

    @Test
    void shouldCountOnlyPathsWithSelectedOperationsForTheCircuitBreaker() {
        try (CatsCommand command = new CatsCommand()) {
            StopArguments limits = new StopArguments();
            ReflectionTestUtils.setField(limits, "stopAfterConsecutiveUnavailable", 1L);
            ExecutionStopController controller = new ExecutionStopController(limits, new ExecutionStatisticsListener());
            configureAvailabilityTestCommand(command, limits, controller);
            FuzzerWaveExecutor executor = new FuzzerWaveExecutor(command, PrettyLoggerFactory.getLogger(FuzzerWaveExecutorTest.class));
            SpecDiffScope diff = Mockito.mock(SpecDiffScope.class);
            Mockito.when(diff.shouldIncludeOperation(Mockito.any(), Mockito.anyString())).thenAnswer(call -> !"/unchanged".equals(call.getArgument(1)));
            ReflectionTestUtils.setField(executor, "specDiffScope", diff);
            controller.startSession();
            Paths paths = new Paths().addPathItem("/items", new PathItem().get(new Operation().operationId("selected")))
                    .addPathItem("/unchanged", new PathItem().get(new Operation().operationId("selected")))
                    .addPathItem("/other-method", new PathItem().post(new Operation().operationId("selected")))
                    .addPathItem("/other-id", new PathItem().get(new Operation().operationId("other")));
            ReflectionTestUtils.invokeMethod(executor, "configureAvailabilityScope", new ArrayList<>(paths.entrySet()), List.copyOf(paths.keySet()));
            controller.recordResponse("/items", 503);
            Assertions.assertThatThrownBy(controller::checkAfterTest).hasMessageContaining("across 1 path");
        }
    }

    private static void configureAvailabilityTestCommand(CatsCommand command, StopArguments limits, ExecutionStopController controller) {
        FilterArguments filters = Mockito.mock(FilterArguments.class);
        Mockito.when(filters.isHttpMethodSupplied(HttpMethod.GET)).thenReturn(true);
        Mockito.when(filters.getOperationIds()).thenReturn(List.of("selected"));
        ReflectionTestUtils.setField(command, "stopArguments", limits);
        ReflectionTestUtils.setField(command, "executionStopController", controller);
        ReflectionTestUtils.setField(command, "fuzzingDataFactory", new FuzzingDataFactory(null, null, null, null, filters));
    }

    @Test
    void shouldSkipPostLimitCleanupWhenStoppedByServerUnavailableCircuitBreaker() {
        List<String> events = new ArrayList<>();
        HappyPathFuzzer happyPath = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happyPath.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happyPath.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData data = inv.getArgument(0);
            events.add("HAPPY:" + data.getMethod() + " " + data.getPath());
            if ("/items".equals(data.getPath())) {
                throw new CatsExecutionLimitReachedException("target unavailable", true);
            }
            return null;
        }).when(happyPath).fuzz(Mockito.any());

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

        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(List.of("/items", "/sys/seal"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.isDryRun()).thenReturn(false);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.anySet(), Mockito.anyString()))
                .thenReturn(List.of(happyPath));
        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(true);
        Mockito.when(processingArguments.isPreseedCollectionGets()).thenReturn(false);
        Mockito.when(processingArguments.matchesXxxSelection(Mockito.any())).thenReturn(true);
        Mockito.when(filesArguments.getPathsOrder()).thenReturn(List.of());

        FuzzingData postItems = FuzzingData.builder().path("/items").contractPath("/items")
                .method(HttpMethod.POST).payload("{}").build();
        FuzzingData postSeal = FuzzingData.builder().path("/sys/seal").contractPath("/sys/seal")
                .method(HttpMethod.POST).payload("{}").build();

        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/items", new PathItem().post(new Operation()))
                .addPathItem("/sys/seal", new PathItem().post(new Operation())));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/items"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postItems));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/sys/seal"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postSeal));

        FuzzerWaveExecutor executor = new FuzzerWaveExecutor(cmd, PrettyLoggerFactory.getLogger(FuzzerWaveExecutorTest.class));
        Assertions.assertThatThrownBy(() -> executor.startFuzzing(openAPI))
                .isInstanceOf(CatsExecutionLimitReachedException.class)
                .matches(e -> ((CatsExecutionLimitReachedException) e).isServerUnavailable());

        Assertions.assertThat(events).containsExactly("HAPPY:POST /items");
    }

    @Test
    void shouldIncludeEmptyPayloadOperationsAndPrioritizeUnsaturatedOpsInContinuousRandom() {
        List<String> continuousTargets = new ArrayList<>();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        stats.startSession();
        stats.recordOperationResponse("POST /saturated", 200, false);
        stats.recordOperationResponse("POST /saturated", 500, false);
        stats.recordOperationResponse("GET /clusters", 200, false);

        HappyPathFuzzer happyPath = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happyPath.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happyPath.isApplicableTo(Mockito.any())).thenReturn(true);

        RandomFuzzer randomFuzzer = Mockito.mock(RandomFuzzer.class);
        Mockito.doAnswer(inv -> {
            FuzzingData target = inv.getArgument(0);
            continuousTargets.add(target.getMethod() + " " + target.getPath());
            if (continuousTargets.size() >= 2) {
                throw new CatsExecutionLimitReachedException("time budget reached");
            }
            return null;
        }).when(randomFuzzer).fuzzContinuous(Mockito.any());

        CatsCommand cmd = new CatsCommand();
        FilterArguments filterArguments = Mockito.mock(FilterArguments.class);
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        FuzzingDataFactory fuzzingDataFactory = Mockito.mock(FuzzingDataFactory.class);
        TestCaseListener testCaseListener = Mockito.mock(TestCaseListener.class);
        CatsExecutionEventPublisher eventPublisher = Mockito.mock(CatsExecutionEventPublisher.class);
        ContinuousFuzzingScheduler scheduler = new ContinuousFuzzingScheduler(stats);

        ReflectionTestUtils.setField(cmd, "filterArguments", filterArguments);
        ReflectionTestUtils.setField(cmd, "processingArguments", processingArguments);
        ReflectionTestUtils.setField(cmd, "filesArguments", filesArguments);
        ReflectionTestUtils.setField(cmd, "reportingArguments", reportingArguments);
        ReflectionTestUtils.setField(cmd, "stopArguments", stopArguments);
        ReflectionTestUtils.setField(cmd, "fuzzingDataFactory", fuzzingDataFactory);
        ReflectionTestUtils.setField(cmd, "testCaseListener", testCaseListener);
        ReflectionTestUtils.setField(cmd, "executionEventPublisher", eventPublisher);
        ReflectionTestUtils.setField(cmd, "randomFuzzer", randomFuzzer);
        ReflectionTestUtils.setField(cmd, "executionStatisticsListener", stats);
        ReflectionTestUtils.setField(cmd, "continuousFuzzingScheduler", scheduler);

        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(List.of("/saturated", "/clusters"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.isDryRun()).thenReturn(false);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.anySet(), Mockito.anyString()))
                .thenReturn(List.of(happyPath));
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of());
        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(false);
        Mockito.when(processingArguments.isPreseedCollectionGets()).thenReturn(false);
        Mockito.when(processingArguments.matchesXxxSelection(Mockito.any())).thenReturn(true);
        Mockito.when(filesArguments.getPathsOrder()).thenReturn(List.of());
        Mockito.when(stopArguments.getStopAfterTimeInSec()).thenReturn(60L);
        Mockito.when(stopArguments.isFillTimeBudget()).thenReturn(true);

        FuzzingData postSaturated = FuzzingData.builder().path("/saturated").contractPath("/saturated")
                .method(HttpMethod.POST).payload("{\"a\":1}").build();
        FuzzingData emptyBodyGet = FuzzingData.builder().path("/clusters").contractPath("/clusters")
                .method(HttpMethod.GET).payload("{}").build();

        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/saturated", new PathItem().post(new Operation()))
                .addPathItem("/clusters", new PathItem().get(new Operation())));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/saturated"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postSaturated));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/clusters"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(emptyBodyGet));

        FuzzerWaveExecutor executor = new FuzzerWaveExecutor(cmd, PrettyLoggerFactory.getLogger(FuzzerWaveExecutorTest.class));
        Assertions.assertThatThrownBy(() -> executor.startFuzzing(openAPI))
                .isInstanceOf(CatsExecutionLimitReachedException.class);

        Assertions.assertThat(continuousTargets.getFirst()).isEqualTo("GET /clusters");
    }
}
