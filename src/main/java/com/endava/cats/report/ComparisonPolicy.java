package com.endava.cats.report;

import com.endava.cats.report.problem.OccurrenceDelta;

/**
 * What a baseline comparison treats as a regression.
 *
 * @param failOnNewWarnings new warning occurrences also fail
 * @param failOnNewVariants new message variants inside unchanged occurrences also fail
 */
public record ComparisonPolicy(boolean failOnNewWarnings, boolean failOnNewVariants) {
    public static final ComparisonPolicy ERRORS_ONLY = new ComparisonPolicy(false, false);

    /**
     * Tells whether a new occurrence or variant fails the comparison under this policy, before the variant switch.
     *
     * @param delta the new occurrence or variant
     * @return {@code true} for errors, and for warnings with {@code failOnNewWarnings}
     */
    public boolean gates(OccurrenceDelta delta) {
        return delta.isError() || failOnNewWarnings;
    }
}
