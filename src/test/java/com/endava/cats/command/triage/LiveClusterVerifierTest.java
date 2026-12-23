package com.endava.cats.command.triage;

import com.endava.cats.config.ResponseStatusMappingConfig;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

@QuarkusTest
class LiveClusterVerifierTest {
    private HttpServer server;
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<String> responseBody = new AtomicReference<>("");
    private final AtomicReference<String> receivedAuthorization = new AtomicReference<>();
    private final AtomicReference<String> receivedBody = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        responseBody.set("");
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            receivedAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bodyBytes = responseBody.get().getBytes(StandardCharsets.UTF_8);
            if (bodyBytes.length > 0) {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status.get(), bodyBytes.length);
                exchange.getResponseBody().write(bodyBytes);
            } else {
                exchange.sendResponseHeaders(status.get(), -1);
            }
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @ParameterizedTest
    @CsvSource({
            "METHOD_NOT_IMPLEMENTED_501,501,Should return [405],400,FIXED",
            "METHOD_NOT_IMPLEMENTED_501,501,Should return [501],501,STILL_FAILING",
            "SERVER_CRASH_5XX,500,Should return [4XX],400,FIXED",
            "SERVER_CRASH_5XX,500,Should return [4XX],502,STILL_FAILING",
            "SERVER_CRASH_5XX,500,Should return [4XX],401,INCONCLUSIVE",
            "SERVER_CRASH_5XX,500,Should return [4XX],404,INCONCLUSIVE",
            "UNRESOLVED_PATH_PARAM_404,404,Should return [2XX],404,STILL_FAILING",
            "AUTH_CONFIGURATION_GAP,401,Should return [2XX],401,STILL_FAILING",
            "CONTRACT_MISMATCH,409,'Should return [400, 422]',422,FIXED",
            "CONTRACT_MISMATCH,409,'Should return [400, 422]',409,STILL_FAILING",
            "VALIDATION_BYPASS_2XX,200,Should return [4XX],403,INCONCLUSIVE"})
    void shouldJudgeReplayOutcomes(String category, int originalCode, String expected, int replayCode, String verdict) {
        status.set(replayCode);

        LiveClusterVerifier.Verification verification = verifier(Map.of(), _ -> null)
                .verify(classification(category, true), testCase(originalCode, expected, "application/json"));

        Assertions.assertThat(verification.status()).isEqualTo(verdict);
    }

    @ParameterizedTest
    @CsvSource({"401,200,INCONCLUSIVE", "403,200,INCONCLUSIVE", "404,200,INCONCLUSIVE",
            "200,401,INCONCLUSIVE", "200,403,INCONCLUSIVE", "200,404,INCONCLUSIVE", "200,422,FIXED"})
    void shouldCheckBothWireAndMappedStatusesForReplayRejection(int wireCode, int embeddedCode, String verdict) {
        status.set(wireCode);
        responseBody.set("{\"status\":%d}".formatted(embeddedCode));
        ResponseStatusMappingConfig mapping = new ResponseStatusMappingConfig("status", Set.of(wireCode), Map.of());
        LiveClusterVerifier verifier = new LiveClusterVerifier("http://127.0.0.1:" + server.getAddress().getPort(),
                Map.of(), _ -> null, mapping);

        LiveClusterVerifier.Verification result = verifier.verify(classification("SERVER_CRASH_5XX", true),
                testCase(500, "Should return [2XX]", "test-token"));

        Assertions.assertThat(result.status()).isEqualTo(verdict);
        Assertions.assertThat(result.statusCode()).isEqualTo(wireCode == 200 ? embeddedCode : wireCode);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            401|401|''|INCONCLUSIVE
            401|401|{}|INCONCLUSIVE
            401|401|{"status":200}|STILL_FAILING
            200|401|''|INCONCLUSIVE
            200|403|{"status":403}|INCONCLUSIVE
            """)
    void shouldRequireRecordedMappingEvidenceForAuthGapVerdicts(int trigger, int liveWire, String body, String verdict) {
        TriageTestCase saved = TriageFixtures.testCase(7, """
                {"testId":"Test 7","result":"error","expectedResult":"Should return [2XX]","contractPath":"/orders",
                 "request":{"httpMethod":"GET","url":"http://localhost:8080/orders","headers":[]},
                 "response":{"responseCode":403,"wireResponseCode":%d,"statusMappedFrom":"status","jsonBody":{"status":403}}}
                """.formatted(trigger));
        status.set(liveWire);
        responseBody.set(body);
        ResponseStatusMappingConfig mapping = new ResponseStatusMappingConfig("status", Set.of(trigger), Map.of());
        LiveClusterVerifier verifier = new LiveClusterVerifier("http://127.0.0.1:" + server.getAddress().getPort(),
                Map.of(), _ -> null, mapping);

        Assertions.assertThat(verifier.verify(classification("AUTH_CONFIGURATION_GAP", true), saved).status()).isEqualTo(verdict);
    }

    @Test
    void shouldExplainThatOneSuccessfulReplayDoesNotRuleOutIntermittentServerErrors() {
        status.set(400);

        LiveClusterVerifier.Verification verification = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), testCase(502, "Should return [4XX]", "application/json"));

        Assertions.assertThat(verification.status()).isEqualTo(LiveClusterVerifier.FIXED);
        Assertions.assertThat(verification.statusCode()).isEqualTo(400);
        Assertions.assertThat(verification.note()).contains("single replay", "intermittent");
    }

    @Test
    void shouldResolveMaskedHeadersFromTheEnvironment() {
        verifier(Map.of(), name -> "Authorization".equals(name) ? "Bearer real" : null)
                .verify(classification("SERVER_CRASH_5XX", true), testCase(500, "Should return [2XX]", "$$Authorization"));

        Assertions.assertThat(receivedAuthorization.get()).isEqualTo("Bearer real");
    }

    @Test
    void shouldBeInconclusiveWhenMaskedValuesAreMissingUnlessOverridden() {
        TriageTestCase masked = testCase(500, "Should return [2XX]", "$$Authorization");

        LiveClusterVerifier.Verification missing = verifier(Map.of(), _ -> null).verify(classification("SERVER_CRASH_5XX", true), masked);
        LiveClusterVerifier.Verification overridden = verifier(Map.of("authorization", "Bearer cli"), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), masked);

        Assertions.assertThat(missing.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);
        Assertions.assertThat(missing.note()).contains("Authorization");
        Assertions.assertThat(overridden.status()).isEqualTo(LiveClusterVerifier.FIXED);
        Assertions.assertThat(receivedAuthorization.get()).isEqualTo("Bearer cli");
    }

    @Test
    void shouldResolveMaskedBodyValuesAndReportMissingBodyVariablesAsInconclusive() {
        TriageTestCase maskedBody = TriageFixtures.testCase(8, """
                {"testId": "Test 8", "result": "error", "expectedResult": "Should return [2XX]", "contractPath": "/login",
                 "request": {"httpMethod": "POST", "url": "http://localhost:8080/login", "sendBody": true,
                   "payload": "{\\"password\\":\\"$$LOGIN_PWD\\"}", "headers": []},
                 "response": {"responseCode": 500}}
                """);

        LiveClusterVerifier.Verification missing = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), maskedBody);
        LiveClusterVerifier.Verification resolved = verifier(Map.of(), name -> "LOGIN_PWD".equals(name) ? "s3cr3t" : null)
                .verify(classification("SERVER_CRASH_5XX", true), maskedBody);

        Assertions.assertThat(missing.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);
        Assertions.assertThat(missing.note()).contains("LOGIN_PWD");
        Assertions.assertThat(resolved.status()).isEqualTo(LiveClusterVerifier.FIXED);
        Assertions.assertThat(receivedBody.get()).isEqualTo("{\"password\":\"s3cr3t\"}");
    }

    @Test
    void shouldJsonEscapeResolvedBodySecretsAndIgnoreNumericDoubleDollarLiterals() {
        TriageTestCase escapedBody = TriageFixtures.testCase(9, """
                {"testId": "Test 9", "result": "error", "expectedResult": "Should return [2XX]", "contractPath": "/login",
                 "request": {"httpMethod": "POST", "url": "http://localhost:8080/login", "sendBody": true,
                   "payload": "{\\"password\\":\\"$$LOGIN_PWD\\",\\"price\\":\\"$$100\\"}", "headers": []},
                 "response": {"responseCode": 500}}
                """);

        LiveClusterVerifier.Verification resolved = verifier(Map.of(), name -> "LOGIN_PWD".equals(name) ? "p@ss\"w\\rd" : null)
                .verify(classification("SERVER_CRASH_5XX", true), escapedBody);

        Assertions.assertThat(resolved.status()).isEqualTo(LiveClusterVerifier.FIXED);
        Assertions.assertThat(receivedBody.get()).isEqualTo("{\"password\":\"p@ss\\\"w\\\\rd\",\"price\":\"$$100\"}");
    }

    @Test
    void shouldNotReplayContractOnlyClustersOrUnreachableServers() {
        LiveClusterVerifier.Verification contractOnly = verifier(Map.of(), _ -> null)
                .verify(classification("CONTRACT_MISMATCH", false), testCase(204, "Should return [2XX]", "application/json"));
        LiveClusterVerifier.Verification unreachable = new LiveClusterVerifier("http://127.0.0.1:1", Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), testCase(500, "Should return [2XX]", "application/json"));

        Assertions.assertThat(contractOnly.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);
        Assertions.assertThat(unreachable.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);
        Assertions.assertThat(unreachable.statusCode()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"/v1,/v2,/v2/alpha", "'',/a,/a/alpha", "/v1,'',/alpha", "/v1,/v1,/v1/alpha"})
    void shouldVerifyTheFailingRouteUnderTheReplacementBase(String recordedBase, String overrideBase, String expectedPath) {
        TriageTestCase original = TriageFixtures.testCase(10, """
                {"testId":"Test 10","result":"error","expectedResult":"Should return [2XX]","contractPath":"/alpha",
                 "server":"http://localhost:8080%1$s",
                 "request":{"httpMethod":"GET","url":"http://localhost:8080%1$s/alpha?limit=1","headers":[]},
                 "response":{"responseCode":500}}
                """.formatted(recordedBase));
        server.createContext(expectedPath, exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders((expectedPath + "?limit=1").equals(exchange.getRequestURI().toString()) ? 500 : 200, -1);
            }
        });
        String override = "http://127.0.0.1:" + server.getAddress().getPort() + overrideBase;
        LiveClusterVerifier.Verification result = new LiveClusterVerifier(override, Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), original);

        Assertions.assertThat(result.status()).isEqualTo(LiveClusterVerifier.STILL_FAILING);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
            "http://localhost:8080/v1/orders,'',http://localhost:8080/v1/orders",
            "not-a-url,https://staging.example.com/api/,not-a-url",
            "http://localhost:8080/orders,https://staging.example.com/api/,https://staging.example.com/api/orders",
            "http://localhost:8080/api/orders,https://staging.example.com/api,https://staging.example.com/api/orders",
            "http://localhost:8080/api2/orders,https://staging.example.com/api,https://staging.example.com/api/api2/orders",
            "http://localhost:8080/orders?x=1,http://127.0.0.1:9000,http://127.0.0.1:9000/orders?x=1"})
    void shouldOverrideServerBaseUrl(String original, String override, String expected) {
        Assertions.assertThat(new LiveClusterVerifier(override, Map.of(), _ -> null).resolveTargetUrl(original, null)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "http://prod.example.com/v1/decoy/../orders,http://prod.example.com/v1,https://staging.example.com/v2,https://staging.example.com/v2/decoy/../orders",
            "/v1/decoy/../orders,http://prod.example.com/v1,https://staging.example.com/v2,/v2/decoy/../orders",
            "/v1/decoy/../orders,http://prod.example.com/v1,https://staging.example.com,/decoy/../orders",
            "/v1;locale=en/items/3,http://prod.example.com/v1,https://staging.example.com/v2,/v2;locale=en/items/3"})
    void shouldRewriteRawRequestTargetOnServerOverride(String rawTarget, String recordedServer, String override, String expected) {
        Assertions.assertThat(new LiveClusterVerifier(override, Map.of(), _ -> null)
                .resolveTargetRawRequestTarget(rawTarget, recordedServer)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"SERVER_CRASH_5XX,500,401,INCONCLUSIVE", "SERVER_CRASH_5XX,500,404,INCONCLUSIVE",
            "UNRESOLVED_PATH_PARAM_404,404,404,STILL_FAILING", "AUTH_CONFIGURATION_GAP,403,403,STILL_FAILING"})
    void shouldCompareMappedRejectionsWithTheOriginalEffectiveStatus(String category, int saved, int live, String verdict) {
        TriageTestCase original = TriageFixtures.testCase(10, """
                {"testId":"Test 10","result":"error","expectedResult":"Should return [2XX]","contractPath":"/orders",
                 "request":{"httpMethod":"GET","url":"http://localhost:8080/orders","headers":[]},
                 "response":{"responseCode":%d,"wireResponseCode":200,"statusMappedFrom":"status","jsonBody":{"status":%d}}}
                """.formatted(saved, saved));
        status.set(200);
        responseBody.set("{\"status\":%d}".formatted(live));

        LiveClusterVerifier.Verification result = verifier(Map.of(), _ -> null).verify(classification(category, true), original);

        Assertions.assertThat(result.status()).isEqualTo(verdict);
        Assertions.assertThat(result.statusCode()).isEqualTo(live);
    }

    @Test
    void shouldReportStillFailingWhenLiveServerReturnsSameMappedEnvelopeAndFixedOnlyWhenResolved() {
        TriageTestCase remappedCrash = TriageFixtures.testCase(10, """
                {"testId": "Test 10", "result": "error", "expectedResult": "Should return [2XX]", "contractPath": "/orders",
                 "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "sendBody": true, "payload": "{}", "headers": []},
                 "response": {"responseCode": 500, "wireResponseCode": 200, "statusMappedFrom": "result.providerCode",
                   "body": "{\\"result\\":{\\"providerCode\\":500}}"}}
                """);
        status.set(200);
        responseBody.set("{\"result\":{\"providerCode\":500}}");

        LiveClusterVerifier.Verification stillBroken = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), remappedCrash);
        Assertions.assertThat(stillBroken.status()).isEqualTo(LiveClusterVerifier.STILL_FAILING);
        Assertions.assertThat(stillBroken.statusCode()).isEqualTo(500);

        responseBody.set("{\"result\":{\"providerCode\":200}}");
        LiveClusterVerifier.Verification fixed = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), remappedCrash);
        Assertions.assertThat(fixed.status()).isEqualTo(LiveClusterVerifier.FIXED);
        Assertions.assertThat(fixed.statusCode()).isEqualTo(200);
    }

    @Test
    void shouldHandleSymbolicMappedEnvelopesSafelyWithAndWithoutConfiguredMapping() {
        TriageTestCase symbolicCrash = TriageFixtures.testCase(11, """
                {"testId": "Test 11", "result": "error", "expectedResult": "Should return [2XX]", "contractPath": "/orders",
                 "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "sendBody": true, "payload": "{}", "headers": []},
                 "response": {"responseCode": 500, "wireResponseCode": 200, "statusMappedFrom": "result.code",
                   "jsonBody": {"result": {"code": "ERR_INTERNAL"}}}}
                """);
        status.set(200);
        responseBody.set("{\"result\":{\"code\":\"ERR_INTERNAL\"}}");

        LiveClusterVerifier.Verification sameSymbolic = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), symbolicCrash);
        Assertions.assertThat(sameSymbolic.status()).isEqualTo(LiveClusterVerifier.STILL_FAILING);
        Assertions.assertThat(sameSymbolic.statusCode()).isEqualTo(500);

        responseBody.set("{\"result\":{\"code\":\"dummy-token-secret-42\"}}");
        LiveClusterVerifier.Verification differentUnmapped = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), symbolicCrash);
        Assertions.assertThat(differentUnmapped.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);
        Assertions.assertThat(differentUnmapped.note())
                .contains("result.code")
                .doesNotContain("dummy-token-secret-42");

        // Omitted status field on wire 200 MUST be INCONCLUSIVE (never FIXED)
        responseBody.set("{\"other\":\"ok\"}");
        LiveClusterVerifier.Verification omitted = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), symbolicCrash);
        Assertions.assertThat(omitted.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);

        // Malformed JSON on wire 200 MUST be INCONCLUSIVE and never throw a runtime error
        responseBody.set("{broken-json");
        LiveClusterVerifier.Verification malformed = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), symbolicCrash);
        Assertions.assertThat(malformed.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);

        // Unchanged vendor numeric "404" mapped to 500 stays STILL_FAILING without original config
        TriageTestCase vendorNumericCrash = TriageFixtures.testCase(12, """
                {"testId": "Test 12", "result": "error", "expectedResult": "Should return [2XX]", "contractPath": "/orders",
                 "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "sendBody": true, "payload": "{}", "headers": []},
                 "response": {"responseCode": 500, "wireResponseCode": 200, "statusMappedFrom": "result.code",
                   "jsonBody": {"result": {"code": "404"}}}}
                """);
        responseBody.set("{\"result\":{\"code\":\"404\"}}");
        LiveClusterVerifier.Verification unchangedVendor = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), vendorNumericCrash);
        Assertions.assertThat(unchangedVendor.status()).isEqualTo(LiveClusterVerifier.STILL_FAILING);
        Assertions.assertThat(unchangedVendor.statusCode()).isEqualTo(500);

        responseBody.set("{\"result\":{\"code\":\"200\"}}");
        LiveClusterVerifier.Verification changedVendorNoConfig = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), vendorNumericCrash);
        Assertions.assertThat(changedVendorNoConfig.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);

        ResponseStatusMappingConfig explicitConfig = new ResponseStatusMappingConfig(
                "result.code", Set.of(200), Map.of("ERR_INTERNAL", 500, "OK", 200));
        responseBody.set("{\"result\":{\"code\":\"OK\"}}");
        LiveClusterVerifier.Verification mappedFixed = new LiveClusterVerifier(
                "http://127.0.0.1:" + server.getAddress().getPort(), Map.of(), _ -> null, explicitConfig)
                .verify(classification("SERVER_CRASH_5XX", true), symbolicCrash);
        Assertions.assertThat(mappedFixed.status()).isEqualTo(LiveClusterVerifier.FIXED);
        Assertions.assertThat(mappedFixed.statusCode()).isEqualTo(200);
    }

    @Test
    void shouldReadLiveBodyForReplayExportsWhoseStatusEqualledTheWireStatus() {
        TriageTestCase equalCodeExport = TriageFixtures.testCase(14, """
                {"testId": "Test 14", "result": "error", "expectedResult": "Should return [2XX]", "contractPath": "/orders",
                 "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "sendBody": true, "payload": "{}", "headers": []},
                 "response": {"responseCode": 200, "wireResponseCode": 200, "statusMappedFrom": "status", "jsonBody": {"status": 200}}}
                """);
        status.set(200);
        responseBody.set("{\"status\":500}");

        LiveClusterVerifier.Verification verification = verifier(Map.of(), _ -> null)
                .verify(classification("SERVER_CRASH_5XX", true), equalCodeExport);

        Assertions.assertThat(verification.status()).isEqualTo(LiveClusterVerifier.STILL_FAILING);
        Assertions.assertThat(verification.statusCode()).isEqualTo(500);
    }

    @ParameterizedTest
    @CsvSource({"500, STILL_FAILING", "200, INCONCLUSIVE"})
    void shouldRetainWireStatusWhenTheResponseBodyEndsEarly(int wireCode, String verdict) throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            socket.setSoTimeout(5000);
            var sent = executor.submit(() -> sendIncompleteResponse(socket, wireCode));
            TriageTestCase saved = testCase(500, "Should return [2XX]", "");
            saved.testCase().getRequest().setSendBody(false);
            LiveClusterVerifier verifier = new LiveClusterVerifier("http://127.0.0.1:" + socket.getLocalPort(),
                    Map.of(), _ -> null, ResponseStatusMappingConfig.forField("status"));
            LiveClusterVerifier.Verification verification = verifier.verify(classification("SERVER_CRASH_5XX", true), saved);

            sent.get(5, TimeUnit.SECONDS);
            Assertions.assertThat(verification.statusCode()).as(verification.note()).isEqualTo(wireCode);
            Assertions.assertThat(verification.status()).isEqualTo(verdict);
        }
    }

    private static Void sendIncompleteResponse(ServerSocket server, int wireCode) throws IOException {
        try (Socket socket = server.accept();
             var request = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))) {
            socket.setSoTimeout(5000);
            String header;
            while ((header = request.readLine()) != null && !header.isEmpty()) {
                // Consume request headers before sending the deliberately incomplete response.
            }
            String response = "HTTP/1.1 %d Test\r\nConnection: close\r\nContent-Type: application/json\r\n"
                    .formatted(wireCode) + "Content-Length: 100\r\n\r\n{\"status\":200}";
            socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
            socket.shutdownOutput();
            return null;
        }
    }

    @Test
    void shouldReportInconclusiveForLenientMalformedJsonLikeUnquotedKeysAndTrailingJson() {
        TriageTestCase savedEnvelope500 = TriageFixtures.testCase(13, """
                {"testId": "Test 13", "result": "error", "expectedResult": "200", "contractPath": "/orders/strict",
                 "request": {"httpMethod": "GET", "url": "http://localhost:8080/orders/strict", "sendBody": false, "headers": []},
                 "response": {"responseCode": 500, "wireResponseCode": 200, "statusMappedFrom": "status",
                              "body": "{\\"status\\":500}", "jsonBody": {"status": 500}}}
                """);
        ClusterClassification crash = classification("SERVER_CRASH_5XX", true);
        LiveClusterVerifier v = verifier(Map.of(), _ -> null);

        status.set(200);
        responseBody.set("{status:200}");
        LiveClusterVerifier.Verification unquoted = v.verify(crash, savedEnvelope500);
        Assertions.assertThat(unquoted.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);

        responseBody.set("{\"status\":200}[]");
        LiveClusterVerifier.Verification trailing = v.verify(crash, savedEnvelope500);
        Assertions.assertThat(trailing.status()).isEqualTo(LiveClusterVerifier.INCONCLUSIVE);

        responseBody.set("{\"status\":200}  \n");
        LiveClusterVerifier.Verification validJson = v.verify(crash, savedEnvelope500);
        Assertions.assertThat(validJson.status()).isEqualTo(LiveClusterVerifier.FIXED);
        Assertions.assertThat(validJson.statusCode()).isEqualTo(200);
    }

    private LiveClusterVerifier verifier(Map<String, String> headers, UnaryOperator<String> environment) {
        return new LiveClusterVerifier("http://127.0.0.1:" + server.getAddress().getPort(), headers, environment);
    }

    private static ClusterClassification classification(String category, boolean liveVerifiable) {
        return new ClusterClassification(category, 0, "GET /orders", 500, "d", "r", liveVerifiable);
    }

    private static TriageTestCase testCase(int originalCode, String expected, String authorization) {
        return TriageFixtures.testCase(7, """
                {"testId": "Test 7", "result": "error", "expectedResult": "%s", "contractPath": "/orders/{id}",
                 "request": {"httpMethod": "GET", "url": "http://localhost:8080/orders/1", "sendBody": true, "payload": "{}",
                   "headers": [{"key": "Authorization", "value": "%s"}]},
                 "response": {"responseCode": %d}}
                """.formatted(expected, authorization, originalCode));
    }
}
