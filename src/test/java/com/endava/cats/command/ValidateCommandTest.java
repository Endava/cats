package com.endava.cats.command;

import com.endava.cats.command.model.ValidContractEntry;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class ValidateCommandTest {

    private static final Path GITEA_CONTRACT = Path.of("src/test/resources/gitea-swagger2.json");

    private ValidateCommand validateCommand;

    @BeforeEach
    void setup() {
        validateCommand = new ValidateCommand();
    }

    @Test
    void shouldRunValidateWithValidContract() {
        ValidateCommand validateCommandSpy = Mockito.spy(validateCommand);
        CommandLine commandLine = new CommandLine(validateCommandSpy);
        commandLine.execute("--contract", "src/test/resources/openapi.yml");
        Mockito.verify(validateCommandSpy, Mockito.times(1)).displayText(ArgumentMatchers.argThat(validContractEntry ->
                validContractEntry.valid() && validContractEntry.reasons().getFirst().equalsIgnoreCase("valid")));
        commandLine.execute("--contract", "src/test/resources/openapi.yml", "-j");
        Mockito.verify(validateCommandSpy, Mockito.times(1)).displayJson(Mockito.any());
    }

    @Test
    void shouldBeInvalidWhenException() {
        ValidateCommand validateCommandSpy = Mockito.spy(validateCommand);
        CommandLine commandLine = new CommandLine(validateCommandSpy);
        int exitCode = commandLine.execute("--contract", "src/test/resources/notExistent.yml");
        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        Mockito.verify(validateCommandSpy, Mockito.times(1)).displayText(ArgumentMatchers.argThat(validContractEntry ->
                !validContractEntry.valid() && validContractEntry.reasons().getFirst().contains("NoSuchFileException")));
    }

    @ParameterizedTest
    @CsvSource({
            "gitea-swagger2.json,V20",
            "issue127.json,V20",
            "1password.yaml,V30",
            "issue_180.yml,V31"
    })
    void shouldValidateSupportedContractVersions(String fixture, String version) {
        ValidateCommand spy = Mockito.spy(validateCommand);
        int exitCode = new CommandLine(spy).execute("--contract", "src/test/resources/" + fixture, "-j");
        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
        Mockito.verify(spy).displayJson(new ValidContractEntry(true, version, List.of("valid")));
    }

    @Test
    void shouldRejectSwagger2WithUnresolvedReference(@TempDir Path tempDir) throws IOException {
        String source = Files.readString(GITEA_CONTRACT).replace("#/definitions/ServerVersion", "#/definitions/Missing");
        Path contract = Files.writeString(tempDir.resolve("broken-swagger.json"), source);
        ValidateCommand spy = Mockito.spy(validateCommand);
        int exitCode = new CommandLine(spy).execute("--contract", contract.toString(), "-j");
        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.FINDINGS);
        Mockito.verify(spy).displayJson(ArgumentMatchers.argThat(entry ->
                !entry.valid() && entry.reasons().stream().anyMatch(reason -> reason.contains("Missing"))));
    }

    @ParameterizedTest
    @CsvSource({
            "description: Added by overlay,0",
            "extensions: {custom: true},1"
    })
    void shouldValidateSwagger2WithOverlay(String update, int expectedExit, @TempDir Path tempDir) throws IOException {
        Path overlay = Files.writeString(tempDir.resolve("overlay.yml"), """
                overlay: 1.0.0
                info:
                  title: Gitea validation overlay
                  version: 1.0.0
                actions:
                  - target: $.info
                    update:
                      %s
                """.formatted(update));
        int exitCode = new CommandLine(validateCommand).execute("--contract", GITEA_CONTRACT.toString(),
                "--overlay", overlay.toString(), "-j");
        Assertions.assertThat(exitCode).isEqualTo(expectedExit);
    }

    @Test
    void shouldRejectInvalidDependencyTrackSwagger2() {
        ValidateCommand validateCommandSpy = Mockito.spy(validateCommand);
        CommandLine commandLine = new CommandLine(validateCommandSpy);
        commandLine.execute("--contract", "src/test/resources/issue77.json", "--detailed");
        Mockito.verify(validateCommandSpy, Mockito.times(1)).displayText(ArgumentMatchers.argThat(validContractEntry ->
                !validContractEntry.valid() && validContractEntry.reasons().getFirst().contains("attribute paths.'/authentication/token'(post).[grant_type].schema is unexpected")
                        && validContractEntry.reasons().size() == 11));
        Mockito.verify(validateCommandSpy, Mockito.times(1)).displayReasonLine(Mockito.any(ValidContractEntry.class));
    }

    @ParameterizedTest
    @CsvSource({"true,1", "false,0"})
    void shouldBeInvalidWhenContractInvalid(boolean detailed, int times) {
        ValidateCommand validateCommandSpy = Mockito.spy(validateCommand);
        CommandLine commandLine = new CommandLine(validateCommandSpy);
        int exitCode = commandLine.execute("--contract", "src/test/resources/petstore.yml", "--detailed=" + detailed);
        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.FINDINGS);
        Mockito.verify(validateCommandSpy, Mockito.times(1)).displayText(ArgumentMatchers.argThat(validContractEntry ->
                !validContractEntry.valid() && validContractEntry.reasons().getFirst().contains("attribute paths.'/pets-batch'(post).operationId is repeated")));
        Mockito.verify(validateCommandSpy, Mockito.times(times)).displayReasonLine(Mockito.any(ValidContractEntry.class));
    }

    @Test
    void shouldHandleStrictOverlayUsageErrorDetailedValidTextAndSpecificationNames(@TempDir Path tempDir) throws IOException {
        Path unmatchedOverlay = Files.writeString(tempDir.resolve("strict-overlay.yml"), """
                overlay: 1.0.0
                info:
                  title: Strict unmatched
                  version: 1.0.0
                actions:
                  - target: $.doesNotExist
                    update:
                      description: never matches
                """);
        int usageExit = new CommandLine(new ValidateCommand()).execute(
                "--contract", "src/test/resources/openapi.yml",
                "--overlay", unmatchedOverlay.toString(),
                "--strictOverlay");
        Assertions.assertThat(usageExit).isEqualTo(CatsExitCode.USAGE);

        ValidateCommand detailedValid = new ValidateCommand();
        int okExit = new CommandLine(detailedValid).execute(
                "--contract", "src/test/resources/issue_180.yml", "--detailed");
        Assertions.assertThat(okExit).isEqualTo(CatsExitCode.OK);
        Assertions.assertThat(detailedValid.getExitCode()).isEqualTo(CatsExitCode.OK);

        ValidateCommand v2Text = new ValidateCommand();
        Assertions.assertThat(new CommandLine(v2Text).execute("--contract", GITEA_CONTRACT.toString())).isEqualTo(CatsExitCode.OK);

        ValidateCommand defaultVersionDisplay = new ValidateCommand();
        defaultVersionDisplay.displayText(new ValidContractEntry(true, "N/A", List.of("valid")));
    }
}
