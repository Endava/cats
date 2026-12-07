package com.endava.cats.pool;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@QuarkusTest
class VolatileFieldRegistryTest {
    private static final String OP_ITEM = "/items/{id}";
    private static final String URL_ITEM_1 = "https://api.example.com/items/1";
    private VolatileFieldRegistry registry;

    @BeforeEach
    void setup() {
        registry = new VolatileFieldRegistry();
    }

    @Test
    void shouldLearnVolatileTimestampAndCounterPassivelyWithinSameWriteEpoch() {
        registry.observeRead(URL_ITEM_1, OP_ITEM,
                "{\"id\":1,\"name\":\"Widget\",\"lastSeen\":\"2026-12-07T10:00:00Z\",\"seq\":1}", 0L);
        registry.observeRead(URL_ITEM_1, OP_ITEM,
                "{\"id\":1,\"name\":\"Widget\",\"lastSeen\":\"2026-12-07T10:00:05Z\",\"seq\":2}", 0L);

        Assertions.assertThat(registry.hasObservations(OP_ITEM)).isTrue();
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.lastSeen")).isTrue();
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "lastSeen")).isTrue();
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.seq")).isTrue();
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.name")).isFalse();
        Assertions.assertThat(registry.isLearnedStable(OP_ITEM, "$.name")).isTrue();
        Assertions.assertThat(registry.volatilePaths(OP_ITEM)).containsExactlyInAnyOrder("$.lastSeen", "$.seq");
        Assertions.assertThat(registry.stablePaths(OP_ITEM)).containsExactlyInAnyOrder("$.id", "$.name");
    }

    @Test
    void shouldNotMarkFieldsVolatileWhenWriteEpochAdvancedBetweenReads() {
        long epoch1 = registry.currentWriteEpoch(URL_ITEM_1);
        registry.observeRead(URL_ITEM_1, OP_ITEM, "{\"id\":1,\"name\":\"Before\"}", epoch1);
        long epoch2 = registry.recordWrite(URL_ITEM_1);
        registry.observeRead(URL_ITEM_1, OP_ITEM, "{\"id\":1,\"name\":\"After\"}", epoch2);

        Assertions.assertThat(registry.volatilePaths(OP_ITEM)).isEmpty();
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.name")).isFalse();
        Assertions.assertThat(registry.hasObservations(OP_ITEM)).isFalse();
    }

    @Test
    void shouldBumpEpochForParentCollectionAndChildActionButNotUnrelatedResources() {
        String unrelatedUrl = "https://api.example.com/orders/9";
        registry.observeRead(URL_ITEM_1, OP_ITEM, "{\"name\":\"A\"}", registry.currentWriteEpoch(URL_ITEM_1));
        registry.observeRead(unrelatedUrl, "/orders/{id}", "{\"status\":\"OPEN\"}", registry.currentWriteEpoch(unrelatedUrl));

        registry.recordWrite("https://api.example.com/items");
        Assertions.assertThat(registry.currentWriteEpoch(URL_ITEM_1)).isGreaterThan(0L);
        Assertions.assertThat(registry.currentWriteEpoch(unrelatedUrl)).isZero();

        long afterParentWrite = registry.currentWriteEpoch(URL_ITEM_1);
        registry.recordWrite("https://api.example.com/items/1/activate");
        Assertions.assertThat(registry.currentWriteEpoch(URL_ITEM_1)).isGreaterThan(afterParentWrite);
        Assertions.assertThat(registry.currentWriteEpoch(unrelatedUrl)).isZero();
    }

    @Test
    void shouldCompareUnorderedArraysAndNestedArraysAsMultisets() {
        String first = """
                {
                  "tags": ["alpha", "beta", "gamma"],
                  "items": [
                    {"id": 1, "name": "A", "lastSeen": "t1"},
                    {"id": 2, "name": "B", "lastSeen": "t2"}
                  ],
                  "groups": [
                    {"labels": ["x", "y"]},
                    {"labels": ["z"]}
                  ]
                }
                """;
        String second = """
                {
                  "tags": ["gamma", "alpha", "beta"],
                  "items": [
                    {"id": 2, "name": "B", "lastSeen": "t4"},
                    {"id": 1, "name": "A", "lastSeen": "t3"}
                  ],
                  "groups": [
                    {"labels": ["z"]},
                    {"labels": ["y", "x"]}
                  ]
                }
                """;
        registry.observeRead(URL_ITEM_1, OP_ITEM, first, 0L);
        registry.observeRead(URL_ITEM_1, OP_ITEM, second, 0L);

        Assertions.assertThat(registry.volatilePaths(OP_ITEM)).containsExactly("$.items[].lastSeen");
        Assertions.assertThat(registry.stablePaths(OP_ITEM))
                .contains("$.tags[]", "$.items[].id", "$.items[].name", "$.groups[].labels[]");
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.tags[]")).isFalse();
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.items[].name")).isFalse();
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.items[].lastSeen")).isTrue();
    }

    @Test
    void shouldLetLearnedStableOverrideNameHeuristicAndFallbackWhenUnobserved() {
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.version")).isTrue();
        Assertions.assertThat(registry.allVolatileFieldRecords())
                .containsExactly(new VolatileFieldRegistry.VolatileFieldRecord(OP_ITEM, "$.version",
                        VolatileFieldRegistry.DetectionSource.NAME));

        registry.observeRead(URL_ITEM_1, OP_ITEM, "{\"version\":1,\"name\":\"same\"}", 0L);
        registry.observeRead(URL_ITEM_1, OP_ITEM, "{\"version\":1,\"name\":\"same\"}", 0L);

        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.version")).isFalse();
        Assertions.assertThat(registry.isWriteVolatile(OP_ITEM, "$.version")).isTrue();
        Assertions.assertThat(registry.isLearnedStable(OP_ITEM, "$.version")).isTrue();
        Assertions.assertThat(registry.allVolatileFieldRecords()).isEmpty();
    }

    @Test
    void shouldLearnAndFallbackResponseHeaderVolatility() {
        Assertions.assertThat(registry.isVolatileHeader(OP_ITEM, "Date")).isTrue();
        Assertions.assertThat(registry.isVolatileHeader(OP_ITEM, "X-Request-Id")).isTrue();
        Assertions.assertThat(registry.isVolatileHeader(OP_ITEM, "CF-Ray")).isTrue();
        Assertions.assertThat(registry.isVolatileHeader(OP_ITEM, "X-Custom-Nonce")).isFalse();

        registry.observeResponseHeaders(URL_ITEM_1, OP_ITEM,
                Map.of("ETag", "\"v1\"", "X-Custom-Nonce", "abc1"), 0L);
        registry.observeResponseHeaders(URL_ITEM_1, OP_ITEM,
                Map.of("ETag", "\"v1\"", "X-Custom-Nonce", "abc2"), 0L);

        Assertions.assertThat(registry.isVolatileHeader(OP_ITEM, "ETag")).isFalse();
        Assertions.assertThat(registry.isVolatileHeader(OP_ITEM, "X-Custom-Nonce")).isTrue();
    }

    @Test
    void shouldProbeOnDemandAndCacheProbeResultPerOperation() {
        AtomicInteger calls = new AtomicInteger();
        VolatileFieldRegistry.VolatilityProbe first = registry.probe(OP_ITEM,
                "{\"name\":\"Widget\",\"seq\":1}",
                () -> {
                    calls.incrementAndGet();
                    return CatsResponse.builder().responseCode(200)
                            .body("{\"name\":\"Widget\",\"seq\":2}").build();
                });

        Assertions.assertThat(first.probeSucceeded()).isTrue();
        Assertions.assertThat(first.newlyDiscoveredVolatilePaths()).containsExactly("$.seq");
        Assertions.assertThat(registry.isVolatile(OP_ITEM, "$.seq")).isTrue();
        Assertions.assertThat(registry.isLearnedStable(OP_ITEM, "$.name")).isTrue();
        Assertions.assertThat(registry.allVolatileFieldRecords())
                .containsExactly(new VolatileFieldRegistry.VolatileFieldRecord(OP_ITEM, "$.seq",
                        VolatileFieldRegistry.DetectionSource.PROBE));

        VolatileFieldRegistry.VolatilityProbe cached = registry.probe(OP_ITEM,
                "{\"name\":\"Widget\",\"seq\":2}",
                () -> {
                    calls.incrementAndGet();
                    return CatsResponse.builder().responseCode(200).body("{}").build();
                });

        Assertions.assertThat(calls).hasValue(1);
        Assertions.assertThat(cached).isEqualTo(first);
    }

    @Test
    void shouldSupportStandaloneTwoReadProbeAndHandleFailedProbeWithoutCaching() {
        AtomicInteger calls = new AtomicInteger();
        VolatileFieldRegistry.VolatilityProbe failed = registry.probe(OP_ITEM,
                () -> {
                    calls.incrementAndGet();
                    return CatsResponse.builder().responseCode(500).body("err").build();
                });
        Assertions.assertThat(failed.probeSucceeded()).isFalse();
        Assertions.assertThat(calls).hasValue(1);

        VolatileFieldRegistry.VolatilityProbe succeeded = registry.probe(OP_ITEM, () -> {
            int n = calls.incrementAndGet();
            return CatsResponse.builder().responseCode(200)
                    .body("{\"name\":\"Widget\",\"nonce\":\"n" + n + "\"}").build();
        });
        Assertions.assertThat(succeeded.probeSucceeded()).isTrue();
        Assertions.assertThat(succeeded.newlyDiscoveredVolatilePaths()).containsExactly("$.nonce");
        Assertions.assertThat(calls).hasValue(3);
    }

    @Test
    void shouldDetectServerGeneratedFieldsWithoutMisclassifyingTruncationsOrPersistedFields() {
        for (int i = 1; i <= 3; i++) {
            registry.observeWrite("/orders/{id}",
                    "{\"amount\":10,\"description\":\"LongDescriptionValue" + i + "\",\"total\":999}",
                    "https://api.example.com/orders/1",
                    "{\"amount\":10,\"description\":\"LongDescri\",\"total\":" + (100 + i) + "}");
        }

        Assertions.assertThat(registry.isServerGenerated("/orders/{id}", "$.total")).isTrue();
        Assertions.assertThat(registry.isServerGenerated("/orders/{id}", "$.amount")).isFalse();
        Assertions.assertThat(registry.isServerGenerated("/orders/{id}", "$.description")).isFalse();

        registry.observeWrite("/items", "{\"quantity\":10}", "https://api.example.com/items", "{\"quantity\":10}");
        for (int i = 1; i <= 3; i++) {
            registry.observeWrite(OP_ITEM, "{\"quantity\":" + (20 + i) + "}", URL_ITEM_1, "{\"quantity\":10}");
        }
        Assertions.assertThat(registry.isServerGenerated(OP_ITEM, "$.quantity")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"version", "revision", "etag", "timestamp", "traceId", "request_id",
            "correlationId", "spanId", "x-request-id", "updated_at", "lastModifiedDate"})
    void shouldRecognizeHeuristicVolatileFields(String field) {
        Assertions.assertThat(VolatileFieldRegistry.isHeuristicVolatileField(field)).isTrue();
    }

    @Test
    void shouldLearnPassivelyThroughRealRuntimeResourcePoolObserveAndResetOnClear() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        FilesArguments filesArguments = new FilesArguments();
        RuntimeResourcePool pool = new RuntimeResourcePool(processingArguments, filesArguments, registry);

        ServiceData getData = ServiceData.builder()
                .relativePath(OP_ITEM).contractPath(OP_ITEM).httpMethod(HttpMethod.GET)
                .headers(java.util.Set.of()).payload("{}").build();
        CatsRequest getReq = CatsRequest.builder().httpMethod("GET").url(URL_ITEM_1).payload("{}").build();

        pool.observe(getData, getReq, CatsResponse.builder().responseCode(200)
                .headers(List.of(new KeyValuePair<>("X-Nonce", "1")))
                .body("{\"name\":\"A\",\"viewCount\":1}").build());
        pool.observe(getData, getReq, CatsResponse.builder().responseCode(200)
                .headers(List.of(new KeyValuePair<>("X-Nonce", "2")))
                .body("{\"name\":\"A\",\"viewCount\":2}").build());

        Assertions.assertThat(registry.volatilePaths(OP_ITEM)).containsExactly("$.viewCount");
        Assertions.assertThat(registry.volatileFieldsByOperation()).containsEntry(OP_ITEM, List.of("$.viewCount"));
        Assertions.assertThat(registry.isVolatileHeader(OP_ITEM, "X-Nonce")).isTrue();

        pool.clear();
        Assertions.assertThat(registry.volatilePaths(OP_ITEM)).isEmpty();
        Assertions.assertThat(registry.hasObservations(OP_ITEM)).isFalse();
    }
}
