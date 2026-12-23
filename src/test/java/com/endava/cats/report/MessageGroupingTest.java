package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.config.ResponseStatusMappingConfig;
import com.endava.cats.io.ResponseStatusMapper;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ExpectedResponse;
import com.endava.cats.model.Problem;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.report.error.ErrorBodyFixturesTest;
import com.endava.cats.report.error.ErrorBodyFixturesTest.Fixture;
import com.endava.cats.report.error.mask.ErrorSignatureMasker;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.MatchedBy;
import com.endava.cats.report.problem.OccurrenceDelta.NotComparableReason;
import com.endava.cats.report.problem.ProblemCatalog;
import com.endava.cats.report.problem.ResponseSchemaNames;
import com.endava.cats.report.sarif.SarifModels.SarifResult;
import com.endava.cats.report.sarif.SarifReportBuilder;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.google.gson.JsonArray;
import io.quarkus.test.junit.QuarkusTest;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@QuarkusTest
class MessageGroupingTest {
    @Test
    void shouldFindNewCrashInsideKnownProblemAfterSerialization() {
        var cache = failure(500, "backend cache failed", "");
        var ledger = failure(500, "backend ledger failed", "");
        var first = report(List.of(cache));
        var second = report(List.of(cache, ledger));
        assertThat(second.getProblems()).hasSize(1);
        var delta = compare(first, second);
        assertThat(delta.regression()).isTrue();
        assertThat(delta.newOccurrences()).singleElement().satisfies(item -> assertThat(item.title()).contains("ledger"));
        assertThat(delta.unchangedOccurrences()).hasSize(1);
        assertThat(compare(second, first).fixedOccurrences()).hasSize(1);
        var third = report(List.of(ledger, cache, failure(500, "backend payments failed", "")));
        assertThat(compare(second, third).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldIgnoreOrderAndMultiplicityEvenWhenDrainPicksDifferentWildcards() {
        var a = failure(500, "backend cache failed", "");
        var b = failure(500, "backend ledger failed", "");
        var c = failure(500, "backend cache unavailable", "");
        var delta = compare(report(List.of(a, b, c)), report(List.of(c, b, a, b)));
        assertThat(delta.newOccurrences()).isEmpty();
        assertThat(delta.fixedOccurrences()).isEmpty();
        assertThat(delta.unchangedOccurrences()).hasSize(3);
    }

    @Test
    void shouldKeepDistinctProblemTypesDespiteMatchingTitles() {
        var a = failure(403, "{\"type\":\"https://api.test/locked\",\"title\":\"Forbidden\"}", "");
        var b = failure(403, "{\"type\":\"https://api.test/expired\",\"title\":\"Forbidden\"}", "");
        assertThat(report(List.of(a, b)).getProblems()).hasSize(2);
    }

    @Test
    void shouldKeepIdentifiersEvenWhenTheyMatchValueMutations() {
        var tests = List.of("x", "y", "名前", "住所", "height", "width").stream()
                .map(field -> failure(500, "KeyError: '" + field + "'", field)).toList();
        assertThat(report(tests).getProblems()).hasSize(tests.size());
    }

    @Test
    void shouldGroupDuplicateKeysAndKeepSealedServerSeparate() {
        var duplicates = IntStream.range(0, 1054).mapToObj(index -> duplicate("key_" + index % 205)).toList();
        var tests = new ArrayList<>(duplicates);
        tests.add(failure(503, "{\"errors\":[\"Vault is sealed\"]}", "key_1"));
        var result = report(tests);
        assertThat(result.getProblems()).extracting(Problem::testCount).containsExactlyInAnyOrder(1054, 1);
        assertThat(result.getProblems().getFirst().errorTemplate()).isEqualTo("duplicate <FIELD> key");
        assertThat(result.getProblems().getFirst().occurrences().getFirst().fields()).hasSize(205);
        var baseline = report(List.of(duplicate("token")));
        assertThat(baseline.getProblems().getFirst().errorTemplate()).contains("'token'");
        var delta = compare(baseline, result);
        assertThat(delta.unchangedOccurrences()).singleElement().satisfies(item -> assertThat(item.targetTests()).isEqualTo(1054));
        assertThat(delta.newOccurrences()).singleElement().satisfies(item -> assertThat(item.statuses()).containsExactly(503));
    }

    @Test
    void shouldPreserveStructuredRulesWithTheSameMessageAndLocation() {
        String body = "{\"errors\":[{\"field\":\"age\",\"code\":\"%s\",\"message\":\"invalid\"}]}";
        var first = failure(422, body.formatted("required"), "age");
        var second = failure(422, body.formatted("range"), "age");
        assertThat(report(List.of(first, second)).getProblems()).hasSize(2);
        assertThat(compare(report(List.of(first)), report(List.of(first, second))).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldKeepApplicationCodesEvenWithTheSameExceptionAndTitle() {
        String body = "{\"exception\":\"AppException\",\"code\":\"%s\",\"message\":\"failed\"}";
        var first = failure(500, body.formatted("USR-001"), "age");
        var second = failure(500, body.formatted("USR-002"), "age");
        assertThat(report(List.of(first, second)).getProblems()).hasSize(2);
    }

    @Test
    void shouldCountIdenticalMessagesAcrossDisplayGroups() {
        var first = failure(400, "unknown 'token'", "token");
        var second = failure(400, "unknown 'token'", "");
        var target = report(List.of(first, second));
        assertThat(target.getProblems()).hasSize(1);
        var delta = compare(report(List.of(first)), target);
        assertThat(delta.newOccurrences()).isEmpty();
        assertThat(delta.unchangedOccurrences()).singleElement().satisfies(item -> assertThat(item.targetTests()).isEqualTo(2));
    }

    @Test
    void shouldKeepAmbiguousAliasesAndMultipleTargets() {
        var ambiguous = failure(400, "unknown 'MaxVersions'", "max_versions");
        ambiguous.setRequest(CatsRequest.builder().httpMethod("POST").payload("{\"max_versions\":1,\"maxVersions\":2}").build());
        var multiple = failure(400, "unknown 'token'", "token");
        multiple.getRequestProvenance().addMutationTargets(List.of(RequestTarget.body("other")));
        assertThat(report(List.of(ambiguous, multiple)).getProblems()).extracting(Problem::errorTemplate)
                .containsExactlyInAnyOrder("unknown 'MaxVersions'", "unknown 'token'");
    }

    @Test
    void shouldRequireCoverageOfTheNewVariantFuzzer() {
        var cache = failure(500, "backend cache failed", "");
        var ledger = failure(500, "backend ledger failed", "");
        ledger.setFuzzer("Other");
        var delta = compare(report(List.of(cache)), report(List.of(cache, ledger)));
        assertThat(delta.regression()).isFalse();
        assertThat(delta.notComparable()).singleElement().satisfies(item -> assertThat(item.title()).contains("ledger"));
        assertThat(delta.unchangedOccurrences()).hasSize(1);
    }

    @Test
    void shouldProtectRuleCodesThatCoincideWithMutationTargets() {
        String body = "{\"errors\":[{\"field\":\"age\",\"code\":\"%s\",\"message\":\"invalid\"}]}";
        var first = failure(422, body.formatted("required"), "required");
        var second = failure(422, body.formatted("range"), "range");
        assertThat(report(List.of(first, second)).getProblems()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Field '%s' is required", "Field \"%s\" is required", "Field %s is required", "Field [%s] is required",
            "%s: required", "Unknown member '%s'", "{\"code\":\"BAD_REQUEST\",\"message\":\"Unknown member '%s'\"}"})
    void shouldRecognizeTheSameVariableAcrossReports(String message) {
        var email = failure(422, message.formatted("email"), "email");
        var phone = failure(422, message.formatted("phone"), "phone");
        var one = report(List.of(email));
        var both = report(List.of(email, phone));
        assertThat(both.getProblems()).singleElement().satisfies(problem -> assertThat(problem.errorTemplate()).contains("<FIELD>"));
        assertThat(compare(one, both).regression()).isFalse();
        var replacement = compare(one, report(List.of(phone)));
        assertThat(replacement.unchangedOccurrences()).hasSize(1);
        assertThat(replacement.fixedOccurrences()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"'%s'", "\"%s\"", "%s", "[%s]"})
    void shouldLearnServerFieldsFromDistinctTargetsInsteadOfTestCounts(String format) {
        var samples = List.of("email", "phone", "address").stream()
                .map(name -> failure(500, "Ungültiger Parameter " + format.formatted(name), name)).toList();
        var one = report(List.of(samples.getFirst()));
        var repeats = report(List.of(samples.getFirst(), samples.getFirst(), samples.getFirst()));
        assertThat(repeats.getProblems().getFirst().errorTemplate()).contains("email");
        var all = report(samples.reversed());
        assertThat(all.getProblems()).extracting(Problem::errorTemplate).containsExactly("Ungültiger Parameter <FIELD>");
        assertThat(compare(one, all).unchangedOccurrences()).hasSize(1);
        assertThat(compare(all, one).fixedOccurrences()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 422, 500, 503})
    void shouldUseTheSameEvidenceAcrossStatuses(int status) {
        var a = failure(status, "Cannot read property 'width' on configuration", "width");
        var b = failure(status, "Cannot read property height on configuration", "height");
        var pair = report(List.of(a, b));
        assertThat(pair.getProblems()).hasSize(2);
        assertThat(compare(report(List.of(a)), pair).newOccurrences()).hasSize(1);
        var field = failure(status, "Field 'email' is required", "email");
        var other = failure(status, "Field [phone] is required", "phone");
        var both = report(List.of(other, field));
        assertThat(both.getProblems()).extracting(Problem::errorTemplate).containsExactly("Field <FIELD> is required");
        assertThat(compare(report(List.of(field)), both).regression()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"KeyError: %s", "KeyError: [%s]", "KeyError: '%s'"})
    void shouldPreserveBareErrorIdentifiers(String pattern) {
        var tests = List.of("first", "second", "third").stream()
                .map(field -> failure(500, pattern.formatted(field), field)).toList();
        assertThat(report(tests).getProblems()).hasSize(3);
    }

    @Test
    void shouldHandleQueryHeaderPathAndNestedBodyTargets() {
        var targets = List.of(RequestTarget.query("email"), RequestTarget.header("X-Contact"),
                RequestTarget.path("phone"), RequestTarget.body("customer#address"));
        var tests = targets.stream().map(target -> {
            String name = target.name().substring(target.name().lastIndexOf('#') + 1);
            var test = failure(400, "Invalid parameter " + name, "");
            test.getRequestProvenance().addMutationTargets(List.of(target));
            return test;
        }).toList();
        var result = report(tests);
        assertThat(result.getProblems()).extracting(Problem::errorTemplate).containsExactly("Invalid parameter <FIELD>");
        assertThat(compare(report(tests.subList(0, 1)), result).unchangedOccurrences()).hasSize(1);
    }

    @Test
    void shouldKeepNumericProblemTypesSeparate() {
        String body = "{\"type\":\"https://example.test/problems/%s\",\"title\":\"Invalid input\"}";
        var rows = List.of(failure(422, body.formatted("101"), ""), failure(422, body.formatted("102"), ""));
        assertThat(report(rows).getProblems()).hasSize(2);
        assertThat(compare(report(rows.subList(0, 1)), report(rows)).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldIgnoreChangingReferencesAndDetectANewCrashOnTheSameOperation() {
        var before = report(references(10));
        var after = references(1000);
        var delta = compare(before, report(after));
        assertThat(delta.unchangedOccurrences()).hasSize(1);
        assertThat(delta.fixedOccurrences()).isEmpty();
        assertThat(delta.newOccurrences()).isEmpty();

        after.add(failure(500, "Transaction rollback failed", ""));
        var regression = compare(before, report(after));
        assertThat(regression.regression()).isTrue();
        assertThat(regression.newOccurrences()).singleElement().satisfies(item -> assertThat(item.title()).contains("rollback"));
    }

    private static List<CatsTestCase> references(int seed) {
        return IntStream.range(seed, seed + 50)
                .mapToObj(i -> failure(500, "Processing failed (ID: %016x)".formatted(i), ""))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Record '%s' failed processing", "Document not found: '%s'", "Échec du traitement de \"%s\" détecté",
            "No document %s in collection orders"})
    void shouldRecognizeEmbeddedHexReferencesWithoutHidingOtherFailures(String pattern) {
        var before = report(List.of(failure(500, pattern.formatted("507f1f77bcf86cd799439011"), "")));
        var next = failure(500, pattern.formatted("608a2a88cde97de800540122"), "");
        var delta = compare(before, report(List.of(next)));
        assertThat(delta.unchangedOccurrences()).hasSize(1);
        assertThat(delta.newOccurrences()).isEmpty();
        assertThat(delta.fixedOccurrences()).isEmpty();
        var novel = failure(500, "Record '608a2a88cde97de800540122' failed authorization", "");
        assertThat(compare(before, report(List.of(next, novel))).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldRecognizeEchoedPathValuesWithAndWithoutMatrixSuffixes() {
        var first = failure(500, "Object with id RYXK has not been found", "");
        first.setContractPath("/products/{productName}");
        first.getRequest().setUrl("/products/RYXK;.json");
        var second = failure(500, "Object with id QNHPIJRM..  has not been found", "");
        second.setContractPath("/products/{productName}");
        second.getRequest().setUrl("/products/QNHPIJRM..%20;/");
        var before = report(List.of(first));
        assertThat(before.getProblems().getFirst().errorTemplate()).contains("id <INPUT> has");
        assertThat(compare(before, report(List.of(second))).unchangedOccurrences()).hasSize(1);
    }

    @Test
    void shouldDetectANewRustCrashSiteEvenWhenTelemetryAndPanicWordingMatch() {
        String panic = "thread 'worker' panicked at src/orders.rs:%d:7:\nFailed request_id: %s";
        var first = failure(500, panic.formatted(30, "req_9xK2mP4qR7vL"), "");
        var repeat = failure(500, panic.formatted(30, "req_2bY9wN8rF5zQ"), "");
        var other = failure(500, panic.formatted(31, "req_3cK9wN8rF4zT"), "");
        var delta = compare(report(List.of(first)), report(List.of(repeat, other)));
        assertThat(delta.unchangedOccurrences()).hasSize(1);
        assertThat(delta.newOccurrences()).singleElement().satisfies(item -> assertThat(item.title()).contains("orders.rs:31"));
        assertThat(delta.fixedOccurrences()).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("distinctFailures")
    void shouldReportNewFailuresAlongsideAKnownFailure(String pattern, String original, String added) {
        var before = failure(500, pattern.formatted(original), "");
        var other = failure(500, pattern.formatted(added), "");
        var baseline = report(List.of(before));
        var target = report(List.of(before, other));
        var delta = compare(baseline, target);
        assertThat(delta.unchangedOccurrences()).hasSize(1);
        assertThat(delta.newOccurrences()).hasSize(1);
        assertThat(delta.fixedOccurrences()).isEmpty();
        assertThat(compare(target, baseline).fixedOccurrences()).hasSize(1);
    }

    @ParameterizedTest
    @MethodSource("variantsOfKnownFailures")
    void shouldReportANewMessageOfAKnownTypedFailureAsAVariant(int status, String pattern, String original, String added) {
        var before = failure(status, pattern.formatted(original), "");
        var baseline = report(List.of(before));
        var target = report(List.of(before, failure(status, pattern.formatted(added), "")));
        var delta = compare(baseline, target);
        assertThat(delta.newOccurrences()).isEmpty();
        assertThat(delta.newVariants()).hasSize(1);
        assertThat(delta.regression()).isFalse();
        var strict = BaselineComparisonEngine.compare(new BaselineComparisonEngine.Reports("before", "after", baseline, target),
                new ComparisonPolicy(false, true));
        assertThat(strict.regression()).isTrue();
    }

    @Test
    void shouldTellApartKeysThatShareADisplayProblemAndOperation() {
        var report = report(List.of(failure(500, "backend cache failed", ""), failure(500, "backend ledger failed", "")));
        assertThat(report.getProblems()).hasSize(1);
        assertThat(compare(report, report).unchangedOccurrences()).extracting(OccurrenceDelta::key).doesNotHaveDuplicates()
                .allMatch(key -> key.startsWith("SERVER_ERROR|[500]||message:backend "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.lang.NullPointerException", "System.NullReferenceException", "TypeError"})
    void shouldKeyGenericExceptionsWithoutAStackFrameByTheirMessage(String type) {
        String body = "{\"status\":\"500\",\"exception\":\"%s\",\"message\":\"%s\"}";
        var known = failure(500, body.formatted(type, "Cannot invoke Order.getTotal() because order is null"), "");
        var other = failure(500, body.formatted(type, "Cannot read the array length because items is null"), "");
        var baseline = report(List.of(known));
        var delta = compare(baseline, report(List.of(known, other)));
        assertThat(baseline.getProblems().getFirst().occurrences().getFirst().messageVariants()).singleElement()
                .satisfies(variant -> assertThat(variant.code()).isEqualTo(type));
        assertThat(delta.newOccurrences()).singleElement().satisfies(item -> assertThat(item.title()).contains("array length"));
        assertThat(delta.newVariants()).isEmpty();
        assertThat(delta.unchangedOccurrences()).hasSize(1);
    }

    @Test
    void shouldKeepTheCrashSiteOfAGenericExceptionAsItsIdentity() {
        String trace = "java.lang.NullPointerException: %s\n\tat com.acme.orders.OrderService.create(OrderService.java:42)";
        var delta = compare(report(List.of(failure(500, trace.formatted("order is null"), ""))),
                report(List.of(failure(500, trace.formatted("items is null"), ""))));
        assertThat(delta.newOccurrences()).isEmpty();
        assertThat(delta.newVariants()).hasSize(1);
    }

    private static Stream<Arguments> variantsOfKnownFailures() {
        return Stream.of(
                Arguments.of(500, "thread 'main' panicked at '%s', src/orders.rs:42:10", "payment rejected", "inventory missing"),
                Arguments.of(409, "{\"code\":\"ORD-17\",\"message\":\"%s\"}", "Order locked", "Order archived"),
                Arguments.of(409, "{\"type\":\"https://api.test/problems/out-of-stock\",\"title\":\"Conflict\",\"detail\":\"%s\"}",
                        "Item sold out", "Warehouse closed"));
    }

    @Test
    void shouldKey5xxFailuresWithoutAnApplicationFrameByCodeAndMessage() {
        String body = "{\"status\":\"500\",\"exception\":\"PatternSyntaxException\",\"message\":\"%s near index 3\"}";
        var baseline = report(List.of(failure(500, body.formatted("Unclosed group"), "")));
        var target = report(List.of(failure(500, body.formatted("Unclosed group"), ""),
                failure(500, body.formatted("Dangling meta character"), "")));
        var delta = compare(baseline, target);
        assertThat(delta.regression()).isTrue();
        assertThat(delta.newOccurrences()).hasSize(1);
        assertThat(delta.newVariants()).isEmpty();
    }

    @Test
    void shouldKeepFreeTextAndGenericCodesAtMessageLevel() {
        var generic = "{\"type\":\"https://tools.ietf.org/html/rfc9110#section-15.5.1\",\"title\":\"Bad Request\",\"detail\":\"%s\"}";
        assertThat(compare(report(List.of(failure(400, generic.formatted("Name missing"), ""))),
                report(List.of(failure(400, generic.formatted("Name missing"), ""), failure(400, generic.formatted("Age missing"), "")))).newOccurrences()).hasSize(1);
        var graphQl = "{\"errors\":[{\"message\":\"%s\",\"extensions\":{\"code\":\"INTERNAL_SERVER_ERROR\"}}]}";
        assertThat(compare(report(List.of(failure(500, graphQl.formatted("Rejected"), ""))),
                report(List.of(failure(500, graphQl.formatted("Rejected"), ""), failure(500, graphQl.formatted("Refused"), "")))).newOccurrences()).hasSize(1);
    }

    private static Stream<Arguments> distinctFailures() {
        String code = "{\"code\":\"%s\",\"message\":\"Operation failed\"}";
        return Stream.of(
                Arguments.of("HRESULT %s", "0x80070005", "0x80070002"),
                Arguments.of("Failure with code '%s'", "0x80070005", "0x80070002"),
                Arguments.of(code, "0x80070005", "0x80070002"),
                Arguments.of(code, "0xDEADBEEF", "0xCAFEBABE"),
                Arguments.of("{\"exception\":\"ApiException\",\"code\":\"%s\"}", "0x80070005", "0x80070002"),
                Arguments.of("<problem xmlns='urn:ietf:rfc:7807'><type>urn:problem:%s</type><title>Rejected</title></problem>", "stock", "fraud"),
                Arguments.of("<error><message>Cannot <b>%s</b> order</message></error>", "create", "delete"),
                Arguments.of(soap("env", "svc", "%s"), "OutOfStock", "PaymentDenied"),
                Arguments.of("** (Error) failed\n    (shop 1.0) lib/shop.ex:22: Shop.%s(345)", "load", "save"),
                Arguments.of("{\"errors\":[{\"message\":\"Rejected\",\"extensions\":{\"code\":\"%s\"}}]}", "FORBIDDEN", "UNAUTHENTICATED"));
    }

    private static String soap(String prefix, String service, String code) {
        return """
                <%1$s:Envelope xmlns:%1$s="http://www.w3.org/2003/05/soap-envelope" xmlns:%2$s="urn:shop">
                  <%1$s:Header><code>ignored</code></%1$s:Header>
                  <%1$s:Body><%1$s:Fault><%1$s:Code><%1$s:Value>%1$s:Sender</%1$s:Value>
                    <%1$s:Subcode><%1$s:Value>%2$s:%3$s</%1$s:Value></%1$s:Subcode></%1$s:Code>
                    <%1$s:Reason><%1$s:Text xml:lang="en">Rejected</%1$s:Text></%1$s:Reason>
                  </%1$s:Fault></%1$s:Body>
                </%1$s:Envelope>""".formatted(prefix, service, code);
    }

    @ParameterizedTest
    @MethodSource("repeatedFailures")
    void shouldIgnoreIncidentalChangesInAnExistingFailure(String first, String repeat) {
        var baseline = report(List.of(failure(500, first, "")));
        var target = report(List.of(failure(500, repeat, "")));
        var delta = compare(baseline, target);
        assertThat(delta.unchangedOccurrences()).hasSize(1);
        assertThat(delta.newOccurrences()).isEmpty();
        assertThat(delta.fixedOccurrences()).isEmpty();
    }

    private static Stream<Arguments> repeatedFailures() {
        return Stream.of(
                Arguments.of("thread 'worker' panicked at 'failed', src/orders.rs:42:10", "thread 'main' panicked at 'failed', src/orders.rs:42:10"),
                Arguments.of("** (Error) failed\n    (shop 1.0) lib/shop.ex:22: Shop.run(345)", "** (Error) failed\n    (shop 1.0) lib/shop.ex:22: Shop.run(789)"),
                Arguments.of("Invalid <Order object at 0x7f8b1c2d3e40>", "Invalid <Order object at 0x7f8b1c20ee30>"),
                Arguments.of(soap("env", "svc", "Denied"), soap("soap", "app", "Denied")),
                Arguments.of("Rejected", "{\"errors\":[{\"message\":\"Rejected\",\"extensions\":{\"code\":\"INTERNAL_SERVER_ERROR\"}}]}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Rule '%s' at stage 0", "Unexpected token '%s' at position 0",
            "{\"detail\":[{\"loc\":[\"body\",\"id\"],\"msg\":\"invalid character `%s` at 0\",\"input\":\"xx\"}]}"})
    void shouldNotInferRuleIdentityFromUnrelatedInputs(String message) {
        var tests = List.of("A", "B").stream().map(letter -> failure(500, message.formatted(letter), "id")).toList();
        tests.forEach(test -> test.getRequest().setPayload("{\"id\":\"xx\",\"note\":\"Alpha\",\"label\":\"Beta\"}"));
        assertThat(compare(report(tests.subList(0, 1)), report(tests)).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldKeepServerCodeWhenTheStatusDoesNotMatch() {
        var before = report(List.of(failure(503, "Rejected", "")));
        var after = report(List.of(failure(503, "INTERNAL_SERVER_ERROR: Rejected", "")));
        assertThat(compare(before, after).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldKeepDistinctApplicationCodesAndUnlabelledIdentifiers() {
        String body = "{\"code\":\"%s\",\"message\":\"Rejected\"}";
        var a = failure(500, body.formatted("78fd4de66d307283"), "");
        var b = failure(500, body.formatted("a35c504af839de4c"), "");
        assertThat(compare(report(List.of(a)), report(List.of(a, b))).newOccurrences()).hasSize(1);
        var first = failure(500, "Rule '78fd4de66d307283'", "");
        var second = failure(500, "Rule 'a35c504af839de4c'", "");
        assertThat(compare(report(List.of(first)), report(List.of(second))).regression()).isTrue();
    }

    @Test
    void shouldOnlyResolveExactCopiesOfAnObservedFieldMessage() {
        var role = failure(400, "Invalid role value supplied", "role");
        var gender = failure(400, "Invalid gender value supplied", "gender");
        var duplicate = failure(400, "Invalid gender value supplied", "");
        var before = report(List.of(role, gender));
        var after = report(List.of(role, gender, duplicate));
        assertThat(after.getProblems()).extracting(Problem::errorTemplate).containsExactly("Invalid <FIELD> value supplied");
        assertThat(compare(before, after).newOccurrences()).isEmpty();
        assertThat(compare(after, before).fixedOccurrences()).isEmpty();
        var novel = failure(400, "Invalid signature value supplied", "");
        assertThat(compare(before, report(List.of(role, gender, novel))).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldLearnOneServerTemplateAcrossVerdicts() {
        var first = failure(500, "Failed to start job alpha", "");
        var second = failure(500, "Failed to start job beta", "");
        var third = failure(500, "Failed to start job beta", "");
        third.setFuzzer("Other");
        third.setResultReason("Unexpected response code");
        assertThat(report(List.of(first, second, third)).getProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.reasons()).hasSize(2));
    }

    @Test
    void shouldHandleOmittedParametersAndHappyPathConsistently() {
        var first = failure(500, "sortBy must be empty", "");
        var second = failure(500, "sortBy must be empty", "");
        first.getRequest().setUrl("/orders?sortBy=asc");
        second.getRequestProvenance().addMutationTargets(List.of(RequestTarget.query("Optional parameters")));
        assertThat(report(List.of(first, second)).getProblems()).hasSize(1);
        assertThat(compare(report(List.of(first)), report(List.of(second))).unchangedOccurrences()).hasSize(1);
    }

    @Test
    void shouldMatchNestedRequestPathsButKeepDifferentTypes() {
        var city = failure(400, "Invalid field 'address.city' in form", "address#city");
        var zip = failure(400, "Invalid field 'address.zip' in form", "address#zip");
        var country = failure(400, "Invalid field 'address.country' in form", "address#country");
        assertThat(report(List.of(city, zip, country)).getProblems()).extracting(Problem::errorTemplate)
                .containsExactly("Invalid field <FIELD> in form");
        var a = failure(400, "Cannot construct instance of `java.lang.Long`", "Long");
        var b = failure(400, "Cannot construct instance of `java.time.Instant`", "Instant");
        assertThat(report(List.of(a, b)).getProblems()).hasSize(2);
    }

    @Test
    void shouldMaskOnlyMutatedHeaderValues() {
        var test = failure(400, "Rejected abc-def-123 on route", "");
        test.getRequest().setHeaders(List.of(new KeyValuePair<>("X-Test", "abc-def-123"), new KeyValuePair<>("Other", "route")));
        test.getRequestProvenance().addMutationTargets(List.of(RequestTarget.header("x-test")));
        assertThat(report(List.of(test)).getProblems()).extracting(Problem::errorTemplate).containsExactly("Rejected <INPUT> on route");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Champ «%s» obligatoire ici", "الحقل '%s' غير صالح", "Поле '%s' не задано", "欄位 '%s' 不存在 ！"})
    void shouldRecognizeARepeatedSlotAcrossScripts(String pattern) {
        var first = failure(422, pattern.formatted("αριθμός"), "αριθμός");
        var second = failure(422, pattern.formatted("名前"), "名前");
        var both = report(List.of(first, second));
        assertThat(both.getProblems()).hasSize(1);
        assertThat(compare(report(List.of(first)), both).unchangedOccurrences()).hasSize(1);
    }

    @Test
    void shouldKeepOppositeRulesAndDistinctMethodsSeparateEvenInTheReport() {
        String xml = "<error><message>year must be %s than or equal to 2000</message></error>";
        var min = failure(400, xml.formatted("greater"), "year");
        var max = failure(400, xml.formatted("less"), "year");
        var getId = failure(500, "Cannot invoke Order.getId() on object", "");
        var getTotal = failure(500, "Cannot invoke Order.getTotal() on object", "");
        var before = report(List.of(min, getId));
        var after = report(List.of(min, max, getId, getTotal));
        assertThat(after.getProblems()).hasSize(4);
        assertThat(compare(before, after).newOccurrences()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"]}}", "],\"message\":\"cut", ",{\"location\":\"partial"})
    void shouldKeepDistinctServerLocationsWhenInputAndListMaskingEraseAllOtherDifferences(String suffix) {
        String body = """
                {"error":{"errors":[{"location":"%s","message":"Invalid '%s'. Options: [%s]"}""" + suffix;
        var first = failure(400, body.formatted("request.getOrder()", "foo-1", "date, title"), "");
        var other = failure(400, body.formatted("safeSearch", "bar-2", "none, strict"), "");
        first.getRequest().setUrl("/orders?q=foo-1");
        other.getRequest().setUrl("/orders?q=bar-2");
        var before = report(List.of(first));
        var after = report(List.of(first, other));
        assertThat(after.getProblems()).hasSize(2);
        assertThat(compare(before, after).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldRetainValidationCodesInHierarchicalLists() {
        var one = failure(400, "Invalid [Size.bean.name,Size.name,Size] in request", "name");
        var two = failure(400, "Invalid [NotNull.bean.name,NotNull.name,NotNull] in request", "name");
        assertThat(report(List.of(one, two)).getProblems()).hasSize(2);
        assertThat(compare(report(List.of(one)), report(List.of(two))).regression()).isTrue();
    }

    @Test
    void shouldProduceTheSameTemplatesForUnevenRepetitionAndDifferentOrder() {
        var a = failure(500, "backend cache failed", "");
        var b = failure(500, "backend ledger failed", "");
        var c = failure(500, "backend cache unavailable", "");
        var first = report(List.of(a, b, c));
        var second = report(List.of(c, b, a, a, a));
        assertThat(first.getProblems()).extracting(Problem::id)
                .containsExactlyInAnyOrderElementsOf(second.getProblems().stream().map(Problem::id).toList());
    }

    static Stream<Arguments> crashPairs() {
        return ErrorBodyFixturesTest.byStack().entrySet().stream()
                .filter(entry -> entry.getValue().stream().anyMatch(f -> f.file().contains("/crash-")))
                .map(entry -> Arguments.of(entry.getKey(), entry.getValue().stream().filter(f -> f.file().contains("/crash-")).toList()));
    }

    /** Replay the full captured bodies on one operation. Targets are synthetic, including deliberate name collisions. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("crashPairs")
    void shouldCompareCrashSitesIndependentlyOfEchoedInputs(String stack, List<Fixture> crashes) {
        assertThat(crashes).as(stack).hasSize(4);
        var echoes = crashes.stream().filter(f -> f.file().contains("crash-echo")).map(MessageGroupingTest::crash).toList();
        var current = report(crashes.reversed().stream().map(MessageGroupingTest::crash).toList());
        var delta = compare(report(echoes), current);
        int causes = (int) crashes.stream().map(Fixture::group).distinct().count();
        assertThat(current.getProblems()).hasSize(causes);
        assertThat(delta.newOccurrences()).hasSize(causes - 1);
        assertThat(delta.unchangedOccurrences()).hasSize(1);
        assertThat(delta.fixedOccurrences()).isEmpty();
        assertThat(delta.regression()).isEqualTo(causes > 1);
    }

    private static CatsTestCase crash(Fixture fixture) {
        var test = failure(fixture.status(), fixture.body(), "");
        String file = fixture.file();
        String field = file.contains("crash-echo") ? "q" : file.contains("crash-id") ? "id" : "name";
        test.getRequest().setUrl(fixture.request().get("url"));
        test.getRequestProvenance().addMutationTargets(List.of(RequestTarget.query(field)));
        return test;
    }

    private static CatsTestCase duplicate(String field) {
        return failure(500, "{\"errors\":[\"duplicate '" + field + "' key\"]}", field);
    }

    @Test
    void shouldBoundFalseMergesAndSplitsIndependently() throws IOException {
        var falseMerges = new ArrayList<String>();
        var falseSplits = new ArrayList<String>();
        var pairs = samples().stream().collect(Collectors.groupingBy(Sample::api));
        assertThat(pairs).hasSize(24);
        pairs.forEach((name, pair) -> {
            assertThat(pair).hasSize(2);
            boolean same = pair.getFirst().label().equals(pair.getLast().label());
            var tests = pair.stream().map(Sample::test).toList();
            boolean merged = report(tests).getProblems().size() == 1;
            if (same && !merged) {
                falseSplits.add(name);
            } else if (!same && merged) {
                falseMerges.add(name);
            }
        });
        assertThat(falseMerges).isSubsetOf("ambiguous", "unquoted");
        // A bare identifier, absent provenance, or an ambiguous position may require more observations.
        assertThat(falseSplits).isSubsetOf("short", "no-target", "Vault", "ja", "alias");
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate key '%s' in object", "duplicate '%s' key", "Regla «%s» no válida", "Fehler [%s] im Dokument"})
    void shouldLearnEmbeddedFieldsWithNoFuzzerSpecificMetadata(String pattern) {
        var tests = List.of("key", "email", "address").stream()
                .map(field -> failure(500, pattern.formatted(field), field)).toList();
        var result = report(tests);
        assertThat(result.getProblems()).singleElement().satisfies(problem -> assertThat(problem.errorTemplate()).contains("<FIELD>"));
        assertThat(compare(report(tests.subList(0, 2)), result).unchangedOccurrences()).hasSize(1);
        assertThat(compare(result, report(tests.reversed())).fixedOccurrences()).isEmpty();
    }

    @Test
    void shouldNeverHideDistinctVariantsInTheComparison() throws IOException {
        var pairs = samples().stream().collect(Collectors.groupingBy(Sample::api));
        pairs.forEach((name, pair) -> {
            if (!pair.getFirst().label().equals(pair.getLast().label())) {
                var before = report(List.of(pair.getFirst().test()));
                var after = report(pair.stream().map(Sample::test).toList());
                assertThat(compare(before, after).newOccurrences()).as(name).hasSize(1);
            }
        });
    }

    private static List<Sample> samples() throws IOException {
        try (var stream = Objects.requireNonNull(MessageGroupingTest.class.getResourceAsStream("/error-bodies/mutations.jsonl"))) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(line -> JsonUtils.GSON.fromJson(line, Sample.class)).toList();
        }
    }

    private record Sample(String api, int status, String body, List<String> mutationTargets, String label) {
        CatsTestCase test() {
            var test = failure(status, body, "");
            var fields = mutationTargets.stream().map(target -> target.substring("body.".length())).map(RequestTarget::body).toList();
            test.getRequestProvenance().addMutationTargets(fields);
            return test;
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "upstream call failed on pod orders-7d9f8b6c5-xk2pq|upstream call failed on pod orders-7d9f8b6c5-zb4mq|upstream call failed on pod orders-5c4b8d2f9-qq7rt",
            "session Qx7vB2mK9pLz expired|session Hn4cT8wR1sJd expired|session Pz3kW9bN2xVf expired",
            "Error ref: ERR-9f8a7b expired|Error ref: ERR-1c2d3e expired|Error ref: ERR-77aa3c expired",
            "Deadlock detected (txn 0x7f3a9c2b)|Deadlock detected (txn 0x1b2c3d4e)|Deadlock detected (txn 0x6a5b4c3d)",
            "Timeout after 30012ms|Timeout after 30577ms|Timeout after 29874ms"})
    void shouldNotReportANewFailureForAnotherVolatileValue(String first, String second, String third) {
        var baseline = report(List.of(failure(500, first, ""), failure(500, second, "")));
        var delta = compare(baseline, report(List.of(failure(500, first, ""), failure(500, third, ""))));
        assertThat(delta.newOccurrences()).isEmpty();
        assertThat(delta.fixedOccurrences()).isEmpty();
        assertThat(delta.regression()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"550e8400-e29b-41d4-a716-44665544000%d", "01HZX3NDEKTSV4RRFFQ69G5FA%d", "orders/98765%d/conflict"})
    void shouldIgnorePerOccurrenceSegmentsOfProblemTypes(String segment) {
        String body = "{\"type\":\"https://api.test/errors/%s\",\"title\":\"Conflict\",\"detail\":\"Order exists\"}";
        var tests = IntStream.range(1, 4).mapToObj(index -> failure(409, body.formatted(segment.formatted(index)), "")).toList();
        assertThat(report(tests).getProblems()).hasSize(1);
        assertThat(compare(report(tests.subList(0, 1)), report(tests.subList(1, 3))).newOccurrences()).isEmpty();
    }

    @Test
    void shouldGroupAspNetValidationErrorsThatRepeatThePropertyName() {
        String body = "{\"title\":\"One or more validation errors occurred.\",\"status\":400,\"errors\":{\"%1$s\":[\"The %1$s field is required.\"]}}";
        var tests = List.of("name", "email", "title").stream().map(field -> {
            var test = failure(400, body.formatted(StringUtils.capitalize(field)), field);
            test.getRequest().setPayload("{\"name\":\"a\",\"email\":\"b\",\"title\":\"c\"}");
            return test;
        }).toList();
        assertThat(report(tests).getProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.errorTemplate()).contains("<FIELD>: The <FIELD> field is required."));
    }

    @Test
    void shouldNotLetAnObfuscatedRequestKeyChangeTheLocationOfAnIdenticalResponse() {
        String body = "{\"status\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"property\":\"name\",\"message\":\"must not be blank\"}]}";
        var obfuscated = failure(422, body, "");
        obfuscated.getRequest().setPayload("{\"na\u200Cme\":\"x\"}");
        var empty = failure(422, body, "");
        assertThat(report(List.of(obfuscated, empty)).getProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.errorTemplate()).isEqualTo("name: must not be blank"));
    }

    @Test
    void shouldGroupGoValidatorErrorsAndTheirCombinations() {
        String violation = "Key: 'User.%1$s' Error:Field validation for '%1$s' failed on the 'required' tag";
        var name = failure(400, violation.formatted("Name"), "name");
        var email = failure(400, violation.formatted("Email"), "email");
        var both = failure(400, violation.formatted("Name") + "\n" + violation.formatted("Email"), "");
        both.getRequestProvenance().addMutationTargets(List.of(RequestTarget.body("name"), RequestTarget.body("email")));
        assertThat(report(List.of(name, email, both)).getProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.errorTemplate()).isEqualTo("<FIELD>: Field validation failed on the 'required' tag"));
    }

    @Test
    void shouldGroupTheSubjectWhenTheRuleRepeatsTheFieldName() {
        var email = failure(400, "{\"message\":[\"email must be an email\"],\"error\":\"Bad Request\"}", "email");
        var contact = failure(400, "{\"message\":[\"contact must be an email\"],\"error\":\"Bad Request\"}", "contact");
        assertThat(report(List.of(email, contact)).getProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.errorTemplate()).isEqualTo("Bad Request: <FIELD> must be an email"));
        var hibernate = failure(400, "email: must be a well-formed email address", "email");
        var other = failure(400, "contact: must be a well-formed email address", "contact");
        assertThat(report(List.of(hibernate, other)).getProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.errorTemplate()).isEqualTo("<FIELD>: must be a well-formed email address"));
    }

    @Test
    void shouldCollapseCombinationsOfRemovedFieldsIntoTheEstablishedRule() {
        List<String> fields = List.of("name", "email", "title");
        List<CatsTestCase> tests = IntStream.range(1, 8).mapToObj(mask -> IntStream.range(0, 3).filter(bit -> (mask & (1 << bit)) != 0)
                .mapToObj(fields::get).toList()).map(MessageGroupingTest::missing).toList();
        var all = report(tests);
        assertThat(all.getProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.errorTemplate()).isEqualTo("<FIELD> is required"));
        assertThat(compare(report(tests.subList(0, 4)), all).newOccurrences()).isEmpty();
        var unsupported = missing(List.of("name", "email"));
        assertThat(report(List.of(unsupported)).getProblems()).extracting(Problem::errorTemplate)
                .containsExactly("'email' is required; 'name' is required");
    }

    private static CatsTestCase missing(List<String> fields) {
        String body = "{\"errors\":[" + String.join(",", fields.stream().map("\"'%s' is required\""::formatted).toList()) + "]}";
        var test = failure(400, body, "");
        test.getRequestProvenance().addMutationTargets(fields.stream().map(RequestTarget::body).toList());
        return test;
    }

    @Test
    void shouldMatchACrashSiteWhoseLineMovedButReportAnAdditionalLine() {
        String trace = "java.lang.NullPointerException: boom\n\tat com.acme.orders.OrderService.create(OrderService.java:%d)";
        var moved = compare(report(List.of(failure(500, trace.formatted(42), ""))), report(List.of(failure(500, trace.formatted(43), ""))));
        assertThat(moved.unchangedOccurrences()).singleElement().satisfies(item -> assertThat(item.matchedBy()).isEqualTo(MatchedBy.PATTERN));
        assertThat(moved.newOccurrences()).isEmpty();
        var added = compare(report(List.of(failure(500, trace.formatted(42), ""))),
                report(List.of(failure(500, trace.formatted(42), ""), failure(500, trace.formatted(80), ""))));
        assertThat(added.newOccurrences()).singleElement().satisfies(item -> assertThat(item.title()).contains("OrderService.java:80"));
    }

    private static Stream<Arguments> crashSitesUnderOtherRoots() {
        return Stream.of(
                Arguments.of("Traceback (most recent call last):\n  File \"%s/src/orders.py\", line 42, in create\nValueError: %s", "/builds/x/repo", "/app"),
                Arguments.of("TypeError: %2$s\n    at create (%1$s/src/orders.js:42:7)", "/builds/x/repo", "/usr/src/app"));
    }

    @ParameterizedTest
    @MethodSource("crashSitesUnderOtherRoots")
    void shouldMatchACrashSiteDeployedUnderAnotherRoot(String trace, String buildRoot, String deployRoot) {
        var delta = compare(report(List.of(failure(500, trace.formatted(buildRoot, "bad order"), ""))),
                report(List.of(failure(500, trace.formatted(deployRoot, "bad order total"), ""))));
        assertThat(delta.newOccurrences()).isEmpty();
        assertThat(delta.fixedOccurrences()).isEmpty();
        assertThat(delta.unchangedOccurrences()).hasSize(1);
    }

    @Test
    void shouldKeepTheSarifFingerprintWhenTheLearnedProblemChanges() {
        var alone = report(List.of(failure(500, "backend cache failed", "")));
        var merged = report(List.of(failure(500, "backend cache failed", ""), failure(500, "backend ledger failed", "")));
        assertThat(alone.getProblems().getFirst().id()).isNotEqualTo(merged.getProblems().getFirst().id());
        SarifResult first = sarif(alone).getFirst();
        List<SarifResult> second = sarif(merged);
        assertThat(second.getFirst().partialFingerprints()).isEqualTo(first.partialFingerprints());
        assertThat(second.getLast().partialFingerprints()).isNotEqualTo(first.partialFingerprints());
        assertThat(second.getFirst().properties()).containsEntry("problemId", merged.getProblems().getFirst().id())
                .containsKey("comparisonKey");
    }

    @Test
    void shouldKeepSarifFingerprintsStableAcrossLineShiftsFuzzersAndSingleRunFieldCounts() {
        var line42 = failure(500, "IllegalStateException: broken\n\tat com.acme.OrderService.charge(OrderService.java:42)", "");
        var line59 = failure(500, "IllegalStateException: broken\n\tat com.acme.OrderService.charge(OrderService.java:59)", "");
        line59.setFuzzer("RemoveFields");
        SarifResult firstCrash = sarif(report(List.of(line42))).getFirst();
        SarifResult movedCrash = sarif(report(List.of(line59))).getFirst();
        assertThat(movedCrash.partialFingerprints()).isEqualTo(firstCrash.partialFingerprints());

        var oneField = report(List.of(failure(400, "firstName must not be blank", "firstName")));
        var twoFields = report(List.of(
                failure(400, "firstName must not be blank", "firstName"),
                failure(400, "lastName must not be blank", "lastName")));
        assertThat(sarif(twoFields).getFirst().partialFingerprints())
                .isEqualTo(sarif(oneField).getFirst().partialFingerprints());
    }

    private static List<SarifResult> sarif(CatsTestReport report) {
        var findings = new SarifReportBuilder.SarifFindings(report.getProblems(), ComparisonUnits.keysByTestId(report.getProblems()));
        return SarifReportBuilder.build(report.getTestCases(), findings, new SarifReportBuilder.SarifBuildContext("1", null, null, null))
                .runs().getFirst().results();
    }

    @Test
    void shouldMergeIdenticalVariantsAndKeepEveryTestOfCombinedSides() {
        var first = failure(400, "unknown 'token'", "token");
        var second = failure(400, "unknown 'token'", "");
        var target = report(List.of(first, second));
        assertThat(target.getProblems().getFirst().occurrences().getFirst().messageVariants()).singleElement()
                .satisfies(variant -> assertThat(variant.testIds()).containsExactly("Test 1", "Test 2"));
        assertThat(compare(target, target).unchangedOccurrences()).singleElement()
                .satisfies(item -> assertThat(item.fuzzers()).containsExactly("Fields"));
    }

    @Test
    void shouldCompareProblemsWithoutRecordedReasons() {
        var current = report(List.of(failure(422, "Rejected", "")));
        var json = JsonUtils.GSON.toJsonTree(current).getAsJsonObject();
        json.getAsJsonArray("problems").get(0).getAsJsonObject().add("reasons", new JsonArray());
        var edited = JsonUtils.GSON.fromJson(json, CatsTestReport.class);
        assertThat(compare(edited, edited).unchangedOccurrences()).hasSize(1);
    }

    @Test
    void shouldReportACrashAsNewAcrossSeedsButOnlyConfirmAFixWithTheSameRequest() {
        var crash = exchange(500, "/pets/7", "{\"name\":\"a\",\"nickname\":\"b\"}", "Ledger write failed");
        var baseline = report(List.of(exchange(200, "/pets/3", "{\"name\":\"a\"}", "")));
        var target = report(List.of(crash));
        var added = compare(baseline, target);
        assertThat(added.newOccurrences()).singleElement().satisfies(item -> assertThat(item.title()).contains("Ledger"));
        assertThat(added.regression()).isTrue();
        assertThat(compare(target, baseline).notComparable()).singleElement()
                .satisfies(item -> assertThat(item.reason()).isEqualTo(NotComparableReason.DIFFERENT_REQUEST));
        var resent = report(List.of(exchange(200, "/pets/7", "{\"name\":\"a\",\"nickname\":\"b\"}", "")));
        assertThat(compare(target, resent).fixedOccurrences()).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"404,/pets/{petId},400 404 422,PRECONDITION_NOT_MET", "404,/pets/{petId},404 400 405 422,PRECONDITION_NOT_MET",
            "404,/pets/{petId},404 405 410,", "404,/pets,400 404 422,", "409,/pets/{petId},400 404 422,"})
    void shouldNotTreatAMissingResourceAsEvidence(int status, String contractPath, String expected, NotComparableReason reason) {
        var crash = exchange(500, "/pets/7", "{}", "Ledger write failed");
        var missing = exchange(status, "/pets/7", "{}", "");
        List.of(crash, missing).forEach(test -> test.setContractPath(contractPath));
        missing.recordExpectedResponse(new ExpectedResponse(List.of(expected.split(" "))));
        var target = report(List.of(crash));
        var other = report(List.of(missing));
        var added = compare(other, target);
        var fixed = compare(target, other);
        assertThat(added.newOccurrences()).hasSize(reason == null ? 1 : 0);
        assertThat(fixed.fixedOccurrences()).hasSize(reason == null ? 1 : 0);
        assertThat(Stream.concat(added.notComparable().stream(), fixed.notComparable().stream())).map(OccurrenceDelta::reason)
                .containsOnly(reason == null ? new NotComparableReason[0] : new NotComparableReason[]{reason});
    }

    @ParameterizedTest
    @CsvSource({"401,200 201,PRECONDITION_NOT_MET", "403,200 201,",
            "429,200 201,PRECONDITION_NOT_MET", "503,200 201,PRECONDITION_NOT_MET",
            "953,200 201,PRECONDITION_NOT_MET", "401,401 403,", "403,401 403,"})
    void shouldNotTreatUnexpectedAuthOrInfrastructureBlocksAsEvidence(int evidenceStatus, String expected, NotComparableReason reason) {
        var crash = exchange(500, "/orders", "{}", "Ledger write failed");
        var otherSide = exchange(evidenceStatus, "/orders", "{}", "");
        List.of(crash, otherSide).forEach(test -> test.setContractPath("/orders"));
        otherSide.recordExpectedResponse(new ExpectedResponse(List.of(expected.split(" "))));
        var target = report(List.of(crash));
        var other = report(List.of(otherSide));
        var added = compare(other, target);
        var fixed = compare(target, other);
        assertThat(added.newOccurrences()).hasSize(reason == null ? 1 : 0);
        assertThat(fixed.fixedOccurrences()).hasSize(reason == null ? 1 : 0);
        assertThat(Stream.concat(added.notComparable().stream(), fixed.notComparable().stream())).map(OccurrenceDelta::reason)
                .containsOnly(reason == null ? new NotComparableReason[0] : new NotComparableReason[]{reason});
    }

    @ParameterizedTest
    @CsvSource({"401,200", "404,200", "429,200", "503,200", "200,401", "200,404", "200,429", "200,503"})
    void shouldNotConfirmAFixOrRegressionFromBlockedMappedEvidence(int wire, int effective) {
        var crash = report(List.of(exchange(500, "/pets/7", "{}", "Ledger write failed")));
        var blocked = report(List.of(mappedExchange(wire, effective)));

        ComparisonResult fixed = compare(crash, blocked);
        ComparisonResult added = compare(blocked, crash);

        assertThat(fixed.fixedOccurrences()).isEmpty();
        assertThat(added.newOccurrences()).isEmpty();
        assertThat(Stream.concat(fixed.notComparable().stream(), added.notComparable().stream()))
                .extracting(OccurrenceDelta::reason).containsExactly(NotComparableReason.PRECONDITION_NOT_MET,
                        NotComparableReason.PRECONDITION_NOT_MET);
    }

    private static CatsTestCase mappedExchange(int wire, int effective) {
        var test = exchange(200, "/pets/7", "{}", "");
        var mapping = new ResponseStatusMappingConfig("code", Set.of(wire), Map.of());
        var response = CatsResponse.builder().responseCode(wire).body("{\"code\":%d}".formatted(effective)).build();
        test.setResponse(ResponseStatusMapper.resolve(response, mapping));
        test.recordExpectedResponse(new ExpectedResponse(List.of("200")));
        return test;
    }

    @Test
    void shouldTreatAMappedAuthBlockedSeedAsEvidenceThatTheOperationWasBlocked() {
        var seed = mappedExchange(403, 200);
        seed.setFuzzer("HappyPath");
        seed.setScenario("Happy path");
        var blocked = report(List.of(seed, mappedExchange(403, 200)));
        var crash = report(List.of(exchange(500, "/pets/7", "{}", "Ledger write failed")));

        assertThat(compare(crash, blocked).notComparable()).singleElement()
                .satisfies(item -> assertThat(item.reason()).isEqualTo(NotComparableReason.PRECONDITION_NOT_MET));
    }

    @Test
    void shouldTreat403AsAuthBlockOnlyWhenOperationSeedAlsoFailedAuth() {
        var targetCrash = exchange(500, "/orders", "{}", "Ledger write failed");
        targetCrash.setContractPath("/orders");
        var base403 = exchange(403, "/orders", "{}", "");
        base403.setContractPath("/orders");
        base403.recordExpectedResponse(new ExpectedResponse(List.of("400", "404", "422")));

        var okSeed = exchange(200, "/orders", "{}", "{}");
        okSeed.setContractPath("/orders");
        okSeed.setFuzzer("HappyPath");
        okSeed.setScenario("Happy path");
        var authWorking = compare(report(List.of(okSeed, base403)), report(List.of(targetCrash)));
        assertThat(authWorking.regression()).isTrue();
        assertThat(authWorking.newOccurrences()).hasSize(1);

        var blockedSeed = exchange(403, "/orders", "{}", "");
        blockedSeed.setContractPath("/orders");
        blockedSeed.setFuzzer("HappyPath");
        blockedSeed.setScenario("Happy path");
        var authBroken = compare(report(List.of(blockedSeed, base403)), report(List.of(targetCrash)));
        assertThat(authBroken.regression()).isFalse();
        assertThat(authBroken.notComparable()).singleElement()
                .satisfies(delta -> assertThat(delta.reason()).isEqualTo(NotComparableReason.PRECONDITION_NOT_MET));
    }

    @Test
    void shouldTreatMidRunTokenExpiry401AsBlockedUnlessALaterTestOnTheOperationReachedLogic() {
        var targetCrash = exchange(500, "/orders", "{}", "Ledger write failed");
        targetCrash.setContractPath("/orders");
        var okSeed = exchange(200, "/orders", "{}", "{}");
        okSeed.setContractPath("/orders");
        okSeed.setFuzzer("HappyPath");
        okSeed.setScenario("Happy path");
        var expired401 = exchange(401, "/orders", "{}", "");
        expired401.setContractPath("/orders");
        expired401.recordExpectedResponse(new ExpectedResponse(List.of("200", "201")));

        var tokenExpired = compare(report(List.of(okSeed, expired401)), report(List.of(targetCrash)));
        assertThat(tokenExpired.regression()).isFalse();
        assertThat(tokenExpired.notComparable()).singleElement()
                .satisfies(delta -> assertThat(delta.reason()).isEqualTo(NotComparableReason.PRECONDITION_NOT_MET));

        var laterOk = exchange(200, "/orders", "{}", "{}");
        laterOk.setContractPath("/orders");
        laterOk.setScenario("Send another scenario");
        var tokenStillValid = compare(report(List.of(okSeed, expired401, laterOk)), report(List.of(targetCrash)));
        assertThat(tokenStillValid.regression()).isTrue();
        assertThat(tokenStillValid.newOccurrences()).hasSize(1);
    }

    @Test
    void shouldCountAnotherMissingResourceAsEvidence() {
        var missing = exchange(404, "/pets/7", "{}", "{\"error\":\"Pet 7 not found\"}");
        var other = exchange(404, "/pets/3", "{}", "{\"error\":\"Owner 3 not found\"}");
        other.setResult("error");
        assertThat(compare(report(List.of(missing)), report(List.of(other))).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldRequireTheSameRequestOnlyWhenTheBaselineGotDifferentStatusesNotWhenTargetPartiallyRegressed() {
        var target = report(List.of(exchange(500, "/pets/39", "{}", "Ledger write failed")));
        var unstable = report(List.of(exchange(404, "/pets/9091", "{}", ""), exchange(400, "/pets/-1002", "{}", "")));
        assertThat(compare(unstable, target).notComparable()).singleElement()
                .satisfies(item -> {
                    assertThat(item.reason()).isEqualTo(NotComparableReason.UNSTABLE_SCENARIO);
                    assertThat(item.reasonDetail()).contains("baseline got mixed HTTP statuses [400, 404] across 2 tests");
                });
        var resent = report(List.of(exchange(404, "/pets/9091", "{}", ""), exchange(400, "/pets/39", "{}", "")));
        assertThat(compare(resent, target).newOccurrences()).hasSize(1);
        var partialRegression = report(List.of(exchange(500, "/pets/39", "{}", "Ledger write failed"), exchange(400, "/pets/-5", "{}", "")));
        var diff = compare(report(List.of(exchange(400, "/pets/-7", "{}", ""))), partialRegression);
        assertThat(diff.regression()).isTrue();
        assertThat(diff.newOccurrences()).hasSize(1);
        assertThat(diff.notComparable()).isEmpty();
    }

    @Test
    void shouldDetectNewRegressionOnOneOfVariantWithoutMarkingScenarioUnstable() {
        var baseCard = happyPath(201, "[{\"payload\":{\"type\":\"CARD\",\"number\":\"4111\"}}]", "{}");
        var baseAddress = happyPath(201, "[{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Elm\",\"city\":\"Austin\"}}]", "{}");
        var targetCard = happyPath(201, "[{\"payload\":{\"type\":\"CARD\",\"number\":\"5500\"}}]", "{}");
        var targetAddress = happyPath(500, "[{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Oak\",\"city\":\"Boston\"}}]",
                "{\"error\":\"Address geocoder crashed\"}");

        var diff = compare(report(List.of(baseCard, baseAddress), List.of("payload#type")),
                report(List.of(targetCard, targetAddress), List.of("payload#type")));
        assertThat(diff.regression()).isTrue();
        assertThat(diff.newOccurrences()).hasSize(1);
        assertThat(diff.notComparable()).isEmpty();
    }

    @Test
    void shouldDistinguishIdenticalFieldOneOfVariantsByDeclaredDiscriminator() {
        var baseDebit = happyPath(201, "{\"payload\":{\"type\":\"DEBIT\",\"number\":\"4111\"}}", "{}");
        var baseCredit = happyPath(201, "{\"payload\":{\"type\":\"CREDIT\",\"number\":\"4111\"}}", "{}");
        var targetDebit = happyPath(201, "{\"payload\":{\"type\":\"DEBIT\",\"number\":\"5500\"}}", "{}");
        var targetCredit = happyPath(500, "{\"payload\":{\"type\":\"CREDIT\",\"number\":\"5500\"}}",
                "{\"error\":\"Credit processor crashed\"}");

        var diff = compare(report(List.of(baseDebit, baseCredit), List.of("payload#type")),
                report(List.of(targetDebit, targetCredit), List.of("payload#type")));
        assertThat(diff.regression()).isTrue();
        assertThat(diff.newOccurrences()).hasSize(1);
        assertThat(diff.notComparable()).isEmpty();
    }

    @Test
    void shouldDetectNewRegressionWhenNewOneOfVariantFailsWhileBaselineVariantsAllSucceeded() {
        var baseCard = happyPath(201, "{\"payload\":{\"type\":\"CARD\",\"number\":\"4111\"}}", "{}");
        var basePerson = happyPath(201, "{\"payload\":{\"type\":\"PERSON\",\"name\":\"Ada\"}}", "{}");
        var targetCard = happyPath(201, "{\"payload\":{\"type\":\"CARD\",\"number\":\"5500\"}}", "{}");
        var targetCrypto = happyPath(500, "{\"payload\":{\"type\":\"CRYPTO\",\"wallet\":\"0xabc\"}}",
                "{\"error\":\"Crypto processor crashed\"}");

        var diff = compare(report(List.of(baseCard, basePerson), List.of("payload#type")),
                report(List.of(targetCard, targetCrypto), List.of("payload#type")));
        assertThat(diff.regression()).isTrue();
        assertThat(diff.newOccurrences()).hasSize(1);
    }

    @Test
    void shouldStillMarkBaselineMixedStatusesInSameShapeUnstableWithoutCountingOtherVariants() {
        var baseCard = happyPath(201, "{\"payload\":{\"type\":\"CARD\",\"number\":\"4111\"}}", "{}");
        var baseAddressOk = happyPath(201, "{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Elm\"}}", "{}");
        var baseAddressBad = happyPath(400, "{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Maple\"}}", "{}");
        var targetCard = happyPath(201, "{\"payload\":{\"type\":\"CARD\",\"number\":\"5500\"}}", "{}");
        var targetAddressConflict = happyPath(409, "{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Pine\"}}",
                "{\"error\":\"Address token conflict\"}");
        targetAddressConflict.setResult("error");

        var diff = compare(report(List.of(baseCard, baseAddressOk, baseAddressBad), List.of("payload#type")),
                report(List.of(targetCard, targetAddressConflict), List.of("payload#type")));
        assertThat(diff.regression()).isFalse();
        assertThat(diff.notComparable()).singleElement()
                .satisfies(item -> {
                    assertThat(item.reason()).isEqualTo(NotComparableReason.UNSTABLE_SCENARIO);
                    assertThat(item.reasonDetail()).contains("baseline got mixed HTTP statuses [201, 400] across 2 tests");
                });
    }

    @Test
    void shouldFailOnPartialTargetFailureWithinSameShapeWhenBaselineWasConsistent() {
        var baseAddress = happyPath(201, "{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Elm\"}}", "{}");
        var targetAddressOk = happyPath(201, "{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Oak\"}}", "{}");
        var targetAddressCrash = happyPath(500, "{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Pine\"}}",
                "{\"error\":\"Address geocoder crashed\"}");

        var diff = compare(report(List.of(baseAddress), List.of("payload#type")),
                report(List.of(targetAddressOk, targetAddressCrash), List.of("payload#type")));
        assertThat(diff.regression()).isTrue();
        assertThat(diff.newOccurrences()).hasSize(1);
        assertThat(diff.notComparable()).isEmpty();
    }

    @Test
    void shouldFallBackToScenarioMatchingWhenComparingLegacyReportWithoutRequestShapes() {
        var legacyBase = legacyReport(List.of(happyPath(201, "{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Elm\"}}", "{}")));
        var modernTarget = report(List.of(happyPath(500, "{\"payload\":{\"type\":\"ADDRESS\",\"street\":\"Oak\"}}",
                "{\"error\":\"Address geocoder crashed\"}")), List.of("payload#type"));

        var diff = compare(legacyBase, modernTarget);
        assertThat(diff.regression()).isTrue();
        assertThat(diff.newOccurrences()).hasSize(1);
    }

    @Test
    void shouldOnlyReportANewTransportFailureForTheSameRequest() {
        var reset = exchange(958, "/pets/7", "{}", "");
        reset.setResult("error");
        reset.setResultReason("Connection reset");
        var target = report(List.of(reset));
        assertThat(compare(report(List.of(exchange(400, "/pets/3", "{}", ""))), target).notComparable()).singleElement()
                .satisfies(item -> assertThat(item.reason()).isEqualTo(NotComparableReason.DIFFERENT_REQUEST));
        assertThat(compare(report(List.of(exchange(400, "/pets/7", "{}", ""))), target).newOccurrences()).hasSize(1);
    }

    @Test
    void shouldCheckTheEvidenceOfANewAcceptedFieldForThatFieldOnly() {
        var target = report(List.of(accepted("name"), accepted("note")));
        assertThat(target.getProblems().getFirst().occurrences().getFirst().fields())
                .extracting(Problem.FieldCount::field, Problem.FieldCount::testIds)
                .containsExactly(tuple("body.name", List.of("Test 1")), tuple("body.note", List.of("Test 2")));
        var onlyName = report(List.of(accepted("name")));
        assertThat(compare(onlyName, target).newOccurrences()).isEmpty();
        assertThat(compare(onlyName, target).notComparable()).singleElement()
                .satisfies(item -> assertThat(item.field()).isEqualTo("body.note"));
        var rejectedNote = accepted("note");
        rejectedNote.setResult("success");
        rejectedNote.setResponse(CatsResponse.builder().responseCode(400).body("{}").build());
        var regressed = compare(report(List.of(accepted("name"), rejectedNote)), target);
        assertThat(regressed.regression()).isTrue();
        assertThat(regressed.newOccurrences()).singleElement()
                .satisfies(item -> assertThat(item.field()).isEqualTo("body.note"));
    }

    @Test
    void shouldGateAKnownWarningOnlyWhenTheBaselineRanTheScenarioThatNowFails() {
        var warning = failure(409, "{\"code\":\"ORD-17\",\"message\":\"Order locked\"}", "");
        warning.setResult("warn");
        var error = failure(409, "{\"code\":\"ORD-17\",\"message\":\"Order locked\"}", "");
        var delta = compare(report(List.of(warning)), report(List.of(error)));
        assertThat(delta.escalatedOccurrences()).singleElement().satisfies(item -> assertThat(item.level()).isEqualTo("error"));
        assertThat(delta.regression()).isTrue();
        var otherScenario = failure(409, "{\"code\":\"ORD-17\",\"message\":\"Order locked\"}", "");
        otherScenario.setScenario("Send an unrelated value");
        var sampled = compare(report(List.of(warning)), report(List.of(warning, otherScenario)));
        assertThat(sampled.escalatedOccurrences()).isEmpty();
        assertThat(sampled.unchangedOccurrences()).hasSize(1);
        assertThat(sampled.regression()).isFalse();
    }

    @Test
    void shouldCountAMultiFieldTestOnceAndKeepTestsWithoutAField() {
        var both = accepted("name");
        both.getRequestProvenance().addMutationTargets(List.of(RequestTarget.body("note")));
        var none = failure(200, "{\"id\":1}", "");
        none.setScenario("Send an invalid body");
        none.setResultReason("Unexpected response code: 200");
        var report = report(List.of(both, none));
        assertThat(report.getProblems()).singleElement().satisfies(problem -> assertThat(problem.testCount()).isEqualTo(2));
        assertThat(compare(report, report).unchangedOccurrences())
                .extracting(OccurrenceDelta::field)
                .containsExactlyInAnyOrder("body.name", "body.note", "");
        assertThat(ComparisonUnits.keysByTestId(report.getProblems())).containsOnlyKeys("Test 1", "Test 2");
        var rejected = failure(400, "{}", "");
        rejected.setScenario("Send an invalid body");
        rejected.setResult("success");
        assertThat(compare(report(List.of(both)), report).newOccurrences()).isEmpty();
        assertThat(compare(report(List.of(both, rejected)), report).newOccurrences()).singleElement()
                .satisfies(item -> assertThat(item.field()).isEmpty());
    }

    @Test
    void shouldGateNewResponseSchemaViolationsSeparatelyFromBaselinedViolations() {
        var createdAt = schemaViolation("$.createdAt: '2026-12-16T10:00:00Z' does not match format date-time", "Send valid order");
        var total = schemaViolation("$.total: integer found, string expected", "Send order with total");
        var passedTotal = schemaViolation("", "Send order with total");
        passedTotal.setResult("success");
        passedTotal.setResultReason("All good");

        var baseline = report(List.of(createdAt, passedTotal));
        var target = report(List.of(createdAt, total));
        var delta = compare(baseline, target);

        assertThat(delta.regression()).isTrue();
        assertThat(delta.unchangedOccurrences()).hasSize(1);
        assertThat(delta.newOccurrences()).singleElement()
                .satisfies(item -> assertThat(item.title()).contains("$.total: integer found, string expected"));
    }

    @Test
    void shouldDeduplicateRepeatedArrayItemSchemaViolationsAndNotTruncateLaterViolations() {
        String longFirst = "$.veryLongFieldNameForComplianceAuditMetadataRecordPayloadWithDetailedConstraintExplanation.value: string found, integer expected";
        var oneBadItem = schemaViolation("$.items[0].price: string found, number expected", "Send order");
        var twoBadItems = schemaViolation("$.items[0].price: string found, number expected; $.items[1].price: string found, number expected; ... and 2 more validation errors", "Send order");
        var arrayDelta = compare(report(List.of(oneBadItem)), report(List.of(twoBadItems)));
        assertThat(arrayDelta.regression()).isFalse();
        assertThat(arrayDelta.newOccurrences()).isEmpty();
        assertThat(arrayDelta.fixedOccurrences()).isEmpty();
        assertThat(arrayDelta.unchangedOccurrences()).hasSize(1);

        var onlyLong = schemaViolation(longFirst, "Send audit");
        var longPlusSecond = schemaViolation(longFirst + "; $.total: integer found, string expected", "Send audit");
        var secondDelta = compare(report(List.of(onlyLong)), report(List.of(longPlusSecond)));
        assertThat(secondDelta.regression()).isTrue();
        assertThat(secondDelta.unchangedOccurrences()).hasSize(1);
        assertThat(secondDelta.newOccurrences()).singleElement()
                .satisfies(item -> assertThat(item.title()).contains("$.total: integer found, string expected"));

        var semicolonInEnum = schemaViolation("$.contentType: 'text/plain; charset=utf-8' is not in enum; $.total: integer found, string expected", "Send media");
        var semicolonReport = report(List.of(semicolonInEnum));
        assertThat(semicolonReport.getProblems().getFirst().variants())
                .extracting(Problem.Variant::text)
                .containsExactly("$.contentType: 'text/plain; charset=utf-NUM' is not in enum", "$.total: integer found, string expected");

        var onlyA = schemaViolation("$.a: string found, integer expected", "Send a");
        var onlyB = schemaViolation("$.b: string found, integer expected", "Send b");
        var bothAB = schemaViolation("$.a: string found, integer expected; $.b: string found, integer expected", "Send ab");
        var keyWhenAFirst = ComparisonUnits.keysByTestId(report(List.of(onlyA, bothAB)).getProblems()).get("Test 2");
        var keyWhenBFirst = ComparisonUnits.keysByTestId(report(List.of(onlyB, bothAB)).getProblems()).get("Test 2");
        assertThat(keyWhenAFirst).isEqualTo(keyWhenBFirst);
    }

    private static CatsTestCase schemaViolation(String violation, String scenario) {
        var test = failure(200, "{\"id\":1}", "");
        test.setScenario(scenario);
        test.setResultReason("Not matching response schema");
        test.setResultDetails("Response does NOT match expected result. Validation errors: " + violation);
        return test;
    }

    private static CatsTestCase accepted(String field) {
        var test = failure(200, "{\"id\":1}", field);
        test.setScenario("Send an invalid value in field [%s]".formatted(field));
        test.setResultReason("Unexpected response code: 200");
        return test;
    }

    @Test
    void shouldTellWhyTheBaselineCannotConfirmANewCrash() {
        var target = report(List.of(exchange(500, "/pets/7", "{}", "Ledger write failed")));
        var otherScenario = exchange(200, "/pets/3", "{}", "");
        otherScenario.setScenario("Send other values in field [name]");
        var otherFuzzer = exchange(200, "/pets/3", "{}", "");
        otherFuzzer.setFuzzer("Headers");
        var otherOperation = exchange(200, "/owners/3", "{}", "");
        otherOperation.setContractPath("/owners/{ownerId}");
        assertThat(List.of(otherScenario, otherFuzzer, otherOperation)).map(test -> compare(report(List.of(test)), target).notComparable())
                .map(items -> items.getFirst().reason()).containsExactly(NotComparableReason.SCENARIO_NOT_RUN,
                        NotComparableReason.FUZZER_NOT_RUN, NotComparableReason.OPERATION_NOT_RUN);
    }

    private static CatsTestCase exchange(int status, String url, String payload, String body) {
        CatsTestCase test = failure(status, body, "");
        test.setRequest(CatsRequest.builder().httpMethod("PUT").url("http://localhost:8080" + url).payload(payload).build());
        test.setContractPath("/pets/{petId}");
        test.setScenario("Send boundary values in field [name]");
        test.setResult(status >= 500 ? "error" : "success");
        return test;
    }

    private static CatsTestCase failure(int status, String message, String field) {
        CatsTestCase test = new CatsTestCase();
        test.setRequest(CatsRequest.builder().httpMethod("POST").payload("{}").build());
        test.setContractPath("/orders");
        test.setFuzzer("Fields");
        test.setResponse(CatsResponse.builder().responseCode(status).body(message).build());
        test.setResult("error");
        test.setResultReason("Unexpected behaviour " + status);
        if (!field.isEmpty()) {
            test.getRequestProvenance().addMutationTargets(List.of(RequestTarget.body(field)));
        }
        return test;
    }

    private static CatsTestCase happyPath(int status, String requestPayload, String responseBody) {
        CatsTestCase test = exchange(status, "/tokens", requestPayload, responseBody);
        test.setContractPath("/tokens");
        test.setFuzzer("HappyPath");
        test.setScenario("Send a 'happy' flow request with all fields and all headers");
        return test;
    }

    private static CatsTestReport report(List<CatsTestCase> tests) {
        return report(tests, List.of());
    }

    private static CatsTestReport report(List<CatsTestCase> tests, List<String> discriminatorKeys) {
        return buildReport(tests, discriminatorKeys, true);
    }

    private static CatsTestReport legacyReport(List<CatsTestCase> tests) {
        return buildReport(tests, List.of(), false);
    }

    private static CatsTestReport buildReport(List<CatsTestCase> tests, List<String> discriminatorKeys, boolean attachShape) {
        var summaries = IntStream.range(0, tests.size()).mapToObj(index -> {
            var test = tests.get(index);
            test.setTestId("Test " + (index + 1));
            var summary = CatsTestCaseSummary.fromCatsTestCase(test);
            summary.attachErrorSignature(ErrorSignatureMasker.signatureOf(test.getResponse().getBody(), null, summary.getRequestVocabulary()));
            summary.attachRequestFingerprint(RequestFingerprint.of(test));
            if (attachShape) {
                summary.attachRequestShape(RequestShape.of(test, discriminatorKeys));
            }
            return summary;
        }).toList();
        ClusterCompute.assignErrorTemplates(summaries);
        var report = CatsTestReport.builder().problemKeyVersion(Problem.KEY_VERSION).testCases(summaries)
                .problems(ProblemCatalog.build(summaries, new ResponseSchemaNames(null))).build();
        return JsonUtils.GSON.fromJson(JsonUtils.GSON.toJson(report), CatsTestReport.class);
    }

    private static ComparisonResult compare(CatsTestReport baseline, CatsTestReport target) {
        return BaselineComparisonEngine.compare(new BaselineComparisonEngine.Reports("before", "after", baseline, target), ComparisonPolicy.ERRORS_ONLY);
    }
}
