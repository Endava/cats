package com.endava.cats.generator.format.impl;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class URIReferenceGeneratorTest {

    @Test
    void shouldGenerate() {
        URIReferenceGenerator uriReferenceGenerator = new URIReferenceGenerator();
        Assertions.assertThat(uriReferenceGenerator.generate(new Schema<>()).toString()).startsWith("/fuzzing");
        Assertions.assertThat(uriReferenceGenerator.generate(null).toString()).startsWith("/fuzzing");
        Assertions.assertThat(uriReferenceGenerator.generate(new Schema<>().pattern("^/fuzzing.*")).toString()).startsWith("/fuzzing");
        Assertions.assertThat(uriReferenceGenerator.generate(new Schema<>().pattern("^urn:.*")).toString()).startsWith("/fuzzing");
        Assertions.assertThat(uriReferenceGenerator.matchingFormats()).containsExactly("uri-reference");
        Assertions.assertThat(uriReferenceGenerator.getAlmostValidValue()).contains(" ");
        Assertions.assertThat(uriReferenceGenerator.getTotallyWrongValue()).contains("[invalid");
    }

    @Test
    void shouldFallBackToAbsoluteHttpUrlWhenPatternRequiresHttpScheme() {
        URIReferenceGenerator uriReferenceGenerator = new URIReferenceGenerator();
        Schema<?> schema = new Schema<>().type("string").format("uri-reference")
                .pattern("https?:\\/\\/(www\\.)?[-a-zA-Z0-9@:%._\\+~#=]{2,256}\\.[a-z]{2,6}\\b([-a-zA-Z0-9@:%_\\+.~#?&//=]*)");

        String generated = uriReferenceGenerator.generate(schema).toString();
        Assertions.assertThat(generated).startsWith("https://").endsWith("/cats");
    }

    @ParameterizedTest
    @CsvSource({"uri-reference,true", "other,false"})
    void shouldApply(String format, boolean expected) {
        URIReferenceGenerator uriReferenceGenerator = new URIReferenceGenerator();
        Assertions.assertThat(uriReferenceGenerator.appliesTo(format, "")).isEqualTo(expected);
    }
}
