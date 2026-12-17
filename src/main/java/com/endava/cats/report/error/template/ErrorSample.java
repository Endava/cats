package com.endava.cats.report.error.template;

import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.Problem.FieldEvidence;
import com.endava.cats.report.error.mask.QuotedFragments;

import java.util.Objects;

/**
 * One error response to mine a template for. Samples are only compared with samples of the same partition:
 * same scope, status code, error type and stack frame.
 *
 * @param scope      an extra partition dimension chosen by the caller (e.g. the result reason), or empty
 * @param statusCode the HTTP status code
 * @param signature  the masked error signature
 */
public record ErrorSample(String scope, int statusCode, ErrorSignature signature) {

    /** A possible field position is independent of the status and the punctuation enclosing the name. */
    public static FieldEvidence evidence(ErrorSignature signature, boolean comparison) {
        var field = signature.field();
        if (field == null || field.replacement() == null) {
            return null;
        }
        int before = field.index();
        int after = signature.tokens().size() - before - 1;
        ErrorSignature masked = signature.withFieldMasked();
        boolean embedded = before > 1 && after > 0 && masked.tokens().stream().noneMatch(QuotedFragments::isPinned);
        // One word on each side supports a display group, but can also name a distinct rule.
        boolean terse = before == 1 && (after == 0 || (comparison && after == 1));
        return new FieldEvidence(field.name(), ErrorTemplate.textOf(masked), embedded || terse);
    }

    String partitionKey() {
        return String.join("|", Objects.requireNonNullElse(scope, ""), String.valueOf(statusCode),
                signature.errorType(), signature.stackFrame());
    }
}
