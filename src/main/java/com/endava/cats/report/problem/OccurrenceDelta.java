package com.endava.cats.report.problem;

import com.endava.cats.model.ProblemKind;

import java.util.List;
import java.util.Locale;

/**
 * One occurrence in the baseline difference. Counts are information, never identity. {@code fuzzers} are the fuzzers
 * that produced the shown side of this occurrence, so coverage hints never borrow fuzzers of other message variants.
 * {@code reason} says why a {@link State#NOT_COMPARABLE} occurrence could not be assessed and is {@code null} otherwise.
 * {@code key} is the comparison identity ({@link OccurrenceKey#problemId()}), which tells apart occurrences that share a
 * display problem and operation.
 */
public record OccurrenceDelta(State state, String problemId, ProblemKind kind, String level, String title,
                              String operation, String field, List<Integer> statuses,
                              int baselineTests, int targetTests, MatchedBy matchedBy, List<String> fuzzers,
                              NotComparableReason reason, String key, String reasonDetail) {
    public OccurrenceDelta {
        fuzzers = fuzzers == null ? List.of() : List.copyOf(fuzzers);
        key = key == null ? "" : key;
        reasonDetail = reasonDetail != null && reasonDetail.isBlank() ? null : reasonDetail;
    }

    public OccurrenceDelta(State state, String problemId, ProblemKind kind, String level, String title, String operation,
                           String field, List<Integer> statuses, int baselineTests, int targetTests, MatchedBy matchedBy, List<String> fuzzers,
                           NotComparableReason reason, String key) {
        this(state, problemId, kind, level, title, operation, field, statuses, baselineTests, targetTests, matchedBy, fuzzers, reason, key, null);
    }

    public OccurrenceDelta(State state, String problemId, ProblemKind kind, String level, String title, String operation,
                           String field, List<Integer> statuses, int baselineTests, int targetTests, MatchedBy matchedBy, List<String> fuzzers,
                           NotComparableReason reason) {
        this(state, problemId, kind, level, title, operation, field, statuses, baselineTests, targetTests, matchedBy, fuzzers, reason, "", null);
    }

    public OccurrenceDelta(State state, String problemId, ProblemKind kind, String level, String title, String operation,
                           String field, List<Integer> statuses, int baselineTests, int targetTests, MatchedBy matchedBy, List<String> fuzzers) {
        this(state, problemId, kind, level, title, operation, field, statuses, baselineTests, targetTests, matchedBy, fuzzers, null);
    }

    public OccurrenceDelta(State state, String problemId, ProblemKind kind, String level, String title, String operation,
                           String field, List<Integer> statuses, int baselineTests, int targetTests, MatchedBy matchedBy) {
        this(state, problemId, kind, level, title, operation, field, statuses, baselineTests, targetTests, matchedBy, List.of());
    }

    /**
     * {@code NEW_VARIANT} is a new server message inside a known, unchanged occurrence. {@code ESCALATED} is a known
     * occurrence that only warned in the baseline and now holds errors.
     */
    public enum State { NEW, NEW_VARIANT, ESCALATED, FIXED, UNCHANGED, NOT_COMPARABLE }

    /** {@code ID}: same display problem; {@code SIGNATURE}: same key under another display problem; {@code PATTERN}: crash site moved. */
    public enum MatchedBy { ID, PATTERN, SIGNATURE }

    /**
     * Why the other run cannot confirm a difference, from the least to the most progress towards an equivalent test.
     */
    public enum NotComparableReason {
        /** The other run did not test the operation. */
        OPERATION_NOT_RUN("the %s did not test this operation"),
        /** The other run tested the operation, but not with the fuzzers behind this occurrence. */
        FUZZER_NOT_RUN("the %s did not run %s on this operation"),
        /** The other run ran the fuzzers on the operation, but not the same scenario. */
        SCENARIO_NOT_RUN("the %s ran %s on this operation, but not the same scenario"),
        /** The evidence run got different statuses for the same scenario, so only the same request could confirm it. */
        UNSTABLE_SCENARIO("the %1$s got different statuses for the same scenario of %2$s, so only the same request in the %1$s can confirm it"),
        /** The other run ran the same scenario with another request, which cannot confirm a fix or a transport failure. */
        DIFFERENT_REQUEST("the %s ran the same scenario of %s with a different request; confirming this difference needs the same request"),
        /** The other run's equivalent test was blocked before reaching the endpoint logic (404 on a resource path, 401/403, 429, 503, or 9xx). */
        PRECONDITION_NOT_MET("the %s ran the same scenario of %s, but it was blocked before reaching the endpoint logic (404/401/403/429/503/9xx)");

        private final String explanation;

        NotComparableReason(String explanation) {
            this.explanation = explanation;
        }

        /**
         * Explains the reason for display.
         *
         * @param side    the run that lacks the evidence, {@code baseline} or {@code target}
         * @param fuzzers the fuzzers behind the occurrence, for display
         * @return the explanation
         */
        public String explain(String side, String fuzzers) {
            return explanation.formatted(side, fuzzers);
        }

        /**
         * Returns a short label for counts, e.g. {@code scenario not run}.
         *
         * @return the label
         */
        public String label() {
            return name().toLowerCase(Locale.ROOT).replace('_', ' ');
        }
    }

    public boolean isError() {
        return "error".equals(level);
    }
}
