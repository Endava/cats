package com.endava.cats.fuzzer.fields.base;

import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.SecurityFinding;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

@QuarkusTest
class BooleanDifferentialOracleTest {
    private static final CatsResponse MATCHING_USER = response(200, "{\"users\":[{\"id\":1,\"username\":\"alice\"}]}");
    private static final CatsResponse EMPTY_USERS = response(200, "{\"users\":[]}");
    private static final BooleanDifferentialOracle.FindingMeta SQL_META =
            new BooleanDifferentialOracle.FindingMeta("SQL injection vulnerability detected", "SQL");

    @Test
    void shouldConfirmAndStyleBooleanDifferentialWhenTrueMatchesBaselineFalseDiffersAndPairReproduces() {
        BooleanInjectionPair pair = BooleanInjectionPair.andSuffix("SQL single-quote AND", "' AND '1'='1", "' AND '1'='2");
        String neutral = pair.neutralPayload().apply("alice");
        String divergent = pair.divergentPayload().apply("alice");

        Optional<SecurityFinding> finding = BooleanDifferentialOracle.verify(
                EMPTY_USERS,
                new BooleanDifferentialOracle.DifferentialCheck(
                        pair,
                        new BooleanDifferentialOracle.ProbeValues("alice", neutral, divergent),
                        new BooleanDifferentialOracle.ProbeTransport(
                                () -> MATCHING_USER,
                                () -> MATCHING_USER,
                                payload -> payload.equals(neutral) ? MATCHING_USER : EMPTY_USERS),
                        SQL_META));

        Assertions.assertThat(finding).isPresent();
        Assertions.assertThat(finding.orElseThrow().confidence()).isEqualTo(FindingConfidence.CONFIRMED);
        Assertions.assertThat(finding.orElseThrow().reason()).isEqualTo("SQL injection vulnerability detected");
    }

    @Test
    void shouldConfirmOrStyleBooleanDifferentialWhenBaselineIsEmptyAndOrTrueBroadensResults() {
        BooleanInjectionPair pair = BooleanInjectionPair.orSuffix("SQL single-quote OR", "' OR '1'='2", "' OR '1'='1");
        String neutral = pair.neutralPayload().apply("unknown");
        String divergent = pair.divergentPayload().apply("unknown");

        Optional<SecurityFinding> finding = BooleanDifferentialOracle.verify(
                MATCHING_USER,
                new BooleanDifferentialOracle.DifferentialCheck(
                        pair,
                        new BooleanDifferentialOracle.ProbeValues("unknown", neutral, divergent),
                        new BooleanDifferentialOracle.ProbeTransport(
                                () -> EMPTY_USERS,
                                () -> EMPTY_USERS,
                                payload -> payload.equals(neutral) ? EMPTY_USERS : MATCHING_USER),
                        SQL_META));

        Assertions.assertThat(finding).isPresent();
        Assertions.assertThat(finding.orElseThrow().confidence()).isEqualTo(FindingConfidence.CONFIRMED);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 422, 500, 954})
    void shouldRejectValidationAndServerErrorResponsesWithoutFetchingBaselineOrNeutralProbe(int statusCode) {
        AtomicInteger baselineCalls = new AtomicInteger();
        AtomicInteger replayCalls = new AtomicInteger();
        BooleanInjectionPair pair = BooleanInjectionPair.andSuffix("SQL single-quote AND", "' AND '1'='1", "' AND '1'='2");

        Optional<SecurityFinding> finding = BooleanDifferentialOracle.verify(
                response(statusCode, "{\"error\":\"rejected\"}"),
                new BooleanDifferentialOracle.DifferentialCheck(
                        pair,
                        new BooleanDifferentialOracle.ProbeValues("alice", "alice' AND '1'='1", "alice' AND '1'='2"),
                        new BooleanDifferentialOracle.ProbeTransport(
                                () -> {
                                    baselineCalls.incrementAndGet();
                                    return MATCHING_USER;
                                },
                                () -> MATCHING_USER,
                                _ -> {
                                    replayCalls.incrementAndGet();
                                    return MATCHING_USER;
                                }),
                        SQL_META));

        Assertions.assertThat(finding).isEmpty();
        Assertions.assertThat(baselineCalls).hasValue(0);
        Assertions.assertThat(replayCalls).hasValue(0);
    }

    @Test
    void shouldSkipNeutralProbeWhenFieldIsIgnoredAndDivergentMatchesBaseline() {
        AtomicInteger replayCalls = new AtomicInteger();
        BooleanInjectionPair pair = BooleanInjectionPair.andSuffix("SQL single-quote AND", "' AND '1'='1", "' AND '1'='2");

        Optional<SecurityFinding> finding = BooleanDifferentialOracle.verify(
                MATCHING_USER,
                new BooleanDifferentialOracle.DifferentialCheck(
                        pair,
                        new BooleanDifferentialOracle.ProbeValues("alice", "alice' AND '1'='1", "alice' AND '1'='2"),
                        new BooleanDifferentialOracle.ProbeTransport(
                                () -> MATCHING_USER,
                                () -> MATCHING_USER,
                                _ -> {
                                    replayCalls.incrementAndGet();
                                    return MATCHING_USER;
                                }),
                        SQL_META));

        Assertions.assertThat(finding).isEmpty();
        Assertions.assertThat(replayCalls).hasValue(0);
    }

    @Test
    void shouldRejectWhenBaselineIsUnstableAcrossReads() {
        BooleanInjectionPair pair = BooleanInjectionPair.andSuffix("SQL single-quote AND", "' AND '1'='1", "' AND '1'='2");
        String neutral = pair.neutralPayload().apply("alice");
        String divergent = pair.divergentPayload().apply("alice");

        Optional<SecurityFinding> finding = BooleanDifferentialOracle.verify(
                EMPTY_USERS,
                new BooleanDifferentialOracle.DifferentialCheck(
                        pair,
                        new BooleanDifferentialOracle.ProbeValues("alice", neutral, divergent),
                        new BooleanDifferentialOracle.ProbeTransport(
                                () -> MATCHING_USER,
                                () -> EMPTY_USERS,
                                payload -> payload.equals(neutral) ? MATCHING_USER : EMPTY_USERS),
                        SQL_META));

        Assertions.assertThat(finding).isEmpty();
    }

    @Test
    void shouldRejectWhenDifferentialDoesNotReproduceOnReplay() {
        BooleanInjectionPair pair = BooleanInjectionPair.andSuffix("SQL single-quote AND", "' AND '1'='1", "' AND '1'='2");
        String neutral = pair.neutralPayload().apply("alice");
        String divergent = pair.divergentPayload().apply("alice");

        Optional<SecurityFinding> finding = BooleanDifferentialOracle.verify(
                EMPTY_USERS,
                new BooleanDifferentialOracle.DifferentialCheck(
                        pair,
                        new BooleanDifferentialOracle.ProbeValues("alice", neutral, divergent),
                        new BooleanDifferentialOracle.ProbeTransport(
                                () -> MATCHING_USER,
                                () -> MATCHING_USER,
                                _ -> MATCHING_USER),
                        SQL_META));

        Assertions.assertThat(finding).isEmpty();
    }

    @Test
    void shouldConfirmDifferentialDespiteNonNameVolatileFieldsWhenLearnedPathsSupplied() {
        BooleanInjectionPair pair = BooleanInjectionPair.andSuffix("SQL single-quote AND", "' AND '1'='1", "' AND '1'='2");
        String neutral = pair.neutralPayload().apply("alice");
        String divergent = pair.divergentPayload().apply("alice");
        AtomicInteger seq = new AtomicInteger();

        Optional<SecurityFinding> finding = BooleanDifferentialOracle.verify(
                response(200, "{\"users\":[],\"lastSeen\":\"t0\",\"seq\":0}"),
                new BooleanDifferentialOracle.DifferentialCheck(
                        pair,
                        new BooleanDifferentialOracle.ProbeValues("alice", neutral, divergent),
                        new BooleanDifferentialOracle.ProbeTransport(
                                () -> response(200, "{\"users\":[{\"id\":1}],\"lastSeen\":\"t" + seq.incrementAndGet() + "\",\"seq\":" + seq.get() + "}"),
                                () -> response(200, "{\"users\":[{\"id\":1}],\"lastSeen\":\"t" + seq.incrementAndGet() + "\",\"seq\":" + seq.get() + "}"),
                                payload -> payload.equals(neutral)
                                        ? response(200, "{\"users\":[{\"id\":1}],\"lastSeen\":\"t" + seq.incrementAndGet() + "\",\"seq\":" + seq.get() + "}")
                                        : response(200, "{\"users\":[],\"lastSeen\":\"t" + seq.incrementAndGet() + "\",\"seq\":" + seq.get() + "}")),
                        SQL_META,
                        Set.of("$.lastSeen", "$.seq")));

        Assertions.assertThat(finding).isPresent();
        Assertions.assertThat(finding.orElseThrow().confidence()).isEqualTo(FindingConfidence.CONFIRMED);
    }

    @Test
    void shouldEvaluateEligibleStatusesTruncateLongValuesAndRejectBadBaselineNeutralOrReplay() {
        Assertions.assertThat(BooleanDifferentialOracle.isEligibleDivergentStatus(null, false)).isFalse();
        Assertions.assertThat(BooleanDifferentialOracle.isEligibleDivergentStatus(response(200, "ok"), true)).isTrue();
        Assertions.assertThat(BooleanDifferentialOracle.isEligibleDivergentStatus(response(404, "no"), true)).isFalse();
        Assertions.assertThat(BooleanDifferentialOracle.isEligibleDivergentStatus(response(401, "u"), false)).isTrue();
        Assertions.assertThat(BooleanDifferentialOracle.isEligibleDivergentStatus(response(403, "f"), false)).isTrue();
        Assertions.assertThat(BooleanDifferentialOracle.isEligibleDivergentStatus(response(404, "m"), false)).isTrue();

        BooleanInjectionPair pair = BooleanInjectionPair.andSuffix("SQL AND", "' AND '1'='1", "' AND '1'='2");
        String longNeutral = "a".repeat(60);
        String longDivergent = "b".repeat(60);
        CatsResponse divergent404 = response(404, "{\"error\":\"not found\"}");

        Optional<SecurityFinding> confirmed = BooleanDifferentialOracle.verify(divergent404,
                new BooleanDifferentialOracle.DifferentialCheck(pair,
                        new BooleanDifferentialOracle.ProbeValues("orig", longNeutral, longDivergent),
                        new BooleanDifferentialOracle.ProbeTransport(
                                () -> MATCHING_USER, () -> MATCHING_USER,
                                p -> p.equals(longNeutral) ? MATCHING_USER : divergent404),
                        SQL_META, null));
        Assertions.assertThat(confirmed).isPresent();
        Assertions.assertThat(confirmed.orElseThrow().message()).contains("...").contains("reproduced on replay");

        var values = new BooleanDifferentialOracle.ProbeValues("orig", "neutral", "divergent");
        Assertions.assertThat(BooleanDifferentialOracle.verify(divergent404,
                new BooleanDifferentialOracle.DifferentialCheck(pair, values,
                        new BooleanDifferentialOracle.ProbeTransport(() -> response(500, "err"), () -> MATCHING_USER, _ -> MATCHING_USER),
                        SQL_META))).isEmpty();
        Assertions.assertThat(BooleanDifferentialOracle.verify(divergent404,
                new BooleanDifferentialOracle.DifferentialCheck(pair, values,
                        new BooleanDifferentialOracle.ProbeTransport(() -> MATCHING_USER, () -> MATCHING_USER, _ -> response(500, "err")),
                        SQL_META))).isEmpty();

        AtomicInteger neutralCalls = new AtomicInteger();
        Assertions.assertThat(BooleanDifferentialOracle.verify(divergent404,
                new BooleanDifferentialOracle.DifferentialCheck(pair, values,
                        new BooleanDifferentialOracle.ProbeTransport(() -> MATCHING_USER, () -> MATCHING_USER,
                                p -> p.equals("neutral") && neutralCalls.getAndIncrement() == 0 ? MATCHING_USER : response(500, "err")),
                        SQL_META))).isEmpty();
        Assertions.assertThat(BooleanDifferentialOracle.verify(divergent404,
                new BooleanDifferentialOracle.DifferentialCheck(pair, values,
                        new BooleanDifferentialOracle.ProbeTransport(() -> MATCHING_USER, () -> MATCHING_USER,
                                p -> p.equals("neutral") ? MATCHING_USER : response(500, "err")),
                        SQL_META))).isEmpty();
        Assertions.assertThat(BooleanDifferentialOracle.verify(divergent404,
                new BooleanDifferentialOracle.DifferentialCheck(pair, values,
                        new BooleanDifferentialOracle.ProbeTransport(() -> MATCHING_USER, () -> MATCHING_USER,
                                p -> p.equals("neutral") ? MATCHING_USER : response(403, "{\"different\":true}")),
                        SQL_META))).isEmpty();
    }

    private static CatsResponse response(int status, String body) {
        return CatsResponse.builder().responseCode(status).body(body).build();
    }
}
