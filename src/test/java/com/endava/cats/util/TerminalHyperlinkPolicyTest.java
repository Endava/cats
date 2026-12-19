package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

@QuarkusTest
class TerminalHyperlinkPolicyTest {

    @ParameterizedTest
    @CsvSource({
            "TERM_PROGRAM,iTerm.app,true",
            "TERM_PROGRAM,WezTerm,true",
            "TERM_PROGRAM,vscode,true",
            "TERM_PROGRAM,ghostty,true",
            "TERM_PROGRAM,Apple_Terminal,false",
            "WT_SESSION,abc,true",
            "KITTY_WINDOW_ID,1,true",
            "VTE_VERSION,6003,true",
            "VTE_VERSION,4600,false",
            "VTE_VERSION,garbage,false",
            "TERM,xterm-kitty,true",
            "TERM,xterm-256color,false"
    })
    void shouldDetectHyperlinkCapableTerminals(String variable, String value, boolean expected) {
        Assertions.assertThat(TerminalHyperlinkPolicy.isSupported(Map.of(variable, value))).isEqualTo(expected);
    }

    @Test
    void shouldHonourForceHyperlinkOverride() {
        Assertions.assertThat(TerminalHyperlinkPolicy.isSupported(Map.of("FORCE_HYPERLINK", "1"))).isTrue();
        Assertions.assertThat(TerminalHyperlinkPolicy.isSupported(Map.of("FORCE_HYPERLINK", "0", "TERM_PROGRAM", "iTerm.app"))).isFalse();
        Assertions.assertThat(TerminalHyperlinkPolicy.isSupported(Map.of("FORCE_HYPERLINK", " ", "TERM_PROGRAM", "iTerm.app"))).isTrue();
    }

    @Test
    void shouldDisableHyperlinksForDumbTerminalsMultiplexersAndMissingEnvironment() {
        Assertions.assertThat(TerminalHyperlinkPolicy.isSupported(Map.of("TERM", "dumb", "TERM_PROGRAM", "iTerm.app"))).isFalse();
        Assertions.assertThat(TerminalHyperlinkPolicy.isSupported(Map.of("TMUX", "/tmp/tmux", "TERM_PROGRAM", "iTerm.app"))).isFalse();
        Assertions.assertThat(TerminalHyperlinkPolicy.isSupported(Map.of())).isFalse();
        Assertions.assertThat(TerminalHyperlinkPolicy.isSupported(null)).isFalse();
    }
}
