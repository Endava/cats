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
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class AuthenticatedRejectedAsAnonymousFuzzerTest {
    private SimpleExecutor simpleExecutor;
    private TestCaseListener testCaseListener;
    private AccessOutcomeLedger ledger;
    private SessionHealthMonitor sessionHealthMonitor;
    private WfcAuthProvider wfcAuthProvider;
    private ApiArguments apiArguments;
    private AuthenticatedRejectedAsAnonymousFuzzer fuzzer;

    @BeforeEach
    void setup() {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        testCaseListener = Mockito.mock(TestCaseListener.class);
        ledger = new AccessOutcomeLedger();
        wfcAuthProvider = Mockito.mock(WfcAuthProvider.class);
        Mockito.when(wfcAuthProvider.isEnabled()).thenReturn(true);
        Mockito.when(wfcAuthProvider.getAuthenticationQueryParamNames()).thenReturn(Set.of());
        sessionHealthMonitor = new SessionHealthMonitor(wfcAuthProvider);
        apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");
        AccessPolicySupport support = new AccessPolicySupport(
                ledger, sessionHealthMonitor, wfcAuthProvider, apiArguments, new FilesArguments(), Mockito.mock(ServiceCaller.class));
        fuzzer = new AuthenticatedRejectedAsAnonymousFuzzer(simpleExecutor, testCaseListener, support);
    }

    @Test
    void shouldSkipWhenNotEligible() {
        ledger.recordObservation(obs("/reports", HttpMethod.GET, Identity.identified("alice"), 401, "http://localhost:8080/reports"));
        // Y is 200 for alice, but NOT proven protected (no 401/403 on Y)
        ledger.recordObservation(obs("/public", HttpMethod.GET, Identity.identified("alice"), 200, "http://localhost:8080/public"));

        fuzzer.fuzz(fuzzingData("/reports", HttpMethod.GET));

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldWarnWhen401ReproducesAndProtectedYReturns2xx() {
        seedEligibleEvidence("alice");
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(200).body("{}").build());

        FuzzingData data = fuzzingData("/reports", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        Mockito.verify(wfcAuthProvider).requestReauthentication("alice");
        Assertions.assertThat(captor.getValue().getIdentity()).isEqualTo("alice");

        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(401).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.AUTHENTICATED_REJECTED_AS_ANONYMOUS.value()), Mockito.anyString(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Bearer realm=\"api\", error=\"insufficient_scope\", scope=\"admin:read\"",
            "Bearer error=\"insufficient_user_authentication\", acr_values=\"mfa\""
    })
    void shouldReportInfoWhen401CarriesRfc6750OrRfc9470ScopeOrStepUpChallenge(String challenge) {
        seedEligibleEvidence("alice");
        FuzzingData data = fuzzingData("/reports", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        CatsResponse response401 = CatsResponse.builder()
                .responseCode(401)
                .headers(List.of(
                        new KeyValuePair<>("WWW-Authenticate", "Basic realm=\"api\""),
                        new KeyValuePair<>("WWW-Authenticate", challenge)))
                .body("{}")
                .build();
        captor.getValue().getResponseProcessor().accept(response401, data);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("OAuth2 scope or step-up auth"), Mockito.eq("alice"));
        Mockito.verify(simpleExecutor, Mockito.never()).replay(Mockito.any());
        Mockito.verify(testCaseListener, Mockito.never()).reportResultWarn(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldReportInfoWhenReplayDoesNotReproduce401() {
        seedEligibleEvidence("alice");
        FuzzingData data = fuzzingData("/reports", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data), Mockito.contains("instead of 401"), Mockito.any(), Mockito.any());
        Mockito.verify(simpleExecutor, Mockito.never()).replay(Mockito.any());
    }

    @Test
    void shouldReportInconclusiveWhenProofYReturnsNon2xxOr429() {
        seedEligibleEvidence("alice");
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(401).body("{}").build());

        FuzzingData data = fuzzingData("/reports", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(401).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data), Mockito.contains("Inconclusive"), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.never()).reportResultWarn(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldReportErrorWhenReplayReturns5xx() {
        seedEligibleEvidence("alice");
        FuzzingData data = fuzzingData("/reports", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(500).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.SERVER_ERROR.value()), Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldSkipWhenSessionIsLostOrEntryIsDead() {
        seedEligibleEvidence("alice");
        Mockito.when(wfcAuthProvider.isEntryDead("alice")).thenReturn(true);

        fuzzer.fuzz(fuzzingData("/reports", HttpMethod.GET));

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldSkipLoginEndpointsWhere401ReflectsInvalidBodyCredentials() {
        ledger.recordObservation(obs("/api/auth/login", HttpMethod.POST, Identity.identified("alice"), 401, "http://localhost:8080/api/auth/login"));
        ledger.recordObservation(obs("/accounts", HttpMethod.GET, Identity.identified("alice"), 200, "http://localhost:8080/accounts"));
        ledger.recordObservation(obs("/accounts", HttpMethod.GET, Identity.anonymous(), 401, "http://localhost:8080/accounts"));

        fuzzer.fuzz(fuzzingData("/api/auth/login", HttpMethod.POST));

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldExposeMetadata() {
        Assertions.assertThat(fuzzer.description()).contains("401");
        Assertions.assertThat(fuzzer).hasToString("AuthenticatedRejectedAsAnonymousFuzzer");
        Assertions.assertThat(fuzzer.skipForHttpMethods()).contains(HttpMethod.OPTIONS, HttpMethod.TRACE);
    }

    private void seedEligibleEvidence(String user) {
        ledger.recordObservation(obs("/reports", HttpMethod.GET, Identity.identified(user), 401, "http://localhost:8080/reports"));
        ledger.recordObservation(obs("/accounts", HttpMethod.GET, Identity.identified(user), 200, "http://localhost:8080/accounts"));
        ledger.recordObservation(obs("/accounts", HttpMethod.GET, Identity.anonymous(), 401, "http://localhost:8080/accounts"));
    }

    private static Observation obs(String path, HttpMethod method, Identity identity, int status, String url) {
        return new Observation(new Operation(path, method), identity, status, url, List.of(), "", null, Map.of(), true, 1L);
    }

    private static FuzzingData fuzzingData(String path, HttpMethod method) {
        return FuzzingData.builder().path(path).contractPath(path).method(method).payload("").build();
    }
}
