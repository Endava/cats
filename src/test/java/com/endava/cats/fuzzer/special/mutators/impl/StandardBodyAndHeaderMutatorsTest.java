package com.endava.cats.fuzzer.special.mutators.impl;

import com.endava.cats.fuzzer.special.mutators.api.BodyMutator;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.HttpHeaders;
import com.endava.cats.util.JsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.apache.commons.lang3.StringUtils;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

@QuarkusTest
class StandardBodyAndHeaderMutatorsTest {

    private static final String SAMPLE_JSON = "{\"name\":\"alice\",\"count\":42}";

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(7L);
    }

    static Stream<BodyMutator> standardBodyMutators() {
        return Stream.of(
                new RandomSingleCodepointEmojisMutator(),
                new RandomMultiCodepointEmojisMutator(),
                new RandomStringMutator(),
                new RandomControlCharsInFieldKeysMutator(),
                new RandomLargeDecimalsMutator(),
                new RandomLargeIntegersMutator(),
                new LowercaseExpandingBytesMutator(),
                new LowercaseExpandingLengthMutator(),
                new UppercaseExpandingBytesMutator(),
                new UppercaseExpandingLengthMutator(),
                new RandomPayloadSizeMutator(),
                new RandomAlphanumericStringMutator(),
                new RandomNumberMutator(),
                new RandomControlCharsMutator(),
                new RandomWhitespaceCharsMutator(),
                new RandomJsonMutator(),
                new RandomWhitespacesInFieldKeysMutator(),
                new NullStringMutator(),
                new RemoveFieldMutator(),
                new BigListOfNaughtyStringsMutator(),
                new RandomMaxValuesMutator(),
                new RandomZalgoTextMutator(),
                new RandomAbugidasMutator()
        );
    }

    @ParameterizedTest
    @MethodSource("standardBodyMutators")
    void shouldMutatePayloadAndExposeDescription(BodyMutator mutator) {
        String mutated = mutator.mutate(SAMPLE_JSON, "name");

        Assertions.assertThat(mutated).isNotNull().isNotEqualTo(SAMPLE_JSON);
        Assertions.assertThat(mutator.description()).isNotBlank();
    }

    @Test
    void shouldExerciseBothBranchesOfBigListOfNaughtyStringsMutator() {
        BigListOfNaughtyStringsMutator mutator = new BigListOfNaughtyStringsMutator();
        boolean sawAppendedOriginal = false;
        boolean sawReplacedOnly = false;
        for (int i = 0; i < 30; i++) {
            String mutated = mutator.mutate("{\"name\":\"SENTINEL_VALUE\"}", "name");
            String value = String.valueOf(JsonUtils.getVariableFromJson(mutated, "name"));
            if (value.endsWith("SENTINEL_VALUE")) {
                sawAppendedOriginal = true;
            } else {
                sawReplacedOnly = true;
            }
        }
        Assertions.assertThat(sawAppendedOriginal).isTrue();
        Assertions.assertThat(sawReplacedOnly).isTrue();
    }

    @Test
    void shouldRemoveFieldAndNullFieldAccurately() {
        String removed = new RemoveFieldMutator().mutate(SAMPLE_JSON, "name");
        Assertions.assertThat(removed).doesNotContain("\"name\"").contains("\"count\"");

        String nulled = new NullStringMutator().mutate(SAMPLE_JSON, "name");
        Assertions.assertThat(JsonUtils.getVariableFromJson(nulled, "name")).isNull();
    }

    @Test
    void shouldMutateSpecificPayloadClassesWithExpectedMutations() {
        String largeInt = new RandomLargeIntegersMutator().mutate(SAMPLE_JSON, "count");
        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(largeInt, "count")))
                .matches("-?\\d{10,}");

        String largeDec = new RandomLargeDecimalsMutator().mutate(SAMPLE_JSON, "count");
        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(largeDec, "count")))
                .contains(".");

        String alnum = new RandomAlphanumericStringMutator().mutate(SAMPLE_JSON, "name");
        Assertions.assertThat(String.valueOf(JsonUtils.getVariableFromJson(alnum, "name")))
                .matches("[A-Za-z0-9]+");

        String singleEmoji = new RandomSingleCodepointEmojisMutator().mutate(SAMPLE_JSON, "name");
        String multiEmoji = new RandomMultiCodepointEmojisMutator().mutate(SAMPLE_JSON, "name");
        Assertions.assertThat(List.of(singleEmoji, multiEmoji))
                .hasSize(2)
                .allSatisfy(json -> Assertions.assertThat(
                        String.valueOf(JsonUtils.getVariableFromJson(json, "name"))
                                .chars().anyMatch(ch -> ch > 127)).isTrue());

        String controlKey = new RandomControlCharsInFieldKeysMutator().mutate(SAMPLE_JSON, "name");
        String whitespaceKey = new RandomWhitespacesInFieldKeysMutator().mutate(SAMPLE_JSON, "name");
        Assertions.assertThat(List.of(controlKey, whitespaceKey))
                .hasSize(2)
                .allSatisfy(json -> Assertions.assertThat(json)
                        .contains("\"count\":42")
                        .doesNotContain("\"name\":\"alice\""));

        List<String> caseExpanded = List.of(
                new LowercaseExpandingBytesMutator().mutate(SAMPLE_JSON, "name"),
                new LowercaseExpandingLengthMutator().mutate(SAMPLE_JSON, "name"),
                new UppercaseExpandingBytesMutator().mutate(SAMPLE_JSON, "name"),
                new UppercaseExpandingLengthMutator().mutate(SAMPLE_JSON, "name"));
        Assertions.assertThat(caseExpanded)
                .hasSize(4)
                .allSatisfy(json -> Assertions.assertThat(
                        String.valueOf(JsonUtils.getVariableFromJson(json, "name"))
                                .chars().anyMatch(ch -> ch > 127)).isTrue());
    }

    @Test
    void shouldMutateTransferEncodingContentTypeAndAcceptHeaders() {
        RandomTransferEncodingHeaderMutator transferMutator = new RandomTransferEncodingHeaderMutator();
        RandomContentTypeHeaderMutator contentTypeMutator = new RandomContentTypeHeaderMutator();
        RandomAcceptHeaderMutator acceptMutator = new RandomAcceptHeaderMutator();
        Collection<CatsHeader> initial = Set.of(CatsHeader.from("X-Test", "1", false, null));

        Collection<CatsHeader> transferMutated = transferMutator.mutate(initial);
        Collection<CatsHeader> contentTypeMutated = contentTypeMutator.mutate(initial);
        Collection<CatsHeader> acceptMutated = acceptMutator.mutate(initial);

        Assertions.assertThat(transferMutator.description()).isNotBlank();
        Assertions.assertThat(transferMutated)
                .anySatisfy(h -> Assertions.assertThat(h.getName()).isEqualTo(HttpHeaders.TRANSFER_ENCODING))
                .filteredOn(h -> HttpHeaders.TRANSFER_ENCODING.equals(h.getName()))
                .allSatisfy(h -> Assertions.assertThat(h.getValue()).isNotBlank());
        Assertions.assertThat(contentTypeMutator.description()).isNotBlank();
        Assertions.assertThat(contentTypeMutated)
                .filteredOn(h -> HttpHeaders.CONTENT_TYPE.equals(h.getName()))
                .isNotEmpty()
                .allSatisfy(h -> Assertions.assertThat(h.getValue()).isNotBlank());
        Assertions.assertThat(acceptMutator.description()).isNotBlank();
        Assertions.assertThat(acceptMutated)
                .filteredOn(h -> HttpHeaders.ACCEPT.equals(h.getName()))
                .isNotEmpty()
                .allSatisfy(h -> Assertions.assertThat(h.getValue()).isNotBlank());
        Assertions.assertThat(initial).hasSize(1);
    }

    @Test
    void shouldGenerateZalgoAndAbugidasCharacters() {
        Assertions.assertThat(RandomZalgoTextMutator.generateZalgoText("hi")).hasSizeGreaterThan(6);
        Assertions.assertThat(RandomAbugidasMutator.generateRandomTeluguCharacter()).contains("\u200C");
        Assertions.assertThat(RandomAbugidasMutator.generateRandomBengaliCharacter()).contains("\u200C");
    }

    @Test
    void shouldGenerateFourSpaceSeparatedKeywordsAcrossAllLanguageSets() {
        RandomLanguageIdentifiersMutator mutator = new RandomLanguageIdentifiersMutator();
        Assertions.assertThat(mutator.description()).contains("programming languages");

        List<String> generated = Stream.generate(() -> String.valueOf(
                        JsonUtils.getVariableFromJson(mutator.mutate(SAMPLE_JSON, "name"), "name")))
                .limit(120)
                .toList();
        Assertions.assertThat(generated)
                .hasSize(120)
                .allSatisfy(value -> Assertions.assertThat(StringUtils.split(value, ' ')).hasSize(4));
        Assertions.assertThat(generated.stream().distinct().count()).isGreaterThan(30);
    }
}
