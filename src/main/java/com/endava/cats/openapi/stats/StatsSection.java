package com.endava.cats.openapi.stats;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** Counts followed by the declarations that produced them. */
public record StatsSection(Map<String, ?> summary, Map<String, ?> details) {
    public StatsSection {
        summary = Collections.unmodifiableMap(new TreeMap<>(summary));
        details = Collections.unmodifiableMap(new TreeMap<>(details));
    }
}
