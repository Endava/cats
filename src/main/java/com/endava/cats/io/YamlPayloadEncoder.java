package com.endava.cats.io;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamWriteFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import com.fasterxml.jackson.dataformat.yaml.util.StringQuotingChecker;

import java.util.regex.Pattern;

/**
 * Serializes JSON payloads into YAML documents for {@code application/yaml}, {@code text/yaml},
 * and {@code *+yaml} request bodies.
 */
public final class YamlPayloadEncoder {
    /** Keeps numbers exactly as declared: {@code double} loses digits and writes {@code 1.0E7}, which some YAML parsers read as text. */
    private static final ObjectMapper JSON_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(
            YAMLFactory.builder()
                    .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                    .disable(YAMLGenerator.Feature.SPLIT_LINES)
                    .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
                    .stringQuotingChecker(new NameQuotingChecker())
                    .build());

    /** Quotes all the names which are not simple words, such as {@code <<}, which YAML uses for merging. */
    private static final class NameQuotingChecker extends StringQuotingChecker.Default {
        private static final Pattern SIMPLE_NAME = Pattern.compile("[A-Za-z_][\\w.-]*");

        @Override
        public boolean needToQuoteName(String name) {
            return !SIMPLE_NAME.matcher(name).matches() || super.needToQuoteName(name);
        }
    }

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
