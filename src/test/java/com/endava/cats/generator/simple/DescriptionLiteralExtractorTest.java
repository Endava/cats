package com.endava.cats.generator.simple;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

@QuarkusTest
class DescriptionLiteralExtractorTest {

    @Test
    void shouldExtractQuotedAndBacktickedLiteralsAfterCues() {
        Assertions.assertThat(DescriptionLiteralExtractor.extractFromText(
                "Language code, e.g. 'en-US', 'de-DE', 'auto'."))
                .containsExactly("en-US", "de-DE", "auto");

        Assertions.assertThat(DescriptionLiteralExtractor.extractFromText(
                "Order state such as `ACTIVE` or `DRAFT`. Defaults to pending."))
                .containsExactly("ACTIVE", "DRAFT");

        Assertions.assertThat(DescriptionLiteralExtractor.extractFromText(
                "Currency code, for example \"USD\", \"EUR\", \"GBP\"."))
                .containsExactly("USD", "EUR", "GBP");
    }

    @Test
    void shouldExtractBareCodeLikeTokensAfterCuesAndRejectProse() {
        Assertions.assertThat(DescriptionLiteralExtractor.extractFromText(
                "Billing currency, values like USD, EUR, GBP."))
                .containsExactly("USD", "EUR", "GBP");

        Assertions.assertThat(DescriptionLiteralExtractor.extractFromText(
                "Allowed values: ACTIVE, DRAFT, ARCHIVED. Used for filtering."))
                .containsExactly("ACTIVE", "DRAFT", "ARCHIVED");

        Assertions.assertThat(DescriptionLiteralExtractor.extractFromText(
                "Locale tag (e.g. en-US, fr-FR, pt-BR)"))
                .containsExactly("en-US", "fr-FR", "pt-BR");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "User display name.",
            "Description of the shipment, e.g. a short summary of the package contents.",
            "Free text field such as notes or comments about the order."
    })
    void shouldNotExtractProseOrNonCueDescriptions(String description) {
        Assertions.assertThat(DescriptionLiteralExtractor.extractFromText(description)).isEmpty();
    }

    @Test
    void shouldFilterExtractedLiteralsThroughSchemaConstraints() {
        Schema<String> schema = new Schema<>();
        schema.setType("string");
        schema.setMinLength(3);
        schema.setMaxLength(5);
        schema.setPattern("^[a-z]{2}-[A-Z]{2}$");
        schema.setDescription("Language tag, e.g. 'en', 'en-US', 'de-DE', 'auto', 'invalid_long'.");

        Assertions.assertThat(DescriptionLiteralExtractor.extractLiterals(schema))
                .containsExactly("en-US", "de-DE");
    }

    @Test
    void shouldRespectEnumFormatAndMismatchedQuotes() {
        Schema<String> enumSchema = new Schema<>();
        enumSchema.setType("string");
        enumSchema.setEnum(List.of("USD", "EUR"));
        enumSchema.setDescription("Values like USD, EUR, GBP.");
        Assertions.assertThat(DescriptionLiteralExtractor.extractLiterals(enumSchema)).isEmpty();

        Schema<String> uuidSchema = new Schema<>();
        uuidSchema.setType("string");
        uuidSchema.setFormat("uuid");
        uuidSchema.setDescription("Identifier, e.g. 'abc-123'.");
        Assertions.assertThat(DescriptionLiteralExtractor.extractLiterals(uuidSchema)).isEmpty();

        Assertions.assertThat(DescriptionLiteralExtractor.extractFromText("e.g. 'en-US\" or \"de-DE'"))
                .isEmpty();
        Assertions.assertThat(DescriptionLiteralExtractor.extractLiterals(null)).isEmpty();
    }
}
