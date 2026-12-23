package com.endava.cats.tui.model;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.model.RedirectStopReason;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.SensitiveDataPolicy;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Base64;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class TestResultSnapshotTest {
    @Test
    void givenMaskedHeaders_whenCreatingSnapshot_thenRequestAndResponseValuesAreMasked() {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 1");
        testCase.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .headers(List.of(new KeyValuePair<>("API-Token", "secret")))
                .build());
        testCase.setResponse(CatsResponse.builder()
                .responseCode(200)
                .headers(List.of(new KeyValuePair<>("API-Token", "response-secret")))
                .build());

        TestResultSnapshot snapshot = TestResultSnapshot.from(testCase, explicitMasks("API-Token"));

        assertThat(snapshot.request().headers()).containsExactly(
                new TestResultSnapshot.HeaderSnapshot("API-Token", "$$APIToken"));
        assertThat(snapshot.response().headers()).containsExactly(
                new TestResultSnapshot.HeaderSnapshot("API-Token", "$$APIToken"));
    }

    @Test
    void shouldPreserveRedactedHeadersAndFormatTargetsAndCorrelations() {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 2");
        testCase.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .headers(List.of(
                        new KeyValuePair<>("Authorization", SensitiveDataPolicy.REDACTED),
                        new KeyValuePair<>("X-Plain", "visible")))
                .build());
        testCase.getRequestProvenance().addMutationTargets(List.of(RequestTarget.body("name")));
        testCase.getRequestProvenance().addRuntimeCorrelation(
                ResourceCorrelation.builder()
                        .sourceMethod("POST")
                        .sourcePath("/users")
                        .sourceLocation("response.body.$.id")
                        .target(RequestTarget.path("userId"))
                        .value("123")
                        .build());

        TestResultSnapshot snapshot = TestResultSnapshot.from(testCase, automaticMasks());
        assertThat(snapshot.request().headers()).containsExactly(
                new TestResultSnapshot.HeaderSnapshot("Authorization", SensitiveDataPolicy.REDACTED),
                new TestResultSnapshot.HeaderSnapshot("X-Plain", "visible"));
        assertThat(snapshot.mutationTargets()).containsExactly("Body field: name");
        assertThat(snapshot.resourceCorrelations()).containsExactly("path:userId <- POST /users (response.body.$.id)");
    }

    @Test
    void shouldKeepThePublicProbeVisibleWhenAuthorizationIsAutomaticallySensitive() {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 3");
        testCase.setFuzzer("EncodedAuthenticationHeaders");
        testCase.setRequest(CatsRequest.builder().httpMethod("GET").url("https://service.test/items")
                .headers(List.of(new KeyValuePair<>("Authorization", "Basic Y2F0czpjYXRz"))).build());
        testCase.getRequestProvenance().addMutationTargets(List.of(RequestTarget.header("Authorization")));

        TestResultSnapshot snapshot = TestResultSnapshot.from(testCase, automaticMasks());

        assertThat(snapshot.request().headers()).containsExactly(new TestResultSnapshot.HeaderSnapshot("Authorization", "Basic Y2F0czpjYXRz"));
    }

    @Test
    void shouldCarryFormattedRedirectChainAndStopReasonIntoSnapshot() {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 4");
        testCase.setRequest(CatsRequest.builder().httpMethod("GET").url("http://api.test/a").headers(List.of()).maxRedirects(4).build());
        testCase.setResponse(CatsResponse.builder()
                .responseCode(302)
                .headers(List.of(new KeyValuePair<>("Location", "https://evil.test/steal")))
                .redirectChain(List.of(new RedirectHop(301, "GET", "http://api.test/a", "/b")))
                .redirectStopReason(RedirectStopReason.CROSS_ORIGIN_BLOCKED)
                .build());

        TestResultSnapshot snapshot = TestResultSnapshot.from(testCase, automaticMasks());

        assertThat(snapshot.replayCommand()).isEqualTo("cats replay Test4 --followRedirects --maxRedirects 4");
        assertThat(snapshot.response().redirectChain()).containsExactly("301 GET http://api.test/a -> /b");
        assertThat(snapshot.response().redirectStopReason()).isEqualTo("Cross-origin redirect blocked");
    }

    @Test
    void shouldNotKeepLargeUploadsInTheCurlCommand() {
        TestResultSnapshot snapshot = TestResultSnapshot.from(uploadTestCase(10 * 1024 * 1024), automaticMasks());

        assertThat(snapshot.curlCommand()).isEqualTo("cats replay Test5 --curl");
        assertThat(snapshot.omittedBodySize()).isEqualTo("10.0 MB");
    }

    @Test
    void shouldKeepTheCompleteCurlCommandForSmallUploads() {
        CatsTestCase testCase = uploadTestCase(1024);

        TestResultSnapshot snapshot = TestResultSnapshot.from(testCase, automaticMasks());

        assertThat(snapshot.curlCommand()).isEqualTo(testCase.getRequest().toCurlCommand());
        assertThat(snapshot.omittedBodySize()).isNull();
    }

    private static CatsTestCase uploadTestCase(int size) {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 5");
        testCase.setRequest(CatsRequest.builder().httpMethod("POST").url("https://service.test/files").payload("{}").headers(List.of())
                .encodedBody(Base64.getEncoder().encodeToString(new byte[size])).build());
        return testCase;
    }

    private static ReportingArguments explicitMasks(String name) {
        ReportingArguments arguments = new ReportingArguments();
        ReflectionTestUtils.setField(arguments, "maskHeaders", Set.of(name));
        return arguments;
    }

    private static ReportingArguments automaticMasks() {
        ReportingArguments arguments = new ReportingArguments();
        arguments.registerSensitiveHeaders(Set.of("Authorization"));
        return arguments;
    }

}
