package com.endava.cats.util;

import com.endava.cats.logging.PrettyLevel;
import com.endava.cats.logging.PrettyLogger;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.helpers.MessageFormatter;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.util.ArrayList;
import java.util.List;

@QuarkusTest
class CatsParamExceptionHandlerTest {

    @Test
    void shouldHandleException() {
        CatsParamExceptionHandler exceptionHandler = new CatsParamExceptionHandler();
        int exitCode = exceptionHandler.handleParseException(new CommandLine.ParameterException(Mockito.mock(CommandLine.class), "test"), null);
        Assertions.assertThat(exitCode).isEqualTo(CommandLine.ExitCode.USAGE);
    }

    @Test
    void shouldPointToTheFailingSubcommandHelpAndSuggestCloseMatches() {
        CommandLine root = new CommandLine(new Root());
        List<String> lines = new ArrayList<>();
        CatsParamExceptionHandler handler = capturingHandler(lines);
        root.setParameterExceptionHandler(handler);

        int exitCode = root.execute("list", "-H", "Authorization=secret-token", "--pat");

        Assertions.assertThat(exitCode).isEqualTo(CommandLine.ExitCode.USAGE);
        Assertions.assertThat(lines).anyMatch(line -> line.contains("Unknown option: '--pat'"))
                .anyMatch(line -> line.startsWith("Did you mean") && line.contains("--path"))
                .contains("See cats list --help for the full list of arguments")
                .noneMatch(line -> line.contains("secret-token"));
    }

    @Test
    void shouldFallBackToRootHelpWhenTheCommandIsUnknown() {
        List<String> lines = new ArrayList<>();

        capturingHandler(lines).handleParseException(new CommandLine.ParameterException(Mockito.mock(CommandLine.class), "Missing --contract"), new String[0]);

        Assertions.assertThat(lines).containsExactly("Missing --contract", "See cats --help for the full list of arguments");
    }

    private static CatsParamExceptionHandler capturingHandler(List<String> lines) {
        CatsParamExceptionHandler handler = new CatsParamExceptionHandler();
        PrettyLogger capturing = new PrettyLogger() {
            @Override
            protected void log(PrettyLevel level, String message, Object... params) {
                lines.add(ConsoleUtils.stripAnsi(MessageFormatter.arrayFormat(message, params).getMessage()));
            }
        };
        ReflectionTestUtils.setField(handler, "logger", capturing);
        return handler;
    }

    @CommandLine.Command(name = "cats", subcommands = ListSub.class)
    static class Root implements Runnable {
        @Override
        public void run() {
            // no-op
        }
    }

    @CommandLine.Command(name = "list")
    static class ListSub implements Runnable {
        @CommandLine.Option(names = "--path")
        String path;

        @CommandLine.Option(names = "-H")
        String header;

        @Override
        public void run() {
            // no-op
        }
    }
}
