package com.endava.cats.io;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;

/**
 * Serializes JSON payloads into YAML documents for {@code application/yaml}, {@code text/yaml},
 * and {@code *+yaml} request bodies.
 */
public final class YamlPayloadEncoder {
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(
            new YAMLFactory()
                    .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                    .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES));

    private YamlPayloadEncoder() {
    }

    public static String encode(String payload, boolean validJson) {
        if (payload == null || payload.isBlank()) {
            return "";
        }
        if (!validJson) {
            return payload;
        }
        try {
            JsonNode tree = JSON_MAPPER.readTree(payload);
            return tree == null ? "" : YAML_MAPPER.writeValueAsString(tree).stripTrailing();
        } catch (JsonProcessingException _) {
            return payload;
        }
    }
}
