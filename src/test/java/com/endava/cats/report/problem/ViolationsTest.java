package com.endava.cats.report.problem;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

@QuarkusTest
class ViolationsTest {
    @Test
    void shouldExtractActualContentTypeWithoutItsParameters() {
        Assertions.assertThat(Violations.of("Expected [application/json], actual [text/html; charset=UTF-8]"))
                .isEqualTo("text/html");
        Assertions.assertThat(Violations.of("Response exceeded 100 bytes")).isEqualTo("Response exceeded NUM bytes");
    }

    @Test
    void shouldSplitValidatorMessagesAndDiscardTheTruncationNotice() {
        String details = "Validation errors: $.items[1]: expected string; $.items[2]: expected string; "
                + "$.name: too short; ... and 25 more";

        Assertions.assertThat(Violations.validatorMessageList(details))
                .containsExactly("$.items[NUM]: expected string", "$.name: too short");
        Assertions.assertThat(Violations.validatorMessageList(" bad type; ; Value has 12 bytes "))
                .containsExactly("bad type", "Value has NUM bytes");
        Assertions.assertThat(Violations.validatorMessageList("Validation errors: ")).isEmpty();
        Assertions.assertThat(Violations.validatorMessages("Response exceeded 100 bytes")).isEqualTo("Response exceeded NUM bytes");
    }
}
