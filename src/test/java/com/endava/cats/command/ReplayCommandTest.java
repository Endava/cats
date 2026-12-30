package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.CatsProjectConfigLoader;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.exception.CatsException;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument;
import com.endava.cats.fuzzer.special.FunctionalFlowParser;
import com.endava.cats.generator.simple.EncodedAuthenticationGenerator;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.util.MultipartEncoder;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ExpectedResponse;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.logging.PrettyLogger;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@QuarkusTest
class ReplayCommandTest {

    @InjectMock
    private ServiceCaller serviceCaller;
    private ReplayCommand replayCommand;

    @InjectSpy
    private TestCaseListener testCaseListener;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setup() throws IOException {
        replayCommand = new ReplayCommand(serviceCaller, testCaseListener);
        ReflectionTestUtils.setField(replayCommand, "apiArguments", Mockito.mock(ApiArguments.class));
        ReflectionTestUtils.setField(replayCommand, "authArguments", Mockito.mock(AuthArguments.class));
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        if (tempDir == null) {
            tempDir = Files.createTempDirectory("replay-test-temp");
        }
    }

    @Test
    void shouldResolveReplayValuesFromEnvironmentFileContext() {
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of("CATS_TEST_REPLAY_AUTH_HEADER", "Bearer from-file"));

        String resolved = ReflectionTestUtils.invokeMethod(replayCommand, "resolveReplayValue", "$$CATS_TEST_REPLAY_AUTH_HEADER", "header Authorization");

        Assertions.assertThat(resolved).isEqualTo("Bearer from-file");
    }

    @ParameterizedTest
    @MethodSource("syntheticAuthorizationValues")
    void shouldReplayPublicSyntheticCredentialsLiterallyWithoutAnEnvironmentVariable(String value) throws Exception {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setResult("success");
        testCase.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/items")
                .headers(List.of(new KeyValuePair<>("Authorization", value))).build());
        Path file = tempDir.resolve("synthetic-auth.json");
        Files.writeString(file, JsonUtils.GSON.toJson(testCase));
        replayCommand.tests = new String[]{file.toString()};
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(CatsResponse.empty());

        replayCommand.run();

        ArgumentCaptor<CatsRequest> request = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller).callService(request.capture(), Mockito.anySet());
        Assertions.assertThat(request.getValue().getHeaders()).containsExactly(new KeyValuePair<>("Authorization", value));
    }

    private static Stream<String> syntheticAuthorizationValues() {
        return Stream.concat(EncodedAuthenticationGenerator.basicValues().stream(), EncodedAuthenticationGenerator.jwtValues().stream());
    }

    @Test
    void shouldResolveReplayUrlValuesFromEnvironmentFileContext() {
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of("CATS_TEST_REPLAY_ACCESS_TOKEN", "from-file"));

        String resolved = ReflectionTestUtils.invokeMethod(replayCommand, "resolveReplayUrl",
                "https://service.test/items?access_token=$$CATS_TEST_REPLAY_ACCESS_TOKEN");

        Assertions.assertThat(resolved).isEqualTo("https://service.test/items?access_token=from-file");
    }

    @Test
    void shouldResolveMaskedBodyPlaceholdersAndApplyRefDataOverridesDuringReplay() throws Exception {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setResult("error");
        testCase.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost/login")
                .payload("{\"username\":\"admin\",\"password\":\"$$USER_PWD\",\"pin\":\"$$PIN_CODE\"}")
                .build());
        Path file = tempDir.resolve("masked-body.json");
        Files.writeString(file, JsonUtils.GSON.toJson(testCase));

        replayCommand.tests = new String[]{file.toString()};
        replayCommand.refDataMap = new HashMap<>(Map.of("pin", "9999"));
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of("USER_PWD", "resolved-secret"));
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(CatsResponse.empty());

        replayCommand.run();

        ArgumentCaptor<CatsRequest> request = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller).callService(request.capture(), Mockito.anySet());
        Assertions.assertThat(request.getValue().getPayload())
                .contains("\"password\":\"resolved-secret\"")
                .contains("\"pin\":\"9999\"")
                .doesNotContain("$$USER_PWD", "$$PIN_CODE");
    }

    @Test
    void shouldJsonEscapeSecretsAndAvoidPrefixCollisionAndSupportFormBodiesDuringReplay() throws Exception {
        CatsTestCase jsonCase = new CatsTestCase();
        jsonCase.setResult("error");
        jsonCase.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost/login")
                .payload("{\"auth\":{\"password\":\"$$password\",\"passwordConfirm\":\"$$passwordConfirm\"},\"price\":\"$$100\"}")
                .encodedBody("stale-base64")
                .build());
        Path jsonFile = tempDir.resolve("nested-masked-body.json");
        Files.writeString(jsonFile, JsonUtils.GSON.toJson(jsonCase));

        replayCommand.tests = new String[]{jsonFile.toString()};
        replayCommand.refDataMap = new HashMap<>(Map.of("password", "p@ss\"1\\2"));
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext())
                .thenReturn(Map.of("passwordConfirm", "conf\"line\n2"));
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(CatsResponse.empty());

        replayCommand.run();

        ArgumentCaptor<CatsRequest> jsonRequest = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller).callService(jsonRequest.capture(), Mockito.anySet());
        String sentJson = jsonRequest.getValue().getPayload();
        Assertions.assertThat(JsonUtils.isValidJson(sentJson)).isTrue();
        Assertions.assertThat(JsonUtils.getVariableFromJson(sentJson, "auth#password")).isEqualTo("p@ss\"1\\2");
        Assertions.assertThat(JsonUtils.getVariableFromJson(sentJson, "auth#passwordConfirm")).isEqualTo("conf\"line\n2");
        Assertions.assertThat(JsonUtils.getVariableFromJson(sentJson, "price")).isEqualTo("$$100");
        Assertions.assertThat(jsonRequest.getValue().getEncodedBody()).isNull();

        CatsTestCase formCase = new CatsTestCase();
        formCase.setResult("error");
        formCase.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost/oauth/token")
                .payload("grant_type=client_credentials&client_secret=$$client_secret&scope=$$SCOPE_VAL")
                .build());
        Path formFile = tempDir.resolve("form-masked-body.json");
        Files.writeString(formFile, JsonUtils.GSON.toJson(formCase));

        Mockito.reset(serviceCaller);
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(CatsResponse.empty());
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of("SCOPE_VAL", "read write"));
        replayCommand.tests = new String[]{formFile.toString()};
        replayCommand.refDataMap = new HashMap<>(Map.of("client_secret", "a&b=c"));

        replayCommand.run();

        ArgumentCaptor<CatsRequest> formRequest = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller).callService(formRequest.capture(), Mockito.anySet());
        Assertions.assertThat(formRequest.getValue().getPayload())
                .isEqualTo("grant_type=client_credentials&client_secret=a%26b%3Dc&scope=read+write");
    }

    @Test
    void shouldNotFailCurlModeWhenMaskedVariablesAreUnset() throws Exception {
        CatsTestCase maskedCase = new CatsTestCase();
        maskedCase.setResult("error");
        maskedCase.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost/login?api_key=$$API_KEY")
                .headers(List.of(new KeyValuePair<>("Authorization", "$$Authorization")))
                .payload("{\"password\":\"$$USER_PWD\"}")
                .build());
        Path file = tempDir.resolve("curl-masked.json");
        Files.writeString(file, JsonUtils.GSON.toJson(maskedCase));

        replayCommand.tests = new String[]{file.toString()};
        ReflectionTestUtils.setField(replayCommand, "curl", true);
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());

        replayCommand.run();

        Assertions.assertThat(replayCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldFailReplayWhenEnvironmentVariableIsMissing() throws IOException {
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());

        Assertions.assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(replayCommand, "resolveReplayValue",
                        "$$CATS_MISSING_REPLAY_TOKEN", "header Authorization"))
                .isInstanceOf(CatsException.class)
                .hasMessageContaining("CATS_MISSING_REPLAY_TOKEN", "--envFile", "-H");
        replayCommand.tests = new String[]{"src/test/resources/Test12.json"};
        replayCommand.headersMap = new HashMap<>(Map.of("Authorization", "$$CATS_MISSING_REPLAY_TOKEN"));
        replayCommand.run();
        Assertions.assertThat(replayCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        Mockito.verify(serviceCaller, Mockito.never()).callService(Mockito.any(), Mockito.anySet());
    }

    @Test
    void shouldNotExecuteIfTestCasesNotSupplied() {
        replayCommand.tests = new String[]{};

        replayCommand.run();
        Assertions.assertThat(replayCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.USAGE);
        Mockito.verifyNoInteractions(serviceCaller);
    }

    @ParameterizedTest
    @CsvSource({"0", "1", "2"})
    void shouldExecuteIfTestCasesSupplied(int verbosity) throws Exception {
        replayCommand.tests = new String[]{"src/test/resources/Test12.json"};
        boolean[] flags = new boolean[verbosity];
        Arrays.fill(flags, true);
        ReflectionTestUtils.setField(replayCommand, "verbose", flags);
        CatsResponse response = Mockito.mock(CatsResponse.class);
        Mockito.when(response.getBody()).thenReturn("");
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(response);
        replayCommand.run();
        Mockito.verify(serviceCaller, Mockito.times(1)).callService(Mockito.any(), Mockito.eq(Collections.emptySet()));
        Mockito.verifyNoInteractions(testCaseListener);
    }

    @Test
    void shouldParseRepeatableVerboseFlagsAndRejectLegacyDebugFlag() throws Exception {
        CommandLine commandLine = new CommandLine(replayCommand);
        Assertions.assertThat(commandLine.getCommandSpec().findOption("--debug")).isNull();
        Assertions.assertThat(commandLine.getCommandSpec().findOption("-D")).isNull();
        CatsResponse response = Mockito.mock(CatsResponse.class);
        Mockito.when(response.getBody()).thenReturn("{}");
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(response);

        int exitCode = commandLine.execute("src/test/resources/Test12.json", "-vv");

        Assertions.assertThat(exitCode).isZero();
        Assertions.assertThat((boolean[]) ReflectionTestUtils.getField(replayCommand, "verbose")).hasSize(2);
    }

    @Test
    void shouldApplyReplayHeaderOverridesToTheRequest() throws Exception {
        replayCommand.tests = new String[]{"src/test/resources/Test12.json"};
        replayCommand.headersMap = new HashMap<>(Map.of("X-Vault-Token", "OVERRIDDEN", "X-New", "added"));
        CatsResponse response = Mockito.mock(CatsResponse.class);
        Mockito.when(response.getBody()).thenReturn("");
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(response);

        replayCommand.run();

        ArgumentCaptor<CatsRequest> request = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller).callService(request.capture(), Mockito.eq(Collections.emptySet()));
        Assertions.assertThat(request.getValue().getHeaders())
                .filteredOn(header -> "X-Vault-Token".equals(header.getKey()))
                .singleElement().extracting(KeyValuePair::getValue).isEqualTo("OVERRIDDEN");
        Assertions.assertThat(request.getValue().getHeaders())
                .anySatisfy(header -> {
                    Assertions.assertThat(header.getKey()).isEqualTo("X-New");
                    Assertions.assertThat(header.getValue()).isEqualTo("added");
                });
    }

    @Test
    void shouldResolveEmbeddedVariablesInReplayHeaderOverrides() {
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of("token", "token-123"));
        replayCommand.headersMap = new HashMap<>(Map.of("Authorization", "Bearer ${token}"));
        CatsTestCase testCase = new CatsTestCase();

        ReflectionTestUtils.invokeMethod(replayCommand, "loadHeadersIfSupplied", testCase);

        Assertions.assertThat(testCase.getRequest().getHeaders())
                .singleElement()
                .extracting(KeyValuePair::getValue)
                .isEqualTo("Bearer token-123");
    }

    @Test
    void shouldWriteTestsInOutputFolder() throws Exception {
        replayCommand.tests = new String[]{"src/test/resources/Test12.json"};
        ReflectionTestUtils.setField(replayCommand, "outputReportFolder", "replay-report");
        CatsResponse response = Mockito.mock(CatsResponse.class);
        Mockito.when(response.getBody()).thenReturn("");
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(response);
        replayCommand.run();
        Mockito.verify(serviceCaller, Mockito.times(1)).callService(Mockito.any(), Mockito.eq(Collections.emptySet()));
        Mockito.verify(testCaseListener).writeHelperFiles();
        Mockito.verify(testCaseListener).writeIndividualTestCase(Mockito.any());
    }

    @Test
    void shouldReturnSoftwareExitCodeWhenOutputReportInitializationFails() throws Exception {
        replayCommand.tests = new String[]{"src/test/resources/Test12.json"};
        ReflectionTestUtils.setField(replayCommand, "outputReportFolder", "replay-report");
        Mockito.doThrow(new IOException("output is read-only"))
                .when(testCaseListener).initReportingPath("replay-report");

        replayCommand.run();

        Assertions.assertThat(replayCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldThrowExceptionWhenTestCasesInvalid() {
        replayCommand.tests = new String[]{"Test1212121212121"};
        replayCommand.run();

        Assertions.assertThat(replayCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldReturnCustomIOResponseWhenIOException() throws Exception {
        replayCommand.tests = new String[]{"src/test/resources/Test12.json"};
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenThrow(new IOException("connection refused"));
        ReplayCommand spyReplay = Mockito.spy(replayCommand);
        spyReplay.run();
        Mockito.verify(spyReplay, Mockito.times(1)).showResponseCodesDifferences(Mockito.any(), Mockito.argThat(catsResponse -> catsResponse.getResponseCode() == 953));
    }

    @Test
    void shouldSelectTestsAndCollectInitialStatsInOneSummaryParse() throws Exception {
        Path reportFolder = tempDir.resolve("cats-report-stats");
        Files.createDirectories(reportFolder);
        Files.writeString(reportFolder.resolve("cats-summary-report.json"), """
                {"testCases": [
                  {"id": "Test 1", "result": "error"},
                  {"id": "Test 2", "result": "warn"},
                  {"id": "Test 3", "result": "success"}
                ]}
                """);
        ReflectionTestUtils.setField(replayCommand, "reportFolder", reportFolder.toString());
        ReflectionTestUtils.setField(replayCommand, "errors", true);
        ReplayCommand.ReplayStats stats = new ReplayCommand.ReplayStats();

        List<String> selected = ReflectionTestUtils.invokeMethod(replayCommand, "loadTestIdsAndInitialStats", stats);

        Assertions.assertThat(selected).containsExactly(reportFolder.resolve("Test1.json").toString());
        Assertions.assertThat(stats.initialErrors).isEqualTo(1);
        Assertions.assertThat(stats.initialWarnings).isEqualTo(1);
    }

    @Test
    void shouldRetryErrorsFromSummaryReport() throws Exception {
        Path reportFolder = tempDir.resolve("cats-report-retry");
        Files.createDirectories(reportFolder);
        String summaryJson = "{\"testCases\": [{\"id\": \"Test 12\", \"result\": \"error\"}]}";
        Files.writeString(reportFolder.resolve("cats-summary-report.json"), summaryJson);
        String testContent = Files.readString(Path.of("src/test/resources/Test12.json"));
        Files.writeString(reportFolder.resolve("Test12.json"), testContent);

        ReflectionTestUtils.setField(replayCommand, "reportFolder", reportFolder.toString());
        ReflectionTestUtils.setField(replayCommand, "errors", true);

        CatsResponse response = Mockito.mock(CatsResponse.class);
        Mockito.when(response.getBody()).thenReturn("");
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(response);

        replayCommand.run();
        Mockito.verify(serviceCaller, Mockito.times(1)).callService(Mockito.any(), Mockito.eq(Collections.emptySet()));
    }

    @Test
    void shouldRetryWarningsFromSummaryReport() throws Exception {
        Path reportFolder = tempDir.resolve("cats-report-warnings");
        Files.createDirectories(reportFolder);
        String summaryJson = "{\"testCases\": [{\"id\": \"Test 12\", \"result\": \"warn\"}]}";
        Files.writeString(reportFolder.resolve("cats-summary-report.json"), summaryJson);
        String testContent = Files.readString(Path.of("src/test/resources/Test12.json"));
        Files.writeString(reportFolder.resolve("Test12.json"), testContent);

        ReflectionTestUtils.setField(replayCommand, "reportFolder", reportFolder.toString());
        ReflectionTestUtils.setField(replayCommand, "warnings", true);

        CatsResponse response = Mockito.mock(CatsResponse.class);
        Mockito.when(response.getBody()).thenReturn("");
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(response);

        replayCommand.run();
        Mockito.verify(serviceCaller, Mockito.times(1)).callService(Mockito.any(), Mockito.eq(Collections.emptySet()));
    }

    @Test
    void shouldNotRetrySuccessTests() throws Exception {
        Path reportFolder = tempDir.resolve("cats-report-success");
        Files.createDirectories(reportFolder);
        String summaryJson = "{\"testCases\": [{\"id\": \"Test 1\", \"result\": \"success\"}]}";
        Files.writeString(reportFolder.resolve("cats-summary-report.json"), summaryJson);

        ReflectionTestUtils.setField(replayCommand, "reportFolder", reportFolder.toString());
        ReflectionTestUtils.setField(replayCommand, "errors", true);

        replayCommand.run();
        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldHandleMissingSummaryReport() {
        ReflectionTestUtils.setField(replayCommand, "reportFolder", "/non/existent/path");
        ReflectionTestUtils.setField(replayCommand, "errors", true);

        replayCommand.run();
        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldCombineRetryAndExplicitTests() throws Exception {
        Path reportFolder = tempDir.resolve("cats-report-combined");
        Files.createDirectories(reportFolder);
        String summaryJson = "{\"testCases\": [{\"id\": \"Test 12\", \"result\": \"error\"}]}";
        Files.writeString(reportFolder.resolve("cats-summary-report.json"), summaryJson);
        String testContent = Files.readString(Path.of("src/test/resources/Test12.json"));
        Files.writeString(reportFolder.resolve("Test12.json"), testContent);

        ReflectionTestUtils.setField(replayCommand, "reportFolder", reportFolder.toString());
        ReflectionTestUtils.setField(replayCommand, "errors", true);
        replayCommand.tests = new String[]{"src/test/resources/Test12.json"};

        CatsResponse response = Mockito.mock(CatsResponse.class);
        Mockito.when(response.getBody()).thenReturn("");
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(response);

        replayCommand.run();
        Mockito.verify(serviceCaller, Mockito.times(2)).callService(Mockito.any(), Mockito.eq(Collections.emptySet()));
    }

    @Test
    void shouldPrintCurlCommandWithoutCallingServiceWhenCurlEnabled() {
        replayCommand.tests = new String[]{"src/test/resources/Test12.json"};
        replayCommand.headersMap = new HashMap<>(Map.of("X-Note", "it's a test"));
        ReflectionTestUtils.setField(replayCommand, "curl", true);

        replayCommand.run();

        Mockito.verifyNoInteractions(serviceCaller);
        CatsRequest postReq = CatsRequest.builder()
                .httpMethod("POST")
                .url("https://api.example.com/items")
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json"),
                        new KeyValuePair<>("X-Note", "it's a test")))
                .payload("{\"name\":\"item\"}")
                .build();
        String curlCmd = replayCommand.buildCurlCommand(postReq);
        Assertions.assertThat(curlCmd)
                .isEqualTo("curl -i -X POST -H 'Content-Type: application/json' -H 'X-Note: it'\\''s a test' -d '{\"name\":\"item\"}' 'https://api.example.com/items'");

        CatsRequest getReq = CatsRequest.builder()
                .httpMethod("GET")
                .url("https://api.example.com/items")
                .payload("{}")
                .build();
        Assertions.assertThat(replayCommand.buildCurlCommand(getReq))
                .isEqualTo("curl -i -X GET 'https://api.example.com/items'");
    }

    @Test
    void shouldOnlyReplaceTheCorrelatedIdInLiveAndExportedRequests() throws Exception {
        String target = writeNumericReplay("1");
        replayCommand.stateful = true;
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":9}").build();

        List<String> urls = replayStatefulTarget(target, created);
        ArgumentCaptor<CatsRequest> calls = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller, Mockito.times(2)).callService(calls.capture(), Mockito.anySet());
        CatsRequest updated = calls.getValue();
        String flow = replayCommand.buildFunctionalFlowYaml(List.of(target));

        Assertions.assertThat(urls.getLast()).isEqualTo("http://127.0.0.1:8101/v1/orders/9?page=1");
        Assertions.assertThat(updated.getRawRequestTarget()).isEqualTo("/v1/orders/9?page=1");
        Assertions.assertThat(JsonParser.parseString(updated.getPayload()))
                .isEqualTo(JsonParser.parseString("{\"orderId\":9,\"qty\":1,\"note\":\"book 11\"}"));
        Assertions.assertThat(flow).contains("/v1/orders/${orderId}?page=1", "\\\"qty\\\":1", "book 11");
    }

    @ParameterizedTest
    @CsvSource({"id,orderId", "customerId,reference"})
    void shouldCreateOneResourceForCorrelatedPathAndBody(String selector, String variable) throws Exception {
        Path target = writeSharedProducerReplay(selector);
        replayCommand.stateful = true;
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":9,\"customerId\":10}").build();

        Assertions.assertThat(replayStatefulTarget(target.toString(), created)).hasSize(2);
        ArgumentCaptor<CatsRequest> calls = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller, Mockito.times(2)).callService(calls.capture(), Mockito.anySet());
        Assertions.assertThat(calls.getValue().getUrl()).endsWith("/orders/9?page=1");
        Assertions.assertThat(calls.getValue().getPayload()).isEqualTo("id".equals(selector) ? "{\"reference\":9}" : "{\"reference\":10}");
        String flow = replayCommand.buildFunctionalFlowYaml(List.of(target.toString()));
        Assertions.assertThat(flow).containsOnlyOnce("Prerequisite producer from Test 1")
                .contains("/orders/${orderId}", "\\\"reference\\\":${" + variable + "}", variable + ": \"" + selector + "\"");
    }

    private Path writeSharedProducerReplay(String selector) throws IOException {
        Path target = Path.of(writeNumericReplay("1"));
        var doc = JsonParser.parseString(Files.readString(target)).getAsJsonObject();
        var correlations = doc.getAsJsonObject("requestProvenance").getAsJsonArray("runtimeCorrelations");
        var mirror = correlations.get(0).getAsJsonObject().deepCopy();
        mirror.getAsJsonObject("target").addProperty("location", "BODY");
        mirror.getAsJsonObject("target").addProperty("name", "reference");
        mirror.addProperty("sourceLocation", "response.body.$." + selector);
        correlations.add(mirror);
        doc.getAsJsonObject("request").addProperty("payload", "{\"reference\":1}");
        Files.writeString(target, doc.toString());
        Path producer = tempDir.resolve("Test1.json");
        Files.writeString(producer, Files.readString(producer).replace("{\"id\":1}", "{\"id\":1,\"customerId\":1}"));
        return target;
    }

    private String writeNumericReplay(String id) throws IOException {
        writeOrderProducer(1, id);
        return Files.writeString(tempDir.resolve("Test3.json"), """
                {"testId":"Test 3","result":"error","contractPath":"/orders/{orderId}","path":"/orders/1",
                 "request":{"httpMethod":"PUT","url":"http://127.0.0.1:8101/v1/orders/1?page=1",
                  "rawRequestTarget":"/v1/orders/1?page=1","headers":[],
                  "payload":"{\\"orderId\\":1,\\"qty\\":1,\\"note\\":\\"book 11\\"}"},
                 "response":{"responseCode":500,"body":"{}"},
                 "requestProvenance":{"runtimeCorrelations":[{"sourceMethod":"POST","sourcePath":"/orders",
                  "sourceLocation":"response.body.$.id","target":{"location":"PATH","name":"orderId"},"value":"1"}]}}
                """).toString();
    }

    private void writeOrderProducer(int number, String id) throws IOException {
        Files.writeString(tempDir.resolve("Test%d.json".formatted(number)), """
                {"testId":"Test %d","result":"success","contractPath":"/orders","path":"/orders",
                 "request":{"httpMethod":"POST","url":"http://127.0.0.1:8101/v1/orders","headers":[],"payload":"{}"},
                 "response":{"responseCode":201,"jsonBody":{"id":%s}}}
                """.formatted(number, id));
    }

    @Test
    void shouldReadNumericCorrelationsAndTakeOnlyTheIdFromALocationUrl() throws Exception {
        Path target = Path.of(writeNumericReplay("1"));
        Files.writeString(target, Files.readString(target).replace("response.body.$.id", "response.header.Location")
                .replace("\"value\":\"1\"", "\"value\":1"));
        replayCommand.stateful = true;
        CatsResponse created = CatsResponse.builder().responseCode(201).body("")
                .headers(List.of(new KeyValuePair<>("Location", "/orders/9?source=create"))).build();

        Assertions.assertThat(replayStatefulTarget(target.toString(), created))
                .containsExactly("http://127.0.0.1:8101/v1/orders", "http://127.0.0.1:8101/v1/orders/9?page=1");
    }

    @Test
    void shouldLeaveOtherParametersAndBodyTextIntactWhenRefreshingANestedId() {
        CatsRequest request = CatsRequest.builder().url("https://orders1.example/v1/orders/1?ref=1&count=1")
                .payload("{\"item\":{\"id\":\"1\"}, \"id\":1}").build();

        new ReplaySubstitution(RequestTarget.query("ref"), "1", "/orders/{id}").apply(request, "a & b");
        new ReplaySubstitution(RequestTarget.body("item#id"), "1", "/orders/{id}").apply(request, "a\"b");

        Assertions.assertThat(request.getUrl()).isEqualTo("https://orders1.example/v1/orders/1?ref=a%20%26%20b&count=1");
        Assertions.assertThat(request.getPayload()).isEqualTo("{\"item\":{\"id\":\"a\\\"b\"}, \"id\":1}");
    }

    @Test
    void shouldSelectTheProducerWithTheRecordedIdFromPersistedJson() throws IOException {
        String target = writeNumericReplay("11");
        writeOrderProducer(2, "1");

        String flow = replayCommand.buildFunctionalFlowYaml(List.of(target));

        Assertions.assertThat(flow).contains("Prerequisite producer from Test 2").doesNotContain("producer from Test 1");
    }

    @ParameterizedTest
    @CsvSource({
            "GET,/orders/{orderId},request.path.orderId,1,true", "POST,/batches,request.body.$.orderIds[],1,true",
            "POST,/batches,request.body.$.references[],1,false", "POST,/batches,request.body.$.references[],1234567,true"})
    void shouldFindTheRequestWhichCreatedAValueRecordedFromAnotherRequest(String method, String path, String location, String id, boolean found) throws IOException {
        Path target = Path.of(writeNumericReplay(id));
        Files.writeString(target, Files.readString(target).replace("\"sourceMethod\":\"POST\",\"sourcePath\":\"/orders\"", "\"sourceMethod\":\"%s\",\"sourcePath\":\"%s\"".formatted(method, path))
                .replace("response.body.$.id", location).replace("\"value\":\"1\"", "\"value\":\"%s\"".formatted(id)));

        Assertions.assertThat(replayCommand.buildFunctionalFlowYaml(List.of(target.toString())).contains("Prerequisite producer from Test 1")).isEqualTo(found);
    }

    @Test
    void shouldExportCorrelatedHeadersButNoBodyForRequestsWithoutOne() throws IOException {
        Path target = Path.of(writeNumericReplay("1"));
        Files.writeString(target, Files.readString(target).replace("\"httpMethod\":\"PUT\"", "\"httpMethod\":\"GET\",\"omitRequestBody\":true")
                .replace("\"location\":\"PATH\",\"name\":\"orderId\"", "\"location\":\"HEADER\",\"name\":\"X-Order-Id\""));

        String step = replayCommand.buildFunctionalFlowYaml(List.of(target.toString())).split("Test3")[1];

        Assertions.assertThat(step).contains("headers:\n      \"X-Order-Id\": \"${XOrderId}\"").doesNotContain("body:");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "filter#orderId|filter%5BorderId%5D=1&x=1|filter%5BorderId%5D=9&x=1", "filter#orderId|orderId=1&x=1|orderId=9&x=1",
            "filter#orderId|filter=orderId,1,x,1|filter=orderId,9,x,1", "filter#orderId|filter=x,1,orderId,1|filter=x,1,orderId,9",
            "ids|ids=1%7C2|ids=9%7C2", "ids|ids=2%201|ids=2%209", "ids|ids=2+1|ids=2+9", "ids|ids=11|ids=11"})
    void shouldRefreshIdsInQueryObjectsAndLists(String field, String query, String expected) {
        CatsRequest request = CatsRequest.builder().url("http://localhost/search?" + query).build();

        new ReplaySubstitution(RequestTarget.query(field), "1", "/search").apply(request, "9");

        Assertions.assertThat(request.getUrl()).isEqualTo("http://localhost/search?" + expected);
    }

    @ParameterizedTest
    @CsvSource({"<o><order_ref>1</order_ref></o>,<o><order_ref>9</order_ref></o>", "<o><a>1</a><b>1</b></o>,<o><a>1</a><b>1</b></o>",
            "<o><orderId>1</orderId><b>1</b></o>,<o><orderId>9</orderId><b>1</b></o>"})
    void shouldRefreshIdsOfRenamedXmlElementsWhenTheyAreUnambiguous(String payload, String expected) {
        CatsRequest request = CatsRequest.builder().url("http://localhost/ship").payload(payload).build();

        new ReplaySubstitution(RequestTarget.body("orderId"), "1", "/ship").apply(request, "9");

        Assertions.assertThat(request.getPayload()).isEqualTo(expected);
    }

    @Test
    void shouldRecreateEveryResourceOfAChainAndExportItInOrder() throws Exception {
        writeChainStep(1, "/customers", "{\"name\":\"a\"}", "{\"id\":\"cus_100\"}", "");
        writeChainStep(2, "/orders", "{\"customerId\":\"cus_100\"}", "{\"id\":\"ord_100\",\"customerId\":\"cus_100\"}", chainLink("/customers", "id", "customerId", "cus_100"));
        String target = writeChainStep(3, "/shipments", "{\"customerId\":\"cus_100\",\"orderId\":\"ord_100\"}", "{}",
                chainLink("/orders", "customerId", "customerId", "cus_100") + "," + chainLink("/orders", "id", "orderId", "ord_100"));
        replayCommand.stateful = true;
        List<String> bodies = new ArrayList<>();
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenAnswer(call -> {
            CatsRequest request = call.getArgument(0);
            bodies.add(request.getPayload());
            String prefix = request.getUrl().endsWith("/customers") ? "cus_900" : "ord_900";
            return CatsResponse.builder().responseCode(201).body("{\"id\":\"%s\"}".formatted(prefix)).build();
        });

        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase", target, null);
        String flow = replayCommand.buildFunctionalFlowYaml(List.of(target));

        Assertions.assertThat(bodies).containsExactly("{\"name\":\"a\"}", "{\"customerId\":\"cus_900\"}", "{\"customerId\":\"cus_900\",\"orderId\":\"ord_900\"}");
        Assertions.assertThat(flow).containsSubsequence("POST: \"/v1/customers\"", "customerId: \"id\"", "POST: \"/v1/orders\"", "{\\\"customerId\\\":\\\"${customerId}\\\"}",
                "orderId: \"id\"", "POST: \"/v1/shipments\"", "${customerId}", "${orderId}").doesNotContain("cus_100", "ord_100");
    }

    @Test
    void shouldNotMixUpResourcesWhichHaveTheSameNumericId() throws Exception {
        writeChainStep(1, "/customers", "{\"name\":\"a\"}", "{\"id\":1}", "");
        Path accounts = Path.of(writeChainStep(2, "/customers/{customerId}/accounts", "{}", "{\"accountId\":1,\"customerId\":1}",
                chainLink("/customers", "id", "customerId", "1").replace("BODY", "PATH")));
        Files.writeString(accounts, Files.readString(accounts).replace("v1/customers/{customerId}/accounts", "v1/customers/1/accounts"));
        Path target = Path.of(writeChainStep(3, "/customers/{customerId}/accounts/{accountId}/cards", "{}", "{}",
                chainLink("/customers/{customerId}/accounts", "customerId", "customerId", "1").replace("BODY", "PATH") + ","
                        + chainLink("/customers/{customerId}/accounts", "accountId", "accountId", "1").replace("BODY", "PATH")));
        Files.writeString(target, Files.readString(target).replace("v1/customers/{customerId}/accounts/{accountId}/cards", "v1/customers/1/accounts/1/cards"));

        String flow = replayCommand.buildFunctionalFlowYaml(List.of(target.toString()));

        Assertions.assertThat(flow).containsSubsequence("POST: \"/v1/customers\"", "customerId: \"id\"", "POST: \"/v1/customers/${customerId}/accounts\"",
                "accountId: \"accountId\"", "POST: \"/v1/customers/${customerId}/accounts/${accountId}/cards\"");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/sub-accounts|{\"subAccountId\":1,\"billingGroupId\":1}|POST|subAccountId|subAccountId", "/sub-accounts|{\"id\":1,\"billingGroupId\":1}|POST|id|id",
            "/sub-accounts|{\"data\":{\"id\":1}}|POST|data.id|data.id", "/sub-accounts|{\"data\":{\"id\":1}}|PUT|data.id|data.id",
            "/sub-accounts|{\"id\":1}|GET|id|id"})
    void shouldRecreateTheNestedResourceAndNotItsParent(String resource, String response, String sourceMethod, String sourceField, String selector) throws Exception {
        writeChainStep(1, "/billing-groups", "{}", "{\"id\":1,\"data\":{\"id\":1}}", "");
        writeChainStep(2, "/billing-groups/1" + resource, "{}", response, "");
        Path parent = tempDir.resolve("Test2.json");
        String collection = "/billing-groups/{billingGroupId}" + resource;
        Files.writeString(parent, Files.readString(parent).replace("\"contractPath\":\"/billing-groups/1" + resource, "\"contractPath\":\"" + collection));
        String source = "POST".equals(sourceMethod) ? collection : collection + "/{subAccountId}";
        Path target = Path.of(writeChainStep(3, "/billing-groups/1/sub-accounts/1/gift-cards", "{\"ref\":1}", "{}",
                chainLink(source, sourceField, "ref", "1").replace("\"sourceMethod\":\"POST\"", "\"sourceMethod\":\"%s\"".formatted(sourceMethod))));

        String flow = replayCommand.buildFunctionalFlowYaml(List.of(target.toString()));

        Assertions.assertThat(flow).contains("Prerequisite producer from Test 2", "ref: \"" + selector + "\"").doesNotContain("Prerequisite producer from Test 1");
    }

    @Test
    void shouldCreateTheParentNamedByTheObjectHoldingTheId() throws Exception {
        writeChainStep(1, "/accounts", "{}", "{\"id\":1}", "");
        writeChainStep(2, "/cards", "{\"accountId\":1}", "{\"id\":1,\"account\":{\"id\":1}}", "");
        String target = writeChainStep(3, "/notes", "{\"accountId\":1}", "{}", chainLink("/cards", "account.id", "accountId", "1"));

        Assertions.assertThat(replayCommand.buildFunctionalFlowYaml(List.of(target))).contains("Prerequisite producer from Test 1").doesNotContain("Prerequisite producer from Test 2");
    }

    @ParameterizedTest
    @CsvSource({"ord_existing_1", "1"})
    void shouldKeepRecordedValuesWhichNoRequestCreated(String existing) throws Exception {
        String links = chainLink("/orders", "orders[].id", "orderId", existing).replace("\"sourceMethod\":\"POST\"", "\"sourceMethod\":\"GET\"");
        writeChainStep(1, "/order-notes", "{\"orderId\":\"%s\"}".formatted(existing), "{\"id\":77,\"orderId\":\"%s\"}".formatted(existing), links);
        writeChainStep(2, "/orders", "{}", "{\"id\":55,\"customerId\":\"%s\"}".formatted("1".equals(existing) ? existing : "other"), "");
        String note = tempDir.resolve("Test1.json").toString();
        String target = writeChainStep(3, "/checks", "{\"orderId\":\"%s\"}".formatted(existing), "{}", links);

        String flow = replayCommand.buildFunctionalFlowYaml(List.of(note, target));

        Assertions.assertThat(flow).doesNotContain("${", "Prerequisite").contains("\\\"orderId\\\":\\\"%s\\\"".formatted(existing));
    }

    @ParameterizedTest
    @CsvSource({"/customers/{customerId}/invoices,$[].id,1,false", "/customers/{customerId}/invoices,data.id,1,false", "/customers/{customerId}/invoices/{invoiceId},id,1,false",
            "/customers/{customerId}/invoices,$[].ownerId,1,false", "/customers/{customerId}/invoices,$[].customerId,1,true", "/customers/{customerId}/invoices,$[].customer.id,1,true",
            "/customers/{customerId},id,1,true", "/customers,$[].id,1,true", "/customers/{customerId}/invoices,$[].ownerId,cus_00001,true"})
    void shouldTakeShortIdsOnlyFromTheResourceTheyBelongTo(String source, String field, String value, boolean created) throws Exception {
        checkProducer(source, field, "invoiceRef", value, created);
    }

    @ParameterizedTest
    @CsvSource({"customerId,true", "newCustomerId,true", "invoiceId,false", "customerGroupId,false"})
    void shouldTakeShortIdsFromTheResourceNamedByTheTarget(String target, boolean created) throws Exception {
        checkProducer("/customers/{customerId}/status", "id", target, "7", created);
    }

    private void checkProducer(String source, String field, String name, String value, boolean created) throws Exception {
        writeChainStep(1, "/customers", "{\"name\":\"a\"}", "{\"id\":\"%s\"}".formatted(value), "");
        String link = chainLink(source, field, name, value).replace("$.$", "$").replace("\"sourceMethod\":\"POST\"", "\"sourceMethod\":\"GET\"");
        String target = writeChainStep(2, "/checks", "{\"%s\":\"%s\"}".formatted(name, value), "{}", link);

        Assertions.assertThat(replayCommand.buildFunctionalFlowYaml(List.of(target)).contains("Prerequisite producer from Test 1")).isEqualTo(created);
    }

    @ParameterizedTest
    @CsvSource({"/coupons/{code},request.path.code,true", "/coupons,response.body.$[].code,true", "/coupons/{code}/uses,response.body.$.code,false", "/orders/{code},request.path.code,false"})
    void shouldRecreateResourcesWithAKeyChosenByTheRequest(String source, String location, boolean created) throws Exception {
        writeChainStep(1, "/coupons", "{\"code\":\"WRYGGOTPRSHR\"}", "{\"code\":\"WRYGGOTPRSHR\",\"label\":\"a\"}", "");
        String link = chainLink(source, "code", "code", "WRYGGOTPRSHR").replace("response.body.$.code", location).replace("\"sourceMethod\":\"POST\"", "\"sourceMethod\":\"GET\"");
        String target = writeChainStep(2, "/checks", "{\"code\":\"WRYGGOTPRSHR\"}", "{}", link);

        Assertions.assertThat(replayCommand.buildFunctionalFlowYaml(List.of(target)).contains("Prerequisite producer from Test 1")).isEqualTo(created);
    }

    private static String chainLink(String source, String field, String target, String value) {
        return """
                {"sourceMethod":"POST","sourcePath":"%s","sourceLocation":"response.body.$.%s","target":{"location":"BODY","name":"%s"},"value":"%s"}""".formatted(source, field, target, value);
    }

    private String writeChainStep(int number, String path, String payload, String response, String correlations) throws IOException {
        return Files.writeString(tempDir.resolve("Test%d.json".formatted(number)), """
                {"testId":"Test %1$d","result":"success","contractPath":"%2$s","path":"%2$s",
                 "request":{"httpMethod":"POST","url":"http://127.0.0.1:8101/v1%2$s","headers":[],"payload":%3$s},
                 "response":{"responseCode":201,"jsonBody":%4$s},"requestProvenance":{"runtimeCorrelations":[%5$s]}}
                """.formatted(number, path, JsonUtils.GSON.toJson(payload), response, correlations)).toString();
    }

    @Test
    void shouldNotInferAProducerFromAnUnrelatedPostToTheSameCollection() throws IOException {
        writeOrderProducer(1, "11");
        String target = Files.writeString(tempDir.resolve("Test2.json"), """
                {"testId":"Test 2","result":"error","contractPath":"/orders/{id}","path":"/orders/1",
                 "request":{"httpMethod":"GET","url":"http://localhost/orders/1","headers":[]},
                 "response":{"responseCode":500,"body":"{}"}}
                """).toString();

        Assertions.assertThat(replayCommand.buildFunctionalFlowYaml(List.of(target)))
                .doesNotContain("Prerequisite producer").contains("/orders/1");
    }

    @Test
    void shouldReplayUpstreamProducersStatefullyAndExportFunctionalFlow(@TempDir Path dir) throws Exception {
        Path reportDir = dir.resolve("stateful-report");
        Files.createDirectories(reportDir);

        Files.writeString(reportDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1",
                  "scenario": "Create order",
                  "result": "success",
                  "contractPath": "/orders",
                  "path": "/orders",
                  "request": {
                    "httpMethod": "POST",
                    "url": "http://localhost:8080/orders",
                    "payload": "{\\"item\\":\\"book\\"}",
                    "headers": []
                  },
                  "response": {
                    "responseCode": 201,
                    "body": "{\\"id\\":\\"ord_old_100\\"}"
                  }
                }
                """);

        Files.writeString(reportDir.resolve("Test2.json"), """
                {
                  "testId": "Test 2",
                  "scenario": "Update order quantity",
                  "result": "error",
                  "contractPath": "/orders/{orderId}",
                  "path": "/orders/ord_old_100",
                  "request": {
                    "httpMethod": "PUT",
                    "url": "http://localhost:8080/orders/ord_old_100",
                    "payload": "{\\"orderId\\":\\"ord_old_100\\",\\"qty\\":-1}",
                    "headers": []
                  },
                  "response": {
                    "responseCode": 500,
                    "body": "{\\"error\\":\\"crash\\"}"
                  },
                  "requestProvenance": {
                    "runtimeCorrelations": [{
                      "sourceMethod": "POST",
                      "sourcePath": "/orders",
                      "sourceLocation": "response.body.$.id",
                      "target": {"location": "PATH", "name": "orderId"},
                      "value": "ord_old_100"
                    }]
                  }
                }
                """);

        Files.writeString(reportDir.resolve("Test3.json"), """
                {
                  "testId": "Test 3",
                  "scenario": "Fallback parent collection inference",
                  "result": "error",
                  "contractPath": "/orders/{orderId}",
                  "path": "/orders/ord_old_100",
                  "request": {
                    "httpMethod": "GET",
                    "url": "http://localhost:8080/orders/ord_old_100",
                    "payload": "{}",
                    "headers": []
                  },
                  "response": {
                    "responseCode": 404,
                    "body": "{}"
                  }
                }
                """);

        // 1. Export as a runnable FunctionalFlow YAML
        Path exportedFlow = dir.resolve("reproducer-flow.yml");
        replayCommand.tests = new String[]{reportDir.resolve("Test2.json").toString(), reportDir.resolve("Test3.json").toString()};
        replayCommand.exportFlowFile = exportedFlow.toFile();
        replayCommand.run();

        Assertions.assertThat(exportedFlow).exists();
        FunctionalFlowDocument doc = FunctionalFlowParser.parse(exportedFlow.toFile());
        Assertions.assertThat(doc.steps()).hasSize(3);
        Assertions.assertThat(doc.steps().getFirst().save()).containsEntry("orderId", "id");
        Assertions.assertThat(doc.steps().get(1).rawTarget()).isEqualTo("/orders/${orderId}");
        Assertions.assertThat(doc.steps().get(1).expect().that()).containsExactly("status < 500");

        // 2. Live --stateful replay substitutes fresh ID from live POST response into PUT URL & payload
        replayCommand.exportFlowFile = null;
        replayCommand.stateful = true;
        ReflectionTestUtils.setField(replayCommand, "verbose", new boolean[]{true});
        replayCommand.tests = new String[]{reportDir.resolve("Test2.json").toString()};

        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenAnswer(inv -> {
            CatsRequest req = inv.getArgument(0);
            if ("POST".equalsIgnoreCase(req.getHttpMethod())) {
                return CatsResponse.builder().responseCode(201).body("{\"id\":\"ord_fresh_999\"}").build();
            }
            return CatsResponse.builder().responseCode(400).body("{\"message\":\"validated\"}").build();
        });

        replayCommand.run();

        ArgumentCaptor<CatsRequest> captor = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller, Mockito.times(2)).callService(captor.capture(), Mockito.eq(Collections.emptySet()));
        List<CatsRequest> calls = captor.getAllValues();
        Assertions.assertThat(calls.get(0).getHttpMethod()).isEqualTo("POST");
        Assertions.assertThat(calls.get(1).getUrl()).isEqualTo("http://localhost:8080/orders/ord_fresh_999");
        Assertions.assertThat(calls.get(1).getPayload()).contains("ord_fresh_999");
    }

    @Test
    void shouldRejectMalformedAndIncompleteSummaryReportsWithoutSendingRequests(@TempDir Path dir) throws IOException {
        Path badSummaryDir = dir.resolve("bad-summary");
        Files.createDirectories(badSummaryDir);
        Files.writeString(badSummaryDir.resolve("cats-summary-report.json"), "{invalid-json");
        ReflectionTestUtils.setField(replayCommand, "reportFolder", badSummaryDir.toString());
        ReflectionTestUtils.setField(replayCommand, "errors", true);
        replayCommand.run();
        Mockito.verifyNoInteractions(serviceCaller);

        Files.writeString(badSummaryDir.resolve("cats-summary-report.json"), "{}");
        replayCommand.run();
        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldReportUnchangedImprovedAndRegressedReplayResults(@TempDir Path dir) throws IOException {
        PrettyLogger replayLog = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(replayCommand, "logger", replayLog);
        writeReplayReport(dir);
        ReflectionTestUtils.setField(replayCommand, "reportFolder", dir.toString());
        ReflectionTestUtils.setField(replayCommand, "errors", true);
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(
                        CatsResponse.builder().responseCode(400).body("{}").build(),
                        CatsResponse.builder().responseCode(400).body("{}").build(),
                        CatsResponse.builder().responseCode(500).body("{}").build());
        replayCommand.run();
        Assertions.assertThat(replayCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);

        Mockito.verify(serviceCaller, Mockito.times(3)).callService(Mockito.any(), Mockito.anySet());
        Mockito.verify(replayLog).noFormat(Mockito.<String>argThat(msg -> msg.contains("Replay summary") && msg.contains("3 tests")));
        Mockito.verify(replayLog).noFormat(Mockito.argThat(msg -> msg.contains("1 improved") && msg.contains("1 unchanged") && msg.contains("1 regressed")));
    }

    @Test
    void shouldExportHeaderCorrelationsAndOriginalExpectedStatus(@TempDir Path dir) throws IOException {
        writeReplayReport(dir);
        ReflectionTestUtils.setField(replayCommand, "reportFolder", dir.toString());
        Path exportedFlow2 = dir.resolve("sub/flow2.yml");
        replayCommand.exportFlowFile = exportedFlow2.toFile();
        replayCommand.tests = new String[]{dir.resolve("Test1.json").toString()};
        Files.writeString(dir.resolve("Test0.json"), """
                {
                  "testId": "Test 0",
                  "result": "success",
                  "contractPath": "/items",
                  "path": "/items",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/items", "payload": "{\\"a\\":1}"},
                  "response": {"responseCode": 201, "body": "{\\"id\\":\\"1\\"}"}
                }
                """);
        replayCommand.run();
        Assertions.assertThat(exportedFlow2).exists();
        Assertions.assertThat(Files.readString(exportedFlow2)).contains("header#Location", "status: 400");
    }

    @Test
    void shouldUseSafeFallbacksForMissingOrInvalidReplaySelectors() {
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(ReplayCommand.class, "toFlowSelector", "")).isEqualTo("id");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(ReplayCommand.class, "toFlowSelector", "other.loc")).isEqualTo("id");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(ReplayCommand.class, "extractPathFromUrl", "")).isEqualTo("/");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(ReplayCommand.class, "extractPathFromUrl", "http://[::1]:bad")).isEqualTo("http://[::1]:bad");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(ReplayCommand.class, "extractTrailingSegment", "")).isEmpty();
        Assertions.assertThat((List<?>) ReflectionTestUtils.invokeMethod(ReplayCommand.class, "loadSuccessfulPostTests", (Path) null)).isEmpty();
    }

    private void writeReplayReport(Path reportDir) throws IOException {
        Files.writeString(reportDir.resolve("cats-summary-report.json"), """
                {"testCases": [
                  {"id": "Test 1", "result": "error"},
                  {"id": "Test 2", "result": "error"},
                  {"id": "Test 3", "result": "error"}
                ]}
                """);
        for (int i = 1; i <= 3; i++) {
            int initCode = (i == 2) ? 500 : 400;
            Files.writeString(reportDir.resolve("Test" + i + ".json"), """
                    {
                      "testId": "Test %d",
                      "result": "error",
                      "contractPath": "/items/{id}",
                      "path": "/items/1",
                      "request": {"httpMethod": "GET", "url": "http://localhost:8080/items/1?a=1", "headers": []},
                      "response": {"responseCode": %d, "body": "{}"},
                      "requestProvenance": {
                        "runtimeCorrelations": [{
                          "sourceMethod": "POST",
                          "sourcePath": "/items",
                          "sourceLocation": "response.header.Location",
                          "target": {"location": "PATH", "name": "---"},
                          "value": "1"
                        }]
                      }
                    }
                    """.formatted(i, initCode));
        }

    }


    @Test
    void shouldReplayBinaryBodyByteExact() throws Exception {
        MultipartEncoder.Result encoded = binaryMultipartBody();
        Path file = writeBinaryTestCase(encoded);
        replayCommand.tests = new String[]{file.toString()};
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(CatsResponse.empty());

        replayCommand.run();

        ArgumentCaptor<CatsRequest> request = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller).callService(request.capture(), Mockito.anySet());
        Assertions.assertThat(Base64.getDecoder().decode(request.getValue().getEncodedBody())).isEqualTo(encoded.body());
        Assertions.assertThat(request.getValue().getHeaders())
                .contains(new KeyValuePair<>("Content-Type", encoded.contentType()));
    }

    @Test
    void shouldPrintBinaryCurlOnReplay() throws Exception {
        MultipartEncoder.Result encoded = binaryMultipartBody();
        CatsTestCase testCase = JsonUtils.GSON.fromJson(Files.readString(writeBinaryTestCase(encoded)), CatsTestCase.class);

        String curlCommand = replayCommand.buildCurlCommand(testCase.getRequest());

        Assertions.assertThat(curlCommand)
                .startsWith("printf '%s' '" + Base64.getEncoder().encodeToString(encoded.body()) + "' | base64 --decode | curl -i -X POST ")
                .endsWith(" --data-binary @- 'http://localhost/upload'");
    }

    @Test
    void shouldForwardRedirectOptionsToApiArguments() {
        ReflectionTestUtils.setField(replayCommand, "followRedirects", true);
        ReflectionTestUtils.setField(replayCommand, "maxRedirects", 4);

        ReflectionTestUtils.invokeMethod(replayCommand, "configureRuntimeEnvironment");

        Mockito.verify(replayCommand.apiArguments).setFollowRedirects(true);
        Mockito.verify(replayCommand.apiArguments).setMaxRedirects(4);
        Mockito.verify(replayCommand.apiArguments).validateResponseLimits(Mockito.any());
    }

    @Test
    void shouldPreserveRedirectOnlyPolicyAndCompareOldVsNewResponseBeforeWritingOutput(@TempDir Path outDir) throws Exception {
        CatsTestCase original = new CatsTestCase();
        original.setTestId("Test 5");
        original.setResult("success");
        original.recordExpectedResponse(new ExpectedResponse(List.of("302")));
        original.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/short/1")
                .headers(List.of()).redirectOnlyOperation(true).build());
        original.setResponse(CatsResponse.builder().responseCode(302).body("").headers(List.of()).build());
        Path inputFile = tempDir.resolve("Test5.json");
        Files.writeString(inputFile, JsonUtils.GSON.toJson(original));

        replayCommand.tests = new String[]{inputFile.toString()};
        ReflectionTestUtils.setField(replayCommand, "outputReportFolder", outDir.toString());
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        CatsResponse live200 = CatsResponse.builder().responseCode(200).body("{}").jsonBody(JsonParser.parseString("{}")).headers(List.of()).build();
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(live200);

        ReplayCommand spyReplay = Mockito.spy(replayCommand);
        spyReplay.run();

        ArgumentCaptor<CatsRequest> reqCaptor = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller).callService(reqCaptor.capture(), Mockito.anySet());
        Assertions.assertThat(reqCaptor.getValue().isRedirectOnlyOperation()).isTrue();
        InOrder order = Mockito.inOrder(spyReplay);
        order.verify(spyReplay).showResponseCodesDifferences(Mockito.any(), Mockito.eq(live200));
        order.verify(spyReplay).writeTestJsonsIfSupplied(Mockito.any(), Mockito.eq(live200));
    }

    @Test
    void shouldNotOverrideRecordedFalseRedirectOnlyPolicyWhenTestExpected302() throws Exception {
        CatsTestCase mixedOp = new CatsTestCase();
        mixedOp.setTestId("Test 6");
        mixedOp.setResult("success");
        mixedOp.recordExpectedResponse(new ExpectedResponse(List.of("302")));
        mixedOp.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/mixed")
                .headers(List.of()).redirectOnlyOperation(false).build());
        mixedOp.setResponse(CatsResponse.builder().responseCode(200).body("{}").headers(List.of()).build());
        Path inputFile = tempDir.resolve("Test6.json");
        Files.writeString(inputFile, JsonUtils.GSON.toJson(mixedOp));

        replayCommand.tests = new String[]{inputFile.toString()};
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{}").jsonBody(JsonParser.parseString("{}")).headers(List.of()).build());

        replayCommand.run();

        ArgumentCaptor<CatsRequest> reqCaptor = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller).callService(reqCaptor.capture(), Mockito.anySet());
        Assertions.assertThat(reqCaptor.getValue().isRedirectOnlyOperation()).isFalse();
    }

    @Test
    void shouldInheritRecordedMaxRedirectsOnReplayUnlessOverriddenOnCli() throws Exception {
        CatsTestCase recordedLoop = new CatsTestCase();
        recordedLoop.setTestId("Test 7");
        recordedLoop.setResult("error");
        recordedLoop.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/loop")
                .headers(List.of()).maxRedirects(6).build());
        recordedLoop.setResponse(CatsResponse.builder().responseCode(302).body("").headers(List.of()).build());
        Path inputFile = tempDir.resolve("Test7.json");
        Files.writeString(inputFile, JsonUtils.GSON.toJson(recordedLoop));

        replayCommand.tests = new String[]{inputFile.toString()};
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(302).body("").headers(List.of()).build());

        replayCommand.run();

        InOrder order = Mockito.inOrder(replayCommand.apiArguments, serviceCaller);
        order.verify(replayCommand.apiArguments).setFollowRedirects(true);
        order.verify(replayCommand.apiArguments).setMaxRedirects(6);
        order.verify(serviceCaller).callService(Mockito.any(), Mockito.anySet());
        order.verify(replayCommand.apiArguments).setFollowRedirects(null);
        order.verify(replayCommand.apiArguments).setMaxRedirects(null);

        Mockito.reset(replayCommand.apiArguments, serviceCaller);
        ReflectionTestUtils.setField(replayCommand, "followRedirects", false);
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(302).body("").headers(List.of()).build());

        replayCommand.run();

        Mockito.verify(replayCommand.apiArguments).setFollowRedirects(false);
        Mockito.verify(replayCommand.apiArguments, Mockito.never()).setFollowRedirects(true);
    }

    @Test
    void shouldPersistOverriddenMaxRedirectsInExportedReplayTestCase(@TempDir Path outDir) throws Exception {
        ApiArguments realApiArgs = new ApiArguments();
        ReflectionTestUtils.setField(replayCommand, "apiArguments", realApiArgs);
        ReflectionTestUtils.setField(replayCommand, "maxRedirects", 3);
        ReflectionTestUtils.setField(replayCommand, "outputReportFolder", outDir.toString());

        CatsTestCase original = new CatsTestCase();
        original.setTestId("Test 8");
        original.setResult("warn");
        original.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/chain")
                .headers(List.of()).maxRedirects(1).build());
        original.setResponse(CatsResponse.builder().responseCode(302).body("").headers(List.of()).build());
        Path inputFile = tempDir.resolve("Test8.json");
        Files.writeString(inputFile, JsonUtils.GSON.toJson(original));

        replayCommand.tests = new String[]{inputFile.toString()};
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{}").jsonBody(JsonParser.parseString("{}")).headers(List.of()).build());

        replayCommand.run();

        ArgumentCaptor<CatsTestCase> written = ArgumentCaptor.forClass(CatsTestCase.class);
        Mockito.verify(testCaseListener).writeIndividualTestCase(written.capture());
        Assertions.assertThat(written.getValue().getRequest().getMaxRedirects()).isEqualTo(3);
        Assertions.assertThat(written.getValue().getCatsReplay()).isEqualTo("cats replay Test8 --followRedirects --maxRedirects 3");
    }

    @Test
    void shouldInheritRecordedRedirectPolicyForStatefulPrerequisiteProducers(@TempDir Path reportDir) throws Exception {
        CatsTestCase producer = new CatsTestCase();
        producer.setTestId("Test 1");
        producer.setResult("success");
        producer.setContractPath("/orders");
        producer.setPath("/orders");
        producer.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/orders")
                .payload("{}").headers(List.of()).maxRedirects(4).build());
        producer.setResponse(CatsResponse.builder().responseCode(200).body("{\"id\":\"old-1\"}")
                .jsonBody(JsonParser.parseString("{\"id\":\"old-1\"}")).headers(List.of()).build());
        Files.writeString(reportDir.resolve("Test1.json"), JsonUtils.GSON.toJson(producer));

        CatsTestCase consumer = new CatsTestCase();
        consumer.setTestId("Test 2");
        consumer.setResult("error");
        consumer.setContractPath("/orders/{id}");
        consumer.setPath("/orders/old-1");
        consumer.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/orders/old-1")
                .headers(List.of()).maxRedirects(0).build());
        consumer.setResponse(CatsResponse.builder().responseCode(404).body("").headers(List.of()).build());
        Path consumerFile = reportDir.resolve("Test2.json");
        Files.writeString(consumerFile, JsonUtils.GSON.toJson(consumer));

        replayCommand.tests = new String[]{consumerFile.toString()};
        replayCommand.stateful = true;
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{\"id\":\"fresh-9\"}")
                        .jsonBody(JsonParser.parseString("{\"id\":\"fresh-9\"}")).headers(List.of()).build())
                .thenReturn(CatsResponse.builder().responseCode(200).body("{}")
                        .jsonBody(JsonParser.parseString("{}")).headers(List.of()).build());

        replayCommand.run();

        InOrder order = Mockito.inOrder(replayCommand.apiArguments, serviceCaller);
        order.verify(replayCommand.apiArguments).setFollowRedirects(true);
        order.verify(replayCommand.apiArguments).setMaxRedirects(4);
        order.verify(serviceCaller).callService(Mockito.argThat(req -> "POST".equals(req.getHttpMethod())), Mockito.anySet());
        order.verify(replayCommand.apiArguments).setFollowRedirects(null);
        order.verify(replayCommand.apiArguments).setMaxRedirects(null);
        order.verify(serviceCaller).callService(Mockito.argThat(req -> "http://localhost/orders/fresh-9".equals(req.getUrl())), Mockito.anySet());
    }

    @Test
    void shouldExportSelectedTestsAsHar12WithOverridesWithoutExecutingHttpCalls(@TempDir Path dir) throws Exception {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 7");
        tc.setFuzzer("HappyPath");
        tc.setResult("error");
        tc.setResultReason("Unexpected response code: 500");
        tc.setServer("http://localhost:8080");
        tc.setFullRequestPath("http://localhost:8080/pets?filter=dogs");
        tc.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost:8080/pets?filter=dogs")
                .headers(List.of(
                        new KeyValuePair<>("Content-Type", "application/json"),
                        new KeyValuePair<>("Authorization", "Bearer raw-secret-token")))
                .payload("{\"name\":\"Rex\",\"password\":\"initial-pass\",\"auth\":{\"clientSecret\":\"initial-secret\"}}")
                .sendBody(true)
                .build());
        tc.setResponse(CatsResponse.builder()
                .responseCode(500)
                .responseTimeInMs(88)
                .jsonBody(JsonParser.parseString("{\"error\":\"boom\",\"clientSecret\":\"resp-secret\"}"))
                .build());
        Path testFile = dir.resolve("Test7.json");
        Files.writeString(testFile, JsonUtils.GSON.toJson(tc));

        Path harOutput = dir.resolve("out/reproducer.har");
        replayCommand.tests = new String[]{testFile.toString()};
        replayCommand.exportHarFile = harOutput.toFile();
        replayCommand.headersMap = new HashMap<>(Map.of("X-Replay", "true"));
        replayCommand.refDataMap = new HashMap<>(Map.of("name", "Max", "password", "override-secret-pass"));
        ReflectionTestUtils.setField(replayCommand, "server", "https://staging.example.com");

        replayCommand.run();

        Mockito.verifyNoInteractions(serviceCaller);
        Assertions.assertThat(replayCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        Assertions.assertThat(harOutput).exists();

        String content = Files.readString(harOutput);
        Assertions.assertThat(content)
                .doesNotContain("raw-secret-token", "initial-pass", "override-secret-pass", "initial-secret", "resp-secret");
        JsonObject root = JsonParser.parseString(content).getAsJsonObject();
        JsonObject log = root.getAsJsonObject("log");
        Assertions.assertThat(log.get("version").getAsString()).isEqualTo("1.2");
        Assertions.assertThat(log.getAsJsonArray("entries")).hasSize(1);
        JsonObject entry = log.getAsJsonArray("entries").get(0).getAsJsonObject();
        JsonObject req = entry.getAsJsonObject("request");
        Assertions.assertThat(req.get("url").getAsString()).isEqualTo("https://staging.example.com/pets?filter=dogs");
        Assertions.assertThat(req.getAsJsonObject("postData").get("text").getAsString())
                .contains("\"name\":\"Max\"", "$$password", "$$auth_clientSecret");
        Assertions.assertThat(req.getAsJsonArray("headers").toString()).contains("X-Replay", "$$Authorization");
        Assertions.assertThat(entry.getAsJsonObject("response").get("status").getAsInt()).isEqualTo(500);
        Assertions.assertThat(entry.getAsJsonObject("response").getAsJsonObject("content").get("text").getAsString())
                .contains("[REDACTED]");
        Assertions.assertThat(entry.getAsJsonObject("_cats").get("testId").getAsString()).isEqualTo("Test 7");
    }

    @Test
    void shouldExportBothFlowAndHarWhenCombinedWithoutExecutingHttpCalls(@TempDir Path dir) throws Exception {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 9");
        tc.setFuzzer("HappyPath");
        tc.setResult("error");
        tc.setContractPath("/pets");
        tc.setPath("/pets");
        tc.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("http://localhost:8080/pets")
                .build());
        tc.setResponse(CatsResponse.builder().responseCode(500).body("{}").build());
        Path testFile = dir.resolve("Test9.json");
        Files.writeString(testFile, JsonUtils.GSON.toJson(tc));

        Path flowOut = dir.resolve("combined-flow.yml");
        Path harOut = dir.resolve("combined.har");
        replayCommand.tests = new String[]{testFile.toString()};
        replayCommand.exportFlowFile = flowOut.toFile();
        replayCommand.exportHarFile = harOut.toFile();

        replayCommand.run();

        Mockito.verifyNoInteractions(serviceCaller);
        Assertions.assertThat(replayCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        Assertions.assertThat(flowOut).exists();
        Assertions.assertThat(harOut).exists();
        Assertions.assertThat(Files.readString(flowOut)).contains("steps:");
        Assertions.assertThat(Files.readString(harOut)).contains("\"version\": \"1.2\"");
    }

    @Test
    void shouldRewriteAbsoluteAndRelativeRawRequestTargetOnReplayServerOverride(@TempDir Path dir) throws Exception {
        CatsTestCase absoluteCase = new CatsTestCase();
        absoluteCase.setTestId("Test 10");
        absoluteCase.setResult("error");
        absoluteCase.setServer("https://prod.example.com/v1");
        absoluteCase.setFullRequestPath("https://prod.example.com/v1/decoy/../admin");
        absoluteCase.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://prod.example.com/v1/admin")
                .rawRequestTarget("https://prod.example.com/v1/decoy/../admin")
                .headers(List.of())
                .build());
        Path absoluteFile = dir.resolve("Test10.json");
        Files.writeString(absoluteFile, JsonUtils.GSON.toJson(absoluteCase));

        CatsTestCase relativeCase = new CatsTestCase();
        relativeCase.setTestId("Test 11");
        relativeCase.setResult("error");
        relativeCase.setServer("https://prod.example.com/v1");
        relativeCase.setFullRequestPath("https://prod.example.com/v1/decoy/../admin");
        relativeCase.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://prod.example.com/v1/admin")
                .rawRequestTarget("/v1/decoy/../admin")
                .headers(List.of())
                .build());
        Path relativeFile = dir.resolve("Test11.json");
        Files.writeString(relativeFile, JsonUtils.GSON.toJson(relativeCase));

        replayCommand.tests = new String[]{absoluteFile.toString(), relativeFile.toString()};
        ReflectionTestUtils.setField(replayCommand, "server", "https://staging.example.com/v2");
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(CatsResponse.empty());

        replayCommand.run();

        ArgumentCaptor<CatsRequest> captor = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(serviceCaller, Mockito.times(2)).callService(captor.capture(), Mockito.anySet());
        List<CatsRequest> sent = captor.getAllValues();
        Assertions.assertThat(sent.getFirst().getRawRequestTarget())
                .isEqualTo("https://staging.example.com/v2/decoy/../admin");
        Assertions.assertThat(sent.getFirst().toCurlCommand())
                .contains("https://staging.example.com/v2/decoy/../admin")
                .doesNotContain("prod.example.com");
        Assertions.assertThat(sent.getLast().getRawRequestTarget()).isEqualTo("/v2/decoy/../admin");
        Assertions.assertThat(sent.getLast().toCurlCommand())
                .contains("https://staging.example.com/v2/decoy/../admin")
                .doesNotContain("/v1/");
    }

    @Test
    void shouldCompareMappedStatusLikeForLikeInReplayErrorsStatsAndSupportCliOption(@TempDir Path reportDir) throws Exception {
        new CommandLine(replayCommand).parseArgs("--responseStatusField=result.providerCode", "--errors", "-r", reportDir.toString());
        Assertions.assertThat(replayCommand.responseStatusField).isEqualTo("result.providerCode");
        replayCommand.responseStatusField = null;

        Files.writeString(reportDir.resolve("cats-summary-report.json"), """
                {"testCases": [
                  {"id": "Test 1", "result": "error"},
                  {"id": "Test 2", "result": "error"}
                ]}
                """);
        for (int i = 1; i <= 2; i++) {
            Files.writeString(reportDir.resolve("Test" + i + ".json"), """
                    {
                      "testId": "Test %d",
                      "result": "error",
                      "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                      "response": {
                        "responseCode": 500,
                        "wireResponseCode": 200,
                        "statusMappedFrom": "result.providerCode",
                        "body": "{\\"result\\":{\\"providerCode\\":500}}"
                      }
                    }
                    """.formatted(i));
        }

        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        String stillBrokenBody = "{\"result\":{\"providerCode\":500}}";
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body(stillBrokenBody)
                        .jsonBody(JsonParser.parseString(stillBrokenBody)).build());

        ReplayCommand.ReplayStats unchangedStats = new ReplayCommand.ReplayStats();
        List<String> files = ReflectionTestUtils.invokeMethod(replayCommand, "parseTestCases", unchangedStats);
        ReflectionTestUtils.invokeMethod(replayCommand, "executeReplayTests", files, unchangedStats);

        Assertions.assertThat(unchangedStats.initialErrors).isEqualTo(2);
        Assertions.assertThat(unchangedStats.unchanged).isEqualTo(2);
        Assertions.assertThat(unchangedStats.improved).isZero();
        Assertions.assertThat(unchangedStats.regressed).isZero();

        String fixedBody = "{\"result\":{\"providerCode\":200}}";
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body(fixedBody)
                        .jsonBody(JsonParser.parseString(fixedBody)).build());

        ReplayCommand.ReplayStats fixedStats = new ReplayCommand.ReplayStats();
        List<String> fixedFiles = ReflectionTestUtils.invokeMethod(replayCommand, "parseTestCases", fixedStats);
        ReflectionTestUtils.invokeMethod(replayCommand, "executeReplayTests", fixedFiles, fixedStats);

        Assertions.assertThat(fixedStats.improved).isEqualTo(2);
        Assertions.assertThat(fixedStats.unchanged).isZero();
        Assertions.assertThat(fixedStats.regressed).isZero();
    }

    @Test
    void shouldNotClaimImprovementForUnmappedSymbolicReplayStatus(@TempDir Path reportDir) throws Exception {
        Files.writeString(reportDir.resolve("cats-summary-report.json"), """
                {"testCases": [{"id": "Test 1", "result": "error"}]}
                """);
        Files.writeString(reportDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1",
                  "result": "error",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {
                    "responseCode": 500,
                    "wireResponseCode": 200,
                    "statusMappedFrom": "result.code",
                    "jsonBody": {"result": {"code": "ERR_INTERNAL"}}
                  }
                }
                """);
        ReflectionTestUtils.setField(replayCommand, "errors", true);
        ReflectionTestUtils.setField(replayCommand, "reportFolder", reportDir.toString());
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());

        String sameSymbolic = "{\"result\":{\"code\":\"ERR_INTERNAL\"}}";
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body(sameSymbolic)
                        .jsonBody(JsonParser.parseString(sameSymbolic)).build());
        ReplayCommand.ReplayStats sameStats = new ReplayCommand.ReplayStats();
        List<String> files = ReflectionTestUtils.invokeMethod(replayCommand, "parseTestCases", sameStats);
        ReflectionTestUtils.invokeMethod(replayCommand, "executeReplayTests", files, sameStats);
        Assertions.assertThat(sameStats.unchanged).isEqualTo(1);
        Assertions.assertThat(sameStats.improved).isZero();

        String differentSymbolic = "{\"result\":{\"code\":\"ERR_OTHER\"}}";
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body(differentSymbolic)
                        .jsonBody(JsonParser.parseString(differentSymbolic)).build());
        ReplayCommand.ReplayStats diffStats = new ReplayCommand.ReplayStats();
        List<String> diffFiles = ReflectionTestUtils.invokeMethod(replayCommand, "parseTestCases", diffStats);
        ReflectionTestUtils.invokeMethod(replayCommand, "executeReplayTests", diffFiles, diffStats);
        Assertions.assertThat(diffStats.improved).isZero();
        Assertions.assertThat(diffStats.unchanged).isZero();

        // Omitted status field on wire 200 must NOT report improvement
        String omitted = "{\"other\":\"ok\"}";
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body(omitted)
                        .jsonBody(JsonParser.parseString(omitted)).build());
        ReplayCommand.ReplayStats omittedStats = new ReplayCommand.ReplayStats();
        List<String> omittedFiles = ReflectionTestUtils.invokeMethod(replayCommand, "parseTestCases", omittedStats);
        ReflectionTestUtils.invokeMethod(replayCommand, "executeReplayTests", omittedFiles, omittedStats);
        Assertions.assertThat(omittedStats.improved).isZero();
        Assertions.assertThat(omittedStats.unchanged).isZero();

        // Malformed JSON on wire 200 must NOT throw and must NOT report improvement
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{broken").build());
        ReplayCommand.ReplayStats malformedStats = new ReplayCommand.ReplayStats();
        List<String> malformedFiles = ReflectionTestUtils.invokeMethod(replayCommand, "parseTestCases", malformedStats);
        ReflectionTestUtils.invokeMethod(replayCommand, "executeReplayTests", malformedFiles, malformedStats);
        Assertions.assertThat(malformedStats.improved).isZero();
        Assertions.assertThat(malformedStats.unchanged).isZero();
    }

    @Test
    void shouldKeepUnchangedVendorNumericCodeUnchangedAndNotSubstituteFailedProducerId(@TempDir Path reportDir) throws Exception {
        // 1. Saved vendor numeric "404" mapped to 500 replayed without original config stays unchanged (not improved)
        Files.writeString(reportDir.resolve("cats-summary-report.json"), """
                {"testCases": [{"id": "Test 1", "result": "error"}]}
                """);
        Files.writeString(reportDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1",
                  "result": "error",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {
                    "responseCode": 500,
                    "wireResponseCode": 200,
                    "statusMappedFrom": "result.code",
                    "jsonBody": {"result": {"code": "404"}}
                  }
                }
                """);
        ReflectionTestUtils.setField(replayCommand, "errors", true);
        ReflectionTestUtils.setField(replayCommand, "reportFolder", reportDir.toString());
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());

        String sameVendor404 = "{\"result\":{\"code\":\"404\"}}";
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body(sameVendor404)
                        .jsonBody(JsonParser.parseString(sameVendor404)).build());
        ReplayCommand.ReplayStats vendorStats = new ReplayCommand.ReplayStats();
        List<String> vendorFiles = ReflectionTestUtils.invokeMethod(replayCommand, "parseTestCases", vendorStats);
        ReflectionTestUtils.invokeMethod(replayCommand, "executeReplayTests", vendorFiles, vendorStats);
        Assertions.assertThat(vendorStats.unchanged).isEqualTo(1);
        Assertions.assertThat(vendorStats.improved).isZero();

        // 2. Stateful replay MUST NOT substitute an ID returned by a producer whose mapped status is 500
        Path statefulDir = reportDir.resolve("stateful");
        Files.createDirectories(statefulDir);
        Files.writeString(statefulDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1",
                  "result": "success",
                  "contractPath": "/orders",
                  "path": "/orders",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 200, "body": "{\\"id\\":\\"old-order-1\\"}", "jsonBody": {"id": "old-order-1"}}
                }
                """);
        Files.writeString(statefulDir.resolve("Test2.json"), """
                {
                  "testId": "Test 2",
                  "result": "error",
                  "contractPath": "/orders/{id}",
                  "path": "/orders/old-order-1",
                  "request": {"httpMethod": "GET", "url": "http://localhost:8080/orders/old-order-1", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 500, "wireResponseCode": 200, "statusMappedFrom": "result.providerCode",
                               "jsonBody": {"result": {"providerCode": 500}}}
                }
                """);
        ReflectionTestUtils.setField(replayCommand, "stateful", true);
        ReflectionTestUtils.setField(replayCommand, "responseStatusField", "result.providerCode");
        List<String> requestedUrls = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            CatsRequest req = inv.getArgument(0);
            requestedUrls.add(req.getUrl());
            if ("POST".equalsIgnoreCase(req.getHttpMethod())) {
                String failedProd = "{\"result\":{\"providerCode\":500},\"id\":\"failed-producer\"}";
                return CatsResponse.builder().responseCode(200).body(failedProd)
                        .jsonBody(JsonParser.parseString(failedProd)).build();
            }
            String targetBody = "{\"result\":{\"providerCode\":500}}";
            return CatsResponse.builder().responseCode(200).body(targetBody)
                    .jsonBody(JsonParser.parseString(targetBody)).build();
        }).when(serviceCaller).callService(Mockito.any(), Mockito.anySet());
        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase",
                statefulDir.resolve("Test2.json").toString(), new ReplayCommand.ReplayStats());
        Assertions.assertThat(requestedUrls)
                .containsExactly(
                        "http://localhost:8080/orders",
                        "http://localhost:8080/orders/old-order-1")
                .noneMatch(u -> u.contains("failed-producer"));

        // 3. Explicit mapping: a live producer response without the status field keeps its 2XX wire status
        //    (as during fuzzing) and supplies its fresh ID, whether or not the saved producer was enveloped
        Files.writeString(statefulDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1",
                  "result": "success",
                  "contractPath": "/orders",
                  "path": "/orders",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 200, "body": "{\\"result\\":{\\"providerCode\\":200},\\"id\\":\\"old-order-1\\"}",
                               "jsonBody": {"result": {"providerCode": 200}, "id": "old-order-1"}}
                }
                """);
        requestedUrls.clear();
        Mockito.doAnswer(inv -> {
            CatsRequest req = inv.getArgument(0);
            requestedUrls.add(req.getUrl());
            if ("POST".equalsIgnoreCase(req.getHttpMethod())) {
                String missingStatusProd = "{\"id\":\"plain-producer\"}";
                return CatsResponse.builder().responseCode(200).body(missingStatusProd)
                        .jsonBody(JsonParser.parseString(missingStatusProd)).build();
            }
            String targetBody = "{\"result\":{\"providerCode\":500}}";
            return CatsResponse.builder().responseCode(200).body(targetBody)
                    .jsonBody(JsonParser.parseString(targetBody)).build();
        }).when(serviceCaller).callService(Mockito.any(), Mockito.anySet());
        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase",
                statefulDir.resolve("Test2.json").toString(), new ReplayCommand.ReplayStats());
        Assertions.assertThat(requestedUrls).containsExactly(
                "http://localhost:8080/orders",
                "http://localhost:8080/orders/plain-producer");

        Path plainProdDir = reportDir.resolve("stateful-plain-producer");
        Files.createDirectories(plainProdDir);
        Files.writeString(plainProdDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1",
                  "result": "success",
                  "contractPath": "/orders",
                  "path": "/orders",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 200, "body": "{\\"id\\":\\"old-order-1\\"}", "jsonBody": {"id": "old-order-1"}}
                }
                """);
        Files.writeString(plainProdDir.resolve("Test2.json"), """
                {
                  "testId": "Test 2",
                  "result": "error",
                  "contractPath": "/orders/{id}",
                  "path": "/orders/old-order-1",
                  "request": {"httpMethod": "GET", "url": "http://localhost:8080/orders/old-order-1", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 500, "wireResponseCode": 200, "statusMappedFrom": "result.providerCode",
                               "body": "{\\"result\\":{\\"providerCode\\":500}}", "jsonBody": {"result": {"providerCode": 500}}}
                }
                """);
        requestedUrls.clear();
        Mockito.doAnswer(inv -> {
            CatsRequest req = inv.getArgument(0);
            requestedUrls.add(req.getUrl());
            if ("POST".equalsIgnoreCase(req.getHttpMethod())) {
                String plainFresh = "{\"id\":\"fresh-plain-order\"}";
                return CatsResponse.builder().responseCode(200).body(plainFresh)
                        .jsonBody(JsonParser.parseString(plainFresh)).build();
            }
            String targetBody = "{\"result\":{\"providerCode\":500}}";
            return CatsResponse.builder().responseCode(200).body(targetBody)
                    .jsonBody(JsonParser.parseString(targetBody)).build();
        }).when(serviceCaller).callService(Mockito.any(), Mockito.anySet());
        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase",
                plainProdDir.resolve("Test2.json").toString(), new ReplayCommand.ReplayStats());
        Assertions.assertThat(requestedUrls).containsExactly(
                "http://localhost:8080/orders",
                "http://localhost:8080/orders/fresh-plain-order");

        // 4. Without explicit mapping, even when target was recorded on wire 201 and producer runs on wire 200,
        //    an embedded 500 on live producer replay MUST NOT substitute its ID, while embedded 200 DOES substitute it
        Path inheritedDir = reportDir.resolve("stateful-inherited");
        Files.createDirectories(inheritedDir);
        Files.writeString(inheritedDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1",
                  "result": "success",
                  "contractPath": "/orders",
                  "path": "/orders",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 200, "body": "{\\"result\\":{\\"providerCode\\":200},\\"id\\":\\"old-order-1\\"}",
                               "jsonBody": {"result": {"providerCode": 200}, "id": "old-order-1"}}
                }
                """);
        Files.writeString(inheritedDir.resolve("Test2.json"), """
                {
                  "testId": "Test 2",
                  "result": "error",
                  "contractPath": "/orders/{id}",
                  "path": "/orders/old-order-1",
                  "request": {"httpMethod": "GET", "url": "http://localhost:8080/orders/old-order-1", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 500, "wireResponseCode": 201, "statusMappedFrom": "result.providerCode",
                               "body": "{\\"result\\":{\\"providerCode\\":500}}", "jsonBody": {"result": {"providerCode": 500}}}
                }
                """);
        ReflectionTestUtils.setField(replayCommand, "responseStatusField", null);
        requestedUrls.clear();
        Mockito.doAnswer(inv -> {
            CatsRequest req = inv.getArgument(0);
            requestedUrls.add(req.getUrl());
            if ("POST".equalsIgnoreCase(req.getHttpMethod())) {
                String failedProd = "{\"result\":{\"providerCode\":500},\"id\":\"failed-inherited\"}";
                return CatsResponse.builder().responseCode(200).body(failedProd)
                        .jsonBody(JsonParser.parseString(failedProd)).build();
            }
            String targetBody = "{\"result\":{\"providerCode\":500}}";
            return CatsResponse.builder().responseCode(200).body(targetBody)
                    .jsonBody(JsonParser.parseString(targetBody)).build();
        }).when(serviceCaller).callService(Mockito.any(), Mockito.anySet());
        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase",
                inheritedDir.resolve("Test2.json").toString(), new ReplayCommand.ReplayStats());
        Assertions.assertThat(requestedUrls)
                .containsExactly(
                        "http://localhost:8080/orders",
                        "http://localhost:8080/orders/old-order-1")
                .noneMatch(u -> u.contains("failed-inherited"));

        requestedUrls.clear();
        Mockito.doAnswer(inv -> {
            CatsRequest req = inv.getArgument(0);
            requestedUrls.add(req.getUrl());
            if ("POST".equalsIgnoreCase(req.getHttpMethod())) {
                String okProd = "{\"result\":{\"providerCode\":200},\"id\":\"fresh-order-2\"}";
                return CatsResponse.builder().responseCode(200).body(okProd)
                        .jsonBody(JsonParser.parseString(okProd)).build();
            }
            String targetBody = "{\"result\":{\"providerCode\":500}}";
            return CatsResponse.builder().responseCode(200).body(targetBody)
                    .jsonBody(JsonParser.parseString(targetBody)).build();
        }).when(serviceCaller).callService(Mockito.any(), Mockito.anySet());
        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase",
                inheritedDir.resolve("Test2.json").toString(), new ReplayCommand.ReplayStats());
        Assertions.assertThat(requestedUrls).containsExactly(
                "http://localhost:8080/orders",
                "http://localhost:8080/orders/fresh-order-2");
    }

    @Test
    void shouldCheckProducerEffectiveStatusBeforeSubstitutingFreshIds(@TempDir Path reportDir) throws Exception {
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        ReflectionTestUtils.setField(replayCommand, "stateful", true);
        Files.writeString(reportDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1", "result": "success", "contractPath": "/orders", "path": "/orders",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 202, "wireResponseCode": 201, "statusMappedFrom": "result.providerCode",
                               "body": "{\\"result\\":{\\"providerCode\\":202},\\"id\\":\\"old-order-1\\"}"}
                }
                """);
        String target = writeStatefulTarget(reportDir);

        CatsResponse failedOnOtherWireStatus = CatsResponse.builder().responseCode(200)
                .body("{\"result\":{\"providerCode\":500}}")
                .headers(List.of(new KeyValuePair<>("Location", "failed-order"))).build();
        Assertions.assertThat(replayStatefulTarget(target, failedOnOtherWireStatus).getLast()).endsWith("/old-order-1");

        CatsResponse bodylessCreated = CatsResponse.builder().responseCode(201).body("")
                .headers(List.of(new KeyValuePair<>("Location", "fresh-order"))).build();
        Assertions.assertThat(replayStatefulTarget(target, bodylessCreated).getLast()).endsWith("/fresh-order");

        Path config = reportDir.resolve("cats.yml");
        Files.writeString(config, """
                responseStatusMapping:
                  field: result.providerCode
                  whenHttpStatus: [200, 201, 401, 403, 404, 500]
                  values: {}
                """);
        ConfigOptions configured = new ConfigOptions();
        configured.setProjectConfig(CatsProjectConfigLoader.load(config, true));
        ConfigOptions previous = replayCommand.configOptions;
        try {
            replayCommand.configOptions = configured;
            assertRejectedProducerKeepsTheOriginalId(target);
        } finally {
            replayCommand.configOptions = previous;
        }
    }

    @ParameterizedTest
    @CsvSource({"201, 202, true", "302, 201, false", "401, 201, false", "403, 201, false",
            "500, 201, false", "200, 400, false", "legacy, 201, true"})
    void shouldRequireRecordedWireAndEffectiveSuccessBeforeExecutingProducer(String savedWireStatus, int savedStatus,
                                                                               boolean runProducer, @TempDir Path reportDir) throws Exception {
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        replayCommand.stateful = true;
        Files.writeString(reportDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1", "result": "success", "contractPath": "/orders", "path": "/orders",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {"responseCode": %d, %s "body": "", "headers": [{"key": "Location", "value": "old-order-1"}]}
                }
                """.formatted(savedStatus, "legacy".equals(savedWireStatus) ? "" : "\"wireResponseCode\": " + savedWireStatus + ","));
        String target = writeStatefulTarget(reportDir);
        CatsResponse liveProducer = CatsResponse.builder().responseCode(201).body("")
                .headers(List.of(new KeyValuePair<>("Location", "fresh-order"))).build();

        Assertions.assertThat(replayStatefulTarget(target, liveProducer)).containsExactlyElementsOf(runProducer
                ? List.of("http://localhost:8080/orders", "http://localhost:8080/orders/fresh-order")
                : List.of("http://localhost:8080/orders/old-order-1"));
    }

    private static String writeStatefulTarget(Path reportDir) throws IOException {
        return Files.writeString(reportDir.resolve("Test2.json"), """
                {
                  "testId": "Test 2", "result": "error", "contractPath": "/orders/{id}", "path": "/orders/old-order-1",
                  "request": {"httpMethod": "GET", "url": "http://localhost:8080/orders/old-order-1", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 500, "wireResponseCode": 200, "statusMappedFrom": "result.providerCode",
                               "body": "{\\"result\\":{\\"providerCode\\":500}}"},
                  "requestProvenance": {"runtimeCorrelations": [{"sourceMethod": "POST", "sourcePath": "/orders",
                    "sourceLocation": "response.header.Location", "target": {"location": "PATH", "name": "id"},
                    "value": "old-order-1"}]}
                }
                """).toString();
    }

    private void assertRejectedProducerKeepsTheOriginalId(String target) throws Exception {
        for (int wireStatus : List.of(401, 403, 404, 500)) {
            CatsResponse rejected = CatsResponse.builder().responseCode(wireStatus)
                    .body("{\"result\":{\"providerCode\":200}}")
                    .headers(List.of(new KeyValuePair<>("Location", "failed-order"))).build();
            Assertions.assertThat(replayStatefulTarget(target, rejected).getLast()).endsWith("/old-order-1");
        }
    }

    @Test
    void shouldExportOnlyConclusiveReplaysSoLiveRequestsAreNeverPairedWithHistoricalResponses(@TempDir Path reportDir) throws Exception {
        Files.writeString(reportDir.resolve("Test1.json"), """
                {
                  "testId": "Test 1", "result": "error", "resultReason": "Unexpected response code: 500",
                  "request": {"httpMethod": "POST", "url": "http://localhost:8080/orders", "headers": [], "payload": "{}"},
                  "response": {"responseCode": 500, "wireResponseCode": 200, "statusMappedFrom": "status", "jsonBody": {"status": "404"}}
                }
                """);
        Mockito.when(replayCommand.authArguments.getDynamicVariablesContext()).thenReturn(Map.of());
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{\"other\":1}").build());
        ReflectionTestUtils.setField(replayCommand, "outputReportFolder", reportDir.resolve("out").toString());

        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase",
                reportDir.resolve("Test1.json").toString(), new ReplayCommand.ReplayStats());

        Mockito.verify(testCaseListener, Mockito.never()).writeIndividualTestCase(Mockito.any());

        CatsResponse liveVendorCode = CatsResponse.builder().responseCode(200).body("{\"status\":\"404\"}").build();
        Mockito.when(serviceCaller.callService(Mockito.any(), Mockito.anySet())).thenReturn(liveVendorCode);
        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase",
                reportDir.resolve("Test1.json").toString(), new ReplayCommand.ReplayStats());

        ArgumentCaptor<CatsTestCase> exported = ArgumentCaptor.forClass(CatsTestCase.class);
        Mockito.verify(testCaseListener).writeIndividualTestCase(exported.capture());
        CatsResponse exportedResponse = exported.getValue().getResponse();
        Assertions.assertThat(exportedResponse.getResponseCode()).isEqualTo(500);
        Assertions.assertThat(exportedResponse.effectiveWireResponseCode()).isEqualTo(200);
        Assertions.assertThat(exportedResponse.getBody()).isEqualTo("{\"status\":\"404\"}");
    }

    private List<String> replayStatefulTarget(String targetFile, CatsResponse producerResponse) throws Exception {
        List<String> requestedUrls = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            CatsRequest req = inv.getArgument(0);
            requestedUrls.add(req.getUrl());
            return "POST".equalsIgnoreCase(req.getHttpMethod()) ? producerResponse
                    : CatsResponse.builder().responseCode(200).body("{}").build();
        }).when(serviceCaller).callService(Mockito.any(), Mockito.anySet());
        ReflectionTestUtils.invokeMethod(replayCommand, "executeTestCase", targetFile, new ReplayCommand.ReplayStats());
        return requestedUrls;
    }

    private static MultipartEncoder.Result binaryMultipartBody() {
        return MultipartEncoder.encode("{\"file\":\"cats_file:src/test/resources/multipart/all-bytes.bin\"}", true,
                Map.of(), _ -> false);
    }

    private Path writeBinaryTestCase(MultipartEncoder.Result encoded) throws IOException {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setResult("success");
        testCase.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/upload")
                .headers(List.of(new KeyValuePair<>("Content-Type", encoded.contentType())))
                .payload(encoded.summary())
                .encodedBody(Base64.getEncoder().encodeToString(encoded.body())).build());
        Path file = tempDir.resolve("binary-body.json");
        Files.writeString(file, JsonUtils.GSON.toJson(testCase));
        return file;
    }

    @Test
    void shouldSubstituteXmlAndMultipartFieldsWithCommentsCdataAndSelfClosingTags() {
        ReplayBodySubstitution xmlSub = new ReplayBodySubstitution("order#id", "old-1");
        String xml = "<?xml version=\"1.0\"?><!-- <id>old-1</id> --><order><meta flag=\"1\"/><note><![CDATA[old-1]]></note><id>old-1</id></order>";
        Assertions.assertThat(xmlSub.replace(xml, "new-2"))
                .isEqualTo("<?xml version=\"1.0\"?><!-- <id>old-1</id> --><order><meta flag=\"1\"/><note><![CDATA[old-1]]></note><id>new-2</id></order>");

        ReplayBodySubstitution attrSub = new ReplayBodySubstitution("order#item#id", "old-1");
        Assertions.assertThat(attrSub.replace("<order><item id=\"old-1\"/></order>", "new-2"))
                .isEqualTo("<order><item id=\"new-2\"/></order>");

        ReplayBodySubstitution multipartSub = new ReplayBodySubstitution("id", "old-1");
        String multipart = "--b\r\nContent-Disposition: form-data; name=\"id\"\r\n\r\nold-1\r\n--b--\r\n";
        String encoded = Base64.getEncoder().encodeToString(multipart.getBytes(StandardCharsets.ISO_8859_1));
        String replaced = new String(Base64.getDecoder().decode(multipartSub.replaceInMultipart(encoded, "new-2")), StandardCharsets.ISO_8859_1);
        Assertions.assertThat(replaced)
                .isEqualTo("--b\r\nContent-Disposition: form-data; name=\"id\"\r\n\r\nnew-2\r\n--b--\r\n");
    }
}
