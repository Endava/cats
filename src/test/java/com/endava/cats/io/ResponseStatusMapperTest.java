package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.IgnoreArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.config.CatsProjectConfigLoader;
import com.endava.cats.config.ResponseStatusMappingConfig;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsExecutionLimitReachedException;
import com.endava.cats.execution.ExecutionStopController;
import com.endava.cats.execution.ExecutionSummaryProvider;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.http.BypassAuthenticationFuzzer;
import com.endava.cats.fuzzer.http.HeadGetParityAndAuthBypassFuzzer;
import com.endava.cats.fuzzer.http.HttpMethodFuzzerUtil;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.index.SpecPositionIndex;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseExporter;
import com.endava.cats.report.TestCaseExporterHtmlOnly;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.report.har.HarArchiveBuilder;
import com.endava.cats.report.har.HarModels;
import com.endava.cats.report.sarif.SarifModels;
import com.endava.cats.report.sarif.SarifReportBuilder;
import com.endava.cats.report.wfc.CatsWfcFaultCategory;
import com.endava.cats.report.wfc.WfcFaultClassifier;
import com.endava.cats.report.wfc.WfcReportBuilder;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import com.endava.cats.tui.model.TestResultSnapshot;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.webfuzzing.commons.faults.DefinedFaultCategory;
import com.webfuzzing.commons.report.FaultCategoryId;
import com.webfuzzing.commons.report.Report;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

@QuarkusTest
class ResponseStatusMapperTest {

    private static WireMockServer wireMockServer;

    @Inject
    FilterArguments injectedFilterArguments;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void startServer() {
        wireMockServer = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMockServer.start();
    }

    @AfterAll
    static void stopServer() {
        if (wireMockServer != null) {
            wireMockServer.stop();
        }
    }

    @BeforeEach
    void resetServer() {
        wireMockServer.resetAll();
    }

    @Test
    void shouldReturnOriginalInstanceWhenUnconfigured() {
        CatsResponse response = jsonResponse(200, "{\"result\":{\"providerCode\":400}}");

        CatsResponse mapped = ResponseStatusMapper.resolve(response, ResponseStatusMappingConfig.EMPTY);

        Assertions.assertThat(mapped).isSameAs(response);
        Assertions.assertThat(mapped.isStatusRemapped()).isFalse();
        Assertions.assertThat(mapped.getWireResponseCode()).isNull();
        Assertions.assertThat(mapped.effectiveWireResponseCode()).isEqualTo(200);
        Assertions.assertThat(mapped.getResponseCodeDisplay()).isEqualTo("200");
    }

    @ParameterizedTest
    @CsvSource({
            "'{\"result\":{\"providerCode\":400}}', 400",
            "'{\"result\":{\"providerCode\":\"404\"}}', 404",
            "'{\"result\":{\"providerCode\":\" 500 \"}}', 500",
            "'{\"result\":{\"providerCode\":204}}', 204"
    })
    void shouldMapNumericHttpStatusFromNestedJsonField(String body, int expectedStatus) {
        ResponseStatusMappingConfig config = ResponseStatusMappingConfig.forField("result.providerCode");
        CatsResponse response = jsonResponse(200, body);

        CatsResponse mapped = ResponseStatusMapper.resolve(response, config);

        Assertions.assertThat(mapped.getResponseCode()).isEqualTo(expectedStatus);
        Assertions.assertThat(mapped.getWireResponseCode()).isEqualTo(200);
        Assertions.assertThat(mapped.effectiveWireResponseCode()).isEqualTo(200);
        Assertions.assertThat(mapped.isStatusRemapped()).isTrue();
        Assertions.assertThat(mapped.getStatusMappedFrom()).isEqualTo("result.providerCode");
        Assertions.assertThat(mapped.getResponseCodeDisplay())
                .isEqualTo("%d (wire: 200 via result.providerCode)".formatted(expectedStatus));
        Assertions.assertThat(mapped.getBody()).isEqualTo(body);
    }

    @Test
    void shouldMapNonHttpVendorCodesUsingValuesMap() {
        ResponseStatusMappingConfig config = new ResponseStatusMappingConfig(
                "result.code",
                Set.of(200),
                Map.of("0", 200, "4001", 400, "ERR_NOT_FOUND", 404, "false", 422));

        CatsResponse ok = ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"code\":0}}"), config);
        CatsResponse badReq = ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"code\":4001}}"), config);
        CatsResponse notFound = ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"code\":\"ERR_NOT_FOUND\"}}"), config);
        CatsResponse unprocessable = ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"code\":false}}"), config);

        Assertions.assertThat(ok.getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ok.isStatusRemapped()).isFalse();
        Assertions.assertThat(badReq.getResponseCode()).isEqualTo(400);
        Assertions.assertThat(badReq.isStatusRemapped()).isTrue();
        Assertions.assertThat(notFound.getResponseCode()).isEqualTo(404);
        Assertions.assertThat(unprocessable.getResponseCode()).isEqualTo(422);
    }

    @Test
    void shouldLeaveWireStatusUntouchedOnNonMatchingOrInvalidInputs() {
        ResponseStatusMappingConfig config = ResponseStatusMappingConfig.forField("result.providerCode");

        Assertions.assertThat(ResponseStatusMapper.resolve(null, config)).isNull();
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"providerCode\":200}}"), config).isStatusRemapped()).isFalse();
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(401, "{\"result\":{\"providerCode\":400}}"), config).getResponseCode()).isEqualTo(401);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(429, "{\"result\":{\"providerCode\":400}}"), config).getResponseCode()).isEqualTo(429);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(503, "{\"result\":{\"providerCode\":400}}"), config).getResponseCode()).isEqualTo(503);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(999, "{\"result\":{\"providerCode\":400}}"), config).getResponseCode()).isEqualTo(999);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{}}"), config).getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"providerCode\":null}}"), config).getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"providerCode\":400.5}}"), config).getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"providerCode\":99}}"), config).getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"providerCode\":600}}"), config).getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"providerCode\":false}}"), config).getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "{\"result\":{\"providerCode\":{\"nested\":400}}}"), config).getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ResponseStatusMapper.resolve(jsonResponse(200, "<html>error</html>"), config).getResponseCode()).isEqualTo(200);

        CatsResponse truncated = CatsResponse.builder()
                .responseCode(200)
                .body("{\"result\":{\"providerCode\":400}}")
                .jsonBody(JsonUtils.parseAsJsonElement("{\"result\":{\"providerCode\":400}}"))
                .bodyTruncated(true)
                .build();
        Assertions.assertThat(ResponseStatusMapper.resolve(truncated, config).getResponseCode()).isEqualTo(200);
    }

    @Test
    void shouldHonorCustomWhenHttpStatusAndCliFieldOverride() {
        ResponseStatusMappingConfig yamlConfig = new ResponseStatusMappingConfig(
                "legacy.code", Set.of(200, 201), Map.of("FAIL", 400));
        ResponseStatusMappingConfig overridden = yamlConfig.withFieldOverride("result.providerCode");

        CatsResponse mapped = ResponseStatusMapper.resolve(
                jsonResponse(201, "{\"result\":{\"providerCode\":\"FAIL\"}}"), overridden);

        Assertions.assertThat(mapped.getResponseCode()).isEqualTo(400);
        Assertions.assertThat(mapped.getWireResponseCode()).isEqualTo(201);
        Assertions.assertThat(mapped.getStatusMappedFrom()).isEqualTo("result.providerCode");
    }

    @Test
    void shouldKeepCatsResponseJsonBackwardCompatibleWhenNotRemapped() {
        CatsResponse normal = jsonResponse(200, "{\"ok\":true}");
        CatsResponse remapped = ResponseStatusMapper.resolve(
                jsonResponse(200, "{\"result\":{\"providerCode\":400}}"),
                ResponseStatusMappingConfig.forField("result.providerCode"));

        JsonObject normalJson = JsonParser.parseString(JsonUtils.GSON.toJson(normal)).getAsJsonObject();
        JsonObject remappedJson = JsonParser.parseString(JsonUtils.GSON.toJson(remapped)).getAsJsonObject();
        CatsResponse legacyDeserialized = JsonUtils.GSON.fromJson(
                "{\"responseCode\":200,\"httpMethod\":\"GET\",\"responseTimeInMs\":5}", CatsResponse.class);

        Assertions.assertThat(normalJson.get("wireResponseCode").isJsonNull()).isTrue();
        Assertions.assertThat(normalJson.get("statusMappedFrom").isJsonNull()).isTrue();
        Assertions.assertThat(remappedJson.get("responseCode").getAsInt()).isEqualTo(400);
        Assertions.assertThat(remappedJson.get("wireResponseCode").getAsInt()).isEqualTo(200);
        Assertions.assertThat(remappedJson.get("statusMappedFrom").getAsString()).isEqualTo("result.providerCode");
        Assertions.assertThat(legacyDeserialized.getResponseCode()).isEqualTo(200);
        Assertions.assertThat(legacyDeserialized.effectiveWireResponseCode()).isEqualTo(200);
        Assertions.assertThat(legacyDeserialized.isStatusRemapped()).isFalse();
        Assertions.assertThat(legacyDeserialized.getResponseCodeDisplay()).isEqualTo("200");
    }

    @Test
    void shouldIntegrateEndToEndWithServiceCallerResourcePoolTestCaseListenerReportsHarAndSnapshot() throws Exception {
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/orders/invalid"))
                .willReturn(WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"result\":{\"providerCode\":400,\"message\":\"Invalid amount\"},\"id\":\"bad-order-1\"}")));
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/orders/valid"))
                .willReturn(WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"result\":{\"providerCode\":200},\"id\":\"good-order-99\"}")));
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/orders/not-acceptable"))
                .willReturn(WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"result\":{\"providerCode\":406}}")));

        ApiArguments apiArgs = new ApiArguments();
        new CommandLine(apiArgs).parseArgs("-s", wireMockServer.baseUrl());
        ProcessingArguments procArgs = new ProcessingArguments();
        new CommandLine(procArgs).parseArgs("--responseStatusField", "result.providerCode");
        ReportingArguments reportArgs = new ReportingArguments();
        new CommandLine(reportArgs).parseArgs("--reportFormat", "HTML_ONLY", "--output", tempDir.toString());
        AuthArguments authArgs = new AuthArguments();
        ReflectionTestUtils.setField(authArgs, "filterArguments", injectedFilterArguments);
        FilterArguments filterArgs = injectedFilterArguments;
        FilesArguments filesArgs = new FilesArguments();
        CatsGlobalContext globalContext = new CatsGlobalContext();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        TestCaseListener listener = createRealListener(globalContext, stats, reportArgs, procArgs, filterArgs);

        RuntimeResourcePool pool = new RuntimeResourcePool(procArgs, filesArgs);
        WfcAuthProvider wfcAuth = new WfcAuthProvider(authArgs, apiArgs);
        ServiceCaller caller = new ServiceCaller(
                listener, filesArgs, authArgs, apiArgs, procArgs, reportArgs, wfcAuth,
                pool, filterArgs, new SessionHealthMonitor(wfcAuth), new AccessOutcomeLedger());
        caller.initHttpClient();
        caller.initRateLimiter();

        PrettyLogger fuzzerLogger = PrettyLoggerFactory.getLogger(ResponseStatusMapperTest.class);
        Fuzzer dummyFuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(dummyFuzzer.description()).thenReturn("Dummy fuzzer");
        FuzzingData dataOnly200 = buildFuzzingDataOnly200("/orders/invalid");
        CatsResponse[] capturedBad = new CatsResponse[1];

        // 1. Negative test: HTTP 200 with providerCode 400 against a spec declaring only 200 -> SUCCESS, no pool pollution
        listener.createAndExecuteTest(fuzzerLogger, dummyFuzzer, () -> {
            CatsResponse badResponse = caller.call(ServiceData.builder()
                    .relativePath("/orders/invalid").httpMethod(HttpMethod.POST)
                    .headers(Set.of()).contentType("application/json").payload("{\"amount\":-1}").build());
            capturedBad[0] = badResponse;
            listener.reportResult(fuzzerLogger, dataOnly200, badResponse, ResponseCodeFamilyPredefined.FOURXX);
        }, dataOnly200);
        Assertions.assertThat(capturedBad[0].getResponseCode()).isEqualTo(400);
        Assertions.assertThat(capturedBad[0].getWireResponseCode()).isEqualTo(200);
        Assertions.assertThat(pool.observedResourceCount()).isZero();
        Assertions.assertThat(stats.getSuccess()).isEqualTo(1);
        Assertions.assertThat(stats.getWarns()).isZero();
        Assertions.assertThat(stats.getErrors()).isZero();

        // 2. Positive test: HTTP 200 with providerCode 400 when expecting 2XX -> ERROR with clear wire label
        listener.createAndExecuteTest(fuzzerLogger, dummyFuzzer, () -> {
            CatsResponse badResponse = caller.call(ServiceData.builder()
                    .relativePath("/orders/invalid").httpMethod(HttpMethod.POST)
                    .headers(Set.of()).contentType("application/json").payload("{\"amount\":-1}").build());
            listener.reportResult(fuzzerLogger, dataOnly200, badResponse, ResponseCodeFamilyPredefined.TWOXX);
        }, dataOnly200);
        Assertions.assertThat(stats.getErrors()).isEqualTo(1);

        // 3. True 200 with providerCode 200 IS recorded in RuntimeResourcePool
        CatsResponse[] capturedGood = new CatsResponse[1];
        listener.createAndExecuteTest(fuzzerLogger, dummyFuzzer, () -> {
            CatsResponse goodResponse = caller.call(ServiceData.builder()
                    .relativePath("/orders/valid").httpMethod(HttpMethod.POST)
                    .headers(Set.of()).contentType("application/json").payload("{\"amount\":10}").build());
            capturedGood[0] = goodResponse;
            listener.reportResult(fuzzerLogger, dataOnly200, goodResponse, ResponseCodeFamilyPredefined.TWOXX);
        }, dataOnly200);
        Assertions.assertThat(capturedGood[0].getResponseCode()).isEqualTo(200);
        Assertions.assertThat(capturedGood[0].isStatusRemapped()).isFalse();
        Assertions.assertThat(pool.observedResourceCount()).isGreaterThan(0);

        // 4. Remapped 406 does NOT trigger HTTP Accept:*/* transport retry (only 1 wire request)
        CatsResponse[] captured406 = new CatsResponse[1];
        listener.createAndExecuteTest(fuzzerLogger, dummyFuzzer, () -> {
            CatsResponse remapped406 = caller.call(ServiceData.builder()
                    .relativePath("/orders/not-acceptable").httpMethod(HttpMethod.POST)
                    .headers(Set.of()).contentType("application/json").payload("{}").build());
            captured406[0] = remapped406;
            listener.reportResult(fuzzerLogger, dataOnly200, remapped406, ResponseCodeFamilyPredefined.FOURXX_MT);
        }, dataOnly200);
        Assertions.assertThat(captured406[0].getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.postRequestedFor(WireMock.urlEqualTo("/orders/not-acceptable")));

        // 5. Direct callService (used by ReplayCommand) preserves raw wire status 200
        CatsResponse rawReplayResponse = caller.callService(CatsRequest.builder()
                .httpMethod("POST").url(wireMockServer.baseUrl() + "/orders/invalid")
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .payload("{\"amount\":-1}").build(), Set.of());
        Assertions.assertThat(rawReplayResponse.getResponseCode()).isEqualTo(200);
        Assertions.assertThat(rawReplayResponse.isStatusRemapped()).isFalse();

        // 6. Remapped 200 -> 204 with JSON body does not trip RFC 9110 no-content payload error
        CatsResponse remapped204 = ResponseStatusMapper.resolve(
                jsonResponse(200, "{\"result\":{\"providerCode\":204}}"),
                ResponseStatusMappingConfig.forField("result.providerCode"));
        listener.createAndExecuteTest(fuzzerLogger, dummyFuzzer, () -> {
            listener.addRequest(CatsRequest.builder().httpMethod("POST")
                    .url(wireMockServer.baseUrl() + "/orders/invalid").payload("{}").build());
            listener.addResponse(remapped204);
            listener.reportResult(fuzzerLogger, dataOnly200, remapped204, ResponseCodeFamilyPredefined.TWOXX);
        }, dataOnly200);
        // Test 1 (400/FOURXX) + Test 3 (true 200 matching wire schema) + Test 4 (406/FOURXX_MT) + Test 5 (204/TWOXX) = 4 successes; Test 2 = 1 error
        Assertions.assertThat(stats.getSuccess()).isEqualTo(4);
        Assertions.assertThat(stats.getWarns()).isZero();
        Assertions.assertThat(stats.getErrors()).isEqualTo(1);

        // 7. HTML report shows wire status label; JSON preserves clean resultReason; HAR preserves wire HTTP 200; TUI snapshot preserves label
        assertReportHarAndSnapshotArtifacts(reportArgs, capturedBad[0]);
    }

    private void assertReportHarAndSnapshotArtifacts(ReportingArguments reportArgs, CatsResponse capturedBad) throws IOException {
        String htmlTest1 = Files.readString(tempDir.resolve("Test1.html"));
        String htmlTest2 = Files.readString(tempDir.resolve("Test2.html"));
        String jsonTest2 = Files.readString(tempDir.resolve("Test2.json"));
        Assertions.assertThat(htmlTest1).contains("400 (wire: 200 via result.providerCode)");
        Assertions.assertThat(htmlTest2)
                .contains("actual [400 (wire: 200 via result.providerCode)]")
                .contains("<strong>400 (wire: 200 via result.providerCode)</strong>");
        Assertions.assertThat(jsonTest2)
                .contains(CatsResultFactory.Reason.UNEXPECTED_RESPONSE_CODE.value() + ": 400");

        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setFuzzer("NegativeFuzzer");
        tc.setResult("success");
        tc.setRequest(CatsRequest.builder().httpMethod("POST")
                .url(wireMockServer.baseUrl() + "/orders/invalid").payload("{}").build());
        tc.setResponse(capturedBad);

        HarModels.HarArchive har = HarArchiveBuilder.build(List.of(tc), "test", reportArgs);
        Assertions.assertThat(har.log().entries().getFirst().response().status()).isEqualTo(200);

        TestResultSnapshot snapshot = TestResultSnapshot.from(tc, reportArgs);
        Assertions.assertThat(snapshot.response().responseCodeDisplay())
                .isEqualTo("400 (wire: 200 via result.providerCode)");
    }

    @Test
    void shouldStillValidateSchemaWhenRemappedStatusIsExplicitlyDocumentedInContract() throws IOException {
        CatsGlobalContext globalContext = new CatsGlobalContext();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ReportingArguments reportArgs = new ReportingArguments();
        new CommandLine(reportArgs).parseArgs("--reportFormat", "HTML_ONLY", "--output", tempDir.toString());
        ProcessingArguments procArgs = new ProcessingArguments();
        TestCaseListener listener = createRealListener(globalContext, stats, reportArgs, procArgs, new FilterArguments());

        Schema<Object> schema400 = new Schema<>();
        schema400.setType("object");
        Schema<Object> errField = new Schema<>();
        errField.setType("string");
        schema400.setProperties(Map.of("errorCode", errField));
        schema400.setRequired(List.of("errorCode"));

        FuzzingData dataWithDocumented400 = FuzzingData.builder()
                .path("/orders")
                .method(HttpMethod.POST)
                .responseCodes(Set.of("200", "400"))
                .responseContentTypes(Map.of("200", List.of("application/json"), "400", List.of("application/json")))
                .responses(Map.of("200", List.of("{\"data\":\"ok\"}"), "400", List.of("{\"errorCode\":\"E1\"}")))
                .responseSchemaDefinitions(Map.of("400", Map.of("application/json", schema400)))
                .reqSchema(new Schema<>())
                .build();

        CatsResponse remapped400MissingRequired = ResponseStatusMapper.resolve(
                jsonResponse(200, "{\"result\":{\"providerCode\":400}}"),
                ResponseStatusMappingConfig.forField("result.providerCode"));

        PrettyLogger logger = PrettyLoggerFactory.getLogger(ResponseStatusMapperTest.class);
        Fuzzer fuzzer = Mockito.mock(Fuzzer.class);
        listener.createAndExecuteTest(logger, fuzzer, () -> {
            listener.addRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/orders").payload("{}").build());
            listener.addResponse(remapped400MissingRequired);
            listener.reportResult(logger, dataWithDocumented400, remapped400MissingRequired, ResponseCodeFamilyPredefined.FOURXX);
        }, dataWithDocumented400);

        Assertions.assertThat(stats.getWarns()).isEqualTo(1);
    }

    @Test
    void shouldFilterInvalidStatusesDefensivelyAndIgnoreNotAJsonEnvelopeWhenBodyIsNull() {
        Set<Integer> dirtyTriggers = new HashSet<>();
        dirtyTriggers.add(null);
        dirtyTriggers.add(99);
        dirtyTriggers.add(700);
        Map<String, Integer> dirtyValues = new HashMap<>();
        dirtyValues.put("OK", 200);
        dirtyValues.put("BAD", 999);
        dirtyValues.put(null, 400);
        dirtyValues.put("NULL_VAL", null);

        ResponseStatusMappingConfig cleaned = new ResponseStatusMappingConfig("notAJson", dirtyTriggers, dirtyValues);

        Assertions.assertThat(cleaned.whenHttpStatus()).containsExactly(200);
        Assertions.assertThat(cleaned.values()).containsExactlyEntriesOf(Map.of("OK", 200));
        Assertions.assertThat(cleaned.withFieldOverride("notAJson")).isSameAs(cleaned);

        CatsResponse syntheticNotAJson = CatsResponse.builder()
                .responseCode(200)
                .body(null)
                .jsonBody(JsonUtils.parseAsJsonElement("{\"notAJson\":\"400\"}"))
                .build();
        Assertions.assertThat(ResponseStatusMapper.resolve(syntheticNotAJson, cleaned).isStatusRemapped()).isFalse();
    }

    @Test
    void shouldWireCatsYmlResponseStatusMappingThroughFilesArgumentsAndRespectCliFieldOverride() throws Exception {
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/vendor"))
                .willReturn(WireMock.aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"envelope\":{\"code\":\"ERR_BAD\"},\"alt\":{\"code\":\"ERR_BAD\"}}")));

        Path catsYml = tempDir.resolve("cats.yml");
        Files.writeString(catsYml, """
                responseStatusMapping:
                  field: envelope.code
                  whenHttpStatus: [201]
                  values:
                    ERR_BAD: 422
                """);
        CatsProjectConfig projectConfig = CatsProjectConfigLoader.load(catsYml, true);
        ConfigOptions configOptions = new ConfigOptions();
        configOptions.setProjectConfig(projectConfig);

        FilesArguments filesArgs = new FilesArguments();
        ReflectionTestUtils.setField(filesArgs, "configOptions", configOptions);

        ApiArguments apiArgs = new ApiArguments();
        new CommandLine(apiArgs).parseArgs("-s", wireMockServer.baseUrl());
        ProcessingArguments procArgs = new ProcessingArguments();
        ReportingArguments reportArgs = new ReportingArguments();
        new CommandLine(reportArgs).parseArgs("--reportFormat", "HTML_ONLY", "--output", tempDir.toString());
        AuthArguments authArgs = new AuthArguments();
        ReflectionTestUtils.setField(authArgs, "filterArguments", injectedFilterArguments);

        CatsGlobalContext globalContext = new CatsGlobalContext();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        TestCaseListener listener = createRealListener(globalContext, stats, reportArgs, procArgs, injectedFilterArguments);
        WfcAuthProvider wfcAuth = new WfcAuthProvider(authArgs, apiArgs);
        ServiceCaller caller = new ServiceCaller(
                listener, filesArgs, authArgs, apiArgs, procArgs, reportArgs, wfcAuth,
                new RuntimeResourcePool(procArgs, filesArgs), injectedFilterArguments,
                new SessionHealthMonitor(wfcAuth), new AccessOutcomeLedger());
        caller.initHttpClient();
        caller.initRateLimiter();

        PrettyLogger logger = PrettyLoggerFactory.getLogger(ResponseStatusMapperTest.class);
        Fuzzer fuzzer = Mockito.mock(Fuzzer.class);
        FuzzingData dataOnly200 = buildFuzzingDataOnly200("/vendor");

        CatsResponse[] fromYaml = new CatsResponse[1];
        listener.createAndExecuteTest(logger, fuzzer, () -> {
            fromYaml[0] = caller.call(ServiceData.builder()
                    .relativePath("/vendor").httpMethod(HttpMethod.POST)
                    .headers(Set.of()).contentType("application/json").payload("{}").build());
            listener.reportResult(logger, dataOnly200, fromYaml[0], ResponseCodeFamilyPredefined.FOURXX);
        }, dataOnly200);

        Assertions.assertThat(fromYaml[0].getResponseCode()).isEqualTo(422);
        Assertions.assertThat(fromYaml[0].getWireResponseCode()).isEqualTo(201);
        Assertions.assertThat(fromYaml[0].getStatusMappedFrom()).isEqualTo("envelope.code");
        // Wire 201 and effective 422 are both undocumented in dataOnly200 -> warn with clean reason and wire label in details
        Assertions.assertThat(stats.getWarns()).isEqualTo(1);
        String jsonTest1 = Files.readString(tempDir.resolve("Test1.json"));
        Assertions.assertThat(jsonTest1)
                .contains("\"resultReason\": \"Undocumented response code: 422\"")
                .contains("422 (wire: 201 via envelope.code)");

        // CLI --responseStatusField overrides cats.yml field while keeping whenHttpStatus and values
        new CommandLine(procArgs).parseArgs("--responseStatusField", "alt.code");
        CatsResponse[] fromCliOverride = new CatsResponse[1];
        listener.createAndExecuteTest(logger, fuzzer, () ->
                fromCliOverride[0] = caller.call(ServiceData.builder()
                        .relativePath("/vendor").httpMethod(HttpMethod.POST)
                        .headers(Set.of()).contentType("application/json").payload("{}").build()),
                dataOnly200);
        Assertions.assertThat(fromCliOverride[0].getResponseCode()).isEqualTo(422);
        Assertions.assertThat(fromCliOverride[0].getStatusMappedFrom()).isEqualTo("alt.code");
    }

    @Test
    void shouldSafelyResolveReplayForOmittedFieldVendorNumericMalformedTruncatedAndSensitiveValues() {
        CatsResponse savedSymbolic = CatsResponse.builder()
                .responseCode(500)
                .wireResponseCode(200)
                .statusMappedFrom("result.code")
                .jsonBody(JsonUtils.parseAsJsonElement("{\"result\":{\"code\":\"ERR_INTERNAL\"}}"))
                .build();

        // Explicit --responseStatusField without values map must still match saved symbolic code instead of returning wire 200
        ResponseStatusMappingConfig fieldOnly = ResponseStatusMappingConfig.forField("result.code");
        ResponseStatusMapper.ReplayResolution sameWithFieldOnly = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":{\"code\":\"ERR_INTERNAL\"}}"), savedSymbolic, fieldOnly);
        Assertions.assertThat(sameWithFieldOnly.inconclusive()).isFalse();
        Assertions.assertThat(sameWithFieldOnly.response().getResponseCode()).isEqualTo(500);

        // Omitted, object or array status field on a previously mapped target must be inconclusive (never FIXED)
        Assertions.assertThat(List.of("{\"other\":\"ok\"}", "{\"result\":{\"code\":{\"error\":500}}}", "{\"result\":{\"code\":[500]}}"))
                .map(body -> ResponseStatusMapper.resolveForReplay(jsonResponse(200, body), savedSymbolic, ResponseStatusMappingConfig.EMPTY))
                .allSatisfy(resolution -> Assertions.assertThat(resolution.inconclusiveReason()).contains("missing or non-primitive", "result.code"));

        // An explicit override selecting another field must not inherit the saved field's vendor-code rules
        ResponseStatusMapper.ReplayResolution otherField = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"alt\":{\"status\":200},\"result\":{\"code\":\"ERR_INTERNAL\"}}"),
                savedSymbolic, ResponseStatusMappingConfig.forField("alt.status"));
        Assertions.assertThat(otherField.inconclusive()).isFalse();
        Assertions.assertThat(otherField.response().getResponseCode()).isEqualTo(200);

        // Malformed JSON on wire 200 (broken, unquoted keys, trailing JSON) must not throw and must be inconclusive
        CatsResponse malformedLive = CatsResponse.builder().responseCode(200).body("{broken").build();
        ResponseStatusMapper.ReplayResolution malformedRes = ResponseStatusMapper.resolveForReplay(
                malformedLive, savedSymbolic, ResponseStatusMappingConfig.EMPTY);
        Assertions.assertThat(malformedRes.inconclusive()).isTrue();
        Assertions.assertThat(malformedRes.inconclusiveReason()).contains("malformed");
        Assertions.assertThat(ResponseStatusMapper.resolve(malformedLive, fieldOnly)).isSameAs(malformedLive);

        CatsResponse unquotedKeyLive = CatsResponse.builder()
                .responseCode(200).body("{status:200}")
                .jsonBody(JsonUtils.parseAsJsonElement("{status:200}")).build();
        CatsResponse trailingJsonLive = CatsResponse.builder()
                .responseCode(200).body("{\"status\":200}[]")
                .jsonBody(JsonUtils.parseAsJsonElement("{\"status\":200}[]")).build();
        CatsResponse savedStatusField = CatsResponse.builder()
                .responseCode(500).wireResponseCode(200).statusMappedFrom("status")
                .body("{\"status\":500}").jsonBody(JsonUtils.parseAsJsonElement("{\"status\":500}")).build();
        Assertions.assertThat(ResponseStatusMapper.resolveForReplay(unquotedKeyLive, savedStatusField, null).inconclusive())
                .isTrue();
        Assertions.assertThat(ResponseStatusMapper.resolveForReplay(trailingJsonLive, savedStatusField, null).inconclusive())
                .isTrue();
        Assertions.assertThat(ResponseStatusMapper.resolve(unquotedKeyLive,
                new ResponseStatusMappingConfig("status", Set.of(200), Map.of())).getResponseCode()).isEqualTo(200);
        Assertions.assertThat(ResponseStatusMapper.resolve(trailingJsonLive,
                new ResponseStatusMappingConfig("status", Set.of(200), Map.of())).getResponseCode()).isEqualTo(200);

        // Unchanged vendor numeric "404" configured to mean 500 must stay 500 when replayed without config
        CatsResponse savedVendorNumeric = CatsResponse.builder()
                .responseCode(500)
                .wireResponseCode(200)
                .statusMappedFrom("result.code")
                .jsonBody(JsonUtils.parseAsJsonElement("{\"result\":{\"code\":\"404\"}}"))
                .build();
        ResponseStatusMapper.ReplayResolution unchangedVendor404 = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":{\"code\":\"404\"}}"), savedVendorNumeric, ResponseStatusMappingConfig.EMPTY);
        Assertions.assertThat(unchangedVendor404.inconclusive()).isFalse();
        Assertions.assertThat(unchangedVendor404.response().getResponseCode()).isEqualTo(500);

        // Changed value on a custom-mapped vendor numeric envelope without original config must be inconclusive
        ResponseStatusMapper.ReplayResolution changedVendorWithoutConfig = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":{\"code\":\"200\"}}"), savedVendorNumeric, ResponseStatusMappingConfig.EMPTY);
        Assertions.assertThat(changedVendorWithoutConfig.inconclusive()).isTrue();

        // Field-only CLI override (--responseStatusField result.code without values:) must also preserve "404" -> 500
        ResponseStatusMapper.ReplayResolution fieldOnlyVendor404 = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":{\"code\":\"404\"}}"), savedVendorNumeric, fieldOnly);
        Assertions.assertThat(fieldOnlyVendor404.inconclusive()).isFalse();
        Assertions.assertThat(fieldOnlyVendor404.response().getResponseCode()).isEqualTo(500);
        ResponseStatusMapper.ReplayResolution fieldOnlyVendorChanged = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":{\"code\":\"200\"}}"), savedVendorNumeric, fieldOnly);
        Assertions.assertThat(fieldOnlyVendorChanged.inconclusive()).isTrue();

        // Unknown/sensitive token in status field must be inconclusive and NEVER echo the raw token value
        String dummyToken = "dummy-secret-token-xyz-999";
        ResponseStatusMapper.ReplayResolution unknownToken = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":{\"code\":\"" + dummyToken + "\"}}"), savedSymbolic, fieldOnly);
        Assertions.assertThat(unknownToken.inconclusive()).isTrue();
        Assertions.assertThat(unknownToken.inconclusiveReason())
                .doesNotContain(dummyToken)
                .contains("result.code");

        // Truncated wire-200 live replay body must be flagged inconclusive instead of claiming FIXED (wire 200)
        CatsResponse truncatedLive = CatsResponse.builder()
                .responseCode(200)
                .body("{\"result\":{\"code\":\"ERR_INT")
                .bodyTruncated(true)
                .build();
        ResponseStatusMapper.ReplayResolution truncatedRes = ResponseStatusMapper.resolveForReplay(
                truncatedLive, savedSymbolic, ResponseStatusMappingConfig.EMPTY);
        Assertions.assertThat(truncatedRes.inconclusive()).isTrue();
        Assertions.assertThat(truncatedRes.inconclusiveReason()).contains("truncated");
    }

    @Test
    void shouldUseWireStatusForAuthenticationRotationAndSessionHealthMonitoring() throws Exception {
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/wire200-embedded401"))
                .willReturn(WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"result\":{\"providerCode\":401}}")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/wire401-embedded200"))
                .willReturn(WireMock.aResponse()
                        .withStatus(401)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"result\":{\"providerCode\":200}}")));

        ApiArguments apiArgs = new ApiArguments();
        new CommandLine(apiArgs).parseArgs("-s", wireMockServer.baseUrl());
        ProcessingArguments procArgs = new ProcessingArguments();
        ReportingArguments reportArgs = new ReportingArguments();
        new CommandLine(reportArgs).parseArgs("--reportFormat", "HTML_ONLY", "--output", tempDir.toString());
        AuthArguments authArgs = new AuthArguments();
        ReflectionTestUtils.setField(authArgs, "filterArguments", injectedFilterArguments);
        FilesArguments filesArgs = new FilesArguments();
        Path catsYml = tempDir.resolve("auth-cats.yml");
        Files.writeString(catsYml, """
                responseStatusMapping:
                  field: result.providerCode
                  whenHttpStatus: [200, 401]
                """);
        ConfigOptions configOptions = new ConfigOptions();
        configOptions.setProjectConfig(CatsProjectConfigLoader.load(catsYml, true));
        ReflectionTestUtils.setField(filesArgs, "configOptions", configOptions);

        CatsGlobalContext globalContext = new CatsGlobalContext();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        TestCaseListener listener = createRealListener(globalContext, stats, reportArgs, procArgs, injectedFilterArguments);

        WfcAuthProvider wfcAuth = Mockito.mock(WfcAuthProvider.class);
        Mockito.when(wfcAuth.isEnabled()).thenReturn(true);
        Mockito.when(wfcAuth.hasAnyRequestSucceeded()).thenReturn(true);
        Mockito.when(wfcAuth.getHeaders(Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(Map.of());
        Mockito.when(wfcAuth.getAuthenticationHeaderNames()).thenReturn(Set.of("Authorization"));
        Mockito.when(wfcAuth.getAuthenticationQueryParamNames()).thenReturn(Set.of());
        Mockito.when(wfcAuth.applyQueryParams(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        SessionHealthMonitor sessionHealth = Mockito.mock(SessionHealthMonitor.class);

        ServiceCaller caller = new ServiceCaller(
                listener, filesArgs, authArgs, apiArgs, procArgs, reportArgs, wfcAuth,
                new RuntimeResourcePool(procArgs, filesArgs), injectedFilterArguments,
                sessionHealth, new AccessOutcomeLedger());
        caller.initHttpClient();
        caller.initRateLimiter();

        PrettyLogger logger = PrettyLoggerFactory.getLogger(ResponseStatusMapperTest.class);
        Fuzzer fuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(fuzzer.description()).thenReturn("Auth outcome wire guard");

        // 1. Wire HTTP 200 with embedded 401 -> auth & session monitor MUST receive wire 200 (no rotation/expiry)
        CatsResponse[] resp1 = new CatsResponse[1];
        listener.createAndExecuteTest(logger, fuzzer, () -> resp1[0] = caller.call(ServiceData.builder()
                .relativePath("/wire200-embedded401").httpMethod(HttpMethod.GET)
                .headers(Set.of()).contentType("application/json").payload("{}").build()),
                buildFuzzingDataOnly200("/wire200-embedded401"));
        Assertions.assertThat(resp1[0].getResponseCode()).isEqualTo(401);
        Assertions.assertThat(resp1[0].effectiveWireResponseCode()).isEqualTo(200);
        Mockito.verify(wfcAuth).recordOutcome("/wire200-embedded401", "GET", 200);
        Mockito.verify(sessionHealth).recordOutcome("/wire200-embedded401", HttpMethod.GET, 200, true);

        // 2. Wire HTTP 401 mapped to 200 -> auth & session monitor MUST receive wire 401 (reject/rotate identity)
        CatsResponse[] resp2 = new CatsResponse[1];
        listener.createAndExecuteTest(logger, fuzzer, () -> resp2[0] = caller.call(ServiceData.builder()
                .relativePath("/wire401-embedded200").httpMethod(HttpMethod.GET)
                .headers(Set.of()).contentType("application/json").payload("{}").build()),
                buildFuzzingDataOnly200("/wire401-embedded200"));
        Assertions.assertThat(resp2[0].getResponseCode()).isEqualTo(200);
        Assertions.assertThat(resp2[0].effectiveWireResponseCode()).isEqualTo(401);
        Mockito.verify(wfcAuth).recordOutcome("/wire401-embedded200", "GET", 401);
        Mockito.verify(sessionHealth).recordOutcome("/wire401-embedded200", HttpMethod.GET, 401, true);
    }

    @ParameterizedTest
    @CsvSource({"200, false", "401, true"})
    void shouldOnlyReportAuthenticationBypassForHeadWhenGetIsRejectedOnTheWire(int unauthenticatedWireStatus, boolean bypass) throws Exception {
        wireMockServer.stubFor(WireMock.any(WireMock.urlEqualTo("/accounts")).willReturn(WireMock.aResponse().withStatus(unauthenticatedWireStatus)
                .withHeader("Content-Type", "application/json").withBody("{\"status\":401}")));
        wireMockServer.stubFor(WireMock.any(WireMock.urlEqualTo("/accounts")).withHeader("Authorization", WireMock.equalTo("Bearer ok"))
                .willReturn(WireMock.okJson("{\"status\":200}")));
        wireMockServer.stubFor(WireMock.head(WireMock.urlEqualTo("/accounts")).willReturn(WireMock.ok().withHeader("Content-Type", "application/json")));
        ApiArguments apiArgs = new ApiArguments();
        new CommandLine(apiArgs).parseArgs("-s", wireMockServer.baseUrl());
        ProcessingArguments procArgs = new ProcessingArguments();
        new CommandLine(procArgs).parseArgs("--responseStatusField", "status");
        ReportingArguments reportArgs = new ReportingArguments();
        new CommandLine(reportArgs).parseArgs("--reportFormat", "HTML_ONLY", "--output", tempDir.toString());
        AuthArguments authArgs = new AuthArguments();
        ReflectionTestUtils.setField(authArgs, "filterArguments", injectedFilterArguments);
        FilesArguments filesArgs = new FilesArguments();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        TestCaseListener listener = createRealListener(new CatsGlobalContext(), stats, reportArgs, procArgs, injectedFilterArguments);
        WfcAuthProvider wfcAuth = new WfcAuthProvider(authArgs, apiArgs);
        AccessOutcomeLedger ledger = new AccessOutcomeLedger();
        ServiceCaller caller = new ServiceCaller(listener, filesArgs, authArgs, apiArgs, procArgs, reportArgs, wfcAuth,
                new RuntimeResourcePool(procArgs, filesArgs), injectedFilterArguments, new SessionHealthMonitor(wfcAuth), ledger);
        caller.initHttpClient();
        caller.initRateLimiter();
        SimpleExecutor executor = new SimpleExecutor(listener, caller);
        FuzzingData get = FuzzingData.builder().openApi(new OpenAPI()).path("/accounts").contractPath("/accounts").method(HttpMethod.GET)
                .headers(Set.of(CatsHeader.from("Authorization", "Bearer ok", true, null))).payload("{}").reqSchema(new Schema<>())
                .requestContentTypes(List.of("application/json")).responseCodes(Set.of("200", "401")).build();
        FuzzingData head = FuzzingData.builder().openApi(new OpenAPI()).path("/accounts").contractPath("/accounts").method(HttpMethod.HEAD)
                .headers(get.getHeaders()).payload("{}").reqSchema(new Schema<>()).pathItem(new PathItem())
                .requestContentTypes(List.of("application/json")).responseCodes(Set.of("200", "401")).build();

        new HeadGetParityAndAuthBypassFuzzer(executor, listener, filesArgs, caller).fuzz(get);
        Assertions.assertThat(stats.getErrors()).isEqualTo(bypass ? 1 : 0);
        Assertions.assertThat(stats.getSuccess()).isEqualTo(bypass ? 1 : 2);

        new BypassAuthenticationFuzzer(executor, filesArgs, caller).fuzz(head);
        new HttpMethodFuzzerUtil(listener, executor, procArgs).process(Mockito.mock(Fuzzer.class), head, HttpMethod.HEAD);
        Assertions.assertThat(stats.getErrors()).isEqualTo(bypass ? 1 : 0);
        Assertions.assertThat(stats.getWarns()).isZero();
        Assertions.assertThat(ledger.count(new AccessOutcomeLedger.Operation("/accounts", HttpMethod.HEAD),
                AccessOutcomeLedger.Identity.anonymous(), AccessOutcomeLedger.StatusClass.of(200))).isZero();
    }

    @Test
    void shouldMarkOnlySuccessfulHeadResponsesWithoutTheFieldAsUnknown() {
        ResponseStatusMappingConfig config = ResponseStatusMappingConfig.forField("status");
        CatsResponse head = CatsResponse.builder().httpMethod("HEAD").responseCode(200).body("").build();

        Assertions.assertThat(ResponseStatusMapper.resolve(head, config).isEffectiveStatusUnknown()).isTrue();
        Assertions.assertThat(ResponseStatusMapper.resolve(head, ResponseStatusMappingConfig.EMPTY).isEffectiveStatusUnknown()).isFalse();
        Assertions.assertThat(ResponseStatusMapper.resolve(head.toBuilder().responseCode(401).build(), config).isEffectiveStatusUnknown()).isFalse();
        Assertions.assertThat(ResponseStatusMapper.resolve(head.toBuilder().httpMethod("GET").build(), config).isEffectiveStatusUnknown()).isFalse();
        Assertions.assertThat(ResponseStatusMapper.resolve(head.toBuilder().responseCode(500).build(),
                new ResponseStatusMappingConfig("status", Set.of(200, 500), Map.of())).isEffectiveStatusUnknown()).isFalse();
    }

    @Test
    void shouldNotTriggerUnauthenticatedOptionsOrBootstrapRetryOnEmbedded401() throws Exception {
        wireMockServer.stubFor(WireMock.options(WireMock.urlEqualTo("/auth-options"))
                .willReturn(WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"result\":{\"providerCode\":401}}")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/auth-bootstrap"))
                .willReturn(WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"result\":{\"providerCode\":401}}")));

        ApiArguments apiArgs = new ApiArguments();
        new CommandLine(apiArgs).parseArgs("-s", wireMockServer.baseUrl());
        ProcessingArguments procArgs = new ProcessingArguments();
        new CommandLine(procArgs).parseArgs("--responseStatusField", "result.providerCode");
        ReportingArguments reportArgs = new ReportingArguments();
        new CommandLine(reportArgs).parseArgs("--reportFormat", "HTML_ONLY", "--output", tempDir.toString());
        AuthArguments authArgs = new AuthArguments();
        ReflectionTestUtils.setField(authArgs, "filterArguments", injectedFilterArguments);
        FilesArguments filesArgs = new FilesArguments();
        CatsGlobalContext globalContext = new CatsGlobalContext();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        TestCaseListener listener = createRealListener(globalContext, stats, reportArgs, procArgs, injectedFilterArguments);

        WfcAuthProvider wfcAuth = Mockito.mock(WfcAuthProvider.class);
        Mockito.when(wfcAuth.isEnabled()).thenReturn(true);
        Mockito.when(wfcAuth.hasAnyRequestSucceeded()).thenReturn(false);
        Mockito.when(wfcAuth.getHeaders(Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(Map.of());
        Mockito.when(wfcAuth.getAuthenticationHeaderNames()).thenReturn(Set.of("Authorization"));
        Mockito.when(wfcAuth.getAuthenticationQueryParamNames()).thenReturn(Set.of());
        Mockito.when(wfcAuth.applyQueryParams(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        ServiceCaller caller = new ServiceCaller(
                listener, filesArgs, authArgs, apiArgs, procArgs, reportArgs, wfcAuth,
                new RuntimeResourcePool(procArgs, filesArgs), injectedFilterArguments,
                new SessionHealthMonitor(wfcAuth), new AccessOutcomeLedger());
        caller.initHttpClient();
        caller.initRateLimiter();

        CatsHeader authHeader = CatsHeader.builder().name("Authorization").value("Bearer secret-token").build();
        PrettyLogger logger = PrettyLoggerFactory.getLogger(ResponseStatusMapperTest.class);
        Fuzzer fuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(fuzzer.description()).thenReturn("Auth retry guard");

        CatsResponse[] optionsResp = new CatsResponse[1];
        listener.createAndExecuteTest(logger, fuzzer, () -> optionsResp[0] = caller.call(ServiceData.builder()
                .relativePath("/auth-options").httpMethod(HttpMethod.OPTIONS)
                .headers(Set.of(authHeader)).contentType("application/json").payload("{}").build()),
                buildFuzzingDataOnly200("/auth-options"));
        Assertions.assertThat(optionsResp[0].getResponseCode()).isEqualTo(401);
        Assertions.assertThat(optionsResp[0].effectiveWireResponseCode()).isEqualTo(200);
        wireMockServer.verify(1, WireMock.optionsRequestedFor(WireMock.urlEqualTo("/auth-options")));

        CatsResponse[] getResp = new CatsResponse[1];
        listener.createAndExecuteTest(logger, fuzzer, () -> getResp[0] = caller.call(ServiceData.builder()
                .relativePath("/auth-bootstrap").httpMethod(HttpMethod.GET)
                .headers(Set.of(authHeader)).contentType("application/json").payload("{}").build()),
                buildFuzzingDataOnly200("/auth-bootstrap"));
        Assertions.assertThat(getResp[0].getResponseCode()).isEqualTo(401);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/auth-bootstrap")));
    }

    @Test
    void shouldNotTripAvailabilityCircuitBreakerOnEmbedded503AcrossHealthyEndpoints() throws Exception {
        ReportingArguments reportArgs = new ReportingArguments();
        new CommandLine(reportArgs).parseArgs("--reportFormat", "HTML_ONLY", "--output", tempDir.toString());
        ProcessingArguments procArgs = new ProcessingArguments();
        CatsGlobalContext globalContext = new CatsGlobalContext();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        StopArguments stopArgs = new StopArguments();
        new CommandLine(stopArgs).parseArgs("--stopAfterConsecutiveUnavailable", "3");
        ExecutionStopController stopController = new ExecutionStopController(stopArgs, stats);
        stopController.startSession();
        stopController.setPathsInScope(5);

        TestCaseListener listener = createRealListener(
                globalContext, stats, reportArgs, procArgs, injectedFilterArguments, stopController);
        PrettyLogger logger = PrettyLoggerFactory.getLogger(ResponseStatusMapperTest.class);
        Fuzzer fuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(fuzzer.description()).thenReturn("Breaker guard");

        for (int i = 1; i <= 5; i++) {
            String path = "/healthy-envelope-" + i;
            FuzzingData data = buildFuzzingDataOnly200(path);
            CatsResponse remapped503 = CatsResponse.builder()
                    .responseCode(503)
                    .wireResponseCode(200)
                    .statusMappedFrom("result.providerCode")
                    .responseContentType("application/json")
                    .body("{\"result\":{\"providerCode\":503}}")
                    .jsonBody(JsonUtils.parseAsJsonElement("{\"result\":{\"providerCode\":503}}"))
                    .build();
            listener.createAndExecuteTest(logger, fuzzer, () -> {
                listener.addRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost" + path).headers(List.of()).build());
                listener.addResponse(remapped503);
                listener.reportResult(logger, data, remapped503, ResponseCodeFamilyPredefined.TWOXX);
            }, data);
            Assertions.assertThatCode(stopController::checkAfterTest).doesNotThrowAnyException();
        }

        // Real wire 503 across 3 distinct endpoints MUST still trip the availability circuit breaker
        for (int i = 1; i <= 2; i++) {
            String path = "/down-wire-" + i;
            FuzzingData data = buildFuzzingDataOnly200(path);
            CatsResponse wire503 = CatsResponse.builder()
                    .responseCode(503)
                    .responseContentType("application/json")
                    .body("{}")
                    .jsonBody(JsonUtils.parseAsJsonElement("{}"))
                    .build();
            listener.createAndExecuteTest(logger, fuzzer, () -> {
                listener.addRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost" + path).headers(List.of()).build());
                listener.addResponse(wire503);
                listener.reportResult(logger, data, wire503, ResponseCodeFamilyPredefined.TWOXX);
            }, data);
        }
        FuzzingData thirdDown = buildFuzzingDataOnly200("/down-wire-3");
        CatsResponse thirdWire503 = CatsResponse.builder()
                .responseCode(503)
                .responseContentType("application/json")
                .body("{}")
                .jsonBody(JsonUtils.parseAsJsonElement("{}"))
                .build();
        Assertions.assertThatThrownBy(() -> listener.createAndExecuteTest(logger, fuzzer, () -> {
            listener.addRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/down-wire-3").headers(List.of()).build());
            listener.addResponse(thirdWire503);
            listener.reportResult(logger, thirdDown, thirdWire503, ResponseCodeFamilyPredefined.TWOXX);
        }, thirdDown)).isInstanceOf(CatsExecutionLimitReachedException.class);
    }

    @Test
    void shouldValidateWire200SchemaWhenEmbeddedStatusMapsToUndocumented204AndCatchMissingRequiredField() throws Exception {
        ReportingArguments reportArgs = new ReportingArguments();
        new CommandLine(reportArgs).parseArgs("--reportFormat", "HTML_ONLY", "--output", tempDir.toString());
        ProcessingArguments procArgs = new ProcessingArguments();
        CatsGlobalContext globalContext = new CatsGlobalContext();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        TestCaseListener listener = createRealListener(globalContext, stats, reportArgs, procArgs, injectedFilterArguments);

        FuzzingData data = buildFuzzingDataWithRequiredDataField("/envelope-204");
        PrettyLogger logger = PrettyLoggerFactory.getLogger(ResponseStatusMapperTest.class);
        Fuzzer fuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(fuzzer.description()).thenReturn("Schema guard");

        CatsResponse missingRequiredData = CatsResponse.builder()
                .responseCode(204)
                .wireResponseCode(200)
                .statusMappedFrom("result.providerCode")
                .responseContentType("application/json")
                .body("{\"result\":{\"providerCode\":204}}")
                .jsonBody(JsonUtils.parseAsJsonElement("{\"result\":{\"providerCode\":204}}"))
                .build();
        listener.createAndExecuteTest(logger, fuzzer, () -> {
            listener.addRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/envelope-204").headers(List.of()).build());
            listener.addResponse(missingRequiredData);
            listener.reportResult(logger, data, missingRequiredData, ResponseCodeFamilyPredefined.TWOXX);
        }, data);

        Assertions.assertThat(stats.getWarns()).isEqualTo(1);
        Assertions.assertThat(stats.getSuccess()).isZero();
        String test1Json = Files.readString(tempDir.resolve("Test1.json"));
        Assertions.assertThat(test1Json)
                .contains("\"resultReason\": \"Not matching response schema\"")
                .contains("data");

        CatsResponse validEnvelopeWithData = CatsResponse.builder()
                .responseCode(204)
                .wireResponseCode(200)
                .statusMappedFrom("result.providerCode")
                .responseContentType("application/json")
                .body("{\"result\":{\"providerCode\":204},\"data\":\"ok\"}")
                .jsonBody(JsonUtils.parseAsJsonElement("{\"result\":{\"providerCode\":204},\"data\":\"ok\"}"))
                .build();
        listener.createAndExecuteTest(logger, fuzzer, () -> {
            listener.addRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/envelope-204").headers(List.of()).build());
            listener.addResponse(validEnvelopeWithData);
            listener.reportResult(logger, data, validEnvelopeWithData, ResponseCodeFamilyPredefined.TWOXX);
        }, data);

        Assertions.assertThat(stats.getSuccess()).isEqualTo(1);
        Assertions.assertThat(stats.getWarns()).isEqualTo(1);
    }

    @Test
    void shouldAlignWireHttpStatusAndEffectiveStatusAcrossHarSarifAndWfcExports() {
        CatsTestCase mapped500 = new CatsTestCase();
        mapped500.setTestId("Test 1");
        mapped500.setFuzzer("HappyPathFuzzer");
        mapped500.setResult("error");
        mapped500.setResultReason("Unexpected response code: 500");
        mapped500.setResultDetails("Response does NOT match expected result. Response code [500 (wire: 200 via result.providerCode)]");
        mapped500.setContractPath("/orders");
        mapped500.setPath("/orders");
        mapped500.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost:8080/orders")
                .payload("{\"amount\":10}")
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .build());
        mapped500.setResponse(CatsResponse.builder()
                .responseCode(500)
                .wireResponseCode(200)
                .statusMappedFrom("result.providerCode")
                .responseContentType("application/json")
                .body("{\"result\":{\"providerCode\":500}}")
                .jsonBody(JsonUtils.parseAsJsonElement("{\"result\":{\"providerCode\":500}}"))
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .build());

        // 1. HAR: wire HTTP 200 + explicit _cats.effectiveStatusCode=500 & statusMappedFrom
        HarModels.HarArchive har = HarArchiveBuilder.build(List.of(mapped500), "1.0.0", new ReportingArguments());
        HarModels.HarEntry harEntry = har.log().entries().getFirst();
        Assertions.assertThat(harEntry.response().status()).isEqualTo(200);
        Assertions.assertThat(harEntry.cats().effectiveStatusCode()).isEqualTo(500);
        Assertions.assertThat(harEntry.cats().statusMappedFrom()).isEqualTo("result.providerCode");

        // 2. SARIF: httpStatusCode=200 (wire) + effectiveStatusCode=500 + statusMappedFrom
        CatsTestCaseSummary summary = CatsTestCaseSummary.fromCatsTestCase(mapped500);
        Assertions.assertThat(summary.getHttpResponseCode()).isEqualTo(500);
        Assertions.assertThat(summary.effectiveWireHttpResponseCode()).isEqualTo(200);
        Assertions.assertThat(summary.isStatusRemapped()).isTrue();

        SarifModels.SarifLog sarif = SarifReportBuilder.build(
                List.of(summary),
                new SarifReportBuilder.SarifBuildContext("1.0.0", "openapi.yml", new SpecPositionIndex(), new ReportingArguments()));
        Map<String, Object> props = sarif.runs().getFirst().results().getFirst().properties();
        Assertions.assertThat(props)
                .containsEntry("httpStatusCode", 200)
                .containsEntry("effectiveStatusCode", 500)
                .containsEntry("statusMappedFrom", "result.providerCode");

        // 3. WFC: covered endpoint uses wire 200 (counted as 2XX), does NOT emit wire HTTP_STATUS_500,
        //    still preserves the finding as CATS_UNEXPECTED_BEHAVIOUR
        OpenAPI openApi = buildOpenApiWithRequiredData("/orders");
        Report wfc = WfcReportBuilder.build(List.of(summary), null, openApi, List.of(), null, "1.0.0", 1L);
        Assertions.assertThat(wfc.getProblemDetails().getRest().getCoveredHttpStatus())
                .singleElement()
                .extracting(ce -> ce.getHttpStatus())
                .isEqualTo(Set.of(200));
        Assertions.assertThat(wfc.getExtra().getFirst().getCriteria())
                .anySatisfy(c -> {
                    Assertions.assertThat(c.getName()).isEqualTo("Documented Operations Returning 2XX");
                    Assertions.assertThat(c.getCovered()).isEqualTo(1);
                });
        Assertions.assertThat(wfc.getFaults().getFoundFaults())
                .flatMap(ff -> ff.getFaultCategories())
                .extracting(FaultCategoryId::getCode)
                .doesNotContain(DefinedFaultCategory.HTTP_STATUS_500.getCode())
                .contains(CatsWfcFaultCategory.CATS_UNEXPECTED_BEHAVIOUR.getCode());

        // 4. WFC passive wire-protocol checks: embedded 204/401 on wire 200 must NOT trigger RFC 9110 faults
        CatsTestCase mapped204 = new CatsTestCase();
        mapped204.setTestId("Test 2");
        mapped204.setFuzzer("HappyPathFuzzer");
        mapped204.setResult("success");
        mapped204.setContractPath("/orders");
        mapped204.setRequest(mapped500.getRequest());
        mapped204.setResponse(CatsResponse.builder()
                .responseCode(204)
                .wireResponseCode(200)
                .statusMappedFrom("result.providerCode")
                .body("{\"result\":{\"providerCode\":204},\"data\":\"ok\"}")
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .build());
        Assertions.assertThat(WfcFaultClassifier.classify(CatsTestCaseSummary.fromCatsTestCase(mapped204), mapped204))
                .isEmpty();

        // 5. Non-remapped real wire 500 still emits HTTP_STATUS_500 in WFC and omits effectiveStatusCode in HAR/SARIF
        CatsTestCase realWire500 = new CatsTestCase();
        realWire500.setTestId("Test 3");
        realWire500.setFuzzer("HappyPathFuzzer");
        realWire500.setResult("error");
        realWire500.setResultReason("Unexpected response code: 500");
        realWire500.setContractPath("/orders");
        realWire500.setRequest(mapped500.getRequest());
        realWire500.setResponse(CatsResponse.builder().responseCode(500).body("{}").headers(List.of()).build());
        CatsTestCaseSummary realSummary = CatsTestCaseSummary.fromCatsTestCase(realWire500);
        Assertions.assertThat(WfcFaultClassifier.classify(realSummary, realWire500))
                .extracting(FaultCategoryId::getCode)
                .contains(DefinedFaultCategory.HTTP_STATUS_500.getCode());
        Assertions.assertThat(HarArchiveBuilder.toEntry(realWire500, new ReportingArguments()).orElseThrow().cats().effectiveStatusCode())
                .isNull();
        SarifModels.SarifLog realSarif = SarifReportBuilder.build(
                List.of(realSummary),
                new SarifReportBuilder.SarifBuildContext("1.0.0", "openapi.yml", new SpecPositionIndex(), new ReportingArguments()));
        Assertions.assertThat(realSarif.runs().getFirst().results().getFirst().properties())
                .containsEntry("httpStatusCode", 500)
                .doesNotContainKey("effectiveStatusCode");
    }

    @SuppressWarnings("unchecked")
    private TestCaseListener createRealListener(CatsGlobalContext globalContext, ExecutionStatisticsListener stats,
                                                ReportingArguments reportArgs, ProcessingArguments procArgs,
                                                FilterArguments filterArgs) throws IOException {
        return createRealListener(globalContext, stats, reportArgs, procArgs, filterArgs,
                Mockito.mock(ExecutionStopController.class));
    }

    @SuppressWarnings("unchecked")
    private TestCaseListener createRealListener(CatsGlobalContext globalContext, ExecutionStatisticsListener stats,
                                                ReportingArguments reportArgs, ProcessingArguments procArgs,
                                                FilterArguments filterArgs, ExecutionStopController stopController) throws IOException {
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(
                reportArgs, globalContext, procArgs, new StopArguments());
        exporter.initPath(tempDir.toString());
        Instance<TestCaseExporter> exporters = Mockito.mock(Instance.class);
        Mockito.when(exporters.stream()).thenReturn(Stream.of(exporter));
        TestReportsGenerator generator = new TestReportsGenerator(exporters, reportArgs);
        TestCaseListener listener = new TestCaseListener(
                globalContext, stats, generator, new IgnoreArguments(), reportArgs, filterArgs,
                new CatsExecutionEventPublisher(), stopController,
                Mockito.mock(ExecutionSummaryProvider.class));
        ReflectionTestUtils.setField(listener, "reportingInitialized", true);
        return listener;
    }

    private static FuzzingData buildFuzzingDataOnly200(String path) {
        Schema<Object> schema200 = new Schema<>();
        schema200.setType("object");
        Schema<Object> resultField = new Schema<>();
        resultField.setType("object");
        schema200.setProperties(Map.of("result", resultField));
        schema200.setRequired(List.of("result"));

        return FuzzingData.builder()
                .openApi(new OpenAPI())
                .path(path)
                .contractPath(path)
                .method(HttpMethod.POST)
                .responseCodes(Set.of("200"))
                .responseContentTypes(Map.of("200", List.of("application/json")))
                .responses(Map.of("200", List.of("{\"result\":{\"providerCode\":200}}")))
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", schema200)))
                .reqSchema(new Schema<>())
                .build();
    }

    private static FuzzingData buildFuzzingDataWithRequiredDataField(String path) {
        OpenAPI openApi = buildOpenApiWithRequiredData(path);
        Schema<?> schema200 = openApi.getPaths().get(path).getPost().getResponses()
                .get("200").getContent().get("application/json").getSchema();
        return FuzzingData.builder()
                .openApi(openApi)
                .path(path)
                .method(HttpMethod.POST)
                .responseCodes(Set.of("200"))
                .responseContentTypes(Map.of("200", List.of("application/json")))
                .responses(Map.of("200", List.of("{\"data\":\"ok\"}")))
                .responseSchemaDefinitions(Map.of("200", Map.of("application/json", schema200)))
                .reqSchema(new Schema<>())
                .build();
    }

    private static OpenAPI buildOpenApiWithRequiredData(String path) {
        Schema<Object> schema200 = new Schema<>();
        schema200.setType("object");
        Schema<Object> dataField = new Schema<>();
        dataField.setType("string");
        schema200.setProperties(Map.of("data", dataField));
        schema200.setRequired(List.of("data"));

        ApiResponse resp200 = new ApiResponse()
                .description("ok")
                .content(new Content().addMediaType("application/json", new MediaType().schema(schema200)));
        Operation postOp = new Operation().responses(new ApiResponses().addApiResponse("200", resp200));
        return new OpenAPI().paths(new Paths().addPathItem(path, new PathItem().post(postOp)));
    }

    @Test
    void shouldKeepPreviouslyMappedTargetsAndNullStatusesInconclusiveOnReplay() {
        CatsResponse savedOn201 = CatsResponse.builder().responseCode(500).wireResponseCode(201).statusMappedFrom("status")
                .body("{\"status\":500}").build();
        CatsResponse emptyLive201 = CatsResponse.builder().responseCode(201).body("").build();
        Assertions.assertThat(List.of(ResponseStatusMappingConfig.EMPTY, ResponseStatusMappingConfig.forField("status")))
                .map(config -> ResponseStatusMapper.resolveForReplay(emptyLive201, savedOn201, config))
                .allSatisfy(resolution -> Assertions.assertThat(resolution.inconclusive()).isTrue());

        CatsResponse savedTarget = CatsResponse.builder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("result.status").body("{\"result\":{\"status\":500}}").build();
        Assertions.assertThat(List.of("{\"result\":{\"status\":null},\"id\":\"failed\"}", "{\"result\":null,\"status\":null}"))
                .map(body -> ResponseStatusMapper.resolveProducerForReplay(jsonResponse(200, body), null, savedTarget, null))
                .extracting(ResponseStatusMapper.ReplayResolution::inconclusive)
                .containsExactly(true, false);
    }

    @ParameterizedTest
    @CsvSource({"result.status", "$.result.status", "result#status"})
    void shouldKeepSavedVendorMappingForEquivalentFieldSpellings(String configuredField) {
        CatsResponse savedVendor200 = CatsResponse.builder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("result.status").body("{\"result\":{\"status\":\"200\"}}").build();

        ResponseStatusMapper.ReplayResolution resolution = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":{\"status\":\"200\"}}"), savedVendor200,
                ResponseStatusMappingConfig.forField(configuredField));

        Assertions.assertThat(resolution.inconclusive()).isFalse();
        Assertions.assertThat(resolution.response().getResponseCode()).isEqualTo(500);
    }

    @ParameterizedTest
    @CsvSource({"result[0].status", "result.0.status", "$.result[0].status", "result#0#status"})
    void shouldKeepSavedVendorMappingForEquivalentArrayFieldSpellings(String configuredField) {
        CatsResponse savedVendor200 = CatsResponse.builder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("result[0].status").body("{\"result\":[{\"status\":\"200\"}]}").build();

        ResponseStatusMapper.ReplayResolution resolution = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":[{\"status\":\"200\"}]}"), savedVendor200,
                ResponseStatusMappingConfig.forField(configuredField));

        Assertions.assertThat(resolution.inconclusive()).isFalse();
        Assertions.assertThat(resolution.response().getResponseCode()).isEqualTo(500);
    }

    @ParameterizedTest
    @CsvSource({"[0].status", "0.status", "$[00].status", "[+0]#status"})
    void shouldKeepSavedVendorMappingForEquivalentRootArraySelectors(String configuredField) {
        CatsResponse live = jsonResponse(200, "[{\"status\":\"200\"}]");
        CatsResponse saved = live.toBuilder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("$[0].status").build();

        ResponseStatusMapper.ReplayResolution resolution = ResponseStatusMapper.resolveForReplay(
                live, saved, ResponseStatusMappingConfig.forField(configuredField));

        Assertions.assertThat(resolution.inconclusive()).isFalse();
        Assertions.assertThat(resolution.response().getResponseCode()).isEqualTo(500);
    }

    @Test
    void shouldNotReuseLiteralFieldMappingForNestedFieldWithSameValue() {
        CatsResponse live = jsonResponse(200, """
                {"result[0].status":"200","result":[{"status":"200"}]}
                """);
        CatsResponse saved = live.toBuilder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("result[0].status").build();

        ResponseStatusMapper.ReplayResolution resolution = ResponseStatusMapper.resolveForReplay(
                live, saved, ResponseStatusMappingConfig.forField("result.0.status"));

        Assertions.assertThat(resolution.inconclusive()).isFalse();
        Assertions.assertThat(resolution.response().getResponseCode()).isEqualTo(200);
    }

    @Test
    void shouldReportInconclusiveWhenTheSameSelectorFindsADifferentLocation() {
        CatsResponse saved = CatsResponse.builder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("result.0.status").body("{\"result\":[{\"status\":\"200\"}]}").build();
        CatsResponse live = jsonResponse(200, "{\"result\":{\"0\":{\"status\":\"200\"}}}");
        ResponseStatusMappingConfig configured = new ResponseStatusMappingConfig("result.0.status",
                Set.of(200), Map.of("200", 200));

        Assertions.assertThat(ResponseStatusMapper.resolveForReplay(live, saved, null).inconclusiveReason())
                .contains("changed location");
        Assertions.assertThat(ResponseStatusMapper.resolveForReplay(live, saved, configured).response().getResponseCode())
                .isEqualTo(200);
    }

    @Test
    void shouldReuseMappingForLiteralNotAJsonKeyInSavedResponse() {
        CatsResponse live = jsonResponse(200, "{\"notAJson\":\"200\"}");
        CatsResponse saved = live.toBuilder().body(null).responseCode(500).wireResponseCode(200)
                .statusMappedFrom("notAJson").build();

        ResponseStatusMapper.ReplayResolution resolution = ResponseStatusMapper.resolveForReplay(live, saved, null);

        Assertions.assertThat(resolution.inconclusive()).isFalse();
        Assertions.assertThat(resolution.response().getResponseCode()).isEqualTo(500);
    }

    @Test
    void shouldNotInferAnInvalidHttpStatusFromSavedEvidence() {
        CatsResponse live = jsonResponse(200, "{\"status\":\"E42\"}");
        CatsResponse saved = live.toBuilder().responseCode(999).wireResponseCode(200).statusMappedFrom("status").build();

        Assertions.assertThat(ResponseStatusMapper.resolveForReplay(live, saved, null).inconclusive()).isTrue();
    }

    @Test
    void shouldLookUpBracketIndicesOnlyInArraysAndPreferLiteralKeys() {
        CatsResponse savedOnArray = CatsResponse.builder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("result[0].status").body("{\"result\":[{\"status\":500}]}").build();
        ResponseStatusMapper.ReplayResolution objectKeyedZero = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"result\":{\"0\":{\"status\":200}}}"), savedOnArray, null);
        Assertions.assertThat(objectKeyedZero.inconclusive()).isTrue();

        CatsResponse literalKey = ResponseStatusMapper.resolve(
                jsonResponse(200, "{\"result[0].status\":500,\"result\":[{\"status\":200}]}"),
                new ResponseStatusMappingConfig("result[0].status", Set.of(200), Map.of()));
        Assertions.assertThat(literalKey.getResponseCode()).isEqualTo(500);
    }

    @Test
    void shouldRequireTheOriginalTableForChangedNumericCodesEvenAfterAnIdentityMapping() {
        ResponseStatusMappingConfig table = new ResponseStatusMappingConfig("code", Set.of(200), Map.of("500", 500, "200", 503));
        CatsResponse original = jsonResponse(200, "{\"code\":500}");
        CatsResponse mapped = ResponseStatusMapper.resolve(original, table);
        CatsResponse saved = JsonUtils.GSON.fromJson(JsonUtils.GSON.toJson(mapped), CatsResponse.class);
        CatsResponse changed = jsonResponse(200, "{\"code\":200}");

        ResponseStatusMapper.ReplayResolution repeated = ResponseStatusMapper.resolveForReplay(original, saved, null);

        Assertions.assertThat(repeated.inconclusive()).isFalse();
        Assertions.assertThat(repeated.response().getResponseCode()).isEqualTo(500);
        Assertions.assertThat(ResponseStatusMapper.resolveForReplay(changed, saved, null).inconclusive()).isTrue();
        Assertions.assertThat(ResponseStatusMapper.resolveProducerForReplay(changed, null, repeated.response(), null).inconclusive()).isTrue();
        Assertions.assertThat(ResponseStatusMapper.resolveForReplay(changed, saved, table).response().getResponseCode()).isEqualTo(503);
        ResponseStatusMappingConfig direct = new ResponseStatusMappingConfig("code", Set.of(200), Map.of(), true);
        Assertions.assertThat(ResponseStatusMapper.resolveForReplay(changed, saved, direct).inconclusive()).isFalse();
    }

    @Test
    void shouldKeepStatusFieldProvenanceWhenReplayedStatusEqualsWireStatus() {
        CatsResponse savedMapped500 = CatsResponse.builder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("status").body("{\"status\":500}").build();

        CatsResponse fixed = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"status\":200}"), savedMapped500, null).response();
        CatsResponse exported = JsonUtils.GSON.fromJson(JsonUtils.GSON.toJson(fixed), CatsResponse.class);
        ResponseStatusMapper.ReplayResolution regression = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"status\":500}"), exported, null);

        Assertions.assertThat(fixed.getResponseCode()).isEqualTo(200);
        Assertions.assertThat(fixed.isStatusRemapped()).isFalse();
        Assertions.assertThat(exported.getStatusMappedFrom()).isEqualTo("status");
        Assertions.assertThat(regression.response().getResponseCode()).isEqualTo(500);
        Assertions.assertThat(ResponseStatusMapper.needsLiveBody(exported, null, 200)).isTrue();
        Assertions.assertThat(ResponseStatusMapper.needsLiveBody(CatsResponse.builder().responseCode(200).build(), null, 200)).isFalse();
    }

    @Test
    void shouldKeepNormalRunMappingEvidenceWhenEmbeddedStatusEqualsWireStatus() {
        ResponseStatusMappingConfig config = new ResponseStatusMappingConfig("status", Set.of(200, 500), Map.of());
        CatsResponse original = ResponseStatusMapper.resolve(jsonResponse(500, "{\"status\":500}"), config);
        CatsResponse saved = JsonUtils.GSON.fromJson(JsonUtils.GSON.toJson(original), CatsResponse.class);

        ResponseStatusMapper.ReplayResolution replay = ResponseStatusMapper.resolveForReplay(
                jsonResponse(200, "{\"status\":500}"), saved, null);

        Assertions.assertThat(original.isStatusRemapped()).isFalse();
        Assertions.assertThat(saved.getStatusMappedFrom()).isEqualTo("status");
        Assertions.assertThat(replay.inconclusive()).isFalse();
        Assertions.assertThat(replay.response().getResponseCode()).isEqualTo(500);
    }

    @ParameterizedTest
    @CsvSource({"200,false", "VENDOR_OK,true"})
    void shouldUseCurrentValueTableWhenSavedMappingWasRemoved(String fieldValue, boolean inconclusive) {
        String body = "{\"status\":\"%s\"}".formatted(fieldValue);
        CatsResponse live = jsonResponse(200, body);
        ResponseStatusMappingConfig oldMapping = new ResponseStatusMappingConfig("status", Set.of(200), Map.of(fieldValue, 500));
        ResponseStatusMappingConfig newMapping = new ResponseStatusMappingConfig("status", Set.of(200), Map.of("OTHER", 400));
        CatsResponse saved = ResponseStatusMapper.resolve(live, oldMapping);

        ResponseStatusMapper.ReplayResolution result = ResponseStatusMapper.resolveForReplay(live, saved, newMapping);

        Assertions.assertThat(result.inconclusive()).isEqualTo(inconclusive);
        Assertions.assertThat(result.response().getResponseCode())
                .isEqualTo(ResponseStatusMapper.resolve(live, newMapping).getResponseCode());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            ''|500
            values: {}|200
            'values: {OTHER: 400}'|200
            'values: {"200": 422}'|422
            """)
    void shouldDistinguishAbsentAndSuppliedValueTables(String valueTable, int expected, @TempDir Path tempDir) throws IOException {
        Path config = tempDir.resolve("cats.yml");
        Files.writeString(config, "responseStatusMapping:\n  field: status\n  " + valueTable + "\n");
        var mapping = CatsProjectConfigLoader.load(config, true).responseStatusMapping().withFieldOverride("$.status");
        CatsResponse live = jsonResponse(200, "{\"status\":200}");
        CatsResponse saved = ResponseStatusMapper.resolve(live, new ResponseStatusMappingConfig("status", Set.of(200), Map.of("200", 500)));

        ResponseStatusMapper.ReplayResolution result = ResponseStatusMapper.resolveForReplay(live, saved, mapping);

        Assertions.assertThat(result.inconclusive()).isFalse();
        Assertions.assertThat(result.response().getResponseCode()).isEqualTo(expected);
    }

    @Test
    void shouldHonorExplicitWhenHttpStatusForPreviouslyMappedTargets() {
        ResponseStatusMappingConfig only200 = new ResponseStatusMappingConfig("status", Set.of(200), Map.of());
        CatsResponse savedOnWire500 = CatsResponse.builder().responseCode(503).wireResponseCode(500)
                .statusMappedFrom("status").body("{\"status\":503}").build();

        ResponseStatusMapper.ReplayResolution live500 = ResponseStatusMapper.resolveForReplay(
                jsonResponse(500, "{\"status\":200}"), savedOnWire500, only200);
        Assertions.assertThat(live500.inconclusive()).isFalse();
        Assertions.assertThat(live500.response().getResponseCode()).isEqualTo(500);

        CatsResponse savedOnWire200 = CatsResponse.builder().responseCode(500).wireResponseCode(200)
                .statusMappedFrom("status").body("{\"status\":500}").build();
        Assertions.assertThat(List.of("{\"status\":500}", "{\"status\":200}"))
                .map(body -> ResponseStatusMapper.resolveForReplay(jsonResponse(201, body), savedOnWire200, only200))
                .allSatisfy(resolution -> Assertions.assertThat(resolution.inconclusiveReason()).contains("outside whenHttpStatus"));
        Assertions.assertThat(ResponseStatusMapper.resolveProducerForReplay(
                jsonResponse(201, "{\"id\":\"fresh\"}"), savedOnWire200, null, only200).inconclusive()).isFalse();
    }

    private static CatsResponse jsonResponse(int statusCode, String body) {
        return CatsResponse.builder()
                .responseCode(statusCode)
                .responseContentType("application/json")
                .body(body)
                .jsonBody(JsonUtils.parseAsJsonElement(body))
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .build();
    }
}
