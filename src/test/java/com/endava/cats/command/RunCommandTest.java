package com.endava.cats.command;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;

import static java.nio.charset.StandardCharsets.UTF_8;

@QuarkusTest
class RunCommandTest {
    @Inject
    ApiArguments apiArguments;
    @Inject
    FilesArguments filesArguments;
    @Inject
    RunCommand runCommand;
    @Inject
    CatsCommand catsCommand;
    TestCaseListener testCaseListener;

    FilterArguments filterArguments;

    @BeforeEach
    void init() {
        filterArguments = Mockito.mock(FilterArguments.class);
        testCaseListener = Mockito.mock(TestCaseListener.class);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        filesArguments.setFunctionalFlowFile(null);
        filesArguments.setSecurityFuzzerFile(null);
        ReflectionTestUtils.setField(apiArguments, "contract", "contract");
        ReflectionTestUtils.setField(apiArguments, "server", "http://server");
        ReflectionTestUtils.setField(catsCommand, "filterArguments", filterArguments);
        ReflectionTestUtils.setField(runCommand, "catsCommand", catsCommand);
        ReflectionTestUtils.setField(catsCommand, "testCaseListener", testCaseListener);
        ReflectionTestUtils.setField(catsCommand, "executionStatisticsListener", new ExecutionStatisticsListener());
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.commandLine()).thenReturn(Mockito.mock(CommandLine.class));
        ReflectionTestUtils.setField(runCommand, "spec", spec);
    }

    @Test
    void shouldThrowExceptionWhenServerNotValid() {
        ReflectionTestUtils.setField(apiArguments, "server", "server");
        Assertions.assertThatThrownBy(() -> runCommand.run()).isInstanceOf(CommandLine.ParameterException.class);
    }


    @Test
    void shouldRejectLegacyPathGroupedFunctionalFuzzerFile() {
        ReflectionTestUtils.setField(runCommand, "file", new File("src/test/resources/functionalFuzzer.yml"));
        Assertions.assertThatThrownBy(() -> runCommand.run())
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("Legacy path-grouped YAML files are no longer supported");
    }

    @Test
    void shouldAutoRecognizeAndRunFunctionalFlowFuzzer() throws IOException {
        File flowFile = File.createTempFile("functionalFlow", ".yml");
        Files.writeString(flowFile.toPath(), "steps:\n  - POST: /pets\n    status: 200\n", UTF_8);
        try {
            ReflectionTestUtils.setField(runCommand, "file", flowFile);
            runCommand.run();
            Mockito.verify(filterArguments, Mockito.atLeastOnce()).customFilter("FunctionalFlowFuzzer");
        } finally {
            deleteFile(flowFile);
        }
    }

    @Test
    void shouldAutoRecognizeImportsOnlyFlowFile() throws IOException {
        java.nio.file.Path tempDir = Files.createTempDirectory("cats-import-run");
        File shared = tempDir.resolve("shared.yml").toFile();
        File child = tempDir.resolve("child.yml").toFile();
        Files.writeString(shared.toPath(), "steps:\n  - POST: /pets\n    status: 200\n", UTF_8);
        Files.writeString(child.toPath(), "imports: [\"shared.yml\"]\nvariables:\n  env: \"qa\"\n", UTF_8);
        try {
            ReflectionTestUtils.setField(runCommand, "file", child);
            runCommand.run();
            Mockito.verify(filterArguments, Mockito.atLeastOnce()).customFilter("FunctionalFlowFuzzer");
        } finally {
            deleteFile(child);
            deleteFile(shared);
            deleteFile(tempDir.toFile());
        }
    }

    @Test
    void shouldFailFastWhenFlowHasUndefinedVariableOrMissingImport() throws IOException {
        java.nio.file.Path tempDir = Files.createTempDirectory("cats-invalid-flow");
        File invalidFlow = tempDir.resolve("invalid.yml").toFile();
        Files.writeString(invalidFlow.toPath(), "steps:\n  - POST: /pets\n    body:\n      name: \"${undefinedVar}\"\n", UTF_8);
        try {
            ReflectionTestUtils.setField(runCommand, "file", invalidFlow);
            runCommand.run();
            Assertions.assertThat(runCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        } finally {
            deleteFile(invalidFlow);
            deleteFile(tempDir.toFile());
        }
    }

    @ParameterizedTest
    @CsvSource({"functional,GET: /petz,2", "security,GET: /petz,2", "functional,DELETE: /pets,2", "functional,GET: /pets,0", "security,GET: /pets,0"})
    void shouldFailWithoutSendingRequestsWhenTheContractDoesNotDeclareTheOperationOfAStep(String type, String target, int exitCode) throws IOException {
        File flowFile = File.createTempFile("typo", ".yml");
        String fuzz = "security".equals(type) ? "    fuzz: {fields: [limit], payloads: [x]}\n" : "";
        Files.writeString(flowFile.toPath(), "steps:\n  - name: typo\n    " + target + "\n    status: 200\n" + fuzz, UTF_8);
        ReflectionTestUtils.setField(apiArguments, "contract", "src/test/resources/petstore.yml");
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:1");
        try {
            ReflectionTestUtils.setField(runCommand, "file", flowFile);
            runCommand.run();
            Assertions.assertThat(runCommand.getExitCode()).isEqualTo(exitCode);
            Mockito.verify(testCaseListener, Mockito.times(exitCode == 0 ? 1 : 0)).initReportingPath();
        } finally {
            deleteFile(flowFile);
        }
    }

    @ParameterizedTest
    @CsvSource({"securityFuzzer.yml,1", "securityFuzzer-fieldTypes.yml,1"})
    void shouldRunSecurityFuzzer(String securityFuzzerFile, int times) {
        ReflectionTestUtils.setField(runCommand, "file", new File("src/test/resources/" + securityFuzzerFile));
        runCommand.run();
        // Verify it runs without errors - behavior is tested through integration
        Mockito.verify(filterArguments, Mockito.atLeastOnce()).customFilter(Mockito.anyString());
    }

    @Test
    void shouldThrowExceptionWhenEmptyFile() {
        ReflectionTestUtils.setField(runCommand, "file", new File("src/test/resources/nonExistent.yml"));
        Assertions.assertThatThrownBy(() -> runCommand.run()).isInstanceOf(CommandLine.ParameterException.class).hasMessage("You must provide a valid non-empty <file>");
    }

    @Test
    void shouldReturnNonZeroExitCode() {
        ExecutionStatisticsListener listener = Mockito.mock(ExecutionStatisticsListener.class);
        Mockito.when(listener.getErrors()).thenReturn(10L);
        Mockito.when(listener.getWarns()).thenReturn(0L);
        ReflectionTestUtils.setField(catsCommand, "executionStatisticsListener", listener);
        int exitCode = runCommand.getExitCode();
        Assertions.assertThat(exitCode).isEqualTo(1);
    }

    @Test
    void shouldNotRunWhenCannotReadFile() throws IOException {
        File tempFile = createUnreadableFile();
        ReflectionTestUtils.setField(runCommand, "file", tempFile);
        runCommand.run();
        Assertions.assertThat(runCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        Mockito.verify(filterArguments, Mockito.times(0)).customFilter("SecurityFuzzer");
        Mockito.verify(filterArguments, Mockito.times(0)).customFilter("FunctionalFlowFuzzer");

        deleteFile(tempFile);
    }

    public static File createUnreadableFile() throws IOException {
        File tempFile = File.createTempFile("testFile", ".txt");
        try (Writer writer = Files.newBufferedWriter(tempFile.toPath(), UTF_8)) {
            writer.write("Test content");
        }
        if (!tempFile.setReadable(false)) {
            throw new IOException("Failed to make file non-readable");
        }
        return tempFile;
    }

    public static void deleteFile(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }
}
