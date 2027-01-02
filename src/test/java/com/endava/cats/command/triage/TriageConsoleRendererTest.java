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

    @Test
    void shouldRenderWarningsAttributionsSecurityConfidenceBadgesAndCorrelations() {
        CapturingLogger logger = new CapturingLogger();
        var baselineFixed = TriageOccurrence.builder()
                .operation("POST /orders").statusCodes(List.of(400)).testCount(2).severityRank(1)
                .category("SECURITY_REVIEW").diagnosis("").remediation("Check POST /orders")
                .attribution(TriageOccurrence.SAME_AS_BASELINE)
                .fields(List.of("a", "b", "c", "d", "e")).fuzzers(List.of("F1")).messages(List.of("m1", "m2"))
                .sampleTestIds(List.of("Test 1", "Test 2"))
                .sample(new TriageSample("Test 1", 400, List.of(), null, "Reflected"))
                .verificationStatus("FIXED").verifiedStatusCode(422).verificationNote("Fixed on retry")
                .curlReproducer("curl http://localhost/orders").build();
        var stillFailing = baselineFixed.toBuilder()
                .severityRank(2).attribution("Custom note").sample(null)
                .verificationStatus("STILL_FAILING").verifiedStatusCode(null).verificationNote("").build();
        var changed = baselineFixed.toBuilder()
                .severityRank(0).attribution("").sample(null)
                .verificationStatus("CHANGED").verifiedStatusCode(503).build();

        var problem = new TriageProblem("abcd1234", ProblemKind.SERVER_ERROR, "Warning title", "warning",
                List.of("Warn reason"), 3, null, null, List.of(baselineFixed, stillFailing, changed));
        var report = new TriageReport("report", 3, 0, 0, 3, 1, 3, 66, List.of(problem),
                List.of(new SynthesizedCorrelationRule("/orders", null, null, null, "REQUIRE", "a", "x", "err")), "rules:\n  - a", "", "");

        TriageConsoleRenderer.render(logger, report, false);

        Assertions.assertThat(logger.plainLines())
                .anyMatch(line -> line.contains("0 errors") && line.contains("3 warnings"))
                .anyMatch(line -> line.contains("Also observed on an unmodified request"))
                .anyMatch(line -> line.contains("Custom note"))
                .anyMatch(line -> line.contains("expected not recorded"))
                .anyMatch(line -> line.contains("not recorded; no confirmation inferred"))
                .anyMatch(line -> line.contains("Messages"))
                .anyMatch(line -> line.contains("FIXED → HTTP 422"))
                .anyMatch(line -> line.contains("STILL FAILING → HTTP n/a"))
                .anyMatch(line -> line.contains("CHANGED → HTTP 503"))
                .anyMatch(line -> line.contains("Verification"))
                .anyMatch(line -> line.contains("Synthesized --correlations rules"));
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
