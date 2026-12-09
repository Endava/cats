package com.endava.cats.logging;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;
import org.slf4j.Logger;
import org.slf4j.MDC;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Set;

@QuarkusTest
class PrettyLoggerTest {

    @BeforeEach
    @AfterEach
    void resetLoggingState() {
        PrettyLogger.enableLevels(PrettyLevel.values());
        PrettyLogger.enableColors();
    }

    @Test
    void shouldToggleLevelsAndIgnoreEmptyOrNullArguments() {
        PrettyLogger.enableLevels(PrettyLevel.ERROR, PrettyLevel.SUCCESS);

        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.ERROR)).isTrue();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.SUCCESS)).isTrue();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.INFO)).isFalse();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(null)).isFalse();

        PrettyLogger.enableLevels();
        PrettyLogger.enableLevels((PrettyLevel[]) null);
        PrettyLogger.disableLevels();
        PrettyLogger.disableLevels((PrettyLevel[]) null);

        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.ERROR)).isTrue();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.INFO)).isFalse();

        PrettyLogger.disableLevels(PrettyLevel.SUCCESS);
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.SUCCESS)).isFalse();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.ERROR)).isTrue();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.INFO)).isFalse();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.WARNING)).isFalse();

        PrettyLogger.enableLevels(PrettyLevel.values());
        PrettyLogger.disableLevels(PrettyLevel.INFO);
        PrettyLogger.disableLevels(PrettyLevel.WARNING);
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.INFO)).isFalse();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.WARNING)).isFalse();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.ERROR)).isTrue();

        PrettyLogger.disableLevels(PrettyLevel.values());
        for (PrettyLevel level : PrettyLevel.values()) {
            Assertions.assertThat(PrettyLogger.isLevelEnabled(level)).isFalse();
        }
    }

    @Test
    void shouldApplyColorTogglesDynamicallyToAlreadyCreatedLoggers() {
        Logger mockSlf4j = Mockito.mock(Logger.class);
        Mockito.when(mockSlf4j.isEnabledForLevel(Mockito.any())).thenReturn(true);
        PrettyLogger slf4jLogger = new Slf4jPrettyLogger(mockSlf4j);
        ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
        PrettyLogger consoleLogger = new ConsolePrettyLogger(
                () -> new PrintStream(outBuffer, true, StandardCharsets.UTF_8),
                () -> new PrintStream(errBuffer, true, StandardCharsets.UTF_8));

        PrettyLogger.enableColors();
        Assertions.assertThat(PrettyLogger.isColorEnabled()).isTrue();
        slf4jLogger.info("colored {}", 1);
        consoleLogger.info("colored {}", 1);

        PrettyLogger.disableColors();
        Assertions.assertThat(PrettyLogger.isColorEnabled()).isFalse();
        slf4jLogger.info("plain {}", 2);
        consoleLogger.info("plain {}", 2);

        Mockito.verify(mockSlf4j).info("\u001B[1;34mℹ\u001B[0m colored {}", new Object[]{1});
        Mockito.verify(mockSlf4j).info("ℹ plain {}", new Object[]{2});

        String consoleOutput = outBuffer.toString(StandardCharsets.UTF_8);
        Assertions.assertThat(consoleOutput)
                .contains("\u001B[1;34mℹ\u001B[0m colored 1")
                .contains("ℹ plain 2");
        Assertions.assertThat(errBuffer.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void shouldIsolateScopedConfigOverridesWithoutMutatingGlobalState() {
        PrettyLogger.enableLevels(PrettyLevel.INFO);
        PrettyLogger.enableColors();

        PrettyLogConfig.Snapshot scoped = new PrettyLogConfig.Snapshot(Set.of(PrettyLevel.FATAL), false);

        String scopedResult = PrettyLogConfig.callWithScopedConfig(scoped, () -> {
            Assertions.assertThat(PrettyLogger.isColorEnabled()).isFalse();
            Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.FATAL)).isTrue();
            Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.INFO)).isFalse();
            return "scoped-ok";
        });

        Assertions.assertThat(scopedResult).isEqualTo("scoped-ok");
        Assertions.assertThat(PrettyLogger.isColorEnabled()).isTrue();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.INFO)).isTrue();
        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.FATAL)).isFalse();

        PrettyLogConfig.withScopedConfig(new PrettyLogConfig.Snapshot(EnumSet.noneOf(PrettyLevel.class), false), () ->
                Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.INFO)).isFalse());

        Assertions.assertThat(PrettyLogger.isLevelEnabled(PrettyLevel.INFO)).isTrue();
    }

    @Test
    void shouldRouteConsoleLoggerStreamsAndAlwaysEmitNoFormatWhenMuted() {
        ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
        PrettyLogger consoleLogger = new ConsolePrettyLogger(
                () -> new PrintStream(outBuffer, true, StandardCharsets.UTF_8),
                () -> new PrintStream(errBuffer, true, StandardCharsets.UTF_8));
        PrettyLogger.disableColors();

        consoleLogger.info("hello {}", "cats");
        consoleLogger.config("mode={}", "fast");
        consoleLogger.warn("careful {}", "now");
        consoleLogger.error("boom {}", 500);
        consoleLogger.fatal("crash", new IllegalStateException("disk full"));

        PrettyLogger.disableLevels(PrettyLevel.values());
        consoleLogger.info("suppressed info");
        consoleLogger.warn("suppressed warn");
        consoleLogger.error("suppressed error");
        consoleLogger.noFormat("{\"status\":\"{}\"}", "ok");

        String stdout = outBuffer.toString(StandardCharsets.UTF_8);
        String stderr = errBuffer.toString(StandardCharsets.UTF_8);

        Assertions.assertThat(stdout)
                .contains("ℹ hello cats")
                .contains("· mode=fast")
                .contains("{\"status\":\"ok\"}")
                .doesNotContain("suppressed info")
                .doesNotContain("careful now")
                .doesNotContain("boom 500");

        Assertions.assertThat(stderr)
                .contains("⚠ careful now")
                .contains("✖ boom 500")
                .contains("✖ crash: java.lang.IllegalStateException: disk full")
                .doesNotContain("suppressed warn")
                .doesNotContain("suppressed error");
    }

    @Test
    void shouldDelegateSlf4jLevelsFilteringPrefixAndThrowable() {
        Logger mockSlf4j = Mockito.mock(Logger.class);
        Mockito.when(mockSlf4j.isEnabledForLevel(Mockito.any())).thenReturn(true);
        PrettyLogger logger = new Slf4jPrettyLogger(mockSlf4j);
        PrettyLogger.disableColors();

        RuntimeException cause = new RuntimeException("bad input");
        logger.trace("t {}", 1);
        logger.debug("d {}", 2);
        logger.info("i {}", 3);
        logger.note("n");
        logger.config("c");
        logger.timer("tm");
        logger.start("st");
        logger.stop("sp");
        logger.complete("cp");
        logger.star("sr");
        logger.fav("fv");
        logger.success("ok");
        logger.skip("sk");
        logger.warn("w1");
        logger.warning("w2");
        logger.error("err", cause);
        logger.fatal("fat {}", "now", cause);
        logger.noFormat("raw {}", "json");

        Mockito.verify(mockSlf4j).trace("· t {}", new Object[]{1});
        Mockito.verify(mockSlf4j).debug("◦ d {}", new Object[]{2});
        Mockito.verify(mockSlf4j).info("ℹ i {}", new Object[]{3});
        Mockito.verify(mockSlf4j).info("· n", new Object[0]);
        Mockito.verify(mockSlf4j).info("· c", new Object[0]);
        Mockito.verify(mockSlf4j).info("◦ tm", new Object[0]);
        Mockito.verify(mockSlf4j).info("▶ st", new Object[0]);
        Mockito.verify(mockSlf4j).info("■ sp", new Object[0]);
        Mockito.verify(mockSlf4j).info("✔ cp", new Object[0]);
        Mockito.verify(mockSlf4j).info("★ sr", new Object[0]);
        Mockito.verify(mockSlf4j).info("◆ fv", new Object[0]);
        Mockito.verify(mockSlf4j).info("✔ ok", new Object[0]);
        Mockito.verify(mockSlf4j).info("» sk", new Object[0]);
        Mockito.verify(mockSlf4j).warn("⚠ w1", new Object[0]);
        Mockito.verify(mockSlf4j).warn("⚠ w2", new Object[0]);
        Mockito.verify(mockSlf4j).error("✖ err", new Object[]{cause});
        Mockito.verify(mockSlf4j).error("✖ fat {}", new Object[]{"now", cause});
        Mockito.verify(mockSlf4j).info("raw {}", new Object[]{"json"});

        Mockito.reset(mockSlf4j);
        Mockito.when(mockSlf4j.isEnabledForLevel(Mockito.any())).thenReturn(true);
        PrettyLogger.enableLevels(PrettyLevel.FATAL);
        logger.info("filtered out");
        logger.fatal("kept");

        Mockito.verify(mockSlf4j, Mockito.never()).info(Mockito.anyString(), Mockito.any(Object[].class));
        Mockito.verify(mockSlf4j).error("✖ kept", new Object[0]);

        Mockito.reset(mockSlf4j);
        Mockito.when(mockSlf4j.isEnabledForLevel(Mockito.any())).thenReturn(false);
        PrettyLogger.enableLevels(PrettyLevel.values());
        logger.debug("slf4j disabled {}", "value");

        Mockito.verify(mockSlf4j, Mockito.never()).debug(Mockito.anyString(), Mockito.any(Object[].class));
    }

    @Test
    void shouldCreateExpectedLoggerInstancesFromFactoryAndSupportMockito() {
        PrettyLogger slf4jLogger = PrettyLoggerFactory.getLogger(PrettyLoggerTest.class);
        PrettyLogger consoleLogger1 = PrettyLoggerFactory.getConsoleLogger();
        PrettyLogger consoleLogger2 = PrettyLoggerFactory.getConsoleLogger();

        Assertions.assertThat(slf4jLogger).isInstanceOf(Slf4jPrettyLogger.class);
        Assertions.assertThat(consoleLogger1).isInstanceOf(ConsolePrettyLogger.class).isSameAs(consoleLogger2);

        PrettyLogger mockLogger = Mockito.mock(PrettyLogger.class);
        PrettyLogger spyLogger = Mockito.spy(PrettyLogger.class);
        emitMockCheck(mockLogger, spyLogger);

        Mockito.verify(mockLogger).info("mocked");
        Mockito.verify(spyLogger).noFormat("spied");
    }

    private static void emitMockCheck(PrettyLogger mockTarget, PrettyLogger spyTarget) {
        mockTarget.info("mocked");
        spyTarget.noFormat("spied");
    }

    @Test
    void shouldRespectDynamicSystemStreamsInSingletonConsoleLogger() {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream outBuffer = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuffer = new ByteArrayOutputStream();
        PrettyLogger.disableColors();

        try (PrintStream outStream = new PrintStream(outBuffer, true, StandardCharsets.UTF_8);
             PrintStream errStream = new PrintStream(errBuffer, true, StandardCharsets.UTF_8)) {
            System.setOut(outStream);
            System.setErr(errStream);

            PrettyLogger console = PrettyLoggerFactory.getConsoleLogger();
            console.noFormat("stdout-line");
            console.error("stderr-line");
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }

        Assertions.assertThat(outBuffer.toString(StandardCharsets.UTF_8)).contains("stdout-line");
        Assertions.assertThat(errBuffer.toString(StandardCharsets.UTF_8)).contains("✖ stderr-line");
    }

    @Test
    void shouldFormatMdcTestContextAndDebugClassSourceWithoutEmptyBrackets() {
        Logger mockSlf4j = Mockito.mock(Logger.class);
        Mockito.when(mockSlf4j.isEnabledForLevel(Mockito.any())).thenReturn(true);
        Mockito.when(mockSlf4j.getName()).thenReturn("com.endava.cats.io.ServiceCaller");
        PrettyLogger logger = new Slf4jPrettyLogger(mockSlf4j);
        PrettyLogger.disableColors();

        try {
            MDC.clear();
            logger.info("outside");
            logger.debug("raw debug");

            MDC.put("fuzzer", "DCTH");
            logger.start("starting fuzzer");

            MDC.put("id", "42");
            logger.info("inside test");
            logger.debug("inside debug");
            logger.noFormat("plain summary");
        } finally {
            MDC.clear();
        }

        Mockito.verify(mockSlf4j).info("ℹ outside", new Object[0]);
        Mockito.verify(mockSlf4j).debug("◦ ServiceCaller · raw debug", new Object[0]);
        Mockito.verify(mockSlf4j).info("DCTH   ▶ starting fuzzer", new Object[0]);
        Mockito.verify(mockSlf4j).info("#42   DCTH   ℹ inside test", new Object[0]);
        Mockito.verify(mockSlf4j).debug("#42   DCTH   ◦ ServiceCaller · inside debug", new Object[0]);
        Mockito.verify(mockSlf4j).info("plain summary", new Object[0]);
    }

    @ParameterizedTest
    @EnumSource(PrettyLevel.class)
    void shouldFormatPrefixConsistentlyForEveryPrettyLevel(PrettyLevel level) {
        Assertions.assertThat(level.slf4jLevel()).isNotNull();
        if (level == PrettyLevel.NONE) {
            Assertions.assertThat(level.formatPrefix(true)).isEmpty();
            Assertions.assertThat(level.formatPrefix(false)).isEmpty();
        } else {
            Assertions.assertThat(level.symbol()).isNotEmpty().hasSize(1);
            Assertions.assertThat(level.ansiColorCode()).isNotEmpty();
            Assertions.assertThat(level.formatPrefix(true))
                    .startsWith("\u001B[" + level.ansiColorCode() + "m")
                    .contains(level.symbol())
                    .endsWith("\u001B[0m ");
            Assertions.assertThat(level.formatPrefix(false))
                    .isEqualTo(level.symbol() + " ")
                    .doesNotContain("\u001B[");
        }
    }
}
