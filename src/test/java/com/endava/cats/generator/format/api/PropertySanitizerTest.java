package com.endava.cats.generator.format.api;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class PropertySanitizerTest {

    @ParameterizedTest
    @CsvSource(value = {
            "first-name_#Value,firstnamevalue",
            "a--b__c##d,abcd",
            "signers#signers.items#EmailAddress,signerssigners.itemsemailaddress",
            "plain,plain",
            "'',''",
            "---,''"
    })
    void shouldRemoveSeparatorsAndLowercase(String input, String expected) {
        Assertions.assertThat(PropertySanitizer.sanitize(input)).isEqualTo(expected);
        Assertions.assertThat(PropertySanitizer.sanitize(input)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"Email,email", "first_Name,firstname", "Email,email"})
    void shouldReturnTheSameResultWhenInputsAlternate(String input, String expected) {
        Assertions.assertThat(PropertySanitizer.sanitize("other-Value")).isEqualTo("othervalue");
        Assertions.assertThat(PropertySanitizer.sanitize(input)).isEqualTo(expected);
    }
}
