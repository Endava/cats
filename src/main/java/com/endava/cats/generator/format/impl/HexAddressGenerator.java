package com.endava.cats.generator.format.impl;

import com.endava.cats.generator.format.api.DataFormat;
import com.endava.cats.generator.format.api.PropertySanitizer;
import com.endava.cats.generator.format.api.ValidDataFormatGenerator;
import com.endava.cats.util.CatsRandom;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Generates blockchain-style addresses: {@code 0x} followed by 40 hexadecimal characters, for properties such as
 * {@code walletAddress}, {@code contractAddress} or {@code ownerAddress}.
 */
@Singleton
public class HexAddressGenerator implements ValidDataFormatGenerator {
    private static final String HEX_CHARS = "0123456789abcdef";
    private static final int HEX_ADDRESS_LENGTH = 40;
    private static final List<String> HEX_ADDRESS_PREFIXES = List.of(
            "contract", "wallet", "token", "blockchain", "crypto", "eth", "owner", "spender", "from", "to");

    @Override
    public boolean appliesTo(String format, String propertyName) {
        return isHexAddressName(propertyName);
    }

    /**
     * Checks whether a property name names a blockchain-style address, such as {@code walletAddress} or {@code to_address}.
     *
     * @param propertyName the property name or {@code #}-separated property path
     * @return true if the property names a blockchain-style address
     */
    public static boolean isHexAddressName(String propertyName) {
        String sanitized = PropertySanitizer.sanitize(propertyName);
        return !sanitized.contains("email") && HEX_ADDRESS_PREFIXES.stream().anyMatch(prefix -> sanitized.endsWith(prefix + "address"));
    }

    @Override
    public Object generate(Schema<?> schema) {
        String hex = IntStream.range(0, HEX_ADDRESS_LENGTH)
                .mapToObj(_ -> String.valueOf(HEX_CHARS.charAt(CatsRandom.instance().nextInt(HEX_CHARS.length()))))
                .collect(Collectors.joining("", "0x", ""));
        return DataFormat.matchesPatternOrNull(schema, hex);
    }
}
