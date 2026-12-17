package com.endava.cats.report.error.template;

import com.endava.cats.model.Problem.FieldEvidence;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Run-local evidence for a single changing field slot. Repeated observations of one name add no support. */
public final class FieldSupport<K> {
    private static final int PAIR = 2;
    private static final int CORROBORATED = 3;
    private final Map<K, Set<String>> names = new HashMap<>();
    private final Map<K, K> candidates = new HashMap<>();
    private final Set<K> ambiguous = new HashSet<>();
    private final Set<K> conflicting = new HashSet<>();

    /** Only explicit mutations vote. An identical message without provenance can reuse a unique, confirmed vote. */
    public void observe(K literal, K pattern, FieldEvidence field) {
        K previous = candidates.putIfAbsent(literal, pattern);
        if (previous != null && !previous.equals(pattern)) {
            conflicting.add(literal);
        }
        if (field.ambiguous()) {
            ambiguous.add(pattern);
        }
        Set<String> seen = names.computeIfAbsent(pattern, _ -> new HashSet<>());
        if (seen.size() < CORROBORATED) {
            seen.add(field.name());
        }
    }

    public K resolve(K literal) {
        K pattern = candidates.get(literal);
        return pattern == null || conflicting.contains(literal) || !supports(pattern) ? literal : pattern;
    }

    /** Whether enough distinct names were observed in this slot to treat it as variable. */
    public boolean supports(K pattern) {
        int minimum = ambiguous.contains(pattern) ? CORROBORATED : PAIR;
        return names.getOrDefault(pattern, Set.of()).size() >= minimum;
    }
}
