package com.endava.cats.model;

import com.endava.cats.generator.simple.StringGenerator;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import org.apache.commons.lang3.ObjectUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * This class represents the HTTP headers from the OpenAPI contract and use them as the data model across all layers.
 */
@Builder
@AllArgsConstructor
@Getter
@EqualsAndHashCode(of = "name")
public class CatsHeader {

    private final boolean required;
    private final String name;
    private String value;
    private String format;

    private CatsHeader(Parameter param, Schema<?> resolvedSchema) {
        Schema<?> effectiveSchema = resolvedSchema != null ? resolvedSchema : param.getSchema();
        this.name = param.getName();
        this.required = param.getRequired() != null && param.getRequired();
        this.value = this.generateValue(effectiveSchema);
        this.format = effectiveSchema != null ? effectiveSchema.getFormat() : null;
    }

    private CatsHeader(String name, String value, Boolean required, String format) {
        this.name = name;
        this.required = required != null && required;
        this.value = value;
        this.format = format;
    }

    /**
     * Creates a new CatsHeader from a OpenAPI Parameter object.
     *
     * @param param the OpenAPI Parameter object
     * @return a CatsHeader object created based on the supplied Parameter
     */
    public static CatsHeader fromHeaderParameter(Parameter param) {
        return new CatsHeader(param, param.getSchema());
    }

    public static CatsHeader fromHeaderParameter(Parameter param, Schema<?> resolvedSchema) {
        return new CatsHeader(param, resolvedSchema);
    }

    /**
     * Creates a new CatsHeader object.
     *
     * @param name     the name of the header
     * @param value    the value of the header
     * @param required whether the header is required or not
     * @return a new CatsHeader object
     */
    public static CatsHeader from(String name, String value, Boolean required, String format) {
        return new CatsHeader(name, value, required, format);
    }

    /**
     * Sets the header's value.
     *
     * @param value the value to be set
     */
    public void withValue(String value) {
        this.value = value;
    }

    /**
     * Truncates the value if is longer than 50 characters.
     *
     * @return a truncated value of the header
     */
    public String getTruncatedValue() {
        if (this.value != null && this.value.length() > 50) {
            return this.value.substring(0, 20) + "...[Total length:" + this.value.length() + "]";
        }

        return this.value;
    }


    /**
     * Creates a copy of the current header.
     *
     * @return a copy of the current header
     */
    public CatsHeader copy() {
        return CatsHeader.builder().name(this.name).required(this.required).value(this.value).format(this.format).build();
    }

    private String generateValue(Schema<?> schema) {
        return generateValue(schema, 0);
    }

    private String generateValue(Schema<?> schema, int depth) {
        if (schema == null) {
            return this.name;
        }
        String declared = pickDeclaredHeaderValue(schema);
        if (declared != null) {
            return declared;
        }
        if (CatsModelUtils.isArraySchema(schema) && depth < 3) {
            return generateArrayHeaderValue(schema, depth);
        }
        if (CatsModelUtils.isObjectSchema(schema) && !CatsUtil.isEmpty(schema.getProperties()) && depth < 3) {
            return JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(generateObjectHeaderMap(schema, depth));
        }
        if (CatsModelUtils.isBooleanSchema(schema)) {
            return String.valueOf(CatsRandom.instance().nextBoolean());
        }
        if (CatsModelUtils.isIntegerSchema(schema)) {
            return toMultiple(schema, generateIntegerHeaderValue(schema));
        }
        if (CatsModelUtils.isNumberSchema(schema)) {
            return toMultiple(schema, generateNumberHeaderValue(schema));
        }
        String formatted = generateFormattedHeaderValue(schema);
        if (formatted != null) {
            return formatted;
        }
        if (CatsModelUtils.isStringSchema(schema)) {
            return generateStringHeaderValue(schema);
        }
        if (schema.getPattern() != null) {
            return StringGenerator.generate(schema.getPattern(), -1, -1);
        }
        return this.name;
    }

    private String generateArrayHeaderValue(Schema<?> schema, int depth) {
        Schema<?> itemSchema = schema.getItems();
        if (itemSchema == null) {
            return this.name;
        }
        int minItems = schema.getMinItems() != null ? schema.getMinItems() : 1;
        int count = Math.clamp(minItems, 1, 2);
        List<String> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(generateValue(itemSchema, depth + 1));
        }
        return String.join(",", values);
    }

    private static String generateStringHeaderValue(Schema<?> schema) {
        String pattern = schema.getPattern();
        if (pattern != null) {
            int minLength = schema.getMinLength() != null ? schema.getMinLength() : -1;
            int maxLength = schema.getMaxLength() != null ? schema.getMaxLength() : -1;
            return StringGenerator.generate(pattern, minLength, maxLength);
        }
        int minLength = schema.getMinLength() != null ? schema.getMinLength() : 1;
        int maxLength = schema.getMaxLength() != null ? schema.getMaxLength() : 30;
        return StringGenerator.generate(StringGenerator.ALPHANUMERIC_PLUS, minLength, maxLength);
    }

    private static String pickDeclaredHeaderValue(Schema<?> schema) {
        if (schema.getConst() != null) {
            return schema.getConst().toString();
        }
        if (!CatsUtil.isEmpty(schema.getEnum())) {
            List<?> nonNull = schema.getEnum().stream().filter(Objects::nonNull).toList();
            List<?> asciiOnly = nonNull.stream().filter(val -> isPrintableAscii(val.toString())).toList();
            List<?> candidates = asciiOnly.isEmpty() ? nonNull : asciiOnly;
            Object chosen = candidates.isEmpty() ? schema.getEnum().getFirst() : candidates.get(CatsRandom.instance().nextInt(candidates.size()));
            if (chosen != null) {
                return chosen.toString();
            }
        }
        if (schema.getExample() != null) {
            String valid = formatValidHeaderCandidate(schema, schema.getExample());
            if (valid != null) {
                return valid;
            }
        }
        if (schema.getDefault() != null) {
            String valid = formatValidHeaderCandidate(schema, schema.getDefault());
            if (valid != null) {
                return valid;
            }
        }
        return null;
    }

    private Map<String, Object> generateObjectHeaderMap(Schema<?> schema, int depth) {
        Map<String, Object> result = new LinkedHashMap<>();
        schema.getProperties().forEach((propName, propSchema) -> {
            if (propSchema == null || !Boolean.TRUE.equals(propSchema.getReadOnly())) {
                result.put(propName, generateTypedHeaderValue(propSchema, depth + 1));
            }
        });
        return result;
    }

    private Object generateTypedHeaderValue(Schema<?> schema, int depth) {
        if (schema == null) {
            return this.name;
        }
        if (CatsModelUtils.isObjectSchema(schema) && !CatsUtil.isEmpty(schema.getProperties()) && depth < 3) {
            return generateObjectHeaderMap(schema, depth);
        }
        if (CatsModelUtils.isArraySchema(schema) && schema.getItems() != null && depth < 3) {
            int minItems = schema.getMinItems() != null ? schema.getMinItems() : 1;
            int count = Math.clamp(minItems, 1, 2);
            List<Object> items = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                items.add(generateTypedHeaderValue(schema.getItems(), depth + 1));
            }
            return items;
        }
        String raw = generateValue(schema, depth);
        if (CatsModelUtils.isBooleanSchema(schema)) {
            return Boolean.parseBoolean(raw);
        }
        if (CatsModelUtils.isIntegerSchema(schema)) {
            return parseDecimalOrNull(raw) instanceof BigDecimal d ? d.longValue() : raw;
        }
        if (CatsModelUtils.isNumberSchema(schema)) {
            return parseDecimalOrNull(raw) instanceof BigDecimal d ? d : raw;
        }
        return raw;
    }

    private static String formatValidHeaderCandidate(Schema<?> schema, Object candidate) {
        if (CatsModelUtils.isObjectSchema(schema)) {
            if (candidate instanceof Map<?, ?> map) {
                return JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(map);
            }
            String text = candidate.toString().trim();
            if (text.startsWith("{") && JsonUtils.isValidJson(text)) {
                return JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(JsonUtils.parseAsJsonElement(text));
            }
            return null;
        }
        String text = candidate.toString();
        return !text.contains("\r") && !text.contains("\n") && isValidHeaderScalar(schema, text) ? text : null;
    }

    private static boolean isValidHeaderScalar(Schema<?> schema, String text) {
        if (CatsModelUtils.isBooleanSchema(schema)) {
            return "true".equalsIgnoreCase(text) || "false".equalsIgnoreCase(text);
        }
        if (CatsModelUtils.isIntegerSchema(schema) || CatsModelUtils.isNumberSchema(schema)) {
            return isValidNumericHeader(schema, text);
        }
        if (CatsModelUtils.isArraySchema(schema)) {
            return !text.isEmpty();
        }
        return isValidStringHeader(schema, text);
    }

    private static boolean isValidNumericHeader(Schema<?> schema, String text) {
        BigDecimal number = parseDecimalOrNull(text.trim());
        return number != null
                && (!CatsModelUtils.isIntegerSchema(schema) || number.stripTrailingZeros().scale() <= 0)
                && CatsModelUtils.isWithinNumericConstraints(schema, number);
    }

    private static boolean isValidStringHeader(Schema<?> schema, String text) {
        int length = text.codePointCount(0, text.length());
        if ((schema.getMinLength() != null && length < schema.getMinLength())
                || (schema.getMaxLength() != null && length > schema.getMaxLength())) {
            return false;
        }
        if (schema.getPattern() != null && !matchesHeaderPattern(schema.getPattern(), text)) {
            return false;
        }
        return CatsModelUtils.isValueMatchingSchemaFormat(schema, text);
    }

    private static boolean matchesHeaderPattern(String pattern, String text) {
        try {
            return Pattern.compile(pattern).matcher(text).find();
        } catch (PatternSyntaxException _) {
            return true;
        }
    }

    private static BigDecimal parseDecimalOrNull(String text) {
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException _) {
            return null;
        }
    }

    private static boolean isPrintableAscii(String value) {
        return value.chars().allMatch(c -> c >= 0x20 && c <= 0x7E);
    }

    private static String generateFormattedHeaderValue(Schema<?> schema) {
        if (schema.getFormat() == null) {
            return null;
        }
        return switch (schema.getFormat().toLowerCase(Locale.ROOT)) {
            case "uuid" -> CatsRandom.uuid();
            case "date-time" -> OffsetDateTime.now(ZoneId.systemDefault()).toString();
            case "date" -> LocalDate.now(ZoneId.systemDefault()).toString();
            case "email", "idn-email" -> "cats@endava.com";
            case "uri", "url" -> "https://cats.example.com";
            case "byte" -> Base64.getEncoder().encodeToString("cats".getBytes(StandardCharsets.UTF_8));
            case "ipv4" -> "192.0.2.1";
            case "ipv6" -> "2001:db8::1";
            default -> null;
        };
    }

    private static String generateIntegerHeaderValue(Schema<?> schema) {
        long min = schema.getMinimum() != null ? schema.getMinimum().longValue() : 1L;
        if (Boolean.TRUE.equals(schema.getExclusiveMinimum())) {
            min++;
        } else if (schema.getExclusiveMinimumValue() != null) {
            min = schema.getExclusiveMinimumValue().longValue() + 1L;
        }
        long max = schema.getMaximum() != null ? schema.getMaximum().longValue() : Math.max(min, min + 100L);
        if (Boolean.TRUE.equals(schema.getExclusiveMaximum())) {
            max--;
        } else if (schema.getExclusiveMaximumValue() != null) {
            max = schema.getExclusiveMaximumValue().longValue() - 1L;
        }
        if (max < min && schema.getMinimum() == null && schema.getExclusiveMinimumValue() == null) {
            min = max - 100L;
        }
        long bound = Math.max(min, max);
        long value = bound > min ? min + CatsRandom.instance().nextLong(bound - min + 1) : min;
        return String.valueOf(value);
    }

    /**
     * Moves a generated number to the closest multiple allowed by the schema, or keeps it when no multiple is close enough.
     */
    private static String toMultiple(Schema<?> schema, String generated) {
        BigDecimal step = schema.getMultipleOf();
        if (step == null || step.signum() <= 0) {
            return generated;
        }
        BigDecimal below = new BigDecimal(generated).divide(step, 0, RoundingMode.FLOOR).multiply(step);
        return Stream.of(below, below.add(step))
                .filter(multiple -> CatsModelUtils.isWithinNumericConstraints(schema, multiple))
                .findFirst()
                .map(multiple -> multiple.stripTrailingZeros().toPlainString())
                .orElse(generated);
    }

    private static String generateNumberHeaderValue(Schema<?> schema) {
        BigDecimal lower = ObjectUtils.firstNonNull(schema.getMinimum(), schema.getExclusiveMinimumValue());
        BigDecimal upper = ObjectUtils.firstNonNull(schema.getMaximum(), schema.getExclusiveMaximumValue());
        boolean allowsOne = upper == null || upper.compareTo(BigDecimal.ONE) > 0;
        BigDecimal min = ObjectUtils.firstNonNull(lower, allowsOne ? BigDecimal.ONE : upper.subtract(BigDecimal.TEN));
        BigDecimal max = upper != null ? upper : min.add(BigDecimal.TEN);
        if (max.compareTo(min) <= 0) {
            return min.stripTrailingZeros().toPlainString();
        }
        BigDecimal value = min.add(max.subtract(min).multiply(BigDecimal.valueOf(0.5)));
        return value.stripTrailingZeros().toPlainString();
    }

    @Override
    public String toString() {
        return "{" + "required=" + required + ", name='" + name + '\'' + '}';
    }
}
