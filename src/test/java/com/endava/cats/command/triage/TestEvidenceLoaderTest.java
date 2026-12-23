package com.endava.cats.command.triage;

import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.util.JsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@QuarkusTest
class TestEvidenceLoaderTest {
    private static final TriageOptions DEFAULT_OPTIONS = new TriageOptions(false, false, null, Map.of(), _ -> null);
    private static final TriageOptions WITH_WARNINGS = new TriageOptions(false, true, null, Map.of(), _ -> null);

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "not json",
            "{}",
            "{\"testId\":\"Test 1\",\"request\":{}}",
            "{\"testId\":\"Test 1\",\"response\":{}}",
            "{\"testId\":\"Test 1\",\"request\":{},\"response\":{}}",
            "{\"testId\":\"Test 1\",\"request\":[{}],\"response\":{\"responseCode\":200}}",
            "{\"testId\":\"Test 1\",\"request\":null,\"response\":{\"responseCode\":200}}",
            "[{\"testId\":\"Test 1\",\"request\":{},\"response\":{\"responseCode\":200}}]",
            "{\"testId\":\"Test 1\",\"request\":{},\"response\":{\"responseCode\":200}} trailing"
    })
    void shouldRejectInvalidOrIncompleteEvidenceJson(String content, @TempDir Path dir) throws IOException {
        Path file = dir.resolve("Test1.json");
        Files.writeString(file, content);

        assertThat(TestEvidenceLoader.readNumbered(file)).isEmpty();
    }

    @Test
    void shouldProduceBitForBitIdenticalTriageReportBetweenFullAndSelectiveLoading(@TempDir Path dir) throws IOException {
        writeFixtureSuite(dir);

        TriageEngine defaultEngine = new TriageEngine(DEFAULT_OPTIONS);
        TriageReport selectiveDefault = defaultEngine.triage(dir, null, true);
        TriageReport fullDefault = defaultEngine.triage(dir, null, false);
        assertThat(selectiveDefault).isEqualTo(fullDefault);
        assertThat(selectiveDefault.totalTestsScanned()).isEqualTo(26);
        assertThat(selectiveDefault.minedRefDataYaml()).contains("ord-77").doesNotContain("ord-deleted");
        assertThat(selectiveDefault.contractPatchYaml()).contains("202");

        TriageEngine warningsEngine = new TriageEngine(WITH_WARNINGS);
        assertThat(warningsEngine.triage(dir, null, true)).isEqualTo(warningsEngine.triage(dir, null, false));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldRejectFailedWireProducersAndDeletesWhenMiningMappedReports(boolean selective, @TempDir Path dir) throws IOException {
        write(dir, 1, mappedSuccess(1, "/orders", "blocked", 401));
        write(dir, 2, mappedSuccess(2, "/orders", "created", 201));
        write(dir, 3, mappedSuccess(3, "/orders/{id}", "created", 403));
        write(dir, 4, json(4, "DummyRequest", "error", "2XX", "GET", "/orders/{id}",
                "http://localhost/orders/unknown", 404, "{}", null));
        TriageReportFixtures.writeSummary(dir);

        TriageReport report = new TriageEngine(DEFAULT_OPTIONS).triage(dir, null, selective);

        assertThat(report.minedRefDataYaml()).contains("created").doesNotContain("blocked");
        assertThat(report.problems()).flatExtracting(TriageProblem::occurrences).extracting(TriageOccurrence::category)
                .containsExactly("UNRESOLVED_PATH_PARAM_404");
    }

    private static String mappedSuccess(int number, String path, String id, int wire) {
        String method = path.contains("{") ? "DELETE" : "POST";
        String url = path.replace("{id}", id);
        return """
                {"testId":"Test %d","fuzzer":"DummyRequest","contractPath":"%s","result":"success","expectedResult":"Should return [2XX]",
                 "request":{"httpMethod":"%s","url":"http://localhost%s","headers":[]},
                 "response":{"responseCode":200,"wireResponseCode":%d,"statusMappedFrom":"code","jsonBody":{"id":"%s","code":200}}}
                """.formatted(number, path, method, url, wire, id);
    }

    @Test
    void shouldStillRejectMissingUntouchedPassingFileInSelectiveMode(@TempDir Path dir) throws IOException {
        writeFixtureSuite(dir);
        Files.delete(dir.resolve("Test20.json"));
        TriageEngine engine = new TriageEngine(DEFAULT_OPTIONS);

        assertThatThrownBy(() -> engine.triage(dir, null, true))
                .isInstanceOf(UnsupportedReportException.class)
                .hasMessageContainingAll("Incomplete report", "Test20.json");
    }

    @Test
    void shouldRejectCorruptLazilyMaterializedRefDataFileInSelectiveMode(@TempDir Path dir) throws IOException {
        writeFixtureSuite(dir);
        Files.writeString(dir.resolve("Test3.json"), "not valid json");
        TriageEngine engine = new TriageEngine(DEFAULT_OPTIONS);

        assertThatThrownBy(() -> engine.triage(dir, null, true))
                .isInstanceOf(UnsupportedReportException.class)
                .hasMessageContainingAll("Incomplete report", "Test3.json");
    }

    @Test
    void shouldFallBackToFullLoadWhenSummaryContainsNonNumericTestId(@TempDir Path dir) throws IOException {
        writeFixtureSuite(dir);
        var summary = JsonUtils.parseAsJsonElement(Files.readString(dir.resolve(TriageEngine.SUMMARY_FILE))).getAsJsonObject();
        summary.getAsJsonArray("testCases").get(15).getAsJsonObject().addProperty("id", "CustomTestId");
        Files.writeString(dir.resolve(TriageEngine.SUMMARY_FILE), summary.toString());
        Files.writeString(dir.resolve("Test16.json"), Files.readString(dir.resolve("Test16.json")).replace("\"Test 16\"", "\"CustomTestId\""));

        TriageEngine engine = new TriageEngine(DEFAULT_OPTIONS);
        assertThat(engine.triage(dir, null, true)).isEqualTo(engine.triage(dir, null, false));
    }

    private static void writeFixtureSuite(Path dir) throws IOException {
        // Test 1: path-mutated 2XX GET (RefDataMiner must ignore mutated param and keep scanning)
        write(dir, 1, json(1, "RandomResources", "success", "2XX", "GET", "/orders/{orderId}",
                "http://localhost/orders/mutated-id", 200, "{}", "\"requestProvenance\":{\"mutationTargets\":[{\"location\":\"PATH\",\"name\":\"orderId\"}]}"));
        // Test 2: passing 2XX POST creating an ID that will later be deleted by Test 5
        write(dir, 2, json(2, "DummyRequest", "success", "2XX", "POST", "/orders",
                "http://localhost/orders", 201, "{\\\"id\\\":\\\"ord-deleted\\\"}", null));
        // Test 3: passing 2XX GET with unmutated path param (lazily materialized by RefDataMiner in execution order!)
        write(dir, 3, json(3, "DummyRequest", "success", "2XX", "GET", "/items/{itemId}",
                "http://localhost/items/ord-77", 200, "{}", null));
        // Test 4: passing 2XX POST creating another item (short-circuited once mined)
        write(dir, 4, json(4, "DummyRequest", "success", "2XX", "POST", "/orders",
                "http://localhost/orders", 201, "{\\\"id\\\":\\\"ord-second\\\"}", null));
        // Test 5: passing 2XX DELETE evicting ord-deleted (always loaded upfront)
        write(dir, 5, json(5, "DummyRequest", "success", "2XX", "DELETE", "/orders/{orderId}",
                "http://localhost/orders/ord-deleted", 204, "", null));
        // Test 6: seed HappyPath failure + Test 7: fuzzed failure matching baseline
        write(dir, 6, json(6, "HappyPath", "error", "2XX", "POST", "/broken",
                "http://localhost/broken", 500, "{\\\"message\\\":\\\"boom\\\"}", null));
        write(dir, 7, json(7, "NullValuesInFields", "error", "4XX", "POST", "/broken",
                "http://localhost/broken", 500, "{\\\"message\\\":\\\"boom\\\"}", null));
        // Test 8: warning with undocumented status code
        write(dir, 8, json(8, "RemoveFields", "warn", "4XX", "POST", "/orders",
                "http://localhost/orders", 202, "{}", "\"resultReason\":\"Undocumented response code: 202\",\"resultDetails\":\"Response code 202 is undocumented\""));
        // Tests 9..26: 18 passing fuzzed tests (>= PARALLEL_THRESHOLD=16) skipped in Tier 2
        for (int i = 9; i <= 26; i++) {
            write(dir, i, json(i, "StringFormatFuzzer", "success", "2XX", "GET", "/items/{itemId}",
                    "http://localhost/items/ord-later-" + i, 200, "{}", null));
        }
        TriageReportFixtures.writeSummary(dir);
    }

    private static void write(Path dir, int number, String content) throws IOException {
        Files.writeString(dir.resolve("Test" + number + ".json"), content);
    }

    private static String json(int number, String fuzzer, String result, String expected, String method, String contractPath,
                               String url, int status, String responseBody, String extra) {
        return """
                {"testId":"Test %d","fuzzer":"%s","contractPath":"%s","result":"%s","expectedResult":"Should return [%s]",%s
                 "request":{"httpMethod":"%s","url":"%s","payload":"{}","headers":[]},
                 "response":{"responseCode":%d,"body":"%s"}}"""
                .formatted(number, fuzzer, contractPath, result, expected, extra == null ? "" : extra + ",", method, url, status, responseBody);
    }
}
