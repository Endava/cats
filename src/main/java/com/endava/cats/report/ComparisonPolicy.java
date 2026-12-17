package com.endava.cats.report;

import com.endava.cats.report.problem.OccurrenceDelta;

/**
 * What a baseline comparison treats as a regression.
 *
 * @param failOnNewWarnings   new warning occurrences also fail
 * @param failOnNewVariants   new message variants inside unchanged occurrences also fail
 * @param failOnNotComparable target occurrences that could not be assessed against the baseline also fail
 */
public record ComparisonPolicy(boolean failOnNewWarnings, boolean failOnNewVariants, boolean failOnNotComparable) {
    public static final ComparisonPolicy ERRORS_ONLY = new ComparisonPolicy(false, false, false);

    public ComparisonPolicy(boolean failOnNewWarnings, boolean failOnNewVariants) {
        this(failOnNewWarnings, failOnNewVariants, false);
    }

    /**
     * Tells whether a new occurrence or variant fails the comparison under this policy, before the variant switch.
     *
     * @param delta the new occurrence or variant
     * @return {@code true} for errors, and for warnings with {@code failOnNewWarnings}
     */
    public boolean gates(OccurrenceDelta delta) {
        return delta.isError() || failOnNewWarnings;
    }

    /**
     * Tells whether a {@code NOT_COMPARABLE} occurrence fails the comparison under this policy. Only target-side
     * occurrences can gate; baseline-only occurrences absent from the target are unconfirmed fixes, never regressions.
     *
     * @param delta the not-comparable occurrence
     * @return {@code true} when {@code failOnNotComparable} is enabled, the target observed the occurrence, and its level gates
     */
    public boolean gatesNotComparable(OccurrenceDelta delta) {
        return failOnNotComparable && delta.targetTests() > 0 && gates(delta);
    }
}
