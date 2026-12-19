package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.fusesource.jansi.Ansi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class ConsoleStyleUtilsTest {
    private static final String ESC = "\u001B";
    private boolean previouslyEnabled;

    @BeforeEach
    void enableColors() {
        previouslyEnabled = Ansi.isEnabled();
        Ansi.setEnabled(true);
    }

    @AfterEach
    void restoreColors() {
        Ansi.setEnabled(previouslyEnabled);
    }

    @ParameterizedTest
    @CsvSource({
            "GET,[94mGET",
            "post,[32mPOST",
            "PUT,[33mPUT",
            "PATCH,[35mPATCH",
            "DELETE,[31mDELETE",
            "HEAD,[2mHEAD"
    })
    void shouldColorHttpMethodsBySwaggerConvention(String method, String expectedPrefix) {
        Assertions.assertThat(ConsoleStyleUtils.httpMethod(method)).startsWith(ESC + expectedPrefix);
    }

    @Test
    void shouldLeaveUnknownMethodsAndBlankValuesUntouched() {
        Assertions.assertThat(ConsoleStyleUtils.httpMethod("FETCH")).isEqualTo("FETCH");
        Assertions.assertThat(ConsoleStyleUtils.httpMethod(null)).isEmpty();
        Assertions.assertThat(ConsoleStyleUtils.httpMethod(" ")).isEqualTo(" ");
    }

    @Test
    void shouldPadMethodsToVisibleWidth() {
        String padded = ConsoleStyleUtils.httpMethod("GET", 6);

        Assertions.assertThat(ConsoleUtils.stripAnsi(padded)).isEqualTo("GET   ");
        Assertions.assertThat(ConsoleUtils.visibleLength(ConsoleStyleUtils.httpMethod("DELETE", 3))).isEqualTo(6);
    }

    @Test
    void shouldHighlightPathTemplateParameters() {
        String styled = ConsoleStyleUtils.pathTemplate("/pets/{id}/toys/{toy$Id}");

        Assertions.assertThat(ConsoleUtils.stripAnsi(styled)).isEqualTo("/pets/{id}/toys/{toy$Id}");
        Assertions.assertThat(styled).contains("\u001B[36mid").contains("\u001B[36mtoy$Id");
        Assertions.assertThat(ConsoleStyleUtils.pathTemplate("/pets")).isEqualTo("/pets");
        Assertions.assertThat(ConsoleStyleUtils.pathTemplate(null)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "GET /pets/{id},GET /pets/{id}",
            "GET/PUT/DELETE /pets/{id},GET/PUT/DELETE /pets/{id}",
            "/pets/{id},/pets/{id}",
            "Not an operation,Not an operation",
            "GET,GET"
    })
    void shouldStyleOperationLabelsWithoutChangingVisibleText(String operation, String expectedPlain) {
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleStyleUtils.operation(operation))).isEqualTo(expectedPlain);
    }

    @Test
    void shouldColorEveryMethodOfAnOperationMethodList() {
        String styled = ConsoleStyleUtils.operation("GET/DELETE /pets");

        Assertions.assertThat(styled).contains("\u001B[94mGET").contains("\u001B[31mDELETE");
        Assertions.assertThat(ConsoleStyleUtils.operation("Hello world")).doesNotContain("\u001B[94m");
    }

    @ParameterizedTest
    @CsvSource({
            "200,[32m200",
            "302,[36m302",
            "404,[33m404",
            "500,[1;31m500",
            "5XX,[1;31m5XX",
            "999,[35m999"
    })
    void shouldColorStatusCodesByFamily(String code, String expectedPrefix) {
        Assertions.assertThat(ConsoleStyleUtils.statusCode(code)).startsWith(ESC + expectedPrefix);
    }

    @Test
    void shouldLeaveNonStatusValuesUntouched() {
        Assertions.assertThat(ConsoleStyleUtils.statusCode("default")).isEqualTo("default");
        Assertions.assertThat(ConsoleStyleUtils.statusCode(null)).isEmpty();
        Assertions.assertThat(ConsoleStyleUtils.statusCode("1000")).isEqualTo("1000");
    }

    @Test
    void shouldRenderProportionalCountBarsPaddedToWidth() {
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleStyleUtils.countBar(50, 100, 10, Ansi.Color.RED))).isEqualTo("━━━━━     ");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleStyleUtils.countBar(1, 1000, 10, Ansi.Color.RED))).isEqualTo("━         ");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleStyleUtils.countBar(0, 10, 4, Ansi.Color.RED))).isEqualTo("    ");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleStyleUtils.countBar(20, 10, 4, Ansi.Color.RED))).isEqualTo("━━━━");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleStyleUtils.countBar(5, 0, 4, Ansi.Color.RED))).isEqualTo("    ");
    }

    @Test
    void shouldColorScoreBarsByRatioWithSharedThresholds() {
        Assertions.assertThat(ConsoleUtils.scoreColor(7, 10)).isEqualTo(Ansi.Color.GREEN);
        Assertions.assertThat(ConsoleUtils.scoreColor(6, 10)).isEqualTo(Ansi.Color.YELLOW);
        Assertions.assertThat(ConsoleUtils.scoreColor(5, 10)).isEqualTo(Ansi.Color.RED);
        Assertions.assertThat(ConsoleUtils.scoreColor(5, 0)).isEqualTo(Ansi.Color.RED);
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleUtils.scoreBar(3, 15, 10))).isEqualTo("━━────────");
    }

    @Test
    void shouldStyleRoutesEmbeddedInFreeText() {
        String styled = ConsoleStyleUtils.routesIn("{hook_id} in PUT /pet/{hook_id}, GET/DELETE /pets ok");

        Assertions.assertThat(ConsoleUtils.stripAnsi(styled)).isEqualTo("{hook_id} in PUT /pet/{hook_id}, GET/DELETE /pets ok");
        Assertions.assertThat(styled)
                .contains("\u001B[33mPUT")
                .contains("\u001B[94mGET")
                .contains("\u001B[31mDELETE")
                .startsWith("{hook_id} in ");
        Assertions.assertThat(ConsoleStyleUtils.routesIn("GETTER /x")).isEqualTo("GETTER /x");
        Assertions.assertThat(ConsoleStyleUtils.routesIn(null)).isEmpty();
    }

    @Test
    void shouldHighlightFlagsAndCatsCommandsInHints() {
        String styled = ConsoleStyleUtils.commandHintsIn("Pass --urlParams \"a:b\" (or run 'cats init'); use '-b -k' on producer-to-consumer flows");

        Assertions.assertThat(styled).contains("\u001B[36m--urlParams").contains("\u001B[36mcats init").contains("\u001B[36m-b")
                .contains("\u001B[36m-k").doesNotContain("\u001B[36m-to");
        Assertions.assertThat(ConsoleUtils.stripAnsi(styled)).isEqualTo(
                "Pass --urlParams \"a:b\" (or run 'cats init'); use '-b -k' on producer-to-consumer flows");
        Assertions.assertThat(ConsoleStyleUtils.commandHintsIn("")).isEmpty();
    }

    @Test
    void shouldColorEmbeddedStatusCodesOnlyInStatusPositions() {
        Assertions.assertThat(ConsoleStyleUtils.statusCodesIn("Unexpected behaviour 500")).endsWith("\u001B[1;31m500\u001B[m");
        Assertions.assertThat(ConsoleStyleUtils.statusCodesIn("Server error (HTTP 404): x")).contains("\u001B[33m404");
        Assertions.assertThat(ConsoleStyleUtils.statusCodesIn("limit 500 items")).isEqualTo("limit 500 items");
        Assertions.assertThat(ConsoleStyleUtils.statusCodesIn(null)).isEmpty();
    }

    @Test
    void shouldAllocateResultBarCellsKeepingEveryNonZeroSegmentVisible() {
        String bar = ConsoleStyleUtils.resultBar(48, 279, 301, 6);

        Assertions.assertThat(ConsoleUtils.visibleLength(bar)).isEqualTo(48);
        Assertions.assertThat(bar).contains("\u001B[31m").contains("\u001B[33m").contains("\u001B[32m━");
        Assertions.assertThat(ConsoleUtils.visibleLength(ConsoleStyleUtils.resultBar(10, 1, 0, 0))).isEqualTo(10);
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleStyleUtils.resultBar(5, 0, 0, 0))).isEqualTo("─────");
        Assertions.assertThat(ConsoleUtils.visibleLength(ConsoleStyleUtils.resultBar(1, 1, 1, 1))).isEqualTo(3);
    }

    @Test
    void shouldRenderSectionTitleAndBrandWithAccent() {
        Assertions.assertThat(ConsoleStyleUtils.sectionTitle("Errors")).contains("\u001B[1;36m▌");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleStyleUtils.sectionTitle("Errors"))).isEqualTo("▌Errors");
        Assertions.assertThat(ConsoleStyleUtils.brand("CATS")).contains("\u001B[1;36mCATS");
    }

    @Test
    void shouldFallBackToPlainUrlWhenColorsAreDisabled() {
        Ansi.setEnabled(false);

        Assertions.assertThat(ConsoleStyleUtils.hyperlink("file:///tmp/index.html", "index.html")).isEqualTo("file:///tmp/index.html");
        Assertions.assertThat(ConsoleStyleUtils.hyperlink(null, "label")).isEqualTo("label");
    }

    @Test
    void shouldStripOsc8HyperlinksWhenMeasuringVisibleLength() {
        String link = "\u001B]8;;file:///tmp/index.html\u001B\\index.html\u001B]8;;\u001B\\";

        Assertions.assertThat(ConsoleUtils.stripAnsi(link)).isEqualTo("index.html");
        Assertions.assertThat(ConsoleUtils.visibleLength("\u001B]8;;http://x\u0007x\u001B]8;;\u0007")).isEqualTo(1);
    }

    @Test
    void shouldPadStyledTextOnBothSides() {
        Assertions.assertThat(ConsoleStyleUtils.padVisible(AnsiUtils.red("ab"), 4)).endsWith("  ");
        Assertions.assertThat(ConsoleStyleUtils.padVisibleLeft(AnsiUtils.red("ab"), 4)).startsWith("  ");
        Assertions.assertThat(ConsoleStyleUtils.padVisible(null, 2)).isEqualTo("  ");
    }
}
