package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

@QuarkusTest
class AddressDomainClassifierTest {

    @Test
    void shouldClassifySiblingPropertiesAsPostalOrCrypto() {
        Map<String, Schema> shippingProps = Map.of(
                "fromAddress", new Schema<>(),
                "toAddress", new Schema<>(),
                "city", new Schema<>(),
                "postalCode", new Schema<>(),
                "country", new Schema<>());
        Assertions.assertThat(AddressDomainClassifier.classifySiblings(shippingProps))
                .isEqualTo(AddressDomainClassifier.DOMAIN_POSTAL);

        Map<String, Schema> erc20Props = Map.of(
                "fromAddress", new Schema<>(),
                "toAddress", new Schema<>(),
                "allowance", new Schema<>(),
                "chainId", new Schema<>(),
                "gasLimit", new Schema<>());
        Assertions.assertThat(AddressDomainClassifier.classifySiblings(erc20Props))
                .isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);
    }

    @Test
    void shouldClassifyOpenApiSpecDomainOnceFromInfoAndSchemas() {
        OpenAPI cryptoApi = new OpenAPI().info(new Info().title("ERC-20 Token Gateway"));
        Schema<Object> transfer = new Schema<>();
        transfer.setProperties(Map.of("txHash", new Schema<>(), "wei", new Schema<>()));
        Assertions.assertThat(AddressDomainClassifier.classifyOpenApi(cryptoApi, Map.of("Transfer", transfer)))
                .isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);

        OpenAPI shippingApi = new OpenAPI().info(new Info().title("Parcel Delivery & Shipping API"));
        Schema<Object> shipment = new Schema<>();
        shipment.setProperties(Map.of("street", new Schema<>(), "zipCode", new Schema<>()));
        Assertions.assertThat(AddressDomainClassifier.classifyOpenApi(shippingApi, Map.of("Shipment", shipment)))
                .isEqualTo(AddressDomainClassifier.DOMAIN_POSTAL);
    }

    @Test
    void shouldRejectHexDomainWhenMaxLengthCannotFit42Chars() {
        Schema<String> shortAddr = new Schema<>();
        shortAddr.setType("string");
        shortAddr.setMaxLength(30);
        shortAddr.setDescription("Ethereum wallet 0x address");

        Assertions.assertThat(AddressDomainClassifier.classifySchema(shortAddr))
                .isEqualTo(AddressDomainClassifier.DOMAIN_POSTAL);
    }

    @Test
    void shouldClassifySchemaExplicitSignalsDescriptionsExtensionsAndEdgeCases() {
        Assertions.assertThat(AddressDomainClassifier.classifySchema(null)).isEmpty();
        Assertions.assertThat(AddressDomainClassifier.classifyExplicitSchemaSignals(null)).isEmpty();
        Assertions.assertThat(AddressDomainClassifier.readDomainExtension(null)).isEmpty();

        Schema<String> tooLong = new Schema<>();
        tooLong.setMinLength(50);
        Assertions.assertThat(AddressDomainClassifier.classifySchema(tooLong)).isEqualTo(AddressDomainClassifier.DOMAIN_POSTAL);

        Schema<String> regexHex = new Schema<>();
        regexHex.setPattern("^0x[0-9a-fA-F]{40}$");
        Assertions.assertThat(AddressDomainClassifier.classifySchema(regexHex)).isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);

        Schema<String> exact42 = new Schema<>();
        exact42.setMinLength(42);
        exact42.setMaxLength(42);
        Assertions.assertThat(AddressDomainClassifier.classifySchema(exact42)).isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);

        Schema<String> withExample = new Schema<>();
        withExample.setExample("0x0123456789abcdef0123456789abcdef01234567");
        Assertions.assertThat(AddressDomainClassifier.classifySchema(withExample)).isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);

        Schema<String> withDefault = new Schema<>();
        withDefault.setDefault("0xABCDEF0123456789abcdef0123456789abcdef01");
        Assertions.assertThat(AddressDomainClassifier.classifySchema(withDefault)).isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);

        Schema<String> cryptoDesc = new Schema<>();
        cryptoDesc.setDescription("Ethereum smart contract wallet");
        Assertions.assertThat(AddressDomainClassifier.classifySchema(cryptoDesc)).isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);

        Schema<String> postalDesc = new Schema<>();
        postalDesc.setDescription("Customer shipping street and zip code");
        Assertions.assertThat(AddressDomainClassifier.classifySchema(postalDesc)).isEqualTo(AddressDomainClassifier.DOMAIN_POSTAL);

        Schema<String> mixedDesc = new Schema<>();
        mixedDesc.setDescription("Ethereum wallet or physical street address");
        Assertions.assertThat(AddressDomainClassifier.classifySchema(mixedDesc)).isEmpty();

        Schema<String> withExt = new Schema<>();
        withExt.addExtension(CatsModelUtils.X_CATS_DOMAIN_CONTEXT, AddressDomainClassifier.DOMAIN_CRYPTO);
        Assertions.assertThat(AddressDomainClassifier.classifySchema(withExt)).isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);

        Schema<String> nullExt = new Schema<>();
        nullExt.setExtensions(Map.of("other", "x"));
        Assertions.assertThat(AddressDomainClassifier.classifySchema(nullExt)).isEmpty();
    }

    @Test
    void shouldHandleTiedNullAndSparseInputsInSiblingAndOpenApiClassification() {
        Assertions.assertThat(AddressDomainClassifier.classifySiblings(null)).isEmpty();
        Assertions.assertThat(AddressDomainClassifier.classifySiblings(Map.of())).isEmpty();
        Assertions.assertThat(AddressDomainClassifier.classifySiblings(Map.of("wallet", new Schema<>(), "city", new Schema<>())))
                .isEmpty();

        Assertions.assertThat(AddressDomainClassifier.classifyOpenApi(null, null)).isEmpty();
        Assertions.assertThat(AddressDomainClassifier.classifyOpenApi(new OpenAPI(), Map.of("Wallet", new Schema<>()))).isEmpty();

        Schema<Object> emptyProps = new Schema<>();
        Map<String, Schema> mixedSchemas = new HashMap<>();
        mixedSchemas.put("wallet", emptyProps);
        mixedSchemas.put("token", null);
        Assertions.assertThat(AddressDomainClassifier.classifyOpenApi(new OpenAPI().info(new Info()), mixedSchemas))
                .isEqualTo(AddressDomainClassifier.DOMAIN_CRYPTO);

        Map<String, Schema> postalSchemas = Map.of("street", emptyProps, "city", emptyProps);
        Assertions.assertThat(AddressDomainClassifier.classifyOpenApi(new OpenAPI().info(new Info()), postalSchemas))
                .isEqualTo(AddressDomainClassifier.DOMAIN_POSTAL);
    }
}
