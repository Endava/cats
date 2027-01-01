package com.endava.cats.openapi.stats;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

@QuarkusTest
class StatsResponsesTest {

    @ParameterizedTest
    @CsvSource({
            "200, 2, true",
            "2XX, 2, true",
            "2xx, 2, true",
            "204, 2, true",
            "300, 2, false",
            "20, 2, false",
            "2000, 2, false",
            "2a0, 2, false",
            "20z, 2, false",
            "2/0, 2, false",
            "20/, 2, false"
    })
    void shouldClassifyResponseCodesByFamily(String code, char family, boolean expected) {
        Assertions.assertThat(StatsResponses.inFamily(code, family)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "HEAD, 200, true",
            "GET, 204, true",
            "GET, 205, true",
            "GET, 200, false",
            "POST, 201, false"
    })
    void shouldIdentifyBodylessOperationsAndStatusCodes(String method, String code, boolean expected) {
        StatsOperation op = new StatsOperation(
                new StatsOperation.Site(StatsOperation.Scope.PATH, method, "/items", "/paths/~1items/get"),
                new Operation(),
                new StatsOperation.Effective(List.of(), null, Map.of(), List.of()));

        Assertions.assertThat(StatsResponses.bodyless(op, code)).isEqualTo(expected);
    }

    @Test
    void shouldStreamMediaTypesInSortedOrderAndHandleNullContent() {
        ApiResponse empty = new ApiResponse();
        Assertions.assertThat(StatsResponses.mediaTypes(empty)).isEmpty();
        Assertions.assertThat(StatsResponses.mediaTypes((Content) null)).isEmpty();

        ApiResponse populated = new ApiResponse().content(new Content()
                .addMediaType("text/plain", new MediaType())
                .addMediaType("application/json", new MediaType()));
        Assertions.assertThat(StatsResponses.mediaTypes(populated).map(Map.Entry::getKey).toList())
                .containsExactly("application/json", "text/plain");
    }
}
