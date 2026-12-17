package com.endava.cats.report;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.Problem;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.report.problem.ProblemCatalog;
import com.endava.cats.report.problem.ResponseSchemaNames;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

@QuarkusTest
class ProblemPageTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NULL", value = {
            "/risk-rules/{ruleId}|/<wbr>risk-rules/<wbr><span class=\"param-tok\">{ruleId}</span>",
            "/a<b>&'c\"|/<wbr>a&lt;b&gt;&amp;&#39;c&quot;",
            "NULL|''"
    })
    void shouldRenderTablePathsOnTheServer(String path, String expected) {
        Assertions.assertThat(ProblemPage.TestRow.pathHtml(path)).isEqualTo(expected);
    }

    @Test
    void shouldLeadWithTheOutcomeAndKeepTheExampleInProblemOptions() {
        ProblemCard message = card("Request rejected (HTTP 422): Field is required", "Field is required");
        ProblemCard accepted = card("XSS payload reflected in response (HTTP 2xx)", null);

        Assertions.assertThat(message.heading()).isEqualTo("Expected HTTP 405; received HTTP 422.");
        Assertions.assertThat(message.filterLabel()).contains("Field is required");
        Assertions.assertThat(message.filterTitle()).contains("Expected HTTP 405; received HTTP 422.", "Field is required");
        Assertions.assertThat(accepted.heading()).isEqualTo("XSS payload reflected in response (HTTP 2xx)");
    }

    @Test
    void shouldLinkTheUnmodifiedRequestOnceWhenSeveralTestsReferToIt() {
        var cards = cards(ProblemReportFixtures.riskApiRun());
        ProblemCard annotated = cards.stream().filter(ProblemCard::hasBaselineNote).findFirst().orElseThrow();

        Assertions.assertThat(annotated.baselineNote()).startsWith("2 of 8");
        Assertions.assertThat(annotated.baselineTests()).containsExactly(new ProblemCard.TestLink("Test2", "Test 2"));
        Assertions.assertThat(annotated.baselineTestsLabel()).isEqualTo("Unmodified request");
    }

    @Test
    void shouldLinkDistinctUnmodifiedRequestsAndSkipReferencesMissingFromTheReport() {
        var tests = ProblemReportFixtures.riskApiRun();
        tests.get(2).setFuzzer("OnlyRequiredFields");
        tests.get(5).setSameErrorAsBaselineTest("Test 3");
        ProblemCard annotated = cards(tests).stream().filter(ProblemCard::hasBaselineNote).findFirst().orElseThrow();
        Assertions.assertThat(annotated.baselineTests()).extracting(ProblemCard.TestLink::key).containsExactly("Test2", "Test3");
        Assertions.assertThat(annotated.baselineTestsLabel()).isEqualTo("Unmodified requests");

        tests.get(3).setSameErrorAsBaselineTest("Test 9999");
        tests.get(5).setSameErrorAsBaselineTest("Test 9999");
        ProblemCard unavailable = cards(tests).stream().filter(ProblemCard::hasBaselineNote).findFirst().orElseThrow();
        Assertions.assertThat(unavailable.hasBaselineTests()).isFalse();
        Assertions.assertThat(unavailable.baselineNote()).startsWith("2 of 8");
    }

    @Test
    void shouldKeepTheProblemFilterLabelShortWithAStableRankAndCount() {
        ProblemCard longTitle = card("Request rejected: " + "a very long server validation message ".repeat(5), null);
        Assertions.assertThat(longTitle.filterLabel()).startsWith("1. Request rejected:").endsWith("... (1)");
        Assertions.assertThat(longTitle.filterLabel()).hasSizeLessThanOrEqualTo(55);
    }

    @Test
    void shouldCapBaselineTestsLinksWithOverflowLabel() {
        List<CatsTestCase> tests = IntStream.rangeClosed(1, 12)
                .mapToObj(i -> {
                    CatsTestCase baseline = serverErrorTest(i, "/items/" + i, "HappyPath", "error", "Unexpected server error");
                    baseline.setSameErrorAsBaselineTest("Test " + i);
                    return baseline;
                }).toList();

        ProblemCard card = cards(tests).getFirst();

        Assertions.assertThat(card.baselineTests()).hasSize(ProblemCards.MAX_BASELINE_LINKS);
        Assertions.assertThat(card.hasMoreBaselineTests()).isTrue();
        Assertions.assertThat(card.baselineTestsOverflowLabel()).isEqualTo("+2 more");
    }

    @Test
    void shouldMarkMixedErrorAndWarningProblemCardAsHavingWarnings() {
        CatsTestCase errorTest = serverErrorTest(1, "/items", "HappyPath", "error", "Unexpected server error");
        CatsTestCase warnTest = serverErrorTest(2, "/items", "DummyContentTypeHeaders", "warn", "Unexpected response code");

        ProblemCard card = cards(List.of(errorTest, warnTest)).getFirst();

        Assertions.assertThat(card.level()).isEqualTo("error");
        Assertions.assertThat(card.hasWarnings()).isTrue();
    }

    @Test
    void shouldListDistinctServerMessagesOfOneDisplayPattern() {
        CatsTestCase cache = serverErrorTest(1, "/items", "HappyPath", "error", "Unexpected server error");
        cache.setResponse(errorResponse("backend cache failed"));
        CatsTestCase ledger = serverErrorTest(2, "/items", "HappyPath", "error", "Unexpected server error");
        ledger.setResponse(errorResponse("backend ledger failed"));
        CatsTestCase repeat = serverErrorTest(3, "/items", "HappyPath", "error", "Unexpected server error");
        repeat.setResponse(errorResponse("backend ledger failed"));

        ProblemCard card = cards(List.of(cache, ledger, repeat)).getFirst();

        Assertions.assertThat(card.variantsLabel()).isEqualTo("Distinct server messages (2)");
        Assertions.assertThat(card.variants()).extracting(ProblemCard.VariantRow::text, ProblemCard.VariantRow::count)
                .containsExactly(Assertions.tuple("backend ledger failed", 2), Assertions.tuple("backend cache failed", 1));
        Assertions.assertThat(card.groupedBy()).contains("2 distinct server messages");
    }

    @Test
    void shouldKeepTheSameTextUnderAnotherCodeAsItsOwnRow() {
        var locked = new Problem.MessageVariant("Order locked", "ORD-17", "", List.of("Test 1", "Test 2"), List.of("HappyPath"), "error", null);
        var archived = new Problem.MessageVariant("Order locked", "ORD-18", "", List.of("Test 3"), List.of("HappyPath"), "error", null);
        Problem problem = ComparisonFixtures.typed("a", "Order locked", "ORD-17", "").toBuilder().occurrences(List.of(new Problem.Occurrence(
                "POST /orders", List.of(), List.of("Test 1", "Test 2", "Test 3"), List.of(500), List.of("HappyPath"), List.of(locked, archived))))
                .alsoIn(List.of()).variants(List.of()).build();

        ProblemCard card = ProblemCards.of(List.of(problem), Map.of(), true).getFirst();

        Assertions.assertThat(card.variants()).extracting(ProblemCard.VariantRow::text, ProblemCard.VariantRow::count)
                .containsExactly(Assertions.tuple("Order locked [ORD-17]", 2), Assertions.tuple("Order locked [ORD-18]", 1));
        Assertions.assertThat(card.groupedBy()).contains("gates each crash site or error code once");
    }

    @Test
    void shouldNotListMessagesForASingleServerMessage() {
        ProblemCard card = cards(List.of(serverErrorTest(1, "/items", "HappyPath", "error", "Unexpected server error"),
                serverErrorTest(2, "/items", "HappyPath", "error", "Unexpected server error"))).getFirst();

        Assertions.assertThat(card.hasVariants()).isFalse();
    }

    private static CatsResponse errorResponse(String message) {
        return CatsResponse.builder().responseCode(503).responseTimeInMs(5).body("{\"errors\":[\"" + message + "\"]}").build();
    }

    private static CatsTestCase serverErrorTest(int number, String path, String fuzzer, String result, String reason) {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test " + number);
        testCase.setScenario("Scenario");
        testCase.setResult(result);
        testCase.setResultReason(reason);
        testCase.setResultDetails("Service unavailable");
        testCase.setFuzzer(fuzzer);
        testCase.setContractPath(path);
        testCase.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost:8080" + path).payload("{}").build());
        testCase.setResponse(CatsResponse.builder().responseCode(503).responseTimeInMs(5).body("{\"errors\":[\"Service unavailable\"]}").build());
        return testCase;
    }

    private static List<ProblemCard> cards(List<CatsTestCase> tests) {
        List<CatsTestCaseSummary> summaries = ProblemReportFixtures.summaries(tests);
        ClusterCompute.assignErrorTemplates(summaries, ProblemReportFixtures.RISK_CONTRACT);
        var problems = ProblemCatalog.build(summaries, new ResponseSchemaNames(ProblemReportFixtures.RISK_CONTRACT));
        return ProblemPage.of(problems, summaries, true).cards();
    }

    private static ProblemCard card(String title, String serverMessage) {
        return new ProblemCard(1, "1a2b3c4d", "problem-1a2b3c4d", "ERROR_MESSAGE", "Rejected", "error", false, title, "", serverMessage,
                serverMessage == null ? null : new ProblemMessage("Expected HTTP 405; received HTTP 422.", List.of(),
                        new ProblemCard.TestLink("Test7", "Test 7"), serverMessage),
                null, null, List.of(), 0, "", List.of(), null, List.of(), List.of(), null, 1);
    }
}
