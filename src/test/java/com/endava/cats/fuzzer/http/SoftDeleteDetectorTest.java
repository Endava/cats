package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.pool.RuntimeResourcePool.SuccessfulExchange;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.util.List;

@QuarkusTest
class SoftDeleteDetectorTest {
    private static final String COLLECTION = "/items";
    private static final String CONTRACT = "/items/{id}";
    private static final String ITEM = "/items/42";

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"junk\":5,\"is-enabled\":false,\"disabled\":true} | isenabled | is-enabled=false | false",
            "{\"archived\":true,\"soft_deleted\":true} | softdeleted | soft_deleted=true | true",
            "{\"disabled\":true} | disabled | disabled=true | false",
            "{\"deleted-on\":123} | deletedon | deleted-on=<set> | true",
            "{\"archived-at\":\"2026-01-02T03:04:05Z\"} | archivedat | archived-at=<set> | false",
            "{\"life_cycle_state\":\"Soft-deleted\"} | lifecyclestate | life_cycle_state=Soft-deleted | true",
            "{\"status\":\"Inactive\"} | status | status=Inactive | false"
    })
    void shouldIdentifyMarkersAndPreferATombstoneOverAWeakerMarker(String body, String key, String display, boolean strong) {
        Assertions.assertThat(SoftDeleteDetector.findInactiveMarker(body))
                .contains(new SoftDeleteDetector.InactiveMarker(key, display, strong));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "{missing", "[]", "null", "true",
            "{\"active\":true,\"deleted\":false,\"disabled\":false,\"archived\":null}",
            "{\"deleted\":{\"value\":true},\"disabled\":[true],\"status\":\"active\"}",
            "{\"deletedAt\":0,\"archivedAt\":\"  \",\"status\":1,\"label\":\"deleted\"}"
    })
    void shouldRejectBodiesWithoutTopLevelInactiveMarkers(String body) {
        Assertions.assertThat(SoftDeleteDetector.findInactiveMarker(body)).isEmpty();
    }

    @Test
    void shouldFindDocumentationInDeleteDescriptionOrSuccessfulResponse() {
        Operation description = new Operation().summary("Remove item").description("Marks as inactive");
        ApiResponses documentedResponses = responsesWithRejectedDocumentation()
                .addApiResponse("204", new ApiResponse().description("The item is soft-deleted"));
        Operation response = new Operation().summary("Remove item").responses(documentedResponses);

        Assertions.assertThat(SoftDeleteDetector.isSoftDeleteDocumented(new PathItem().delete(description))).isTrue();
        Assertions.assertThat(SoftDeleteDetector.isSoftDeleteDocumented(new PathItem().delete(response))).isTrue();
    }

    @Test
    void shouldRequireDocumentationOnDeleteAndIgnoreUnsuccessfulResponseDescriptions() {
        PathItem getOnly = new PathItem().get(new Operation().summary("Archive item"));
        Operation delete = new Operation().summary("Return the unarchived item")
                .description("Mark as invalid")
                .responses(responsesWithRejectedDocumentation()
                        .addApiResponse("200", new ApiResponse().description("OK")));

        Assertions.assertThat(SoftDeleteDetector.isSoftDeleteDocumented(getOnly)).isFalse();
        Assertions.assertThat(SoftDeleteDetector.isSoftDeleteDocumented(new PathItem().delete(delete))).isFalse();
    }

    @Test
    void shouldNotConfirmWhenResponseIsUnsuccessfulOrResourceWasAlreadyInactive() {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.successfulExchanges(CONTRACT, HttpMethod.GET)).thenReturn(List.of(
                exchange(CONTRACT, HttpMethod.GET, ITEM, "{\"deleted\":true}", null)));

        Assertions.assertThat(SoftDeleteDetector.verifySoftDelete(
                CatsResponse.builder().responseCode(404).body("{\"deleted\":true}").build(),
                FuzzingData.builder().path(CONTRACT).build(), pool, null, ITEM)).isEmpty();
        Assertions.assertThat(SoftDeleteDetector.verifySoftDelete(ok("{\"deleted\":true}"),
                FuzzingData.builder().path(CONTRACT).build(), pool, null, ITEM)).isEmpty();
    }

    @Test
    void shouldUseLatestNonBlankItemSnapshotForTheSameResource() {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        ApiArguments api = new ApiArguments();
        api.setServer("https://example.test/api");
        Mockito.when(pool.successfulExchanges(CONTRACT, HttpMethod.PUT)).thenReturn(List.of(
                exchange(CONTRACT, HttpMethod.PUT, ITEM, "{\"deleted\":true}", null),
                exchange(CONTRACT, HttpMethod.PUT, "https://example.test/api/items/42/?view=full", "{\"active\":true}", null),
                exchange(CONTRACT, HttpMethod.PUT, "/items/43", "{\"deleted\":true}", null),
                exchange(CONTRACT, HttpMethod.PUT, null, "{\"deleted\":true}", null),
                exchange(CONTRACT, HttpMethod.PUT, ITEM, " ", null)));

        Assertions.assertThat(SoftDeleteDetector.verifySoftDelete(ok("{\"archived\":true}"),
                FuzzingData.builder().path(CONTRACT).build(), pool, api, ITEM + "/"))
                .contains("resource transitioned to inactive state (archived=true) after DELETE");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/items/42/ | {\"name\":\"example\"}",
            "/items/43  | {\"id\":\"42\"}",
            "''         | {\"id\":\"42\"}"
    })
    void shouldMatchCreatedResourceByLocationOrQuotedId(String location, String snapshot) {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.successfulExchanges(COLLECTION, HttpMethod.POST)).thenReturn(List.of(
                exchange(COLLECTION, HttpMethod.POST, COLLECTION, snapshot, location),
                exchange(COLLECTION, HttpMethod.POST, COLLECTION, "{\"id\":\"142\",\"archived\":true}", "/items/142"),
                exchange(COLLECTION, HttpMethod.POST, COLLECTION, " ", ITEM)));

        Assertions.assertThat(SoftDeleteDetector.verifySoftDelete(ok("{\"archived\":true}"),
                FuzzingData.builder().path(CONTRACT).build(), pool, null, ITEM))
                .contains("resource transitioned to inactive state (archived=true) after DELETE");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "''                  | /items/42",
            "/items/{id}        | ''",
            "/items/{id}        | /",
            "/{id}              | /42",
            "/items/{id}/detail | /items/42/detail"
    })
    void shouldRequireAUsableResourcePathForCreationFallback(String contract, String item) {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.successfulExchanges(COLLECTION, HttpMethod.POST)).thenReturn(List.of(
                exchange(COLLECTION, HttpMethod.POST, COLLECTION, "{\"id\":\"\"}", null)));

        Assertions.assertThat(SoftDeleteDetector.verifySoftDelete(ok("{\"archived\":true}"),
                FuzzingData.builder().path(contract).build(), pool, null, item)).isEmpty();
    }

    private static ApiResponses responsesWithRejectedDocumentation() {
        ApiResponses responses = new ApiResponses();
        responses.put(null, new ApiResponse().description("Archived"));
        return responses.addApiResponse("409", new ApiResponse().description("Archived"));
    }

    private static CatsResponse ok(String body) {
        return CatsResponse.builder().responseCode(200).body(body).build();
    }

    private static SuccessfulExchange exchange(String path, HttpMethod method, String url, String body, String location) {
        return new SuccessfulExchange(path, method, url, null, 200, body, location, null);
    }
}
