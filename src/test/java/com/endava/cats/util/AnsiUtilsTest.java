package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.fusesource.jansi.Ansi;
import org.junit.jupiter.api.Test;

@QuarkusTest
class AnsiUtilsTest {
    @Test
    void shouldRenderBoldBlueAndBrightBlueDistinctlyAndAllowPlainOutput() {
        boolean enabled = Ansi.isEnabled();
        try {
            Ansi.setEnabled(true);
            String blue = AnsiUtils.boldBlue("Blue");
            String brightBlue = AnsiUtils.boldBrightBlue("Blue");

            Assertions.assertThat(blue).contains("\u001B[1;34m");
            Assertions.assertThat(brightBlue).contains("\u001B[1;94m");
            Assertions.assertThat(ConsoleUtils.stripAnsi(blue)).isEqualTo("Blue");
            Assertions.assertThat(ConsoleUtils.stripAnsi(brightBlue)).isEqualTo("Blue");

            Ansi.setEnabled(false);
            Assertions.assertThat(AnsiUtils.boldBlue("Blue")).isEqualTo("Blue");
            Assertions.assertThat(AnsiUtils.boldBrightBlue("Blue")).isEqualTo("Blue");
        } finally {
            Ansi.setEnabled(enabled);
        }
    }

    @Test
    void shouldRenderBadgesInverseWhenColoredAndBracketedWhenPlain() {
        boolean enabled = Ansi.isEnabled();
        try {
            Ansi.setEnabled(true);
            String badge = AnsiUtils.badge("FAIL", Ansi.Color.RED);
            Assertions.assertThat(badge).contains("\u001B[1;30;41m FAIL ");
            Assertions.assertThat(ConsoleUtils.stripAnsi(badge)).isEqualTo(" FAIL ");

            Ansi.setEnabled(false);
            Assertions.assertThat(AnsiUtils.badge("FAIL", Ansi.Color.RED)).isEqualTo("[FAIL]");
        } finally {
            Ansi.setEnabled(enabled);
        }
    }
}
