package com.endava.cats.command;

import com.endava.cats.logging.PrettyLogger;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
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

import java.nio.file.Path;

@QuarkusTest
class StatsCommandTest {

    private StatsCommand statsCommand;

    @BeforeEach
    void setup() {
        statsCommand = new StatsCommand();
    }

    @Test
    void shouldRunStats() {
        StatsCommand statsCommandSpy = Mockito.spy(statsCommand);
        CommandLine commandLine = new CommandLine(statsCommandSpy);
        commandLine.execute("--contract", "src/test/resources/openapi.yml");
        Mockito.verify(statsCommandSpy, Mockito.times(1)).displayText(Mockito.any());
        commandLine.execute("--contract", "src/test/resources/openapi.yml", "-j");
        Mockito.verify(statsCommandSpy, Mockito.times(1)).displayJson(Mockito.any());
    }

    @Test
    void shouldEmitNumericPathAndOperationSizesInJson() {
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(statsCommand, "logger", logger);

        int exitCode = new CommandLine(statsCommand).execute("--contract", "src/test/resources/openapi.yml", "-j");

        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(logger).noFormat(jsonCaptor.capture());
        JsonObject parsed = JsonParser.parseString(jsonCaptor.getValue()).getAsJsonObject();
        Assertions.assertThat(parsed.get("pathSize").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(parsed.get("operationSize").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(parsed.get("pathSize").getAsInt()).isPositive();
        Assertions.assertThat(parsed.get("operationSize").getAsInt()).isPositive();
    }

    @Test
    void shouldReturnARuntimeErrorWhenTheContractCannotBeRead(@TempDir Path tempDir) {
        int exitCode = new CommandLine(statsCommand).execute("--contract", tempDir.resolve("missing.yml").toString());

        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @ParameterizedTest
    @CsvSource({"PATHS, operation", "OPERATIONS, path"})
    void shouldShowOnlyRequestedScopeCountAlongsideDetailedComponents(String skipped, String visibleCount) {
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(statsCommand, "logger", logger);
        int exitCode = new CommandLine(statsCommand).execute("--contract", "src/test/resources/openapi.yml",
                "--detailed", "--skip", skipped + ",TITLE,VERSION,OPENAPI_VERSION");

        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
        Mockito.verify(logger).noFormat(Mockito.matches("[0-9,]+ " + visibleCount + "s?"));
        Mockito.verify(logger, Mockito.atLeastOnce()).noFormat(Mockito.eq("  {}  {}  {}"), Mockito.contains("schemas"),
                Mockito.anyString(), Mockito.anyString());
    }
}
