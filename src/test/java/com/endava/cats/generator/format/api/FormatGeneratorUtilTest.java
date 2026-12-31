package com.endava.cats.generator.format.api;

import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

@QuarkusTest
class FormatGeneratorUtilTest {

    @Test
    void shouldGenerateFormattedPatternsAndRandomPrimitives() {
        CatsRandom.initRandom(12345L);
        String generated = FormatGeneratorUtil.generateFromPattern("##-AA-XXXXXXXX-:");
        Assertions.assertThat(generated).matches("^[0-9]{2}-[A-Z]{2}-[0-9A-Z]+-:$");
        Assertions.assertThat(FormatGeneratorUtil.randomLetters(5)).matches("^[A-Z]{5}$");
        Assertions.assertThat(FormatGeneratorUtil.randomDigits(5)).matches("^[0-9]{5}$");
        Assertions.assertThat(FormatGeneratorUtil.randomAlphanumeric(12)).matches("^[A-Z0-9]{12}$");
        Assertions.assertThat(FormatGeneratorUtil.randomNumber(4)).isBetween(1000, 9999);
    }
}
