package com.endava.cats.generator.format.impl;

import com.endava.cats.generator.format.api.DataFormat;
import com.endava.cats.generator.format.api.PropertySanitizer;
import com.endava.cats.generator.format.api.ValidDataFormatGenerator;
import com.endava.cats.util.AddressDomainClassifier;
import com.endava.cats.util.CatsRandom;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Generates blockchain-style addresses: {@code 0x} followed by 40 hexadecimal characters, for unambiguous
 * crypto properties ({@code walletAddress}, {@code contractAddress}, {@code evmAddress}) and for
 * context-dependent address properties ({@code fromAddress}, {@code toAddress}, {@code ownerAddress})
 * when schema, ancestor path, sibling, or contract signals indicate a blockchain/hex domain.
 */
@Singleton
public class HexAddressGenerator implements ValidDataFormatGenerator {
    private static final String HEX_CHARS = "0123456789abcdef";
    private static final int HEX_ADDRESS_LENGTH = 40;
    private static final List<String> UNAMBIGUOUS_CRYPTO_PREFIXES = List.of(
            "contract", "wallet", "blockchain", "crypto", "eth", "evm", "spender");
    private static final List<String> CONTEXT_DEPENDENT_PREFIXES = List.of(
            "from", "to", "owner", "sender", "recipient", "account");
    private static final Set<String> CRYPTO_ANCESTOR_SEGMENTS = Set.of(
            "wallet", "contract", "blockchain", "crypto", "eth", "ethereum", "evm", "web3", "erc20", "erc721", "token");
    private static final Set<String> COMPATIBLE_FORMATS = Set.of(
            "address", "hexaddress", "evmaddress", "ethaddress", "ethereumaddress", "walletaddress", "hex");

    @Override
    public boolean appliesTo(String format, String propertyName) {
        return appliesTo(format, propertyName, null);
    }

    @Override
    public boolean appliesTo(String format, String propertyName, Schema<?> schema) {
        if (format != null && !format.isBlank() && !COMPATIBLE_FORMATS.contains(PropertySanitizer.sanitize(format))) {
            return false;
        }
        return isHexAddress(propertyName, schema);
    }

    /**
     * Checks whether a property name unconditionally names a blockchain-style address without schema context.
     *
     * @param propertyName the property name or {@code #}-separated property path
     * @return true if the property unambiguously names a blockchain-style address
     */
    public static boolean isHexAddressName(String propertyName) {
        return isHexAddress(propertyName, null);
    }

    /**
     * Checks whether a property and optional schema should be generated as a {@code 0x...} hex address.
     *
     * @param propertyName the property name or {@code #}-separated property path
     * @param schema       optional schema carrying constraints, description, examples, or domain context
     * @return true if the property resolves to a blockchain-style hex address
     */
    public static boolean isHexAddress(String propertyName, Schema<?> schema) {
        String sanitized = PropertySanitizer.sanitize(propertyName);
        if (sanitized.isEmpty() || sanitized.contains("email") || !sanitized.endsWith("address")) {
            return false;
        }
        if (UNAMBIGUOUS_CRYPTO_PREFIXES.stream().anyMatch(prefix -> sanitized.endsWith(prefix + "address"))) {
            return !AddressDomainClassifier.DOMAIN_POSTAL.equals(AddressDomainClassifier.classifyExplicitSchemaSignals(schema));
        }
        if (sanitized.endsWith("tokenaddress")) {
            return !AddressDomainClassifier.DOMAIN_POSTAL.equals(AddressDomainClassifier.classifySchema(schema));
        }
        if (CONTEXT_DEPENDENT_PREFIXES.stream().anyMatch(prefix -> sanitized.endsWith(prefix + "address"))) {
            return resolvesToCryptoContext(propertyName, schema);
        }
        return "address".equals(sanitized)
                && AddressDomainClassifier.DOMAIN_CRYPTO.equals(AddressDomainClassifier.classifyExplicitSchemaSignals(schema));
    }

    private static boolean resolvesToCryptoContext(String propertyName, Schema<?> schema) {
        String schemaDomain = AddressDomainClassifier.classifySchema(schema);
        if (AddressDomainClassifier.DOMAIN_POSTAL.equals(schemaDomain)) {
            return false;
        }
        if (AddressDomainClassifier.DOMAIN_CRYPTO.equals(schemaDomain)) {
            return true;
        }
        return hasCryptoAncestorSegment(propertyName);
    }

    private static boolean hasCryptoAncestorSegment(String propertyName) {
        if (propertyName == null || (!propertyName.contains("#") && !propertyName.contains("."))) {
            return false;
        }
        String[] segments = propertyName.split("[#.]");
        for (int i = 0; i < segments.length - 1; i++) {
            if (CRYPTO_ANCESTOR_SEGMENTS.contains(PropertySanitizer.sanitize(segments[i]))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Object generate(Schema<?> schema) {
        String hex = IntStream.range(0, HEX_ADDRESS_LENGTH)
                .mapToObj(_ -> String.valueOf(HEX_CHARS.charAt(CatsRandom.instance().nextInt(HEX_CHARS.length()))))
                .collect(Collectors.joining("", "0x", ""));
        return DataFormat.matchesPatternOrNull(schema, hex);
    }
}
