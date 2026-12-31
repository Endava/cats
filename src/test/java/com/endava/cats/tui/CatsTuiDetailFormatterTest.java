package com.endava.cats.tui;

import com.endava.cats.tui.model.TestResultSnapshot;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

@QuarkusTest
class CatsTuiDetailFormatterTest {

    @Test
    void shouldFormatNullRichAndOmittedBodySnapshotsAndSanitizeControlChars() {
        Assertions.assertThat(CatsTuiDetailFormatter.format(null, 80)).containsExactly("No test selected");

        TestResultSnapshot.RequestSnapshot req = new TestResultSnapshot.RequestSnapshot(
                "POST", "http://localhost/items", "2026-01-01T00:00:00Z", "line1\n\u0007line2",
                List.of(new TestResultSnapshot.HeaderSnapshot("X-Req", "val")));
        TestResultSnapshot.ResponseSnapshot respUnknownLen = new TestResultSnapshot.ResponseSnapshot(
                200, "POST", 12L, 100L, -1L, true, 5L, 2L, "application/json", "",
                List.of(new TestResultSnapshot.HeaderSnapshot("X-Resp", "ok")),
                List.of("302 -> http://localhost/next"), "REDIRECT_LOOP", "200");

        TestResultSnapshot snapshot = new TestResultSnapshot(
                "Test 1", "trace-1", "scenario", "expected", "error", "reason", "details",
                "ignored note", "Fuzzer", "/items", "/items", "http://localhost/items", "http://localhost",
                true, req, respUnknownLen, "cats replay Test1", "cats replay Test1 --curl",
                List.of("Body: name"), List.of("path:id <- POST /items"), "admin", "2 MB");

        List<String> formatted = CatsTuiDetailFormatter.format(snapshot, 80);
        Assertions.assertThat(String.join("\n", formatted))
                .contains("Warning: ignored note", "Identity: admin", "Mutation Targets", "Resource Correlations:",
                        "Declared Content Length: unknown", "Redirect Status: REDIRECT_LOOP",
                        "Redirects Followed:", "too large to show here", "<empty>", "\uFFFD");

        TestResultSnapshot.ResponseSnapshot respKnownLen = new TestResultSnapshot.ResponseSnapshot(
                200, "GET", 5L, 10L, 50L, true, 1L, 1L, "text/plain",
                "a".repeat(19) + "\uD83D\uDE00" + "b",
                List.of(), List.of(), "", "200");
        TestResultSnapshot normalCurl = new TestResultSnapshot(
                "Test 2", "trace-2", "", "", "success", "", "", "", "Fuzzer",
                "/items", "/items", "http://localhost/items", "http://localhost",
                false, new TestResultSnapshot.RequestSnapshot("GET", "http://localhost/items", "", "", List.of()),
                respKnownLen, "cats replay Test2", "curl http://localhost/items",
                List.of(), List.of(), "", null);

        List<String> normalLines = CatsTuiDetailFormatter.format(normalCurl, 24);
        Assertions.assertThat(String.join("\n", normalLines))
                .contains("Declared Content Length: 50 bytes", "cURL Command:", "a\uD83D\uDE00b");

        TestResultSnapshot noCurl = new TestResultSnapshot(
                "Test 3", "t", "s", "e", "success", "r", "d", null, "F",
                "/", "/", "/", "/", true,
                new TestResultSnapshot.RequestSnapshot("GET", "/", "", "", List.of()),
                respKnownLen, "cats replay Test3", "", null, null, null, null);
        Assertions.assertThat(String.join("\n", CatsTuiDetailFormatter.format(noCurl, 80)))
                .doesNotContain("cURL Command:");
        Assertions.assertThat(CatsTuiDetailFormatter.safe(null)).isEmpty();
    }
}
