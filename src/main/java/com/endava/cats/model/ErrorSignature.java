package com.endava.cats.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The masked, tokenized form of an error response that error template mining works on.
 *
 * @param errorType  the masked error type or title extracted from the response, or empty
 * @param tokens     the masked detail tokens
 * @param stackFrame the first application stack frame, kept verbatim, or empty
 * @param code       the typed identity of the error (an exception class, an application error code or a specific
 *                   problem type), or empty when the response only has free text; generic codes that restate an HTTP
 *                   status are never used
 * @param field      possible variable field slot of a test that changed one target, or null
 * @param mentions   possible variable field slots, at most one per message, of a test that changed several targets
 */
public record ErrorSignature(String errorType, List<String> tokens, String stackFrame, String code, Field field, List<Field> mentions) {

    public ErrorSignature(String errorType, List<String> tokens, String stackFrame) {
        this(errorType, tokens, stackFrame, "");
    }

    public ErrorSignature(String errorType, List<String> tokens, String stackFrame, String code) {
        this(errorType, tokens, stackFrame, code, null, List.of());
    }

    /** One position and its replacement. A null replacement protects a name with no independent context. */
    public record Field(String name, int index, String replacement) {
    }

    public ErrorSignature withFieldMasked() {
        if (field == null || field.replacement() == null) {
            return this;
        }
        var masked = new ArrayList<>(tokens);
        masked.set(field.index(), field.replacement());
        return withTokens(masked);
    }

    /**
     * Returns the signature without provenance, as an identical response of a test without mutations would read.
     *
     * @return the signature with its tokens only
     */
    public ErrorSignature literal() {
        return field == null && mentions.isEmpty() ? this : withTokens(tokens);
    }

    /**
     * Returns the same error with other detail tokens and no field provenance.
     *
     * @param detail the new detail tokens
     * @return the signature
     */
    public ErrorSignature withTokens(List<String> detail) {
        return new ErrorSignature(errorType, detail, stackFrame, code);
    }

    public ErrorSignature {
        tokens = List.copyOf(tokens);
        code = code == null ? "" : code;
        mentions = mentions == null ? List.of() : List.copyOf(mentions);
    }
}
