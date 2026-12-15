package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.AccessOutcomeLedger.Identity;
import com.endava.cats.auth.session.AccessOutcomeLedger.Observation;
import com.endava.cats.auth.session.AccessOutcomeLedger.Operation;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.SecurityFinding;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class AnonymousAccessWhereDeniedFuzzerTest {
    private SimpleExecutor simpleExecutor;
    private TestCaseListener testCaseListener;
    private AccessOutcomeLedger ledger;
    private WfcAuthProvider wfcAuthProvider;
    private SessionHealthMonitor sessionHealthMonitor;
    private AnonymousAccessWhereDeniedFuzzer fuzzer;

    @BeforeEach
    void setup() {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        testCaseListener = Mockito.mock(TestCaseListener.class);
        ledger = new AccessOutcomeLedger();
        wfcAuthProvider = Mockito.mock(WfcAuthProvider.class);
        Mockito.when(wfcAuthProvider.isEnabled()).thenReturn(true);
        Mockito.when(wfcAuthProvider.getAuthenticationQueryParamNames()).thenReturn(Set.of());
        ServiceCaller serviceCaller = Mockito.mock(ServiceCaller.class);
        Mockito.when(serviceCaller.getAuthenticationHeaderNames()).thenReturn(Set.of("Authorization"));
        Mockito.when(serviceCaller.getAuthenticationQueryParamNames()).thenReturn(Set.of());
        sessionHealthMonitor = Mockito.spy(new SessionHealthMonitor(wfcAuthProvider));
        ApiArguments apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");
        AccessPolicySupport support = new AccessPolicySupport(
                ledger, sessionHealthMonitor, wfcAuthProvider, apiArguments, new FilesArguments(), serviceCaller);
        fuzzer = new AnonymousAccessWhereDeniedFuzzer(simpleExecutor, testCaseListener, support);
    }

    @Test
    void shouldSkipOptionalAuthEndpointWhenCredentialsAreNotProvenValid() {
        ledger.recordObservation(obs("/public", HttpMethod.GET, Identity.identified("invalid"), 401, "http://localhost:8080/public", ""));
        ledger.recordObservation(obs("/public", HttpMethod.GET, Identity.anonymous(), 200, "http://localhost:8080/public", ""));

        fuzzer.fuzz(fuzzingData("/public", HttpMethod.GET));

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldReportConfirmedSecurityFindingWhenAnonymousReplayReturns2xxAndProofYReproduces() {
        seedProvenDenied("bob", "/admin", HttpMethod.GET, 403, "");
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(200).body("{}").build());

        FuzzingData data = fuzzingData("/admin", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> ctxCaptor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(ctxCaptor.capture());
        Assertions.assertThat(ctxCaptor.getValue().getSkippedHeaders()).contains("Authorization");
        Assertions.assertThat(ctxCaptor.getValue().isAddUserHeaders()).isFalse();

        CatsResponse anon200 = CatsResponse.builder().responseCode(200).body("{\"users\":[]}").build();
        ctxCaptor.getValue().getResponseProcessor().accept(anon200, data);

        ArgumentCaptor<SecurityFinding> findingCaptor = ArgumentCaptor.forClass(SecurityFinding.class);
        Mockito.verify(testCaseListener).reportSecurityFinding(Mockito.any(), Mockito.eq(data), Mockito.eq(anon200), findingCaptor.capture());
        Assertions.assertThat(findingCaptor.getValue().reason()).isEqualTo(Reason.ANONYMOUS_ACCESS_WHERE_DENIED.value());
        Assertions.assertThat(findingCaptor.getValue().confidence()).isEqualTo(FindingConfidence.CONFIRMED);
    }

    @Test
    void shouldUseOtherUserValidRequestAsFallbackWhenInitialAnonymousReplayReturns400() {
        seedProvenDenied("bob", "/admin/items", HttpMethod.POST, 403, "{\"bad\":true}");
        ledger.recordObservation(obs("/admin/items", HttpMethod.POST, Identity.identified("alice"), 201,
                "http://localhost:8080/admin/items", "{\"name\":\"valid\"}"));

        CatsResponse fallbackAnon201 = CatsResponse.builder().responseCode(201).body("{\"id\":1}").build();
        CatsResponse proof200 = CatsResponse.builder().responseCode(200).body("{}").build();
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(fallbackAnon201, proof200);

        FuzzingData data = fuzzingData("/admin/items", HttpMethod.POST);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> ctxCaptor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(ctxCaptor.capture());
        ctxCaptor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(400).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportSecurityFinding(Mockito.any(), Mockito.eq(data),
                Mockito.eq(fallbackAnon201), Mockito.any(SecurityFinding.class));
    }

    @Test
    void shouldReportInfoWhenAnonymousRejectedOrProofYInvalidAndErrorOn5xx() {
        seedProvenDenied("bob", "/admin", HttpMethod.GET, 403, "");
        FuzzingData data = fuzzingData("/admin", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> ctxCaptor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(ctxCaptor.capture());

        ctxCaptor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(401).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data), Mockito.contains("access control enforced"), Mockito.any());

        ctxCaptor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(500).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.SERVER_ERROR.value()), Mockito.anyString(), Mockito.any());

        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(401).body("{}").build());
        ctxCaptor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(200).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data), Mockito.contains("Inconclusive"), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldMarkNonJsonFormEncodedSnapshotPayloadAsValidJsonFalseOnReplay() {
        seedProvenDenied("bob", "/form/action", HttpMethod.POST, 403, "username=foo&password=bar");

        FuzzingData data = fuzzingData("/form/action", HttpMethod.POST);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> ctxCaptor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(ctxCaptor.capture());
        Assertions.assertThat(ctxCaptor.getValue().isValidJson()).isFalse();
        Assertions.assertThat(ctxCaptor.getValue().getPayload()).isEqualTo("username=foo&password=bar");
    }

    @Test
    void shouldExposeMetadata() {
        Assertions.assertThat(fuzzer.description()).contains("2xx");
        Assertions.assertThat(fuzzer).hasToString("AnonymousAccessWhereDeniedFuzzer");
        Assertions.assertThat(fuzzer.skipForHttpMethods()).containsExactly(HttpMethod.OPTIONS, HttpMethod.TRACE);
    }

    @Test
    void shouldDeduplicateOperationsAndHandleThrottledLostSessionAndPriorAnonNote() {
        seedProvenDenied("alice", "/secret", HttpMethod.GET, 401, "");
        ledger.recordObservation(obs("/secret", HttpMethod.GET, Identity.anonymous(), 200, "http://localhost:8080/secret", "{}"));
        FuzzingData data = fuzzingData("/secret", HttpMethod.GET);

        fuzzer.fuzz(data);
        fuzzer.fuzz(data); // deduplicated!
        ArgumentCaptor<SimpleExecutorContext> ctxCaptor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(1)).execute(ctxCaptor.capture());

        // Throttled 429 anonymous replay -> inconclusive
        ctxCaptor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(429).body("").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data), Mockito.contains("throttled or empty"));

        // Proof replay returns null -> inconclusive
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(null);
        ctxCaptor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(200).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("could not be confirmed valid"), Mockito.any(), Mockito.any(), Mockito.eq("null"));

        // Valid proof with prior anonymous success note -> confirmed security finding
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(200).body("{}").build());
        ctxCaptor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(200).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportSecurityFinding(Mockito.any(), Mockito.eq(data), Mockito.any(),
                Mockito.argThat(finding -> finding.message().contains("also observed 2xx anonymously")));

        // Session lost mid-probe -> inconclusive
        Mockito.doReturn(true).when(sessionHealthMonitor).isSessionLost("alice");
        ctxCaptor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(200).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("was reported lost"), Mockito.eq("alice"));
    }

    private void seedProvenDenied(String user, String path, HttpMethod method, int status, String body) {
        ledger.recordObservation(obs(path, method, Identity.identified(user), status, "http://localhost:8080" + path, body));
        ledger.recordObservation(obs("/accounts", HttpMethod.GET, Identity.identified(user), 200, "http://localhost:8080/accounts", ""));
        ledger.recordObservation(obs("/accounts", HttpMethod.GET, Identity.anonymous(), 401, "http://localhost:8080/accounts", ""));
    }

    private static Observation obs(String path, HttpMethod method, Identity identity, int status, String url, String body) {
        return new Observation(new Operation(path, method), identity, status, url, List.of(), body, null, Map.of(), true, 1L);
    }

    private static FuzzingData fuzzingData(String path, HttpMethod method) {
        return FuzzingData.builder().path(path).contractPath(path).method(method).payload("").build();
    }
}
