package com.endava.cats.report;

import com.endava.cats.model.Problem;
import com.endava.cats.report.problem.OccurrenceKey;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What a comparison treats as one regression. Its key gates; the variants inside it, each with its own key, only
 * inform: a new message at a known application crash site or under a known non-5xx business code.
 *
 * @param key      the gating key
 * @param variants the observations behind it, in report order
 */
record ComparisonUnit(OccurrenceKey key, List<Variant> variants) {

    /**
     * One message variant, accepted field or whole occurrence.
     *
     * @param key        the variant key
     * @param problem    the display problem of this observation
     * @param occurrence the occurrence scoped to this observation
     * @param tests      the number of tests
     */
    record Variant(OccurrenceKey key, Problem problem, Problem.Occurrence occurrence, int tests) {
    }

    ComparisonUnit {
        variants = List.copyOf(variants);
    }

    /** The error variant with the most tests represents the unit. */
    Variant representative() {
        return variants.stream().max(Comparator.comparing((Variant variant) -> variant.problem().isError())
                .thenComparingInt(Variant::tests)).orElseThrow();
    }

    String level() {
        return isError() ? "error" : "warn";
    }

    boolean isError() {
        return variants.stream().anyMatch(variant -> variant.problem().isError());
    }

    // A test that changed several accepted fields belongs to each of their variants but counts once.
    int tests() {
        return testIds().size();
    }

    List<String> testIds() {
        return distinct(variant -> variant.occurrence().testIds());
    }

    List<String> fuzzers() {
        return distinct(variant -> variant.occurrence().fuzzers());
    }

    Set<OccurrenceKey> variantKeys() {
        return variants.stream().map(Variant::key).collect(Collectors.toUnmodifiableSet());
    }

    private List<String> distinct(Function<Variant, List<String>> values) {
        return variants.stream().map(values).filter(Objects::nonNull).flatMap(List::stream).distinct().toList();
    }
}
