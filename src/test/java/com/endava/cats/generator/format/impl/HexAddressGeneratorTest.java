package com.endava.cats.generator.format.impl;

import com.endava.cats.generator.format.api.ValidDataFormat;
import com.endava.cats.util.AddressDomainClassifier;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class HexAddressGeneratorTest {

    @Inject
    ValidDataFormat validDataFormat;

    @ParameterizedTest
    @CsvSource({"contractAddress", "walletAddress", "evmAddress", "ethAddress", "blockchainAddress",
            "cryptoAddress", "spenderAddress", "tokenAddress", "wallet#to_address", "erc20#owner_address"})
    void shouldGenerateHexAddressForUnambiguousBlockchainProperties(String property) {
        CatsRandom.initRandom(0);
        HexAddressGenerator generator = new HexAddressGenerator();

        Assertions.assertThat(generator.appliesTo("", property)).isTrue();
        Assertions.assertThat(generator.generate(new Schema<>()).toString()).matches("^0x[0-9a-f]{40}$");
    }

    @ParameterizedTest
    @CsvSource({"homeAddress", "ipAddress", "macAddress", "tokenEmailAddress", "''",
            "fromAddress", "toAddress", "ownerAddress", "senderAddress", "recipientAddress", "accountAddress"})
    void shouldNotApplyToOtherAddressesWithoutCryptoSignals(String property) {
        Assertions.assertThat(new HexAddressGenerator().appliesTo("address", property)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"fromAddress", "toAddress", "ownerAddress", "senderAddress", "recipientAddress", "accountAddress"})
    void shouldApplyToContextDependentAddressesWhenSchemaSignalsCrypto(String property) {
        HexAddressGenerator generator = new HexAddressGenerator();

        Schema<String> patternSchema = new Schema<>();
        patternSchema.setType("string");
        patternSchema.setPattern("^0x[0-9a-fA-F]{40}$");
        Assertions.assertThat(generator.appliesTo("", property, patternSchema)).isTrue();

        Schema<String> exactLenSchema = new Schema<>();
        exactLenSchema.setType("string");
        exactLenSchema.setMinLength(42);
        exactLenSchema.setMaxLength(42);
        Assertions.assertThat(generator.appliesTo("", property, exactLenSchema)).isTrue();

        Schema<String> descSchema = new Schema<>();
        descSchema.setType("string");
        descSchema.setDescription("Ethereum wallet address for the transfer.");
        Assertions.assertThat(generator.appliesTo("", property, descSchema)).isTrue();

        Schema<String> domainCtxSchema = new Schema<>();
        domainCtxSchema.setType("string");
        domainCtxSchema.addExtension(CatsModelUtils.X_CATS_DOMAIN_CONTEXT, AddressDomainClassifier.DOMAIN_CRYPTO);
        Assertions.assertThat(generator.appliesTo("", property, domainCtxSchema)).isTrue();
    }

    @Test
    void shouldDisambiguateFromAddressAcrossSchemasInValidDataFormatWithoutCachePoisoning() {
        CatsRandom.initRandom(0);
        Schema<String> postalSchema = new Schema<>();
        postalSchema.setType("string");
        postalSchema.addExtension(CatsModelUtils.X_CATS_DOMAIN_CONTEXT, AddressDomainClassifier.DOMAIN_POSTAL);

        Schema<String> cryptoSchema = new Schema<>();
        cryptoSchema.setType("string");
        cryptoSchema.addExtension(CatsModelUtils.X_CATS_DOMAIN_CONTEXT, AddressDomainClassifier.DOMAIN_CRYPTO);

        Object postalVal = validDataFormat.generate(postalSchema, "fromAddress");
        Object cryptoVal = validDataFormat.generate(cryptoSchema, "fromAddress");

        Assertions.assertThat(String.valueOf(postalVal)).doesNotStartWith("0x");
        Assertions.assertThat(String.valueOf(cryptoVal)).matches("^0x[0-9a-f]{40}$");
    }

    @Test
    void shouldYieldTokenAddressWhenExplicitlyInPostalContext() {
        Schema<String> postalSchema = new Schema<>();
        postalSchema.setType("string");
        postalSchema.addExtension(CatsModelUtils.X_CATS_DOMAIN_CONTEXT, AddressDomainClassifier.DOMAIN_POSTAL);

        Assertions.assertThat(new HexAddressGenerator().appliesTo("", "tokenAddress", postalSchema)).isFalse();
        Assertions.assertThat(new AddressGenerator().appliesTo("", "tokenAddress", postalSchema)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"'^0x[0-9a-f]{40}$',true", "'^[0-9]+$',false"})
    void shouldReturnNullWhenThePatternRejectsTheAddress(String pattern, boolean matches) {
        Schema<String> schema = new Schema<>();
        schema.setPattern(pattern);

        Assertions.assertThat(new HexAddressGenerator().generate(schema) != null).isEqualTo(matches);
    }

    @ParameterizedTest
    @CsvSource({"uuid,false", "email,false", "uri,false", "address,true", "hex-address,true"})
    void shouldRejectIncompatibleExplicitFormatsEvenInCryptoContext(String format, boolean expected) {
        Schema<String> cryptoSchema = new Schema<>();
        cryptoSchema.setType("string");
        cryptoSchema.setFormat(format);
        cryptoSchema.addExtension(CatsModelUtils.X_CATS_DOMAIN_CONTEXT, AddressDomainClassifier.DOMAIN_CRYPTO);

        Assertions.assertThat(new HexAddressGenerator().appliesTo(format, "ownerAddress", cryptoSchema))
                .isEqualTo(expected);
    }
}
