package com.endava.cats.io;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.util.JsonGeneratorDelegate;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import com.fasterxml.jackson.dataformat.yaml.util.StringQuotingChecker;

import java.io.IOException;
import java.io.StringWriter;
import java.math.BigDecimal;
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
    private static final YAMLFactory YAML_FACTORY = YAMLFactory.builder()
            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .disable(YAMLGenerator.Feature.SPLIT_LINES)
            .stringQuotingChecker(new NameQuotingChecker())
            .build();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(YAML_FACTORY);

    /** Quotes all the names which are not simple words, such as {@code <<}, which YAML uses for merging. */
    private static final class NameQuotingChecker extends StringQuotingChecker.Default {
        private static final Pattern SIMPLE_NAME = Pattern.compile("[A-Za-z_][\\w.-]*");

        @Override
        public boolean needToQuoteName(String name) {
            return !SIMPLE_NAME.matcher(name).matches() || super.needToQuoteName(name);
        }
    }

    private static final class BoundedBigDecimalGenerator extends JsonGeneratorDelegate {
        private static final int MAX_PLAIN_SCALE = 500;

        private BoundedBigDecimalGenerator(JsonGenerator delegate) {
            super(delegate, false);
        }

        @Override
        public void writeNumber(BigDecimal value) throws IOException {
            if (value == null) {
                delegate.writeNull();
                return;
            }
            delegate.writeNumber(formatBigDecimal(value));
        }

        private static String formatBigDecimal(BigDecimal value) {
            int scale = value.scale();
            if (scale >= -MAX_PLAIN_SCALE && scale <= MAX_PLAIN_SCALE) {
                return value.toPlainString();
            }
            return ensureYamlScientificFloat(value.toString());
        }

        private static String ensureYamlScientificFloat(String text) {
            int expIndex = text.indexOf('E');
            if (expIndex < 0 || text.indexOf('.') >= 0) {
                return text;
            }
            return text.substring(0, expIndex) + ".0" + text.substring(expIndex);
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
            return tree == null ? "" : writeYaml(tree);
        } catch (IOException _) {
            return payload;
        }
    }

    private static String writeYaml(JsonNode tree) throws IOException {
        StringWriter writer = new StringWriter();
        try (JsonGenerator generator = new BoundedBigDecimalGenerator(YAML_FACTORY.createGenerator(writer))) {
            YAML_MAPPER.writeTree(generator, tree);
        }
        return writer.toString().stripTrailing();
    }
}
