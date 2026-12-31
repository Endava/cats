package com.endava.cats.generator.format.impl;

import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class AddressGeneratorTest {

    @Test
    void shouldGenerate() {
        CatsRandom.initRandom(0);
        AddressGenerator addressGenerator = new AddressGenerator();
        Assertions.assertThat(addressGenerator.generate(new Schema<>()).toString()).hasSizeGreaterThan(5);
    }

    @ParameterizedTest
    @CsvSource({"'',contractAddress", "'',ipAddress", "'',private_ip_address", "'',macAddress", "'',hardwareAddress",
            "address,walletAddress", "'',billingEmailAddress"})
    void shouldLeaveSpecializedAddressNamesToTheirGenerators(String format, String property) {
        Assertions.assertThat(new AddressGenerator().appliesTo(format, property)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"'',homeAddress", "'',sip_address", "'',DigestTipAddress", "address,ipAddress", "address,macAddress",
            "'',fromAddress", "'',toAddress", "'',ownerAddress", "'',senderAddress", "'',recipientAddress"})
    void shouldApplyToPostalAddressNamesAndExplicitAddressFormat(String format, String property) {
        Assertions.assertThat(new AddressGenerator().appliesTo(format, property)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"address,true", "other,false", "emailAddress,false"})
    void shouldApplyToFormat(String format, boolean expected) {
        AddressGenerator addressGenerator = new AddressGenerator();
        Assertions.assertThat(addressGenerator.appliesTo(format, "")).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"address,true", "ADDRESS,true", "other,false"})
    void shouldApplyToPropertyName(String property, boolean expected) {
        AddressGenerator addressGenerator = new AddressGenerator();
        Assertions.assertThat(addressGenerator.appliesTo("", property)).isEqualTo(expected);
    }
}
