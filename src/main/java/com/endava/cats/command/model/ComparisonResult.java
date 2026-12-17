package com.endava.cats.command.model;

import com.endava.cats.report.ComparisonPolicy;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.NotComparableReason;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * The occurrence difference, shared by standalone comparison and the run-time baseline gate. {@code newVariants} are
 * new server messages inside unchanged occurrences; they only gate with {@code --failOnNewVariants}.
 * {@code escalatedOccurrences} are known occurrences that only warned in the baseline and now hold errors; they gate.
 * Each {@code notComparable} occurrence carries the reason why the other run could not confirm it. {@code policy} is what
 * counted as a regression, so readers can tell which new occurrences gated.
 */
public record ComparisonResult(String baseline, String target, int problemKeyVersion, boolean regression,
                               List<OccurrenceDelta> newOccurrences, List<OccurrenceDelta> newVariants,
                               List<OccurrenceDelta> escalatedOccurrences, List<OccurrenceDelta> fixedOccurrences,
                               List<OccurrenceDelta> unchangedOccurrences, List<OccurrenceDelta> notComparable,
                               int matchedByPattern, ComparisonPolicy policy) {
    public ComparisonResult {
        policy = policy == null ? ComparisonPolicy.ERRORS_ONLY : policy;
    }

    /**
     * Tells whether any new occurrence fails the comparison under the policy.
     *
     * @return {@code true} when a new error, or a new warning with {@code failOnNewWarnings}, is present
     */
    public boolean newOccurrencesGate() {
        return newOccurrences.stream().anyMatch(policy::gates);
    }

    /**
     * Tells whether any new variant fails the comparison under the policy.
     *
     * @return {@code true} when {@code failOnNewVariants} is enabled and at least one new variant gates
     */
    public boolean newVariantsGate() {
        return policy.failOnNewVariants() && newVariants.stream().anyMatch(policy::gates);
    }

    /**
     * Tells whether new warnings are present that the policy lets pass.
     *
     * @return {@code true} when at least one new warning does not gate
     */
    public boolean newWarningsPass() {
        if (policy.failOnNewWarnings()) {
            return false;
        }
        return newOccurrences.stream().anyMatch(Predicate.not(OccurrenceDelta::isError))
                || (policy.failOnNewVariants() && newVariants.stream().anyMatch(Predicate.not(OccurrenceDelta::isError)));
    }

    /**
     * Tells whether new variants are present that the policy lets pass.
     *
     * @return {@code true} when new variants are listed without {@code failOnNewVariants}
     */
    public boolean newVariantsPass() {
        return !policy.failOnNewVariants() && !newVariants.isEmpty();
    }

    /**
     * Counts the not comparable occurrences per reason, in reason order.
     *
     * @return the counts of the reasons that occur
     */
    public Map<NotComparableReason, Long> notComparableByReason() {
        return notComparable.stream().map(OccurrenceDelta::reason).filter(Objects::nonNull)
                .collect(Collectors.groupingBy(reason -> reason, () -> new EnumMap<>(NotComparableReason.class), Collectors.counting()));
    }
}
