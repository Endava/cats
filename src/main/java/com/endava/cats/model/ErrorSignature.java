package com.endava.cats.model;

import java.util.List;
import java.util.Set;

/**
 * The masked, tokenized form of an error response that error template mining works on.
 *
 * @param errorType         the masked error type or title extracted from the response, or empty
 * @param tokens            the masked detail tokens
 * @param stackFrame        the first application stack frame, kept verbatim, or empty
 * @param unpinnedPositions token indices holding quoted mutated request field names that Drain may generalize across
 *                          messages when they vary
 */
public record ErrorSignature(String errorType, List<String> tokens, String stackFrame, Set<Integer> unpinnedPositions) {

    public ErrorSignature {
        tokens = List.copyOf(tokens);
        unpinnedPositions = unpinnedPositions == null ? Set.of() : Set.copyOf(unpinnedPositions);
    }

    public ErrorSignature(String errorType, List<String> tokens, String stackFrame) {
        this(errorType, tokens, stackFrame, Set.of());
    }
}
