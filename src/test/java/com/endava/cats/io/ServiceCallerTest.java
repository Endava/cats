package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.ExecutionCancellation;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.generator.format.api.ValidDataFormat;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.util.MultipartEncoder;
import com.endava.cats.io.util.MultipartMutation;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.NoMediaType;
import com.endava.cats.model.QueryParameterSerialization;
import com.endava.cats.model.RedirectStopReason;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ContentTypeUtils;
import com.endava.cats.util.HttpHeaders;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.RateLimiter;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.endava.cats.logging.PrettyLogger;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.parser.OpenAPIParser;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.core.models.ParseOptions;
import jakarta.inject.Inject;
import javax.net.ssl.SSLHandshakeException;
import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Key;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

@QuarkusTest
class ServiceCallerTest {
    private void initializeParserProbeClient() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e+", "-0.0", "2.2250738585072012e-308", "1e10000"})
    void shouldPutExactNumericParserTokensOnTheWire(String token) {
        initializeParserProbeClient();
        String payload = "{\"amount\":" + token + "}";
        serviceCaller.call(ServiceData.builder().relativePath("/pets").httpMethod(HttpMethod.POST).headers(Set.of())
                .contentType("application/json").payload(payload).replaceRefData(false).validJson(false)
                .mutationTarget(RequestTarget.body("amount")).build());

        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets")).withRequestBody(WireMock.equalTo(payload)));
    }

    @Test
    void shouldPutDeepJsonOnTheWireWithoutLocalNormalization() {
        initializeParserProbeClient();
        String payload = "[".repeat(1024) + "0" + "]".repeat(1024);
        serviceCaller.call(ServiceData.builder().relativePath("/pets").httpMethod(HttpMethod.POST).headers(Set.of())
                .contentType("application/json").payload(payload).replaceRefData(false).validJson(false)
                .mutationTarget(RequestTarget.requestBody()).build());

        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets")).withRequestBody(WireMock.equalTo(payload)));
    }

    @Test
    void shouldPutTheMutatedAuthorizationHeaderOnTheWire() {
        initializeParserProbeClient();
        serviceCaller.call(ServiceData.builder().relativePath("/pets").httpMethod(HttpMethod.POST).payload("{}")
                .headers(Set.of(CatsHeader.from("Authorization", "Basic " + "A".repeat(64) + "=", false, null)))
                .contentType("application/json").mutationTarget(RequestTarget.header("Authorization")).build());

        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets"))
                .withHeader("Authorization", WireMock.equalTo("Basic " + "A".repeat(64) + "=")));
    }
    @Test
    void shouldPreserveExplicitAuthorizationMutationAgainstBasicAuth() {
        ServiceData data = ServiceData.builder().relativePath("/pets").httpMethod(HttpMethod.POST).contentType("application/json")
                .headers(Set.of(CatsHeader.from("authorization", "Basic malformed=", false, null)))
                .mutationTarget(RequestTarget.header("Authorization")).build();

        Assertions.assertThat(serviceCaller.buildHeaders(data)).filteredOn(header -> header.getKey().equalsIgnoreCase("Authorization"))
                .extracting(KeyValuePair::getValue).containsExactly("Basic malformed=");
    }

    @Test
    void shouldNotRestoreSkippedBasicAuthentication() {
        ServiceData data = ServiceData.builder().relativePath("/pets").httpMethod(HttpMethod.POST).contentType("application/json")
                .headers(Set.of()).skippedHeaders(Set.of("authorization")).build();

        Assertions.assertThat(serviceCaller.buildHeaders(data)).noneMatch(header -> header.getKey().equalsIgnoreCase("Authorization"));
    }

    @Test
    void shouldPreserveExplicitWfcAuthenticationMutation() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", new File("src/test/resources/wfc-static-auth.yml"));
        ServiceData data = ServiceData.builder().relativePath("/wfc-static").httpMethod(HttpMethod.POST).contentType("application/json")
                .headers(Set.of(CatsHeader.from("X-Session-Token", "mutated", false, null)))
                .mutationTarget(RequestTarget.header("x-session-token")).build();

        Assertions.assertThat(serviceCaller.buildHeaders(data)).filteredOn(header -> "X-Session-Token".equalsIgnoreCase(header.getKey()))
                .extracting(KeyValuePair::getValue).containsExactly("mutated");
    }

    private static final Path MULTIPART_FIXTURE = Path.of("src/test/resources/multipart/all-bytes.bin");

    public static WireMockServer wireMockServer;
    @Inject
    AuthArguments authArguments;
    @Inject
    ApiArguments apiArguments;
    @Inject
    ProcessingArguments processingArguments;
    @Inject
    ReportingArguments reportingArguments;
    @Inject
    FilterArguments filterArguments;
    @Inject
    ValidDataFormat validDataFormat;
    @Inject
    CatsGlobalContext catsGlobalContext;
    FilesArguments filesArguments;
    WfcAuthProvider wfcAuthProvider;
    TestCaseListener testCaseListener;
    private ServiceCaller serviceCaller;
    private RuntimeResourcePool runtimeResourcePool;

    @BeforeAll
    static void setup() {
        wireMockServer = new WireMockServer(new WireMockConfiguration().dynamicPort().dynamicHttpsPort());
        wireMockServer.start();
        wireMockServer.stubFor(WireMock.get("/not-json").willReturn(WireMock.ok("<html>test</html>")));
        wireMockServer.stubFor(WireMock.get("/secure").willReturn(WireMock.ok("{}")));
        wireMockServer.stubFor(WireMock.get("/large-response").willReturn(WireMock.aResponse().withStatus(200)
                .withHeader("Content-Length", "100").withBody("x".repeat(100))));
        wireMockServer.stubFor(WireMock.get("/slow-response").willReturn(WireMock.ok("{}").withFixedDelay(1500)));
        wireMockServer.stubFor(WireMock.post("/pets").willReturn(WireMock.ok("{'result':'OK'}")));
        wireMockServer.stubFor(WireMock.post("/customers")
                .willReturn(WireMock.created().withBody("{\"id\":\"customer-42\"}")));
        wireMockServer.stubFor(WireMock.get("/customers/customer-42")
                .willReturn(WireMock.okJson("{\"id\":\"customer-42\"}")));
        wireMockServer.stubFor(WireMock.put("/pets").willReturn(WireMock.aResponse().withBody("{'result':'OK'}")));
        wireMockServer.stubFor(WireMock.get("/pets/1").willReturn(WireMock.aResponse().withBody("{'pet':'pet'}")));
        wireMockServer.stubFor(WireMock.get("/pets/1?limit=2").willReturn(WireMock.aResponse().withBody("{'pet':'pet'}")));
        wireMockServer.stubFor(WireMock.get("/pets/999?id=1").willReturn(WireMock.aResponse().withBody("{'pet':'pet'}")));
        wireMockServer.stubFor(WireMock.get("/pets/fault/reset").willReturn(WireMock.aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        wireMockServer.stubFor(WireMock.get("/pets/fault/empty").willReturn(WireMock.aResponse().withFault(Fault.EMPTY_RESPONSE)));
        wireMockServer.stubFor(WireMock.get("/pets/fault/malformed").willReturn(WireMock.aResponse().withFault(Fault.MALFORMED_RESPONSE_CHUNK)));
        wireMockServer.stubFor(WireMock.get("/pets/fault/random").willReturn(WireMock.aResponse().withFault(Fault.RANDOM_DATA_THEN_CLOSE)));

        wireMockServer.stubFor(WireMock.delete("/pets/1").willReturn(WireMock.aResponse()));
        wireMockServer.stubFor(WireMock.head(WireMock.urlEqualTo("/pets/1")).willReturn(WireMock.aResponse()));
        wireMockServer.stubFor(WireMock.trace(WireMock.urlEqualTo("/pets/1")).willReturn(WireMock.aResponse()));
        wireMockServer.stubFor(WireMock.patch(WireMock.urlEqualTo("/pets")).willReturn(WireMock.aResponse()));
        wireMockServer.stubFor(WireMock.post("/wfc-login").willReturn(WireMock.okJson("{\"accessToken\":\"wfc-token\"}")));
        wireMockServer.stubFor(WireMock.post("/wfc-cookie-login").willReturn(WireMock.ok("{}").withHeader("Set-Cookie", "SESSION=wfc-session; Path=/; HttpOnly")));
        wireMockServer.stubFor(WireMock.post("/wfc-query-login").willReturn(WireMock.okJson("{\"accessToken\":\"query-token\"}")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlPathEqualTo("/wfc-static")).withHeader("X-Session-Token", WireMock.equalTo("static-secret"))
                .willReturn(WireMock.ok("{}")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlPathEqualTo("/wfc-token")).withHeader("Authorization", WireMock.equalTo("Bearer wfc-token"))
                .willReturn(WireMock.ok("{}")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlPathEqualTo("/wfc-cookie")).withHeader("Cookie", WireMock.containing("SESSION=wfc-session"))
                .willReturn(WireMock.ok("{}")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlPathEqualTo("/wfc-query")).withQueryParam("access_token", WireMock.equalTo("query-token"))
                .willReturn(WireMock.ok("{}")));
    }

    @AfterAll
    static void clean() {
        wireMockServer.stop();
    }

    @BeforeEach
    void setupEach() throws Exception {
        filesArguments = new FilesArguments();
        wfcAuthProvider = new WfcAuthProvider(authArguments, apiArguments);
        testCaseListener = Mockito.mock(TestCaseListener.class);
        runtimeResourcePool = new RuntimeResourcePool(processingArguments, filesArguments);
        serviceCaller = new ServiceCaller(testCaseListener, filesArguments, authArguments, apiArguments, processingArguments,
                reportingArguments, wfcAuthProvider, runtimeResourcePool, filterArguments,
                new SessionHealthMonitor(wfcAuthProvider), new AccessOutcomeLedger());
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:" + wireMockServer.port());
        ReflectionTestUtils.setField(authArguments, "basicAuth", "user:password");
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", null);
        ReflectionTestUtils.setField(authArguments, "wfcAuthName", null);
        ReflectionTestUtils.setField(filesArguments, "refDataFile", new File("src/test/resources/refFields.yml"));
        ReflectionTestUtils.setField(filesArguments, "headersFile", new File("src/test/resources/headers.yml"));
        ReflectionTestUtils.setField(filesArguments, "queryFile", new File("src/test/resources/queryParamsEmpty.yml"));
        ReflectionTestUtils.setField(filesArguments, "params", List.of("gid:1", "test:2"));
        ReflectionTestUtils.setField(authArguments, "sslKeystore", null);
        ReflectionTestUtils.setField(authArguments, "sslKeystorePwd", null);
        ReflectionTestUtils.setField(authArguments, "sslKeyPwd", null);
        ReflectionTestUtils.setField(authArguments, "insecure", false);
        ReflectionTestUtils.setField(authArguments, "proxyHost", null);
        ReflectionTestUtils.setField(authArguments, "proxyPort", 0);
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", false);
        ReflectionTestUtils.setField(apiArguments, "connectionTimeout", 10);
        ReflectionTestUtils.setField(apiArguments, "readTimeout", 10);
        ReflectionTestUtils.setField(apiArguments, "writeTimeout", 10);
        ReflectionTestUtils.setField(apiArguments, "callTimeout", 20);
        ReflectionTestUtils.setField(apiArguments, "maxResponseBytes", 10485760L);
        ReflectionTestUtils.setField(apiArguments, "maxRequestsPerMinute", 10000);
        ReflectionTestUtils.setField(apiArguments, "maxRateLimitRetries", 3);
        ReflectionTestUtils.setField(apiArguments, "maxRetryAfterInSec", 30);
        ReflectionTestUtils.setField(reportingArguments, "showSecrets", false);
        ReflectionTestUtils.setField(reportingArguments, "maskHeaders", null);
        reportingArguments.resetSensitiveData();

        filesArguments.loadHeaders();
        filesArguments.loadRefData();
        filesArguments.loadURLParams();
        filesArguments.loadQueryParams();
    }

    @Test
    void shouldReuseSuccessfulResourceInTheNextRequest() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        CatsResponse createResponse = serviceCaller.call(ServiceData.builder().relativePath("/customers")
                .headers(Set.of()).payload("{\"name\":\"generated\"}").httpMethod(HttpMethod.POST)
                .contentType("application/json").build());
        CatsResponse getResponse = serviceCaller.call(ServiceData.builder().relativePath("/customers/{customerId}")
                .headers(Set.of()).payload("{\"customerId\":\"generated\"}").httpMethod(HttpMethod.GET)
                .contentType("application/json").build());

        Assertions.assertThat(createResponse.getResponseCode()).isEqualTo(201);
        Assertions.assertThat(getResponse.getResponseCode()).isEqualTo(200);
        wireMockServer.verify(WireMock.getRequestedFor(WireMock.urlEqualTo("/customers/customer-42")));
    }

    @Test
    void shouldApplySuccessfulRequestBaselineBeforeCallingTheService() {
        RuntimeResourcePool resourcePool = Mockito.mock(RuntimeResourcePool.class);
        String baseline = "{\"field\":\"baseline\",\"name\":\"accepted\",\"baselineOnly\":\"accepted\"}";
        Mockito.when(resourcePool.applySuccessfulRequestBaseline(Mockito.any())).thenReturn(baseline);
        Mockito.when(resourcePool.enrich(Mockito.any(), Mockito.anyString())).thenAnswer(invocation ->
                new RuntimeResourcePool.ResolvedRequest(invocation.getArgument(1), null, List.of()));
        ServiceCaller caller = new ServiceCaller(testCaseListener, filesArguments, authArguments,
                apiArguments, processingArguments, reportingArguments, wfcAuthProvider, resourcePool, filterArguments,
                new SessionHealthMonitor(wfcAuthProvider), new AccessOutcomeLedger());
        caller.initRateLimiter();
        caller.initHttpClient();

        caller.call(ServiceData.builder().relativePath("/pets").headers(Set.of())
                .payload("{\"baselineOnly\":\"generated\"}").originalPayload("{\"baselineOnly\":\"generated\"}")
                .httpMethod(HttpMethod.POST).contentType("application/json").build());

        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets"))
                .withRequestBody(WireMock.equalToJson("{\"field\":\"newValue\",\"baselineOnly\":\"accepted\"}")));
    }

    @Test
    void shouldApplyResolvedResponseHeaderBeforeCallingTheService() {
        RuntimeResourcePool resourcePool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(resourcePool.applySuccessfulRequestBaseline(Mockito.any())).thenAnswer(invocation ->
                ((ServiceData) invocation.getArgument(0)).getPayload());
        Mockito.when(resourcePool.enrich(Mockito.any(), Mockito.anyString())).thenAnswer(invocation ->
                new RuntimeResourcePool.ResolvedRequest(invocation.getArgument(1), null, List.of()));
        Mockito.when(resourcePool.enrichHeaders(Mockito.any(), Mockito.anyList(), Mockito.any())).thenReturn(
                new RuntimeResourcePool.ResolvedHeaders(List.of(new KeyValuePair<>("If-Match", "\"version-7\"")), List.of()));
        ServiceCaller caller = new ServiceCaller(testCaseListener, filesArguments, authArguments,
                apiArguments, processingArguments, reportingArguments, wfcAuthProvider, resourcePool, filterArguments,
                new SessionHealthMonitor(wfcAuthProvider), new AccessOutcomeLedger());
        caller.initRateLimiter();
        caller.initHttpClient();

        caller.call(ServiceData.builder().relativePath("/pets")
                .headers(Set.of(CatsHeader.builder().name("If-Match").value("generated").build()))
                .payload("{}").originalPayload("{}").httpMethod(HttpMethod.POST)
                .contentType("application/json").build());

        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets"))
                .withHeader("If-Match", WireMock.equalTo("\"version-7\"")));
    }

    @Test
    void shouldKeepTheServiceResponseWhenRuntimeResourceProcessingFails() {
        RuntimeResourcePool failingPool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(failingPool.enrich(Mockito.any(), Mockito.anyString()))
                .thenThrow(new IllegalArgumentException("enrichment failed"));
        Mockito.doThrow(new IllegalStateException("observation failed"))
                .when(failingPool).observe(Mockito.any(), Mockito.any(CatsRequest.class), Mockito.any(CatsResponse.class),
                        Mockito.any(RuntimeResourcePool.ResolvedRequest.class));
        ServiceCaller caller = new ServiceCaller(testCaseListener, filesArguments, authArguments,
                apiArguments, processingArguments, reportingArguments, wfcAuthProvider, failingPool, filterArguments,
                new SessionHealthMonitor(wfcAuthProvider), new AccessOutcomeLedger());
        caller.initRateLimiter();
        caller.initHttpClient();

        CatsResponse response = caller.call(ServiceData.builder().relativePath("/pets/{id}")
                .headers(Set.of()).payload("{\"id\":\"1\"}").httpMethod(HttpMethod.GET)
                .contentType("application/json").build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        Mockito.verify(failingPool).observe(Mockito.any(), Mockito.any(CatsRequest.class), Mockito.same(response),
                Mockito.any(RuntimeResourcePool.ResolvedRequest.class));
    }

    @Test
    void shouldReportWhetherCredentialsWereSentIntactToTheSessionHealthMonitor() {
        SessionHealthMonitor monitor = Mockito.mock(SessionHealthMonitor.class);
        WfcAuthProvider queryAuthProvider = Mockito.mock(WfcAuthProvider.class);
        Mockito.when(queryAuthProvider.getAuthenticationQueryParamNames()).thenReturn(Set.of("access_token"));
        Mockito.when(queryAuthProvider.applyQueryParams(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        ServiceCaller caller = new ServiceCaller(testCaseListener, filesArguments, authArguments, apiArguments,
                processingArguments, reportingArguments, queryAuthProvider, runtimeResourcePool, filterArguments, monitor, new AccessOutcomeLedger());
        caller.initRateLimiter();
        caller.initHttpClient();

        caller.call(secureRequest().build());
        caller.call(secureRequest().skippedHeaders(Set.of("Authorization")).build());
        caller.call(secureRequest().mutationTarget(RequestTarget.header("Authorization")).build());
        caller.call(secureRequest().mutationTarget(RequestTarget.httpMethod()).build());
        caller.call(secureRequest().mutationTarget(RequestTarget.path("id")).build());
        caller.call(secureRequest().addUserHeaders(false).build());
        caller.call(secureRequest().mutationTarget(RequestTarget.query("access_token")).build());
        caller.call(secureRequest().mutationTarget(RequestTarget.header("X-Trace"))
                .mutationTarget(RequestTarget.query("limit")).mutationTarget(RequestTarget.body("name")).build());

        ArgumentCaptor<Boolean> intact = ArgumentCaptor.forClass(Boolean.class);
        Mockito.verify(monitor, Mockito.times(8)).recordOutcome(Mockito.eq("/secure"), Mockito.eq(HttpMethod.GET),
                Mockito.eq(200), intact.capture());
        Assertions.assertThat(intact.getAllValues()).containsExactly(true, false, false, false, false, false, false, true);
    }

    private ServiceData.ServiceDataBuilder secureRequest() {
        return ServiceData.builder().relativePath("/secure").headers(Set.of()).payload("{}")
                .httpMethod(HttpMethod.GET).contentType("application/json");
    }

    @Test
    void shouldSetRateLimiter() {
        ReflectionTestUtils.setField(apiArguments, "maxRequestsPerMinute", 30);
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        long t0 = System.currentTimeMillis();
        serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}").httpMethod(HttpMethod.HEAD)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());
        serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}").httpMethod(HttpMethod.HEAD)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());
        serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}").httpMethod(HttpMethod.HEAD)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());
        long t1 = System.currentTimeMillis();

        Assertions.assertThat(t1 - t0).isGreaterThan(3900);
    }

    @Test
    void shouldNotSetRateLimiter() {
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        long t0 = System.currentTimeMillis();
        serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}").httpMethod(HttpMethod.HEAD)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());
        serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}").httpMethod(HttpMethod.HEAD)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());

        long t1 = System.currentTimeMillis();

        Assertions.assertThat(t1 - t0).isLessThan(1000);
    }

    @Test
    void givenAServer_whenDoingADeleteCall_thenProperDetailsAreBeingReturned() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}").httpMethod(HttpMethod.DELETE)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json")
                .mutationTarget(RequestTarget.path("id")).build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).isEmpty();
        Mockito.verify(testCaseListener).addMutationTargets(List.of(RequestTarget.path("id")));
        Mockito.verify(testCaseListener).recordRequestAttempt();
    }

    @Test
    void shouldSendUrlFormEncoded() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets").payload("{\"id\":\"1\",\"test\":2}").httpMethod(HttpMethod.POST)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/x-www-form-urlencoded").build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).contains("OK");
        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets"))
                .withHeader("Content-Type", WireMock.matching("application/x-www-form-urlencoded.*"))
                .withRequestBody(WireMock.equalTo("test=2&id=1")));
    }

    @Test
    void shouldDecodeJsonStringWhenSendingPlainText() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        serviceCaller.call(ServiceData.builder().relativePath("/pets").payload("\"hello\\n\\\"cats\\\"\"").httpMethod(HttpMethod.POST)
                .headers(Collections.emptySet()).contentType("text/plain; charset=utf-8").build());

        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets"))
                .withHeader("Content-Type", WireMock.matching("text/plain.*"))
                .withRequestBody(WireMock.equalTo("hello\n\"cats\"")));
    }

    @Test
    void shouldPreserveRawInvalidPlainTextPayload() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        serviceCaller.call(ServiceData.builder().relativePath("/pets").payload("raw \" text").httpMethod(HttpMethod.POST)
                .headers(Collections.emptySet()).contentType("text/plain").validJson(false).build());

        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets"))
                .withRequestBody(WireMock.equalTo("raw \" text")));
    }

    @Test
    void shouldEncodeJsonArrayAsNdjson() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        serviceCaller.call(ServiceData.builder().relativePath("/pets").payload("[{\"id\":1},{\"id\":2}]").httpMethod(HttpMethod.POST)
                .headers(Collections.emptySet()).contentType("application/x-ndjson").build());

        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets"))
                .withHeader("Content-Type", WireMock.matching("application/x-ndjson.*"))
                .withRequestBody(WireMock.equalTo("{\"id\":1}\n{\"id\":2}\n")));
    }

    @Test
    void shouldNotReturnJson() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/not-json").httpMethod(HttpMethod.GET)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).contains("html");
        Assertions.assertThat(catsResponse.getJsonBody().toString()).contains("notAJson");
    }

    @ParameterizedTest
    @CsvSource({"/pets/fault/reset,958,connection reset", "/pets/fault/malformed,957,protocol exception", "/pets/fault/random,952,empty reply from server", "/pets/fault/empty,952,empty reply from server"})
    void shouldHandleIOExceptions(String path, String responseCode, String expectedBody) {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath(path).httpMethod(HttpMethod.GET)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo(responseCode);
        Assertions.assertThat(catsResponse.getBody()).contains(expectedBody);
        Assertions.assertThat(catsResponse.getJsonBody().toString()).contains("notAJson");
    }

    @Test
    void shouldDiscardRuntimeCorrelationStateAfterIoFailure() {
        RuntimeResourcePool resourcePool = Mockito.mock(RuntimeResourcePool.class);
        RuntimeResourcePool.ResolvedRequest resolved =
                new RuntimeResourcePool.ResolvedRequest("{}", null, List.of());
        Mockito.when(resourcePool.applySuccessfulRequestBaseline(Mockito.any())).thenReturn("{}");
        Mockito.when(resourcePool.enrich(Mockito.any(), Mockito.anyString())).thenReturn(resolved);
        ServiceCaller caller = new ServiceCaller(testCaseListener, filesArguments, authArguments,
                apiArguments, processingArguments, reportingArguments, wfcAuthProvider, resourcePool, filterArguments,
                new SessionHealthMonitor(wfcAuthProvider), new AccessOutcomeLedger());
        caller.initHttpClient();
        caller.initRateLimiter();

        caller.call(ServiceData.builder().relativePath("/pets/fault/reset").payload("{}").headers(Set.of())
                .httpMethod(HttpMethod.GET).contentType("application/json").build());

        Mockito.verify(resourcePool).discard(Mockito.same(resolved));
    }

    @Test
    void shouldCancelAResponseBodyReadAfterTheDispatcherHasReleasedTheCall() throws Exception {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/pets/slow-cancel"))
                .willReturn(WireMock.okJson("{\"id\":12345}").withChunkedDribbleDelay(5, 15_000)));

        CountDownLatch readingBody = new CountDownLatch(1);
        serviceCaller.okHttpClient = serviceCaller.okHttpClient.newBuilder().eventListener(new EventListener() {
            @Override
            public void responseBodyStart(Call call) {
                readingBody.countDown();
            }
        }).build();
        ExecutionCancellation cancellation = new ExecutionCancellation();
        Thread canceller = Thread.ofVirtual().start(() -> cancelAfterBodyStarts(readingBody, cancellation));
        try {
            cancellation.run(() -> {
                ServiceData request = ServiceData.builder().relativePath("/pets/slow-cancel").payload("{}").headers(Set.of())
                        .httpMethod(HttpMethod.GET).contentType("application/json").build();
                Assertions.assertThatThrownBy(() -> serviceCaller.call(request))
                        .isInstanceOf(CatsExecutionCancelledException.class);
                Assertions.assertThat(ExecutionCancellation.finish()).isTrue();
            });
            Assertions.assertThat(readingBody.getCount()).isZero();
        } finally {
            Thread.interrupted();
            canceller.join(5_000);
        }
    }

    private static void cancelAfterBodyStarts(CountDownLatch readingBody, ExecutionCancellation cancellation) {
        try {
            if (readingBody.await(8, TimeUnit.SECONDS)) {
                cancellation.request();
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void shouldRejectUrlFormEncodingFailure() {
        ServiceData serviceData = ServiceData.builder().relativePath("/pets").payload("{'id':1}").httpMethod(HttpMethod.POST)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build()))
                .contentType("application/x-www-form-urlencoded").build();
        Assertions.assertThatThrownBy(() -> serviceCaller.call(serviceData))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("application/x-www-form-urlencoded");
    }

    @Test
    void shouldPreserveIntentionallyInvalidUrlFormPayload() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets").payload("{'id':1}").httpMethod(HttpMethod.POST)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build()))
                .contentType("application/x-www-form-urlencoded").validJson(false).build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/pets"))
                .withRequestBody(WireMock.equalTo("{'id':1}")));
    }

    @Test
    void shouldRejectUnsupportedRequestContentType() {
        ServiceData serviceData = ServiceData.builder().relativePath("/pets").payload("{\"id\":1}").httpMethod(HttpMethod.POST)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build()))
                .contentType("application/cbor").build();
        Assertions.assertThatThrownBy(() -> serviceCaller.call(serviceData))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported request Content-Type", "application/cbor");
    }

    @Test
    void shouldSendMultipartBodyByteExact() throws IOException {
        byte[] fixture = Files.readAllBytes(MULTIPART_FIXTURE);
        wireMockServer.stubFor(WireMock.post("/multipart-exact").willReturn(WireMock.ok("{}")));
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        CatsResponse response = serviceCaller.call(ServiceData.builder().relativePath("/multipart-exact")
                .headers(Set.of()).httpMethod(HttpMethod.POST).contentType("multipart/form-data")
                .payload("{\"file\":\"cats_file:src/test/resources/multipart/all-bytes.bin\",\"evidenceType\":\"OTHER\"}")
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        LoggedRequest received = lastRequestTo("/multipart-exact");
        Assertions.assertThat(received.getHeader("Content-Type")).startsWith("multipart/form-data; boundary=");
        Assertions.assertThat(indexOf(received.getBody(), fixture)).isNotNegative();
    }

    @Test
    void shouldRecordEncodedMultipartBodyAndSummaryInTheRequest() {
        wireMockServer.stubFor(WireMock.post("/multipart-recorded").willReturn(WireMock.ok("{}")));
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        serviceCaller.call(ServiceData.builder().relativePath("/multipart-recorded")
                .headers(Set.of()).httpMethod(HttpMethod.POST).contentType("multipart/form-data")
                .payload("{\"file\":\"cats_file:src/test/resources/multipart/all-bytes.bin\",\"evidenceType\":\"OTHER\"}")
                .build());

        ArgumentCaptor<CatsRequest> request = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(testCaseListener).addRequest(request.capture());
        Assertions.assertThat(Base64.getDecoder().decode(request.getValue().getEncodedBody()))
                .isEqualTo(lastRequestTo("/multipart-recorded").getBody());
        Assertions.assertThat(request.getValue().getPayload()).contains("size=256");
    }

    @Test
    void shouldReplaceGeneratedMultipartFileValueWithReferenceData() throws IOException {
        byte[] fixture = Files.readAllBytes(MULTIPART_FIXTURE);
        wireMockServer.stubFor(WireMock.post("/multipart-refdata").willReturn(WireMock.ok("{}")));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/multipart-refdata",
                Map.of("file", "cats_file:src/test/resources/multipart/all-bytes.bin")));
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        serviceCaller.call(ServiceData.builder().relativePath("/multipart-refdata").contractPath("/multipart-refdata")
                .headers(Set.of()).httpMethod(HttpMethod.POST).contentType("multipart/form-data")
                .payload("{\"file\":\"Zm9v\",\"evidenceType\":\"OTHER\"}").build());

        Assertions.assertThat(indexOf(lastRequestTo("/multipart-refdata").getBody(), fixture)).isNotNegative();
    }

    @Test
    void shouldPreserveFuzzedMultipartFileValueInsteadOfMergingIntoCatsFileRefData() {
        String fuzzedFileValue = "＇﹤＜＞＂¥abcd";
        wireMockServer.stubFor(WireMock.post("/multipart-fuzzed-file").willReturn(WireMock.ok("{}")));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/multipart-fuzzed-file",
                Map.of("file", "cats_file:src/test/resources/multipart/all-bytes.bin",
                        "evidenceType", "INVOICE")));
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/multipart-fuzzed-file")
                .contractPath("/multipart-fuzzed-file")
                .headers(Set.of())
                .httpMethod(HttpMethod.POST)
                .contentType("multipart/form-data")
                .requestPropertyTypes(Map.of("file", new Schema<>().type("string").format("binary")))
                .mutationTargets(List.of(RequestTarget.body("file")))
                .payload("{\"file\":\"" + fuzzedFileValue + "\",\"evidenceType\":\"OTHER\"}")
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        byte[] body = lastRequestTo("/multipart-fuzzed-file").getBody();
        Assertions.assertThat(indexOf(body, fuzzedFileValue.getBytes(StandardCharsets.UTF_8))).isNotNegative();
        Assertions.assertThat(new String(body, StandardCharsets.UTF_8))
                .contains("INVOICE")
                .doesNotContain("cats_file:");
    }

    @Test
    void shouldNotRecordEncodedBodyForJsonRequests() {
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        serviceCaller.call(ServiceData.builder().relativePath("/pets").headers(Set.of()).httpMethod(HttpMethod.POST)
                .contentType("application/json").payload("{\"id\":1}").build());

        ArgumentCaptor<CatsRequest> request = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(testCaseListener).addRequest(request.capture());
        Assertions.assertThat(request.getValue().getEncodedBody()).isNull();
        Assertions.assertThat(new String(lastRequestTo("/pets").getBody(), StandardCharsets.UTF_8))
                .isEqualTo(request.getValue().getPayload());
    }

    @Test
    void shouldSendRecordedEncodedBodyByteExactWhenReplaying() throws IOException {
        MultipartEncoder.Result encoded = MultipartEncoder.encode(
                "{\"file\":\"cats_file:src/test/resources/multipart/all-bytes.bin\"}", true, Map.of(), _ -> false);
        wireMockServer.stubFor(WireMock.post("/multipart-replay").willReturn(WireMock.ok("{}")));
        CatsRequest recorded = CatsRequest.builder().httpMethod("POST")
                .url("http://localhost:" + wireMockServer.port() + "/multipart-replay")
                .headers(List.of(new KeyValuePair<>("Content-Type", encoded.contentType())))
                .payload(encoded.summary()).encodedBody(Base64.getEncoder().encodeToString(encoded.body())).build();
        CatsRequest replayed = JsonUtils.GSON.fromJson(JsonUtils.GSON.toJson(recorded), CatsRequest.class);
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        CatsResponse response = serviceCaller.callService(replayed, Set.of());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        LoggedRequest received = lastRequestTo("/multipart-replay");
        Assertions.assertThat(received.getBody()).isEqualTo(encoded.body());
        Assertions.assertThat(received.getHeader("Content-Type")).isEqualTo(encoded.contentType());
    }

    @Test
    void shouldRetryUnauthenticatedWithSameBinaryBody() throws IOException {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", new File("src/test/resources/wfc-static-auth.yml"));
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/bootstrap-multipart"))
                .withHeader("X-Session-Token", WireMock.equalTo("static-secret"))
                .willReturn(WireMock.unauthorized()));
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/bootstrap-multipart"))
                .withHeader("X-Session-Token", WireMock.absent())
                .willReturn(WireMock.okJson("{\"seeded\":true}")));
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/bootstrap-multipart")
                .contractPath("/bootstrap-multipart")
                .payload("{\"file\":\"cats_file:src/test/resources/multipart/all-bytes.bin\"}")
                .httpMethod(HttpMethod.POST)
                .headers(Set.of())
                .contentType("multipart/form-data")
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        List<LoggedRequest> requests = wireMockServer.findAll(
                WireMock.postRequestedFor(WireMock.urlEqualTo("/bootstrap-multipart")));
        Assertions.assertThat(requests).hasSize(2);
        Assertions.assertThat(requests.get(0).containsHeader("X-Session-Token")).isTrue();
        Assertions.assertThat(requests.get(1).containsHeader("X-Session-Token")).isFalse();
        Assertions.assertThat(indexOf(requests.get(1).getBody(), Files.readAllBytes(MULTIPART_FIXTURE))).isNotNegative();
        Assertions.assertThat(requests.get(1).getBody()).isEqualTo(requests.get(0).getBody());
    }

    @Test
    void shouldApplyMultipartMutationAfterReferenceData() throws IOException {
        byte[] fixture = Files.readAllBytes(MULTIPART_FIXTURE);
        wireMockServer.stubFor(WireMock.post("/multipart-mutated").willReturn(WireMock.ok("{}")));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/multipart-mutated",
                Map.of("file", "cats_file:src/test/resources/multipart/all-bytes.bin")));
        MultipartMutation duplicateParts = encoded -> {
            List<MultipartEncoder.Part> doubled = new ArrayList<>(encoded.parts());
            doubled.addAll(encoded.parts());
            return new MultipartEncoder.Result(MultipartEncoder.render(encoded.boundary(), doubled),
                    encoded.contentType(), encoded.summary(), encoded.boundary(), doubled);
        };
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        serviceCaller.call(ServiceData.builder().relativePath("/multipart-mutated").contractPath("/multipart-mutated")
                .headers(Set.of()).httpMethod(HttpMethod.POST).contentType("multipart/form-data")
                .payload("{\"file\":\"Zm9v\",\"evidenceType\":\"OTHER\"}")
                .multipartMutation(duplicateParts).build());

        LoggedRequest received = lastRequestTo("/multipart-mutated");
        String boundary = received.getHeader("Content-Type").substring(received.getHeader("Content-Type").indexOf("boundary=") + 9);
        Assertions.assertThat(countOccurrences(received.getBody(), fixture)).isEqualTo(2);
        Assertions.assertThat(new String(received.getBody(), StandardCharsets.ISO_8859_1)).startsWith("--" + boundary + "\r\n");
    }

    @Test
    void shouldNotApplyMultipartMutationInRawMode() {
        wireMockServer.stubFor(WireMock.post("/multipart-raw").willReturn(WireMock.ok("{}")));
        MultipartMutation failing = _ -> {
            throw new IllegalStateException("must not be called");
        };
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        serviceCaller.call(ServiceData.builder().relativePath("/multipart-raw").headers(Set.of())
                .httpMethod(HttpMethod.POST).contentType("multipart/form-data").validJson(false)
                .payload("not-json").multipartMutation(failing).build());

        Assertions.assertThat(new String(lastRequestTo("/multipart-raw").getBody(), StandardCharsets.UTF_8)).isEqualTo("not-json");
    }

    private static int countOccurrences(byte[] source, byte[] target) {
        int count = 0;
        for (int i = 0; i <= source.length - target.length; i++) {
            if (Arrays.equals(source, i, i + target.length, target, 0, target.length)) {
                count++;
                i += target.length - 1;
            }
        }
        return count;
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "\u0000", "0", "0.0", "{\"cats\": \"cats\"}", "-1234.5"})
    void shouldSendWholeBodyPayloadsAsRawMultipartBytes(String payload) {
        wireMockServer.stubFor(WireMock.post("/multipart-whole-body").willReturn(WireMock.ok("{}")));
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        serviceCaller.call(ServiceData.builder().relativePath("/multipart-whole-body").headers(Set.of())
                .httpMethod(HttpMethod.POST).contentType("multipart/form-data").validJson(false).replaceRefData(false)
                .payload(payload).mutationTarget(RequestTarget.requestBody()).build());

        LoggedRequest received = lastRequestTo("/multipart-whole-body");
        Assertions.assertThat(received.getHeader("Content-Type")).startsWith("multipart/form-data; boundary=cats");
        Assertions.assertThat(received.getBody()).isEqualTo(payload.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void shouldSendEmptyBodyForUnmutatedEmptyMultipartJsonObject() {
        wireMockServer.stubFor(WireMock.post("/multipart-empty-obj").willReturn(WireMock.ok("{}")));
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        serviceCaller.call(ServiceData.builder().relativePath("/multipart-empty-obj").headers(Set.of())
                .httpMethod(HttpMethod.POST).contentType("multipart/form-data").validJson(true)
                .payload("{}").build());

        LoggedRequest received = lastRequestTo("/multipart-empty-obj");
        Assertions.assertThat(received.getHeader("Content-Type")).isNull();
        Assertions.assertThat(received.getBody()).isEmpty();
    }

    private static LoggedRequest lastRequestTo(String path) {
        List<LoggedRequest> requests = wireMockServer.findAll(WireMock.postRequestedFor(WireMock.urlEqualTo(path)));
        return requests.getLast();
    }

    private static int indexOf(byte[] source, byte[] target) {
        for (int i = 0; i <= source.length - target.length; i++) {
            if (Arrays.equals(source, i, i + target.length, target, 0, target.length)) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void givenAServer_whenDoingAHeadCall_thenProperDetailsAreBeingReturned() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}").httpMethod(HttpMethod.HEAD)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).isEmpty();
    }

    @Test
    void shouldStripFormUrlencodedWithCharsetOnGetWhenContentTypeNotMutated() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder()
                .relativePath("/pets/{id}")
                .payload("{\"id\":\"1\"}")
                .httpMethod(HttpMethod.GET)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build()))
                .contentType("application/x-www-form-urlencoded; charset=UTF-8")
                .build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        wireMockServer.verify(WireMock.getRequestedFor(WireMock.urlEqualTo("/pets/1"))
                .withoutHeader("Content-Type"));
    }

    @Test
    void shouldPreserveFormUrlencodedOnHeadWhenContentTypeHeaderIsMutated() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder()
                .relativePath("/pets/{id}")
                .payload("{\"id\":\"1\"}")
                .httpMethod(HttpMethod.HEAD)
                .headers(Collections.singleton(CatsHeader.builder().name("Content-Type").value("application/x-www-form-urlencoded").build()))
                .mutationTargets(List.of(RequestTarget.header("Content-Type")))
                .contentType("application/x-www-form-urlencoded")
                .build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        wireMockServer.verify(WireMock.headRequestedFor(WireMock.urlEqualTo("/pets/1"))
                .withHeader("Content-Type", WireMock.equalTo("application/x-www-form-urlencoded")));
    }

    @Test
    void givenAServer_whenDoingAPatchCall_thenProperDetailsAreBeingReturned() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets").payload("{'id':'1'}").httpMethod(HttpMethod.PATCH)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).isEmpty();
    }

    @Test
    void givenAServer_whenDoingATraceCall_thenProperDetailsAreBeingReturned() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}").httpMethod(HttpMethod.TRACE)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).isEmpty();

    }

    @Test
    void givenAServer_whenDoingAPostCall_thenProperDetailsAreBeingReturned() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets").payload("{'field':'oldValue'}").httpMethod(HttpMethod.POST)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).isEqualTo("{'result':'OK'}");
    }

    @Test
    void givenAServer_whenDoingAPostCallAndServerUnavailable_thenProperDetailsAreBeingReturned() {
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:111");

        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        ServiceData data = ServiceData.builder().relativePath("/pets").payload("{'field':'oldValue'}").httpMethod(HttpMethod.POST)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build();
        CatsResponse response = serviceCaller.call(data);
        Assertions.assertThat(response.getResponseCode()).isEqualTo(953);
    }

    @Test
    void givenAServer_whenDoingAPutCall_thenProperDetailsAreBeingReturned() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets").payload("{'field':'newValue'}").httpMethod(HttpMethod.PUT)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build());

        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).isEqualTo("{'result':'OK'}");
    }

    @Test
    void givenAServer_whenDoingAGetCall_thenProperDetailsAreBeingReturned() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1','limit':2,'no':null}").httpMethod(HttpMethod.GET)
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build()))
                .queryParams(Set.of("limit", "no")).contentType("application/json").build());

        wireMockServer.verify(WireMock.getRequestedFor(WireMock.urlEqualTo("/pets/1?limit=2")));
        Assertions.assertThat(catsResponse.responseCodeAsString()).isEqualTo("200");
        Assertions.assertThat(catsResponse.getBody()).isEqualTo("{'pet':'pet'}");
    }

    @Test
    void shouldRemoveRefDataFieldsWhichAreMarkedForRemoval() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        ServiceData data = ServiceData.builder().relativePath("/pets").payload("{\"id\":\"1\", \"field\":\"old_value\",\"name\":\"cats\"}")
                .headers(Collections.singleton(CatsHeader.builder().name("header").value("header").build())).contentType("application/json").build();
        String newPayload = serviceCaller.replacePayloadWithRefData(data);
        Assertions.assertThat(newPayload).contains("newValue", "id", "field").doesNotContain("cats", "name");
    }

    @Test
    void shouldRejectSelfSignedCertificatesByDefault() {
        serviceCaller.initHttpClient();

        Assertions.assertThatThrownBy(this::callSelfSignedServer)
                .isInstanceOf(SSLHandshakeException.class);
    }

    @Test
    void shouldAllowSelfSignedCertificatesWhenInsecureIsEnabled() throws IOException {
        ReflectionTestUtils.setField(authArguments, "insecure", true);
        serviceCaller.initHttpClient();

        Assertions.assertThat(callSelfSignedServer()).isEqualTo(200);
    }

    @Test
    void shouldLoadKeystoreAndCreateSSLFactory() {
        ReflectionTestUtils.setField(authArguments, "sslKeystore", "src/test/resources/cats.jks");
        ReflectionTestUtils.setField(authArguments, "sslKeystorePwd", "password");
        ReflectionTestUtils.setField(authArguments, "sslKeyPwd", "password");

        serviceCaller.initHttpClient();
        Assertions.assertThat(serviceCaller.okHttpClient).isNotNull();
    }

    @Test
    void shouldUseSeparatePrivateKeyPassword(@TempDir Path tempDir) throws Exception {
        char[] sourcePassword = "password".toCharArray();
        KeyStore source = KeyStore.getInstance("JKS");
        try (InputStream input = Files.newInputStream(Path.of("src/test/resources/cats.jks"))) {
            source.load(input, sourcePassword);
        }
        String alias = source.aliases().nextElement();
        Key key = source.getKey(alias, sourcePassword);
        KeyStore target = KeyStore.getInstance("JKS");
        target.load(null, null);
        target.setKeyEntry(alias, key, "key-password".toCharArray(), source.getCertificateChain(alias));
        Path targetPath = tempDir.resolve("separate-passwords.jks");
        try (OutputStream output = Files.newOutputStream(targetPath)) {
            target.store(output, "store-password".toCharArray());
        }
        ReflectionTestUtils.setField(authArguments, "sslKeystore", targetPath.toString());
        ReflectionTestUtils.setField(authArguments, "sslKeystorePwd", "store-password");
        ReflectionTestUtils.setField(authArguments, "sslKeyPwd", "key-password");

        serviceCaller.initHttpClient();

        Assertions.assertThat(serviceCaller.okHttpClient).isNotNull();
    }

    @Test
    void shouldNotCreateSSLFactoryWhenKeystoreInvalid() {
        ReflectionTestUtils.setField(authArguments, "sslKeystore", "src/test/resources/cats_bad.jks");

        serviceCaller.initHttpClient();
        Assertions.assertThat(serviceCaller.okHttpClient).isNull();
    }

    @Test
    void shouldSetProxy() {
        ReflectionTestUtils.setField(authArguments, "proxyHost", "http://localhost");
        ReflectionTestUtils.setField(authArguments, "proxyPort", 8080);

        serviceCaller.initHttpClient();
        Assertions.assertThat(serviceCaller.okHttpClient).isNotNull();
        Assertions.assertThat(serviceCaller.okHttpClient.proxy()).isNotEqualTo(Proxy.NO_PROXY);
    }

    @Test
    void shouldNotCreateSSLFactoryWhenKeystoreEmpty() {
        serviceCaller.initHttpClient();
        Assertions.assertThat(serviceCaller.okHttpClient).isNotNull();
    }

    @Test
    void shouldGetDefaultTimeouts() {
        Assertions.assertThat(apiArguments.getConnectionTimeout()).isEqualTo(10);
        Assertions.assertThat(apiArguments.getReadTimeout()).isEqualTo(10);
        Assertions.assertThat(apiArguments.getWriteTimeout()).isEqualTo(10);
        Assertions.assertThat(apiArguments.getCallTimeout()).isEqualTo(20);
        Assertions.assertThat(apiArguments.getMaxResponseBytes()).isEqualTo(10485760);
        serviceCaller.initHttpClient();

        Assertions.assertThat(serviceCaller.okHttpClient.callTimeoutMillis()).isEqualTo(20000);
        Assertions.assertThat(serviceCaller.okHttpClient.readTimeoutMillis()).isEqualTo(10000);
        Assertions.assertThat(serviceCaller.okHttpClient.connectTimeoutMillis()).isEqualTo(10000);
        Assertions.assertThat(serviceCaller.okHttpClient.writeTimeoutMillis()).isEqualTo(10000);
    }

    @Test
    void shouldChangeTimeouts() {
        ReflectionTestUtils.setField(apiArguments, "connectionTimeout", 50);
        ReflectionTestUtils.setField(apiArguments, "readTimeout", 49);
        ReflectionTestUtils.setField(apiArguments, "writeTimeout", 48);
        ReflectionTestUtils.setField(apiArguments, "callTimeout", 47);
        serviceCaller.initHttpClient();

        Assertions.assertThat(serviceCaller.okHttpClient.callTimeoutMillis()).isEqualTo(47000);
        Assertions.assertThat(serviceCaller.okHttpClient.readTimeoutMillis()).isEqualTo(49000);
        Assertions.assertThat(serviceCaller.okHttpClient.connectTimeoutMillis()).isEqualTo(50000);
        Assertions.assertThat(serviceCaller.okHttpClient.writeTimeoutMillis()).isEqualTo(48000);
    }

    @Test
    void shouldTruncateResponseBodyAtConfiguredLimit() {
        ReflectionTestUtils.setField(apiArguments, "maxResponseBytes", 10L);
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        CatsResponse response = serviceCaller.call(ServiceData.builder().relativePath("/large-response")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());

        Assertions.assertThat(response.getBody()).hasSize(10);
        Assertions.assertThat(response.isBodyTruncated()).isTrue();
        Assertions.assertThat(response.getCapturedBodyBytes()).isEqualTo(10);
        Assertions.assertThat(response.getDeclaredContentLength()).isEqualTo(-1);
        Assertions.assertThat(response.getResponseBodyLimit()).isEqualTo(10);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"true|{\"id\":1}|8", "false|{}|0"})
    void shouldSendTheActualBodyLengthWhenTheContractDeclaresContentLength(boolean hasRequestBody, String payload, String expectedLength) {
        serviceCaller.initHttpClient();
        String path = "/declared-content-length-" + hasRequestBody;
        wireMockServer.stubFor(WireMock.post(path).willReturn(WireMock.ok("{}")));

        CatsResponse response = serviceCaller.call(ServiceData.builder().relativePath(path).contractPath(path)
                .httpMethod(HttpMethod.POST).headers(Set.of(CatsHeader.from("content-length", "83", true, null)))
                .payload(payload).sendsRequestBody(hasRequestBody).contentType("application/json").build());

        Assertions.assertThat(response.responseCodeAsString()).isEqualTo("200");
        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo(path))
                .withHeader("Content-Length", WireMock.equalTo(expectedLength)));
    }

    @Test
    void shouldEncodeOctetStreamPayloadAsRawBytes() {
        wireMockServer.stubFor(WireMock.post("/binary-upload").willReturn(WireMock.ok("{\"ok\":true}")));
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/binary-upload")
                .contractPath("/binary-upload")
                .httpMethod(HttpMethod.POST)
                .headers(Set.of())
                .payload("\"raw-binary-content\"")
                .sendsRequestBody(true)
                .contentType("application/octet-stream")
                .build());

        Assertions.assertThat(response.responseCodeAsString()).isEqualTo("200");
        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/binary-upload"))
                .withHeader("Content-Type", WireMock.containing("application/octet-stream"))
                .withRequestBody(WireMock.equalTo("raw-binary-content")));
    }

    @Test
    void shouldNotOverwriteProtectedFlowHeadersWithSuppliedHeadersFile() {
        ServiceData data = ServiceData.builder()
                .relativePath("/pets")
                .contractPath("/pets")
                .httpMethod(HttpMethod.POST)
                .headers(Set.of(CatsHeader.builder().name("header").value("step-override").build()))
                .protectedHeaders(Set.of("header", "skipped-from-step"))
                .contentType("application/json")
                .build();

        List<com.endava.cats.util.KeyValuePair<String, Object>> builtHeaders = serviceCaller.buildHeaders(data);

        Assertions.assertThat(builtHeaders)
                .anySatisfy(h -> {
                    Assertions.assertThat(h.getKey()).isEqualToIgnoringCase("header");
                    Assertions.assertThat(h.getValue()).isEqualTo("step-override");
                })
                .anySatisfy(h -> Assertions.assertThat(h.getKey()).isEqualToIgnoringCase("catsFuzzedHeader"));
    }

    @Test
    void shouldDisableResponseBodyLimitWhenConfiguredWithZero() {
        ReflectionTestUtils.setField(apiArguments, "maxResponseBytes", 0L);
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        CatsResponse response = serviceCaller.call(ServiceData.builder().relativePath("/large-response")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());

        Assertions.assertThat(response.getBody()).hasSize(100);
        Assertions.assertThat(response.isBodyTruncated()).isFalse();
        Assertions.assertThat(response.getCapturedBodyBytes()).isEqualTo(100);
    }

    @Test
    void shouldCancelCallAtConfiguredTotalTimeout() {
        ReflectionTestUtils.setField(apiArguments, "callTimeout", 1);
        serviceCaller.initRateLimiter();
        serviceCaller.initHttpClient();

        CatsResponse response = serviceCaller.call(ServiceData.builder().relativePath("/slow-response")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(959);
        Assertions.assertThat(response.getBody()).contains("call timeout exceeded");
    }

    @Test
    void shouldRemoveSkippedHeaders() {
        ServiceData data = ServiceData.builder().headers(Set.of(CatsHeader.builder().name("catsHeader").build())).skippedHeaders(Set.of("catsHeader")).build();
        List<KeyValuePair<String, Object>> headers = serviceCaller.buildHeaders(data);
        Optional<KeyValuePair<String, Object>> catsHeader = headers.stream().filter(header -> header.getKey().equalsIgnoreCase("catsHeader")).findFirst();

        Assertions.assertThat(catsHeader).isEmpty();
    }

    @Test
    void shouldAddAdditionalQueryParams() throws Exception {
        ReflectionTestUtils.setField(filesArguments, "queryFile", new File("src/test/resources/queryParams.yml"));
        filesArguments.loadQueryParams();

        String finalUrl = serviceCaller.addAdditionalQueryParams("http://localhost", "/pets");
        Assertions.assertThat(finalUrl).contains("jwt", "small", "large", "param");
    }

    @Test
    void shouldResolveAdditionalQueryParamsFromDynamicVariables() {
        ReflectionTestUtils.setField(filesArguments, "queryParams", Map.of("all", Map.of(
                "session_secret", "${sessionSecret}",
                "static_param", "static-value")));
        ServiceData data = ServiceData.builder()
                .relativePath("/checkout-embeds/{sessionId}/initialize")
                .contractPath("/checkout-embeds/{sessionId}/initialize")
                .headers(Set.of())
                .dynamicVariables(Map.of("sessionSecret", "secret-123"))
                .contentType("application/json")
                .build();

        String finalUrl = serviceCaller.addAdditionalQueryParams("http://localhost", data);

        HttpUrl parsedUrl = HttpUrl.get(finalUrl);
        Assertions.assertThat(parsedUrl.queryParameter("session_secret")).isEqualTo("secret-123");
        Assertions.assertThat(parsedUrl.queryParameter("static_param")).isEqualTo("static-value");
    }

    @Test
    void shouldMergeFuzzingForSuppliedHeaders() {
        ServiceData data = ServiceData.builder().headers(Set.of(CatsHeader.builder().name("catsFuzzedHeader").value("  anotherValue").build()))
                .mutationTarget(RequestTarget.header("catsFuzzedHeader")).contentType("application/json").build();
        List<KeyValuePair<String, Object>> headers = serviceCaller.buildHeaders(data);
        List<KeyValuePair<String, Object>> catsHeader = headers.stream().filter(header -> header.getKey().equalsIgnoreCase("catsFuzzedHeader")).toList();

        Assertions.assertThat(catsHeader).hasSize(1);
        Assertions.assertThat(catsHeader.getFirst().getValue()).isEqualTo("  cats");
    }

    @Test
    void shouldMergeTypedHeaderMutationWithSuppliedHeader() {
        ServiceData data = ServiceData.builder().headers(Set.of(CatsHeader.builder().name("catsFuzzedHeader").value("  anotherValue").build()))
                .mutationTarget(RequestTarget.header("catsFuzzedHeader")).contentType("application/json").build();

        List<KeyValuePair<String, Object>> headers = serviceCaller.buildHeaders(data);
        List<KeyValuePair<String, Object>> catsHeader = headers.stream()
                .filter(header -> header.getKey().equalsIgnoreCase("catsFuzzedHeader"))
                .toList();

        Assertions.assertThat(catsHeader).singleElement()
                .extracting(KeyValuePair::getValue)
                .isEqualTo("  cats");
    }

    @Test
    void shouldAddHeaderWhenAddUserHeadersOffButSuppliedInHeadersFile() {
        ServiceData data = ServiceData.builder()
                .headers(Set.of(CatsHeader.builder().name("simpleHeader").value("simpleValue").build(), CatsHeader.builder().name("catsFuzzedHeader").value("anotherValue").build()))
                .mutationTarget(RequestTarget.header("catsFuzzedHeader"))
                .addUserHeaders(false).contentType("application/json").build();

        List<KeyValuePair<String, Object>> headers = serviceCaller.buildHeaders(data);
        List<String> headerNames = headers.stream().map(KeyValuePair::getKey).toList();
        Assertions.assertThat(headerNames).doesNotContain("header").contains("catsFuzzedHeader", "simpleHeader");

        List<KeyValuePair<String, Object>> catsHeader = headers.stream().filter(header -> header.getKey().equalsIgnoreCase("catsFuzzedHeader")).toList();
        Assertions.assertThat(catsHeader).hasSize(1);
        Assertions.assertThat(catsHeader.getFirst().getValue()).isEqualTo("cats");
    }

    @Test
    void shouldAddHeaderWhenAddUserHeadersOffButAuthenticationHeader() {
        ServiceData data = ServiceData.builder()
                .headers(Set.of(CatsHeader.builder().name("simpleHeader").value("simpleValue").build()))
                .relativePath("auth-header").contractPath("auth-header")
                .mutationTarget(RequestTarget.header("catsFuzzedHeader"))
                .addUserHeaders(false).contentType("application/json").build();

        List<KeyValuePair<String, Object>> headers = serviceCaller.buildHeaders(data);
        List<String> headerNames = headers.stream().map(KeyValuePair::getKey).toList();
        Assertions.assertThat(headerNames).doesNotContain("header", "catsFuzzedHeader").contains("simpleHeader", "jwt");
    }

    @Test
    void shouldResolveSuppliedHeadersFromDynamicVariables() {
        ReflectionTestUtils.setField(filesArguments, "headers", Map.of("all", Map.of(
                "X-Session-Secret", "${sessionSecret}",
                "Authorization", "Bearer ${clientToken}")));
        ServiceData data = ServiceData.builder()
                .relativePath("/checkout-embeds/{sessionId}/initialize")
                .contractPath("/checkout-embeds/{sessionId}/initialize")
                .headers(Set.of())
                .dynamicVariables(Map.of("sessionSecret", "secret-123", "clientToken", "token-456"))
                .contentType("application/json")
                .build();

        List<KeyValuePair<String, Object>> headers = serviceCaller.buildHeaders(data);

        Assertions.assertThat(headers)
                .filteredOn(header -> header.getKey().equalsIgnoreCase("X-Session-Secret"))
                .singleElement()
                .extracting(KeyValuePair::getValue)
                .isEqualTo("secret-123");
        Assertions.assertThat(headers)
                .filteredOn(header -> header.getKey().equalsIgnoreCase("Authorization")
                        && "Bearer token-456".equals(header.getValue()))
                .singleElement()
                .extracting(KeyValuePair::getValue)
                .isEqualTo("Bearer token-456");
    }

    @Test
    void shouldIdentifyCommonAuthenticationHeaders() {
        Assertions.assertThat(serviceCaller.isAuthenticationHeader("Authorization")).isTrue();
        Assertions.assertThat(serviceCaller.isAuthenticationHeader("X-Api-Key")).isTrue();
        Assertions.assertThat(serviceCaller.isAuthenticationHeader("X-Token")).isTrue();
        Assertions.assertThat(serviceCaller.isAuthenticationHeader("Cookie")).isTrue();
        Assertions.assertThat(serviceCaller.isAuthenticationHeader("X-Correlation-Id")).isFalse();
    }

    @Test
    void shouldApplyStaticWfcAuthHeaders() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", new File("src/test/resources/wfc-static-auth.yml"));

        List<KeyValuePair<String, Object>> headers = serviceCaller.buildHeaders(ServiceData.builder()
                .headers(Set.of())
                .relativePath("/wfc-static")
                .contractPath("/wfc-static")
                .contentType("application/json")
                .build());

        Assertions.assertThat(headers).anySatisfy(header -> {
            Assertions.assertThat(header.getKey()).isEqualTo("X-Session-Token");
            Assertions.assertThat(header.getValue()).isEqualTo("static-secret");
        });
        Assertions.assertThat(serviceCaller.isAuthenticationHeader("X-Session-Token")).isTrue();
        Assertions.assertThat(serviceCaller.getAuthenticationHeaderNames()).containsExactly("X-Session-Token");
    }

    @Test
    void shouldApplyDynamicWfcTokenHeader() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", new File("src/test/resources/wfc-token-auth.yml"));

        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/wfc-token")
                .contractPath("/wfc-token")
                .payload("{}")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(response.responseCodeAsString()).isEqualTo("200");
        wireMockServer.verify(WireMock.postRequestedFor(WireMock.urlEqualTo("/wfc-login"))
                .withRequestBody(WireMock.equalToJson("{\"username\":\"cats\",\"password\":\"secret\"}")));
        wireMockServer.verify(WireMock.getRequestedFor(WireMock.urlEqualTo("/wfc-token")).withHeader("Authorization", WireMock.equalTo("Bearer wfc-token")));
    }

    @Test
    void shouldApplyDynamicWfcCookieHeader() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", new File("src/test/resources/wfc-cookie-auth.yml"));

        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/wfc-cookie")
                .contractPath("/wfc-cookie")
                .payload("{}")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(response.responseCodeAsString()).isEqualTo("200");
        wireMockServer.verify(WireMock.getRequestedFor(WireMock.urlEqualTo("/wfc-cookie")).withHeader("Cookie", WireMock.containing("SESSION=wfc-session")));
    }

    @Test
    void shouldApplyDynamicWfcQueryToken() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", new File("src/test/resources/wfc-query-auth.yml"));

        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/wfc-query")
                .contractPath("/wfc-query")
                .payload("{}")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(response.responseCodeAsString()).isEqualTo("200");
        wireMockServer.verify(WireMock.getRequestedFor(WireMock.urlEqualTo("/wfc-query?access_token=query-token")));
    }

    @Test
    void shouldPreserverNumberOfHeadersWhenHeaderSuppliedAndPresentInOpenApi() {
        ServiceData data = ServiceData.builder()
                .headers(List.of(CatsHeader.builder().name("catsFuzzedHeader").value("simpleValue").build(),
                        CatsHeader.builder().name("catsFuzzedHeader").value("anotherValue").build()))
                .relativePath("auth-header")
                .mutationTarget(RequestTarget.header("anotherOne")).contentType("application/json").build();

        List<KeyValuePair<String, Object>> headers = serviceCaller.buildHeaders(data);
        long numberOfHeaders = headers.stream().filter(header -> header.getKey().equalsIgnoreCase("catsFuzzedHeader")).count();
        Set<Object> headerValues = headers.stream().filter(header -> header.getKey().equalsIgnoreCase("catsFuzzedHeader")).map(KeyValuePair::getValue).collect(Collectors.toSet());

        Assertions.assertThat(numberOfHeaders).isEqualTo(2);
        Assertions.assertThat(headerValues).hasSize(1).containsExactly("cats");
    }

    @Test
    void shouldReturnEmptyMapWhenNoPostStored() {
        ServiceData data = ServiceData.builder().relativePath("/test/{testId}").httpMethod(HttpMethod.DELETE).build();

        Map<String, String> cachedPost = serviceCaller.getPathParamFromCorrespondingPostIfDelete(data);
        Assertions.assertThat(cachedPost).isEmpty();
    }

    @Test
    void shouldReturnEmptyMapWhenNotDelete() {
        ServiceData data = ServiceData.builder().relativePath("/test/{testId}").httpMethod(HttpMethod.GET).build();

        Map<String, String> cachedPost = serviceCaller.getPathParamFromCorrespondingPostIfDelete(data);
        Assertions.assertThat(cachedPost).isEmpty();
    }


    @Test
    void shouldReturnEmptyWhenStoredResourceDoesNotMatchPathParameter() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        ServiceData post = ServiceData.builder().relativePath("/test").payload("{}").httpMethod(HttpMethod.POST)
                .contentType("application/json").build();
        runtimeResourcePool.observe(post, CatsRequest.builder().url("http://localhost/test").build(),
                CatsResponse.builder().responseCode(201).body("{\"field\":23}").build());
        ServiceData data = ServiceData.builder().relativePath("/test/{testId}").httpMethod(HttpMethod.DELETE).build();

        Map<String, String> resolved = serviceCaller.getPathParamFromCorrespondingPostIfDelete(data);

        Assertions.assertThat(resolved).isEmpty();
    }

    @Test
    void shouldResolveDeletePathParamFromRuntimeResourcePool() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
        ServiceData post = ServiceData.builder().relativePath("/test").payload("{}").httpMethod(HttpMethod.POST)
                .contentType("application/json").build();
        runtimeResourcePool.observe(post, CatsRequest.builder().url("http://localhost/test").build(),
                CatsResponse.builder().responseCode(201).body("{\"testId\":23}").build());
        ServiceData data = ServiceData.builder().relativePath("/test/{testId}").httpMethod(HttpMethod.DELETE).build();

        Map<String, String> resolved = serviceCaller.getPathParamFromCorrespondingPostIfDelete(data);

        Assertions.assertThat(resolved).containsEntry("testId", "23");
    }

    @ParameterizedTest
    @CsvSource({"999,true,/pets/999?id=1", "1,false,/pets/1"})
    void shouldReplaceUrlParams(String id, boolean replaceUrlParams, String expectedUrl) {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        ReflectionTestUtils.setField(filesArguments, "params", List.of("id:" + id, "test:2"));
        filesArguments.loadURLParams();

        CatsResponse catsResponse = serviceCaller.call(ServiceData.builder().relativePath("/pets/{id}").payload("{'id':'1'}")
                .httpMethod(HttpMethod.GET).headers(Collections.singleton(CatsHeader.builder().name("header").value("header")
                        .build())).contentType("application/json").replaceUrlParams(replaceUrlParams).build());

        Assertions.assertThat(catsResponse).isNotNull();
        wireMockServer.verify(WireMock.getRequestedFor(WireMock.urlEqualTo(expectedUrl)));
    }

    @Test
    void shouldReplacePathVariables() {
        String json = """
                {
                    "configId": "123",
                    "tenantId": "abcd"
                }
                """;
        String url = "http://localhost:8080/configs/{configId}/tenants/{tenantId}";
        String result = serviceCaller.addPathParamsIfNotReplaced(url, json);
        Assertions.assertThat(result).isEqualTo("http://localhost:8080/configs/123/tenants/abcd");
    }

    @Test
    void shouldReplacePathParamsWhenMethodPost() {
        String json = """
                {
                    "configId": "123",
                    "tenantId": "abcd"
                }
                """;
        String url = "/configs/{configId}/tenants/{tenantId}";
        ServiceData data = ServiceData.builder().relativePath(url).payload("{123}").pathParamsPayload(json).httpMethod(HttpMethod.POST).build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).endsWith("/configs/123/tenants/abcd");
    }

    @Test
    void shouldNotReplacePathParamsWhenNotAvailable() {
        String url = "/configs/{configId}/tenants/{tenantId}";
        ServiceData data = ServiceData.builder().relativePath(url).payload("{123}").httpMethod(HttpMethod.POST).build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).endsWith("/configs/NOT_SET/tenants/NOT_SET");
    }


    @ParameterizedTest
    @CsvSource({"POST", "PUT", "PATCH"})
    void shouldUrlEncodeRefDataPathParamsForBodyMethods(HttpMethod httpMethod) {
        String url = "/run/{schemaPath}";
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(url, Map.of("schemaPath", "localhost:3000/swagger")));

        ServiceData data = ServiceData.builder().relativePath(url).payload("{123}").httpMethod(httpMethod).build();
        String result = serviceCaller.constructUrl(data, "{}");

        Assertions.assertThat(result).endsWith("/run/localhost%3A3000%2Fswagger");
    }

    @ParameterizedTest
    @CsvSource({"POST", "PUT", "PATCH"})
    void shouldUrlEncodeSuppliedPathParamsForBodyMethods(HttpMethod httpMethod) {
        filesArguments.setParams(List.of("schemaPath:localhost:3000/swagger"));
        filesArguments.loadURLParams();

        ServiceData data = ServiceData.builder()
                .relativePath("/run/{schemaPath}")
                .payload("{123}")
                .httpMethod(httpMethod)
                .build();

        String result = serviceCaller.constructUrl(data, "{}");

        Assertions.assertThat(result).endsWith("/run/localhost%3A3000%2Fswagger");
    }

    @ParameterizedTest
    @CsvSource({"POST", "PUT", "PATCH"})
    void shouldUrlEncodeGeneratedPathParamsBeforeAddingQueriesForBodyMethods(HttpMethod httpMethod) {
        String pathParamsPayload = """
                {
                    "schemaPath": "localhost:3000/swagger",
                    "filter": "active"
                }
                """;
        ServiceData data = ServiceData.builder()
                .relativePath("/run/{schemaPath}")
                .payload("{123}")
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Set.of("filter"))
                .httpMethod(httpMethod)
                .build();

        String result = serviceCaller.constructUrl(data, "{}");

        Assertions.assertThat(result)
                .endsWith("/run/localhost%3A3000%2Fswagger?filter=active")
                .doesNotContain("%7B", "%7D");
    }

    @Test
    void shouldSupportDotNotationWildcardAndMethodScopedRefDataAndHeaders() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "POST /orders*", Map.of(
                        "address.city", "Bucharest",
                        "omit", List.of("address.zip")
                )
        ));
        ServiceData data = ServiceData.builder()
                .relativePath("/orders/create")
                .contractPath("/orders/create")
                .httpMethod(HttpMethod.POST)
                .payload("{\"address\":{\"city\":\"OldCity\",\"zip\":\"010101\"}}")
                .contentType("application/json")
                .replaceRefData(true)
                .build();

        String replaced = serviceCaller.replacePayloadWithRefData(data);
        Assertions.assertThat(replaced)
                .contains("\"city\":\"Bucharest\"")
                .doesNotContain("zip");
    }

    @Test
    void shouldPreserveStructuralFuzzingOnRefDataFieldWhileApplyingOtherRefData() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "/authorizations", Map.of(
                        "externalPspCredentials.apiKey", "sk_sbox_secret",
                        "amount.currencyCode", "USD"
                )
        ));
        ServiceData data = ServiceData.builder()
                .relativePath("/authorizations")
                .contractPath("/authorizations")
                .httpMethod(HttpMethod.POST)
                .payload("{\"externalPspCredentials\":{\"apiKey\":{\"catsKey1\":\"catsValue1\"}},\"amount\":{\"currencyCode\":\"ZZZ\"}}")
                .mutationTarget(RequestTarget.body("externalPspCredentials#apiKey"))
                .contentType("application/json")
                .replaceRefData(true)
                .build();

        String replaced = serviceCaller.replacePayloadWithRefData(data);
        Assertions.assertThat(replaced)
                .contains("\"apiKey\":{\"catsKey1\":\"catsValue1\"}")
                .contains("\"currencyCode\":\"USD\"");
    }

    @Test
    void shouldNotOverwriteFuzzedChildFieldWhenRefDataTargetsAncestor() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "/authorizations", Map.of(
                        "amount", Map.of("currencyCode", "USD", "value", 100),
                        "externalPspCredentials.apiKey", "sk_sbox_secret"
                )
        ));
        ServiceData data = ServiceData.builder()
                .relativePath("/authorizations")
                .contractPath("/authorizations")
                .httpMethod(HttpMethod.POST)
                .payload("{\"externalPspCredentials\":{\"apiKey\":\"RANDOM\"},\"amount\":{\"currencyCode\":\"ZZZ\",\"value\":100}}")
                .mutationTarget(RequestTarget.body("amount#currencyCode"))
                .contentType("application/json")
                .replaceRefData(true)
                .build();

        String replaced = serviceCaller.replacePayloadWithRefData(data);
        Assertions.assertThat(replaced)
                .contains("\"currencyCode\":\"ZZZ\"")
                .contains("\"apiKey\":\"sk_sbox_secret\"");
    }

    @Test
    void shouldNotRemoveAncestorObjectWhenChildFieldIsFuzzed() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "/authorizations", Map.of(
                        "amount", ServiceCaller.CATS_REMOVE_FIELD,
                        "externalPspCredentials.apiKey", "sk_sbox_secret"
                )
        ));
        ServiceData data = ServiceData.builder()
                .relativePath("/authorizations")
                .contractPath("/authorizations")
                .httpMethod(HttpMethod.POST)
                .payload("{\"externalPspCredentials\":{\"apiKey\":\"RANDOM\"},\"amount\":{\"currencyCode\":\"ZZZ\"}}")
                .mutationTarget(RequestTarget.body("amount#currencyCode"))
                .contentType("application/json")
                .replaceRefData(true)
                .build();

        String replaced = serviceCaller.replacePayloadWithRefData(data);
        Assertions.assertThat(replaced)
                .contains("\"currencyCode\":\"ZZZ\"")
                .contains("\"apiKey\":\"sk_sbox_secret\"");
    }

    @Test
    void shouldPreserveFuzzedScalarOnRefDataFieldForBaseReplaceFuzzerScenario() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "/authorizations", Map.of(
                        "amount.currencyCode", "USD",
                        "externalPspCredentials.apiKey", "sk_sbox_secret"
                )
        ));
        ServiceData data = ServiceData.builder()
                .relativePath("/authorizations")
                .contractPath("/authorizations")
                .httpMethod(HttpMethod.POST)
                .payload("{\"externalPspCredentials\":{\"apiKey\":\"RANDOM\"},\"amount\":{\"currencyCode\":\"ZZZ\"}}")
                .mutationTarget(RequestTarget.body("amount#currencyCode"))
                .contentType("application/json")
                .replaceRefData(true)
                .build();

        String replaced = serviceCaller.replacePayloadWithRefData(data);
        Assertions.assertThat(replaced)
                .contains("\"currencyCode\":\"ZZZ\"")
                .contains("\"apiKey\":\"sk_sbox_secret\"");
    }

    @Test
    void shouldPreserveFuzzedFieldWithLiteralDotInJsonKeyName() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "/authorizations", Map.of(
                        "items.name", "refName",
                        "apiKey", "sk_sbox_secret"
                )
        ));
        ServiceData data = ServiceData.builder()
                .relativePath("/authorizations")
                .contractPath("/authorizations")
                .httpMethod(HttpMethod.POST)
                .payload("{\"items.name\":{\"catsKey1\":\"catsValue1\"},\"apiKey\":\"RANDOM\"}")
                .mutationTarget(RequestTarget.body("items.name"))
                .contentType("application/json")
                .replaceRefData(true)
                .build();

        String replaced = serviceCaller.replacePayloadWithRefData(data);
        Assertions.assertThat(replaced)
                .contains("\"items.name\":{\"catsKey1\":\"catsValue1\"}")
                .contains("\"apiKey\":\"sk_sbox_secret\"");
    }

    @Test
    void shouldUrlEncodePathParamsForPostMethod() {
        String json = """
                {
                    "configId": "value with spaces",
                    "tenantId": "special/chars&more"
                }
                """;
        String url = "/configs/{configId}/tenants/{tenantId}";
        ServiceData data = ServiceData.builder().relativePath(url).payload("{123}").pathParamsPayload(json).httpMethod(HttpMethod.POST).build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).endsWith("/configs/value%20with%20spaces/tenants/special%2Fchars%26more");
    }

    @Test
    void shouldUrlEncodePathParamsForPutMethod() {
        String json = """
                {
                    "id": "test@email.com"
                }
                """;
        String url = "/users/{id}";
        ServiceData data = ServiceData.builder().relativePath(url).payload("{123}").pathParamsPayload(json).httpMethod(HttpMethod.PUT).build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).endsWith("/users/test%40email.com");
    }

    @Test
    void shouldUrlEncodePathParamsForPatchMethod() {
        String json = """
                {
                    "resourceId": "path/to/resource"
                }
                """;
        String url = "/resources/{resourceId}";
        ServiceData data = ServiceData.builder().relativePath(url).payload("{123}").pathParamsPayload(json).httpMethod(HttpMethod.PATCH).build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).endsWith("/resources/path%2Fto%2Fresource");
    }

    @Test
    void shouldUrlEncodePathParamsInAddPathParamsIfNotReplaced() {
        String json = """
                {
                    "configId": "value with spaces",
                    "tenantId": "special/chars&more"
                }
                """;
        String url = "http://localhost:8080/configs/{configId}/tenants/{tenantId}";
        String result = serviceCaller.addPathParamsIfNotReplaced(url, json);
        Assertions.assertThat(result).isEqualTo("http://localhost:8080/configs/value%20with%20spaces/tenants/special%2Fchars%26more");
    }

    @Test
    void shouldAddQueryParamsFromPathParamsPayloadForPostMethod() {
        String pathParamsPayload = """
                {
                    "queryParam1": "value1",
                    "queryParam2": "value2"
                }
                """;
        String url = "/configs";
        ServiceData data = ServiceData.builder()
                .relativePath(url)
                .payload("{\"body\":\"content\"}")
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Set.of("queryParam1", "queryParam2"))
                .httpMethod(HttpMethod.POST)
                .build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).contains("queryParam1=value1", "queryParam2=value2");
    }

    @Test
    void shouldAddQueryParamsFromPathParamsPayloadForPutMethod() {
        String pathParamsPayload = """
                {
                    "filter": "active"
                }
                """;
        String url = "/items";
        ServiceData data = ServiceData.builder()
                .relativePath(url)
                .payload("{\"name\":\"test\"}")
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Set.of("filter"))
                .httpMethod(HttpMethod.PUT)
                .build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).contains("filter=active");
    }

    @Test
    void shouldAddQueryParamsFromPathParamsPayloadForPatchMethod() {
        String pathParamsPayload = """
                {
                    "version": "v2"
                }
                """;
        String url = "/resources";
        ServiceData data = ServiceData.builder()
                .relativePath(url)
                .payload("{\"status\":\"updated\"}")
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Set.of("version"))
                .httpMethod(HttpMethod.PATCH)
                .build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).contains("version=v2");
    }

    @ParameterizedTest
    @CsvSource({"POST", "PUT", "PATCH"})
    void shouldReplacePathParamsBeforeAddingQueryParamsForBodyMethods(HttpMethod httpMethod) {
        String pathParamsPayload = """
                {
                    "custom_id": "abc1234567",
                    "Installation_uuid": "89c6b16f-f6de-42d4-a09b-55a45509f02a",
                    "filter": "active"
                }
                """;
        String url = "/api/{custom_id}/xxx/{Installation_uuid}/reset";
        ServiceData data = ServiceData.builder()
                .relativePath(url)
                .payload("{\"name\":\"test\"}")
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Set.of("filter"))
                .httpMethod(httpMethod)
                .build();

        String result = serviceCaller.constructUrl(data, "{}");

        Assertions.assertThat(result)
                .endsWith("/api/abc1234567/xxx/89c6b16f-f6de-42d4-a09b-55a45509f02a/reset?filter=active")
                .doesNotContain("%7B", "%7D");
    }

    @Test
    void shouldNotAddQueryParamsWhenEmptyQueryParamsSet() {
        String pathParamsPayload = """
                {
                    "id": "123",
                    "param": "value"
                }
                """;
        String url = "/items";
        ServiceData data = ServiceData.builder()
                .relativePath(url)
                .payload("{\"body\":\"content\"}")
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Collections.emptySet())
                .httpMethod(HttpMethod.POST)
                .build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).doesNotContain("param=value");
    }

    @Test
    void shouldNotAddQueryParamsWhenPathParamsPayloadIsEmpty() {
        String url = "/items";
        ServiceData data = ServiceData.builder()
                .relativePath(url)
                .payload("{\"body\":\"content\"}")
                .pathParamsPayload("")
                .queryParams(Set.of("param"))
                .httpMethod(HttpMethod.POST)
                .build();
        String result = serviceCaller.constructUrl(data, "{}");
        Assertions.assertThat(result).doesNotContain("param=");
    }

    @ParameterizedTest
    @CsvSource(value = {
            "form;true;/items?severity=low&severity=high",
            "form;false;/items?severity=low%2Chigh",
            "spaceDelimited;false;/items?severity=low%20high",
            "pipeDelimited;false;/items?severity=low%7Chigh"}, delimiter = ';')
    void shouldSerializeArrayQueryParamsAccordingToOpenApiStyle(String style, boolean explode, String expectedPath) {
        ServiceData data = ServiceData.builder()
                .relativePath("/items")
                .payload("{\"severity\":[\"low\",\"high\"]}")
                .queryParams(Set.of("severity"))
                .queryParameterSerializations(Map.of("severity", new QueryParameterSerialization(style, explode)))
                .httpMethod(HttpMethod.GET)
                .build();

        String result = serviceCaller.constructUrl(data, data.getPayload());

        Assertions.assertThat(result).endsWith(expectedPath);
    }

    @Test
    void shouldSerializeDeepObjectQueryParametersWithoutDroppingTheParameterName() {
        ServiceData data = ServiceData.builder()
                .relativePath("/items")
                .payload("{\"filter\":{\"state\":\"active\",\"page\":2}}")
                .queryParams(Set.of("filter"))
                .queryParameterSerializations(Map.of("filter",
                        new QueryParameterSerialization(QueryParameterSerialization.DEEP_OBJECT, true)))
                .httpMethod(HttpMethod.GET)
                .build();

        HttpUrl result = HttpUrl.get(serviceCaller.constructUrl(data, data.getPayload()));

        Assertions.assertThat(result.queryParameter("filter[state]")).isEqualTo("active");
        Assertions.assertThat(result.queryParameter("filter[page]")).isEqualTo("2");
        Assertions.assertThat(result.queryParameterNames()).doesNotContain("state", "page");
    }

    @Test
    void shouldSerializeNonExplodedFormObjectQueryParametersAsOneParameter() {
        ServiceData data = ServiceData.builder()
                .relativePath("/items")
                .payload("{\"filter\":{\"state\":\"active\",\"page\":2}}")
                .queryParams(Set.of("filter"))
                .queryParameterSerializations(Map.of("filter",
                        new QueryParameterSerialization(QueryParameterSerialization.FORM, false)))
                .httpMethod(HttpMethod.GET)
                .build();

        HttpUrl result = HttpUrl.get(serviceCaller.constructUrl(data, data.getPayload()));

        Assertions.assertThat(result.queryParameter("filter")).isEqualTo("state,active,page,2");
        Assertions.assertThat(result.queryParameterNames()).doesNotContain("state", "page");
    }

    @Test
    void shouldSerializeDeepObjectQueryParametersForBodyMethods() {
        ServiceData data = ServiceData.builder()
                .relativePath("/items")
                .payload("{\"name\":\"test\"}")
                .pathParamsPayload("{\"filter\":{\"state\":\"active\"}}")
                .queryParams(Set.of("filter"))
                .queryParameterSerializations(Map.of("filter",
                        new QueryParameterSerialization(QueryParameterSerialization.DEEP_OBJECT, true)))
                .httpMethod(HttpMethod.POST)
                .build();

        HttpUrl result = HttpUrl.get(serviceCaller.constructUrl(data, data.getPayload()));

        Assertions.assertThat(result.queryParameter("filter[state]")).isEqualTo("active");
        Assertions.assertThat(result.queryParameterNames()).doesNotContain("state");
    }

    @Test
    void shouldPropagateQuerySerializationFromAnOpenApiOperationToTheFinalUrl() {
        ReflectionTestUtils.setField(processingArguments, "useExamples", null);
        ReflectionTestUtils.setField(processingArguments, "usePropertyExamples", true);
        String contract = """
                openapi: 3.0.3
                info:
                  title: Query serialization test
                  version: 1.0.0
                paths:
                  /search:
                    get:
                      parameters:
                        - name: filter
                          in: query
                          style: deepObject
                          explode: true
                          schema:
                            type: object
                            properties:
                              state:
                                type: string
                                example: ACTIVE
                              page:
                                type: integer
                                example: 2
                      responses:
                        '200':
                          description: OK
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(contract, null, new ParseOptions()).getOpenAPI();
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application\\/.*\\+?json"));
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().putAll(schemas);
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.setOpenAPI(openAPI);
        FuzzingDataFactory fuzzingDataFactory = new FuzzingDataFactory(filesArguments, processingArguments,
                catsGlobalContext, validDataFormat, filterArguments);
        FuzzingData fuzzingData = fuzzingDataFactory
                .fromPathItem("/search", openAPI.getPaths().get("/search"), openAPI).getFirst();

        TestCaseListener executorListener = Mockito.mock(TestCaseListener.class);
        ServiceCaller capturingCaller = Mockito.mock(ServiceCaller.class);
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);
        Fuzzer fuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(executorListener.shouldContinueExecution(logger, ResponseCodeFamilyPredefined.TWOXX))
                .thenReturn(true);
        Mockito.doAnswer(invocation -> {
            invocation.getArgument(2, Runnable.class).run();
            return null;
        }).when(executorListener).createAndExecuteTest(Mockito.eq(logger), Mockito.eq(fuzzer),
                Mockito.any(Runnable.class), Mockito.eq(fuzzingData));
        Mockito.when(capturingCaller.call(Mockito.any())).thenReturn(CatsResponse.empty());

        new SimpleExecutor(executorListener, capturingCaller).execute(SimpleExecutorContext.builder()
                .logger(logger)
                .fuzzer(fuzzer)
                .fuzzingData(fuzzingData)
                .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                .build());

        ArgumentCaptor<ServiceData> serviceData = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(capturingCaller).call(serviceData.capture());
        String finalUrl = serviceCaller.constructUrl(serviceData.getValue(), serviceData.getValue().getPayload());
        HttpUrl parsedUrl = HttpUrl.get(finalUrl);

        Assertions.assertThat(fuzzingData.getQueryParameterSerializations())
                .containsEntry("filter", new QueryParameterSerialization(QueryParameterSerialization.DEEP_OBJECT, true));
        Assertions.assertThat(parsedUrl.queryParameter("filter[state]")).isEqualTo("ACTIVE");
        Assertions.assertThat(parsedUrl.queryParameter("filter[page]")).isEqualTo("2");
        Assertions.assertThat(parsedUrl.queryParameterNames()).doesNotContain("state", "page");
    }

    @Test
    void shouldUseOpenApiQueryDefaultsForArrayParamsOnBodyMethods() {
        ServiceData data = ServiceData.builder()
                .relativePath("/items")
                .payload("{\"name\":\"test\"}")
                .pathParamsPayload("{\"severity\":[\"low\",\"high\"]}")
                .queryParams(Set.of("severity"))
                .httpMethod(HttpMethod.POST)
                .build();

        String result = serviceCaller.constructUrl(data, data.getPayload());

        Assertions.assertThat(result).endsWith("/items?severity=low&severity=high");
    }

    @Test
    void shouldNotAddQueryParamsForGetMethod() {
        String pathParamsPayload = """
                {
                    "id": "123",
                    "queryParam": "value"
                }
                """;
        String url = "/items/{id}";
        ServiceData data = ServiceData.builder()
                .relativePath(url)
                .payload("{\"id\":\"123\",\"queryParam\":\"value\"}")
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Set.of("queryParam"))
                .httpMethod(HttpMethod.GET)
                .build();
        String result = serviceCaller.constructUrl(data, "{\"id\":\"123\",\"queryParam\":\"value\"}");
        // For GET, query params are added via addUriParams, not addQueryParamsFromPathParamsPayload
        Assertions.assertThat(result).contains("queryParam=value");
    }

    @Test
    void shouldAddQueryParamsFromPathParamsPayloadDirectly() {
        String pathParamsPayload = """
                {
                    "queryParam1": "value1",
                    "queryParam2": "value2"
                }
                """;
        String url = "http://localhost:8080/items";
        ServiceData data = ServiceData.builder()
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Set.of("queryParam1", "queryParam2"))
                .httpMethod(HttpMethod.POST)
                .build();
        String result = serviceCaller.addQueryParamsFromPathParamsPayload(url, data);
        Assertions.assertThat(result).contains("queryParam1=value1", "queryParam2=value2");
    }

    @Test
    void shouldReturnOriginalUrlWhenNoQueryParams() {
        String url = "http://localhost:8080/items";
        ServiceData data = ServiceData.builder()
                .pathParamsPayload("{\"param\":\"value\"}")
                .queryParams(Collections.emptySet())
                .httpMethod(HttpMethod.POST)
                .build();
        String result = serviceCaller.addQueryParamsFromPathParamsPayload(url, data);
        Assertions.assertThat(result).isEqualTo(url);
    }

    @Test
    void shouldReturnOriginalUrlWhenPathParamsPayloadIsNull() {
        String url = "http://localhost:8080/items";
        ServiceData data = ServiceData.builder()
                .pathParamsPayload(null)
                .queryParams(Set.of("param"))
                .httpMethod(HttpMethod.POST)
                .build();
        String result = serviceCaller.addQueryParamsFromPathParamsPayload(url, data);
        Assertions.assertThat(result).isEqualTo(url);
    }

    @Test
    void shouldSendDeclaredOpenApiCookieParameterOnTheWireAndKeepAnonymousIdentity() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        ReflectionTestUtils.setField(filesArguments, "headersFile", null);
        ReflectionTestUtils.setField(filesArguments, "headers", Collections.emptyMap());
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/avtaler"))
                .withHeader("Cookie", WireMock.equalTo("innlogget-part=DELTAKER"))
                .willReturn(WireMock.okJson("{\"ok\":true}")));

        String contract = """
                openapi: 3.0.1
                info: {title: Cookie API, version: "1.0"}
                paths:
                  /avtaler:
                    get:
                      parameters:
                        - name: innlogget-part
                          in: cookie
                          required: true
                          schema:
                            type: string
                            enum: [DELTAKER]
                      responses:
                        '200':
                          description: OK
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(contract, null, new ParseOptions()).getOpenAPI();
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.setOpenAPI(openAPI);
        FuzzingDataFactory fuzzingDataFactory = new FuzzingDataFactory(filesArguments, processingArguments,
                catsGlobalContext, validDataFormat, filterArguments);
        FuzzingData fuzzingData = fuzzingDataFactory
                .fromPathItem("/avtaler", openAPI.getPaths().get("/avtaler"), openAPI).getFirst();

        ServiceData serviceData = ServiceData.from(fuzzingData).build();
        serviceCaller.initHttpClient();
        CatsResponse response = serviceCaller.call(serviceData);

        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        ArgumentCaptor<CatsRequest> requestCaptor = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(testCaseListener).addRequest(requestCaptor.capture());
        Assertions.assertThat(serviceCaller.classifyRequestIdentity(serviceData, requestCaptor.getValue()).isAnonymous()).isTrue();
    }

    private int callSelfSignedServer() throws IOException {
        Request request = new Request.Builder().url("https://localhost:" + wireMockServer.httpsPort() + "/secure").build();
        try (Response response = serviceCaller.okHttpClient.newCall(request).execute()) {
            return response.code();
        }
    }

    @Test
    void shouldApplyConfiguredCorrelationsWhilePreparingMutatedRequests(@TempDir Path tempDir) throws Exception {
        File corrFile = tempDir.resolve("corr.yml").toFile();
        Files.writeString(corrFile.toPath(), """
                correlate:
                  - paths: ["/orders*"]
                    when: "mode == 'EXPRESS'"
                    then:
                      set:
                        priority: "HIGH"
                """);
        filesArguments.setCorrelationsFile(corrFile);

        try {
            String correlated = ReflectionTestUtils.invokeMethod(serviceCaller, "applyConfiguredFieldCorrelations",
                    ServiceData.builder().relativePath("/orders").contractPath("/orders").httpMethod(HttpMethod.POST)
                            .contentType("application/json").payload("{\"mode\":\"EXPRESS\",\"fuzzed\":\"1\"}")
                            .mutationTarget(RequestTarget.body("fuzzed")).build(),
                    "{\"mode\":\"EXPRESS\",\"fuzzed\":\"1\"}");
            Assertions.assertThat(correlated).contains("\"priority\":\"HIGH\"");

            Boolean retainedWhenOmitted = ReflectionTestUtils.invokeMethod(ServiceCaller.class, "isBodyCorrelationRetained",
                    com.endava.cats.model.ResourceCorrelation.builder()
                            .target(RequestTarget.body("suppliedToken"))
                            .value("TKN-POOL")
                            .build(),
                    "{\"mode\":\"EXPRESS\"}");
            Assertions.assertThat(retainedWhenOmitted).isFalse();

            Boolean retainedWhenOverwritten = ReflectionTestUtils.invokeMethod(ServiceCaller.class, "isBodyCorrelationRetained",
                    com.endava.cats.model.ResourceCorrelation.builder()
                            .target(RequestTarget.body("suppliedToken"))
                            .value("TKN-POOL")
                            .build(),
                    "{\"suppliedToken\":\"TKN-RULE\"}");
            Assertions.assertThat(retainedWhenOverwritten).isFalse();

            Boolean retainedWhenUnchanged = ReflectionTestUtils.invokeMethod(ServiceCaller.class, "isBodyCorrelationRetained",
                    com.endava.cats.model.ResourceCorrelation.builder()
                            .target(RequestTarget.body("suppliedToken"))
                            .value("TKN-POOL")
                            .build(),
                    "{\"suppliedToken\":\"TKN-POOL\"}");
            Assertions.assertThat(retainedWhenUnchanged).isTrue();
        } finally {
            filesArguments.setCorrelationsFile(null);
        }
    }

    @Test
    void shouldEncodeBodiesForXmlTextAndNdjson() {
        ServiceData xmlData = ServiceData.builder()
                .relativePath("/orders")
                .contractPath("/orders")
                .httpMethod(HttpMethod.POST)
                .contentType("application/xml")
                .payload("{\"id\":1,\"mode\":\"EXPRESS\"}")
                .build();
        Object xmlEncoded = ReflectionTestUtils.invokeMethod(serviceCaller, "encodeRequestBody", "{\"id\":1,\"name\":\"A\"}", xmlData);
        String xmlPayload = ReflectionTestUtils.invokeMethod(xmlEncoded, "payload");
        Assertions.assertThat(xmlPayload).contains("<name>A</name>").doesNotContain("<id>");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(xmlEncoded, "contentType")).isEqualTo("application/xml");

        ServiceData textData = ServiceData.builder().httpMethod(HttpMethod.POST).contentType("text/plain").validJson(true).build();
        Object textEncoded = ReflectionTestUtils.invokeMethod(serviceCaller, "encodeRequestBody", "\"hello\"", textData);
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(textEncoded, "payload")).isEqualTo("hello");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(textEncoded, "contentType")).isEqualTo("text/plain");

        ServiceData ndjsonData = ServiceData.builder().httpMethod(HttpMethod.POST).contentType("application/x-ndjson").validJson(true).build();
        for (String input : List.of("[{\"a\":1},{\"b\":2}]", "\"{\\\"a\\\":1}\\n{\\\"b\\\":2}\"")) {
            Object encoded = ReflectionTestUtils.invokeMethod(serviceCaller, "encodeRequestBody", input, ndjsonData);
            Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(encoded, "payload"))
                    .isEqualTo("{\"a\":1}\n{\"b\":2}\n");
            Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(encoded, "contentType"))
                    .isEqualTo("application/x-ndjson");
        }
        Object singleRecord = ReflectionTestUtils.invokeMethod(serviceCaller, "encodeRequestBody", "{\"a\":1}", ndjsonData);
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(singleRecord, "payload")).isEqualTo("{\"a\":1}\n");

        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(ServiceCaller.class, "baseMediaType", (String) null)).isEmpty();
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(ServiceCaller.class, "baseMediaType", "invalid-media-type; charset=utf-8"))
                .isEqualTo("invalid-media-type");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(serviceCaller, "encodeNdjsonPayload", "", true)).isEmpty();
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(serviceCaller, "encodeNdjsonPayload", "[]", true)).isEmpty();
    }

    @Test
    void shouldSerializeStructuredQueryParametersAndOmitNullValues() {
        ServiceData queryData = ServiceData.builder()
                .relativePath("/search")
                .httpMethod(HttpMethod.GET)
                .queryParams(Set.of("deep", "explodedObj", "unexplodedObj", "spaceArr", "pipeArr", "emptyArr"))
                .queryParameterSerializations(Map.of(
                        "deep", new QueryParameterSerialization("deepObject", true),
                        "explodedObj", new QueryParameterSerialization("form", true),
                        "unexplodedObj", new QueryParameterSerialization("form", false),
                        "spaceArr", new QueryParameterSerialization("spaceDelimited", false),
                        "pipeArr", new QueryParameterSerialization("pipeDelimited", false)))
                .payload("""
                        {
                          "deep": {"nested": {"k": "v"}, "arr": ["x", null], "nil": null},
                          "explodedObj": {"a": "1", "nil": null},
                          "unexplodedObj": {"b": "2", "nil": null},
                          "spaceArr": ["s1", "s2"],
                          "pipeArr": ["p1", "p2"],
                          "emptyArr": [null],
                          "nestedUnlisted": {"innerQuery": "val"}
                        }
                        """)
                .build();
        String constructedUrl = serviceCaller.constructUrl(queryData, queryData.getPayload());
        HttpUrl url = HttpUrl.get(constructedUrl);
        Assertions.assertThat(url.queryParameter("deep[nested][k]")).isEqualTo("v");
        Assertions.assertThat(url.queryParameter("deep[arr]")).isEqualTo("x");
        Assertions.assertThat(url.queryParameter("a")).isEqualTo("1");
        Assertions.assertThat(url.queryParameter("unexplodedObj")).isEqualTo("b,2");
        Assertions.assertThat(url.queryParameter("spaceArr")).isEqualTo("s1 s2");
        Assertions.assertThat(url.queryParameter("pipeArr")).isEqualTo("p1|p2");
        Assertions.assertThat(url.queryParameter("innerQuery")).isEqualTo("val");
        Assertions.assertThat(url.queryParameterNames()).doesNotContain("emptyArr", "nil", "deep[nil]", "deep[arr][1]");
        ServiceData nullOnlyObjQuery = ServiceData.builder()
                .relativePath("/search")
                .httpMethod(HttpMethod.GET)
                .queryParams(Set.of("emptyObj"))
                .queryParameterSerializations(Map.of("emptyObj", new QueryParameterSerialization("form", false)))
                .payload("{\"emptyObj\":{\"nil\":null}}")
                .build();
        Assertions.assertThat(serviceCaller.constructUrl(nullOnlyObjQuery, nullOnlyObjQuery.getPayload())).doesNotContain("emptyObj");
    }

    @Test
    void shouldRetryWithoutAuthHeadersWhenPreAuthSeedOrOptionsIsRejected() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", new File("src/test/resources/wfc-static-auth.yml"));
        wireMockServer.stubFor(WireMock.options(WireMock.urlEqualTo("/error"))
                .withHeader("X-Session-Token", WireMock.equalTo("static-secret"))
                .willReturn(WireMock.noContent()));
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/bootstrap"))
                .withHeader("X-Session-Token", WireMock.equalTo("static-secret"))
                .willReturn(WireMock.unauthorized()));
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/bootstrap"))
                .withHeader("X-Session-Token", WireMock.absent())
                .willReturn(WireMock.okJson("{\"seeded\":true}")));
        wireMockServer.stubFor(WireMock.options(WireMock.urlEqualTo("/bootstrap"))
                .withHeader("X-Session-Token", WireMock.equalTo("static-secret"))
                .willReturn(WireMock.unauthorized()));
        wireMockServer.stubFor(WireMock.options(WireMock.urlEqualTo("/bootstrap"))
                .withHeader("X-Session-Token", WireMock.absent())
                .willReturn(WireMock.ok().withHeader("Allow", "POST, OPTIONS")));

        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        CatsResponse preflightOptionsResponse = serviceCaller.call(ServiceData.builder()
                .relativePath("/error")
                .contractPath("/error")
                .payload("")
                .httpMethod(HttpMethod.OPTIONS)
                .headers(Set.of())
                .contentType("application/json")
                .build());
        Assertions.assertThat(preflightOptionsResponse.getResponseCode()).isEqualTo(204);
        Assertions.assertThat(wfcAuthProvider.hasAnyRequestSucceeded()).isFalse();

        CatsResponse postResponse = serviceCaller.call(ServiceData.builder()
                .relativePath("/bootstrap")
                .contractPath("/bootstrap")
                .payload("{}")
                .httpMethod(HttpMethod.POST)
                .headers(Set.of())
                .contentType("application/json")
                .build());
        Assertions.assertThat(postResponse.getResponseCode()).isEqualTo(200);
        Assertions.assertThat(wfcAuthProvider.shouldRetryUnresolvedSeeds()).isTrue();

        CatsResponse optionsResponse = serviceCaller.call(ServiceData.builder()
                .relativePath("/bootstrap")
                .contractPath("/bootstrap")
                .payload("")
                .httpMethod(HttpMethod.OPTIONS)
                .mutationTarget(RequestTarget.httpMethod())
                .headers(Set.of())
                .contentType("application/json")
                .build());
        Assertions.assertThat(optionsResponse.getResponseCode()).isEqualTo(200);
        Assertions.assertThat(optionsResponse.getHeader("Allow").getValue()).isEqualTo("POST, OPTIONS");
    }

    @Test
    void shouldRetry429WithRetryAfterAndReturn200() {
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/rate-limited-recover"))
                .inScenario("429-to-200")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(WireMock.aResponse().withStatus(429).withHeader("Retry-After", "2").withBody("{\"error\":\"slow down\"}"))
                .willSetStateTo("RECOVERED"));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/rate-limited-recover"))
                .inScenario("429-to-200")
                .whenScenarioStateIs("RECOVERED")
                .willReturn(WireMock.okJson("{\"status\":\"ok\"}")));

        List<Long> waitedMillis = configureInstantRetryPolicy();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/rate-limited-recover").contractPath("/rate-limited-recover")
                .payload("{}").httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        Assertions.assertThat(response.isRateLimited()).isFalse();
        Assertions.assertThat(waitedMillis).containsExactly(2_000L);
        Mockito.verify(testCaseListener, Mockito.times(2)).recordRequestAttempt();
        Mockito.verify(testCaseListener).recordRequestThrottled(Mockito.anyString(), Mockito.eq(2_000L), Mockito.anyInt(), Mockito.anyInt());
        Mockito.verify(testCaseListener).recordThrottledRequestRetriedSuccessfully();
    }

    @Test
    void shouldMarkResponseRateLimitedAfterFour429Responses() {
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/rate-limited-exhausted"))
                .willReturn(WireMock.aResponse().withStatus(429).withBody("{\"error\":\"too many requests\"}")));

        List<Long> waitedMillis = configureInstantRetryPolicy();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/rate-limited-exhausted").contractPath("/rate-limited-exhausted")
                .payload("{}").httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(429);
        Assertions.assertThat(response.isRateLimited()).isTrue();
        Assertions.assertThat(response.getRateLimitRetries()).isEqualTo(3);
        Assertions.assertThat(waitedMillis).containsExactly(1_000L, 2_000L, 4_000L);
        Mockito.verify(testCaseListener, Mockito.times(4)).recordRequestAttempt();
        Mockito.verify(testCaseListener).recordRequestThrottled(Mockito.anyString(), Mockito.eq(1_000L), Mockito.anyInt(), Mockito.anyInt());
        Mockito.verify(testCaseListener, Mockito.times(2)).recordThrottledRetryAttempt(Mockito.anyLong(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.verify(testCaseListener, Mockito.never()).recordThrottledRequestRetriedSuccessfully();
    }

    @Test
    void shouldRetry503WhenRetryAfterIsPresentAndNotRetryPlain503() {
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/503-with-retry-after"))
                .inScenario("503-recover")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(WireMock.aResponse().withStatus(503).withHeader("Retry-After", "1").withBody("{}"))
                .willSetStateTo("RECOVERED"));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/503-with-retry-after"))
                .inScenario("503-recover")
                .whenScenarioStateIs("RECOVERED")
                .willReturn(WireMock.okJson("{\"status\":\"recovered\"}")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/503-plain"))
                .willReturn(WireMock.aResponse().withStatus(503).withBody("{\"error\":\"unavailable\"}")));

        List<Long> waitedMillis = configureInstantRetryPolicy();

        CatsResponse recovered = serviceCaller.call(ServiceData.builder()
                .relativePath("/503-with-retry-after").contractPath("/503-with-retry-after")
                .payload("{}").httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());
        Assertions.assertThat(recovered.getResponseCode()).isEqualTo(200);
        Assertions.assertThat(waitedMillis).containsExactly(1_000L);

        waitedMillis.clear();
        Mockito.clearInvocations(testCaseListener);

        CatsResponse plain503 = serviceCaller.call(ServiceData.builder()
                .relativePath("/503-plain").contractPath("/503-plain")
                .payload("{}").httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());
        Assertions.assertThat(plain503.getResponseCode()).isEqualTo(503);
        Assertions.assertThat(plain503.isRateLimited()).isFalse();
        Assertions.assertThat(waitedMillis).isEmpty();
        Mockito.verify(testCaseListener, Mockito.times(1)).recordRequestAttempt();
    }

    @Test
    void shouldIgnoreUnresolvedOrSentinelValuesWhenRegisteringSensitiveFields() {
        reportingArguments.resetSensitiveData();

        serviceCaller.registerSensitiveFieldIfPresent("secret", "$$MISSING", "not_found_$$MISSING");
        serviceCaller.registerSensitiveFieldIfPresent("removed", "$$REM", ServiceCaller.CATS_REMOVE_FIELD);
        serviceCaller.registerSensitiveFieldIfPresent("blank", "$$EMPTY", "   ");
        serviceCaller.registerSensitiveFieldIfPresent("valid", "Bearer $$TOKEN", "Bearer real-tok");

        Assertions.assertThat(reportingArguments.getRuntimeSensitiveFields())
                .hasSize(1)
                .first()
                .satisfies(field -> {
                    Assertions.assertThat(field.fieldPath()).isEqualTo("valid");
                    Assertions.assertThat(field.variableName()).isEqualTo("TOKEN");
                    Assertions.assertThat(field.secretValue()).isEqualTo("Bearer real-tok");
                    Assertions.assertThat(field.rawTemplate()).isEqualTo("Bearer $$TOKEN");
                });
        reportingArguments.resetSensitiveData();
    }

    @Test
    void shouldNotWaitWhenRetryAfterExceedsCap() {
        ReflectionTestUtils.setField(apiArguments, "maxRetryAfterInSec", 30);
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/rate-limited-over-cap"))
                .willReturn(WireMock.aResponse().withStatus(429).withHeader("Retry-After", "60").withBody("{}")));

        List<Long> waitedMillis = configureInstantRetryPolicy();

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/rate-limited-over-cap").contractPath("/rate-limited-over-cap")
                .payload("{}").httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(429);
        Assertions.assertThat(response.isRateLimited()).isTrue();
        Assertions.assertThat(response.getRateLimitRetries()).isZero();
        Assertions.assertThat(waitedMillis).isEmpty();
        Mockito.verify(testCaseListener, Mockito.times(1)).recordRequestAttempt();
    }

    @Test
    void shouldNotRetryWhenExpectsRateLimitOrWhenRetriesDisabled() {
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/rate-limited-expected"))
                .willReturn(WireMock.aResponse().withStatus(429).withHeader("Retry-After", "1").withBody("{}")));

        List<Long> waitedMillis = configureInstantRetryPolicy();

        CatsResponse expected429 = serviceCaller.call(ServiceData.builder()
                .relativePath("/rate-limited-expected").contractPath("/rate-limited-expected")
                .payload("{}").httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json")
                .expectsRateLimit(true).build());

        Assertions.assertThat(expected429.getResponseCode()).isEqualTo(429);
        Assertions.assertThat(expected429.isRateLimited()).isFalse();
        Assertions.assertThat(waitedMillis).isEmpty();
        Mockito.verify(testCaseListener, Mockito.times(1)).recordRequestAttempt();

        ReflectionTestUtils.setField(apiArguments, "maxRateLimitRetries", 0);
        Mockito.clearInvocations(testCaseListener);

        CatsResponse disabledRetries = serviceCaller.call(ServiceData.builder()
                .relativePath("/rate-limited-expected").contractPath("/rate-limited-expected")
                .payload("{}").httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build());

        Assertions.assertThat(disabledRetries.getResponseCode()).isEqualTo(429);
        Assertions.assertThat(disabledRetries.isRateLimited()).isFalse();
        Assertions.assertThat(waitedMillis).isEmpty();
        Mockito.verify(testCaseListener, Mockito.times(1)).recordRequestAttempt();
    }

    @Test
    void shouldSubstitutePathParamsWithFragmentsSuffixesAndJsonObjectValues() {
        ServiceData fragmentData = ServiceData.builder()
                .relativePath("/tags/{ResourceArn}#tagKeys")
                .payload("{\"ResourceArn\":\"arn:aws:appconfig:us-east-1:123456789012:app/abc\",\"tagKeys\":[\"env\"]}")
                .queryParams(Set.of("tagKeys"))
                .httpMethod(HttpMethod.DELETE)
                .build();
        String fragmentUrl = serviceCaller.constructUrl(fragmentData, fragmentData.getPayload());
        Assertions.assertThat(fragmentUrl)
                .contains("/tags/arn%3Aaws%3Aappconfig%3Aus-east-1%3A123456789012%3Aapp%2Fabc")
                .contains("tagKeys=env")
                .doesNotContain("NOT_SET");

        ServiceData suffixData = ServiceData.builder()
                .relativePath("/stream/{deviceId}/{channel}/{index}.ts")
                .payload("{\"deviceId\":15,\"channel\":7,\"index\":12}")
                .httpMethod(HttpMethod.GET)
                .build();
        String suffixUrl = serviceCaller.constructUrl(suffixData, suffixData.getPayload());
        Assertions.assertThat(suffixUrl)
                .endsWith("/stream/15/7/12.ts")
                .doesNotContain("NOT_SET")
                .doesNotContain("index=12");

        ServiceData objectPathData = ServiceData.builder()
                .relativePath("/service/lessoninfo.mvc/{lesson}")
                .payload("{\"lesson\":{\"lessonName\":\"SQLi\"}}")
                .httpMethod(HttpMethod.GET)
                .build();
        String objectPathUrl = serviceCaller.constructUrl(objectPathData, objectPathData.getPayload());
        Assertions.assertThat(objectPathUrl)
                .contains("%7B%22lessonName%22%3A%22SQLi%22%7D")
                .doesNotContain("lessonName=SQLi");
    }

    @Test
    void shouldSkipWfcAuthQueryParamsWhenBypassedByMutationTarget() {
        WfcAuthProvider mockWfc = Mockito.mock(WfcAuthProvider.class);
        Mockito.when(mockWfc.getAuthenticationQueryParamNames()).thenReturn(Set.of("api_key"));
        Mockito.when(mockWfc.applyQueryParams(Mockito.anyString(), Mockito.any(), Mockito.anyString(), Mockito.anyString()))
                .thenAnswer(inv -> inv.getArgument(0) + "?api_key=secret");
        Object originalWfc = ReflectionTestUtils.getField(serviceCaller, "wfcAuthProvider");
        ReflectionTestUtils.setField(serviceCaller, "wfcAuthProvider", mockWfc);
        try {
            ServiceData normalPut = ServiceData.builder()
                    .relativePath("/items/1")
                    .payload("{}")
                    .httpMethod(HttpMethod.PUT)
                    .build();
            ServiceData bypassedPut = ServiceData.builder()
                    .relativePath("/items/1")
                    .payload("{}")
                    .httpMethod(HttpMethod.PUT)
                    .mutationTarget(RequestTarget.query("api_key"))
                    .build();

            Assertions.assertThat(serviceCaller.constructUrl(normalPut, "{}")).contains("api_key=secret");
            Assertions.assertThat(serviceCaller.constructUrl(bypassedPut, "{}")).doesNotContain("api_key=secret");
        } finally {
            ReflectionTestUtils.setField(serviceCaller, "wfcAuthProvider", originalWfc);
        }
    }

    @Test
    void shouldSendQueryParamsWithEmptyBodyForBodylessPostOperation() throws Exception {
        ServiceData bodylessPost = ServiceData.builder()
                .relativePath("/api/activeAwardsCount")
                .payload("{\"year\":2025}")
                .queryParams(Set.of("year"))
                .httpMethod(HttpMethod.POST)
                .sendsRequestBody(false)
                .build();

        String url = serviceCaller.constructUrl(bodylessPost, bodylessPost.getPayload());
        Assertions.assertThat(url).endsWith("/api/activeAwardsCount?year=2025");

        CatsRequest request = CatsRequest.builder()
                .httpMethod("POST")
                .url(url)
                .payload(bodylessPost.getPayload())
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .sendBody(false)
                .omitRequestBody(true)
                .build();
        okhttp3.Request okHttpRequest = ReflectionTestUtils.invokeMethod(serviceCaller, "buildHttpRequest", request);
        Assertions.assertThat(okHttpRequest).isNotNull();
        Assertions.assertThat(okHttpRequest.body()).isNotNull();
        Assertions.assertThat(okHttpRequest.body().contentLength()).isZero();
        Assertions.assertThat(okHttpRequest.header("Content-Type")).isNull();
        Assertions.assertThat(request.toCurlCommand()).doesNotContain(" -d ");
    }

    @Test
    void shouldAllowSendingHeadRequestWithExplicitBody() {
        initializeParserProbeClient();
        wireMockServer.stubFor(WireMock.head(WireMock.urlEqualTo("/watchlists/wl_1/entries"))
                .willReturn(WireMock.aResponse().withStatus(405)));

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/watchlists/{watchlistId}/entries")
                .contractPath("/watchlists/{watchlistId}/entries")
                .httpMethod(HttpMethod.HEAD)
                .sendsRequestBody(true)
                .payload("{\"probe\":true}")
                .pathParamsPayload("{\"watchlistId\":\"wl_1\"}")
                .headers(Set.of())
                .contentType("application/json")
                .mutationTarget(RequestTarget.requestBody())
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(405);
        wireMockServer.verify(WireMock.headRequestedFor(WireMock.urlEqualTo("/watchlists/wl_1/entries"))
                .withRequestBody(WireMock.equalTo("{\"probe\":true}")));
    }

    @Test
    void shouldSupportRelaxedOkHttpWireCapabilities() throws Exception {
        serviceCaller.initHttpClient();
        okhttp3.OkHttpClient client = (okhttp3.OkHttpClient) ReflectionTestUtils.getField(serviceCaller, "okHttpClient");
        Assertions.assertThat(client).isNotNull();

        List<String> rawRequests = Collections.synchronizedList(new ArrayList<>());
        try (java.net.ServerSocket server = new java.net.ServerSocket(0)) {
            Thread listener = Thread.ofVirtual().start(() -> {
                for (int i = 0; i < 3; i++) {
                    try (java.net.Socket socket = server.accept()) {
                        java.io.BufferedReader reader = new java.io.BufferedReader(
                                new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            sb.append(line).append("\r\n");
                        }
                        rawRequests.add(sb.toString());
                        String httpResp = i == 2
                                ? "HTTP/1.1 204 No Content\r\nContent-Length: 5\r\nConnection: close\r\n\r\n"
                                : "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}";
                        socket.getOutputStream().write(httpResp.getBytes(StandardCharsets.UTF_8));
                        socket.getOutputStream().flush();
                    } catch (IOException _) {
                        return;
                    }
                }
            });

            String baseUrl = "http://127.0.0.1:" + server.getLocalPort() + "/api/items";

            Request rawTargetAndVersion = new Request.Builder()
                    .url(baseUrl)
                    .rawRequestTarget("/public/../admin")
                    .httpVersion("HTTP/1.0")
                    .omitHostHeader(true)
                    .method("GET", null)
                    .build();
            try (Response resp = client.newCall(rawTargetAndVersion).execute()) {
                Assertions.assertThat(resp.code()).isEqualTo(200);
            }

            Request bodylessPost = new Request.Builder()
                    .url(baseUrl)
                    .method("POST", null)
                    .build();
            try (Response resp = client.newCall(bodylessPost).execute()) {
                Assertions.assertThat(resp.code()).isEqualTo(200);
            }

            okhttp3.Headers dupContentType = new okhttp3.Headers.Builder()
                    .addUnsafeNonAscii("Content-Type", "text/plain")
                    .addUnsafeNonAscii("Content-Type", "application/json")
                    .build();
            Request dupCtAnd204 = new Request.Builder()
                    .url(baseUrl)
                    .headers(dupContentType)
                    .method("POST", okhttp3.RequestBody.create("{}".getBytes(StandardCharsets.UTF_8),
                            okhttp3.MediaType.parse("application/json")))
                    .build();
            try (Response resp = client.newCall(dupCtAnd204).execute()) {
                Assertions.assertThat(resp.code()).isEqualTo(204);
                Assertions.assertThat(resp.header("Content-Length")).isEqualTo("5");
            }

            listener.join(5000);
        }

        Assertions.assertThat(rawRequests).hasSize(3);
        Assertions.assertThat(rawRequests.get(0))
                .startsWith("GET /public/../admin HTTP/1.0\r\n")
                .doesNotContain("Host:");
        Assertions.assertThat(rawRequests.get(1))
                .startsWith("POST /api/items HTTP/1.1\r\n")
                .doesNotContain("Content-Length:")
                .doesNotContain("Transfer-Encoding:");
        Assertions.assertThat(rawRequests.get(2))
                .contains("Content-Type: text/plain\r\n")
                .contains("Content-Type: application/json\r\n");
    }

    @Test
    void shouldForwardRawRequestTargetThroughServiceCallerAndCaptureNoContentLength() throws Exception {
        serviceCaller.initHttpClient();
        List<String> rawRequests = Collections.synchronizedList(new ArrayList<>());
        String previousServer = apiArguments.getServer();
        try (java.net.ServerSocket server = new java.net.ServerSocket(0)) {
            Thread listener = Thread.ofVirtual().start(() -> {
                try (java.net.Socket socket = server.accept()) {
                    java.io.BufferedReader reader = new java.io.BufferedReader(
                            new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        sb.append(line).append("\r\n");
                    }
                    rawRequests.add(sb.toString());
                    String httpResp = "HTTP/1.1 204 No Content\r\nContent-Type: application/json\r\nContent-Length: 5\r\nConnection: close\r\n\r\n";
                    socket.getOutputStream().write(httpResp.getBytes(StandardCharsets.UTF_8));
                    socket.getOutputStream().flush();
                } catch (IOException _) {
                    // test socket closed
                }
            });

            ReflectionTestUtils.setField(apiArguments, "server", "http://127.0.0.1:" + server.getLocalPort() + "/api");
            CatsResponse response = serviceCaller.call(ServiceData.builder()
                    .relativePath("/admin/users/{id}")
                    .contractPath("/admin/users/{id}")
                    .rawRequestTarget("/cats-pub/../admin/users/{id}")
                    .httpMethod(HttpMethod.GET)
                    .payload("{\"id\":\"42\",\"filter\":\"active\"}")
                    .queryParams(Set.of("filter"))
                    .headers(Set.of())
                    .contentType("application/json")
                    .build());

            listener.join(5000);
            Assertions.assertThat(response.getResponseCode()).isEqualTo(204);
            Assertions.assertThat(response.getDeclaredContentLength()).isEqualTo(5L);
            Assertions.assertThat(response.getResponseContentType()).isEqualTo("application/json");
            Assertions.assertThat(rawRequests).hasSize(1);
            Assertions.assertThat(rawRequests.getFirst())
                    .startsWith("GET /api/cats-pub/../admin/users/42?filter=active HTTP/1.1\r\n");
        } finally {
            ReflectionTestUtils.setField(apiArguments, "server", previousServer);
        }
    }

    @Test
    void shouldReportAnonymousIdentityWhenOptionsOrBootstrapRetryRecoversWithoutAuthentication(@TempDir Path tempDir) throws Exception {
        Path wfcAuthFile = tempDir.resolve("wfc-options-retry.yml");
        Files.writeString(wfcAuthFile, """
                auth:
                  - name: userA
                    fixedHeaders:
                      - name: Authorization
                        value: Bearer secret-token
                """);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", wfcAuthFile.toFile());
        ReflectionTestUtils.setField(authArguments, "wfcAuthName", "userA");
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        wireMockServer.stubFor(WireMock.options(WireMock.urlEqualTo("/options-retry"))
                .withHeader("Authorization", WireMock.equalTo("Bearer secret-token"))
                .willReturn(WireMock.unauthorized()));
        wireMockServer.stubFor(WireMock.options(WireMock.urlEqualTo("/options-retry"))
                .withHeader("Authorization", WireMock.absent())
                .willReturn(WireMock.ok().withHeader("Allow", "GET, OPTIONS")));

        wireMockServer.stubFor(WireMock.options(WireMock.urlEqualTo("/options-fail"))
                .willReturn(WireMock.unauthorized()));

        CatsResponse recoveredOptions = serviceCaller.call(ServiceData.builder()
                .relativePath("/options-retry")
                .contractPath("/options-retry")
                .payload("")
                .httpMethod(HttpMethod.OPTIONS)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(recoveredOptions.getResponseCode()).isEqualTo(200);
        ArgumentCaptor<String> identityCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(testCaseListener, Mockito.times(2)).addIdentity(identityCaptor.capture());
        Assertions.assertThat(identityCaptor.getAllValues()).containsExactly("userA", "anonymous");

        ArgumentCaptor<CatsRequest> requestCaptor = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(testCaseListener, Mockito.times(2)).addRequest(requestCaptor.capture());
        Assertions.assertThat(requestCaptor.getAllValues().getLast().getHeaders())
                .noneMatch(header -> "Authorization".equalsIgnoreCase(header.getKey()));

        Mockito.clearInvocations(testCaseListener);
        CatsResponse failedOptions = serviceCaller.call(ServiceData.builder()
                .relativePath("/options-fail")
                .contractPath("/options-fail")
                .payload("")
                .httpMethod(HttpMethod.OPTIONS)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(failedOptions.getResponseCode()).isEqualTo(401);
        Mockito.verify(testCaseListener, Mockito.times(1)).addIdentity("userA");
    }

    @Test
    void shouldHandleBodylessPostWithPrimitiveEmptyPayloadWithoutClassCast() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/version/v1/tan/teletan"))
                .willReturn(WireMock.aResponse().withStatus(201).withBody("{\"value\":\"ABC1234\"}")));

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/version/v1/tan/teletan")
                .contractPath("/version/v1/tan/teletan")
                .payload("\"{}\"")
                .httpMethod(HttpMethod.POST)
                .sendsRequestBody(false)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(201);
    }

    @Test
    void shouldNotFollowRedirectsByDefault() {
        apiArguments.setFollowRedirects(null);
        apiArguments.setMaxRedirects(null);
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/protected-default"))
                .willReturn(WireMock.aResponse().withStatus(302).withHeader("Location", "/login-page")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/login-page"))
                .willReturn(WireMock.aResponse().withStatus(200).withBody("{\"login\":true}")));

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/protected-default")
                .contractPath("/protected-default")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(302);
        Assertions.assertThat(response.getLocationHeader()).contains("/login-page");
        Assertions.assertThat(response.hasRedirectChain()).isFalse();
        wireMockServer.verify(0, WireMock.getRequestedFor(WireMock.urlEqualTo("/login-page")));
    }

    @Test
    void shouldFollowSameOriginRedirectsWhenEnabledAndRecordChain() {
        try {
            apiArguments.setFollowRedirects(true);
            apiArguments.setMaxRedirects(5);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/items"))
                    .willReturn(WireMock.aResponse().withStatus(301).withHeader("Location", "/items/")));
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/items/"))
                    .willReturn(WireMock.aResponse().withStatus(200).withBody("{\"ok\":true}")));

            CatsResponse response = serviceCaller.call(ServiceData.builder()
                    .relativePath("/items")
                    .contractPath("/items")
                    .httpMethod(HttpMethod.GET)
                    .headers(Set.of())
                    .contentType("application/json")
                    .build());

            Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
            Assertions.assertThat(response.getRedirectChain()).hasSize(1);
            Assertions.assertThat(response.getRedirectChain().getFirst().statusCode()).isEqualTo(301);
            Assertions.assertThat(response.getRedirectChain().getFirst().location()).isEqualTo("/items/");
            Assertions.assertThat(response.getRedirectStopReason()).isEqualTo(RedirectStopReason.NONE);
            wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/items/")));
        } finally {
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
        }
    }

    @Test
    void shouldBlockCrossOriginRedirectsEvenWhenFollowRedirectsEnabled() {
        try {
            apiArguments.setFollowRedirects(true);
            apiArguments.setMaxRedirects(5);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/open-redirect"))
                    .willReturn(WireMock.aResponse().withStatus(302)
                            .withHeader("Location", "http://169.254.169.254/latest/meta-data/")));

            CatsResponse response = serviceCaller.call(ServiceData.builder()
                    .relativePath("/open-redirect")
                    .contractPath("/open-redirect")
                    .httpMethod(HttpMethod.GET)
                    .headers(Set.of(CatsHeader.builder().name("X-API-Key").value("top-secret").build()))
                    .contentType("application/json")
                    .build());

            Assertions.assertThat(response.getResponseCode()).isEqualTo(302);
            Assertions.assertThat(response.getRedirectStopReason()).isEqualTo(RedirectStopReason.CROSS_ORIGIN_BLOCKED);
            Assertions.assertThat(response.hasRedirectChain()).isFalse();
        } finally {
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
        }
    }

    @Test
    void shouldNotFollowRedirectsOnRedirectOnlyOperationsEvenWhenFollowRedirectsEnabled() {
        try {
            apiArguments.setFollowRedirects(true);
            apiArguments.setMaxRedirects(5);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/short/abc"))
                    .willReturn(WireMock.aResponse().withStatus(302).withHeader("Location", "/target-page")));
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/target-page"))
                    .willReturn(WireMock.aResponse().withStatus(200).withBody("{}")));

            CatsResponse response = serviceCaller.call(ServiceData.builder()
                    .relativePath("/short/abc")
                    .contractPath("/short/{id}")
                    .httpMethod(HttpMethod.GET)
                    .redirectOnlyOperation(true)
                    .headers(Set.of())
                    .contentType("application/json")
                    .build());

            Assertions.assertThat(response.getResponseCode()).isEqualTo(302);
            wireMockServer.verify(0, WireMock.getRequestedFor(WireMock.urlEqualTo("/target-page")));
        } finally {
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
        }
    }

    @Test
    void shouldPreservePostBodyOn308RedirectWhenEnabled() {
        try {
            apiArguments.setFollowRedirects(true);
            apiArguments.setMaxRedirects(5);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
            wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/orders"))
                    .willReturn(WireMock.aResponse().withStatus(308).withHeader("Location", "/orders/")));
            wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/orders/"))
                    .willReturn(WireMock.aResponse().withStatus(201).withBody("{\"id\":1}")));

            CatsResponse response = serviceCaller.call(ServiceData.builder()
                    .relativePath("/orders")
                    .contractPath("/orders")
                    .payload("{\"item\":\"book\"}")
                    .httpMethod(HttpMethod.POST)
                    .headers(Set.of())
                    .contentType("application/json")
                    .build());

            Assertions.assertThat(response.getResponseCode()).isEqualTo(201);
            wireMockServer.verify(1, WireMock.postRequestedFor(WireMock.urlEqualTo("/orders/"))
                    .withRequestBody(WireMock.equalTo("{\"item\":\"book\"}")));
        } finally {
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
        }
    }

    @Test
    void shouldExcludeRateLimitPermitWaitFromResponseTimeInMs() {
        try {
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
            ReflectionTestUtils.setField(apiArguments, "maxRequestsPerMinute", 60);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/fast-limited"))
                    .willReturn(WireMock.aResponse().withStatus(200).withBody("{\"ok\":true}")));

            ServiceData request = ServiceData.builder()
                    .relativePath("/fast-limited")
                    .contractPath("/fast-limited")
                    .httpMethod(HttpMethod.GET)
                    .headers(Set.of())
                    .contentType("application/json")
                    .build();
            serviceCaller.call(request);
            CatsResponse second = serviceCaller.call(request);

            Assertions.assertThat(second.getResponseCode()).isEqualTo(200);
            Assertions.assertThat(second.getResponseTimeInMs()).isLessThan(500L);
        } finally {
            ReflectionTestUtils.setField(apiArguments, "maxRequestsPerMinute", 10000);
            serviceCaller.initRateLimiter();
        }
    }

    @Test
    void shouldPreserveRedirectChainWhenLaterHopTimesOut() {
        int originalReadTimeout = apiArguments.getReadTimeout();
        int originalCallTimeout = apiArguments.getCallTimeout();
        try {
            apiArguments.setFollowRedirects(true);
            apiArguments.setMaxRedirects(5);
            ReflectionTestUtils.setField(apiArguments, "readTimeout", 1);
            apiArguments.setCallTimeout(2);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/hop-start"))
                    .willReturn(WireMock.aResponse().withStatus(302).withHeader("Location", "/hop-slow")));
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/hop-slow"))
                    .willReturn(WireMock.aResponse().withFixedDelay(1_500).withStatus(200).withBody("{}")));

            CatsResponse response = serviceCaller.call(ServiceData.builder()
                    .relativePath("/hop-start")
                    .contractPath("/hop-start")
                    .httpMethod(HttpMethod.GET)
                    .headers(Set.of())
                    .contentType("application/json")
                    .build());

            Assertions.assertThat(response.getResponseCode()).isIn(954, 959);
            Assertions.assertThat(response.getRedirectChain()).singleElement().satisfies(hop -> {
                Assertions.assertThat(hop.statusCode()).isEqualTo(302);
                Assertions.assertThat(hop.location()).isEqualTo("/hop-slow");
            });
        } finally {
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
            ReflectionTestUtils.setField(apiArguments, "readTimeout", originalReadTimeout);
            apiArguments.setCallTimeout(originalCallTimeout);
            serviceCaller.initHttpClient();
        }
    }

    @Test
    void shouldKeepRedirectTimeoutConsistentUnderRateLimiting() {
        int originalCallTimeout = apiArguments.getCallTimeout();
        try {
            apiArguments.setFollowRedirects(true);
            apiArguments.setMaxRedirects(5);
            apiArguments.setCallTimeout(1);
            ReflectionTestUtils.setField(apiArguments, "maxRequestsPerMinute", 40);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/rl-start"))
                    .willReturn(WireMock.aResponse().withStatus(302).withHeader("Location", "/rl-dest")));
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/rl-dest"))
                    .willReturn(WireMock.aResponse().withStatus(200).withBody("{\"ok\":true}")));

            ServiceData req = ServiceData.builder()
                    .relativePath("/rl-start")
                    .contractPath("/rl-start")
                    .httpMethod(HttpMethod.GET)
                    .headers(Set.of())
                    .contentType("application/json")
                    .build();

            CatsResponse first = serviceCaller.call(req);
            CatsResponse second = serviceCaller.call(req);

            Assertions.assertThat(first.getResponseCode()).isEqualTo(200);
            Assertions.assertThat(second.getResponseCode()).isEqualTo(200);
            Assertions.assertThat(second.getRedirectChain()).hasSize(1);
        } finally {
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
            apiArguments.setCallTimeout(originalCallTimeout);
            ReflectionTestUtils.setField(apiArguments, "maxRequestsPerMinute", 10000);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
        }
    }

    @Test
    void shouldPreserveRedirectChainWhenReadingFinalResponseBodyTimesOut() throws IOException {
        int originalReadTimeout = apiArguments.getReadTimeout();
        int originalCallTimeout = apiArguments.getCallTimeout();
        String originalServer = apiArguments.getServer();
        CountDownLatch callFinished = new CountDownLatch(1);
        try (ServerSocket server = new ServerSocket(0)) {
            Thread serverThread = new Thread(() -> {
                for (int i = 0; i < 2; i++) {
                    try (Socket socket = server.accept()) {
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                        String requestLine = reader.readLine();
                        String line;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            // consume headers
                        }
                        OutputStream out = socket.getOutputStream();
                        if (requestLine != null && requestLine.startsWith("GET /body-start ")) {
                            out.write("HTTP/1.1 302 Found\r\nLocation: /body-stall\r\nContent-Length: 0\r\n\r\n"
                                    .getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        } else {
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{\"partial\":"
                                    .getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            callFinished.await(5, TimeUnit.SECONDS);
                        }
                    } catch (IOException | InterruptedException _) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            apiArguments.setServer("http://localhost:" + server.getLocalPort());
            apiArguments.setFollowRedirects(true);
            apiArguments.setMaxRedirects(5);
            ReflectionTestUtils.setField(apiArguments, "readTimeout", 1);
            apiArguments.setCallTimeout(2);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();

            CatsResponse response = serviceCaller.call(ServiceData.builder()
                    .relativePath("/body-start")
                    .contractPath("/body-start")
                    .httpMethod(HttpMethod.GET)
                    .headers(Set.of())
                    .contentType("application/json")
                    .build());

            Assertions.assertThat(response.getResponseCode()).isIn(954, 959);
            Assertions.assertThat(response.getRedirectChain()).singleElement().satisfies(hop -> {
                Assertions.assertThat(hop.statusCode()).isEqualTo(302);
                Assertions.assertThat(hop.location()).isEqualTo("/body-stall");
            });
        } finally {
            callFinished.countDown();
            apiArguments.setServer(originalServer);
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
            ReflectionTestUtils.setField(apiArguments, "readTimeout", originalReadTimeout);
            apiArguments.setCallTimeout(originalCallTimeout);
            serviceCaller.initHttpClient();
        }
    }

    @Test
    void shouldMeasureResponseTimeToHeadersWithoutFinalBodyDelay() throws IOException {
        String originalServer = apiArguments.getServer();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread serverThread = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        // consume headers
                    }
                    OutputStream out = socket.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n"
                            .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    Thread.sleep(600);
                    out.write("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (IOException | InterruptedException _) {
                    Thread.currentThread().interrupt();
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            apiArguments.setServer("http://localhost:" + server.getLocalPort());
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();

            CatsResponse response = serviceCaller.call(ServiceData.builder()
                    .relativePath("/delayed-body")
                    .contractPath("/delayed-body")
                    .httpMethod(HttpMethod.GET)
                    .headers(Set.of())
                    .contentType("application/json")
                    .build());

            Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
            Assertions.assertThat(response.getBody()).isEqualTo("{\"ok\":true}");
            Assertions.assertThat(response.getResponseTimeInMs()).isLessThan(300L);
        } finally {
            apiArguments.setServer(originalServer);
            serviceCaller.initHttpClient();
        }
    }

    private List<Long> configureInstantRetryPolicy() {
        serviceCaller.initHttpClient();
        AtomicLong clockMillis = new AtomicLong(1_000_000L);
        List<Long> waitedMillis = new ArrayList<>();
        RateLimiter limiter = new RateLimiter(apiArguments.getMaxRequestsPerMinute());
        RateLimitRetryPolicy retryPolicy = new RateLimitRetryPolicy(
                apiArguments, limiter, testCaseListener, clockMillis::get, wait -> {
                    waitedMillis.add(wait);
                    clockMillis.addAndGet(wait);
                });
        serviceCaller.setRateLimitRetryPolicy(limiter, retryPolicy);
        return waitedMillis;
    }

    @Test
    void shouldRetryWithWildcardAcceptOn406RememberOperationAndKeepExplicitAcceptMutationsUntouched() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/accept-fallback"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("text/plain"))
                .willReturn(WireMock.aResponse().withStatus(406)));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/accept-fallback"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo(ContentTypeUtils.WILDCARD_MEDIA_TYPE))
                .willReturn(WireMock.okJson("{\"id\":\"report-77\"}")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/accept-fallback"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("application/cats"))
                .willReturn(WireMock.aResponse().withStatus(406)));

        CatsResponse first = serviceCaller.call(ServiceData.builder()
                .relativePath("/accept-fallback")
                .contractPath("/accept-fallback")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .acceptHeader("text/plain")
                .build());

        Assertions.assertThat(first.getResponseCode()).isEqualTo(200);
        ArgumentCaptor<CatsRequest> requestCaptor = ArgumentCaptor.forClass(CatsRequest.class);
        Mockito.verify(testCaseListener, Mockito.times(2)).addRequest(requestCaptor.capture());
        Assertions.assertThat(requestCaptor.getAllValues().getLast().getHeaders())
                .filteredOn(header -> HttpHeaders.ACCEPT.equalsIgnoreCase(header.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly(ContentTypeUtils.WILDCARD_MEDIA_TYPE);

        CatsResponse second = serviceCaller.call(ServiceData.builder()
                .relativePath("/accept-fallback")
                .contractPath("/accept-fallback")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .acceptHeader("text/plain")
                .mutationTarget(RequestTarget.query("filter"))
                .build());

        Assertions.assertThat(second.getResponseCode()).isEqualTo(200);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/accept-fallback"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("text/plain")));
        wireMockServer.verify(2, WireMock.getRequestedFor(WireMock.urlEqualTo("/accept-fallback"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo(ContentTypeUtils.WILDCARD_MEDIA_TYPE)));

        CatsResponse acceptFuzz = serviceCaller.call(ServiceData.builder()
                .relativePath("/accept-fallback")
                .contractPath("/accept-fallback")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of(CatsHeader.from(HttpHeaders.ACCEPT, "application/cats", false, null)))
                .contentType("application/json")
                .acceptHeader("text/plain")
                .mutationTarget(RequestTarget.header(HttpHeaders.ACCEPT))
                .build());

        Assertions.assertThat(acceptFuzz.getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/accept-fallback"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("application/cats")));
        wireMockServer.verify(2, WireMock.getRequestedFor(WireMock.urlEqualTo("/accept-fallback"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo(ContentTypeUtils.WILDCARD_MEDIA_TYPE)));
    }

    @ParameterizedTest
    @CsvSource({"406", "400", "500"})
    void shouldPreserveOriginal406WhenWildcardAcceptRetryDoesNotRecoverTo2xx(int retryStatus) {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        String path = "/accept-no-recover-" + retryStatus;
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo(path))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("application/json"))
                .willReturn(WireMock.aResponse().withStatus(406).withBody("not acceptable")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo(path))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo(ContentTypeUtils.WILDCARD_MEDIA_TYPE))
                .willReturn(WireMock.aResponse().withStatus(retryStatus).withBody("still failing")));

        ServiceData request = ServiceData.builder()
                .relativePath(path)
                .contractPath(path)
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .build();

        CatsResponse first = serviceCaller.call(request);
        Assertions.assertThat(first.getResponseCode()).isEqualTo(406);
        Assertions.assertThat(first.getBody()).isEqualTo("not acceptable");
        Mockito.verify(testCaseListener, Mockito.times(1)).addRequest(Mockito.any());

        CatsResponse second = serviceCaller.call(request);
        Assertions.assertThat(second.getResponseCode()).isEqualTo(406);
        wireMockServer.verify(2, WireMock.getRequestedFor(WireMock.urlEqualTo(path))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("application/json")));
    }

    @Test
    void shouldPreserveOriginal406WhenWildcardAcceptRetryEncountersIoFailure() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/accept-io-fault"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("application/json"))
                .willReturn(WireMock.aResponse().withStatus(406).withBody("initial-406")));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/accept-io-fault"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo(ContentTypeUtils.WILDCARD_MEDIA_TYPE))
                .willReturn(WireMock.aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/accept-io-fault")
                .contractPath("/accept-io-fault")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(406);
        Assertions.assertThat(response.getBody()).isEqualTo("initial-406");
        Mockito.verify(testCaseListener, Mockito.times(1)).addRequest(Mockito.any());
    }

    @Test
    void shouldNotRetryWithWildcardAcceptWhenMutatedControlledOrAlreadyWildcard() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        String[][] paths = {
                {"/no-retry-accept-mut"}, {"/no-retry-ct-mut"}, {"/no-retry-body-mut"},
                {"/no-retry-skipped"}, {"/no-retry-protected"}, {"/no-retry-explicit"},
                {"/no-retry-wildcard"}, {"/no-retry-raw"}, {"/no-retry-user-header"}
        };
        for (String[] entry : paths) {
            wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo(entry[0]))
                    .willReturn(WireMock.aResponse().withStatus(406)));
            wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo(entry[0]))
                    .willReturn(WireMock.aResponse().withStatus(406)));
        }

        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-accept-mut").contractPath("/no-retry-accept-mut")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json")
                .mutationTarget(RequestTarget.header(HttpHeaders.ACCEPT)).build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/no-retry-accept-mut")));

        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-ct-mut").contractPath("/no-retry-ct-mut")
                .httpMethod(HttpMethod.POST).payload("{}")
                .headers(Set.of(CatsHeader.from(HttpHeaders.CONTENT_TYPE, "application/cats", false, null)))
                .contentType("application/json")
                .mutationTarget(RequestTarget.header(HttpHeaders.CONTENT_TYPE)).build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.postRequestedFor(WireMock.urlEqualTo("/no-retry-ct-mut")));

        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-body-mut").contractPath("/no-retry-body-mut")
                .httpMethod(HttpMethod.POST).payload("{\"a\":\"x\"}").headers(Set.of()).contentType("application/json")
                .mutationTarget(RequestTarget.body("a")).build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.postRequestedFor(WireMock.urlEqualTo("/no-retry-body-mut")));

        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-skipped").contractPath("/no-retry-skipped")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json")
                .skippedHeaders(Set.of("accept")).build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/no-retry-skipped")));

        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-protected").contractPath("/no-retry-protected")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json")
                .protectedHeaders(Set.of("Accept")).build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/no-retry-protected")));

        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-explicit").contractPath("/no-retry-explicit")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of(CatsHeader.from("accept", "application/xml", false, null)))
                .contentType("application/json").build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/no-retry-explicit")));

        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-wildcard").contractPath("/no-retry-wildcard")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json")
                .acceptHeader(ContentTypeUtils.WILDCARD_MEDIA_TYPE).build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/no-retry-wildcard")));

        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-raw").contractPath("/no-retry-raw")
                .rawRequestTarget("/no-retry-raw")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/no-retry-raw")));

        ReflectionTestUtils.setField(filesArguments, "headers", Map.of("/no-retry-user-header", Map.of("Accept", "application/xml")));
        Assertions.assertThat(serviceCaller.call(ServiceData.builder()
                .relativePath("/no-retry-user-header").contractPath("/no-retry-user-header")
                .httpMethod(HttpMethod.GET).headers(Set.of()).contentType("application/json").build()).getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/no-retry-user-header")));
    }

    @Test
    void shouldResetWildcardAcceptCacheOnPoolClearAndObserveRecoveredResources() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/accept-tokens"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("text/plain"))
                .willReturn(WireMock.aResponse().withStatus(406)));
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/accept-tokens"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo(ContentTypeUtils.WILDCARD_MEDIA_TYPE))
                .willReturn(WireMock.created().withBody("{\"id\":\"tok-99\"}")));

        ServiceData request = ServiceData.builder()
                .relativePath("/accept-tokens")
                .contractPath("/accept-tokens")
                .httpMethod(HttpMethod.POST)
                .payload("{\"name\":\"demo\"}")
                .headers(Set.of())
                .contentType("application/json")
                .acceptHeader("text/plain")
                .build();

        CatsResponse first = serviceCaller.call(request);
        Assertions.assertThat(first.getResponseCode()).isEqualTo(201);
        Assertions.assertThat(serviceCaller.buildHeaders(request))
                .filteredOn(header -> HttpHeaders.ACCEPT.equalsIgnoreCase(header.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly(ContentTypeUtils.WILDCARD_MEDIA_TYPE);

        runtimeResourcePool.clear();
        Assertions.assertThat(serviceCaller.buildHeaders(request))
                .filteredOn(header -> HttpHeaders.ACCEPT.equalsIgnoreCase(header.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly("text/plain");
    }

    @Test
    void shouldScopeWildcardAcceptCachePerServerClearViaPoolAndNotPolluteAccessLedger() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", null);
        AccessOutcomeLedger ledger = new AccessOutcomeLedger();
        ServiceCaller callerWithLedger = new ServiceCaller(testCaseListener, filesArguments, authArguments, apiArguments,
                processingArguments, reportingArguments, wfcAuthProvider, runtimeResourcePool, filterArguments,
                new SessionHealthMonitor(wfcAuthProvider), ledger);
        callerWithLedger.initHttpClient();
        callerWithLedger.initRateLimiter();

        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/accept-scoped"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("text/plain"))
                .willReturn(WireMock.aResponse().withStatus(406)));
        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/accept-scoped"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo(ContentTypeUtils.WILDCARD_MEDIA_TYPE))
                .willReturn(WireMock.okJson("{\"ok\":true}")));

        ServiceData request = ServiceData.builder()
                .relativePath("/accept-scoped")
                .contractPath("/accept-scoped")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .acceptHeader("text/plain")
                .build();

        CatsResponse response = callerWithLedger.call(request);
        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        AccessOutcomeLedger.Operation op = new AccessOutcomeLedger.Operation("/accept-scoped", HttpMethod.GET);
        Assertions.assertThat(ledger.count(op, AccessOutcomeLedger.Identity.anonymous(), AccessOutcomeLedger.StatusClass.TWO_XX))
                .isEqualTo(1);
        Assertions.assertThat(ledger.count(op, AccessOutcomeLedger.Identity.anonymous(), AccessOutcomeLedger.StatusClass.OTHER))
                .isZero();

        String originalServer = apiArguments.getServer();
        try {
            apiArguments.setServer("http://other-server.local:9999");
            Assertions.assertThat(callerWithLedger.buildHeaders(request))
                    .filteredOn(header -> HttpHeaders.ACCEPT.equalsIgnoreCase(header.getKey()))
                    .extracting(KeyValuePair::getValue)
                    .containsExactly("text/plain");
        } finally {
            apiArguments.setServer(originalServer);
        }

        runtimeResourcePool.clear();
        Assertions.assertThat(callerWithLedger.buildHeaders(request))
                .filteredOn(header -> HttpHeaders.ACCEPT.equalsIgnoreCase(header.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly("text/plain");
    }

    @Test
    void shouldNotOverrideWfcAuthFixedAcceptHeaderOn406(@TempDir Path tempDir) throws Exception {
        Path wfcAuthFile = tempDir.resolve("wfc-accept-fixed.yml");
        Files.writeString(wfcAuthFile, """
                auth:
                  - name: userAccept
                    fixedHeaders:
                      - name: Accept
                        value: application/vnd.custom+json
                """);
        ReflectionTestUtils.setField(authArguments, "wfcAuthFile", wfcAuthFile.toFile());
        ReflectionTestUtils.setField(authArguments, "wfcAuthName", "userAccept");
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();

        wireMockServer.stubFor(WireMock.get(WireMock.urlEqualTo("/wfc-fixed-accept"))
                .willReturn(WireMock.aResponse().withStatus(406)));

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/wfc-fixed-accept")
                .contractPath("/wfc-fixed-accept")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of())
                .contentType("application/json")
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(406);
        wireMockServer.verify(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/wfc-fixed-accept"))
                .withHeader(HttpHeaders.ACCEPT, WireMock.equalTo("application/vnd.custom+json")));
    }

    @Test
    void shouldOmitEmptyMultipartBodyWhenOriginalPayloadIsAlsoEmptyEvenWithRequestBodyMutationTarget() {
        serviceCaller.initHttpClient();
        serviceCaller.initRateLimiter();
        wireMockServer.stubFor(WireMock.post(WireMock.urlEqualTo("/empty-multipart"))
                .willReturn(WireMock.aResponse().withStatus(200).withBody("{}")));

        CatsResponse response = serviceCaller.call(ServiceData.builder()
                .relativePath("/empty-multipart")
                .contractPath("/empty-multipart")
                .httpMethod(HttpMethod.POST)
                .payload("{}")
                .originalPayload("{}")
                .headers(Set.of())
                .contentType("multipart/form-data")
                .mutationTargets(List.of(RequestTarget.requestBody()))
                .build());

        Assertions.assertThat(response.getResponseCode()).isEqualTo(200);
        LoggedRequest received = lastRequestTo("/empty-multipart");
        Assertions.assertThat(received.getHeader(HttpHeaders.CONTENT_TYPE)).isNull();
        Assertions.assertThat(received.getBody()).isEmpty();
    }

}
