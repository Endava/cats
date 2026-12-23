package com.endava.cats.pool;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.util.WordUtils;

import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

record ResourceInstance(long sequence, String sourcePath, HttpMethod sourceMethod,
                        Map<String, StoredValue> values, boolean fuzzed, boolean active,
                        List<String> pathSegments, String resourceName, Set<String> resourceNameForms,
                        boolean collectionPath, Set<String> allAliases, Set<String> requestBodyAliases,
                        List<StoredValue> orderedValues, Map<String, BitSet> positionsByAlias) {

    ResourceInstance(long sequence, String sourcePath, HttpMethod sourceMethod,
                     Map<String, StoredValue> values, boolean fuzzed, boolean active) {
        this(sequence, sourcePath, sourceMethod, values, fuzzed, active,
                ResourceSemanticNaming.pathSegments(sourcePath),
                ResourceSemanticNaming.resourceName(sourcePath),
                WordUtils.nounForms(ResourceSemanticNaming.resourceName(sourcePath)),
                ResourceSemanticNaming.isCollectionPath(sourcePath),
                collectAliases(values, false),
                collectAliases(values, true),
                values == null ? List.of() : List.copyOf(values.values()),
                collectPositionsByAlias(values));
    }

    private static Set<String> collectAliases(Map<String, StoredValue> values, boolean requestBodyOnly) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (StoredValue value : values.values()) {
            if (!requestBodyOnly || value.sourceLocation().startsWith("request.body.")) {
                result.addAll(value.aliases());
            }
        }
        return Set.copyOf(result);
    }

    private static Map<String, BitSet> collectPositionsByAlias(Map<String, StoredValue> values) {
        if (values == null) {
            return Map.of();
        }
        Map<String, BitSet> positions = new HashMap<>();
        int position = 0;
        for (StoredValue value : values.values()) {
            for (String alias : value.aliases()) {
                positions.computeIfAbsent(alias, _ -> new BitSet()).set(position);
            }
            position++;
        }
        return positions;
    }

    /**
     * Returns the values having at least one of the given aliases, in the order in which they are stored.
     */
    List<StoredValue> valuesWithAnyAlias(Set<String> candidates) {
        Set<String> aliases = positionsByAlias.keySet();
        boolean fewerCandidates = candidates.size() <= aliases.size();
        Set<String> smaller = fewerCandidates ? candidates : aliases;
        Set<String> larger = fewerCandidates ? aliases : candidates;
        BitSet matching = new BitSet();
        for (String alias : smaller) {
            if (larger.contains(alias)) {
                matching.or(positionsByAlias.get(alias));
            }
        }
        return matching.isEmpty() ? List.of() : matching.stream().mapToObj(orderedValues::get).toList();
    }

    boolean hasAnyAlias(Set<String> candidates) {
        for (String candidate : candidates) {
            if (allAliases.contains(candidate)) {
                return true;
            }
        }
        return false;
    }

    ResourceInstance deleted() {
        return new ResourceInstance(sequence, sourcePath, sourceMethod, values, fuzzed, false,
                pathSegments, resourceName, resourceNameForms, collectionPath, allAliases, requestBodyAliases,
                orderedValues, positionsByAlias);
    }
}
