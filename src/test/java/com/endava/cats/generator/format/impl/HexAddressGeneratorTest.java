package com.endava.cats.generator.format.impl;

import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class HexAddressGeneratorTest {

    @ParameterizedTest
    @CsvSource({"contractAddress", "owner_address", "walletAddress", "wallet#to_address"})
    void shouldGenerateHexAddressForBlockchainProperties(String property) {
        CatsRandom.initRandom(0);
        HexAddressGenerator generator = new HexAddressGenerator();

        Assertions.assertThat(generator.appliesTo("", property)).isTrue();
        Assertions.assertThat(generator.generate(new Schema<>()).toString()).matches("^0x[0-9a-f]{40}$");
    }

    @ParameterizedTest
    @CsvSource({"homeAddress", "ipAddress", "macAddress", "tokenEmailAddress", "''"})
    void shouldNotApplyToOtherAddresses(String property) {
        Assertions.assertThat(new HexAddressGenerator().appliesTo("address", property)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"'^0x[0-9a-f]{40}$',true", "'^[0-9]+$',false"})
    void shouldReturnNullWhenThePatternRejectsTheAddress(String pattern, boolean matches) {
        Schema<String> schema = new Schema<>();
        schema.setPattern(pattern);

        Assertions.assertThat(new HexAddressGenerator().generate(schema) != null).isEqualTo(matches);
    }
}
