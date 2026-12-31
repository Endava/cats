package com.endava.cats.dsl.impl;


import com.endava.cats.dsl.api.Parser;
import com.endava.cats.exception.CatsException;
import com.endava.cats.logging.PrettyLogger;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.stream.Stream;

@QuarkusTest
class AuthScriptProviderParserTest {
    private AuthScriptProviderParser authScriptProviderParser;

    private PrettyLogger prettyLogger;

    @BeforeEach
    void setup() {
        authScriptProviderParser = new AuthScriptProviderParser();
        prettyLogger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(authScriptProviderParser, "logger", prettyLogger);
    }

    @Test
    void shouldThrowIOExceptionWhenScriptNotProvided() {
        Map<String, String> context = Map.of();
        Assertions.assertThatThrownBy(() -> authScriptProviderParser.parse(null, context)).isInstanceOf(CatsException.class);
    }

    @Test
    void shouldNotRunScriptDuringDryRun() {
        Map<String, String> context = Map.of(Parser.AUTH_SCRIPT, "/script/that/must/not/run", Parser.DRY_RUN, "true");
        Assertions.assertThat(authScriptProviderParser.parse("auth_script", context)).isEqualTo("auth_script");
    }

    @Test
    void shouldRunScriptButDontRefresh() {
        Map<String, String> context = Map.of(Parser.AUTH_SCRIPT, "hostname");
        Assertions.assertThat(authScriptProviderParser.parse(null, context)).isNotBlank();
        authScriptProviderParser.parse(null, context);
        Mockito.verify(prettyLogger, Mockito.times(0)).debug("Refresh interval passed.");
        Mockito.verify(prettyLogger, Mockito.times(1)).note("Running script {} to get credentials", "hostname");
    }

    @Test
    void shouldRefreshOnInterval() {
        Map<String, String> context = Map.of(Parser.AUTH_SCRIPT, "hostname", Parser.AUTH_REFRESH, "3600");

        Assertions.assertThat(authScriptProviderParser.parse(null, context)).isNotBlank();
        Assertions.assertThat(authScriptProviderParser.parse(null, context)).isNotBlank();
        Mockito.verify(prettyLogger, Mockito.times(0)).debug("Refresh interval passed.");
        Mockito.verify(prettyLogger, Mockito.times(1)).note("Running script {} to get credentials", "hostname");

        long expired = Instant.now().minus(2, ChronoUnit.HOURS).toEpochMilli();
        ReflectionTestUtils.setField(authScriptProviderParser, "t0", expired);
        Assertions.assertThat(authScriptProviderParser.parse(null, context)).isNotBlank();
        Mockito.verify(prettyLogger, Mockito.times(1)).debug("Refresh interval passed.");
        Mockito.verify(prettyLogger, Mockito.times(2)).note("Running script {} to get credentials", "hostname");
    }

    @Test
    void shouldHandleNullContextAndStopScriptProcessTree() {
        Assertions.assertThatThrownBy(() -> authScriptProviderParser.parse("expr", null))
                .isInstanceOf(CatsException.class);

        Process process = Mockito.mock(Process.class);
        ProcessHandle child = Mockito.mock(ProcessHandle.class);
        Mockito.when(process.descendants()).thenReturn(Stream.of(child));
        ReflectionTestUtils.invokeMethod(AuthScriptProviderParser.class, "stopScript", process);
        Mockito.verify(child).destroyForcibly();
        Mockito.verify(process).destroyForcibly();
    }
}
