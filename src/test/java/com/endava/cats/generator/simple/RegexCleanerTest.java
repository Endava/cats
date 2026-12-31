package com.endava.cats.generator.simple;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class RegexCleanerTest {

    @ParameterizedTest
    @CsvSource(delimiter = ';', nullValues = "NULL", value = {
            "NULL ; [a-zA-Z0-9]+",
            "'' ; [a-zA-Z0-9]+",
            "'   ' ; [a-zA-Z0-9]+",
            ".^ ; [a-zA-Z0-9]+",
            "/abc/i ; abc",
            "^abc$ ; abc",
            "abc$/ ; abc",
            "/^abc ; ^abc",
            "(?i)abc ; abc",
            "(^$)|abc ; abc",
            "|abc ; abc",
            "a$b ; ab",
            "a\\$b ; a\\$b",
            "a[$]b ; a[$]b",
            "(a$)b ; (a$)b",
            "a)b$c ; a)bc",
            "a\\b$ ; a\\b"
    })
    void shouldCleanRegexPatterns(String input, String expected) {
        Assertions.assertThat(RegexCleaner.cleanPattern(input)).isEqualTo(expected);
    }

    @Test
    void shouldStripTrailingDollarBeforeRemovingMisplacedDollars() {
        Assertions.assertThat(RegexCleaner.cleanPattern("a$b\\$")).isEqualTo("ab\\");
        Assertions.assertThat(RegexCleaner.cleanPattern("a$b\\$c")).isEqualTo("ab\\$c");
    }
}
