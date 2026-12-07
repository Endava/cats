package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.SecurityFinding;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.har.HarArchiveBuilder;
import com.endava.cats.report.wfc.WfcFaultClassifier;
import com.endava.cats.tui.model.TestResultSnapshot;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

@QuarkusTest
class AccessPolicyOraclesFixtureTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldDetect305304307AndGuardPublicOptionalAuthAgainstEmbeddedHttpServer() throws Exception {
        HttpServer server = startFixtureServer();
        try {
            int port = server.getAddress().getPort();
            Path authFile = tempDir.resolve("wfc-auth.yml");
            Files.writeString(authFile, """
                    auth:
                      - name: alice
                        fixedHeaders:
                          - name: Authorization
                            value: Bearer alice-token
                      - name: bob
                        fixedHeaders:
                          - name: Authorization
                            value: Bearer bob-token
                    """);

            AuthArguments authArgs = new AuthArguments();
            ReflectionTestUtils.setField(authArgs, "filterArguments", new FilterArguments());
            ReflectionTestUtils.setField(authArgs, "wfcAuthFile", authFile.toFile());
            ReflectionTestUtils.setField(authArgs, "wfcAuthUsers", List.of("alice", "bob"));
            ApiArguments apiArgs = new ApiArguments();
            ReflectionTestUtils.setField(apiArgs, "server", "http://localhost:" + port);
            ReflectionTestUtils.setField(apiArgs, "maxRequestsPerMinute", 10000);
            ReflectionTestUtils.setField(apiArgs, "maxResponseBytes", 1024 * 1024L);
            ProcessingArguments procArgs = new ProcessingArguments();
            FilesArguments filesArgs = new FilesArguments();
            ReportingArguments reportingArgs = new ReportingArguments();
            WfcAuthProvider wfcAuthProvider = new WfcAuthProvider(authArgs, apiArgs);
            SessionHealthMonitor healthMonitor = new SessionHealthMonitor(wfcAuthProvider);
            AccessOutcomeLedger ledger = new AccessOutcomeLedger();
            RuntimeResourcePool pool = new RuntimeResourcePool(procArgs, filesArgs);

            TestCaseListener listener = mockLiveListener();
            ServiceCaller serviceCaller = new ServiceCaller(listener, filesArgs, authArgs, apiArgs, procArgs,
                    reportingArgs, wfcAuthProvider, pool, new FilterArguments(), healthMonitor, ledger);
            serviceCaller.initHttpClient();
            serviceCaller.initRateLimiter();
            SimpleExecutor executor = new SimpleExecutor(listener, serviceCaller);
            AccessPolicySupport support = new AccessPolicySupport(
                    ledger, healthMonitor, wfcAuthProvider, apiArgs, filesArgs, serviceCaller);

            // Seed run traffic:
            // 1. /accounts: alice gets 200, anonymous gets 401 (proves /accounts is protected and alice is valid)
            serviceCaller.call(ServiceData.builder().contractPath("/accounts").relativePath("/accounts")
                    .httpMethod(HttpMethod.GET).headers(Set.of()).payload("").build());
            serviceCaller.call(ServiceData.builder().contractPath("/accounts").relativePath("/accounts")
                    .httpMethod(HttpMethod.GET).headers(Set.of()).payload("")
                    .skippedHeaders(Set.of("Authorization")).mutationTarget(RequestTarget.header("Authorization")).build());
            // 2. /a: alice gets 401 (WFC 305 candidate)
            serviceCaller.call(ServiceData.builder().contractPath("/a").relativePath("/a")
                    .httpMethod(HttpMethod.GET).headers(Set.of()).payload("").build());
            // 3. POST /orders as alice creates order 42 (owned resource for systematic 304 check as secondary bob)
            serviceCaller.call(ServiceData.builder().contractPath("/orders").relativePath("/orders")
                    .httpMethod(HttpMethod.POST).contentType("application/json").headers(Set.of()).payload("{\"item\":\"book\"}").build());
            // 4. /admin: alice gets 403 (WFC 307 candidate)
            serviceCaller.call(ServiceData.builder().contractPath("/admin").relativePath("/admin")
                    .httpMethod(HttpMethod.GET).headers(Set.of()).payload("").build());
            // 5. /public: anonymous gets 200, invalid tampered token gets 401 (MUST NOT trigger 307)
            serviceCaller.call(ServiceData.builder().contractPath("/public").relativePath("/public")
                    .httpMethod(HttpMethod.GET).headers(Set.of()).payload("")
                    .skippedHeaders(Set.of("Authorization")).mutationTarget(RequestTarget.header("Authorization")).build());
            serviceCaller.call(ServiceData.builder().contractPath("/public").relativePath("/public")
                    .httpMethod(HttpMethod.GET)
                    .headers(Set.of(CatsHeader.builder().name("Authorization").value("Bearer invalid-token").build()))
                    .payload("").mutationTarget(RequestTarget.header("Authorization")).build());

            // Verify identity recorded on TestCaseListener during calls
            Mockito.verify(listener, Mockito.atLeastOnce()).addIdentity("alice");
            Mockito.verify(listener, Mockito.atLeastOnce()).addIdentity("anonymous");

            // Run 305 oracle on /a -> expect WARN with AUTHENTICATED_REJECTED_AS_ANONYMOUS
            AuthenticatedRejectedAsAnonymousFuzzer fuzzer305 = new AuthenticatedRejectedAsAnonymousFuzzer(executor, listener, support);
            FuzzingData dataA = fuzzingData("/a", HttpMethod.GET);
            fuzzer305.fuzz(dataA);
            Mockito.verify(listener).reportResultWarn(Mockito.any(), Mockito.eq(dataA),
                    Mockito.eq(Reason.AUTHENTICATED_REJECTED_AS_ANONYMOUS.value()), Mockito.anyString(),
                    Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

            // Run 304 oracle on /orders/{id} -> systematic multi-identity probe as bob on order 42 (403) vs missing (404) -> expect WARN
            ResourceExistenceLeakageFuzzer fuzzer304 = new ResourceExistenceLeakageFuzzer(executor, listener, support, pool);
            FuzzingData dataOrders = fuzzingData("/orders/{id}", HttpMethod.GET);
            fuzzer304.fuzz(dataOrders);
            Mockito.verify(listener).reportResultWarn(Mockito.any(), Mockito.eq(dataOrders),
                    Mockito.eq(Reason.RESOURCE_EXISTENCE_LEAKED.value()), Mockito.anyString(),
                    Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
            Mockito.verify(listener, Mockito.atLeastOnce()).addIdentity("bob");

            // Run 307 oracle on /admin -> expect CONFIRMED security finding
            AnonymousAccessWhereDeniedFuzzer fuzzer307 = new AnonymousAccessWhereDeniedFuzzer(executor, listener, support);
            FuzzingData dataAdmin = fuzzingData("/admin", HttpMethod.GET);
            fuzzer307.fuzz(dataAdmin);
            ArgumentCaptor<SecurityFinding> findingCaptor = ArgumentCaptor.forClass(SecurityFinding.class);
            Mockito.verify(listener).reportSecurityFinding(Mockito.any(), Mockito.eq(dataAdmin), Mockito.any(), findingCaptor.capture());
            Assertions.assertThat(findingCaptor.getValue().reason()).isEqualTo(Reason.ANONYMOUS_ACCESS_WHERE_DENIED.value());
            Assertions.assertThat(findingCaptor.getValue().confidence()).isEqualTo(FindingConfidence.CONFIRMED);

            // Run 307 oracle on /public -> MUST NOT fire (optional-auth negative guard)
            FuzzingData dataPublic = fuzzingData("/public", HttpMethod.GET);
            fuzzer307.fuzz(dataPublic);
            Mockito.verify(listener, Mockito.never()).reportSecurityFinding(Mockito.any(), Mockito.eq(dataPublic), Mockito.any(), Mockito.any());

            // Verify identity propagates cleanly into Summary, HAR, TUI snapshot, and WFC classification
            CatsTestCase sample = new CatsTestCase();
            sample.setTestId("Test 1");
            sample.setFuzzer("AnonymousAccessWhereDeniedFuzzer");
            sample.setResult("error");
            sample.setResultReason(Reason.ANONYMOUS_ACCESS_WHERE_DENIED.value());
            sample.setConfidence(FindingConfidence.CONFIRMED);
            sample.setIdentity("bob");
            sample.setContractPath("/admin");
            sample.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost:" + port + "/admin").build());
            sample.setResponse(CatsResponse.builder().responseCode(200).body("{}").build());

            CatsTestCaseSummary summary = CatsTestCaseSummary.fromCatsTestCase(sample);
            Assertions.assertThat(summary.getIdentity()).isEqualTo("bob");
            Assertions.assertThat(WfcFaultClassifier.classify(summary, sample))
                    .extracting(com.webfuzzing.commons.report.FaultCategoryId::getCode)
                    .containsExactly(307);
            Assertions.assertThat(HarArchiveBuilder.toEntry(sample, reportingArgs))
                    .isPresent().get().extracting(e -> e.cats().identity()).isEqualTo("bob");
            Assertions.assertThat(TestResultSnapshot.from(sample, reportingArgs).identity()).isEqualTo("bob");
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer startFixtureServer() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/accounts", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            int status = ("Bearer alice-token".equals(auth) || "Bearer bob-token".equals(auth)) ? 200 : 401;
            sendJson(exchange, status, "{\"account\":\"ok\"}");
        });
        server.createContext("/a", exchange -> sendJson(exchange, 401, "{\"error\":\"unauthorized\"}"));
        server.createContext("/orders", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod()) && "/orders".equals(path)) {
                exchange.getResponseHeaders().add("Location", "/orders/42");
                sendJson(exchange, 201, "{\"id\":42}");
                return;
            }
            if ("/orders/42".equals(path)) {
                int status = "Bearer alice-token".equals(auth) ? 200 : 403;
                sendJson(exchange, status, status == 200 ? "{\"id\":42}" : "{\"error\":\"forbidden\"}");
                return;
            }
            sendJson(exchange, 404, "{\"error\":\"not found\"}");
        });
        server.createContext("/admin", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            int status = auth == null ? 200 : 403;
            sendJson(exchange, status, status == 200 ? "{\"admin\":true}" : "{\"error\":\"forbidden\"}");
        });
        server.createContext("/public", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth == null || "Bearer alice-token".equals(auth) || "Bearer bob-token".equals(auth)) {
                sendJson(exchange, 200, "{\"public\":true}");
            } else {
                sendJson(exchange, 401, "{\"error\":\"invalid token\"}");
            }
        });
        server.start();
        return server;
    }

    private static void sendJson(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @SuppressWarnings("unchecked")
    private static TestCaseListener mockLiveListener() {
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        Mockito.when(listener.getTestIdentifier()).thenReturn("fixture-trace");
        Mockito.when(listener.shouldContinueExecution(Mockito.any(), Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            Runnable action = inv.getArgument(2);
            action.run();
            return null;
        }).when(listener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(Runnable.class), Mockito.any());
        Mockito.when(listener.callPreservingCurrentExchange(Mockito.any(Supplier.class)))
                .thenAnswer(inv -> ((Supplier<CatsResponse>) inv.getArgument(0)).get());
        return listener;
    }

    private static FuzzingData fuzzingData(String path, HttpMethod method) {
        return FuzzingData.builder()
                .path(path)
                .contractPath(path)
                .method(method)
                .payload("")
                .headers(Set.of())
                .queryParams(Set.of())
                .requestContentTypes(List.of("application/json"))
                .responseContentTypes(java.util.Map.of("200", List.of("application/json")))
                .build();
    }
}
