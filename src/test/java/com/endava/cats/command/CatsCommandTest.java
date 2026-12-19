package com.endava.cats.command;

import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.CheckArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.QualityGateArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.FingerprintingConfig;
import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.CatsExecutionLimitReachedException;
import com.endava.cats.execution.ExecutionStopController;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.contract.PathTagsLinter;
import com.endava.cats.fuzzer.fields.OnlyRequiredFieldsFuzzer;
import com.endava.cats.fuzzer.fields.RemoveFieldsFuzzer;
import com.endava.cats.fuzzer.headers.DummyContentTypeHeadersFuzzer;
import com.endava.cats.fuzzer.http.CheckDeletedResourcesNotAvailableFuzzer;
import com.endava.cats.fuzzer.http.CheckReadsStillWorkFuzzer;
import com.endava.cats.fuzzer.http.HappyPathFuzzer;
import com.endava.cats.fuzzer.http.HttpMethodsFuzzer;
import com.endava.cats.fuzzer.special.RandomFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.report.UnresolvedParametersSummary;
import com.endava.cats.tui.CatsTuiLauncher;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.VersionChecker;
import com.endava.cats.logging.PrettyLogger;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.QueryParameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@QuarkusTest
class CatsCommandTest {

    @Inject
    CatsCommand catsMain;
    @Inject
    @Any
    Instance<Fuzzer> registeredFuzzers;
    @InjectSpy
    ExecutionStatisticsListener executionStatisticsListener;
    @Inject
    CheckArguments checkArguments;
    @Inject
    ReportingArguments reportingArguments;
    @Inject
    ApiArguments apiArguments;
    @InjectSpy
    FuzzingDataFactory fuzzingDataFactory;
    @Inject
    ProcessingArguments processingArguments;
    @Inject
    ConfigOptions configOptions;
    @InjectSpy
    private TestCaseListener testCaseListener;
    private FilterArguments filterArguments;

    @BeforeEach
    void setup() {
        filterArguments = Mockito.mock(FilterArguments.class);
        ReflectionTestUtils.setField(catsMain, "filterArguments", filterArguments);
        Mockito.when(filterArguments.getHttpMethods()).thenReturn(HttpMethod.restMethods());
        ReflectionTestUtils.setField(reportingArguments, "verbose", new boolean[]{true, true});
        ReflectionTestUtils.setField(catsMain, "spec", Mockito.mock(CommandLine.Model.CommandSpec.class));
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
    }

    @Test
    void shouldCheckForNewVersion() throws Exception {
        ReportingArguments repArgs = Mockito.mock(ReportingArguments.class);
        Mockito.when(repArgs.isCheckUpdate()).thenReturn(true);
        ReflectionTestUtils.setField(catsMain, "reportingArguments", repArgs);
        VersionChecker checker = Mockito.mock(VersionChecker.class);
        Mockito.when(checker.checkForNewVersion(Mockito.anyString())).thenReturn(VersionChecker.CheckResult.builder().newVersion(true).version("1.0.0").build());
        ReflectionTestUtils.setField(catsMain, "versionChecker", checker);

        Future<VersionChecker.CheckResult> resultFuture = catsMain.checkForNewVersion();
        catsMain.printVersion(resultFuture);

        VersionChecker.CheckResult result = resultFuture.get();
        Assertions.assertThat(result.isNewVersion()).isTrue();
        Assertions.assertThat(result.getVersion()).isEqualTo("1.0.0");
    }

    @Test
    void shouldReturnCancelledExitCodeWhenTuiStopsLiveExecution() {
        CatsCommand command = new CatsCommand();
        ReportingArguments tuiArguments = Mockito.mock(ReportingArguments.class);
        CatsTuiLauncher launcher = Mockito.mock(CatsTuiLauncher.class);
        Mockito.when(tuiArguments.isTui()).thenReturn(true);
        Mockito.when(tuiArguments.getTuiMaxResults()).thenReturn(10_000);
        Mockito.when(launcher.run(Mockito.any(Runnable.class), Mockito.eq(10_000)))
                .thenReturn(true);
        ReflectionTestUtils.setField(command, "reportingArguments", tuiArguments);
        ReflectionTestUtils.setField(command, "tuiLauncher", launcher);
        ReflectionTestUtils.setField(command, "filterArguments", Mockito.mock(FilterArguments.class));

        command.run();

        Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.CANCELLED);
        Mockito.verify(launcher).run(Mockito.any(Runnable.class), Mockito.eq(10_000));
        Mockito.verify(tuiArguments).restoreLogDataAfterTui();
    }

    @Test
    void shouldReportATerminalLaunchFailureAndRestoreConsoleLogging() {
        CatsCommand command = new CatsCommand();
        ReportingArguments tuiArguments = Mockito.mock(ReportingArguments.class);
        CatsTuiLauncher launcher = Mockito.mock(CatsTuiLauncher.class);
        Mockito.when(tuiArguments.isTui()).thenReturn(true);
        Mockito.when(tuiArguments.getTuiMaxResults()).thenReturn(10);
        Mockito.when(launcher.run(Mockito.any(Runnable.class), Mockito.eq(10)))
                .thenThrow(new IllegalStateException("terminal could not be opened"));
        ReflectionTestUtils.setField(command, "reportingArguments", tuiArguments);
        ReflectionTestUtils.setField(command, "tuiLauncher", launcher);
        ReflectionTestUtils.setField(command, "filterArguments", Mockito.mock(FilterArguments.class));

        command.run();

        Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        Mockito.verify(tuiArguments).restoreLogDataAfterTui();
    }

    @Test
    void shouldRejectDryRunWithTui() {
        CatsCommand command = new CatsCommand();
        ReportingArguments tuiArguments = Mockito.mock(ReportingArguments.class);
        FilterArguments filters = Mockito.mock(FilterArguments.class);
        CatsTuiLauncher launcher = Mockito.mock(CatsTuiLauncher.class);
        Mockito.when(tuiArguments.isTui()).thenReturn(true);
        Mockito.when(filters.isDryRun()).thenReturn(true);
        ReflectionTestUtils.setField(command, "reportingArguments", tuiArguments);
        ReflectionTestUtils.setField(command, "filterArguments", filters);
        ReflectionTestUtils.setField(command, "tuiLauncher", launcher);

        command.run();

        Assertions.assertThat(command.getExitCode()).isEqualTo(CommandLine.ExitCode.USAGE);
        Mockito.verifyNoInteractions(launcher);
        Mockito.verify(tuiArguments, Mockito.never()).restoreLogDataAfterTui();
    }

    @ParameterizedTest
    @CsvSource({"true,false", "false,true"})
    void shouldRejectTuiWhenConsoleOutputIsSuppressed(boolean json, boolean quiet) {
        CatsCommand command = new CatsCommand();
        ReportingArguments options = new ReportingArguments();
        ReflectionTestUtils.setField(options, "tui", true);
        ReflectionTestUtils.setField(options, "jsonOutput", json);
        ReflectionTestUtils.setField(options, "quiet", quiet);
        CatsTuiLauncher launcher = Mockito.mock(CatsTuiLauncher.class);
        ReflectionTestUtils.setField(command, "reportingArguments", options);
        ReflectionTestUtils.setField(command, "filterArguments", new FilterArguments());
        ReflectionTestUtils.setField(command, "tuiLauncher", launcher);

        command.run();

        Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.USAGE);
        Mockito.verifyNoInteractions(launcher);
    }

    @ParameterizedTest
    @CsvSource({"true,true,WFC Auth identities:", "false,true,WFC Auth entries:", "false,false,WFC Auth entry:"})
    void shouldPrintTheActiveAuthenticationModeWithOtherRunSettings(boolean multi, boolean fallback, String authLabel) {
        WfcAuthProvider provider = Mockito.mock(WfcAuthProvider.class);
        Mockito.when(provider.isEnabled()).thenReturn(true);
        Mockito.when(provider.isMultiIdentityEnabled()).thenReturn(multi);
        Mockito.when(provider.hasMultipleActiveIdentities()).thenReturn(fallback);
        Mockito.when(provider.getActiveIdentityNames()).thenReturn(List.of("alice", "bob"));
        Mockito.when(provider.getPrimaryIdentityName()).thenReturn("alice");
        Mockito.when(provider.getSelectedAuthenticationName()).thenReturn("alice");
        PrettyLogger output = Mockito.mock(PrettyLogger.class);
        OpenAPI spec = new OpenAPI().path("/items", new PathItem().get(new Operation()));
        ConfigOptions config = new ConfigOptions();
        config.setResolvedConfigFile(Path.of("cats.yml"));
        var fingerprinting = new FingerprintingConfig(List.of(), List.of("vendor"), Set.of(), Set.of());

        Object previousLogger = ReflectionTestUtils.getField(catsMain, "logger");
        Object previousConfig = ReflectionTestUtils.getField(catsMain, "configOptions");
        WfcAuthProvider previousProvider = catsMain.wfcAuthProvider;
        Object previousRedirects = ReflectionTestUtils.getField(apiArguments, "maxRedirects");
        Object previousUnavailableLimit = ReflectionTestUtils.getField(catsMain.stopArguments, "stopAfterConsecutiveUnavailable");
        try (var _ = FingerprintingContext.use(fingerprinting)) {
            ReflectionTestUtils.setField(catsMain, "logger", output);
            ReflectionTestUtils.setField(catsMain, "configOptions", config);
            ReflectionTestUtils.setField(catsMain, "wfcAuthProvider", provider);
            ReflectionTestUtils.setField(apiArguments, "maxRedirects", 4);
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterConsecutiveUnavailable", 0);

            catsMain.printStartupSummary(spec);

            InOrder calls = Mockito.inOrder(output);
            calls.verify(output).config(Mockito.eq("Follow redirects: {}"), Mockito.contains("same-origin (max 4 hops)"));
            calls.verify(output).config(Mockito.eq("Config file: {}"), Mockito.contains("cats.yml"));
            calls.verify(output).config(Mockito.eq("Fingerprinting rules: {}"), Mockito.contains("libraryFrames=1"));
            calls.verify(output).config(Mockito.eq("WFC Auth file: {}"), Mockito.any());
            calls.verify(output).config(Mockito.startsWith(authLabel), Mockito.any(Object[].class));
            calls.verify(output).config(Mockito.eq("Target-unavailable circuit breaker: maxConsecutiveUnavailable={}"), Mockito.contains("0"));
        } finally {
            ReflectionTestUtils.setField(catsMain, "logger", previousLogger);
            ReflectionTestUtils.setField(catsMain, "configOptions", previousConfig);
            ReflectionTestUtils.setField(catsMain, "wfcAuthProvider", previousProvider);
            ReflectionTestUtils.setField(apiArguments, "maxRedirects", previousRedirects);
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterConsecutiveUnavailable", previousUnavailableLimit);
        }
    }

    @Test
    void shouldCompleteNormallyWhenAnExecutionLimitIsReached() {
        ReportingArguments localReportingArguments = Mockito.mock(ReportingArguments.class);
        TestCaseListener localTestCaseListener = Mockito.mock(TestCaseListener.class);
        ExecutionStopController stopController = Mockito.mock(ExecutionStopController.class);
        ExecutionStatisticsListener statistics = Mockito.mock(ExecutionStatisticsListener.class);
        QualityGateArguments qualityGate = Mockito.mock(QualityGateArguments.class);
        CatsExecutionEventPublisher eventPublisher = new CatsExecutionEventPublisher();
        CatsExecutionLimitReachedException limitReached =
                new CatsExecutionLimitReachedException("Execution limit reached");
        ExecutionSummary summary = executionSummary(RunOutcome.limitReached("Execution limit reached"));
        Mockito.doThrow(limitReached).when(stopController).startSession();
        Mockito.when(localTestCaseListener.endSession()).thenReturn(summary);
        List<CatsExecutionEvent> events = new ArrayList<>();

        try (var _ = eventPublisher.subscribe(events::add);
             CatsCommand command = new CatsCommand()) {
            ReflectionTestUtils.setField(command, "reportingArguments", localReportingArguments);
            ReflectionTestUtils.setField(command, "testCaseListener", localTestCaseListener);
            ReflectionTestUtils.setField(command, "executionStopController", stopController);
            ReflectionTestUtils.setField(command, "executionStatisticsListener", statistics);
            ReflectionTestUtils.setField(command, "qualityGateArguments", qualityGate);
            ReflectionTestUtils.setField(command, "executionEventPublisher", eventPublisher);

            command.run();

            Assertions.assertThat(command.getExitCode()).isZero();
            Assertions.assertThat(events).singleElement().isInstanceOf(CatsExecutionEvent.SessionEnded.class);
            Mockito.verify(localTestCaseListener).endSession();
            Mockito.verify(stopController).finishSession();
            Mockito.verify(statistics).markLimitReached("Execution limit reached");
            Assertions.assertThat(((CatsExecutionEvent.SessionEnded) events.getFirst()).summary())
                    .isSameAs(summary);
        }
    }

    @Test
    void shouldReturnSoftwareExitCodeWhenSessionFinalizationReportsFailure() {
        ReportingArguments localReportingArguments = Mockito.mock(ReportingArguments.class);
        TestCaseListener localTestCaseListener = Mockito.mock(TestCaseListener.class);
        ExecutionStopController stopController = Mockito.mock(ExecutionStopController.class);
        ExecutionStatisticsListener statistics = Mockito.mock(ExecutionStatisticsListener.class);
        QualityGateArguments qualityGate = Mockito.mock(QualityGateArguments.class);
        CatsExecutionEventPublisher eventPublisher = new CatsExecutionEventPublisher();
        CatsExecutionLimitReachedException limitReached =
                new CatsExecutionLimitReachedException("Execution limit reached");
        ExecutionSummary failedSummary = executionSummary(
                RunOutcome.failed("Report generation failed: disk full"));
        Mockito.doThrow(limitReached).when(stopController).startSession();
        Mockito.when(localTestCaseListener.endSession()).thenReturn(failedSummary);

        try (CatsCommand command = new CatsCommand()) {
            ReflectionTestUtils.setField(command, "reportingArguments", localReportingArguments);
            ReflectionTestUtils.setField(command, "testCaseListener", localTestCaseListener);
            ReflectionTestUtils.setField(command, "executionStopController", stopController);
            ReflectionTestUtils.setField(command, "executionStatisticsListener", statistics);
            ReflectionTestUtils.setField(command, "qualityGateArguments", qualityGate);
            ReflectionTestUtils.setField(command, "executionEventPublisher", eventPublisher);

            command.run();

            Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        }
    }

    @Test
    void shouldPublishCancelledOutcomeWhenCooperativeCancellationIsRequested() {
        ReportingArguments localReportingArguments = Mockito.mock(ReportingArguments.class);
        TestCaseListener localTestCaseListener = Mockito.mock(TestCaseListener.class);
        ExecutionStopController stopController = Mockito.mock(ExecutionStopController.class);
        ExecutionStatisticsListener statistics = Mockito.mock(ExecutionStatisticsListener.class);
        CatsExecutionEventPublisher eventPublisher = new CatsExecutionEventPublisher();
        ExecutionSummary summary = executionSummary(RunOutcome.cancelled("Execution cancelled by user"));
        Mockito.doAnswer(_ -> {
            Thread.currentThread().interrupt();
            CatsExecutionCancelledException.check();
            return null;
        }).when(stopController).startSession();
        Mockito.when(localTestCaseListener.endSession()).thenReturn(summary);
        List<CatsExecutionEvent> events = new ArrayList<>();

        try (var _ = eventPublisher.subscribe(events::add);
             CatsCommand command = new CatsCommand()) {
            ReflectionTestUtils.setField(command, "reportingArguments", localReportingArguments);
            ReflectionTestUtils.setField(command, "testCaseListener", localTestCaseListener);
            ReflectionTestUtils.setField(command, "executionStopController", stopController);
            ReflectionTestUtils.setField(command, "executionStatisticsListener", statistics);
            ReflectionTestUtils.setField(command, "executionEventPublisher", eventPublisher);

            command.run();

            Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.CANCELLED);
            Assertions.assertThat(events).singleElement().isInstanceOfSatisfying(
                    CatsExecutionEvent.SessionEnded.class,
                    event -> Assertions.assertThat(event.summary()).isSameAs(summary));
            Mockito.verify(statistics).markCancelled("Execution cancelled by user");
            Mockito.verify(localTestCaseListener).endSession();
            Mockito.verify(stopController).finishSession();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void shouldPublishFailedOutcomeWhenUnexpectedRuntimeExceptionOccurs() {
        ReportingArguments localReportingArguments = Mockito.mock(ReportingArguments.class);
        TestCaseListener localTestCaseListener = Mockito.mock(TestCaseListener.class);
        ExecutionStopController stopController = Mockito.mock(ExecutionStopController.class);
        ExecutionStatisticsListener statistics = Mockito.mock(ExecutionStatisticsListener.class);
        CatsExecutionEventPublisher eventPublisher = new CatsExecutionEventPublisher();
        IllegalStateException failure = new IllegalStateException("Unexpected failure");
        ExecutionSummary summary = executionSummary(RunOutcome.failed(failure.toString()));
        Mockito.doThrow(failure).when(stopController).startSession();
        Mockito.when(localTestCaseListener.endSession()).thenReturn(summary);
        List<CatsExecutionEvent> events = new ArrayList<>();

        try (var _ = eventPublisher.subscribe(events::add);
             CatsCommand command = new CatsCommand()) {
            ReflectionTestUtils.setField(command, "reportingArguments", localReportingArguments);
            ReflectionTestUtils.setField(command, "testCaseListener", localTestCaseListener);
            ReflectionTestUtils.setField(command, "executionStopController", stopController);
            ReflectionTestUtils.setField(command, "executionStatisticsListener", statistics);
            ReflectionTestUtils.setField(command, "executionEventPublisher", eventPublisher);

            Assertions.assertThatThrownBy(command::run).isSameAs(failure);

            Assertions.assertThat(events).singleElement().isInstanceOfSatisfying(
                    CatsExecutionEvent.SessionEnded.class,
                    event -> Assertions.assertThat(event.summary()).isSameAs(summary));
            Mockito.verify(localTestCaseListener).endSession();
            Mockito.verify(stopController).finishSession();
            Mockito.verify(statistics).markFailed(failure.toString());
        }
    }

    @Test
    void shouldNotCheckForNewVersion() throws Exception {
        ReportingArguments repArgs = Mockito.mock(ReportingArguments.class);
        Mockito.when(repArgs.isCheckUpdate()).thenReturn(false);
        ReflectionTestUtils.setField(catsMain, "reportingArguments", repArgs);
        VersionChecker checker = Mockito.mock(VersionChecker.class);
        Mockito.when(checker.checkForNewVersion(Mockito.anyString())).thenReturn(VersionChecker.CheckResult.builder().newVersion(true).version("1.0.0").build());
        ReflectionTestUtils.setField(catsMain, "versionChecker", checker);

        Future<VersionChecker.CheckResult> resultFuture = catsMain.checkForNewVersion();
        catsMain.printVersion(resultFuture);

        VersionChecker.CheckResult result = resultFuture.get();
        Assertions.assertThat(result.isNewVersion()).isFalse();
        Assertions.assertThat(result.getVersion()).isNotEqualTo("1.0.0");
    }

    private static ExecutionSummary executionSummary(RunOutcome outcome) {
        return new ExecutionSummary(0, 0, 0, 0, 0, 0, 0, 0,
                Map.of(), Map.of(), true, "", outcome);
    }

    @Test
    void shouldNotRunWhenNotRecognizedContentType() throws Exception {
        ReflectionTestUtils.setField(apiArguments, "contract", "src/test/resources/petstore-nonjson.yml");
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");


        CatsCommand spyMain = Mockito.spy(catsMain);
        spyMain.run();
        Mockito.verify(spyMain).createOpenAPI();
        Mockito.verify(spyMain).startFuzzing(Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(1)).startSession();
        Mockito.verify(testCaseListener, Mockito.times(1)).endSession();
        Mockito.verify(testCaseListener, Mockito.times(0)).afterFuzz(Mockito.any());
    }

    @Test
    void shouldCallEndSessionWhenIOException() {
        ReflectionTestUtils.setField(apiArguments, "contract", "src/test/resources/not_existent.yml");
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");

        CatsCommand spyMain = Mockito.spy(catsMain);
        spyMain.run();
        Mockito.verify(testCaseListener, Mockito.times(1)).startSession();
        Mockito.verify(testCaseListener, Mockito.times(1)).endSession();
        Mockito.verify(testCaseListener, Mockito.times(0)).afterFuzz(Mockito.any());
        Mockito.verify(spyMain, Mockito.never()).printUnresolvedParameters();
        Mockito.verify(spyMain, Mockito.never()).printSuggestions();
    }

    @Test
    void shouldPrintUnresolvedParametersOnlyForDocumentedOperations() {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        CatsGlobalContext context = Mockito.mock(CatsGlobalContext.class);
        OpenAPI openAPI = new OpenAPI().paths(new Paths().addPathItem("/customers/{id}", new PathItem().get(new Operation())));
        Mockito.when(context.getOpenAPI()).thenReturn(openAPI);
        RuntimeResourcePool.UnresolvedParameter parameter = new RuntimeResourcePool.UnresolvedParameter(
                new RequestTarget(RequestTarget.Location.PATH, "id"), RuntimeResourcePool.UnresolvedReason.NO_VALUE_CAPTURED, null);
        Mockito.when(pool.unresolvedOperations()).thenReturn(List.of(
                new RuntimeResourcePool.UnresolvedOperation(new RuntimeResourcePool.OperationOutcome("/customers/{id}", HttpMethod.GET, 1, 0, Map.of(404, 1)), List.of(parameter)),
                new RuntimeResourcePool.UnresolvedOperation(new RuntimeResourcePool.OperationOutcome("/customers/{id}", HttpMethod.PUT, 1, 0, Map.of(405, 1)), List.of(parameter))));
        Object originalPool = ReflectionTestUtils.getField(catsMain, "runtimeResourcePool");
        Object originalContext = ReflectionTestUtils.getField(catsMain, "globalContext");
        Object originalVerbose = ReflectionTestUtils.getField(reportingArguments, "verbose");
        try (MockedStatic<UnresolvedParametersSummary> summary = Mockito.mockStatic(UnresolvedParametersSummary.class)) {
            summary.when(() -> UnresolvedParametersSummary.render(Mockito.anyList())).thenReturn(List.of());
            ReflectionTestUtils.setField(reportingArguments, "verbose", new boolean[]{true});
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", pool);
            ReflectionTestUtils.setField(catsMain, "globalContext", context);

            catsMain.printUnresolvedParameters();

            summary.verify(() -> UnresolvedParametersSummary.render(Mockito.argThat(operations -> operations.size() == 1 &&
                    operations.getFirst().outcome().method() == HttpMethod.GET)));
        } finally {
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", originalPool);
            ReflectionTestUtils.setField(catsMain, "globalContext", originalContext);
            ReflectionTestUtils.setField(reportingArguments, "verbose", originalVerbose);
        }
    }

    @Test
    void shouldNotPrintUnresolvedParametersAtDefaultVerbosity() {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        CatsGlobalContext context = Mockito.mock(CatsGlobalContext.class);
        OpenAPI openAPI = new OpenAPI().paths(new Paths().addPathItem("/customers/{id}", new PathItem().get(new Operation())));
        Mockito.when(context.getOpenAPI()).thenReturn(openAPI);
        RuntimeResourcePool.UnresolvedParameter parameter = new RuntimeResourcePool.UnresolvedParameter(
                new RequestTarget(RequestTarget.Location.PATH, "id"), RuntimeResourcePool.UnresolvedReason.NO_VALUE_CAPTURED, null);
        Mockito.when(pool.unresolvedOperations()).thenReturn(List.of(
                new RuntimeResourcePool.UnresolvedOperation(new RuntimeResourcePool.OperationOutcome("/customers/{id}", HttpMethod.GET, 1, 0, Map.of(404, 1)), List.of(parameter))));
        Object originalPool = ReflectionTestUtils.getField(catsMain, "runtimeResourcePool");
        Object originalContext = ReflectionTestUtils.getField(catsMain, "globalContext");
        Object originalVerbose = ReflectionTestUtils.getField(reportingArguments, "verbose");
        try (MockedStatic<UnresolvedParametersSummary> summary = Mockito.mockStatic(UnresolvedParametersSummary.class)) {
            ReflectionTestUtils.setField(reportingArguments, "verbose", new boolean[0]);
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", pool);
            ReflectionTestUtils.setField(catsMain, "globalContext", context);

            catsMain.printUnresolvedParameters();

            summary.verifyNoInteractions();
            Mockito.verify(pool, Mockito.never()).unresolvedOperations();
        } finally {
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", originalPool);
            ReflectionTestUtils.setField(catsMain, "globalContext", originalContext);
            ReflectionTestUtils.setField(reportingArguments, "verbose", originalVerbose);
        }
    }

    @Test
    void givenContractAndServerParameter_whenStartingCats_thenParametersAreProcessedSuccessfully() throws Exception {
        ReflectionTestUtils.setField(apiArguments, "contract", "src/test/resources/petstore.yml");
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");
        ReflectionTestUtils.setField(reportingArguments, "logData", List.of("org.apache.wire:debug", "com.endava.cats:warn", "error"));
        ReflectionTestUtils.setField(reportingArguments, "skipLogs", List.of("complete", "notSkip"));
        ReflectionTestUtils.setField(processingArguments, "useExamples", false);
        ReflectionTestUtils.setField(reportingArguments, "verbose", new boolean[]{true, true, true});

        Mockito.when(filterArguments.getFirstPhaseFuzzersForPath()).thenReturn(List.of("PathTagsLinter"));
        Mockito.when(filterArguments.getSuppliedFuzzers()).thenReturn(List.of("FunctionalFlowFuzzer"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString())).thenReturn(List.of(new PathTagsLinter(testCaseListener)));
        CheckDeletedResourcesNotAvailableFuzzer secondPhaseFuzzer = Mockito.mock(CheckDeletedResourcesNotAvailableFuzzer.class);
        Mockito.when(secondPhaseFuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of(secondPhaseFuzzer));
        Mockito.when(executionStatisticsListener.areManyIoErrors()).thenReturn(true);
        Mockito.when(executionStatisticsListener.getIoErrors()).thenReturn(10);

        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(List.of("/pet-types", "/pet-types-rec", "/pets", "/pets-batch", "/pets/{id}"));
        CatsCommand spyMain = Mockito.spy(catsMain);
        spyMain.run();
        Mockito.verify(spyMain).createOpenAPI();
        Mockito.verify(spyMain).startFuzzing(Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(1)).startSession();
        Mockito.verify(testCaseListener, Mockito.times(1)).endSession();
        Mockito.verify(testCaseListener, Mockito.times(20)).afterFuzz(Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(10)).beforeFuzz(Mockito.eq(PathTagsLinter.class), Mockito.any(), Mockito.any());
        InOrder endOfRun = Mockito.inOrder(testCaseListener, spyMain);
        endOfRun.verify(testCaseListener).endSession();
        endOfRun.verify(spyMain).printSuggestions();
        endOfRun.verify(spyMain).printUnresolvedParameters();
        Mockito.verify(executionStatisticsListener, Mockito.atLeastOnce()).getIoErrors();

        ReflectionTestUtils.setField(apiArguments, "contract", "empty");
        ReflectionTestUtils.setField(apiArguments, "server", "empty");
    }

    @Test
    void givenAnOpenApiContract_whenStartingCats_thenTheContractIsCorrectlyParsed() throws Exception {
        ReflectionTestUtils.setField(apiArguments, "contract", "src/test/resources/openapi.yml");
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");
        ReflectionTestUtils.setField(checkArguments, "includeEmojis", true);
        ReflectionTestUtils.setField(checkArguments, "includeControlChars", true);
        ReflectionTestUtils.setField(checkArguments, "includeWhitespaces", true);
        ReflectionTestUtils.setField(reportingArguments, "verbose", new boolean[0]);

        CatsCommand spyMain = Mockito.spy(catsMain);
        Mockito.when(filterArguments.getFirstPhaseFuzzersForPath()).thenReturn(List.of("PathTagsLinter"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString())).thenReturn(List.of(new PathTagsLinter(testCaseListener)));
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of(new CheckDeletedResourcesNotAvailableFuzzer(null, Mockito.mock(CatsGlobalContext.class), null)));
        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(
                List.of("/pet", "/pets", "/pet/findByStatus", "/pet/findByTags", "/pet/{petId}", "/pet/{petId}/uploadImage", "/store/inventory"));
        Mockito.when(executionStatisticsListener.areManyAuthErrors()).thenReturn(true);
        Mockito.when(executionStatisticsListener.getAuthErrors()).thenReturn(9);

        spyMain.run();
        Mockito.verify(spyMain).createOpenAPI();
        Mockito.verify(spyMain).startFuzzing(Mockito.any());
        Mockito.verify(fuzzingDataFactory).fromPathItem(Mockito.eq("/pet"), Mockito.any(), Mockito.any());
        Mockito.verify(fuzzingDataFactory, Mockito.times(0)).fromPathItem(Mockito.eq("/petss"), Mockito.any(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(14)).afterFuzz(Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(10)).beforeFuzz(Mockito.eq(PathTagsLinter.class), Mockito.anyString(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(4)).beforeFuzz(Mockito.eq(CheckDeletedResourcesNotAvailableFuzzer.class), Mockito.any(), Mockito.any());

        ReflectionTestUtils.setField(apiArguments, "contract", "empty");
        ReflectionTestUtils.setField(apiArguments, "server", "empty");
    }

    @Test
    void shouldSuggestMigratingLegacyTypeExpressionsFoundInLoadedConfiguration() {
        PrettyLogger output = Mockito.mock(PrettyLogger.class);
        Object savedLogger = ReflectionTestUtils.getField(catsMain, "logger");
        Object savedRefData = ReflectionTestUtils.getField(catsMain.filesArguments, "refData");
        ReflectionTestUtils.setField(catsMain, "logger", output);
        try {
            ReflectionTestUtils.setField(catsMain.filesArguments, "refData", Map.of("all", Map.of("id", "#(uuid)")));
            catsMain.printSuggestions();
            Mockito.verify(output, Mockito.never()).star(Mockito.contains("legacy T(...)"), Mockito.any(Object[].class));

            ReflectionTestUtils.setField(catsMain.filesArguments, "refData",
                    Map.of("all", Map.of("id", "T(java.util.UUID).randomUUID().toString()")));
            catsMain.printSuggestions();
            Mockito.verify(output).star(Mockito.contains("legacy T(...)"), Mockito.eq(1),
                    Mockito.eq(List.of("T(java.util.UUID).randomUUID().toString()")));
        } finally {
            ReflectionTestUtils.setField(catsMain.filesArguments, "refData", savedRefData);
            ReflectionTestUtils.setField(catsMain, "logger", savedLogger);
        }
    }

    @Test
    void shouldReturnErrorsExitCode() {
        Mockito.when(executionStatisticsListener.getErrors()).thenReturn(190L);
        Mockito.when(executionStatisticsListener.getWarns()).thenReturn(0L);

        Assertions.assertThat(catsMain.getExitCode()).isEqualTo(1);
    }

    @Test
    void shouldReturnOkWhenNoErrors() {
        Mockito.when(executionStatisticsListener.getErrors()).thenReturn(0L);
        Mockito.when(executionStatisticsListener.getWarns()).thenReturn(10L);

        Assertions.assertThat(catsMain.getExitCode()).isZero();
    }

    @Test
    void shouldRespectQualityGateWithFailOnWarn() {
        QualityGateArguments qualityGate = new QualityGateArguments();
        ReflectionTestUtils.setField(qualityGate, "failOn", "warn");
        ReflectionTestUtils.setField(catsMain, "qualityGateArguments", qualityGate);

        Mockito.when(executionStatisticsListener.getErrors()).thenReturn(0L);
        Mockito.when(executionStatisticsListener.getWarns()).thenReturn(5L);

        Assertions.assertThat(catsMain.getExitCode()).isEqualTo(1);
    }

    @Test
    void shouldRespectQualityGateThresholds() {
        QualityGateArguments qualityGate = new QualityGateArguments();
        ReflectionTestUtils.setField(qualityGate, "qualityGate", "errors<10,warns<20");
        ReflectionTestUtils.setField(catsMain, "qualityGateArguments", qualityGate);

        // Below thresholds - should pass
        Mockito.when(executionStatisticsListener.getErrors()).thenReturn(5L);
        Mockito.when(executionStatisticsListener.getWarns()).thenReturn(15L);
        Assertions.assertThat(catsMain.getExitCode()).isZero();

        // At threshold - should fail
        Mockito.when(executionStatisticsListener.getErrors()).thenReturn(10L);
        Mockito.when(executionStatisticsListener.getWarns()).thenReturn(15L);
        Assertions.assertThat(catsMain.getExitCode()).isEqualTo(1);
    }

    @Test
    void shouldSeedSafeHappyPathsBeforeOtherFuzzersAndDeferDestructiveOnes() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> executionOrder = new ArrayList<>();
        HappyPathFuzzer happyPathFuzzer = recordingHappyPathFuzzer(executionOrder);
        Fuzzer otherFuzzer = recordingFuzzer(executionOrder);
        List<FuzzingData> data = List.of(
                fuzzingData(HttpMethod.POST, "/customers"),
                fuzzingData(HttpMethod.PUT, "/customers/{id}"),
                fuzzingData(HttpMethod.PATCH, "/customers/{id}"),
                fuzzingData(HttpMethod.GET, "/customers/{id}"),
                fuzzingData(HttpMethod.HEAD, "/customers/{id}"),
                fuzzingData(HttpMethod.DELETE, "/customers/{id}"));

        catsMain.runFirstPhaseFuzzers(data, List.of(otherFuzzer, happyPathFuzzer));

        Assertions.assertThat(executionOrder).containsExactly(
                "happy-POST", "happy-GET", "happy-PUT", "happy-PATCH", "happy-HEAD",
                "other-POST", "other-PUT", "other-PATCH", "other-GET", "other-HEAD", "other-DELETE");

        catsMain.runDeferredHappyPathDeletes();

        Assertions.assertThat(executionOrder)
                .hasSize(12)
                .last()
                .isEqualTo("happy-DELETE");
    }

    @Test
    void shouldRunDeferredHappyPathDeletesAfterAllPathsWithChildrenFirstAndThenSecondPhase() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> executionOrder = new ArrayList<>();
        HappyPathFuzzer happyPathFuzzer = recordingHappyPathFuzzer(executionOrder);
        Fuzzer otherFuzzer = recordingFuzzer(executionOrder);
        Fuzzer secondPhaseFuzzer = recordingFuzzer(CheckDeletedResourcesNotAvailableFuzzer.class, executionOrder, "second");
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of(secondPhaseFuzzer));
        FuzzingData parentGet = fuzzingData(HttpMethod.GET, "/customers/{id}");
        FuzzingData parentDelete = fuzzingData(HttpMethod.DELETE, "/customers/{id}");
        FuzzingData childGet = fuzzingData(HttpMethod.GET, "/customers/{id}/orders/{orderId}");
        FuzzingData childDelete = fuzzingData(HttpMethod.DELETE, "/customers/{id}/orders/{orderId}");
        FuzzingData collectionPost = fuzzingData(HttpMethod.POST, "/customers");

        catsMain.runFirstPhaseFuzzers(List.of(collectionPost), List.of(otherFuzzer, happyPathFuzzer));
        catsMain.runFirstPhaseFuzzers(List.of(parentGet, parentDelete), List.of(otherFuzzer, happyPathFuzzer));
        catsMain.runFirstPhaseFuzzers(List.of(childGet, childDelete), List.of(otherFuzzer, happyPathFuzzer));

        Assertions.assertThat(executionOrder).doesNotContain("happy-DELETE");
        executionOrder.clear();

        catsMain.runDeferredHappyPathDeletes();

        Assertions.assertThat(executionOrder).containsExactly(
                "happy-DELETE",
                "second-GET", "second-DELETE",
                "happy-DELETE",
                "second-GET", "second-DELETE");
        ArgumentCaptor<FuzzingData> deletedData = ArgumentCaptor.forClass(FuzzingData.class);
        Mockito.verify(happyPathFuzzer, Mockito.times(2)).fuzz(Mockito.argThat(data -> data.getMethod() == HttpMethod.DELETE));
        Mockito.verify(happyPathFuzzer, Mockito.atLeastOnce()).fuzz(deletedData.capture());
        Assertions.assertThat(deletedData.getAllValues().stream().filter(data -> data.getMethod() == HttpMethod.DELETE))
                .containsExactly(childDelete, parentDelete);

        executionOrder.clear();
        catsMain.runDeferredHappyPathDeletes();
        Assertions.assertThat(executionOrder).isEmpty();
    }

    @Test
    void shouldOnlyRunSecondPhaseFuzzersTriggeredByDeletedResourcesAfterDeferredDeletes() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> executionOrder = new ArrayList<>();
        HappyPathFuzzer happyPathFuzzer = recordingHappyPathFuzzer(executionOrder);
        Fuzzer deletedResourcesFuzzer = recordingFuzzer(CheckDeletedResourcesNotAvailableFuzzer.class, executionOrder, "deleted");
        Fuzzer pathCompletedFuzzer = recordingFuzzer(CheckReadsStillWorkFuzzer.class, executionOrder, "reads");
        Fuzzer unannotatedFuzzer = recordingFuzzer(executionOrder, "unannotated");
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of(pathCompletedFuzzer, unannotatedFuzzer, deletedResourcesFuzzer));

        catsMain.runFirstPhaseFuzzers(List.of(fuzzingData(HttpMethod.GET, "/customers/{id}"),
                fuzzingData(HttpMethod.DELETE, "/customers/{id}")), List.of(happyPathFuzzer));
        executionOrder.clear();
        catsMain.runDeferredHappyPathDeletes();

        Assertions.assertThat(executionOrder).containsExactly("happy-DELETE", "deleted-GET", "deleted-DELETE");
    }

    @Test
    void shouldRunSecondPhaseFuzzersTriggeredByPathCompletion() {
        List<String> executionOrder = new ArrayList<>();
        Fuzzer deletedResourcesFuzzer = recordingFuzzer(CheckDeletedResourcesNotAvailableFuzzer.class, executionOrder, "deleted");
        Fuzzer pathCompletedFuzzer = recordingFuzzer(CheckReadsStillWorkFuzzer.class, executionOrder, "reads");
        Fuzzer unannotatedFuzzer = recordingFuzzer(executionOrder, "unannotated");
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of(pathCompletedFuzzer, unannotatedFuzzer, deletedResourcesFuzzer));

        catsMain.runSecondPhaseFuzzers(List.of(fuzzingData(HttpMethod.GET, "/customers/{id}")), SecondPhaseFuzzer.Trigger.PATH_COMPLETED);

        Assertions.assertThat(executionOrder).containsExactly("reads-GET", "unannotated-GET", "deleted-GET");
    }

    @Test
    void shouldOnlyPreseedUnparameterizedCollectionGetsWhenEnabled() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", true);
        ReflectionTestUtils.setField(processingArguments, "maxPreseedCollectionGets", 1);
        try {
            List<String> order = new ArrayList<>();
            HappyPathFuzzer happy = recordingHappyPathFuzzer(order);
            PathItem collection = new PathItem().get(new Operation()).post(new Operation());
            PathItem requiredQuery = new PathItem().get(new Operation().addParametersItem(
                    new QueryParameter().name("q").required(true)));
            PathItem anotherCollection = new PathItem().get(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", collection)
                    .addPathItem("/search", requiredQuery).addPathItem("/widgets", anotherCollection));
            Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/items", "/search", "/widgets"));
            Mockito.when(filterArguments.isHttpMethodSupplied(HttpMethod.GET)).thenReturn(true);
            Mockito.when(filterArguments.isHttpMethodSupplied(HttpMethod.POST)).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/items"), fuzzingData(HttpMethod.POST, "/items")))
                    .when(fuzzingDataFactory).fromPathItem("/items", collection, api);
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/search")))
                    .when(fuzzingDataFactory).fromPathItem("/search", requiredQuery, api);
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/widgets")))
                    .when(fuzzingDataFactory).fromPathItem("/widgets", anotherCollection, api);
            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly("happy-GET", "happy-GET", "happy-POST", "happy-GET", "happy-GET");
            Mockito.verify(fuzzingDataFactory, Mockito.times(1)).fromPathItem("/widgets", anotherCollection, api);
        } finally {
            ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", true);
            ReflectionTestUtils.setField(processingArguments, "maxPreseedCollectionGets", 20);
        }
    }

    @Test
    void shouldNotPreseedAnyGetsWhenConfiguredLimitIsZero() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", true);
        ReflectionTestUtils.setField(processingArguments, "maxPreseedCollectionGets", 0);
        try {
            List<String> order = new ArrayList<>();
            HappyPathFuzzer happy = recordingHappyPathFuzzer(order);
            PathItem collection = new PathItem().get(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", collection));
            Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/items"));
            Mockito.when(filterArguments.isHttpMethodSupplied(HttpMethod.GET)).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/items")))
                    .when(fuzzingDataFactory).fromPathItem("/items", collection, api);

            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly("happy-GET");
            Mockito.verify(fuzzingDataFactory).fromPathItem("/items", collection, api);
        } finally {
            ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", true);
            ReflectionTestUtils.setField(processingArguments, "maxPreseedCollectionGets", 20);
        }
    }

    @Test
    void shouldNotPreseedAnyGetsWhenPreseedIsDisabled() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", false);
        try {
            List<String> order = new ArrayList<>();
            HappyPathFuzzer happy = recordingHappyPathFuzzer(order);
            PathItem collection = new PathItem().get(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", collection));
            Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/items"));
            Mockito.when(filterArguments.isHttpMethodSupplied(HttpMethod.GET)).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/items")))
                    .when(fuzzingDataFactory).fromPathItem("/items", collection, api);

            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly("happy-GET");
        } finally {
            ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", true);
        }
    }

    @Test
    void shouldRunDeclaredOptionsInSeedWaveAndSkipBodyOnlyFuzzers() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> order = new ArrayList<>();
        HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
        Fuzzer bodyOnlyFuzzer = namedFuzzer(Fuzzer.class, "RemoveFields", order);
        Mockito.when(bodyOnlyFuzzer.skipForHttpMethods()).thenReturn(List.of(HttpMethod.GET, HttpMethod.DELETE));
        PathItem optionsPath = new PathItem().options(new Operation());
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", optionsPath));
        Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/items"));
        Mockito.when(filterArguments.isHttpMethodSupplied(HttpMethod.OPTIONS)).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                .thenReturn(List.of(happy, bodyOnlyFuzzer));
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.OPTIONS, "/items")))
                .when(fuzzingDataFactory).fromPathItem("/items", optionsPath, api);

        catsMain.startFuzzing(api);

        Assertions.assertThat(order).containsExactly("HappyPath:OPTIONS /items");
    }

    @Test
    void shouldNotDeferDeletesWhenHappyPathIsNotConfigured() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> executionOrder = new ArrayList<>();
        Fuzzer otherFuzzer = recordingFuzzer(executionOrder);

        catsMain.runFirstPhaseFuzzers(List.of(fuzzingData(HttpMethod.DELETE, "/customers/{id}")), List.of(otherFuzzer));
        catsMain.runDeferredHappyPathDeletes();

        Assertions.assertThat(executionOrder).containsExactly("other-DELETE");
    }

    @Test
    void shouldPreserveConfiguredFuzzerOrderWhenResourceReuseIsDisabled() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", false);
        List<String> executionOrder = new ArrayList<>();
        HappyPathFuzzer happyPathFuzzer = recordingHappyPathFuzzer(executionOrder);
        Fuzzer otherFuzzer = recordingFuzzer(executionOrder);
        List<FuzzingData> data = List.of(
                fuzzingData(HttpMethod.POST, "/customers"),
                fuzzingData(HttpMethod.DELETE, "/customers/{id}"));

        catsMain.runFirstPhaseFuzzers(data, List.of(otherFuzzer, happyPathFuzzer));

        Assertions.assertThat(executionOrder).containsExactly(
                "other-POST", "other-DELETE", "happy-POST", "happy-DELETE");
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
    }

    @Test
    void shouldRunCoverageWaveAcrossAllPathsBeforeRemainingFuzzers() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> executionOrder = new ArrayList<>();
        HappyPathFuzzer happy = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happy.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happy.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(happy.toString()).thenReturn("HappyPath");
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            executionOrder.add("HappyPath:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(happy).fuzz(Mockito.any());

        Fuzzer coverageWaveFuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(coverageWaveFuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(coverageWaveFuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(coverageWaveFuzzer.toString()).thenReturn("RemoveFields");
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            executionOrder.add("RemoveFields:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(coverageWaveFuzzer).fuzz(Mockito.any());

        Fuzzer crashWaveFuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(crashWaveFuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(crashWaveFuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(crashWaveFuzzer.toString()).thenReturn("MassAssignment");
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            executionOrder.add("MassAssignment:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(crashWaveFuzzer).fuzz(Mockito.any());

        Fuzzer other = Mockito.mock(Fuzzer.class);
        Mockito.when(other.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(other.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(other.toString()).thenReturn("CustomNegativeFuzzer");
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            executionOrder.add("CustomNegative:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(other).fuzz(Mockito.any());

        PathItem itemPath = new PathItem().get(new Operation()).delete(new Operation());
        PathItem collectionPath = new PathItem().post(new Operation());
        OpenAPI api = new OpenAPI().paths(new Paths()
                .addPathItem("/items/{id}", itemPath)
                .addPathItem("/items", collectionPath));
        Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/items/{id}", "/items"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                .thenReturn(List.of(other, crashWaveFuzzer, coverageWaveFuzzer, happy));
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/items/{id}"), fuzzingData(HttpMethod.DELETE, "/items/{id}")))
                .when(fuzzingDataFactory).fromPathItem("/items/{id}", itemPath, api);
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/items")))
                .when(fuzzingDataFactory).fromPathItem("/items", collectionPath, api);

        catsMain.startFuzzing(api);

        Assertions.assertThat(executionOrder).containsExactly(
                "HappyPath:POST /items",
                "HappyPath:GET /items/{id}",
                "RemoveFields:POST /items",
                "RemoveFields:GET /items/{id}",
                "RemoveFields:DELETE /items/{id}",
                "MassAssignment:POST /items",
                "MassAssignment:GET /items/{id}",
                "MassAssignment:DELETE /items/{id}",
                "CustomNegative:POST /items",
                "CustomNegative:GET /items/{id}",
                "CustomNegative:DELETE /items/{id}",
                "HappyPath:DELETE /items/{id}");
    }

    @Test
    void shouldRunWaveFourNonDeletesAcrossAllPathsBeforeChildFirstDeletes() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> executionOrder = new ArrayList<>();
        HappyPathFuzzer happy = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happy.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happy.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(happy.toString()).thenReturn("HappyPath");
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            executionOrder.add("HappyPath:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(happy).fuzz(Mockito.any());

        Fuzzer wave4Fuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(wave4Fuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(wave4Fuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(wave4Fuzzer.toString()).thenReturn("ExtraHeaders");
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            executionOrder.add("ExtraHeaders:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(wave4Fuzzer).fuzz(Mockito.any());

        PathItem parentPath = new PathItem().get(new Operation()).delete(new Operation());
        PathItem childCollectionPath = new PathItem().post(new Operation());
        PathItem childItemPath = new PathItem().delete(new Operation());
        OpenAPI api = new OpenAPI().paths(new Paths()
                .addPathItem("/watchlists/{id}", parentPath)
                .addPathItem("/watchlists/{id}/entries", childCollectionPath)
                .addPathItem("/watchlists/{id}/entries/{entryId}", childItemPath));
        Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of(
                "/watchlists/{id}", "/watchlists/{id}/entries", "/watchlists/{id}/entries/{entryId}"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                .thenReturn(List.of(happy, wave4Fuzzer));
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/watchlists/{id}"), fuzzingData(HttpMethod.DELETE, "/watchlists/{id}")))
                .when(fuzzingDataFactory).fromPathItem("/watchlists/{id}", parentPath, api);
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/watchlists/{id}/entries")))
                .when(fuzzingDataFactory).fromPathItem("/watchlists/{id}/entries", childCollectionPath, api);
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.DELETE, "/watchlists/{id}/entries/{entryId}")))
                .when(fuzzingDataFactory).fromPathItem("/watchlists/{id}/entries/{entryId}", childItemPath, api);

        catsMain.startFuzzing(api);

        Assertions.assertThat(executionOrder).containsExactly(
                "HappyPath:GET /watchlists/{id}",
                "HappyPath:POST /watchlists/{id}/entries",
                "ExtraHeaders:GET /watchlists/{id}",
                "ExtraHeaders:POST /watchlists/{id}/entries",
                "ExtraHeaders:DELETE /watchlists/{id}/entries/{entryId}",
                "ExtraHeaders:DELETE /watchlists/{id}",
                "HappyPath:DELETE /watchlists/{id}/entries/{entryId}",
                "HappyPath:DELETE /watchlists/{id}");
    }

    @Test
    void shouldRunBinaryStreamPathsBeforeDeferredDeletesAndExecuteDeletesAndRandomTailUnderTimeLimit() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> executionOrder = new ArrayList<>();
        HappyPathFuzzer happy = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happy.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happy.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(happy.toString()).thenReturn("HappyPath");
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            executionOrder.add("HappyPath:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(happy).fuzz(Mockito.any());

        RandomFuzzer randomMock = Mockito.mock(RandomFuzzer.class);
        Mockito.when(randomMock.toString()).thenReturn("RandomFuzzer");
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            executionOrder.add("RandomContinuous:" + d.getMethod() + " " + d.getPath());
            throw new CatsExecutionLimitReachedException("time limit reached");
        }).when(randomMock).fuzzContinuous(Mockito.any());

        Object originalRandom = ReflectionTestUtils.getField(catsMain, "randomFuzzer");
        ReflectionTestUtils.setField(catsMain, "randomFuzzer", randomMock);
        ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 10L);
        ReflectionTestUtils.setField(catsMain.stopArguments, "fillTimeBudget", true);
        try {
            Operation binaryGet = new Operation().responses(new ApiResponses()
                    .addApiResponse("200", new ApiResponse()
                            .content(new Content()
                                    .addMediaType("application/octet-stream", new MediaType()))));
            PathItem templatedBinaryPath = new PathItem().get(binaryGet);
            PathItem dumpBinaryPath = new PathItem().get(binaryGet);
            PathItem itemPath = new PathItem().post(new Operation()).delete(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths()
                    .addPathItem("/actuator/heapdump", dumpBinaryPath)
                    .addPathItem("/files/{id}/content", templatedBinaryPath)
                    .addPathItem("/files/{id}", itemPath));
            Mockito.when(filterArguments.getPathsToRun(api))
                    .thenReturn(List.of("/actuator/heapdump", "/files/{id}/content", "/files/{id}"));
            Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy));
            FuzzingData postData = fuzzingData(HttpMethod.POST, "/files/{id}");
            Mockito.when(postData.getPayload()).thenReturn("{\"name\":\"doc.pdf\"}");
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/actuator/heapdump")))
                    .when(fuzzingDataFactory).fromPathItem("/actuator/heapdump", dumpBinaryPath, api);
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/files/{id}/content")))
                    .when(fuzzingDataFactory).fromPathItem("/files/{id}/content", templatedBinaryPath, api);
            Mockito.doReturn(List.of(postData, fuzzingData(HttpMethod.DELETE, "/files/{id}")))
                    .when(fuzzingDataFactory).fromPathItem("/files/{id}", itemPath, api);

            Assertions.assertThatThrownBy(() -> catsMain.startFuzzing(api))
                    .isInstanceOf(CatsExecutionLimitReachedException.class);

            // Parameterized binary path (/files/{id}/content) runs before deferred DELETE,
            // while unparameterized binary dump (/actuator/heapdump) runs after deferred DELETE.
            Assertions.assertThat(executionOrder).containsExactly(
                    "HappyPath:POST /files/{id}",
                    "HappyPath:GET /files/{id}/content",
                    "HappyPath:DELETE /files/{id}",
                    "HappyPath:GET /actuator/heapdump",
                    "RandomContinuous:POST /files/{id}");

            // Also verify that if the stop limit is hit during a wave (before normal deferred deletes),
            // the catch block still executes the deferred HappyPath DELETEs before rethrowing.
            executionOrder.clear();
            Fuzzer limitFuzzer = Mockito.mock(Fuzzer.class);
            Mockito.when(limitFuzzer.skipForHttpMethods()).thenReturn(List.of());
            Mockito.when(limitFuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
            Mockito.when(limitFuzzer.toString()).thenReturn("RemoveFields");
            Mockito.doAnswer(_ -> {
                throw new CatsExecutionLimitReachedException("time limit reached in wave");
            }).when(limitFuzzer).fuzz(Mockito.any());
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy, limitFuzzer));

            Assertions.assertThatThrownBy(() -> catsMain.startFuzzing(api))
                    .isInstanceOf(CatsExecutionLimitReachedException.class);
            Assertions.assertThat(executionOrder).containsExactly(
                    "HappyPath:POST /files/{id}",
                    "HappyPath:DELETE /files/{id}",
                    "HappyPath:GET /actuator/heapdump");

            // Bug 2 check: retryUnresolvedSeedOperations still runs even when RuntimeResourcePool is at MAX_RESOURCES (500)
            executionOrder.clear();
            RuntimeResourcePool fullPool = Mockito.mock(RuntimeResourcePool.class);
            AtomicLong obsCount = new AtomicLong(500L);
            Mockito.when(fullPool.observedResourceCount()).thenAnswer(_ -> obsCount.get());
            Mockito.when(fullPool.hasSucceededWithUnmodifiedRequest(Mockito.anyString(), Mockito.any())).thenReturn(false);
            Object origPool = ReflectionTestUtils.getField(catsMain, "runtimeResourcePool");
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", fullPool);
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 0L);
            try {
                Fuzzer coverageProducer = Mockito.mock(Fuzzer.class);
                Mockito.when(coverageProducer.skipForHttpMethods()).thenReturn(List.of());
                Mockito.when(coverageProducer.isApplicableTo(Mockito.any())).thenReturn(true);
                Mockito.when(coverageProducer.toString()).thenReturn("RemoveFields");
                Mockito.doAnswer(inv -> {
                    FuzzingData d = inv.getArgument(0);
                    executionOrder.add("RemoveFields:" + d.getMethod() + " " + d.getPath());
                    obsCount.incrementAndGet();
                    return null;
                }).when(coverageProducer).fuzz(Mockito.any());
                Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/files/{id}"));
                Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                        .thenReturn(List.of(happy, coverageProducer));

                catsMain.startFuzzing(api);

                Assertions.assertThat(executionOrder).containsExactly(
                        "HappyPath:POST /files/{id}",
                        "RemoveFields:POST /files/{id}",
                        "RemoveFields:DELETE /files/{id}",
                        "HappyPath:POST /files/{id}",
                        "HappyPath:DELETE /files/{id}");
            } finally {
                ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", origPool);
            }
        } finally {
            ReflectionTestUtils.setField(catsMain, "randomFuzzer", originalRandom);
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 0L);
            ReflectionTestUtils.setField(catsMain.stopArguments, "fillTimeBudget", false);
        }
    }

    @Test
    void shouldRunDeleteOperationsLastInEveryWaveInReversePathOrder() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> order = new ArrayList<>();
        HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
        OnlyRequiredFieldsFuzzer onlyRequired = namedFuzzer(OnlyRequiredFieldsFuzzer.class, "OnlyRequiredFields", order);
        Fuzzer removeFields = namedFuzzer(Fuzzer.class, "RemoveFields", order);
        Fuzzer customNegative = namedFuzzer(Fuzzer.class, "CustomNegative", order);
        PathItem collection = new PathItem().post(new Operation()).delete(new Operation());
        PathItem item = new PathItem().get(new Operation()).delete(new Operation());
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", collection)
                .addPathItem("/items/{id}", item));
        Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/items", "/items/{id}"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                .thenReturn(List.of(happy, onlyRequired, removeFields, customNegative));
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/items"), fuzzingData(HttpMethod.DELETE, "/items")))
                .when(fuzzingDataFactory).fromPathItem("/items", collection, api);
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/items/{id}"), fuzzingData(HttpMethod.TRACE, "/items/{id}"),
                        fuzzingData(HttpMethod.DELETE, "/items/{id}")))
                .when(fuzzingDataFactory).fromPathItem("/items/{id}", item, api);

        catsMain.startFuzzing(api);

        Assertions.assertThat(order).containsExactly(
                "HappyPath:POST /items", "OnlyRequiredFields:POST /items",
                "HappyPath:GET /items/{id}", "OnlyRequiredFields:GET /items/{id}",
                "HappyPath:TRACE /items/{id}",
                "RemoveFields:POST /items", "RemoveFields:GET /items/{id}", "RemoveFields:TRACE /items/{id}",
                "RemoveFields:DELETE /items/{id}", "RemoveFields:DELETE /items",
                "CustomNegative:POST /items", "CustomNegative:GET /items/{id}", "CustomNegative:TRACE /items/{id}",
                "CustomNegative:DELETE /items/{id}", "CustomNegative:DELETE /items",
                "HappyPath:DELETE /items/{id}", "HappyPath:DELETE /items");
    }

    @Test
    void shouldRunEveryConfiguredFuzzerPerPathWhenResourceReuseIsDisabled() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", false);
        List<String> order = new ArrayList<>();
        HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
        Fuzzer other = namedFuzzer(Fuzzer.class, "Other", order);
        try {
            PathItem logout = new PathItem().post(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/logout", logout));
            Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/logout"));
            Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(other, happy));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/logout"))).when(fuzzingDataFactory).fromPathItem("/logout", logout, api);

            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly("Other:POST /logout", "HappyPath:POST /logout");
        } finally {
            ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        }
    }

    @Test
    void shouldRunFuzzersOnDestructiveOperationsFromLeastToMostLikelyToSucceed() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> order = new ArrayList<>();
        HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
        OnlyRequiredFieldsFuzzer onlyRequired = namedFuzzer(OnlyRequiredFieldsFuzzer.class, "OnlyRequiredFields", order);
        Fuzzer header = namedFuzzer(DummyContentTypeHeadersFuzzer.class, "DummyContentTypeHeaders", order);
        Fuzzer http = namedFuzzer(HttpMethodsFuzzer.class, "HttpMethods", order);
        Fuzzer field = namedFuzzer(RemoveFieldsFuzzer.class, "RemoveFields", order);
        Fuzzer plain = namedFuzzer(Fuzzer.class, "Plain", order);

        Assertions.assertThat(FuzzerWaveExecutor.orderedBySuccessLikelihood(List.of(happy, onlyRequired, header, http, field, plain)))
                .containsExactly(field, plain, http, header, onlyRequired, happy);

        catsMain.runFirstPhaseFuzzers(List.of(fuzzingData(HttpMethod.DELETE, "/carts/{id}")),
                List.of(header, happy, http, field, onlyRequired));

        Assertions.assertThat(order).containsExactly("RemoveFields:DELETE /carts/{id}",
                "HttpMethods:DELETE /carts/{id}", "DummyContentTypeHeaders:DELETE /carts/{id}");
        catsMain.runDeferredHappyPathDeletes();
        Assertions.assertThat(order).containsExactly("RemoveFields:DELETE /carts/{id}",
                "HttpMethods:DELETE /carts/{id}", "DummyContentTypeHeaders:DELETE /carts/{id}",
                "HappyPath:DELETE /carts/{id}");
    }

    @Test
    void shouldReplayProducerOncePerWaveWhenADestructiveOperationEmptiesItsResources() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> order = new ArrayList<>();
        HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
        Fuzzer removeFields = namedFuzzer(Fuzzer.class, "RemoveFields", order);
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.hasLiveResourceFor("/items/{id}")).thenReturn(true, false);
        Object originalPool = ReflectionTestUtils.getField(catsMain, "runtimeResourcePool");
        ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", pool);
        try {
            PathItem collection = new PathItem().post(new Operation()).get(new Operation());
            PathItem item = new PathItem().get(new Operation()).delete(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", collection).addPathItem("/items/{id}", item));
            Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/items", "/items/{id}"));
            Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy, removeFields));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/items"), fuzzingData(HttpMethod.POST, "/items")))
                    .when(fuzzingDataFactory).fromPathItem("/items", collection, api);
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/items/{id}"), fuzzingData(HttpMethod.DELETE, "/items/{id}")))
                    .when(fuzzingDataFactory).fromPathItem("/items/{id}", item, api);

            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly(
                    "HappyPath:GET /items",
                    "HappyPath:GET /items", "HappyPath:POST /items", "HappyPath:GET /items/{id}",
                    "RemoveFields:GET /items", "RemoveFields:POST /items", "RemoveFields:GET /items/{id}",
                    "RemoveFields:DELETE /items/{id}", "HappyPath:POST /items",
                    "HappyPath:DELETE /items/{id}");
        } finally {
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", originalPool);
        }
    }

    @Test
    void shouldReplayCollectionGetWhenTheProducerHasNoPost() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> order = new ArrayList<>();
        HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
        Fuzzer removeFields = namedFuzzer(Fuzzer.class, "RemoveFields", order);
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.hasLiveResourceFor("/items/{id}")).thenReturn(true, false);
        Object originalPool = ReflectionTestUtils.getField(catsMain, "runtimeResourcePool");
        ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", pool);
        try {
            OpenAPI api = itemsApiWithFuzzers(List.of(happy, removeFields), new PathItem().get(new Operation()),
                    List.of(fuzzingData(HttpMethod.GET, "/items")));

            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly(
                    "HappyPath:GET /items",
                    "HappyPath:GET /items", "HappyPath:GET /items/{id}",
                    "RemoveFields:GET /items", "RemoveFields:GET /items/{id}", "RemoveFields:DELETE /items/{id}",
                    "HappyPath:GET /items", "HappyPath:DELETE /items/{id}");
        } finally {
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", originalPool);
        }
    }

    @Test
    void shouldNotReplayProducersWithoutHappyPath() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        List<String> order = new ArrayList<>();
        Fuzzer removeFields = namedFuzzer(Fuzzer.class, "RemoveFields", order);
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.hasLiveResourceFor("/items/{id}")).thenReturn(true, false);
        Mockito.when(pool.observedResourceCount()).thenReturn(0L, 1L);
        Object originalPool = ReflectionTestUtils.getField(catsMain, "runtimeResourcePool");
        ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", pool);
        try {
            OpenAPI api = itemsApiWithFuzzers(List.of(removeFields), new PathItem().post(new Operation()),
                    List.of(fuzzingData(HttpMethod.POST, "/items")));

            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly(
                    "RemoveFields:POST /items", "RemoveFields:GET /items/{id}", "RemoveFields:DELETE /items/{id}");
        } finally {
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", originalPool);
        }
    }

    @Test
    void shouldRunMultipartFuzzersOnlyOnMultipartOperations() {
        List<String> order = new ArrayList<>();
        List<Fuzzer> fuzzers = registeredFuzzers.stream()
                .filter(fuzzer -> fuzzer.getClass().getSimpleName().startsWith("Multipart"))
                .map(fuzzer -> recordingSpy(fuzzer, order))
                .collect(Collectors.toList());
        List<String> multipartNames = fuzzers.stream().map(Object::toString).toList();
        fuzzers.add(namedFuzzer(Fuzzer.class, "Control", order));
        Map<String, HttpMethod> methods = new LinkedHashMap<>();
        Map<String, String> contentTypes = new LinkedHashMap<>();
        methods.put("/json", HttpMethod.POST);
        contentTypes.put("/json", "application/json");
        methods.put("/form", HttpMethod.POST);
        contentTypes.put("/form", "application/x-www-form-urlencoded");
        methods.put("/xml", HttpMethod.POST);
        contentTypes.put("/xml", "application/xml");
        methods.put("/text", HttpMethod.POST);
        contentTypes.put("/text", "text/plain");
        methods.put("/ndjson", HttpMethod.POST);
        contentTypes.put("/ndjson", "application/x-ndjson");
        methods.put("/bodyless", HttpMethod.GET);
        contentTypes.put("/bodyless", null);
        methods.put("/upload", HttpMethod.POST);
        contentTypes.put("/upload", "multipart/form-data");
        Paths paths = new Paths();
        OpenAPI api = new OpenAPI().paths(paths);
        for (Map.Entry<String, HttpMethod> entry : methods.entrySet()) {
            String path = entry.getKey();
            PathItem item = entry.getValue() == HttpMethod.GET ? new PathItem().get(new Operation()) : new PathItem().post(new Operation());
            paths.addPathItem(path, item);
            FuzzingData data = fuzzingData(entry.getValue(), path);
            Mockito.when(data.getPayloadFormat()).thenReturn(PayloadFormat.from(contentTypes.get(path)));
            Mockito.doReturn(List.of(data)).when(fuzzingDataFactory).fromPathItem(path, item, api);
        }
        Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(new ArrayList<>(methods.keySet()));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                .thenReturn(fuzzers);

        catsMain.startFuzzing(api);

        Assertions.assertThat(multipartNames).hasSize(6);
        for (String name : multipartNames) {
            Assertions.assertThat(order).filteredOn(entry -> entry.startsWith(name + ":")).containsExactly(name + ":POST /upload");
        }
        Assertions.assertThat(order).filteredOn(entry -> entry.startsWith("Control:")).containsExactlyInAnyOrder(
                "Control:POST /json", "Control:POST /form", "Control:POST /xml", "Control:POST /text",
                "Control:POST /ndjson", "Control:GET /bodyless", "Control:POST /upload");
    }

    private Fuzzer recordingSpy(Fuzzer bean, List<String> executionOrder) {
        String name = bean.toString();
        Fuzzer fuzzer = Mockito.spy(bean);
        Mockito.doReturn(name).when(fuzzer).toString();
        Mockito.doAnswer(invocation -> {
            FuzzingData data = invocation.getArgument(0);
            executionOrder.add(name + ":" + data.getMethod() + " " + data.getPath());
            return null;
        }).when(fuzzer).fuzz(Mockito.any());
        return fuzzer;
    }

    private OpenAPI itemsApiWithFuzzers(List<Fuzzer> fuzzers, PathItem collection, List<FuzzingData> collectionData) {
        PathItem item = new PathItem().get(new Operation()).delete(new Operation());
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", collection).addPathItem("/items/{id}", item));
        Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/items", "/items/{id}"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                .thenReturn(fuzzers);
        Mockito.doReturn(collectionData).when(fuzzingDataFactory).fromPathItem("/items", collection, api);
        Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/items/{id}"), fuzzingData(HttpMethod.DELETE, "/items/{id}")))
                .when(fuzzingDataFactory).fromPathItem("/items/{id}", item, api);
        return api;
    }

    @Test
    void shouldSkipDeferredCleanupOnceTheGracePeriodExpires() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        FuzzerWaveExecutor executor = (FuzzerWaveExecutor) ReflectionTestUtils.getField(catsMain, "waveExecutor");
        List<String> order = new ArrayList<>();
        HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
        Fuzzer limitFuzzer = namedFuzzer(Fuzzer.class, "RemoveFields", order);
        Mockito.doThrow(new CatsExecutionLimitReachedException("time limit reached")).when(limitFuzzer).fuzz(Mockito.any());
        AtomicLong now = new AtomicLong();
        executor.setClock(() -> now.getAndAdd(10_000));
        try {
            PathItem item = new PathItem().post(new Operation()).delete(new Operation());
            PathItem note = new PathItem().delete(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/files/{id}", item).addPathItem("/notes/{id}", note));
            Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/files/{id}", "/notes/{id}"));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.DELETE, "/notes/{id}")))
                    .when(fuzzingDataFactory).fromPathItem("/notes/{id}", note, api);
            Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy, limitFuzzer));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/files/{id}"), fuzzingData(HttpMethod.DELETE, "/files/{id}")))
                    .when(fuzzingDataFactory).fromPathItem("/files/{id}", item, api);

            Assertions.assertThatThrownBy(() -> catsMain.startFuzzing(api)).isInstanceOf(CatsExecutionLimitReachedException.class);

            Assertions.assertThat(order).containsExactly("HappyPath:POST /files/{id}");
        } finally {
            executor.setClock(System::currentTimeMillis);
        }
    }

    @Test
    void shouldBoundCleanupGraceByFivePercentOfTheTimeBudgetAndFiveSeconds() {
        FuzzerWaveExecutor executor = (FuzzerWaveExecutor) ReflectionTestUtils.getField(catsMain, "waveExecutor");
        try {
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 0L);
            Assertions.assertThat(executor.cleanupGraceMillis()).isEqualTo(5_000);
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 60L);
            Assertions.assertThat(executor.cleanupGraceMillis()).isEqualTo(3_000);
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 600L);
            Assertions.assertThat(executor.cleanupGraceMillis()).isEqualTo(5_000);
        } finally {
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 0L);
        }
    }

    @Test
    void shouldMatchEveryWaveFuzzerNameAgainstARegisteredFirstPhaseFuzzer() {
        Set<String> allRegisteredFuzzerNames = registeredFuzzers.stream()
                .flatMap(f -> Stream.of(
                        ConsoleUtils.removeFuzzerSuffix(f.toString()).toLowerCase(Locale.ROOT),
                        f.getClass().getSimpleName().replace("Fuzzer", "").toLowerCase(Locale.ROOT)))
                .collect(Collectors.toSet());

        ProfileLoader profileLoader = new ProfileLoader();
        for (ProfileLoader.Profile profile : profileLoader.getAvailableProfilesDetails()) {
            Set<String> profileLower = profile.fuzzers().stream()
                    .map(n -> n.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            Assertions.assertThat(allRegisteredFuzzerNames)
                    .as("Profile '%s' must only reference registered fuzzers", profile.name())
                    .containsAll(profileLower);
        }

        Assertions.assertThat(allRegisteredFuzzerNames)
                .containsAll(FuzzerWaveExecutor.loadWaveFuzzers(profileLoader, "coverage"))
                .containsAll(FuzzerWaveExecutor.loadWaveFuzzers(profileLoader, "crash"));
        Assertions.assertThat(FuzzerWaveExecutor.loadWaveFuzzers(profileLoader, "coverage"))
                .contains("removefields", "numericvaluesinstringfields");
    }

    @Test
    void shouldThrowExceptionWhenNoContract() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(apiArguments, "contract", null);
        ReflectionTestUtils.setField(catsMain, "spec", spec);

        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");
        Assertions.assertThatThrownBy(() -> catsMain.run()).isInstanceOf(CommandLine.ParameterException.class).hasMessage("Missing required option --contract=<contract>");
    }

    @Test
    void shouldThrowExceptionWhenServerNotValid() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(catsMain, "spec", spec);
        ReflectionTestUtils.setField(apiArguments, "server", "server");
        ReflectionTestUtils.setField(apiArguments, "contract", null);
        Assertions.assertThatThrownBy(() -> catsMain.run()).isInstanceOf(CommandLine.ParameterException.class);
    }

    private HappyPathFuzzer recordingHappyPathFuzzer(List<String> executionOrder) {
        HappyPathFuzzer fuzzer = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(fuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(fuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(fuzzer.toString()).thenReturn("HappyPathFuzzer");
        Mockito.doAnswer(invocation -> {
            FuzzingData data = invocation.getArgument(0);
            executionOrder.add("happy-" + data.getMethod());
            return null;
        }).when(fuzzer).fuzz(Mockito.any());
        return fuzzer;
    }

    private Fuzzer recordingFuzzer(List<String> executionOrder) {
        return recordingFuzzer(executionOrder, "other");
    }

    private Fuzzer recordingFuzzer(List<String> executionOrder, String label) {
        return recordingFuzzer(Fuzzer.class, executionOrder, label);
    }

    private <T extends Fuzzer> T recordingFuzzer(Class<T> type, List<String> executionOrder, String label) {
        T fuzzer = Mockito.mock(type);
        Mockito.when(fuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(fuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(fuzzer.toString()).thenReturn(label + "Fuzzer");
        Mockito.doAnswer(invocation -> {
            FuzzingData data = invocation.getArgument(0);
            executionOrder.add(label + "-" + data.getMethod());
            return null;
        }).when(fuzzer).fuzz(Mockito.any());
        return fuzzer;
    }

    private <T extends Fuzzer> T namedFuzzer(Class<T> type, String name, List<String> executionOrder) {
        T fuzzer = Mockito.mock(type);
        Mockito.when(fuzzer.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(fuzzer.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.when(fuzzer.toString()).thenReturn(name);
        Mockito.doAnswer(invocation -> {
            FuzzingData data = invocation.getArgument(0);
            executionOrder.add(name + ":" + data.getMethod() + " " + data.getPath());
            return null;
        }).when(fuzzer).fuzz(Mockito.any());
        return fuzzer;
    }

    private FuzzingData fuzzingData(HttpMethod method, String path) {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getMethod()).thenReturn(method);
        Mockito.when(data.getPath()).thenReturn(path);
        Mockito.when(data.getContractPath()).thenReturn(path);
        Mockito.when(data.getPayload()).thenReturn("{}");
        return data;
    }

    @Test
    void shouldDeferDisruptiveOperationsUntilAfterNormalWavesWhileKeepingSafeOperationsInWaves() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", false);
        try {
            List<String> order = new ArrayList<>();
            HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
            Fuzzer removeFields = namedFuzzer(Fuzzer.class, "RemoveFields", order);

            PathItem logoutPath = new PathItem().post(new Operation());
            PathItem consolePath = new PathItem().post(new Operation());
            PathItem mePath = new PathItem().get(new Operation()).delete(new Operation());
            PathItem itemsPath = new PathItem().post(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths()
                    .addPathItem("/auth/logout", logoutPath)
                    .addPathItem("/management/organizations/DEFAULT/console", consolePath)
                    .addPathItem("/users/me", mePath)
                    .addPathItem("/items", itemsPath));

            FuzzingData consolePost = fuzzingData(HttpMethod.POST, "/management/organizations/DEFAULT/console");
            Mockito.when(consolePost.getRequestPropertyTypes())
                    .thenReturn(Map.of("maintenance#enabled", new BooleanSchema()));

            Mockito.when(filterArguments.getPathsToRun(api))
                    .thenReturn(List.of("/auth/logout", "/management/organizations/DEFAULT/console", "/users/me", "/items"));
            Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy, removeFields));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/auth/logout")))
                    .when(fuzzingDataFactory).fromPathItem("/auth/logout", logoutPath, api);
            Mockito.doReturn(List.of(consolePost))
                    .when(fuzzingDataFactory).fromPathItem("/management/organizations/DEFAULT/console", consolePath, api);
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.GET, "/users/me"), fuzzingData(HttpMethod.DELETE, "/users/me")))
                    .when(fuzzingDataFactory).fromPathItem("/users/me", mePath, api);
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/items")))
                    .when(fuzzingDataFactory).fromPathItem("/items", itemsPath, api);

            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly(
                    "HappyPath:POST /items",
                    "HappyPath:GET /users/me",
                    "RemoveFields:POST /items",
                    "RemoveFields:GET /users/me",
                    "HappyPath:POST /auth/logout",
                    "HappyPath:DELETE /users/me",
                    "HappyPath:POST /management/organizations/DEFAULT/console",
                    "RemoveFields:POST /auth/logout",
                    "RemoveFields:DELETE /users/me",
                    "RemoveFields:POST /management/organizations/DEFAULT/console");
        } finally {
            ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", true);
        }
    }

    @Test
    void shouldRespectExplicitPathsRunOrderWithoutDeferringDisruptiveOperations() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", false);
        Object savedPathsOrder = ReflectionTestUtils.getField(catsMain.filesArguments, "pathsOrder");
        try {
            List<String> order = new ArrayList<>();
            HappyPathFuzzer happy = namedFuzzer(HappyPathFuzzer.class, "HappyPath", order);
            PathItem logoutPath = new PathItem().post(new Operation());
            PathItem itemsPath = new PathItem().post(new Operation());
            OpenAPI api = new OpenAPI().paths(new Paths()
                    .addPathItem("/auth/logout", logoutPath)
                    .addPathItem("/items", itemsPath));

            ReflectionTestUtils.setField(catsMain.filesArguments, "pathsOrder", List.of("/auth/logout", "/items"));
            Mockito.when(filterArguments.getPathsToRun(api)).thenReturn(List.of("/auth/logout", "/items"));
            Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
            Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                    .thenReturn(List.of(happy));
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/auth/logout")))
                    .when(fuzzingDataFactory).fromPathItem("/auth/logout", logoutPath, api);
            Mockito.doReturn(List.of(fuzzingData(HttpMethod.POST, "/items")))
                    .when(fuzzingDataFactory).fromPathItem("/items", itemsPath, api);

            catsMain.startFuzzing(api);

            Assertions.assertThat(order).containsExactly("HappyPath:POST /auth/logout", "HappyPath:POST /items");
        } finally {
            ReflectionTestUtils.setField(catsMain.filesArguments, "pathsOrder", savedPathsOrder);
            ReflectionTestUtils.setField(processingArguments, "preseedCollectionGets", true);
        }
    }

    @Test
    void shouldRejectTuiWithDryRunOrNonPositiveResultLimit() {
        try {
            ReflectionTestUtils.setField(catsMain.reportingArguments, "tui", true);
            Mockito.when(filterArguments.isDryRun()).thenReturn(true);
            catsMain.run();
            Assertions.assertThat(catsMain.getExitCode()).isEqualTo(CommandLine.ExitCode.USAGE);

            Mockito.when(filterArguments.isDryRun()).thenReturn(false);
            ReflectionTestUtils.setField(catsMain.reportingArguments, "tuiMaxResults", 0);
            catsMain.run();
            Assertions.assertThat(catsMain.getExitCode()).isEqualTo(CommandLine.ExitCode.USAGE);
        } finally {
            ReflectionTestUtils.setField(catsMain.reportingArguments, "tui", false);
            ReflectionTestUtils.setField(catsMain.reportingArguments, "tuiMaxResults", 10_000);
            Mockito.when(filterArguments.isDryRun()).thenReturn(false);
        }
    }

    @Test
    void shouldSkipExcludedFuzzerWithoutExecutingIt() {
        FuzzerWaveExecutor executor = (FuzzerWaveExecutor) ReflectionTestUtils.getField(catsMain, "waveExecutor");
        FuzzingData skippedFuzzerData = Mockito.mock(FuzzingData.class);
        Mockito.when(skippedFuzzerData.getMethod()).thenReturn(HttpMethod.GET);
        Mockito.when(skippedFuzzerData.getPath()).thenReturn("/skip");
        Mockito.when(skippedFuzzerData.shouldSkipFuzzerForPath("SkippedFuzzer")).thenReturn(true);
        Fuzzer skippedFuzzer = namedFuzzer(Fuzzer.class, "SkippedFuzzer", new ArrayList<>());
        ReflectionTestUtils.invokeMethod(executor, "runSingleFuzzer", skippedFuzzer, skippedFuzzerData);
        Mockito.verify(skippedFuzzer, Mockito.never()).fuzz(Mockito.any());
    }

    @Test
    void shouldRequireLiveIntermediateParentUnderMatchingProducer() {
        FuzzerWaveExecutor executor = (FuzzerWaveExecutor) ReflectionTestUtils.getField(catsMain, "waveExecutor");
        RuntimeResourcePool mockPool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(mockPool.hasLiveResourceFor("/orgs/{orgId}")).thenReturn(true);
        Object origPool = ReflectionTestUtils.getField(catsMain, "runtimeResourcePool");
        ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", mockPool);
        try {
            Boolean hasIntermediate = ReflectionTestUtils.invokeMethod(executor, "hasLiveIntermediateParent",
                    "/orgs/{orgId}/items/{itemId}", "/orgs");
            Assertions.assertThat(hasIntermediate).isTrue();
            Boolean noPrefix = ReflectionTestUtils.invokeMethod(executor, "hasLiveIntermediateParent",
                    "/other/{id}", "/orgs");
            Assertions.assertThat(noPrefix).isFalse();
        } finally {
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", origPool);
        }
    }

    @Test
    void shouldRejectMissingOpenApiAndPaths() {
        OpenAPI apiWithoutPaths = new OpenAPI();
        Assertions.assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(catsMain, "checkOpenAPI", (OpenAPI) null))
                .isInstanceOf(IllegalArgumentException.class);
        Assertions.assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(catsMain, "checkOpenAPI", apiWithoutPaths))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldPrintDocumentedUnresolvedOperationAndConfiguredStopConditions() {
        OpenAPI docApi = new OpenAPI().paths(new Paths().addPathItem("/pets/{id}", new PathItem().get(new Operation())));
        catsMain.globalContext.setOpenAPI(docApi);
        RuntimeResourcePool poolWithUnresolved = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(poolWithUnresolved.unresolvedOperations()).thenReturn(List.of(
                new RuntimeResourcePool.UnresolvedOperation(
                        new RuntimeResourcePool.OperationOutcome("/pets/{id}", HttpMethod.GET, 1, 0, Map.of(404, 1)),
                        List.of(new RuntimeResourcePool.UnresolvedParameter(
                                RequestTarget.path("id"),
                                RuntimeResourcePool.UnresolvedReason.NO_VALUE_CAPTURED, null)))));
        PrettyLogger output = Mockito.mock(PrettyLogger.class);
        Object savedLogger = ReflectionTestUtils.getField(catsMain, "logger");
        Object savedVerbose = ReflectionTestUtils.getField(catsMain.reportingArguments, "verbose");
        ReflectionTestUtils.setField(catsMain, "logger", output);
        Object savedPool = ReflectionTestUtils.getField(catsMain, "runtimeResourcePool");
        ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", poolWithUnresolved);
        try {
            ReflectionTestUtils.setField(catsMain.reportingArguments, "verbose", new boolean[]{true, true, true});
            catsMain.printUnresolvedParameters();
            Mockito.verify(output).noFormat(Mockito.eq("{}"),
                    Mockito.<Object>argThat(line -> ConsoleUtils.stripAnsi(String.valueOf(line)).contains("GET /pets/{id}")));
        } finally {
            ReflectionTestUtils.setField(catsMain, "runtimeResourcePool", savedPool);
            ReflectionTestUtils.setField(catsMain.reportingArguments, "verbose", savedVerbose);
            ReflectionTestUtils.setField(catsMain, "logger", savedLogger);
        }

        try {
            ReflectionTestUtils.setField(catsMain, "logger", output);
            ReflectionTestUtils.setField(catsMain.reportingArguments, "verbose", new boolean[0]);
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 10L);
            String bannerText = captureStartupSummary(docApi);
            Assertions.assertThat(bannerText)
                    .contains("CATS")
                    .contains("paths")
                    .contains("stop=")
                    .doesNotContain("[][]");
            Mockito.verify(output, Mockito.never()).config(Mockito.anyString(), Mockito.any());

            Mockito.when(filterArguments.isLinting()).thenReturn(true);
            String lintBannerText;
            try {
                lintBannerText = captureStartupSummary(docApi);
            } finally {
                Mockito.when(filterArguments.isLinting()).thenReturn(false);
            }
            Assertions.assertThat(lintBannerText)
                    .contains("linters")
                    .doesNotContain("http://empty")
                    .doesNotContain("profile:")
                    .doesNotContain("seed:");

            ReflectionTestUtils.setField(catsMain.reportingArguments, "verbose", new boolean[]{true});
            ReflectionTestUtils.setField(catsMain.ignoreArguments, "ignoreResponseCodes", List.of("404"));
            catsMain.printStartupSummary(docApi);
            Mockito.verify(output).config(Mockito.eq("Stop conditions: time={}s (fillTimeBudget={}), maxErrors={}, maxTests={}"),
                    Mockito.contains("10"), Mockito.any(), Mockito.any(), Mockito.any());
            Mockito.verify(output).config(Mockito.eq("Ignored response codes: {}, skipReportingForIgnored: {}, skipReportingForSuccess: {}, skipReportingForWarnings: {}"),
                    Mockito.contains("404"), Mockito.any(), Mockito.any(), Mockito.any());
        } finally {
            ReflectionTestUtils.setField(catsMain, "logger", savedLogger);
            ReflectionTestUtils.setField(catsMain.reportingArguments, "verbose", savedVerbose);
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 0L);
            ReflectionTestUtils.setField(catsMain.ignoreArguments, "ignoreResponseCodes", List.of());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "FunctionalFlowFuzzer, functional flow",
            "SecurityFuzzer, security flow",
            "RandomFuzzer, random"
    })
    void shouldRenderTheSelectedRunModeInTheCompactBanner(String fuzzer, String mode) {
        OpenAPI spec = new OpenAPI().path("/items", new PathItem().get(new Operation()));
        Mockito.when(filterArguments.getSuppliedFuzzers()).thenReturn(List.of(fuzzer));
        Mockito.when(filterArguments.getPathsToRun(spec)).thenReturn(List.of("/items"));
        Object previousVerbosity = ReflectionTestUtils.getField(reportingArguments, "verbose");
        Object previousFlow = ReflectionTestUtils.getField(catsMain.filesArguments, "functionalFlowFile");
        try {
            ReflectionTestUtils.setField(reportingArguments, "verbose", new boolean[0]);
            ReflectionTestUtils.setField(catsMain.filesArguments, "functionalFlowFile", null);

            Assertions.assertThat(captureStartupSummary(spec)).contains(mode, "seed ");
        } finally {
            ReflectionTestUtils.setField(catsMain.filesArguments, "functionalFlowFile", previousFlow);
            ReflectionTestUtils.setField(reportingArguments, "verbose", previousVerbosity);
        }
    }

    private String captureStartupSummary(OpenAPI api) {
        PrintStream originalErr = System.err;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (PrintStream capturedErr = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            System.setErr(capturedErr);
            catsMain.printStartupSummary(api);
        } finally {
            System.setErr(originalErr);
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    @Test
    void shouldSeedPostAndGetBeforeUpdatesAndOtherMethods() {
        List<HttpMethod> seedOrder = new ArrayList<>(List.of(HttpMethod.TRACE, HttpMethod.HEAD,
                HttpMethod.PATCH, HttpMethod.PUT, HttpMethod.GET, HttpMethod.POST));
        seedOrder.sort(Comparator.comparingInt(method -> (Integer) ReflectionTestUtils.invokeMethod(
                FuzzerWaveExecutor.class, "seedMethodOrder", method)));
        Assertions.assertThat(seedOrder).containsExactly(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT,
                HttpMethod.PATCH, HttpMethod.HEAD, HttpMethod.TRACE);
    }

    @Test
    void shouldRecognizeBinaryResponsesAndRequiredQueryMetadata() {
        FuzzerWaveExecutor executor = (FuzzerWaveExecutor) ReflectionTestUtils.getField(catsMain, "waveExecutor");
        Operation videoOp = new Operation().responses(new ApiResponses()
                .addApiResponse("200", new ApiResponse()
                        .content(new Content()
                                .addMediaType("video/mp4", new MediaType())
                                .addMediaType("audio/mpeg", new MediaType()))));
        Assertions.assertThat((Boolean) ReflectionTestUtils.invokeMethod(executor, "isBinaryStreamOnlyResponse", videoOp)).isTrue();

        PathItem itemWithReqQuery = new PathItem().get(new Operation().addParametersItem(
                new Parameter().in("query").name("q").required(true)));
        Assertions.assertThat((Boolean) ReflectionTestUtils.invokeMethod(executor, "hasRequiredQueryParameters", itemWithReqQuery)).isTrue();
    }

    @Test
    void shouldHonorRandomFuzzerSelectionForContinuousExecution() {
        FuzzerWaveExecutor executor = (FuzzerWaveExecutor) ReflectionTestUtils.getField(catsMain, "waveExecutor");
        try {
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 10L);
            ReflectionTestUtils.setField(catsMain.stopArguments, "fillTimeBudget", false);
            Mockito.when(filterArguments.getSkipFuzzers()).thenReturn(List.of("RandomFuzzer"));
            Assertions.assertThat((Boolean) ReflectionTestUtils.invokeMethod(executor, "shouldRunContinuousRandom")).isFalse();

            Mockito.when(filterArguments.getSkipFuzzers()).thenReturn(List.of());
            Mockito.when(filterArguments.getSuppliedFuzzers()).thenReturn(List.of("RandomFuzzer"));
            Assertions.assertThat((Boolean) ReflectionTestUtils.invokeMethod(executor, "shouldRunContinuousRandom")).isTrue();
        } finally {
            ReflectionTestUtils.setField(catsMain.stopArguments, "stopAfterTimeInSec", 0L);
            Mockito.when(filterArguments.getSkipFuzzers()).thenReturn(List.of());
            Mockito.when(filterArguments.getSuppliedFuzzers()).thenReturn(List.of());
        }
    }

    @Test
    void shouldRetrySeedWaveAfterAuthBootstrap() {
        FuzzerWaveExecutor executor = (FuzzerWaveExecutor) ReflectionTestUtils.getField(catsMain, "waveExecutor");
        Assertions.assertThatCode(() -> ReflectionTestUtils.invokeMethod(executor, "retrySeedWaveAfterAuthBootstrap", List.of()))
                .doesNotThrowAnyException();
    }

}
