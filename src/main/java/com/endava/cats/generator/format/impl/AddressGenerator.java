package com.endava.cats.generator.format.impl;

import com.endava.cats.generator.format.api.DataFormat;
import com.endava.cats.generator.format.api.OpenAPIFormat;
import com.endava.cats.generator.format.api.PropertySanitizer;
import com.endava.cats.generator.format.api.ValidDataFormatGenerator;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.util.List;

/**
 * Generates real addresses. Names of IP, MAC and blockchain addresses are left to their dedicated generators.
 */
@Singleton
public class AddressGenerator implements ValidDataFormatGenerator, OpenAPIFormat {

    @Override
    public boolean appliesTo(String format, String propertyName) {
        return appliesTo(format, propertyName, null);
    }

    @Override
    public boolean appliesTo(String format, String propertyName, Schema<?> schema) {
        String sanitizedProperty = PropertySanitizer.sanitize(propertyName);
        if (sanitizedProperty.contains("email") || HexAddressGenerator.isHexAddress(propertyName, schema)) {
            return false;
        }
        return "address".equalsIgnoreCase(PropertySanitizer.sanitize(format)) || isPostalAddressName(propertyName, sanitizedProperty);
    }

    private static boolean isPostalAddressName(String propertyName, String sanitizedProperty) {
        return sanitizedProperty.endsWith("address")
                && !IPV4Generator.isIpAddressName(propertyName)
                && !MACAddressGenerator.isMacAddressName(propertyName);
    }

    @Override
    public List<String> matchingFormats() {
        return List.of("address");
    }

    @Override
    public Object generate(Schema<?> schema) {
        String generated = CatsUtil.catsFaker().address().fullAddress();

        return DataFormat.matchesPatternOrNull(schema, generated);
    }
}
