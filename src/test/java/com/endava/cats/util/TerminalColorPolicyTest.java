package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

@QuarkusTest
class TerminalColorPolicyTest {

    @Test
    void shouldEnableColorOnInteractiveTerminalByDefault() {
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[0], Map.of(), true)).isTrue();
    }

    @Test
    void shouldDisableColorWhenNotInteractiveTerminalByDefault() {
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[0], Map.of(), false)).isFalse();
    }

    @Test
    void shouldRespectNoColorAndForceColorEnvironmentVariables() {
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[0], Map.of("NO_COLOR", "1"), true)).isFalse();
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[0], Map.of("NO_COLOR", "0"), true)).isFalse();
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[0], Map.of("NO_COLOR", ""), true)).isTrue();
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[0], Map.of("FORCE_COLOR", "1"), false)).isTrue();
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[0], Map.of("NO_COLOR", "1", "FORCE_COLOR", "1"), true)).isFalse();
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[0], Map.of("TERM", "dumb"), true)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "--no-color,false",
            "--color=false,false",
            "--no-color=true,false",
            "--color,true",
            "--color=true,true",
            "--no-color=false,true"
    })
    void shouldLetExplicitCliFlagsOverrideEnvironmentAndTty(String flag, boolean expected) {
        Map<String, String> env = expected ? Map.of("NO_COLOR", "1") : Map.of("FORCE_COLOR", "1");

        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(new String[]{flag}, env, !expected))
                .isEqualTo(expected);
    }

    @Test
    void shouldHonorLastExplicitColorFlagAndStopAtEndOfOptionsMarker() {
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(
                new String[]{"--no-color", "--color"}, Map.of("NO_COLOR", "1"), false)).isTrue();
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(
                new String[]{"--color", "--no-color"}, Map.of("FORCE_COLOR", "1"), true)).isFalse();
        Assertions.assertThat(TerminalColorPolicy.shouldEnableColor(
                new String[]{"--", "--no-color"}, Map.of(), true)).isTrue();
    }

    @Test
    void shouldKeepOnlyTheLastExplicitColorFlagBeforeEndOfOptionsMarker() {
        Assertions.assertThat(TerminalColorPolicy.keepLastExplicitColorFlag(null)).isNull();
        Assertions.assertThat(TerminalColorPolicy.keepLastExplicitColorFlag(new String[]{"list", "-f"}))
                .containsExactly("list", "-f");
        Assertions.assertThat(TerminalColorPolicy.keepLastExplicitColorFlag(
                new String[]{"--color", "list", "--no-color", "-f", "--color=false"}))
                .containsExactly("list", "-f", "--color=false");
        Assertions.assertThat(TerminalColorPolicy.keepLastExplicitColorFlag(
                new String[]{"--no-color", "--color", "--", "--no-color", "--color"}))
                .containsExactly("--color", "--", "--no-color", "--color");
    }
}
