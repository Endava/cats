package com.endava.cats.pool;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 3-way structural persistence comparison across {@code (before, after, probe)} snapshots pivoted on the shared
 * {@code after} tree so unrelated sibling or read-volatile churn never masks a real persistent change.
 */
final class JsonPersistentDiff {
    private JsonPersistentDiff() {
    }

    static Optional<Set<String>> persistentDiffs(String beforeBody, String afterBody, String probeBody,
                                                 Predicate<String> ignoredPath) {
        Optional<JsonSnapshot.SnapshotNode> before = JsonSnapshot.parse(beforeBody, Integer.MAX_VALUE);
        Optional<JsonSnapshot.SnapshotNode> after = JsonSnapshot.parse(afterBody, Integer.MAX_VALUE);
        Optional<JsonSnapshot.SnapshotNode> probe = JsonSnapshot.parse(probeBody, Integer.MAX_VALUE);
        if (before.isEmpty() || after.isEmpty() || probe.isEmpty()) {
            return Optional.empty();
        }
        Set<String> persistent = new LinkedHashSet<>();
        Predicate<String> effectiveIgnored = ignoredPath == null ? _ -> false : ignoredPath;
        collectPersistentDiffs("$", new SnapshotTriple<>(before.get(), after.get(), probe.get()),
                new PersistentContext(effectiveIgnored, persistent));
        return Optional.of(Set.copyOf(persistent));
    }

    private static void collectPersistentDiffs(String path, SnapshotTriple<JsonSnapshot.SnapshotNode> triple,
                                               PersistentContext ctx) {
        if (triple.before().canonicalKey().equals(triple.after().canonicalKey())) {
            return;
        }
        if (triple.before() instanceof JsonSnapshot.Obj bObj && triple.after() instanceof JsonSnapshot.Obj aObj
                && triple.probe() instanceof JsonSnapshot.Obj pObj) {
            collectPersistentObjectDiffs(path, new SnapshotTriple<>(bObj, aObj, pObj), ctx);
        } else if (triple.before() instanceof JsonSnapshot.Arr bArr && triple.after() instanceof JsonSnapshot.Arr aArr
                && triple.probe() instanceof JsonSnapshot.Arr pArr) {
            collectPersistentArrayDiffs(path, new SnapshotTriple<>(bArr, aArr, pArr), ctx);
        } else {
            collectPersistentLeafOrKindChange(path, triple.after(), triple.probe(), ctx);
        }
    }

    private static void collectPersistentLeafOrKindChange(String path, JsonSnapshot.SnapshotNode after,
                                                          JsonSnapshot.SnapshotNode probe, PersistentContext ctx) {
        if (after instanceof JsonSnapshot.Arr && probe instanceof JsonSnapshot.Arr) {
            ctx.add(path + "#length");
        } else if (after instanceof JsonSnapshot.Obj && probe instanceof JsonSnapshot.Obj) {
            ctx.add(path);
        } else if (after instanceof JsonSnapshot.Primitive && probe instanceof JsonSnapshot.Primitive
                && !ctx.isIgnored(path) && after.canonicalKey().equals(probe.canonicalKey())) {
            ctx.add(path);
        }
    }

    private static void collectPersistentObjectDiffs(String path, SnapshotTriple<JsonSnapshot.Obj> triple,
                                                     PersistentContext ctx) {
        Set<String> allKeys = new LinkedHashSet<>(triple.before().fields().keySet());
        allKeys.addAll(triple.after().fields().keySet());
        for (String key : allKeys) {
            String childPath = JsonVolatilityDiff.appendObjectKey(path, key);
            JsonSnapshot.SnapshotNode bVal = triple.before().fields().get(key);
            JsonSnapshot.SnapshotNode aVal = triple.after().fields().get(key);
            JsonSnapshot.SnapshotNode pVal = triple.probe().fields().get(key);
            if (bVal == null) {
                recordPersistentAddedKey(childPath, aVal, pVal, ctx);
            } else if (aVal == null) {
                recordPersistentRemovedKey(childPath, bVal, pVal, ctx);
            } else if (pVal != null) {
                collectPersistentDiffs(childPath, new SnapshotTriple<>(bVal, aVal, pVal), ctx);
            }
        }
    }

    private static void recordPersistentAddedKey(String childPath, JsonSnapshot.SnapshotNode afterVal,
                                                 JsonSnapshot.SnapshotNode probeVal, PersistentContext ctx) {
        if (probeVal != null) {
            collectPersistentLeafOrKindChange(childPath, afterVal, probeVal, ctx);
        }
    }

    private static void recordPersistentRemovedKey(String childPath, JsonSnapshot.SnapshotNode beforeVal,
                                                   JsonSnapshot.SnapshotNode probeVal, PersistentContext ctx) {
        if (probeVal != null) {
            return;
        }
        if (beforeVal instanceof JsonSnapshot.Arr) {
            ctx.add(childPath + "#length");
        } else if (beforeVal instanceof JsonSnapshot.Obj || !ctx.isIgnored(childPath)) {
            ctx.add(childPath);
        }
    }

    private static void collectPersistentArrayDiffs(String path, SnapshotTriple<JsonSnapshot.Arr> triple,
                                                    PersistentContext ctx) {
        if (triple.before().elements().size() != triple.after().elements().size()
                && triple.after().elements().size() == triple.probe().elements().size()) {
            ctx.add(path + "#length");
        }
        String itemPath = path + "[]";
        collectPersistentPrimitiveArrayDiffs(itemPath, triple, ctx);
        collectPersistentObjectArrayDiffs(itemPath, triple, ctx);
        collectPersistentNestedArrayDiffs(itemPath, triple, ctx);
    }

    private static void collectPersistentPrimitiveArrayDiffs(String itemPath, SnapshotTriple<JsonSnapshot.Arr> triple,
                                                             PersistentContext ctx) {
        if (ctx.isIgnored(itemPath)) {
            return;
        }
        Map<String, Integer> mB = primitiveMultiset(triple.before().elements());
        Map<String, Integer> mA = primitiveMultiset(triple.after().elements());
        if (!mB.equals(mA) && hasPersistentPrimitiveDelta(mB, mA, primitiveMultiset(triple.probe().elements()))) {
            ctx.add(itemPath);
        }
    }

    private static boolean hasPersistentPrimitiveDelta(Map<String, Integer> mB, Map<String, Integer> mA,
                                                       Map<String, Integer> mP) {
        if (isMonotonicCardinalityDrift(mB, mA, mP)) {
            return false;
        }
        boolean addedPersisted = mA.entrySet().stream()
                .anyMatch(e -> e.getValue() > mB.getOrDefault(e.getKey(), 0)
                        && mP.getOrDefault(e.getKey(), 0) >= e.getValue());
        if (addedPersisted) {
            return true;
        }
        boolean removedPersisted = mB.entrySet().stream()
                .anyMatch(e -> mA.getOrDefault(e.getKey(), 0) < e.getValue()
                        && mP.getOrDefault(e.getKey(), 0) <= mA.getOrDefault(e.getKey(), 0));
        return removedPersisted && isSubMultiset(mA, mP);
    }

    private static boolean isMonotonicCardinalityDrift(Map<String, Integer> mB, Map<String, Integer> mA,
                                                       Map<String, Integer> mP) {
        return (isStrictSubMultiset(mB, mA) && isStrictSubMultiset(mA, mP))
                || (isStrictSubMultiset(mA, mB) && isStrictSubMultiset(mP, mA));
    }

    private static Map<String, Integer> primitiveMultiset(List<JsonSnapshot.SnapshotNode> elements) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (JsonSnapshot.SnapshotNode node : elements) {
            if (node instanceof JsonSnapshot.Primitive(String token)) {
                counts.merge(token, 1, Integer::sum);
            }
        }
        return counts;
    }

    private static boolean isSubMultiset(Map<String, Integer> sub, Map<String, Integer> sup) {
        return sub.entrySet().stream().allMatch(e -> sup.getOrDefault(e.getKey(), 0) >= e.getValue());
    }

    private static boolean isStrictSubMultiset(Map<String, Integer> sub, Map<String, Integer> sup) {
        return isSubMultiset(sub, sup) && !sub.equals(sup);
    }

    private static void collectPersistentObjectArrayDiffs(String itemPath, SnapshotTriple<JsonSnapshot.Arr> triple,
                                                          PersistentContext ctx) {
        List<JsonSnapshot.Obj> beforeObjs = filterObjects(triple.before());
        List<JsonSnapshot.Obj> afterObjs = filterObjects(triple.after());
        List<JsonSnapshot.Obj> probeObjs = filterObjects(triple.probe());
        if (beforeObjs.isEmpty() && afterObjs.isEmpty()) {
            return;
        }
        JsonSnapshotMatcher.ObjectMatchResult ba = JsonSnapshotMatcher.matchAllObjects(beforeObjs, afterObjs);
        JsonSnapshotMatcher.ObjectMatchResult ap = JsonSnapshotMatcher.matchAllObjects(afterObjs, probeObjs);
        IdentityHashMap<JsonSnapshot.Obj, JsonSnapshot.Obj> afterToProbe = indexObjectPairs(ap.pairs());
        collectMatchedObjectDiffs(itemPath, ba.pairs(), afterToProbe, ctx);
        collectPersistedAddedObjects(itemPath, ba.unmatchedSecond(), afterToProbe, ctx);
        collectPersistedRemovedObjects(itemPath, ba.unmatchedFirst(), ap.unmatchedSecond(), ctx);
    }

    private static void collectMatchedObjectDiffs(String itemPath, List<JsonSnapshotMatcher.ObjectPair> baPairs,
                                                  IdentityHashMap<JsonSnapshot.Obj, JsonSnapshot.Obj> afterToProbe,
                                                  PersistentContext ctx) {
        for (JsonSnapshotMatcher.ObjectPair pair : baPairs) {
            JsonSnapshot.Obj probePartner = afterToProbe.get(pair.second());
            if (probePartner != null) {
                collectPersistentDiffs(itemPath, new SnapshotTriple<>(pair.first(), pair.second(), probePartner), ctx);
            }
        }
    }

    private static void collectPersistedAddedObjects(String itemPath, List<JsonSnapshot.Obj> addedInAfter,
                                                     IdentityHashMap<JsonSnapshot.Obj, JsonSnapshot.Obj> afterToProbe,
                                                     PersistentContext ctx) {
        for (JsonSnapshot.Obj added : addedInAfter) {
            JsonSnapshot.Obj probePartner = afterToProbe.get(added);
            if (probePartner != null) {
                collectPersistedNodeValues(itemPath, added, probePartner, ctx);
            }
        }
    }

    private static void collectPersistedNodeValues(String path, JsonSnapshot.SnapshotNode after,
                                                   JsonSnapshot.SnapshotNode probe, PersistentContext ctx) {
        if (after instanceof JsonSnapshot.Primitive && probe instanceof JsonSnapshot.Primitive) {
            if (!ctx.isIgnored(path) && after.canonicalKey().equals(probe.canonicalKey())) {
                ctx.add(path);
            }
        } else if (after instanceof JsonSnapshot.Obj aObj && probe instanceof JsonSnapshot.Obj pObj) {
            collectPersistedObjValues(path, aObj, pObj, ctx);
        } else if (after instanceof JsonSnapshot.Arr aArr && probe instanceof JsonSnapshot.Arr pArr
                && aArr.elements().size() == pArr.elements().size() && !aArr.elements().isEmpty()) {
            ctx.add(path + "#length");
        }
    }

    private static void collectPersistedObjValues(String path, JsonSnapshot.Obj after, JsonSnapshot.Obj probe,
                                                  PersistentContext ctx) {
        if (after.fields().isEmpty() && probe.fields().isEmpty()) {
            ctx.add(path);
            return;
        }
        after.fields().forEach((key, afterVal) -> {
            JsonSnapshot.SnapshotNode probeVal = probe.fields().get(key);
            if (probeVal != null) {
                collectPersistedNodeValues(JsonVolatilityDiff.appendObjectKey(path, key), afterVal, probeVal, ctx);
            }
        });
    }

    private static void collectPersistedRemovedObjects(String itemPath, List<JsonSnapshot.Obj> removedInAfter,
                                                       List<JsonSnapshot.Obj> addedInProbe, PersistentContext ctx) {
        if (removedInAfter.isEmpty()) {
            return;
        }
        JsonSnapshotMatcher.ObjectMatchResult reappeared = JsonSnapshotMatcher.matchAllObjects(
                removedInAfter, addedInProbe);
        IdentityHashMap<JsonSnapshot.Obj, JsonSnapshot.Obj> byRemoved = indexObjectPairs(reappeared.pairs());
        for (JsonSnapshot.Obj removed : removedInAfter) {
            JsonSnapshot.Obj candidate = byRemoved.get(removed);
            if (candidate == null || !reappearedAsSameEntity(itemPath, removed, candidate, ctx)) {
                collectNonIgnoredLeaves(itemPath, removed, ctx);
            }
        }
    }

    private static boolean reappearedAsSameEntity(String path, JsonSnapshot.Obj removed,
                                                  JsonSnapshot.Obj candidate, PersistentContext ctx) {
        if (JsonSnapshotMatcher.hasMatchingEntityId(removed, candidate)) {
            return true;
        }
        return sameNonIgnoredObject(path, removed, candidate, ctx);
    }

    private static boolean sameNonIgnoredObject(String path, JsonSnapshot.Obj first, JsonSnapshot.Obj second,
                                                PersistentContext ctx) {
        if (JsonSnapshotMatcher.hasConflictingEntityId(first, second)) {
            return false;
        }
        Set<String> allKeys = new LinkedHashSet<>(first.fields().keySet());
        allKeys.addAll(second.fields().keySet());
        JsonSnapshotMatcher.ObjectPair pair = new JsonSnapshotMatcher.ObjectPair(first, second);
        return allKeys.stream().allMatch(key -> sameNonIgnoredField(path, key, pair, ctx));
    }

    private static boolean sameNonIgnoredField(String path, String key, JsonSnapshotMatcher.ObjectPair pair,
                                               PersistentContext ctx) {
        String childPath = JsonVolatilityDiff.appendObjectKey(path, key);
        if (ctx.isIgnored(childPath)) {
            return true;
        }
        JsonSnapshot.SnapshotNode firstVal = pair.first().fields().get(key);
        JsonSnapshot.SnapshotNode secondVal = pair.second().fields().get(key);
        if (firstVal == null || secondVal == null) {
            return false;
        }
        if (firstVal instanceof JsonSnapshot.Obj fObj && secondVal instanceof JsonSnapshot.Obj sObj) {
            return sameNonIgnoredObject(childPath, fObj, sObj, ctx);
        }
        return firstVal.canonicalKey().equals(secondVal.canonicalKey());
    }

    private static void collectNonIgnoredLeaves(String path, JsonSnapshot.SnapshotNode node, PersistentContext ctx) {
        switch (node) {
            case JsonSnapshot.Primitive _ when !ctx.isIgnored(path) -> ctx.add(path);
            case JsonSnapshot.Primitive _ -> {
                // Ignored leaf.
            }
            case JsonSnapshot.Obj obj -> obj.fields().forEach((key, value) ->
                    collectNonIgnoredLeaves(JsonVolatilityDiff.appendObjectKey(path, key), value, ctx));
            case JsonSnapshot.Arr arr -> {
                String nestedItemPath = path + "[]";
                arr.elements().forEach(item -> collectNonIgnoredLeaves(nestedItemPath, item, ctx));
            }
        }
    }

    private static List<JsonSnapshot.Obj> filterObjects(JsonSnapshot.Arr arr) {
        return JsonSnapshot.filterNodes(arr.elements(), JsonSnapshot.Obj.class);
    }

    private static IdentityHashMap<JsonSnapshot.Obj, JsonSnapshot.Obj> indexObjectPairs(
            List<JsonSnapshotMatcher.ObjectPair> pairs) {
        IdentityHashMap<JsonSnapshot.Obj, JsonSnapshot.Obj> map = new IdentityHashMap<>();
        pairs.forEach(pair -> map.put(pair.first(), pair.second()));
        return map;
    }

    private static List<JsonSnapshot.Arr> filterArrays(JsonSnapshot.Arr arr) {
        return JsonSnapshot.filterNodes(arr.elements(), JsonSnapshot.Arr.class);
    }

    private static void collectPersistentNestedArrayDiffs(String itemPath, SnapshotTriple<JsonSnapshot.Arr> triple,
                                                          PersistentContext ctx) {
        List<JsonSnapshot.Arr> beforeArrs = filterArrays(triple.before());
        List<JsonSnapshot.Arr> afterArrs = filterArrays(triple.after());
        List<JsonSnapshot.Arr> probeArrs = filterArrays(triple.probe());
        if (beforeArrs.isEmpty() || afterArrs.isEmpty() || probeArrs.isEmpty()) {
            return;
        }
        IdentityHashMap<JsonSnapshot.Arr, JsonSnapshot.Arr> afterToProbe = mapAfterToProbeArrays(afterArrs, probeArrs);
        for (JsonSnapshotMatcher.ArrPair pair : JsonSnapshotMatcher.matchAllArrays(beforeArrs, afterArrs)) {
            JsonSnapshot.Arr probePartner = afterToProbe.get(pair.second());
            if (probePartner != null) {
                collectPersistentDiffs(itemPath, new SnapshotTriple<>(pair.first(), pair.second(), probePartner), ctx);
            }
        }
    }

    private static IdentityHashMap<JsonSnapshot.Arr, JsonSnapshot.Arr> mapAfterToProbeArrays(
            List<JsonSnapshot.Arr> afterArrs, List<JsonSnapshot.Arr> probeArrs) {
        IdentityHashMap<JsonSnapshot.Arr, JsonSnapshot.Arr> afterToProbe = new IdentityHashMap<>();
        JsonSnapshotMatcher.matchAllArrays(afterArrs, probeArrs)
                .forEach(pair -> afterToProbe.put(pair.first(), pair.second()));
        return afterToProbe;
    }

    private record SnapshotTriple<T extends JsonSnapshot.SnapshotNode>(T before, T after, T probe) {
    }

    private record PersistentContext(Predicate<String> ignoredPath, Set<String> persistent) {
        private boolean isIgnored(String path) {
            return ignoredPath.test(path);
        }

        private void add(String path) {
            persistent.add(path);
        }
    }
}
