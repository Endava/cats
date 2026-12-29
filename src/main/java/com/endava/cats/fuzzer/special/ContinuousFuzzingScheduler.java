package com.endava.cats.fuzzer.special;

import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.JsonUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Feedback-directed multi-armed bandit scheduler and bounded novelty seed corpus for continuous
 * {@code --fillTimeBudget} fuzzing. Prioritizes operations missing 5XX or 2XX coverage, cools down
 * stale or 405-only operations, and retains interesting JSON seeds for evolutionary mutation.
 */
@ApplicationScoped
public class ContinuousFuzzingScheduler {
    public static final int DEFAULT_SLICE_SIZE = 25;
    static final int MIN_SLICE_SIZE = 10;
    static final int MAX_SLICE_SIZE = 35;
    public static final int MAX_SEEDS_PER_OP = 8;
    private static final int MAX_OPERATIONS = 2_000;
    private static final int MAX_SIGNATURES_PER_OP = 64;
    private static final int MAX_SEED_LENGTH = 16_384;
    private static final int SIGNATURE_BODY_PREFIX_LENGTH = 96;
    private static final int STALE_COOLDOWN_THRESHOLD = 3;
    private static final double BASE_SEED_PROBABILITY = 0.30;
    private static final double EXPLORATION_WEIGHT = 1.4;

    private final ExecutionStatisticsListener executionStatisticsListener;
    private final Map<String, OperationState> states = new LinkedHashMap<>();
    private int totalRounds;

    @Inject
    public ContinuousFuzzingScheduler(ExecutionStatisticsListener executionStatisticsListener) {
        this.executionStatisticsListener = executionStatisticsListener;
    }

    public void reset() {
        states.clear();
        totalRounds = 0;
    }

    public FuzzingData selectNext(List<FuzzingData> operations) {
        if (operations == null || operations.isEmpty()) {
            throw new IllegalArgumentException("operations must not be empty");
        }
        FuzzingData best = operations.getFirst();
        double bestScore = Double.NEGATIVE_INFINITY;
        for (FuzzingData candidate : operations) {
            double score = priorityScore(candidate);
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    public void beginRound(FuzzingData data) {
        OperationState state = stateFor(data);
        state.currentRoundNovelty = 0;
    }

    public void endRound(FuzzingData data) {
        OperationState state = stateFor(data);
        state.roundsRun++;
        totalRounds++;
        state.lastRoundNovelty = state.currentRoundNovelty;
        state.staleRounds = state.currentRoundNovelty > 0 ? 0 : state.staleRounds + 1;
        state.currentRoundNovelty = 0;
    }

    public void observe(FuzzingData data, String sentPayload, CatsResponse response) {
        if (data == null || response == null) {
            return;
        }
        int code = response.getResponseCode();
        if (code < 100 || code >= 600) {
            return;
        }
        OperationState state = stateFor(data);
        updateObservedClasses(state, code);
        boolean novel = recordNovelSignature(state, code, response.getBody());
        if (novel || ResponseCodeFamily.is2xxCode(code)) {
            maybeAddSeed(state, sentPayload);
        }
    }

    public String selectSeed(FuzzingData data) {
        OperationState state = stateFor(data);
        if (state.corpusSeeds.isEmpty() || CatsRandom.instance().nextDouble() < BASE_SEED_PROBABILITY) {
            return data.getPayload();
        }
        List<String> seeds = new ArrayList<>(state.corpusSeeds);
        return seeds.get(CatsRandom.instance().nextInt(seeds.size()));
    }

    public int sliceSizeFor(FuzzingData data) {
        String key = operationKey(data);
        OperationState state = states.get(key);
        if (hasObservedOnly405(key, state)) {
            return MIN_SLICE_SIZE;
        }
        boolean has2xx = hasObserved2xx(key, state);
        boolean has5xx = hasObserved5xx(key, state);
        int roundsRun = state == null ? 0 : state.roundsRun;
        if (roundsRun == 0 && !has2xx && !has5xx) {
            return DEFAULT_SLICE_SIZE;
        }
        return adaptiveSlice(state, has2xx, has5xx);
    }

    private static int adaptiveSlice(OperationState state, boolean has2xx, boolean has5xx) {
        int staleRounds = state == null ? 0 : state.staleRounds;
        int lastNovelty = state == null ? 0 : state.lastRoundNovelty;
        int roundsRun = state == null ? 0 : state.roundsRun;
        if (staleRounds >= STALE_COOLDOWN_THRESHOLD || (has2xx && has5xx && lastNovelty == 0)) {
            return MIN_SLICE_SIZE;
        }
        if ((!has5xx || !has2xx) && (lastNovelty > 0 || roundsRun == 0)) {
            return MAX_SLICE_SIZE;
        }
        return DEFAULT_SLICE_SIZE;
    }

    public int corpusSize(FuzzingData data) {
        OperationState state = states.get(operationKey(data));
        return state == null ? 0 : state.corpusSeeds.size();
    }

    private double priorityScore(FuzzingData data) {
        String key = operationKey(data);
        OperationState state = stateFor(data);
        double deficit = deficitReward(key, state);
        double novelty = Math.min(2.5, state.totalNovelty * 0.35);
        double cooldown = Math.min(3.5, state.staleRounds * 0.8);
        double exploration = EXPLORATION_WEIGHT * Math.sqrt(Math.log(totalRounds + 2.0) / (state.roundsRun + 1.0));
        double jitter = CatsRandom.instance().nextDouble() * 1e-4;
        return deficit + novelty - cooldown + exploration + jitter;
    }

    private double deficitReward(String key, OperationState state) {
        if (hasObservedOnly405(key, state)) {
            return -3.0;
        }
        boolean has2xx = hasObserved2xx(key, state);
        boolean has5xx = hasObserved5xx(key, state);
        if (!has5xx && has2xx) {
            return 4.0;
        }
        if (!has2xx) {
            return 3.5;
        }
        return 1.0;
    }

    private boolean hasObserved2xx(String key, OperationState state) {
        return (state != null && state.observed2xx)
                || (executionStatisticsListener != null && executionStatisticsListener.hasObserved2xx(key));
    }

    private boolean hasObserved5xx(String key, OperationState state) {
        return (state != null && state.observed5xx)
                || (executionStatisticsListener != null && executionStatisticsListener.hasObserved5xx(key));
    }

    private boolean hasObservedOnly405(String key, OperationState state) {
        boolean statsOnly405 = executionStatisticsListener != null && executionStatisticsListener.hasObservedOnly405(key);
        boolean statsNon405 = executionStatisticsListener != null && executionStatisticsListener.hasObservedNon405(key);
        boolean localNon405 = state != null && state.observedNon405;
        boolean local405 = state != null && state.observed405;
        return (statsOnly405 || local405) && !localNon405 && !statsNon405;
    }

    private static void updateObservedClasses(OperationState state, int code) {
        if (ResponseCodeFamily.is2xxCode(code)) {
            state.observed2xx = true;
        } else if (ResponseCodeFamily.is5xxCode(code)) {
            state.observed5xx = true;
        }
        if (code == 405) {
            state.observed405 = true;
        } else if (code > 0) {
            state.observedNon405 = true;
        }
    }

    private static boolean recordNovelSignature(OperationState state, int code, String body) {
        String signature = responseSignature(code, body);
        if (state.seenSignatures.contains(signature) || state.seenSignatures.size() >= MAX_SIGNATURES_PER_OP) {
            return false;
        }
        state.seenSignatures.add(signature);
        state.currentRoundNovelty++;
        state.totalNovelty++;
        return true;
    }

    private static void maybeAddSeed(OperationState state, String sentPayload) {
        if (sentPayload == null || sentPayload.length() > MAX_SEED_LENGTH
                || JsonUtils.isEmptyPayload(sentPayload) || !JsonUtils.isValidJson(sentPayload)
                || state.corpusSeeds.contains(sentPayload)) {
            return;
        }
        if (state.corpusSeeds.size() >= MAX_SEEDS_PER_OP) {
            state.corpusSeeds.removeFirst();
        }
        state.corpusSeeds.addLast(sentPayload);
    }

    private static String responseSignature(int code, String body) {
        String safeBody = body == null ? "" : body;
        int bucket = safeBody.isEmpty() ? 0 : (int) (Math.log(safeBody.length() + 1.0) / Math.log(2.0));
        String prefix = normalizePrefix(safeBody);
        return "%d:%d:%s".formatted(code, bucket, prefix);
    }

    private static String normalizePrefix(String body) {
        StringBuilder normalized = new StringBuilder(SIGNATURE_BODY_PREFIX_LENGTH);
        int limit = Math.min(body.length(), SIGNATURE_BODY_PREFIX_LENGTH);
        for (int i = 0; i < limit; i++) {
            char ch = body.charAt(i);
            if (Character.isDigit(ch)) {
                normalized.append('#');
            } else if (!Character.isWhitespace(ch)) {
                normalized.append(Character.toLowerCase(ch));
            }
        }
        return normalized.toString().toLowerCase(Locale.ROOT);
    }

    private OperationState stateFor(FuzzingData data) {
        String key = operationKey(data);
        OperationState existing = states.get(key);
        if (existing != null) {
            return existing;
        }
        if (states.size() >= MAX_OPERATIONS) {
            return new OperationState();
        }
        OperationState created = new OperationState();
        states.put(key, created);
        return created;
    }

    static String operationKey(FuzzingData data) {
        String path = data.getContractPath() != null && !data.getContractPath().isBlank()
                ? data.getContractPath()
                : data.getPath();
        String method = data.getMethod() != null ? data.getMethod().name() : "";
        return method.isBlank() ? String.valueOf(path) : method + " " + path;
    }

    private static final class OperationState {
        private int roundsRun;
        private int staleRounds;
        private int currentRoundNovelty;
        private int lastRoundNovelty;
        private int totalNovelty;
        private boolean observed2xx;
        private boolean observed5xx;
        private boolean observed405;
        private boolean observedNon405;
        private final Set<String> seenSignatures = new LinkedHashSet<>();
        private final Deque<String> corpusSeeds = new ArrayDeque<>();
    }
}
