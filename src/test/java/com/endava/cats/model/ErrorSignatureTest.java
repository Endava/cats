package com.endava.cats.model;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

@QuarkusTest
class ErrorSignatureTest {
    @Test
    void shouldDefaultAbsentProvenanceAndPreserveUnchangedSignatures() {
        ErrorSignature signature = new ErrorSignature("Validation", List.of("required"), "", null, null, null);

        Assertions.assertThat(signature.code()).isEmpty();
        Assertions.assertThat(signature.mentions()).isEmpty();
        Assertions.assertThat(signature.literal()).isSameAs(signature);
        Assertions.assertThat(signature.withFieldMasked()).isSameAs(signature);
    }

    @Test
    void shouldPreserveProtectedFieldsAndStripProvenanceFromLiteralSignatures() {
        var field = new ErrorSignature.Field("email", 0, null);
        ErrorSignature signature = new ErrorSignature("Validation", List.of("email", "required"), "", "E1", field, List.of(field));

        Assertions.assertThat(signature.withFieldMasked()).isSameAs(signature);
        Assertions.assertThat(signature.literal()).isEqualTo(new ErrorSignature("Validation", signature.tokens(), "", "E1"));
    }
}
