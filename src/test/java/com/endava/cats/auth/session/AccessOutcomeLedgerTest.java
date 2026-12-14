package com.endava.cats.auth.session;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger.Identity;
import com.endava.cats.auth.session.AccessOutcomeLedger.Observation;
import com.endava.cats.auth.session.AccessOutcomeLedger.Operation;
import com.endava.cats.auth.session.AccessOutcomeLedger.StatusClass;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.KeyValuePair;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class AccessOutcomeLedgerTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldStoreSnapshotsIgnoreTamperedAndTrackProtectedAndSuccessfulOperations() {
        AccessOutcomeLedger ledger = new AccessOutcomeLedger();
        Operation accounts = new Operation("/accounts", HttpMethod.GET);
        Operation orders = new Operation("/orders/{id}", HttpMethod.GET);
        Identity alice = Identity.identified("alice");

        ledger.recordObservation(obs(accounts, Identity.tampered(), 401, "http://localhost/accounts", Map.of(), true));
        Assertions.assertThat(ledger.isProvenProtected(accounts)).isFalse();
        Assertions.assertThat(ledger.identifiedUsers()).isEmpty();

        ledger.recordObservation(obs(accounts, Identity.anonymous(), 401, "http://localhost/accounts", Map.of(), true));
        ledger.recordObservation(obs(accounts, alice, 200, "http://localhost/accounts", Map.of(), true));
        Assertions.assertThat(ledger.isProvenProtected(accounts)).isTrue();
        Assertions.assertThat(ledger.successfulFor(alice)).containsExactly(accounts);
        Assertions.assertThat(ledger.identifiedUsers()).containsExactly((Identity.Identified) alice);
        Assertions.assertThat(ledger.first(accounts, alice, StatusClass.TWO_XX)).isPresent();

        ledger.recordObservation(obs(orders, alice, 403, "http://localhost/orders/42", Map.of("id", "42"), true));
        ledger.recordObservation(obs(orders, alice, 404, "http://localhost/orders/42", Map.of("id", "42"), true));
        ledger.recordObservation(obs(orders, alice, 404, "http://localhost/orders/77", Map.of("id", "77"), true));
        Assertions.assertThat(ledger.first(orders, alice, StatusClass.NOT_FOUND))
                .get().extracting(AccessOutcomeLedger.Snapshot::url).isEqualTo("http://localhost/orders/77");

        long gen = ledger.generation();
        ledger.clear();
        Assertions.assertThat(ledger.generation()).isEqualTo(gen + 1);
        Assertions.assertThat(ledger.identifiedUsers()).isEmpty();
    }

    @Test
    void shouldRespectOperationIdentityAndBodySizeBounds() {
        AccessOutcomeLedger ledger = new AccessOutcomeLedger();
        Operation op = new Operation("/items", HttpMethod.POST);
        String oversized = "x".repeat(AccessOutcomeLedger.MAX_BODY_LENGTH + 10);
        ledger.recordObservation(new Observation(op, Identity.identified("u1"), 200, "http://localhost/items",
                List.of(), oversized, null, Map.of(), true, 1L));
        Assertions.assertThat(ledger.count(op, Identity.identified("u1"), StatusClass.TWO_XX)).isEqualTo(1);
        Assertions.assertThat(ledger.first(op, Identity.identified("u1"), StatusClass.TWO_XX)).isEmpty();

        for (int i = 0; i < AccessOutcomeLedger.MAX_OPERATIONS + 20; i++) {
            ledger.recordObservation(obs(new Operation("/op/" + i, HttpMethod.GET), Identity.identified("u1"), 200,
                    "http://localhost/op/" + i, Map.of(), true));
        }
        Assertions.assertThat(ledger.successfulFor(Identity.identified("u1")))
                .hasSize(AccessOutcomeLedger.MAX_OPERATIONS);

        ledger.recordObservation(obs(op, Identity.identified("u1"), 200, "http://localhost/items", Map.of(), true));
        Assertions.assertThat(ledger.count(op, Identity.identified("u1"), StatusClass.TWO_XX)).isEqualTo(2);
        Assertions.assertThat(ledger.first(op, Identity.identified("u1"), StatusClass.TWO_XX)).isPresent();

        // Null guards, OTHER status class, snapshotsFor, tampered successfulFor, unmodified replacement, identity cap
        Assertions.assertThat(ledger.first(null, Identity.anonymous(), StatusClass.TWO_XX)).isEmpty();
        Assertions.assertThat(ledger.first(op, null, StatusClass.TWO_XX)).isEmpty();
        Assertions.assertThat(ledger.first(op, Identity.anonymous(), null)).isEmpty();
        Assertions.assertThat(ledger.isProvenProtected(null)).isFalse();
        Assertions.assertThat(ledger.successfulFor(null)).isEmpty();
        Assertions.assertThat(ledger.successfulFor(Identity.tampered())).isEmpty();
        Assertions.assertThat(ledger.snapshotsFor(null, StatusClass.TWO_XX)).isEmpty();
        Assertions.assertThat(ledger.snapshotsFor(op, null)).isEmpty();
        Assertions.assertThat(ledger.snapshotsFor(new Operation("/absent", HttpMethod.GET), StatusClass.TWO_XX)).isEmpty();
        Assertions.assertThat(ledger.snapshotsFor(op, StatusClass.TWO_XX)).hasSize(1);
        Assertions.assertThat(ledger.count(null, Identity.anonymous(), StatusClass.TWO_XX)).isZero();
        Assertions.assertThat(ledger.count(op, null, StatusClass.TWO_XX)).isZero();
        Assertions.assertThat(ledger.count(op, Identity.anonymous(), null)).isZero();

        AccessOutcomeLedger freshLedger = new AccessOutcomeLedger();
        Operation modOp = new Operation("/mod", HttpMethod.POST);
        freshLedger.recordObservation(obs(modOp, Identity.identified("u2"), 500, "http://localhost/mod", Map.of(), false));
        Assertions.assertThat(freshLedger.first(modOp, Identity.identified("u2"), StatusClass.OTHER)).isEmpty();

        freshLedger.recordObservation(obs(modOp, Identity.identified("u2"), 200, "http://localhost/mod-fuzzed", Map.of(), false));
        freshLedger.recordObservation(obs(modOp, Identity.identified("u2"), 200, "http://localhost/mod-clean", Map.of(), true));
        Assertions.assertThat(freshLedger.first(modOp, Identity.identified("u2"), StatusClass.TWO_XX))
                .get().extracting(AccessOutcomeLedger.Snapshot::url).isEqualTo("http://localhost/mod-clean");

        Operation manyIdsOp = new Operation("/many-ids", HttpMethod.GET);
        for (int i = 0; i < AccessOutcomeLedger.MAX_IDENTITIES_PER_OPERATION + 5; i++) {
            freshLedger.recordObservation(obs(manyIdsOp, Identity.identified("user-" + i), 200,
                    "http://localhost/many-ids", Map.of(), true));
        }
        Assertions.assertThat(freshLedger.snapshotsFor(manyIdsOp, StatusClass.TWO_XX))
                .hasSize(AccessOutcomeLedger.MAX_IDENTITIES_PER_OPERATION);
    }

    @Test
    void shouldClassifyIntactAnonymousTamperedAndBootstrapThroughRealServiceCaller() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/bootstrap", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            int status = auth == null ? 200 : 401;
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.createContext("/accounts", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            int status = "Bearer alice-token".equals(auth) ? 200 : 401;
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.createContext("/admin", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            int status = "Bearer alice-token".equals(auth) ? 403 : 200;
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            Path authFile = tempDir.resolve("wfc.yml");
            Files.writeString(authFile, """
                    auth:
                      - name: alice
                        fixedHeaders:
                          - name: Authorization
                            value: Bearer alice-token
                    """);
            AuthArguments authArgs = new AuthArguments();
            ReflectionTestUtils.setField(authArgs, "filterArguments", new FilterArguments());
            ReflectionTestUtils.setField(authArgs, "wfcAuthFile", authFile.toFile());
            ApiArguments apiArgs = new ApiArguments();
            ReflectionTestUtils.setField(apiArgs, "server", "http://localhost:" + port);
            ReflectionTestUtils.setField(apiArgs, "maxRequestsPerMinute", 10000);
            ReflectionTestUtils.setField(apiArgs, "maxResponseBytes", 1024 * 1024L);
            WfcAuthProvider wfcProvider = new WfcAuthProvider(authArgs, apiArgs);
            SessionHealthMonitor healthMonitor = new SessionHealthMonitor(wfcProvider);
            AccessOutcomeLedger ledger = new AccessOutcomeLedger();
            TestCaseListener listener = Mockito.mock(TestCaseListener.class);
            Mockito.when(listener.getTestIdentifier()).thenReturn("trace-1");
            ProcessingArguments procArgs = new ProcessingArguments();
            FilesArguments filesArgs = new FilesArguments();
            ServiceCaller caller = new ServiceCaller(listener, filesArgs, authArgs, apiArgs, procArgs,
                    new ReportingArguments(), wfcProvider, new RuntimeResourcePool(procArgs, filesArgs),
                    new FilterArguments(), healthMonitor, ledger);
            caller.initHttpClient();
            caller.initRateLimiter();

            // 1. Bootstrap call before any 2XX: initial 401 + anonymous retry 200 must NOT feed the ledger
            caller.call(ServiceData.builder()
                    .contractPath("/bootstrap").relativePath("/bootstrap").httpMethod(HttpMethod.GET)
                    .headers(Set.of()).payload("").build());
            Assertions.assertThat(ledger.identifiedUsers()).isEmpty();
            Assertions.assertThat(ledger.first(new Operation("/bootstrap", HttpMethod.GET), Identity.anonymous(), StatusClass.TWO_XX))
                    .isEmpty();

            // 2. First intact 2XX completes bootstrap and records IDENTIFIED("alice") with credentials stripped
            caller.call(ServiceData.builder()
                    .contractPath("/accounts").relativePath("/accounts").httpMethod(HttpMethod.GET)
                    .headers(Set.of()).payload("").build());
            Assertions.assertThat(ledger.first(new Operation("/accounts", HttpMethod.GET), Identity.identified("alice"), StatusClass.TWO_XX))
                    .isPresent()
                    .get().satisfies(snap -> Assertions.assertThat(snap.headers())
                            .extracting(KeyValuePair::getKey)
                            .noneMatch("Authorization"::equalsIgnoreCase));

            // 3. Anonymous request (auth header skipped) records ANONYMOUS
            caller.call(ServiceData.builder()
                    .contractPath("/admin").relativePath("/admin").httpMethod(HttpMethod.GET)
                    .headers(Set.of()).payload("")
                    .skippedHeaders(Set.of("Authorization"))
                    .mutationTarget(RequestTarget.header("Authorization")).build());
            Assertions.assertThat(ledger.first(new Operation("/admin", HttpMethod.GET), Identity.anonymous(), StatusClass.TWO_XX))
                    .isPresent();

            // 4. Tampered auth header (mutated Authorization still sent) is ignored as TAMPERED
            caller.call(ServiceData.builder()
                    .contractPath("/accounts").relativePath("/accounts").httpMethod(HttpMethod.GET)
                    .headers(Set.of(CatsHeader.builder().name("Authorization").value("Bearer bogus").build()))
                    .payload("")
                    .mutationTarget(RequestTarget.header("Authorization")).build());
            Assertions.assertThat(ledger.count(new Operation("/accounts", HttpMethod.GET), Identity.identified("alice"), StatusClass.UNAUTHORIZED))
                    .isZero();
            Assertions.assertThat(ledger.count(new Operation("/accounts", HttpMethod.GET), Identity.anonymous(), StatusClass.UNAUTHORIZED))
                    .isZero();
        } finally {
            server.stop(0);
        }
    }

    private static Observation obs(Operation op, Identity identity, int status, String url,
                                   Map<String, String> pathParams, boolean unmodified) {
        return new Observation(op, identity, status, url, List.of(), "", null, pathParams, unmodified, 1L);
    }
}
