package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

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
}
