package com.endava.cats.pool;

/**
 * A vocabulary candidate value paired with the originating source key (such as a response
 * property name like {@code longcode} / {@code iso3} or {@code description} for OpenAPI
 * description literals) so per-operation 2XX/4XX feedback can boost winning representations.
 */
public record VocabularyCandidate(Object value, String sourceKey) {
    public static final String SOURCE_DESCRIPTION = "description";
    public static final String SOURCE_LITERAL = "literal";
}
