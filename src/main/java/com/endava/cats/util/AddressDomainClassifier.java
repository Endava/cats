package com.endava.cats.util;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Classifies whether ambiguous address fields (such as {@code fromAddress}, {@code toAddress},
 * {@code ownerAddress}) belong to a blockchain/hex-address domain or a postal/physical-address
 * domain using schema constraints, sibling properties, and OpenAPI contract vocabulary.
 */
public final class AddressDomainClassifier {
    public static final String DOMAIN_CRYPTO = "CRYPTO";
    public static final String DOMAIN_POSTAL = "POSTAL";
    private static final int HEX_ADDRESS_TOTAL_LENGTH = 42;

    private static final Pattern HEX_VALUE_PATTERN = Pattern.compile("^0x[0-9a-fA-F]{40}$");
    private static final Pattern HEX_REGEX_CUE = Pattern.compile("(?i)(?:0x|\\[0-9a-f(?:A-F)?]\\{40}|\\[a-f(?:A-F)?0-9]\\{40})");
    private static final Pattern CRYPTO_TEXT_CUE = Pattern.compile(
            "(?i)(?:\\b0x[0-9a-f]*\\b|\\bethereum\\b|\\bevm\\b|\\berc[- ]?20\\b|\\berc[- ]?721\\b|\\bblockchain\\b"
                    + "|\\bwallet\\b|\\bhex(?:adecimal)?\\s+address\\b|\\bweb3\\b|\\bsmart\\s+contract\\b|\\bsolidity\\b)");
    private static final Pattern POSTAL_TEXT_CUE = Pattern.compile(
            "(?i)(?:\\bstreet\\b|\\bpostal\\b|\\bmailing\\b|\\bshipping\\b|\\bbilling\\b|\\bdelivery\\b"
                    + "|\\bzip\\s*code\\b|\\bpostcode\\b|\\bhome\\s+address\\b|\\bphysical\\s+address\\b|\\bresidential\\b)");

    private static final Set<String> CRYPTO_PROPERTY_TOKENS = Set.of(
            "allowance", "wei", "gwei", "gas", "gasprice", "gaslimit", "txhash", "transactionhash",
            "chainid", "spender", "erc20", "erc721", "token", "tokenaddress", "wallet", "walletaddress",
            "contractaddress", "blockchain", "ethereum", "evm", "smartcontract", "blocknumber", "nonce", "web3");
    private static final Set<String> POSTAL_PROPERTY_TOKENS = Set.of(
            "street", "street1", "street2", "streetaddress", "addressline", "addressline1", "addressline2",
            "city", "zip", "zipcode", "postal", "postalcode", "postcode", "country", "countrycode",
            "state", "province", "shipment", "shipping", "delivery", "parcel", "apartment", "suite", "carrier", "trackingnumber");

    private AddressDomainClassifier() {
    }

    public static String classifySchema(Schema<?> schema) {
        if (schema == null) {
            return "";
        }
        String explicitSignal = classifyExplicitSchemaSignals(schema);
        if (!explicitSignal.isEmpty()) {
            return explicitSignal;
        }
        return readDomainExtension(schema);
    }

    public static String classifyExplicitSchemaSignals(Schema<?> schema) {
        if (schema == null) {
            return "";
        }
        if (hasHexLengthImpossibility(schema)) {
            return DOMAIN_POSTAL;
        }
        if (hasExplicitHexSchemaCue(schema)) {
            return DOMAIN_CRYPTO;
        }
        String description = schema.getDescription();
        if (StringUtils.isNotBlank(description)) {
            boolean crypto = CRYPTO_TEXT_CUE.matcher(description).find();
            boolean postal = POSTAL_TEXT_CUE.matcher(description).find();
            if (crypto && !postal) {
                return DOMAIN_CRYPTO;
            }
            if (postal && !crypto) {
                return DOMAIN_POSTAL;
            }
        }
        return "";
    }

    public static String classifySiblings(Map<String, Schema> properties) {
        if (properties == null || properties.isEmpty()) {
            return "";
        }
        int crypto = 0;
        int postal = 0;
        for (String name : properties.keySet()) {
            String normalized = normalizeToken(name);
            if (CRYPTO_PROPERTY_TOKENS.contains(normalized)) {
                crypto++;
            } else if (POSTAL_PROPERTY_TOKENS.contains(normalized)) {
                postal++;
            }
        }
        if (postal > crypto) {
            return DOMAIN_POSTAL;
        }
        if (crypto > postal) {
            return DOMAIN_CRYPTO;
        }
        return "";
    }

    public static String classifyOpenApi(OpenAPI openAPI, Map<String, Schema> allSchemas) {
        int crypto = 0;
        int postal = 0;
        if (openAPI != null && openAPI.getInfo() != null) {
            Info info = openAPI.getInfo();
            String metadata = StringUtils.defaultString(info.getTitle()) + " " + StringUtils.defaultString(info.getDescription());
            if (CRYPTO_TEXT_CUE.matcher(metadata).find()) {
                crypto += 2;
            }
            if (POSTAL_TEXT_CUE.matcher(metadata).find()) {
                postal += 2;
            }
        }
        if (allSchemas != null) {
            for (Map.Entry<String, Schema> entry : allSchemas.entrySet()) {
                String schemaToken = normalizeToken(entry.getKey());
                if (CRYPTO_PROPERTY_TOKENS.contains(schemaToken)) {
                    crypto++;
                } else if (POSTAL_PROPERTY_TOKENS.contains(schemaToken)) {
                    postal++;
                }
                Schema<?> schema = entry.getValue();
                if (schema != null && schema.getProperties() != null) {
                    for (Object propKey : schema.getProperties().keySet()) {
                        String propToken = normalizeToken(String.valueOf(propKey));
                        if (CRYPTO_PROPERTY_TOKENS.contains(propToken)) {
                            crypto++;
                        } else if (POSTAL_PROPERTY_TOKENS.contains(propToken)) {
                            postal++;
                        }
                    }
                }
            }
        }
        if (crypto >= 2 && crypto > postal) {
            return DOMAIN_CRYPTO;
        }
        if (postal >= 2 && postal > crypto) {
            return DOMAIN_POSTAL;
        }
        return "";
    }

    public static String readDomainExtension(Schema<?> schema) {
        if (schema == null || schema.getExtensions() == null) {
            return "";
        }
        Object value = schema.getExtensions().get(CatsModelUtils.X_CATS_DOMAIN_CONTEXT);
        return value == null ? "" : value.toString();
    }

    private static boolean hasHexLengthImpossibility(Schema<?> schema) {
        Integer maxLength = schema.getMaxLength();
        Integer minLength = schema.getMinLength();
        return (maxLength != null && maxLength < HEX_ADDRESS_TOTAL_LENGTH)
                || (minLength != null && minLength > HEX_ADDRESS_TOTAL_LENGTH);
    }

    private static boolean hasExplicitHexSchemaCue(Schema<?> schema) {
        if (StringUtils.isNotBlank(schema.getPattern()) && HEX_REGEX_CUE.matcher(schema.getPattern()).find()) {
            return true;
        }
        if (Integer.valueOf(HEX_ADDRESS_TOTAL_LENGTH).equals(schema.getMinLength())
                && Integer.valueOf(HEX_ADDRESS_TOTAL_LENGTH).equals(schema.getMaxLength())) {
            return true;
        }
        return isHexAddressLiteral(schema.getExample()) || isHexAddressLiteral(schema.getDefault());
    }

    private static boolean isHexAddressLiteral(Object candidate) {
        return candidate instanceof String text && HEX_VALUE_PATTERN.matcher(text.trim()).matches();
    }

    private static String normalizeToken(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                sb.append(Character.toLowerCase(ch));
            }
        }
        return sb.toString();
    }
}
