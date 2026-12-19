package com.endava.cats.command.triage;

import com.endava.cats.logging.PrettyLevel;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.util.ConsoleUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.MessageFormatter;

import java.util.ArrayList;
import java.util.List;

@QuarkusTest
class TriageConsoleRendererTest {
    @Test
    void shouldKeepConsoleCompactAndExplainHowToGetFullReproducers() {
        CapturingLogger logger = new CapturingLogger();

        TriageConsoleRenderer.render(logger, report(), false);

        Assertions.assertThat(logger.plainLines())
                .noneMatch(line -> line.contains("curl"))
                .noneMatch(line -> line.contains("Signal-to-Noise"))
                .noneMatch(line -> line.contains("========"))
                .contains("Reproducers: add --showReproducers or --exportReproducers <file>.")
                .contains("    │   Sample Tests  Test 1")
                .anyMatch(line -> line.contains("% reduction"))
                .anyMatch(line -> line.contains("1 test · 1 operation"));
    }

    @Test
    void shouldPrintTheFullReproducerOnlyWhenRequested() {
        CapturingLogger logger = new CapturingLogger();

        TriageConsoleRenderer.render(logger, report(), true);

        Assertions.assertThat(logger.plainLines())
                .contains("    │   Reproducer    curl -i http://localhost/items")
                .noneMatch(line -> line.contains("add --showReproducers"));
    }

    @Test
    void shouldShowTheSampleExpectationEvidenceAndRecordedConfidence() {
        CapturingLogger logger = new CapturingLogger();
        TriageOccurrence occurrence = report().problems().getFirst().occurrences().getFirst().toBuilder()
                .sample(new TriageSample("Test 1", 200, List.of("4XX"), FindingConfidence.TENTATIVE, "Payload was reflected"))
                .fuzzers(List.of("One", "Two", "Three", "Four", "Five"))
                .build();

        TriageConsoleRenderer.render(logger, report(occurrence), false);

        Assertions.assertThat(logger.plainLines())
                .contains("    │   Sample        Test 1 — expected 4XX; received HTTP 200")
                .contains("    │   Confidence    TENTATIVE (recorded by the detector)")
                .contains("    │   Evidence      Payload was reflected")
                .contains("    │   Fuzzers       One, Two, Three, Four (+1 more; see JSON)");
    }

    @Test
    void shouldNotCallTransportCodesHttpStatuses() {
        CapturingLogger logger = new CapturingLogger();
        TriageOccurrence occurrence = report().problems().getFirst().occurrences().getFirst().toBuilder()
                .statusCodes(List.of(953)).category("TRANSPORT_FAILURE").build();

        TriageConsoleRenderer.render(logger, report(occurrence), false);

        Assertions.assertThat(logger.plainLines())
                .anyMatch(line -> line.contains("CATS code 953"))
                .noneMatch(line -> line.contains("HTTP 953"));
    }

    private static TriageReport report() {
        var occurrence = TriageOccurrence.builder().operation("GET /items").statusCodes(List.of(500)).testCount(1)
                .category("SERVER_CRASH_5XX").diagnosis("Server returned 500").remediation("Inspect the response")
                .fields(List.of()).fuzzers(List.of("HappyPath")).sampleTestIds(List.of("Test 1"))
                .curlReproducer("curl -i http://localhost/items").build();
        return report(occurrence);
    }

    private static TriageReport report(TriageOccurrence occurrence) {
        var problem = new TriageProblem("01234567", ProblemKind.SERVER_ERROR, "Server error", "error", List.of("Server error"),
                1, null, null, List.of(occurrence));
        return new TriageReport("report", 1, 1, 1, 0, 1, 1, 0, List.of(problem), List.of(), "", "", "");
    }

    private static final class CapturingLogger extends PrettyLogger {
        private final List<String> lines = new ArrayList<>();

        @Override
        protected void log(PrettyLevel level, String message, Object... params) {
            lines.add(ConsoleUtils.stripAnsi(MessageFormatter.arrayFormat(message, params).getMessage()));
        }

        List<String> plainLines() {
            return List.copyOf(lines);
        }
    }
}
