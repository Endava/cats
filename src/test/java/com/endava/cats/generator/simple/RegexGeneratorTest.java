package com.endava.cats.generator.simple;

import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

@QuarkusTest
class RegexGeneratorTest {

    @Test
    void shouldReturnDefaultWhenMaxLessThanZero() {
        String result = RegexGenerator.generate(Pattern.compile("test"), "test", 10, -10);

        Assertions.assertThat(result).isEqualTo(RegexGenerator.DEFAULT);
    }

    @Test
    void shouldReturnPrefixWhenPrefixMatchesPatternAndMinLessThanZero() {
        String result = RegexGenerator.generate(Pattern.compile("test"), "test", -10, 10);

        Assertions.assertThat(result).isEqualTo("test");
    }

    @Test
    void shouldReturnDefaultWhenPrefixMatchesPatternButNotLength() {
        String result = RegexGenerator.generate(Pattern.compile("test"), "test", 10, 10);

        Assertions.assertThat(result).isEqualTo("DEFAULT_CATS");
    }

    @Test
    void shouldGenerateFromRegexAndSize() {
        String result = RegexGenerator.generate(Pattern.compile("test+"), "test", 10, 10);

        Assertions.assertThat(result).isEqualTo("testtttttttttt");
    }

    @ParameterizedTest
    @ValueSource(strings = {"^[\\s\\S]*$", "^((\\w*)\\s*(\\w*)\\s*\\,\\s*(\\w*)\\s*)*$"})
    void shouldStopSlowPatternsAtTheSamePointForTheSameSeed(String regex) {
        Pattern pattern = Pattern.compile(regex);

        List<Integer> nextRandomValues = IntStream.range(0, 3).mapToObj(_ -> {
            CatsRandom.initRandom(42);
            Assertions.assertThatThrownBy(() -> RegexGenerator.generate(pattern, "", 4000, 4096))
                    .isInstanceOf(IllegalStateException.class);
            return CatsRandom.instance().nextInt();
        }).toList();

        Assertions.assertThat(nextRandomValues).containsOnly(nextRandomValues.getFirst());
    }

    @Test
    void shouldStopPatternsWithExponentialBacktracking() {
        Pattern pattern = Pattern.compile("^(a|aa)+c\\1$");
        String prefix = "a".repeat(60) + "b";

        Assertions.assertThatThrownBy(() -> RegexGenerator.generate(pattern, prefix, 0, 100)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldGenerateTheSameValueForTheSameSeed() {
        Pattern pattern = Pattern.compile("([\\p{L}\\p{Z}\\p{N}_.:/=+\\-@]*)");

        List<String> values = IntStream.range(0, 3).mapToObj(_ -> {
            CatsRandom.initRandom(42);
            return RegexGenerator.generate(pattern, "", 200, 256);
        }).toList();

        Assertions.assertThat(values.getFirst()).hasSizeBetween(200, 256).matches(pattern);
        Assertions.assertThat(values).containsOnly(values.getFirst());
    }
}
