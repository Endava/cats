package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.stream.IntStream;

@QuarkusTest
class CheckDeletedResourcesNotAvailableFuzzerTest {

    private CheckDeletedResourcesNotAvailableFuzzer checkDeletedResourcesNotAvailableFuzzer;
    private CatsGlobalContext catsGlobalContext;
    @InjectSpy
    private TestCaseListener testCaseListener;
    @InjectSpy
    private SimpleExecutor simpleExecutor;
    private ServiceCaller serviceCaller;

    @BeforeEach
    void setup() {
        catsGlobalContext = new CatsGlobalContext();
        checkDeletedResourcesNotAvailableFuzzer = new CheckDeletedResourcesNotAvailableFuzzer(simpleExecutor, catsGlobalContext, testCaseListener);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        ReflectionTestUtils.setField(simpleExecutor, "testCaseListener", testCaseListener);
        serviceCaller = Mockito.mock(ServiceCaller.class);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(400).build());
        ReflectionTestUtils.setField(simpleExecutor, "serviceCaller", serviceCaller);
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(checkDeletedResourcesNotAvailableFuzzer.description()).isNotBlank();
    }

    @Test
    void shouldHaveToString() {
        Assertions.assertThat(checkDeletedResourcesNotAvailableFuzzer.toString()).isNotBlank();
    }

    @Test
    void shouldBeTriggeredByPathCompletionAndDeletedResources() {
        SecondPhaseFuzzer annotation = CheckDeletedResourcesNotAvailableFuzzer.class.getAnnotation(SecondPhaseFuzzer.class);

        Assertions.assertThat(annotation.triggers())
                .containsExactly(SecondPhaseFuzzer.Trigger.PATH_COMPLETED, SecondPhaseFuzzer.Trigger.PATH_RESOURCES_DELETED);
    }

    @CsvSource({"http://localhost:8080/relative-path,/relative-path", "http://localhost/relative-path,/relative-path", "/relative-path,/relative-path"})
    @ParameterizedTest
    void shouldReturnUrl(String url, String expected) {
        Assertions.assertThat(CheckDeletedResourcesNotAvailableFuzzer.getRelativePath(url)).isEqualTo(expected);
    }

    @Test
    void shouldStripServerBasePathAndDisableUrlAndRefDataReplacement() {
        ApiArguments apiArguments = new ApiArguments();
        apiArguments.setServer("http://localhost:8080/api/v1");
        CheckDeletedResourcesNotAvailableFuzzer fuzzerWithBasePath =
                new CheckDeletedResourcesNotAvailableFuzzer(simpleExecutor, catsGlobalContext, testCaseListener, apiArguments);
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.GET);
        Mockito.when(data.getPath()).thenReturn("/users/{id}");
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost:8080/api/v1/users/42");

        fuzzerWithBasePath.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        Assertions.assertThat(captor.getValue().getPath()).isEqualTo("/users/42");
        Assertions.assertThat(captor.getValue().isReplaceRefData()).isFalse();
        Assertions.assertThat(captor.getValue().isReplaceUrlParams()).isFalse();
        Assertions.assertThat(captor.getValue().getExpectedResponseCode().allowedResponseCodes()).containsExactly("404", "405", "410");
    }

    @Test
    void shouldNotRunWhenNotGetRequest() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.POST);
        checkDeletedResourcesNotAvailableFuzzer.fuzz(data);

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldNotRunWhenNoStoredDeleteRequests() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.GET);
        catsGlobalContext.getSuccessfulDeletes().clear();
        checkDeletedResourcesNotAvailableFuzzer.fuzz(data);

        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @ParameterizedTest
    @CsvSource({"400", "404", "405", "410"})
    void shouldRunWhenGetAndStoredDeleteRequests(int respCode) {
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(respCode).build());
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.GET);
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/path");
        checkDeletedResourcesNotAvailableFuzzer.fuzz(data);

        Mockito.verify(simpleExecutor, Mockito.times(1)).execute(Mockito.any());
        Assertions.assertThat(catsGlobalContext.getSuccessfulDeletes()).isEmpty();
    }

    @Test
    void shouldOnlyReplayDeletesMatchingContractPathAndKeepUnmatchedDeletes() {
        FuzzingData collectionData = Mockito.mock(FuzzingData.class);
        Mockito.when(collectionData.getMethod()).thenReturn(HttpMethod.GET);
        Mockito.when(collectionData.getPath()).thenReturn("/route-owners/{routeOwnerId}/routing-rules");

        FuzzingData itemData = Mockito.mock(FuzzingData.class);
        Mockito.when(itemData.getMethod()).thenReturn(HttpMethod.GET);
        Mockito.when(itemData.getPath()).thenReturn("/route-owners/{routeOwnerId}/routing-rules/{ruleId}");

        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/route-owners/1/routing-rules/42");
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/route-owners/1/routing-rules/42?unused=true");
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/users/99");

        checkDeletedResourcesNotAvailableFuzzer.fuzz(collectionData);
        Mockito.verifyNoInteractions(simpleExecutor);
        Assertions.assertThat(catsGlobalContext.getSuccessfulDeletes()).hasSize(3);

        checkDeletedResourcesNotAvailableFuzzer.fuzz(itemData);
        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(1)).execute(captor.capture());
        Assertions.assertThat(captor.getValue().getPath()).isEqualTo("/route-owners/1/routing-rules/42");
        Assertions.assertThat(catsGlobalContext.getSuccessfulDeletes()).containsExactly("http://localhost/users/99");
    }

    @Test
    void shouldCheckDeletedResourcesInTheOrderInWhichTheyWereDeleted() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.GET);
        Mockito.when(data.getPath()).thenReturn("/users/{id}");
        List<String> paths = IntStream.of(42, 7, 99, 1, 63, 18).mapToObj(id -> "/users/" + id).toList();
        paths.forEach(path -> catsGlobalContext.getSuccessfulDeletes().add("http://localhost" + path));

        checkDeletedResourcesNotAvailableFuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(paths.size())).execute(captor.capture());
        Assertions.assertThat(captor.getAllValues()).extracting(SimpleExecutorContext::getPath).containsExactlyElementsOf(paths);
    }

    @Test
    void shouldAcceptDocumentedSoftDeleteOnlyWhenResourceIsInactive() {
        PathItem softDeleteItem = new PathItem()
                .delete(new Operation().summary("Soft-deletes (inactivates) a routing rule"));
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/route-owners/{routeOwnerId}/routing-rules/{ruleId}")
                .pathItem(softDeleteItem)
                .requestContentTypes(List.of("application/json"))
                .build();

        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{\"ruleId\":\"42\",\"active\":false}").httpMethod("GET").build());
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/route-owners/1/routing-rules/42");
        checkDeletedResourcesNotAvailableFuzzer.fuzz(data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("Resource soft-deleted as expected"), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.never()).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.anyString(), Mockito.anyString(), Mockito.any());

        Mockito.clearInvocations(testCaseListener);
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{\"ruleId\":\"42\",\"active\":true}").httpMethod("GET").build());
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/route-owners/1/routing-rules/42");
        checkDeletedResourcesNotAvailableFuzzer.fuzz(data);
        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.contains("200"), Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldAcceptUndocumentedSoftDeleteOnObservedTransitionAndRejectAlreadyInactiveHardDeleteFailure() {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        ApiArguments apiArguments = new ApiArguments();
        apiArguments.setServer("http://localhost");
        CheckDeletedResourcesNotAvailableFuzzer poolAwareFuzzer = new CheckDeletedResourcesNotAvailableFuzzer(
                simpleExecutor, catsGlobalContext, testCaseListener, apiArguments, pool);
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/items/{id}")
                .pathItem(new PathItem().delete(new Operation().summary("Deletes an item")))
                .requestContentTypes(List.of("application/json"))
                .build();

        RuntimeResourcePool.SuccessfulExchange activeBefore = new RuntimeResourcePool.SuccessfulExchange(
                "/items/{id}", HttpMethod.GET, "http://localhost/items/1", "", 200, "{\"id\":\"1\",\"active\":true}", null, null);
        Mockito.when(pool.successfulExchanges("/items/{id}", HttpMethod.GET)).thenReturn(List.of(activeBefore));
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{\"id\":\"1\",\"active\":false}").httpMethod("GET").build());
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/items/1");

        poolAwareFuzzer.fuzz(data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("Resource soft-deleted as expected"), Mockito.any());

        Mockito.clearInvocations(testCaseListener);
        RuntimeResourcePool.SuccessfulExchange alreadyInactiveBefore = new RuntimeResourcePool.SuccessfulExchange(
                "/items/{id}", HttpMethod.GET, "http://localhost/items/2", "", 200, "{\"id\":\"2\",\"active\":false}", null, null);
        Mockito.when(pool.successfulExchanges("/items/{id}", HttpMethod.GET)).thenReturn(List.of(alreadyInactiveBefore));
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{\"id\":\"2\",\"active\":false}").httpMethod("GET").build());
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/items/2");

        poolAwareFuzzer.fuzz(data);
        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.contains("200"), Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldAcceptExplicitDeletionTombstoneWithoutSoftDeleteDocs() {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/items/{id}")
                .pathItem(new PathItem().delete(new Operation().summary("Delete item")))
                .requestContentTypes(List.of("application/json"))
                .build();
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(200)
                        .body("{\"id\":\"7\",\"deletedAt\":\"2026-12-02T10:00:00Z\"}").httpMethod("GET").build());
        catsGlobalContext.getSuccessfulDeletes().add("http://localhost/items/7");

        checkDeletedResourcesNotAvailableFuzzer.fuzz(data);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data),
                Mockito.contains("Resource soft-deleted as expected"), Mockito.any());
    }

    @Test
    void shouldSkipAllMethodsButNotGet() {
        Assertions.assertThat(checkDeletedResourcesNotAvailableFuzzer.skipForHttpMethods()).containsOnly(HttpMethod.HEAD, HttpMethod.PATCH, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.TRACE);
    }
}
