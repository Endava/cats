package com.endava.cats.command;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.factory.FuzzingDataFactory;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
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
import picocli.CommandLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

@QuarkusTest
class GenerateCommandTest {

    private GenerateCommand generateCommand;

    @Inject
    FuzzingDataFactory fuzzingDataFactory;

    @Inject
    CatsGlobalContext catsGlobalContext;

    @Inject
    ProcessingArguments processingArguments;

    @BeforeEach
    void init() {
        generateCommand = new GenerateCommand(fuzzingDataFactory, catsGlobalContext, processingArguments);
    }

    @ParameterizedTest
    @CsvSource({"--path", "--contract"})
    void shouldCheckRequiredArguments(String option) {
        CommandLine commandLine = new CommandLine(generateCommand);
        Assertions.assertThat(commandLine.getCommandSpec().findOption(option).required()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"--pretty", "--httpMethod", "--limit", "--verbose"})
    void shouldCheckNotRequiredArguments(String option) {
        CommandLine commandLine = new CommandLine(generateCommand);
        Assertions.assertThat(commandLine.getCommandSpec().findOption(option).required()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void shouldRunWhenContractAndPath(String pretty) {
        GenerateCommand generateCommandSpy = Mockito.spy(generateCommand);
        CommandLine commandLine = new CommandLine(generateCommandSpy);
        commandLine.execute("--contract", "src/test/resources/openapi.yml", "--path", "/pet", "--pretty=" + pretty);
        String expected = "{\"photoUrls\":[\"P5PwcLZvlk\",\"oj6R4ofp4cwK4\"],\"name\":\"doggie\",\"id\":5,\"category\":{\"name\":\"X3lQg\",\"id\":9},\"tags\":[{\"name\":\"AuhKH6\",\"id\":7},{\"name\":\"2fS2xnF\",\"id\":2}],\"status\":\"available\"}";

        ArgumentCaptor<List<String>> argumentCaptor = ArgumentCaptor.forClass(List.class);

        Mockito.verify(generateCommandSpy).printResult(argumentCaptor.capture());
        List<String> actual = argumentCaptor.getValue();

        Assertions.assertThat(actual).hasSize(1);

        JsonObject jsonObject1 = new Gson().fromJson(expected, JsonObject.class);
        JsonObject jsonObject2 = new Gson().fromJson(actual.getFirst(), JsonObject.class);

        // Compare keys
        Set<String> keys1 = jsonObject1.keySet();
        Set<String> keys2 = jsonObject2.keySet();
        Assertions.assertThat(keys1).isEqualTo(keys2);
    }

    @ParameterizedTest
    @CsvSource({"GET, qb", "POST, b"})
    void shouldGenerateStringsMatchingAllOfPatterns(String method, String field) {
        GenerateCommand command = Mockito.spy(generateCommand);
        int exitCode = new CommandLine(command).execute("-c", "src/test/resources/allof-string-patterns.yml",
                "-p", "/items", "-X", method, "--seed", "42");
        Assertions.assertThat(exitCode).isZero();

        ArgumentCaptor<List<String>> payloads = ArgumentCaptor.forClass(List.class);
        Mockito.verify(command).printResult(payloads.capture());
        Assertions.assertThat(payloads.getValue()).singleElement().satisfies(payload -> {
            JsonObject json = JsonParser.parseString(payload).getAsJsonObject();
            Assertions.assertThat(json.has(field)).isTrue();
            Assertions.assertThat(json.get(field).getAsString()).matches("^[a-z]*$").matches("^[^0-9]*$");
            if (method.equals("POST")) {
                Assertions.assertThat(json.get(field).getAsString().length()).isLessThanOrEqualTo(20);
                Assertions.assertThat(json.get("typed").getAsString()).isEqualTo("cats");
                Assertions.assertThat(json.get("fragments").getAsString()).isEqualTo("cats");
            }
        });
    }

    @ParameterizedTest
    @CsvSource({"not_existent", "src/test/resources/empty.yml", "src/test/resources/no-paths.yml"})
    void shouldThrowExceptionWhenContractIssues(String contract) {
        CommandLine commandLine = new CommandLine(generateCommand);
        commandLine.execute("--contract", contract, "--path", "/pet", "-vv");
        Assertions.assertThat(generateCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @Test
    void shouldReturnUsageErrorWhenContractDefinesNoOperations() {
        CommandLine commandLine = new CommandLine(generateCommand);
        int exitCode = commandLine.execute("-c", "src/test/resources/empty-paths.yml", "-p", "/users/{userId}");

        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.USAGE);
    }

    @Test
    void shouldSupportRepeatableVerboseFlagsAndRejectLegacyDebugFlag() {
        CommandLine commandLine = new CommandLine(generateCommand);
        Assertions.assertThat(commandLine.getCommandSpec().findOption("--debug")).isNull();
        Assertions.assertThat(commandLine.getCommandSpec().findOption("-D")).isNull();
        int exitCode = commandLine.execute("-c", "src/test/resources/allof-string-patterns.yml",
                "-p", "/inline-string", "-X", "POST", "--seed", "42", "-v");
        Assertions.assertThat(exitCode).isZero();
    }

    @Test
    void shouldGenerateOnlyTheRequestedMediaType(@TempDir Path tempDir) throws IOException {
        Path contract = tempDir.resolve("media-types.yml");
        Files.writeString(contract, """
                openapi: 3.0.3
                info: { title: Media types, version: 1.0.0 }
                paths:
                  /items:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema: { type: object, properties: { ordinary: { type: string, example: value } } }
                          application/vnd.example+json:
                            schema: { type: object, properties: { custom: { type: string, example: value } } }
                      responses:
                        '200': { description: OK }
                """);
        GenerateCommand command = Mockito.spy(generateCommand);
        int exitCode = new CommandLine(command).execute("-c", contract.toString(), "-p", "/items",
                "--contentType", "application/vnd.example+json");

        Assertions.assertThat(exitCode).isZero();
        Mockito.verify(command).printResult(List.of("{\"custom\":\"value\"}"));
    }

    @Test
    void shouldGeneratePayloadForInlineAllOfRequestBody() {
        GenerateCommand command = Mockito.spy(generateCommand);
        int exitCode = new CommandLine(command).execute("-c", "src/test/resources/allof-string-patterns.yml",
                "-p", "/inline-string", "-X", "POST", "--seed", "42");

        Assertions.assertThat(exitCode).isZero();
        ArgumentCaptor<List<String>> payloads = ArgumentCaptor.forClass(List.class);
        Mockito.verify(command).printResult(payloads.capture());
        Assertions.assertThat(payloads.getValue()).containsExactly("\"cats\"");
    }

    @Test
    void shouldGenerateAllValidInlineStringAlternatives() {
        GenerateCommand command = Mockito.spy(generateCommand);
        int exitCode = new CommandLine(command).execute("-c", "src/test/resources/allof-string-patterns.yml",
                "-p", "/inline-string-choice", "-X", "POST", "--seed", "42");

        Assertions.assertThat(exitCode).isZero();
        ArgumentCaptor<List<String>> payloads = ArgumentCaptor.forClass(List.class);
        Mockito.verify(command).printResult(payloads.capture());
        Assertions.assertThat(payloads.getValue()).containsExactly("\"apple\"", "\"banana\"");
    }

    @Test
    void shouldPreserveSeededSelectionForDisjointTypedAlternatives() {
        GenerateCommand command = Mockito.spy(generateCommand);
        int exitCode = new CommandLine(command).execute("-c", "src/test/resources/allof-string-patterns.yml",
                "-p", "/typed-string-choice", "-X", "POST", "--seed", "3");

        Assertions.assertThat(exitCode).isZero();
        ArgumentCaptor<List<String>> payloads = ArgumentCaptor.forClass(List.class);
        Mockito.verify(command).printResult(payloads.capture());
        Assertions.assertThat(payloads.getValue()).containsExactly("\"apple\"", "\"blueberry\"");
    }

    @ParameterizedTest
    @CsvSource({"typed-number, 5", "typed-string, EJHPHO"})
    void shouldPreserveValidSeededScalarsFromTypedAllOfBranches(String path, String value) {
        GenerateCommand command = Mockito.spy(generateCommand);
        int exitCode = new CommandLine(command).execute("-c", "src/test/resources/allof-string-patterns.yml",
                "-p", "/" + path, "-X", "POST", "--seed", "3");

        Assertions.assertThat(exitCode).isZero();
        ArgumentCaptor<List<String>> payloads = ArgumentCaptor.forClass(List.class);
        Mockito.verify(command).printResult(payloads.capture());
        Assertions.assertThat(payloads.getValue()).singleElement().satisfies(payload ->
                Assertions.assertThat(JsonParser.parseString(payload).getAsJsonObject().get("value").getAsString()).isEqualTo(value));
    }

    @Test
    void shouldGeneratePayloadForInlineObjectAllOfRequestBody() {
        GenerateCommand command = Mockito.spy(generateCommand);
        int exitCode = new CommandLine(command).execute("-c", "src/test/resources/allof-string-patterns.yml",
                "-p", "/inline-object-allof", "-X", "POST", "--seed", "42");

        Assertions.assertThat(exitCode).isZero();
        ArgumentCaptor<List<String>> payloads = ArgumentCaptor.forClass(List.class);
        Mockito.verify(command).printResult(payloads.capture());
        Assertions.assertThat(payloads.getValue()).singleElement().satisfies(payload ->
                Assertions.assertThat(JsonParser.parseString(payload))
                        .isEqualTo(JsonParser.parseString("{\"name\":\"cats\",\"count\":7}")));
    }
}
