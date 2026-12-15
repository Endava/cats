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
import com.endava.cats.pool.RuntimeResourcePool;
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
class ResourceExistenceLeakageFuzzerTest {
    private SimpleExecutor simpleExecutor;
    private TestCaseListener testCaseListener;
    private AccessOutcomeLedger ledger;
    private WfcAuthProvider wfcAuthProvider;
    private RuntimeResourcePool runtimeResourcePool;
    private ResourceExistenceLeakageFuzzer fuzzer;

    @BeforeEach
    void setup() {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        testCaseListener = Mockito.mock(TestCaseListener.class);
        ledger = new AccessOutcomeLedger();
        wfcAuthProvider = Mockito.mock(WfcAuthProvider.class);
        Mockito.when(wfcAuthProvider.isEnabled()).thenReturn(true);
        Mockito.when(wfcAuthProvider.getAuthenticationQueryParamNames()).thenReturn(Set.of());
        SessionHealthMonitor sessionHealthMonitor = new SessionHealthMonitor(wfcAuthProvider);
        ApiArguments apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");
        runtimeResourcePool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(runtimeResourcePool.successfulExchanges(Mockito.any(), Mockito.any())).thenReturn(List.of());
        AccessPolicySupport support = new AccessPolicySupport(
                ledger, sessionHealthMonitor, wfcAuthProvider, apiArguments, new FilesArguments(), Mockito.mock(ServiceCaller.class));
        fuzzer = new ResourceExistenceLeakageFuzzer(simpleExecutor, testCaseListener, support, runtimeResourcePool);
    }

    @Test
    void shouldSkipNonGetOrCollectionOrMissingPairOrUnsafeIds() {
        fuzzer.fuzz(fuzzingData("/orders/{id}", HttpMethod.DELETE));
        fuzzer.fuzz(fuzzingData("/orders", HttpMethod.GET));
        ledger.recordObservation(obs("/orders/{id}", Identity.identified("alice"), 403, "http://localhost:8080/orders/'OR1=1", Map.of("id", "'OR1=1")));
        ledger.recordObservation(obs("/orders/{id}", Identity.identified("alice"), 404, "http://localhost:8080/orders/77", Map.of("id", "77")));
        fuzzer.fuzz(fuzzingData("/orders/{id}", HttpMethod.GET));

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldOnlyReconsiderAnUnchangedOperationAfterTheLedgerIsReset() {
        FuzzingData operation = fuzzingData("/orders/{id}", HttpMethod.GET);
        Mockito.when(wfcAuthProvider.hasMultipleActiveIdentities()).thenReturn(true);

        fuzzer.fuzz(operation);
        fuzzer.fuzz(operation);
        Mockito.verify(wfcAuthProvider).getAlternativeIdentityNames(Mockito.any());
        Mockito.verifyNoInteractions(simpleExecutor);

        ledger.clear();
        fuzzer.fuzz(operation);
        Mockito.verify(wfcAuthProvider, Mockito.times(2)).getAlternativeIdentityNames(Mockito.any());
        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldWarnWhen403And404ReproduceOnTopLevelItemEndpoint() {
        ledger.recordObservation(obs("/orders/{id}", Identity.identified("alice"), 403, "http://localhost:8080/orders/42", Map.of("id", "42")));
        ledger.recordObservation(obs("/orders/{id}", Identity.identified("alice"), 404, "http://localhost:8080/orders/77", Map.of("id", "77")));
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(404).body("{}").build());

        FuzzingData data = fuzzingData("/orders/{id}", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        Assertions.assertThat(captor.getValue().getPath()).isEqualTo("/orders/42");
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.RESOURCE_EXISTENCE_LEAKED.value()), Mockito.anyString(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldExcuse404WhenUserOwnsReachableAncestorResource() {
        ledger.recordObservation(obs("/users/{uid}/orders/{id}", Identity.identified("alice"), 403, "http://localhost:8080/users/10/orders/42", Map.of("uid", "10", "id", "42")));
        ledger.recordObservation(obs("/users/{uid}/orders/{id}", Identity.identified("alice"), 404, "http://localhost:8080/users/10/orders/77", Map.of("uid", "10", "id", "77")));
        Mockito.when(simpleExecutor.replay(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(404).body("{}").build())
                .thenReturn(CatsResponse.builder().responseCode(200).body("{\"id\":10}").build());

        FuzzingData data = fuzzingData("/users/{uid}/orders/{id}", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data), Mockito.contains("ancestor"), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.never()).reportResultWarn(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldUseSystematicSecondaryProbeForPrimaryCreatedResourceInMultiIdentityMode() {
        Mockito.when(wfcAuthProvider.isMultiIdentityEnabled()).thenReturn(true);
        Mockito.when(wfcAuthProvider.getSecondaryIdentityNames()).thenReturn(List.of("bob"));
        Mockito.when(runtimeResourcePool.successfulExchanges("/orders", HttpMethod.POST)).thenReturn(List.of(
                new RuntimeResourcePool.SuccessfulExchange("/orders", HttpMethod.POST, "http://localhost:8080/orders",
                        "{}", 201, "{\"id\":42}", "http://localhost:8080/orders/42", null)));
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(404).body("{}").build());

        FuzzingData data = fuzzingData("/orders/{id}", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        Assertions.assertThat(captor.getValue().getIdentity()).isEqualTo("bob");
        Assertions.assertThat(captor.getValue().getPath()).isEqualTo("/orders/42");
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.RESOURCE_EXISTENCE_LEAKED.value()), Mockito.anyString(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldProbeCreatedResourceWithNonCreatorIdentityOutOfTheBoxWhenWfcAuthHasMultipleEntries() {
        Mockito.when(wfcAuthProvider.isMultiIdentityEnabled()).thenReturn(false);
        Mockito.when(wfcAuthProvider.hasMultipleActiveIdentities()).thenReturn(true);
        Mockito.when(wfcAuthProvider.getAlternativeIdentityNames("administrator")).thenReturn(List.of("user", "moderator"));
        ledger.recordObservation(new Observation(new Operation("/categories", HttpMethod.POST), Identity.identified("administrator"),
                201, "http://localhost:8080/categories", List.of(), "{}", null, Map.of(), true, 1L));
        Mockito.when(runtimeResourcePool.successfulExchanges("/categories", HttpMethod.POST)).thenReturn(List.of(
                new RuntimeResourcePool.SuccessfulExchange("/categories", HttpMethod.POST, "http://localhost:8080/categories",
                        "{}", 201, "{\"id\":7}", "http://localhost:8080/categories/7", null)));
        Mockito.when(simpleExecutor.replay(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(404).body("{}").build());

        FuzzingData data = fuzzingData("/categories/{id}", HttpMethod.GET);
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        Assertions.assertThat(captor.getValue().getIdentity()).isEqualTo("user");
        Assertions.assertThat(captor.getValue().getPath()).isEqualTo("/categories/7");
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.RESOURCE_EXISTENCE_LEAKED.value()), Mockito.anyString(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldReportInfoWhen403Or404DoesNotReproduceAndErrorOn5xx() {
        ledger.recordObservation(obs("/orders/{id}", Identity.identified("alice"), 403, "http://localhost:8080/orders/42", Map.of("id", "42")));
        ledger.recordObservation(obs("/orders/{id}", Identity.identified("alice"), 404, "http://localhost:8080/orders/77", Map.of("id", "77")));

        FuzzingData data = fuzzingData("/orders/{id}", HttpMethod.GET);
        fuzzer.fuzz(data);
        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());

        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(404).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data), Mockito.contains("instead of 403"), Mockito.any(), Mockito.any());

        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(500).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.SERVER_ERROR.value()), Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldExposeMetadataAndResolveTopAncestor() {
        Assertions.assertThat(ResourceExistenceLeakageFuzzer.topAncestorItemPath("/orders/{id}", "/orders/42")).isEmpty();
        Assertions.assertThat(ResourceExistenceLeakageFuzzer.topAncestorItemPath("/users/{uid}/orders/{id}", "/users/10/orders/42"))
                .contains("/users/10");
        Assertions.assertThat(fuzzer.description()).contains("403");
        Assertions.assertThat(fuzzer).hasToString("ResourceExistenceLeakageFuzzer");
        Assertions.assertThat(fuzzer.skipForHttpMethods()).contains(HttpMethod.POST, HttpMethod.DELETE);
        Assertions.assertThat(ResourceExistenceLeakageFuzzer.topAncestorItemPath("", "/orders/42")).isEmpty();
        Assertions.assertThat(ResourceExistenceLeakageFuzzer.topAncestorItemPath("/users/{uid}/orders/{id}", "/orders/42")).isEmpty();
        Assertions.assertThat(ResourceExistenceLeakageFuzzer.topAncestorItemPath("/users/{uid}/orders/{id}", "/users/10/orders/42?expand=true"))
                .contains("/users/10");
        Assertions.assertThat(ResourceExistenceLeakageFuzzer.isItemEndpoint("")).isFalse();
        Assertions.assertThat(ResourceExistenceLeakageFuzzer.isItemEndpoint("/{id}")).isFalse();
    }

    @Test
    void shouldHandle404ProbeEdgeCasesThrottled5xxConsistentAndCrossUserFallback() {
        ledger.recordObservation(obs("/users/{uid}/orders/{id}", Identity.identified("alice"), 403,
                "http://localhost:8080/users/10/orders/42?a=1", Map.of("uid", "10", "id", "42")));
        ledger.recordObservation(obs("/users/{uid}/orders/{id}", Identity.identified("bob"), 404,
                "http://localhost:8080/users/10/orders/99", Map.of("uid", "10", "id", "99")));

        FuzzingData data = fuzzingData("/users/{uid}/orders/{id}", HttpMethod.GET);
        fuzzer.fuzz(data);
        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());

        // 1. 404 replay throttled (429) -> inconclusive info
        Mockito.when(simpleExecutor.replay(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(429).body("").build());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("throttled or empty"));

        // 2. 404 replay returns 500 -> server error
        Mockito.when(simpleExecutor.replay(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(500).body("").build());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.SERVER_ERROR.value()), Mockito.contains("404 probe returned server error"), Mockito.eq(500));

        // 3. 404 replay returns 403 -> consistent, no divergence
        Mockito.when(simpleExecutor.replay(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(403).body("").build());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("without 403/404 divergence"), Mockito.eq("403"), Mockito.any());

        // 4. 404 replay returns 404, ancestor returns 429 -> inconclusive
        Mockito.when(simpleExecutor.replay(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(404).body("").build())
                .thenReturn(CatsResponse.builder().responseCode(429).body("").build());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("ancestor check"), Mockito.eq("/users/10"));

        // 5. 404 replay returns 404, ancestor returns 403 (not excused) -> warn!
        Mockito.when(simpleExecutor.replay(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(404).body("").build())
                .thenReturn(CatsResponse.builder().responseCode(403).body("").build());
        captor.getValue().getResponseProcessor().accept(CatsResponse.builder().responseCode(403).body("{}").build(), data);
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.eq(data),
                Mockito.eq(Reason.RESOURCE_EXISTENCE_LEAKED.value()), Mockito.anyString(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    private static Observation obs(String path, Identity identity, int status, String url, Map<String, String> params) {
        return new Observation(new Operation(path, HttpMethod.GET), identity, status, url, List.of(), "", null, params, true, 1L);
    }

    private static FuzzingData fuzzingData(String path, HttpMethod method) {
        return FuzzingData.builder().path(path).contractPath(path).method(method).payload("").build();
    }
}
