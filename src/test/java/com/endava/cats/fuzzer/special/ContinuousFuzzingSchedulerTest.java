package com.endava.cats.fuzzer.special;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

@QuarkusTest
class ContinuousFuzzingSchedulerTest {

    private ExecutionStatisticsListener statisticsListener;
    private ContinuousFuzzingScheduler scheduler;

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(42);
        statisticsListener = new ExecutionStatisticsListener();
        statisticsListener.startSession();
        scheduler = new ContinuousFuzzingScheduler(statisticsListener);
    }

    @Test
    void shouldPrioritizeOperationMissing5xxOverSaturatedOperation() {
        FuzzingData saturated = operation(HttpMethod.GET, "/saturated", "{\"id\":1}");
        FuzzingData needs5xx = operation(HttpMethod.GET, "/needs5xx", "{\"id\":2}");
        statisticsListener.recordOperationResponse("GET /saturated", 200, false);
        statisticsListener.recordOperationResponse("GET /saturated", 500, false);
        statisticsListener.recordOperationResponse("GET /needs5xx", 200, false);

        FuzzingData selected = scheduler.selectNext(List.of(saturated, needs5xx));

        Assertions.assertThat(selected).isSameAs(needs5xx);
    }

    @Test
    void shouldPrioritizeUncoveredOperationOverSaturatedAnd405OnlyOperations() {
        FuzzingData methodNotAllowed = operation(HttpMethod.POST, "/dead", "{\"a\":1}");
        FuzzingData saturated = operation(HttpMethod.GET, "/done", "{\"a\":1}");
        FuzzingData uncovered = operation(HttpMethod.POST, "/uncovered", "{\"a\":1}");

        statisticsListener.recordOperationResponse("POST /dead", 405, false);
        statisticsListener.recordOperationResponse("GET /done", 200, false);
        statisticsListener.recordOperationResponse("GET /done", 500, false);
        statisticsListener.recordOperationResponse("POST /uncovered", 400, false);

        FuzzingData selected = scheduler.selectNext(List.of(methodNotAllowed, saturated, uncovered));

        Assertions.assertThat(selected).isSameAs(uncovered);
    }

    @Test
    void shouldCoolDownStaleOperationAfterRepeatedNoNoveltyRounds() {
        FuzzingData stale = operation(HttpMethod.POST, "/stale", "{\"a\":1}");
        FuzzingData fresh = operation(HttpMethod.POST, "/fresh", "{\"a\":1}");

        scheduler.beginRound(stale);
        scheduler.observe(stale, "{\"a\":1}", CatsResponse.from(400, "{\"err\":\"same\"}", "", 0));
        scheduler.endRound(stale);
        for (int i = 0; i < 4; i++) {
            scheduler.beginRound(stale);
            scheduler.observe(stale, "{\"a\":2}", CatsResponse.from(400, "{\"err\":\"same\"}", "", 0));
            scheduler.endRound(stale);
        }

        Assertions.assertThat(scheduler.sliceSizeFor(stale)).isLessThan(ContinuousFuzzingScheduler.DEFAULT_SLICE_SIZE);
        Assertions.assertThat(scheduler.selectNext(List.of(stale, fresh))).isSameAs(fresh);
    }

    @Test
    void shouldStoreBoundedNoveltySeedsAndSelectFromCorpus() {
        FuzzingData op = operation(HttpMethod.POST, "/items", "{\"n\":0}");
        scheduler.beginRound(op);
        for (int i = 1; i <= 15; i++) {
            String seed = "{\"n\":" + i + "}";
            CatsResponse response = CatsResponse.from(i == 1 ? 200 : 400, "distinct-error-" + i + "-" + "x".repeat(i * 10), "", 0);
            scheduler.observe(op, seed, response);
        }
        scheduler.endRound(op);

        Assertions.assertThat(scheduler.corpusSize(op)).isBetween(2, ContinuousFuzzingScheduler.MAX_SEEDS_PER_OP);
        boolean pickedNonBaseSeed = false;
        for (int i = 0; i < 20; i++) {
            String seed = scheduler.selectSeed(op);
            if (!"{\"n\":0}".equals(seed)) {
                pickedNonBaseSeed = true;
            }
        }
        Assertions.assertThat(pickedNonBaseSeed).isTrue();
    }

    @Test
    void shouldRejectInvalidOrNonJsonSeedsAndClearStateOnReset() {
        FuzzingData op = operation(HttpMethod.POST, "/items", "{\"n\":0}");
        scheduler.beginRound(op);
        scheduler.observe(op, "not-json", CatsResponse.from(200, "ok", "", 0));
        scheduler.observe(op, "{\"n\":9}", CatsResponse.from(200, "ok", "", 0));
        scheduler.endRound(op);

        Assertions.assertThat(scheduler.corpusSize(op)).isEqualTo(1);

        scheduler.reset();
        Assertions.assertThat(scheduler.corpusSize(op)).isZero();
        Assertions.assertThat(scheduler.sliceSizeFor(op)).isEqualTo(ContinuousFuzzingScheduler.DEFAULT_SLICE_SIZE);
    }

    @Test
    void shouldAssignLargerSliceToHighPriorityOperationAfterWaveStats() {
        FuzzingData highPriority = operation(HttpMethod.POST, "/alpha", "{\"a\":1}");
        FuzzingData saturated = operation(HttpMethod.POST, "/beta", "{\"a\":1}");
        statisticsListener.recordOperationResponse("POST /alpha", 200, false);
        statisticsListener.recordOperationResponse("POST /beta", 200, false);
        statisticsListener.recordOperationResponse("POST /beta", 500, false);

        scheduler.beginRound(highPriority);
        scheduler.observe(highPriority, "{\"a\":2}", CatsResponse.from(422, "new-validation-branch", "", 0));
        scheduler.endRound(highPriority);

        Assertions.assertThat(scheduler.sliceSizeFor(highPriority)).isGreaterThan(scheduler.sliceSizeFor(saturated));
    }

    @Test
    void shouldBeDeterministicAcrossIdenticalSeeds() {
        FuzzingData first = operation(HttpMethod.GET, "/a", "{\"x\":1}");
        FuzzingData second = operation(HttpMethod.GET, "/b", "{\"x\":2}");

        CatsRandom.initRandom(99);
        ContinuousFuzzingScheduler s1 = new ContinuousFuzzingScheduler(statisticsListener);
        FuzzingData pick1 = s1.selectNext(List.of(first, second));

        CatsRandom.initRandom(99);
        ContinuousFuzzingScheduler s2 = new ContinuousFuzzingScheduler(statisticsListener);
        FuzzingData pick2 = s2.selectNext(List.of(first, second));

        Assertions.assertThat(pick1).isSameAs(pick2);
    }

    @Test
    void shouldNotTreatOperationAs405OnlyWhenNon405WasObservedInWaves() {
        FuzzingData op = operation(HttpMethod.POST, "/orders", "{\"a\":1}");
        statisticsListener.recordOperationResponse("POST /orders", 400, false);

        scheduler.beginRound(op);
        scheduler.observe(op, "{\"a\":1}", CatsResponse.from(405, "{\"error\":\"method override\"}", "", 0));
        scheduler.endRound(op);

        Assertions.assertThat(scheduler.sliceSizeFor(op)).isGreaterThan(ContinuousFuzzingScheduler.MIN_SLICE_SIZE);
    }

    @Test
    void shouldKeepRawRequestTargetMutationsOnSameOperationSegment() {
        CatsRandom.initRandom(123);
        FuzzingData op = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/v3/clusters")
                .contractPath("/v3/clusters")
                .queryParams(Set.of("limit"))
                .build();

        for (int i = 0; i < 30; i++) {
            String rawTarget = RawRequestTargetMutator.mutate(op);
            Assertions.assertThat(rawTarget).startsWith("/v3/clusters");
            Assertions.assertThat(rawTarget).doesNotStartWith("/v3/clusters/");
        }
    }

    private static FuzzingData operation(HttpMethod method, String path, String payload) {
        return FuzzingData.builder()
                .method(method)
                .path(path)
                .contractPath(path)
                .payload(payload)
                .build();
    }
}
