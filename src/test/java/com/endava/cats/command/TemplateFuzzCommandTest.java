package com.endava.cats.command;

import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.IgnoreArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.QualityGateArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.args.UserArguments;
import com.endava.cats.dsl.api.Parser;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.CatsExecutionLimitReachedException;
import com.endava.cats.fuzzer.special.TemplateFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class TemplateFuzzCommandTest {

    @Inject
    TemplateFuzzCommand templateFuzzCommand;
    MatchArguments matchArguments;
    @Inject
    UserArguments userArguments;
    @Inject
    TestCaseListener testCaseListener;
    @Inject
    ExecutionStatisticsListener executionStatisticsListener;
    @Inject
    QualityGateArguments qualityGateArguments;
    TemplateFuzzer templateFuzzer;
    StopArguments stopArguments;
    IgnoreArguments ignoreArguments;

    @BeforeEach
    void setup() {
        templateFuzzer = Mockito.mock(TemplateFuzzer.class);
        ReflectionTestUtils.setField(templateFuzzCommand, "templateFuzzer", templateFuzzer);
        matchArguments = Mockito.mock(MatchArguments.class);
        ReflectionTestUtils.setField(templateFuzzCommand, "matchArguments", matchArguments);
        stopArguments = Mockito.mock(StopArguments.class);
        ReflectionTestUtils.setField(templateFuzzCommand, "stopArguments", stopArguments);
        ignoreArguments = Mockito.mock(IgnoreArguments.class);
        ReflectionTestUtils.setField(templateFuzzCommand, "ignoreArguments", ignoreArguments);
        resetQualityGateArguments();
        ReflectionTestUtils.setField(templateFuzzCommand, "qualityGateArguments", qualityGateArguments);
        ReflectionTestUtils.setField(templateFuzzCommand, "testCaseListener", testCaseListener);
        ReflectionTestUtils.setField(templateFuzzCommand, "executionStatisticsListener", executionStatisticsListener);
        Mockito.when(matchArguments.isAnyMatchArgumentSupplied()).thenReturn(true);
    }

    private void resetQualityGateArguments() {
        ReflectionTestUtils.setField(qualityGateArguments, "failOn", null);
        ReflectionTestUtils.setField(qualityGateArguments, "qualityGate", null);
        qualityGateArguments.setBaseline(null);
        qualityGateArguments.setFailOnNewWarnings(false);
        qualityGateArguments.setFailOnNewVariants(false);
        qualityGateArguments.setFailOnNotComparable(false);
        qualityGateArguments.setBaselineRegressionDetected(null);
    }

    @Test
    void shouldNotRunWhenDataNotSuppliedAndPost() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(templateFuzzCommand, "spec", spec);
        Assertions.assertThatThrownBy(() -> templateFuzzCommand.run()).isInstanceOf(CommandLine.ParameterException.class).hasMessage("Missing required option --data=<data>");
    }

    @Test
    void shouldRejectTuiInsteadOfSilentlySuppressingTemplateOutput() {
        TemplateFuzzCommand command = new TemplateFuzzCommand();
        ReportingArguments arguments = Mockito.mock(ReportingArguments.class);
        CommandLine.Model.CommandSpec commandSpec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(arguments.isTui()).thenReturn(true);
        Mockito.when(commandSpec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(command, "reportingArguments", arguments);
        ReflectionTestUtils.setField(command, "spec", commandSpec);

        Assertions.assertThatThrownBy(command::run)
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("not supported by the template command");
    }

    @Test
    void shouldReturnSoftwareExitCodeWhenReportGenerationFails() {
        TemplateFuzzCommand command = new TemplateFuzzCommand();
        ReportingArguments arguments = Mockito.mock(ReportingArguments.class);
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        ExecutionSummary failed = new ExecutionSummary(
                0, 0, 0, 0, 0, 0, 0, 0, Map.of(), Map.of(), true, "",
                RunOutcome.failed("Report generation failed: disk full"));
        Mockito.when(listener.endSession()).thenReturn(failed);
        ReflectionTestUtils.setField(command, "reportingArguments", arguments);
        ReflectionTestUtils.setField(command, "testCaseListener", listener);
        ReflectionTestUtils.setField(command, "executionStatisticsListener", Mockito.mock(ExecutionStatisticsListener.class));

        ReflectionTestUtils.invokeMethod(command, "completeLifecycle", "/pets", false);

        Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @Test
    void shouldFinalizeFuzzerAndSessionWhenTemplateExecutionFails() {
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        ExecutionStatisticsListener statistics = Mockito.mock(ExecutionStatisticsListener.class);
        ExecutionSummary completed = new ExecutionSummary(
                0, 0, 0, 0, 0, 0, 0, 0, Map.of(), Map.of(), true, "", RunOutcome.completed());
        Mockito.when(listener.endSession()).thenReturn(completed);
        Mockito.doThrow(new IllegalStateException("template execution failed"))
                .when(templateFuzzer).fuzz(Mockito.any());
        ReflectionTestUtils.setField(templateFuzzCommand, "testCaseListener", listener);
        ReflectionTestUtils.setField(templateFuzzCommand, "executionStatisticsListener", statistics);
        templateFuzzCommand.data = "{\"field\":\"value\"}";
        templateFuzzCommand.url = "http://localhost";

        Assertions.assertThatThrownBy(templateFuzzCommand::run)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("template execution failed");

        Mockito.verify(listener).afterFuzz("http://localhost");
        Mockito.verify(listener).endSession();
        Mockito.verify(statistics).markFailed("java.lang.IllegalStateException: template execution failed");
    }

    @Test
    void shouldRunWithCommandLineData() {
        templateFuzzCommand.data = "{\"field\":\"value\"}";
        templateFuzzCommand.url = "localhost";
        templateFuzzCommand.run();
        Mockito.verify(templateFuzzer, Mockito.times(1)).fuzz(Mockito.any());
    }

    @Test
    void shouldKeepExplicitTargetFieldsInsteadOfSelectingEveryFieldInTheTemplate() {
        Set<String> previousTargets = templateFuzzCommand.targetFields;
        try {
            templateFuzzCommand.targetFields = Set.of("selected");
            templateFuzzCommand.url = "https://example.test/items";
            templateFuzzCommand.httpMethod = HttpMethod.POST;
            templateFuzzCommand.data = "{\"selected\":1,\"other\":2}";

            templateFuzzCommand.run();

            ArgumentCaptor<FuzzingData> data = ArgumentCaptor.forClass(FuzzingData.class);
            Mockito.verify(templateFuzzer).fuzz(data.capture());
            Assertions.assertThat(data.getValue().getTargetFields()).containsExactly("selected");
        } finally {
            templateFuzzCommand.targetFields = previousTargets;
        }
    }

    @Test
    void shouldResolveEmbeddedVariablesInTemplateHeaders() {
        AuthArguments authArguments = Mockito.mock(AuthArguments.class);
        Mockito.when(authArguments.getDynamicVariablesContext()).thenReturn(Map.of("token", "token-123"));
        ReflectionTestUtils.setField(templateFuzzCommand, "authArguments", authArguments);
        templateFuzzCommand.headers = Map.of("Authorization", "Bearer ${token}");

        Set<CatsHeader> resolvedHeaders = ReflectionTestUtils.invokeMethod(templateFuzzCommand, "getHeaders");

        Assertions.assertThat(resolvedHeaders)
                .singleElement()
                .extracting(CatsHeader::getValue)
                .isEqualTo("Bearer token-123");
    }

    @Test
    void shouldMergeHeadersFromTemplateOptionsAndTheHeaderFile(@TempDir Path tempDir) throws Exception {
        Path headerFile = Files.writeString(tempDir.resolve("headers.yml"), """
                all:
                  X-Source: from-file
                  X-Override: from-file
                """);
        TemplateFuzzCommand command = new TemplateFuzzCommand();
        ReflectionTestUtils.setField(command, "filesArguments", new FilesArguments());
        ReflectionTestUtils.setField(command, "headersFile", headerFile.toFile());
        AuthArguments authArguments = Mockito.mock(AuthArguments.class);
        Mockito.when(authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        ReflectionTestUtils.setField(command, "authArguments", authArguments);
        command.headers = Map.of("X-Override", "from-option", "X-Keep", "from-option");
        command.url = "https://example.test/items";
        command.httpMethod = HttpMethod.GET;

        Set<CatsHeader> headers = ReflectionTestUtils.invokeMethod(command, "getHeaders");

        Assertions.assertThat(headers).extracting(CatsHeader::getName, CatsHeader::getValue)
                .containsExactlyInAnyOrder(Assertions.tuple("X-Source", "from-file"),
                        Assertions.tuple("X-Override", "from-file"), Assertions.tuple("X-Keep", "from-option"));
    }

    @Test
    void shouldNotRunAuthScriptWhenResolvingDryRunTemplateHeaders() {
        AuthArguments authArguments = Mockito.mock(AuthArguments.class);
        Mockito.when(authArguments.getDynamicVariablesContext()).thenReturn(Map.of(
                Parser.AUTH_SCRIPT, "/script/that/must/not/run", Parser.AUTH_REFRESH, "0", Parser.DRY_RUN, "true"));
        ReflectionTestUtils.setField(templateFuzzCommand, "authArguments", authArguments);
        templateFuzzCommand.headers = Map.of("Authorization", "auth_script");

        Set<CatsHeader> resolvedHeaders = ReflectionTestUtils.invokeMethod(templateFuzzCommand, "getHeaders");

        Assertions.assertThat(resolvedHeaders).singleElement().extracting(CatsHeader::getValue).isEqualTo("auth_script");
    }

    @Test
    void shouldRunWhenGetAndNoData() {
        templateFuzzCommand.data = null;
        templateFuzzCommand.httpMethod = HttpMethod.GET;
        templateFuzzCommand.url = "localhost/FUZZ";
        templateFuzzCommand.run();
        Mockito.verify(templateFuzzer, Mockito.times(1)).fuzz(Mockito.any());
    }

    @Test
    void shouldRunWithFileData() {
        templateFuzzCommand.data = "@src/test/resources/data.json";
        templateFuzzCommand.url = "localhost";

        templateFuzzCommand.run();
        Mockito.verify(templateFuzzer, Mockito.times(1)).fuzz(Mockito.any());
    }

    @Test
    void shouldNotRunWithInvalidFileData() {
        templateFuzzCommand.data = "@src/test/resources/dict_non_real.txt";
        templateFuzzCommand.run();
        Mockito.verifyNoInteractions(templateFuzzer);
        Assertions.assertThat(templateFuzzCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @Test
    void shouldThrowExceptionWhenNoTargetFieldAndNoFuzzAndMethodGet() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(templateFuzzCommand, "spec", spec);
        templateFuzzCommand.data = "@src/test/resources/data.json";
        Mockito.when(matchArguments.isAnyMatchArgumentSupplied()).thenReturn(true);
        templateFuzzCommand.httpMethod = HttpMethod.GET;
        templateFuzzCommand.url = "localhost";

        Assertions.assertThatThrownBy(() -> templateFuzzCommand.run()).isInstanceOf(CommandLine.ParameterException.class).hasMessage("You must provide either --targetFields or the FUZZ keyword");
    }

    @Test
    void shouldRunWhenFuzzKeywordInPath() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(templateFuzzCommand, "spec", spec);
        templateFuzzCommand.data = "@src/test/resources/data.json";
        Mockito.when(matchArguments.isAnyMatchArgumentSupplied()).thenReturn(true);
        templateFuzzCommand.httpMethod = HttpMethod.GET;
        templateFuzzCommand.url = "http://localhost/FUZZ";
        templateFuzzCommand.run();
        Mockito.verify(templateFuzzer, Mockito.times(1)).fuzz(Mockito.any());
    }


    @Test
    void shouldRunWhenFuzzKeywordInPayload() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(templateFuzzCommand, "spec", spec);
        templateFuzzCommand.data = """
                {"field": "value", "anotherField": "FUZZ"}
                """;
        Mockito.when(matchArguments.isAnyMatchArgumentSupplied()).thenReturn(true);
        templateFuzzCommand.url = "http://localhost";
        templateFuzzCommand.run();
        Mockito.verify(templateFuzzer, Mockito.times(1)).fuzz(Mockito.any());
    }

    @Test
    void shouldThrowExceptionWhenNoMatchOrIgnoreArgumentSupplied() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(templateFuzzCommand, "spec", spec);
        templateFuzzCommand.data = "@src/test/resources/data.json";
        Mockito.when(matchArguments.isAnyMatchArgumentSupplied()).thenReturn(false);
        Mockito.when(ignoreArguments.isAnyIgnoreArgumentSupplied()).thenReturn(false);

        Assertions.assertThatThrownBy(() -> templateFuzzCommand.run()).isInstanceOf(CommandLine.ParameterException.class).hasMessage("At least one --matchXXX or --ignoreXXX argument is required");
    }

    @ParameterizedTest
    @CsvSource({"true, false", "false, true", "true, true"})
    void shouldNotThrowExceptionWhenArgumentsSupplied(boolean match, boolean ignore) {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(templateFuzzCommand, "spec", spec);
        templateFuzzCommand.data = "@src/test/resources/data.json";
        Mockito.when(matchArguments.isAnyMatchArgumentSupplied()).thenReturn(match);
        Mockito.when(ignoreArguments.isAnyIgnoreArgumentSupplied()).thenReturn(ignore);
        templateFuzzCommand.url = "http://localhost";

        templateFuzzCommand.run();
        Mockito.verify(templateFuzzer, Mockito.times(1)).fuzz(Mockito.any());
    }

    @Test
    void shouldThrowExceptionWhenRandomAndNoStopArgumentSupplied() {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(templateFuzzCommand, "spec", spec);
        templateFuzzCommand.data = "@src/test/resources/data.json";
        Mockito.when(stopArguments.isAnyStopConditionProvided()).thenReturn(false);
        templateFuzzCommand.setRandom(true);

        Assertions.assertThatThrownBy(() -> templateFuzzCommand.run()).isInstanceOf(CommandLine.ParameterException.class).hasMessage("When running in continuous fuzzing mode, at least one --stopXXX argument must be provided");
    }

    @Test
    void shouldHandleLimitReachedCancelledAndCompleteLifecycleExceptions() {
        templateFuzzCommand.setRandom(false);
        templateFuzzCommand.data = "{\"field\":\"value\"}";
        templateFuzzCommand.url = "http://localhost";

        Mockito.doThrow(new CatsExecutionLimitReachedException("max tests"))
                .when(templateFuzzer).fuzz(Mockito.any());
        templateFuzzCommand.run();
        Assertions.assertThat(templateFuzzCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);

        Mockito.doThrow(Mockito.mock(CatsExecutionCancelledException.class))
                .when(templateFuzzer).fuzz(Mockito.any());
        templateFuzzCommand.run();
        Assertions.assertThat(templateFuzzCommand.getExitCode()).isEqualTo(130);

        TemplateFuzzCommand cmd = new TemplateFuzzCommand();
        ReportingArguments repArgs = Mockito.mock(ReportingArguments.class);
        TestCaseListener tcl = Mockito.mock(TestCaseListener.class);
        ExecutionStatisticsListener stats = Mockito.mock(ExecutionStatisticsListener.class);
        Mockito.doThrow(new IllegalStateException("afterFuzz boom")).when(tcl).afterFuzz(Mockito.any());
        Mockito.doThrow(new IllegalStateException("endSession boom")).when(tcl).endSession();
        ReflectionTestUtils.setField(cmd, "reportingArguments", repArgs);
        ReflectionTestUtils.setField(cmd, "testCaseListener", tcl);
        ReflectionTestUtils.setField(cmd, "executionStatisticsListener", stats);

        ReflectionTestUtils.invokeMethod(cmd, "completeLifecycle", "/pets", true);
        Assertions.assertThat(cmd.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @Test
    void shouldExitWithFindingsWhenDefaultQualityGateFailsOnError() {
        templateFuzzCommand.setRandom(false);
        templateFuzzCommand.data = "{\"field\":\"value\"}";
        templateFuzzCommand.url = "http://localhost";
        Mockito.doAnswer(invocation -> {
            executionStatisticsListener.increaseErrors("/pets");
            return null;
        }).when(templateFuzzer).fuzz(Mockito.any());

        templateFuzzCommand.run();

        Assertions.assertThat(templateFuzzCommand.getExitCode()).isEqualTo(CatsExitCode.FINDINGS);
    }

    @ParameterizedTest
    @CsvSource({
            "errors<3, , 2, 0, 0",
            "errors<3, , 3, 0, 1",
            ", warn, 0, 1, 1",
            ", error, 0, 1, 0"
    })
    void shouldEvaluateCustomQualityGateAndFailOnThresholds(String qualityGate, String failOn, int errors, int warns, int expectedExitCode) {
        ReflectionTestUtils.setField(qualityGateArguments, "qualityGate", qualityGate);
        ReflectionTestUtils.setField(qualityGateArguments, "failOn", failOn);
        templateFuzzCommand.setRandom(false);
        templateFuzzCommand.data = "{\"field\":\"value\"}";
        templateFuzzCommand.url = "http://localhost";
        Mockito.doAnswer(invocation -> {
            for (int i = 0; i < errors; i++) {
                executionStatisticsListener.increaseErrors("/pets");
            }
            for (int i = 0; i < warns; i++) {
                executionStatisticsListener.increaseWarns("/pets");
            }
            return null;
        }).when(templateFuzzer).fuzz(Mockito.any());

        try {
            templateFuzzCommand.run();
            Assertions.assertThat(templateFuzzCommand.getExitCode()).isEqualTo(expectedExitCode);
        } finally {
            resetQualityGateArguments();
        }
    }

    @Test
    void shouldReturnUsageExitCodeOnBaselineUsageErrorEvenWhenErrorsRecorded() {
        TemplateFuzzCommand command = new TemplateFuzzCommand();
        ReportingArguments arguments = Mockito.mock(ReportingArguments.class);
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        ExecutionStatisticsListener stats = Mockito.mock(ExecutionStatisticsListener.class);
        ExecutionSummary summary = new ExecutionSummary(
                1, 1, 0, 0, 0, 0, 0, 0, Map.of(), Map.of(), false, "errors=0", RunOutcome.completed());
        Mockito.when(listener.endSession()).thenReturn(summary);
        Mockito.when(listener.isBaselineUsageError()).thenReturn(true);
        Mockito.when(stats.getErrors()).thenReturn(1L);
        ReflectionTestUtils.setField(command, "reportingArguments", arguments);
        ReflectionTestUtils.setField(command, "testCaseListener", listener);
        ReflectionTestUtils.setField(command, "executionStatisticsListener", stats);
        ReflectionTestUtils.setField(command, "qualityGateArguments", new QualityGateArguments());

        ReflectionTestUtils.invokeMethod(command, "completeLifecycle", "/pets", false);

        Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.USAGE);
    }

    @Test
    void shouldEmitTheRuntimeExitCodeInTheJsonSummaryWhenReportFinalizationFails() {
        TemplateFuzzCommand command = new TemplateFuzzCommand();
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        ExecutionSummary summary = new ExecutionSummary(
                0, 0, 0, 0, 0, 0, 0, 0, Map.of(), Map.of(), false, "", RunOutcome.failed("report write failed"));
        Mockito.when(listener.endSession()).thenReturn(summary);
        ReportingArguments options = new ReportingArguments();
        ReflectionTestUtils.setField(options, "jsonOutput", true);
        ReflectionTestUtils.setField(command, "reportingArguments", options);
        ReflectionTestUtils.setField(command, "testCaseListener", listener);

        PrettyLogger console = Mockito.mock(PrettyLogger.class);
        try (var factory = Mockito.mockStatic(PrettyLoggerFactory.class)) {
            factory.when(PrettyLoggerFactory::getConsoleLogger).thenReturn(console);
            command.completeLifecycle("/pets", false);
        }

        Assertions.assertThat(command.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        ArgumentCaptor<String> output = ArgumentCaptor.forClass(String.class);
        Mockito.verify(console).noFormat(output.capture());
        var json = JsonParser.parseString(output.getValue()).getAsJsonObject();
        Assertions.assertThat(json.get("exitCode").getAsInt()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        Assertions.assertThat(json.get("status").getAsString()).isEqualTo("FAILED");
    }

    @Test
    void shouldAcceptResponseStatusFieldOptionForwardToProcessingArgumentsAndRestoreAfterRun() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        processingArguments.setResponseStatusField("original.code");
        ReflectionTestUtils.setField(templateFuzzCommand, "processingArguments", processingArguments);

        new CommandLine(templateFuzzCommand).parseArgs(
                "--data", "{\"field\":\"value\"}",
                "--responseStatusField=result.providerCode",
                "http://localhost/items");

        String[] observedDuringFuzz = new String[1];
        Mockito.doAnswer(_ -> {
            observedDuringFuzz[0] = processingArguments.getResponseStatusField();
            return null;
        }).when(templateFuzzer).fuzz(Mockito.any());

        try {
            templateFuzzCommand.run();
        } finally {
            templateFuzzCommand.responseStatusField = null;
        }

        Assertions.assertThat(observedDuringFuzz[0]).isEqualTo("result.providerCode");
        Assertions.assertThat(processingArguments.getResponseStatusField()).isEqualTo("original.code");
    }
}
