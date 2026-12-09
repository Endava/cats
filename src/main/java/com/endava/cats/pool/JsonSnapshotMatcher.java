package com.endava.cats.pool;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Matches unordered JSON array elements across two snapshots using linear-time exact and unique-key passes
 * before falling back to field-similarity pairing.
 */
final class JsonSnapshotMatcher {
    private static final int MAX_PAIRWISE_COMPARISONS = 10_000;
    private static final int IDENTIFIER_MATCH_WEIGHT = 10;
    private static final int FIELD_MATCH_WEIGHT = 2;
    private static final int SHARED_KEY_WEIGHT = 1;
    private static final Set<String> IDENTIFIER_KEYS = Set.of(
            "id", "uuid", "guid", "sku", "code", "key", "name", "slug", "email");
    private static final Set<String> ENTITY_ID_KEYS = Set.of("id", "uuid", "guid", "sku");

    private JsonSnapshotMatcher() {
    }

    static ObjectMatchResult matchAllObjects(List<JsonSnapshot.Obj> first, List<JsonSnapshot.Obj> second) {
        List<ObjectPair> pairs = new ArrayList<>();
        Map<String, Deque<JsonSnapshot.Obj>> buckets = indexByCanonicalKey(second);
        List<JsonSnapshot.Obj> unmatchedFirst = matchExactObjects(first, buckets, pairs);
        List<JsonSnapshot.Obj> unmatchedSecond = drainBuckets(buckets);
        ObjectMatchResult rest = matchUnmatchedObjects(unmatchedFirst, unmatchedSecond);
        pairs.addAll(rest.pairs());
        return new ObjectMatchResult(List.copyOf(pairs), rest.unmatchedFirst(), rest.unmatchedSecond());
    }

    static ObjectMatchResult matchUnmatchedObjects(List<JsonSnapshot.Obj> first, List<JsonSnapshot.Obj> second) {
        if (first.isEmpty() || second.isEmpty()) {
            return new ObjectMatchResult(List.of(), first, second);
        }
        List<ObjectPair> pairs = new ArrayList<>();
        UnmatchedObjects remaining = new UnmatchedObjects(first, second);
        if (exceedsPairwiseLimit(remaining)) {
            remaining = pairLargeObjectsByUniqueKeys(remaining, pairs);
        }
        return finishObjectMatching(remaining, pairs);
    }

    static List<ArrPair> matchAllArrays(List<JsonSnapshot.Arr> first, List<JsonSnapshot.Arr> second) {
        List<ArrPair> pairs = new ArrayList<>();
        Map<String, Deque<JsonSnapshot.Arr>> buckets = indexByCanonicalKey(second);
        List<JsonSnapshot.Arr> unmatchedFirst = new ArrayList<>();
        for (JsonSnapshot.Arr arr : first) {
            Deque<JsonSnapshot.Arr> bucket = buckets.get(arr.canonicalKey());
            if (bucket != null && !bucket.isEmpty()) {
                pairs.add(new ArrPair(arr, bucket.removeFirst()));
            } else {
                unmatchedFirst.add(arr);
            }
        }
        appendPositionalArrayPairs(unmatchedFirst, drainBuckets(buckets), pairs);
        return List.copyOf(pairs);
    }

    static boolean hasConflictingEntityId(JsonSnapshot.Obj first, JsonSnapshot.Obj second) {
        return first.fields().entrySet().stream()
                .filter(entry -> ENTITY_ID_KEYS.contains(entry.getKey().toLowerCase(Locale.ROOT)))
                .anyMatch(entry -> {
                    JsonSnapshot.SnapshotNode other = second.fields().get(entry.getKey());
                    return other != null && !entry.getValue().canonicalKey().equals(other.canonicalKey());
                });
    }

    static boolean hasMatchingEntityId(JsonSnapshot.Obj first, JsonSnapshot.Obj second) {
        return !hasConflictingEntityId(first, second) && first.fields().entrySet().stream()
                .filter(entry -> ENTITY_ID_KEYS.contains(entry.getKey().toLowerCase(Locale.ROOT)))
                .filter(entry -> isMeaningfulEntityIdValue(entry.getValue()))
                .anyMatch(entry -> {
                    JsonSnapshot.SnapshotNode other = second.fields().get(entry.getKey());
                    return other != null && entry.getValue().canonicalKey().equals(other.canonicalKey());
                });
    }

    private static boolean isMeaningfulEntityIdValue(JsonSnapshot.SnapshotNode node) {
        if (!(node instanceof JsonSnapshot.Primitive(String token))) {
            return false;
        }
        if (token.startsWith("str:")) {
            return StringUtils.isNotBlank(token.substring(4));
        }
        return token.startsWith("num:");
    }

    private static ObjectMatchResult finishObjectMatching(UnmatchedObjects remaining, List<ObjectPair> pairs) {
        if (remaining.first().isEmpty() || remaining.second().isEmpty()) {
            return new ObjectMatchResult(List.copyOf(pairs), remaining.first(), remaining.second());
        }
        if (!exceedsPairwiseLimit(remaining)) {
            ObjectMatchResult sim = matchObjectsByBestSimilarity(remaining.first(), remaining.second());
            pairs.addAll(sim.pairs());
            return new ObjectMatchResult(List.copyOf(pairs), sim.unmatchedFirst(), sim.unmatchedSecond());
        }
        return finishPositionally(remaining, pairs);
    }

    private static ObjectMatchResult finishPositionally(UnmatchedObjects remaining, List<ObjectPair> pairs) {
        int paired = Math.min(remaining.first().size(), remaining.second().size());
        for (int i = 0; i < paired; i++) {
            pairs.add(new ObjectPair(remaining.first().get(i), remaining.second().get(i)));
        }
        return new ObjectMatchResult(List.copyOf(pairs),
                remaining.first().subList(paired, remaining.first().size()),
                remaining.second().subList(paired, remaining.second().size()));
    }

    private static UnmatchedObjects pairLargeObjectsByUniqueKeys(UnmatchedObjects initial, List<ObjectPair> pairs) {
        UnmatchedObjects remaining = pairByBestUniqueKeyIfLarge(initial, true, pairs);
        remaining = pairByEqualKeysIfLarge(remaining, true, pairs);
        remaining = pairByBestUniqueKeyIfLarge(remaining, false, pairs);
        return pairByEqualKeysIfLarge(remaining, false, pairs);
    }

    private static UnmatchedObjects pairByEqualKeysIfLarge(UnmatchedObjects remaining, boolean uniqueOnly,
                                                           List<ObjectPair> pairs) {
        if (!exceedsPairwiseLimit(remaining)) {
            return remaining;
        }
        List<String> equalKeys = findEqualMultisetKeys(remaining.first(), remaining.second());
        if (equalKeys.isEmpty()) {
            return remaining;
        }
        Function<JsonSnapshot.Obj, String> signatureFn = obj -> projectedSignature(obj, equalKeys);
        return uniqueOnly
                ? pairByUniqueSignature(remaining, signatureFn, pairs)
                : pairByPartitioningSignature(remaining, signatureFn, pairs);
    }

    private static UnmatchedObjects pairByBestUniqueKeyIfLarge(UnmatchedObjects remaining, boolean identifierOnly,
                                                               List<ObjectPair> pairs) {
        if (!exceedsPairwiseLimit(remaining)) {
            return remaining;
        }
        return findBestUniqueKey(remaining.first(), remaining.second(), identifierOnly)
                .map(key -> pairByUniqueSignature(remaining, obj -> singleKeySignature(obj, key), pairs))
                .orElse(remaining);
    }

    private static UnmatchedObjects pairByPartitioningSignature(UnmatchedObjects input,
                                                                Function<JsonSnapshot.Obj, String> signatureFn,
                                                                List<ObjectPair> pairs) {
        Map<String, Deque<JsonSnapshot.Obj>> buckets = groupBySignature(input.second(), signatureFn);
        if (buckets.size() <= 1) {
            return input;
        }
        List<JsonSnapshot.Obj> nextFirst = drainMatchingBuckets(input.first(), signatureFn, buckets, pairs);
        return new UnmatchedObjects(nextFirst, drainBuckets(buckets));
    }

    private static UnmatchedObjects pairByUniqueSignature(UnmatchedObjects input,
                                                          Function<JsonSnapshot.Obj, String> signatureFn,
                                                          List<ObjectPair> pairs) {
        Map<String, Integer> firstCounts = countSignatures(input.first(), signatureFn);
        Map<String, Integer> secondCounts = countSignatures(input.second(), signatureFn);
        Map<String, JsonSnapshot.Obj> uniqueSecond = collectUniqueSecond(
                input.second(), signatureFn, firstCounts, secondCounts);
        if (uniqueSecond.isEmpty()) {
            return input;
        }
        List<JsonSnapshot.Obj> nextFirst = matchUniqueFirst(input.first(), signatureFn, uniqueSecond, pairs);
        List<JsonSnapshot.Obj> nextSecond = input.second().stream()
                .filter(obj -> !isUniquePair(signatureFn.apply(obj), firstCounts, secondCounts))
                .toList();
        return new UnmatchedObjects(nextFirst, nextSecond);
    }

    private static Map<String, JsonSnapshot.Obj> collectUniqueSecond(List<JsonSnapshot.Obj> objects,
                                                                     Function<JsonSnapshot.Obj, String> signatureFn,
                                                                     Map<String, Integer> firstCounts,
                                                                     Map<String, Integer> secondCounts) {
        Map<String, JsonSnapshot.Obj> unique = new LinkedHashMap<>();
        for (JsonSnapshot.Obj obj : objects) {
            String sig = signatureFn.apply(obj);
            if (isUniquePair(sig, firstCounts, secondCounts)) {
                unique.put(sig, obj);
            }
        }
        return unique;
    }

    private static List<JsonSnapshot.Obj> matchUniqueFirst(List<JsonSnapshot.Obj> objects,
                                                           Function<JsonSnapshot.Obj, String> signatureFn,
                                                           Map<String, JsonSnapshot.Obj> uniqueSecond,
                                                           List<ObjectPair> pairs) {
        List<JsonSnapshot.Obj> unmatched = new ArrayList<>();
        for (JsonSnapshot.Obj obj : objects) {
            String sig = signatureFn.apply(obj);
            JsonSnapshot.Obj partner = sig == null ? null : uniqueSecond.remove(sig);
            if (partner != null) {
                pairs.add(new ObjectPair(obj, partner));
            } else {
                unmatched.add(obj);
            }
        }
        return unmatched;
    }

    private static boolean isUniquePair(String sig, Map<String, Integer> firstCounts,
                                        Map<String, Integer> secondCounts) {
        return sig != null && firstCounts.getOrDefault(sig, 0) == 1 && secondCounts.getOrDefault(sig, 0) == 1;
    }

    private static List<String> findEqualMultisetKeys(List<JsonSnapshot.Obj> first, List<JsonSnapshot.Obj> second) {
        Map<String, Map<String, Integer>> firstMultisets = fieldValueMultisets(first);
        Map<String, Map<String, Integer>> secondMultisets = fieldValueMultisets(second);
        return firstMultisets.entrySet().stream()
                .filter(entry -> entry.getValue().equals(secondMultisets.get(entry.getKey())))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    private static Optional<String> findBestUniqueKey(List<JsonSnapshot.Obj> first, List<JsonSnapshot.Obj> second,
                                                      boolean identifierOnly) {
        Map<String, Map<String, Integer>> firstMultisets = fieldValueMultisets(first);
        Map<String, Map<String, Integer>> secondMultisets = fieldValueMultisets(second);
        return firstMultisets.entrySet().stream()
                .filter(entry -> !identifierOnly || isIdentifierLikeKey(entry.getKey()))
                .map(entry -> scoreKeyCandidate(entry.getKey(), entry.getValue(), secondMultisets.get(entry.getKey())))
                .filter(candidate -> candidate.uniqueMatches() > 0)
                .max(Comparator.comparingInt(KeyCandidate::uniqueMatches)
                        .thenComparing(KeyCandidate::identifierLike))
                .map(KeyCandidate::key);
    }

    private static KeyCandidate scoreKeyCandidate(String key, Map<String, Integer> firstCounts,
                                                  Map<String, Integer> secondCounts) {
        if (secondCounts == null) {
            return new KeyCandidate(key, 0, false);
        }
        int matches = (int) firstCounts.entrySet().stream()
                .filter(entry -> entry.getValue() == 1 && secondCounts.getOrDefault(entry.getKey(), 0) == 1)
                .count();
        return new KeyCandidate(key, matches, isIdentifierLikeKey(key));
    }

    private static ObjectMatchResult matchObjectsByBestSimilarity(List<JsonSnapshot.Obj> first,
                                                                  List<JsonSnapshot.Obj> second) {
        List<ScoredPair> candidates = buildSortedCandidates(first, second);
        boolean[] usedFirst = new boolean[first.size()];
        boolean[] usedSecond = new boolean[second.size()];
        List<ObjectPair> pairs = selectGreedyPairs(
                new UnmatchedObjects(first, second), candidates, usedFirst, usedSecond);
        return new ObjectMatchResult(List.copyOf(pairs),
                collectUnmatchedItems(first, usedFirst), collectUnmatchedItems(second, usedSecond));
    }

    private static List<ScoredPair> buildSortedCandidates(List<JsonSnapshot.Obj> first, List<JsonSnapshot.Obj> second) {
        List<ScoredPair> candidates = new ArrayList<>(first.size() * second.size());
        for (int i = 0; i < first.size(); i++) {
            for (int j = 0; j < second.size(); j++) {
                candidates.add(new ScoredPair(i, j, objectSimilarityScore(first.get(i), second.get(j))));
            }
        }
        candidates.sort(Comparator.comparingInt(ScoredPair::score).reversed()
                .thenComparingInt(ScoredPair::firstIndex)
                .thenComparingInt(ScoredPair::secondIndex));
        return candidates;
    }

    private static List<ObjectPair> selectGreedyPairs(UnmatchedObjects inputs, List<ScoredPair> candidates,
                                                      boolean[] usedFirst, boolean[] usedSecond) {
        List<ObjectPair> pairs = new ArrayList<>();
        for (ScoredPair pair : candidates) {
            if (!usedFirst[pair.firstIndex()] && !usedSecond[pair.secondIndex()]) {
                usedFirst[pair.firstIndex()] = true;
                usedSecond[pair.secondIndex()] = true;
                pairs.add(new ObjectPair(
                        inputs.first().get(pair.firstIndex()), inputs.second().get(pair.secondIndex())));
            }
        }
        return pairs;
    }

    private static int objectSimilarityScore(JsonSnapshot.Obj first, JsonSnapshot.Obj second) {
        int score = 0;
        for (Map.Entry<String, JsonSnapshot.SnapshotNode> entry : first.fields().entrySet()) {
            JsonSnapshot.SnapshotNode other = second.fields().get(entry.getKey());
            if (other == null) {
                continue;
            }
            score += entry.getValue().canonicalKey().equals(other.canonicalKey())
                    ? (isIdentifierLikeKey(entry.getKey()) ? IDENTIFIER_MATCH_WEIGHT : FIELD_MATCH_WEIGHT)
                    : SHARED_KEY_WEIGHT;
        }
        return score;
    }

    private static boolean isIdentifierLikeKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return IDENTIFIER_KEYS.contains(lower) || lower.endsWith("id") || lower.endsWith("_id")
                || lower.endsWith("sku") || lower.endsWith("code") || lower.endsWith("key");
    }

    private static boolean exceedsPairwiseLimit(UnmatchedObjects remaining) {
        return (long) remaining.first().size() * remaining.second().size() > MAX_PAIRWISE_COMPARISONS;
    }

    private static <T extends JsonSnapshot.SnapshotNode> Map<String, Deque<T>> indexByCanonicalKey(List<T> items) {
        Map<String, Deque<T>> buckets = new LinkedHashMap<>();
        for (T item : items) {
            buckets.computeIfAbsent(item.canonicalKey(), _ -> new ArrayDeque<>()).addLast(item);
        }
        return buckets;
    }

    private static List<JsonSnapshot.Obj> matchExactObjects(List<JsonSnapshot.Obj> first,
                                                            Map<String, Deque<JsonSnapshot.Obj>> buckets,
                                                            List<ObjectPair> pairs) {
        List<JsonSnapshot.Obj> unmatched = new ArrayList<>();
        for (JsonSnapshot.Obj obj : first) {
            Deque<JsonSnapshot.Obj> bucket = buckets.get(obj.canonicalKey());
            if (bucket != null && !bucket.isEmpty()) {
                pairs.add(new ObjectPair(obj, bucket.removeFirst()));
            } else {
                unmatched.add(obj);
            }
        }
        return unmatched;
    }

    private static Map<String, Deque<JsonSnapshot.Obj>> groupBySignature(
            List<JsonSnapshot.Obj> objects, Function<JsonSnapshot.Obj, String> signatureFn) {
        Map<String, Deque<JsonSnapshot.Obj>> buckets = new LinkedHashMap<>();
        for (JsonSnapshot.Obj obj : objects) {
            String sig = signatureFn.apply(obj);
            if (sig != null) {
                buckets.computeIfAbsent(sig, _ -> new ArrayDeque<>()).addLast(obj);
            }
        }
        return buckets;
    }

    private static List<JsonSnapshot.Obj> drainMatchingBuckets(List<JsonSnapshot.Obj> first,
                                                               Function<JsonSnapshot.Obj, String> signatureFn,
                                                               Map<String, Deque<JsonSnapshot.Obj>> buckets,
                                                               List<ObjectPair> pairs) {
        List<JsonSnapshot.Obj> unmatched = new ArrayList<>();
        for (JsonSnapshot.Obj obj : first) {
            String sig = signatureFn.apply(obj);
            Deque<JsonSnapshot.Obj> bucket = sig == null ? null : buckets.get(sig);
            if (bucket != null && !bucket.isEmpty()) {
                pairs.add(new ObjectPair(obj, bucket.removeFirst()));
            } else {
                unmatched.add(obj);
            }
        }
        return unmatched;
    }

    private static <T> List<T> drainBuckets(Map<String, Deque<T>> buckets) {
        return buckets.values().stream().flatMap(Deque::stream).toList();
    }

    private static void appendPositionalArrayPairs(List<JsonSnapshot.Arr> first, List<JsonSnapshot.Arr> second,
                                                   List<ArrPair> pairs) {
        int paired = Math.min(first.size(), second.size());
        for (int i = 0; i < paired; i++) {
            pairs.add(new ArrPair(first.get(i), second.get(i)));
        }
    }

    private static List<JsonSnapshot.Obj> collectUnmatchedItems(List<JsonSnapshot.Obj> items, boolean[] used) {
        List<JsonSnapshot.Obj> unmatched = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (!used[i]) {
                unmatched.add(items.get(i));
            }
        }
        return unmatched;
    }

    private static Map<String, Map<String, Integer>> fieldValueMultisets(List<JsonSnapshot.Obj> objects) {
        Map<String, Map<String, Integer>> multisets = new LinkedHashMap<>();
        for (JsonSnapshot.Obj obj : objects) {
            obj.fields().forEach((key, value) -> multisets
                    .computeIfAbsent(key, _ -> new LinkedHashMap<>())
                    .merge(value.canonicalKey(), 1, Integer::sum));
        }
        return multisets;
    }

    private static Map<String, Integer> countSignatures(List<JsonSnapshot.Obj> objects,
                                                        Function<JsonSnapshot.Obj, String> signatureFn) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (JsonSnapshot.Obj obj : objects) {
            String sig = signatureFn.apply(obj);
            if (sig != null) {
                counts.merge(sig, 1, Integer::sum);
            }
        }
        return counts;
    }

    private static String projectedSignature(JsonSnapshot.Obj obj, List<String> keys) {
        StringBuilder sb = new StringBuilder();
        for (String key : keys) {
            JsonSnapshot.SnapshotNode value = obj.fields().get(key);
            if (value == null) {
                sb.append("-;");
            } else {
                String canonical = value.canonicalKey();
                sb.append(canonical.length()).append(':').append(canonical).append(';');
            }
        }
        return sb.toString();
    }

    private static String singleKeySignature(JsonSnapshot.Obj obj, String key) {
        JsonSnapshot.SnapshotNode value = obj.fields().get(key);
        return value == null ? null : value.canonicalKey();
    }

    record ObjectPair(JsonSnapshot.Obj first, JsonSnapshot.Obj second) {
    }

    record ArrPair(JsonSnapshot.Arr first, JsonSnapshot.Arr second) {
    }

    record ObjectMatchResult(List<ObjectPair> pairs, List<JsonSnapshot.Obj> unmatchedFirst,
                             List<JsonSnapshot.Obj> unmatchedSecond) {
    }

    private record UnmatchedObjects(List<JsonSnapshot.Obj> first, List<JsonSnapshot.Obj> second) {
    }

    private record KeyCandidate(String key, int uniqueMatches, boolean identifierLike) {
    }

    private record ScoredPair(int firstIndex, int secondIndex, int score) {
    }
}
