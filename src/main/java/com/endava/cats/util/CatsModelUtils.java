package com.endava.cats.util;

import com.endava.cats.util.external.ModelUtils;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import io.quarkus.runtime.annotations.RegisterForReflection;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BinarySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ByteArraySchema;
import io.swagger.v3.oas.models.media.DateSchema;
import io.swagger.v3.oas.models.media.DateTimeSchema;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.MapSchema;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.media.UUIDSchema;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.parser.util.SchemaTypeUtil;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * Wrapper on top of {@link ModelUtils} in order to accommodate
 * some particular conditions needed by CATS.
 */
@RegisterForReflection
public abstract class CatsModelUtils {
    public static final String X_CATS_FIELD_NAME = "x-cats-field-name";
    public static final String X_CATS_DOMAIN_CONTEXT = "x-cats-domain-context";
    public static final String SYNTH_SCHEMA_NAME = "CatsGetSchema";
    public static final String ORIGINAL_SCHEMA_SUFFIX = "Original";
    private static final Pattern GENERATED_PREFIX = Pattern.compile("generated_.*");
    private static final Set<String> VALIDATED_FORMATS =
            Set.of(SchemaTypeUtil.DATE_FORMAT, SchemaTypeUtil.DATE_TIME_FORMAT, SchemaTypeUtil.UUID_FORMAT);
    private static final Set<String> SCHEMA_VALIDATED_FORMATS = Set.of(
            SchemaTypeUtil.DATE_FORMAT,
            SchemaTypeUtil.DATE_TIME_FORMAT,
            SchemaTypeUtil.UUID_FORMAT,
            SchemaTypeUtil.EMAIL_FORMAT,
            "uri",
            "time",
            "duration");
    private static final int MAX_INTEGER_DIGITS = 1_000;
    private static final Pattern JAVASCRIPT_LITERAL = Pattern.compile("/(?<pattern>\\^.*)/(?<flags>[gimsuy]*)", Pattern.DOTALL);
    /** Times in contracts often leave out the seconds or the offset required by RFC 3339. */
    private static final Pattern DURATION_WEEKS_PATTERN = Pattern.compile("^\\d+W$");
    private static final Pattern DURATION_DATE_PATTERN = Pattern.compile("^(?:\\d+Y)?(?:\\d+M)?(?:\\d+D)?$");
    private static final Pattern DURATION_TIME_PATTERN = Pattern.compile("^(?:\\d+H)?(?:\\d+M)?(?:\\d+(?:[.,]\\d+)?S)?$");
    private static final Pattern SYNTHETIC_GET_SCHEMA = Pattern.compile("^" + SYNTH_SCHEMA_NAME + ".*");
    private static final Pattern GENERATED_BODY_OBJECTS_1 = Pattern.compile("body_\\d*");
    private static final Pattern GENERATED_BODY_OBJECTS_2 = Pattern.compile("^\\w{1,30}_body");
    private static final Pattern GENERATED_BODY_OBJECTS_3 = Pattern.compile("^\\w{1,30}_body_\\d{1,3}$");
    private static final Pattern INLINE_BODY_OBJECTS = Pattern.compile("^inline_response(?:_\\w{0,30}){1,50}$");
    private static final Pattern CROSS_PATHS_REFERENCES_PATTERN = Pattern.compile("^#/paths/.*");
    private static final List<Pattern> PATTERNS_TO_IGNORE = List.of(GENERATED_PREFIX, SYNTHETIC_GET_SCHEMA, GENERATED_BODY_OBJECTS_1, GENERATED_BODY_OBJECTS_2, GENERATED_BODY_OBJECTS_3,
            INLINE_BODY_OBJECTS, CROSS_PATHS_REFERENCES_PATTERN);

    private CatsModelUtils() {
        //ntd
    }

    public static boolean isPrimitiveSchema(Schema<?> schema) {
        return isStringSchema(schema) || isNumberSchema(schema) || isBooleanSchema(schema) || isIntegerSchema(schema);
    }

    /**
     * Returns the primary OpenAPI type of {@code schema}, supporting both OpenAPI 3.0 {@code getType()}
     * and OpenAPI 3.1 {@code getTypes()}.
     */
    public static String getPrimaryType(Schema<?> schema) {
        if (schema == null) {
            return null;
        }
        if (StringUtils.isNotBlank(schema.getType())) {
            return schema.getType();
        }
        if (schema.getTypes() != null && !schema.getTypes().isEmpty()) {
            return schema.getTypes().stream()
                    .filter(type -> !"null".equalsIgnoreCase(type))
                    .findFirst()
                    .orElseGet(() -> schema.getTypes().iterator().next());
        }
        return null;
    }

    public static boolean isStringSchema(Schema<?> schema) {
        return schema instanceof StringSchema || isType(schema, SchemaTypeUtil.STRING_TYPE);
    }

    public static boolean isEnumSchema(Schema<?> schema) {
        return ModelUtils.isEnumSchema(schema);
    }

    public static boolean isBooleanSchema(Schema<?> schema) {
        return schema instanceof BooleanSchema || isType(schema, SchemaTypeUtil.BOOLEAN_TYPE);
    }

    public static boolean isArraySchema(Schema<?> schema) {
        if (schema == null) {
            return false;
        }
        boolean hasExplicitNonArrayType = (schema.getType() != null && !"array".equalsIgnoreCase(schema.getType()))
                || (schema.getTypes() != null && !schema.getTypes().isEmpty() && !isType(schema, "array"));
        if (hasExplicitNonArrayType) {
            return false;
        }
        return schema instanceof ArraySchema || isType(schema, "array");
    }

    public static boolean isNumberSchema(Schema<?> schema) {
        return schema instanceof NumberSchema || isType(schema, SchemaTypeUtil.NUMBER_TYPE);
    }

    public static boolean isFloatSchema(Schema<?> schema) {
        return SchemaTypeUtil.FLOAT_FORMAT.equalsIgnoreCase(schema.getFormat());
    }

    public static boolean isDecimalSchema(Schema<?> schema) {
        return SchemaTypeUtil.NUMBER_TYPE.equalsIgnoreCase(schema.getFormat());
    }

    /**
     * Checks if all {@code oneOf} or {@code anyOf} options of a schema only list required properties of that schema,
     * e.g. {@code anyOf: [{required: [email]}, {required: [phone]}]}.
     *
     * @param schema the schema declaring the options
     * @return true if there are options, of a single kind, and none of them declares anything else
     */
    public static boolean hasOnlyRequiredOptions(Schema<?> schema) {
        if (hasOneOf(schema) == hasAnyOf(schema)) {
            return false;
        }
        List<Schema> options = hasOneOf(schema) ? schema.getOneOf() : schema.getAnyOf();
        return options.stream().allMatch(CatsModelUtils::declaresOnlyRequired);
    }

    private static boolean declaresOnlyRequired(Schema<?> option) {
        return option != null && option.get$ref() == null && !CatsUtil.isEmpty(option.getRequired())
                && (getPrimaryType(option) == null || isObjectSchema(option))
                && !isComposedSchema(option)
                && Stream.of(option.getProperties(), option.getPatternProperties(), option.getAdditionalProperties(), option.getNot(),
                        option.getMinProperties(), option.getMaxProperties(), option.getEnum(), option.getConst()).allMatch(Objects::isNull);
    }

    public static boolean isShortIntegerSchema(Schema<?> schema) {
        return SchemaTypeUtil.INTEGER32_FORMAT.equalsIgnoreCase(schema.getFormat());
    }

    public static boolean isIntegerSchema(Schema<?> schema) {
        return schema instanceof IntegerSchema || isType(schema, SchemaTypeUtil.INTEGER_TYPE);
    }

    public static boolean isDateSchema(Schema<?> schema) {
        return (schema instanceof DateSchema || isType(schema, SchemaTypeUtil.STRING_TYPE)) && SchemaTypeUtil.DATE_FORMAT.equals(schema.getFormat());
    }

    public static boolean isUriSchema(Schema<?> schema) {
        return isStringSchema(schema) && "uri".equals(schema.getFormat());
    }

    public static boolean isUrlSchema(Schema<?> schema) {
        return isStringSchema(schema) && "url".equals(schema.getFormat());
    }

    public static boolean isUUIDSchema(Schema<?> schema) {
        return (schema instanceof UUIDSchema || isType(schema, SchemaTypeUtil.STRING_TYPE)) && SchemaTypeUtil.UUID_FORMAT.equals(schema.getFormat());
    }

    public static boolean isDateTimeSchema(Schema<?> schema) {
        return (schema instanceof DateTimeSchema || isType(schema, SchemaTypeUtil.STRING_TYPE)) && SchemaTypeUtil.DATE_TIME_FORMAT.equals(schema.getFormat());
    }

    public static boolean isBinarySchema(Schema<?> schema) {
        return (schema instanceof BinarySchema || isType(schema, SchemaTypeUtil.STRING_TYPE)) && SchemaTypeUtil.BINARY_FORMAT.equals(schema.getFormat());
    }

    public static boolean isByteArraySchema(Schema<?> schema) {
        return (schema instanceof ByteArraySchema || isType(schema, SchemaTypeUtil.STRING_TYPE)) && SchemaTypeUtil.BYTE_FORMAT.equals(schema.getFormat());
    }

    /**
     * Checks whether {@link #isValueMatchingFormat(Schema, String)} can actually decide if a value satisfies the schema's format.
     * It can for schemas without a format and for the {@code date}, {@code date-time}, and {@code uuid} formats; any other
     * format is accepted without being checked.
     *
     * @param schema the schema declaring the format
     * @return true if a value can be checked against the schema's format, false if every value would be accepted
     */
    public static boolean isFormatValidated(Schema<?> schema) {
        return schema.getFormat() == null || VALIDATED_FORMATS.contains(schema.getFormat());
    }

    public static boolean isSchemaFormatValidated(Schema<?> schema) {
        return schema.getFormat() == null || SCHEMA_VALIDATED_FORMATS.contains(schema.getFormat());
    }

    /**
     * Checks whether the given value is valid for the schema's well-known format ({@code date}, {@code date-time}, {@code uuid}).
     * Schemas without a format or with any other format are considered matching.
     *
     * @param schema the schema declaring the format
     * @param value  the value to check
     * @return true if the value matches the format or the format is not validated, false otherwise
     */
    public static boolean isValueMatchingFormat(Schema<?> schema, String value) {
        String format = schema.getFormat();
        if (format == null) {
            return true;
        }
        return switch (format) {
            case SchemaTypeUtil.DATE_FORMAT -> isValidDate(value);
            case SchemaTypeUtil.DATE_TIME_FORMAT -> isValidDateTime(value);
            case SchemaTypeUtil.UUID_FORMAT -> isValidUuid(value);
            default -> true;
        };
    }

    /**
     * Checks a value against a pattern as JSON Schema does: unless it has anchors, the pattern can match any part of the value.
     *
     * @param pattern the declared pattern
     * @param value   the value to check
     * @return true if the value matches, or if Java does not support the syntax of the pattern
     */
    public static boolean isValueMatchingPattern(String pattern, String value) {
        try {
            return compilePattern(pattern).matcher(value).find();
        } catch (PatternSyntaxException _) {
            return true;
        }
    }

    /**
     * Compiles the pattern of a schema. Patterns written as JavaScript literals, such as {@code /^[a-z]+$/i}, are read without their
     * delimiters. No value would match them otherwise, because a slash cannot come before the start of the text.
     *
     * @param pattern the pattern declared by the schema
     * @return the compiled pattern
     * @throws PatternSyntaxException if the pattern is not valid
     */
    public static Pattern compilePattern(String pattern) {
        Matcher literal = JAVASCRIPT_LITERAL.matcher(pattern);
        if (!literal.matches()) {
            return Pattern.compile(escapeEcmaCharClassOpenBrackets(pattern));
        }
        String normalized = escapeEcmaCharClassOpenBrackets(literal.group("pattern"));
        return Pattern.compile(normalized, literal.group("flags").contains("i") ? Pattern.CASE_INSENSITIVE : 0);
    }

    private static String escapeEcmaCharClassOpenBrackets(String regex) {
        if (regex.indexOf('[') < 0) {
            return regex;
        }
        StringBuilder out = new StringBuilder(regex.length() + 4);
        boolean inCharClass = false;
        boolean escaped = false;
        for (int i = 0; i < regex.length(); i++) {
            char c = regex.charAt(i);
            if (escaped) {
                out.append(c);
                escaped = false;
            } else if (c == '\\') {
                out.append(c);
                escaped = true;
            } else if (c == '[' && inCharClass) {
                out.append("\\[");
            } else if (c == '[') {
                inCharClass = true;
                out.append(c);
            } else if (c == ']' && inCharClass) {
                inCharClass = false;
                out.append(c);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * Writes a pattern so that other libraries read it like {@link #compilePattern(String)}.
     *
     * @param pattern the pattern declared by the schema
     * @return the pattern without the delimiters of a JavaScript literal, and with its case-insensitive flag inlined
     */
    public static String portablePattern(String pattern) {
        Matcher literal = JAVASCRIPT_LITERAL.matcher(pattern);
        if (!literal.matches()) {
            return pattern;
        }
        return (literal.group("flags").contains("i") ? "(?i)" : "") + literal.group("pattern");
    }

    /**
     * Removes the delimiters and flags of a pattern written as a JavaScript literal.
     *
     * @param pattern the pattern declared by the schema
     * @return the text of the regular expression
     */
    public static String withoutLiteralDelimiters(String pattern) {
        Matcher literal = JAVASCRIPT_LITERAL.matcher(pattern);
        return literal.matches() ? literal.group("pattern") : pattern;
    }

    /**
     * Checks a number against the bounds and {@code multipleOf} of a schema, using the OpenAPI 3.0 and 3.1 exclusive keywords.
     *
     * @param schema the schema declaring the constraints
     * @param value  the number to check
     * @return true if the number satisfies all declared numeric constraints
     */
    public static boolean isWithinNumericConstraints(Schema<?> schema, BigDecimal value) {
        return isOrdered(schema.getMinimum(), value, schema.getExclusiveMinimum())
                && isOrdered(schema.getExclusiveMinimumValue(), value, true)
                && isOrdered(value, schema.getMaximum(), schema.getExclusiveMaximum())
                && isOrdered(value, schema.getExclusiveMaximumValue(), true)
                && (schema.getMultipleOf() == null || isMultipleOf(value, schema.getMultipleOf()));
    }

    /**
     * Values can come from API responses, so numbers with huge exponents, which are very slow to divide, are never multiples.
     */
    private static boolean isMultipleOf(BigDecimal value, BigDecimal step) {
        return step.signum() > 0 && (long) value.precision() - value.scale() <= MAX_INTEGER_DIGITS && value.remainder(step).signum() == 0;
    }

    private static boolean isOrdered(BigDecimal lower, BigDecimal upper, Boolean exclusive) {
        return lower == null || upper == null || lower.compareTo(upper) < (Boolean.TRUE.equals(exclusive) ? 0 : 1);
    }

    public static boolean isValueMatchingSchemaFormat(Schema<?> schema, String value) {
        String format = schema.getFormat();
        if (format == null) {
            return true;
        }
        return switch (format) {
            case SchemaTypeUtil.DATE_FORMAT -> isValidDate(value);
            case SchemaTypeUtil.DATE_TIME_FORMAT -> isValidDateTime(value);
            case SchemaTypeUtil.UUID_FORMAT -> isValidUuid(value);
            case SchemaTypeUtil.EMAIL_FORMAT -> isValidEmail(value);
            case "uri" -> isValidUri(value);
            case "time" -> isValidTime(value);
            case "duration" -> isValidDuration(value);
            default -> true;
        };
    }

    /**
     * Checks that a value looks like an email address. Domains without a dot, such as {@code localhost}, are valid.
     *
     * @param value the value to check, possibly null
     * @return true if the value is a plausible email address
     */
    public static boolean isValidEmail(String value) {
        if (value == null || value.isBlank() || containsWhitespace(value)) {
            return false;
        }
        int at = value.indexOf('@');
        if (at <= 0 || at != value.lastIndexOf('@') || at == value.length() - 1) {
            return false;
        }
        String domain = value.substring(at + 1);
        return !domain.startsWith(".") && !domain.endsWith(".") && !domain.contains("..");
    }

    /**
     * Checks that a value is an absolute URI.
     *
     * @param value the value to check, possibly null
     * @return true if the value is a URI with a scheme
     */
    public static boolean isValidUri(String value) {
        if (value == null || value.isBlank() || containsWhitespace(value)) {
            return false;
        }
        try {
            return URI.create(value).isAbsolute();
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static boolean isValidTime(String value) {
        if (value == null || value.length() < 5) {
            return false;
        }
        int end = stripTimeOffset(value);
        if (end < 5 || !isValidHourMinute(value, 0)) {
            return false;
        }
        if (end == 5) {
            return true;
        }
        if (end < 8 || value.charAt(5) != ':' || !isTwoDigitRange(value, 6, 60)) {
            return false;
        }
        return end == 8 || (end >= 10 && value.charAt(8) == '.' && areAllAsciiDigits(value, 9, end));
    }

    private static int stripTimeOffset(String value) {
        int len = value.length();
        char last = value.charAt(len - 1);
        if (last == 'Z' || last == 'z') {
            return len - 1;
        }
        if (len >= 11 && (value.charAt(len - 6) == '+' || value.charAt(len - 6) == '-')) {
            return isValidHourMinute(value, len - 5) ? len - 6 : -1;
        }
        return len;
    }

    private static boolean isValidHourMinute(String value, int offset) {
        return offset + 5 <= value.length()
                && isTwoDigitRange(value, offset, 23)
                && value.charAt(offset + 2) == ':'
                && isTwoDigitRange(value, offset + 3, 59);
    }

    private static boolean isTwoDigitRange(String value, int offset, int max) {
        char tens = value.charAt(offset);
        char ones = value.charAt(offset + 1);
        return tens >= '0' && tens <= '9' && ones >= '0' && ones <= '9'
                && (tens - '0') * 10 + (ones - '0') <= max;
    }

    private static boolean areAllAsciiDigits(String value, int start, int end) {
        for (int i = start; i < end; i++) {
            char ch = value.charAt(i);
            if (ch < '0' || ch > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks that a value is an ISO 8601 duration.
     *
     * @param value the value to check, possibly null
     * @return true if the value is a duration with at least one component
     */
    public static boolean isValidDuration(String value) {
        if (value == null || value.length() < 3 || value.endsWith("T") || value.endsWith("P")) {
            return false;
        }
        int start = value.charAt(0) == '+' || value.charAt(0) == '-' ? 1 : 0;
        if (start >= value.length() || value.charAt(start) != 'P') {
            return false;
        }
        String body = value.substring(start + 1);
        if (DURATION_WEEKS_PATTERN.matcher(body).matches()) {
            return true;
        }
        int timeIndex = body.indexOf('T');
        if (timeIndex < 0) {
            return DURATION_DATE_PATTERN.matcher(body).matches();
        }
        return DURATION_DATE_PATTERN.matcher(body.substring(0, timeIndex)).matches()
                && DURATION_TIME_PATTERN.matcher(body.substring(timeIndex + 1)).matches();
    }

    private static boolean containsWhitespace(String value) {
        return value.chars().anyMatch(Character::isWhitespace);
    }

    private static boolean isValidDate(String value) {
        try {
            LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
            return true;
        } catch (DateTimeParseException _) {
            return false;
        }
    }

    private static boolean isValidDateTime(String value) {
        try {
            OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            return true;
        } catch (DateTimeParseException _) {
            return false;
        }
    }

    private static boolean isValidUuid(String value) {
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }


    /**
     * Encapsulating the test for easier maintainability.
     *
     * @param schema the schema being tested
     * @return true if a composed schema, false otherwise
     */
    public static boolean isComposedSchema(Schema<?> schema) {
        return ModelUtils.isComposedSchema(schema);
    }

    /**
     * Composed schemas and Map schemas are not considered ObjectSchemas.
     *
     * @param schema the schema being tested
     * @return true if ObjectSchema, false otherwise
     */
    public static boolean isObjectSchema(Schema<?> schema) {
        if (schema == null || hasExplicitNonObjectType(schema)) {
            return false;
        }
        return schema instanceof ObjectSchema ||
                (isType(schema, SchemaTypeUtil.OBJECT_TYPE) && !(schema instanceof MapSchema) && !isComposedSchema(schema));
    }

    private static boolean hasExplicitNonObjectType(Schema<?> schema) {
        return (schema.getType() != null && !SchemaTypeUtil.OBJECT_TYPE.equalsIgnoreCase(schema.getType()))
                || (schema.getTypes() != null && !schema.getTypes().isEmpty() && !isType(schema, SchemaTypeUtil.OBJECT_TYPE));
    }

    /**
     * Encapsulating the test for easier maintainability.
     *
     * @param schema the schema being tested
     * @return true if a composed schema, false otherwise
     */
    public static boolean isType(Schema<?> schema, String typeToTest) {
        if (schema == null) {
            return false;
        }
        Set<String> types = schema.getTypes();
        if (types != null && !types.isEmpty()) {
            if (schema.getType() != null && types.size() == 1 && !types.contains(schema.getType())) {
                return typeToTest.equalsIgnoreCase(schema.getType());
            }
            return containsIgnoreCase(types, typeToTest);
        }

        return typeToTest.equalsIgnoreCase(schema.getType());
    }

    /** A loop, because this runs for almost every schema and value, where a stream is noticeably slower. */
    private static boolean containsIgnoreCase(Set<String> types, String typeToTest) {
        for (String type : types) {
            if (type.equalsIgnoreCase(typeToTest)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gets ref definition name based on full reference.
     *
     * @param ref the full reference
     * @return the simple reference name
     */
    public static String getSimpleRef(String ref) {
        if (ref == null) {
            return null;
        }
        if (!ref.contains("/") || ref.startsWith("#/paths")) {
            return ref;
        }
        return ref.substring(ref.lastIndexOf('/') + 1);
    }

    public static String getSimpleRefUsingOAT(String ref) {
        return ModelUtils.getSimpleRef(ref);
    }

    public static boolean isObjectSchemaUsingOAT(Schema<?> schema) {
        return schema != null && !hasExplicitNonObjectType(schema) && ModelUtils.isObjectSchema(schema);
    }

    /**
     * Returns all schema which don't seem to be used.
     *
     * @param openAPI the OpenAPI Spec
     * @return a list of unused schemas
     */
    public static List<String> getUnusedSchemas(OpenAPI openAPI) {
        return ModelUtils.getUnusedSchemas(openAPI);
    }

    /**
     * Creates an empty ObjectSchema
     *
     * @return a new ObjectSchema
     */
    public static ObjectSchema newObjectSchema() {
        return new ObjectSchema();
    }

    /**
     * Checks if the field name contains a complex regex. For now, this is used to determine if the field is an email or a URI.
     * This is of course not 100% accurate, but it's a good start.
     *
     * @param schema the schema to be checked
     * @return true if the field name contains a complex regex, false otherwise
     */
    public static boolean isComplexRegex(Schema<?> schema) {
        if (StringUtils.isBlank(schema.getPattern())) {
            return false;
        }

        String lowerField = Optional.ofNullable(schema.getExtensions()).orElse(Collections.emptyMap()).getOrDefault(X_CATS_FIELD_NAME, "").toString().toLowerCase(Locale.ROOT);
        String pattern = schema.getPattern();
        return isEmail(pattern, lowerField) || isUri(pattern, lowerField) || isPassword(pattern, lowerField);
    }

    /**
     * Checks if the given combination or pattern and field name is a URI.
     *
     * @param pattern    the pattern of the field
     * @param lowerField the name of the field
     * @return true if the field name contains a complex regex, false otherwise
     */
    public static boolean isUri(String pattern, String lowerField) {
        return (lowerField.endsWith("url") || lowerField.endsWith("uri") || lowerField.endsWith("link")) && ("http://www.test.com".matches(pattern) || "https://www.test.com".matches(pattern));
    }

    /**
     * Checks if the given combination or pattern and field name is an email.
     *
     * @param pattern    the pattern of the field
     * @param lowerField the name of the field
     * @return true if the field name contains a complex regex, false otherwise
     */
    public static boolean isEmail(String pattern, String lowerField) {
        return lowerField.endsWith("email") && "test@test.com".matches(pattern);
    }

    /**
     * Checks if the given combination or pattern and field name is a password.
     *
     * @param pattern    the pattern of the field
     * @param lowerField the name of the field
     * @return true if the field name contains a complex regex, false otherwise
     */
    public static boolean isPassword(String pattern, String lowerField) {
        return lowerField.endsWith("password") && "catsISc00l?!useIt#".matches(pattern);
    }

    /**
     * Checks if a schema is empty. An empty schema is a schema that has no properties,
     * no required fields, no type, no ref, no items, no additionalProperties.
     *
     * @param schema the schema to be checked
     * @return true if the schema is empty, false otherwise
     */
    public static boolean isNotEmptySchema(Schema schema) {
        return schema != null &&
                (StringUtils.isNotBlank(schema.get$ref()) ||
                        StringUtils.isNotBlank(schema.getType()) ||
                        !CatsUtil.isEmpty(schema.getTypes()) ||
                        !CatsUtil.isEmpty(schema.getProperties()) ||
                        !CatsUtil.isEmpty(schema.getAllOf()) ||
                        !CatsUtil.isEmpty(schema.getAnyOf()) ||
                        !CatsUtil.isEmpty(schema.getOneOf()) ||
                        schema.getItems() != null ||
                        !CatsUtil.isEmpty(schema.getRequired()));
    }

    /**
     * Checks whether a schema allows a value of any JSON type.
     *
     * <p>This covers an empty schema ({@code {}}) and the OpenAPI 3.1 boolean schema
     * {@code true}. Metadata such as descriptions and CATS extensions does not make an
     * otherwise empty schema constrained.</p>
     *
     * @param schema the schema to check
     * @return true when the schema does not constrain the JSON value type
     */
    public static boolean isFreeFormSchema(Schema<?> schema) {
        return schema != null &&
                (Boolean.TRUE.equals(schema.getBooleanSchemaValue()) ||
                        (schema.getBooleanSchemaValue() == null && !isNotEmptySchema(schema) &&
                                hasNoValidationKeywords(schema)));
    }

    private static boolean hasNoValidationKeywords(Schema<?> schema) {
        return CatsUtil.isEmpty(schema.getEnum()) &&
                schema.getMultipleOf() == null &&
                schema.getMaximum() == null &&
                schema.getExclusiveMaximumValue() == null &&
                schema.getMinimum() == null &&
                schema.getExclusiveMinimumValue() == null &&
                schema.getMaxLength() == null &&
                schema.getMinLength() == null &&
                schema.getPattern() == null &&
                schema.getMaxItems() == null &&
                schema.getMinItems() == null &&
                schema.getUniqueItems() == null &&
                schema.getMaxProperties() == null &&
                schema.getMinProperties() == null &&
                schema.getNot() == null &&
                schema.getAdditionalProperties() == null &&
                schema.getFormat() == null &&
                schema.getContains() == null &&
                schema.getMaxContains() == null &&
                schema.getMinContains() == null &&
                CatsUtil.isEmpty(schema.getPatternProperties()) &&
                CatsUtil.isEmpty(schema.getPrefixItems()) &&
                schema.getPropertyNames() == null &&
                schema.getUnevaluatedProperties() == null &&
                schema.getAdditionalItems() == null &&
                schema.getUnevaluatedItems() == null &&
                schema.getIf() == null &&
                schema.getThen() == null &&
                schema.getElse() == null &&
                schema.getContentSchema() == null &&
                CatsUtil.isEmpty(schema.getDependentSchemas()) &&
                CatsUtil.isEmpty(schema.getDependentRequired()) &&
                schema.getConst() == null &&
                schema.get$dynamicRef() == null &&
                CatsUtil.isEmpty(schema.getJsonSchema());
    }

    /**
     * Checks if the schema is empty. An empty schema is an Object schema that has no properties,
     * no required fields, no type, no ref, no items, no additionalProperties.
     *
     * @param schema the schema to be checked
     * @return true if the schema is empty, false otherwise
     */
    public static boolean isEmptyObjectSchema(Schema schema) {
        if (schema == null) {
            return false;
        }
        boolean isObject = isObjectSchema(schema)
                || (schema.getType() == null && CatsUtil.isEmpty(schema.getTypes()) && schema.getProperties() != null);
        boolean hasProps = schema.getProperties() != null && !schema.getProperties().isEmpty();
        boolean hasPatternProps = schema.getPatternProperties() != null && !schema.getPatternProperties().isEmpty();
        boolean hasAdditionalProps = Boolean.TRUE.equals(schema.getAdditionalProperties())
                || (schema.getAdditionalProperties() instanceof Schema<?> additionalSchema
                        && !Boolean.FALSE.equals(additionalSchema.getBooleanSchemaValue()));
        boolean hasRef = schema.get$ref() != null;
        boolean hasComposition = (schema.getAllOf() != null && !schema.getAllOf().isEmpty())
                || (schema.getAnyOf() != null && !schema.getAnyOf().isEmpty())
                || (schema.getOneOf() != null && !schema.getOneOf().isEmpty());

        return isObject && !hasProps && !hasPatternProps && !hasAdditionalProps && !hasRef && !hasComposition;
    }

    /**
     * Checks whether a {@code $ref} schema also carries OpenAPI 3.1 sibling assertion keywords (type, bounds, enum,
     * properties, composition, ...) that constrain values in addition to the referenced target.
     * Annotation-only siblings such as {@code description}, {@code example} or {@code nullable} are ignored.
     *
     * @param schema the schema to check
     * @return true if the schema carries assertion keywords beyond {@code $ref}
     */
    public static boolean hasRefAssertionSiblings(Schema<?> schema) {
        return schema != null && (hasScalarAssertions(schema) || hasStructureAssertions(schema));
    }

    private static boolean hasScalarAssertions(Schema<?> schema) {
        return schema.getType() != null || !CatsUtil.isEmpty(schema.getTypes())
                || schema.getMinimum() != null || schema.getMaximum() != null
                || schema.getExclusiveMinimumValue() != null || schema.getExclusiveMaximumValue() != null
                || schema.getMultipleOf() != null || schema.getMinLength() != null || schema.getMaxLength() != null
                || StringUtils.isNotBlank(schema.getPattern()) || StringUtils.isNotBlank(schema.getFormat())
                || schema.getConst() != null || !CatsUtil.isEmpty(schema.getEnum());
    }

    private static boolean hasStructureAssertions(Schema<?> schema) {
        return schema.getMinItems() != null || schema.getMaxItems() != null
                || Boolean.TRUE.equals(schema.getUniqueItems())
                || schema.getMinProperties() != null || schema.getMaxProperties() != null
                || !CatsUtil.isEmpty(schema.getRequired()) || !CatsUtil.isEmpty(schema.getProperties())
                || !CatsUtil.isEmpty(schema.getPatternProperties()) || schema.getAdditionalProperties() != null
                || schema.getItems() != null || schema.getNot() != null
                || hasOneOf(schema) || hasAnyOf(schema) || isAllOf(schema);
    }

    /**
     * Checks if the schema has a length of 2.
     *
     * @param schema the schema to be checked
     * @return true if the schema has a length of 2, false otherwise
     */
    public static boolean hasLengthTwo(Schema<?> schema) {
        return (schema.getMinLength() != null && schema.getMinLength() == 2) ||
                (schema.getMaxLength() != null && schema.getMaxLength() == 2);
    }

    /**
     * Checks if the schema has a length of 3.
     *
     * @param schema the schema to be checked
     * @return true if the schema has a length of 3, false otherwise
     */
    public static boolean hasLengthThree(Schema<?> schema) {
        return (schema.getMinLength() != null && schema.getMinLength() == 3) ||
                (schema.getMaxLength() != null && schema.getMaxLength() == 3);
    }

    public static boolean isAnyOf(Schema schema) {
        return ModelUtils.isAnyOf(schema);
    }

    public static boolean isOneOf(Schema schema) {
        return ModelUtils.isOneOf(schema);
    }

    public static boolean hasOneOf(Schema schema) {
        return ModelUtils.hasOneOf(schema);
    }

    public static boolean hasAnyOf(Schema schema) {
        return ModelUtils.hasAnyOf(schema);
    }

    public static boolean hasAllOf(Schema schema) {
        return ModelUtils.hasAllOf(schema);
    }

    public static boolean isAllOf(Schema schema) {
        return ModelUtils.isAllOf(schema);
    }

    public static boolean isAllOfWithProperties(Schema schema) {
        return ModelUtils.isAllOfWithProperties(schema);
    }

    public static List<Schema> getInterfaces(Schema schema) {
        return ModelUtils.getInterfaces(schema);
    }

    /**
     * Returns only the {@code oneOf} or {@code anyOf} choice branches of {@code schema},
     * never falling back to {@code allOf} when a schema combines {@code allOf} with {@code oneOf}/{@code anyOf}.
     *
     * @param schema the schema to inspect
     * @return the {@code oneOf} or {@code anyOf} branches, or an empty list when neither is present
     */
    @SuppressWarnings("rawtypes")
    public static List<Schema> getChoiceBranches(Schema<?> schema) {
        if (schema == null) {
            return Collections.emptyList();
        }
        if (!CatsUtil.isEmpty(schema.getOneOf())) {
            return schema.getOneOf();
        }
        if (!CatsUtil.isEmpty(schema.getAnyOf())) {
            return schema.getAnyOf();
        }
        return Collections.emptyList();
    }

    public static boolean isMapSchema(Schema<?> schema) {
        return ModelUtils.isMapSchema(schema);
    }

    public static Schema getAdditionalProperties(Schema schema) {
        return ModelUtils.getAdditionalProperties(schema);
    }

    public static boolean isNotGeneratedPattern(String name) {
        return PATTERNS_TO_IGNORE.stream().noneMatch(pattern -> pattern.matcher(name).matches());
    }

    /**
     * Resolves a possibly chained {@code $ref} schema against the supplied schema map with cycle protection.
     */
    @SuppressWarnings("rawtypes")
    public static Schema resolveSchema(Schema<?> schema, Map<String, Schema> schemaMap) {
        if (schema == null || schemaMap == null) {
            return schema;
        }
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Schema<?> resolved = schema;
        while (resolved.get$ref() != null && visited.add(resolved)) {
            String schemaName = getSimpleRef(resolved.get$ref());
            Schema<?> referenced = schemaName == null ? null : schemaMap.get(schemaName);
            if (referenced == null) {
                break;
            }
            resolved = referenced;
        }
        return resolved;
    }

    /**
     * Returns all composed sub-schemas ({@code allOf}, {@code oneOf}, {@code anyOf}) declared on {@code schema}.
     */
    @SuppressWarnings("rawtypes")
    public static List<Schema> getComposedSchemas(Schema<?> schema) {
        if (schema == null) {
            return List.of();
        }
        List<Schema> composed = new ArrayList<>();
        if (schema.getAllOf() != null) {
            composed.addAll(schema.getAllOf());
        }
        if (schema.getOneOf() != null) {
            composed.addAll(schema.getOneOf());
        }
        if (schema.getAnyOf() != null) {
            composed.addAll(schema.getAnyOf());
        }
        return composed;
    }

    private static final ObjectMapper SCHEMA_COPY_MAPPER = createExactBigDecimalMapper(Json.mapper());
    private static final ObjectMapper SCHEMA_COPY_MAPPER_31 = createExactBigDecimalMapper(Json31.mapper());

    private static ObjectMapper createExactBigDecimalMapper(ObjectMapper base) {
        return base.copy()
                .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
                .enable(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN);
    }

    /**
     * Deep-copies an OpenAPI {@link Schema} using the spec-version-appropriate Jackson mapper.
     */
    @SuppressWarnings("unchecked")
    public static Schema<?> copySchema(Schema<?> originalSchema) {
        if (originalSchema == null) {
            return new Schema<>();
        }
        boolean isOpenApi31 = isOpenApi31SchemaTree(originalSchema);
        Schema<?> schemaCopy = Optional.ofNullable(isOpenApi31 ? SCHEMA_COPY_MAPPER_31.convertValue(originalSchema, Schema.class)
                        : SCHEMA_COPY_MAPPER.convertValue(SchemaTreeNormalizer.keepConvertedValues(SCHEMA_COPY_MAPPER.valueToTree(originalSchema)), Schema.class))
                .orElseGet(Schema::new);
        Set<String> originalTypes = originalSchema.getTypes();
        if (originalTypes != null && !originalTypes.isEmpty() && CatsUtil.isEmpty(schemaCopy.getTypes())) {
            schemaCopy.setTypes(new HashSet<>(originalTypes));
        }
        preserveDroppedExamplesAndDefaults(originalSchema, schemaCopy, Collections.newSetFromMap(new IdentityHashMap<>()));
        return schemaCopy;
    }

    private static void preserveDroppedExamplesAndDefaults(Schema<?> original, Schema<?> copy, Set<Schema<?>> visited) {
        if (original == null || copy == null || !visited.add(original)) {
            return;
        }
        preserveSchemaExampleAndDefault(original, copy);
        if (original.getItems() != null && copy.getItems() != null) {
            preserveDroppedExamplesAndDefaults(original.getItems(), copy.getItems(), visited);
        }
        if (original.getAdditionalProperties() instanceof Schema<?> origAddProp
                && copy.getAdditionalProperties() instanceof Schema<?> copyAddProp) {
            preserveDroppedExamplesAndDefaults(origAddProp, copyAddProp, visited);
        }
        preserveComposedExamplesAndDefaults(original.getAllOf(), copy.getAllOf(), visited);
        preserveComposedExamplesAndDefaults(original.getOneOf(), copy.getOneOf(), visited);
        preserveComposedExamplesAndDefaults(original.getAnyOf(), copy.getAnyOf(), visited);
        preserveConditionalSubSchema(original.getIf(), copy.getIf(), copy::setIf, visited);
        preserveConditionalSubSchema(original.getThen(), copy.getThen(), copy::setThen, visited);
        preserveConditionalSubSchema(original.getElse(), copy.getElse(), copy::setElse, visited);
        if (original.getProperties() != null && copy.getProperties() != null) {
            original.getProperties().forEach((name, origProp) -> {
                Object copyProp = copy.getProperties().get(name);
                if (origProp != null && copyProp instanceof Schema<?> copySchema) {
                    preserveDroppedExamplesAndDefaults(origProp, copySchema, visited);
                }
            });
        }
    }

    @SuppressWarnings("unchecked")
    private static void preserveSchemaExampleAndDefault(Schema<?> original, Schema<?> copy) {
        SchemaTreeNormalizer.restoreFormat(copy);
        if (original.getEnum() != null) {
            ((Schema<Object>) copy).setEnum(new ArrayList<>(original.getEnum()));
        }
        if (original.getExample() != null && copy.getExample() == null) {
            copy.setExample(original.getExample());
        }
        if (original.getDefault() != null && copy.getDefault() == null) {
            copy.setDefault(original.getDefault());
        }
        if (original.getConst() != null && copy.getConst() == null) {
            copy.setConst(original.getConst());
        }
    }

    @SuppressWarnings("rawtypes")
    private static void preserveConditionalSubSchema(Schema<?> originalBranch, Schema<?> copyBranch,
                                                     Consumer<Schema> setter, Set<Schema<?>> visited) {
        if (originalBranch == null || visited.contains(originalBranch)) {
            return;
        }
        if (copyBranch == null) {
            Schema<?> copied = copySchema(originalBranch);
            setter.accept(copied);
            return;
        }
        preserveDroppedExamplesAndDefaults(originalBranch, copyBranch, visited);
    }

    private static void preserveComposedExamplesAndDefaults(List<Schema> originalList, List<Schema> copyList, Set<Schema<?>> visited) {
        if (originalList == null || copyList == null) {
            return;
        }
        int size = Math.min(originalList.size(), copyList.size());
        for (int i = 0; i < size; i++) {
            preserveDroppedExamplesAndDefaults(originalList.get(i), copyList.get(i), visited);
        }
    }

    private static boolean isOpenApi31SchemaTree(Schema<?> schema) {
        return isOpenApi31SchemaTree(schema, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    @SuppressWarnings("unchecked")
    private static boolean isOpenApi31SchemaTree(Schema<?> schema, Set<Schema<?>> visited) {
        if (schema == null || !visited.add(schema)) {
            return false;
        }
        if (schema.getSpecVersion() == SpecVersion.V31 || schema instanceof JsonSchema) {
            return true;
        }
        if (isOpenApi31SchemaTree(schema.getItems(), visited)) {
            return true;
        }
        if (schema.getProperties() != null) {
            for (Object prop : schema.getProperties().values()) {
                if (prop instanceof Schema<?> propSchema && isOpenApi31SchemaTree(propSchema, visited)) {
                    return true;
                }
            }
        }
        for (Schema<?> composed : getComposedSchemas(schema)) {
            if (isOpenApi31SchemaTree(composed, visited)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the simple reference names of any {@code $ref} schemas inside {@code schema.getAllOf()}.
     */
    public static Set<String> findAllOfParents(Schema<?> schema) {
        if (schema == null || schema.getAllOf() == null) {
            return Set.of();
        }
        Set<String> parents = new LinkedHashSet<>();
        for (Object item : schema.getAllOf()) {
            if (item instanceof Schema<?> allOfSchema && allOfSchema.get$ref() != null) {
                String parentSimple = getSimpleRef(allOfSchema.get$ref());
                if (parentSimple != null) {
                    parents.add(parentSimple);
                }
            }
        }
        return parents;
    }

    /**
     * Builds a map from each {@code allOf} parent schema name to the set of concrete child schema names that extend it.
     */
    @SuppressWarnings("rawtypes")
    public static Map<String, Set<String>> findDirectAllOfChildrenByParent(Map<String, Schema> schemaMap) {
        if (schemaMap == null || schemaMap.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> directChildrenByParent = new LinkedHashMap<>();
        schemaMap.forEach((name, schema) -> {
            if (name == null || schema == null) {
                return;
            }
            String childSimple = getSimpleRef(name);
            if (!isNotGeneratedPattern(childSimple) || isOriginalSchemaSnapshot(childSimple)) {
                return;
            }
            for (String parentSimple : findAllOfParents(schema)) {
                if (!parentSimple.equals(childSimple)) {
                    directChildrenByParent.computeIfAbsent(parentSimple, _ -> new LinkedHashSet<>()).add(childSimple);
                }
            }
        });
        return directChildrenByParent;
    }

    /**
     * Checks whether the given schema name is a snapshot of a composed schema stored by CATS during payload generation
     * (i.e. {@code <name>Original}), rather than a schema defined in the contract.
     */
    private static boolean isOriginalSchemaSnapshot(String schemaName) {
        return schemaName.length() > ORIGINAL_SCHEMA_SUFFIX.length() && schemaName.endsWith(ORIGINAL_SCHEMA_SUFFIX);
    }

    @SuppressWarnings("rawtypes")
    public static Map<String, Set<String>> findAllOfChildrenByParent(Map<String, Schema> schemaMap) {
        Map<String, Set<String>> directChildrenByParent = findDirectAllOfChildrenByParent(schemaMap);
        if (directChildrenByParent.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> transitiveChildrenByParent = new LinkedHashMap<>();
        for (String parent : directChildrenByParent.keySet()) {
            Set<String> descendants = new LinkedHashSet<>();
            collectTransitiveDescendants(parent, directChildrenByParent, descendants);
            descendants.remove(parent);
            if (!descendants.isEmpty()) {
                transitiveChildrenByParent.put(parent, descendants);
            }
        }
        return transitiveChildrenByParent;
    }

    private static void collectTransitiveDescendants(String current, Map<String, Set<String>> directChildrenByParent,
                                                     Set<String> visited) {
        Set<String> direct = directChildrenByParent.get(current);
        if (direct == null) {
            return;
        }
        for (String child : direct) {
            if (visited.add(child)) {
                collectTransitiveDescendants(child, directChildrenByParent, visited);
            }
        }
    }

    /**
     * Finds the discriminator whose mapping lists the possible types of an object declared with the given schema. A schema
     * composed through {@code allOf} might declare the mapping in one of its inline elements, and might repeat a mapping that also
     * lists its siblings, so only the mapped schemas inheriting from it are kept.
     *
     * @param schema      the resolved schema
     * @param schemaName  the name under which the schema is declared, or {@code null} for inline schemas
     * @param refResolver resolves a {@code $ref} to its schema
     * @return the discriminator with a non-empty mapping, if the schema is a polymorphic base
     */
    public static Optional<Discriminator> findMappedDiscriminator(Schema<?> schema, String schemaName, Function<String, Schema> refResolver) {
        if (schema == null || hasOneOf(schema) || hasAnyOf(schema)) {
            return Optional.empty();
        }
        if (!isComposedSchema(schema)) {
            return Optional.ofNullable(schema.getDiscriminator()).filter(CatsModelUtils::hasMapping);
        }
        return Stream.concat(Stream.of(schema), Optional.ofNullable(schema.getAllOf()).orElse(List.of()).stream())
                .filter(part -> part != null && part.get$ref() == null)
                .map(Schema::getDiscriminator)
                .filter(CatsModelUtils::hasMapping)
                .map(discriminator -> keepDescendants(discriminator, schemaName, refResolver))
                .filter(CatsModelUtils::hasMapping)
                .findFirst();
    }

    /**
     * Checks whether a declared schema only gives another name to a schema from a discriminator hierarchy: it adds nothing to the
     * single schema it references and no inherited mapping lists it as a subtype.
     *
     * @param schema      the resolved schema
     * @param schemaName  the name under which the schema is declared
     * @param refResolver resolves a {@code $ref} to its schema
     * @return true if the schema stands for the schema it references
     */
    public static boolean isUnmappedAlias(Schema<?> schema, String schemaName, Function<String, Schema> refResolver) {
        if (schema == null || schema.getAllOf() == null || schema.getAllOf().size() != 1 || findAllOfParents(schema).isEmpty()
                || !CatsUtil.isEmpty(schema.getProperties())) {
            return false;
        }
        List<Discriminator> mappings = inheritedMappings(schema, refResolver, new HashSet<>()).toList();
        return !mappings.isEmpty() && mappings.stream().noneMatch(discriminator -> mapsSchema(discriminator, schemaName));
    }

    private static Stream<Discriminator> inheritedMappings(Schema<?> schema, Function<String, Schema> refResolver, Set<String> visited) {
        if (schema == null) {
            return Stream.empty();
        }
        Stream<Discriminator> declared = Optional.ofNullable(schema.getDiscriminator()).filter(CatsModelUtils::hasMapping).stream();
        Stream<Discriminator> inherited = Optional.ofNullable(schema.getAllOf()).orElse(List.of()).stream()
                .filter(part -> part != null && (part.get$ref() == null || visited.add(part.get$ref())))
                .flatMap(part -> inheritedMappings(part.get$ref() == null ? part : refResolver.apply(part.get$ref()), refResolver, visited));
        return Stream.concat(declared, inherited);
    }

    private static boolean mapsSchema(Discriminator discriminator, String schemaName) {
        return discriminator.getMapping().values().stream().map(CatsModelUtils::getSimpleRef).anyMatch(name -> Objects.equals(name, schemaName));
    }

    private static boolean hasMapping(Discriminator discriminator) {
        return discriminator != null && !CatsUtil.isEmpty(discriminator.getMapping());
    }

    private static Discriminator keepDescendants(Discriminator discriminator, String parentName, Function<String, Schema> refResolver) {
        Map<String, String> descendants = new LinkedHashMap<>(discriminator.getMapping());
        descendants.values().removeIf(mappedRef -> !inheritsFrom(mappedRef, parentName, refResolver, new HashSet<>()));
        if (!descendants.isEmpty()) {
            discriminator.getMapping().entrySet().stream()
                    .filter(entry -> Objects.equals(getSimpleRef(entry.getValue()), parentName))
                    .forEach(entry -> descendants.put(entry.getKey(), entry.getValue()));
        }
        return new Discriminator().propertyName(discriminator.getPropertyName()).mapping(descendants);
    }

    private static boolean inheritsFrom(String reference, String parentName, Function<String, Schema> refResolver, Set<String> visited) {
        if (reference == null || parentName == null || !visited.add(getSimpleRef(reference))) {
            return false;
        }
        Set<String> parents = findAllOfParents(refResolver.apply(reference));
        return parents.contains(parentName)
                || parents.stream().anyMatch(parent -> inheritsFrom(parent, parentName, refResolver, visited));
    }

    /**
     * Filters out polymorphic base {@code $ref} schemas from a {@code oneOf}/{@code anyOf} list when their
     * {@code allOf} child schemas are present in the same composition.
     */
    @SuppressWarnings("rawtypes")
    public static List<Schema> filterPolymorphicBaseSchemas(List<Schema> schemas, Function<String, Schema> refResolver) {
        if (schemas == null || schemas.size() <= 1) {
            return schemas;
        }
        Set<String> allOfParentRefs = new HashSet<>();
        for (Schema<?> subSchema : schemas) {
            Schema<?> resolved = subSchema.get$ref() != null ? refResolver.apply(subSchema.get$ref()) : subSchema;
            allOfParentRefs.addAll(findAllOfParents(resolved));
        }
        if (allOfParentRefs.isEmpty()) {
            return schemas;
        }
        List<Schema> filtered = schemas.stream()
                .filter(subSchema -> subSchema.get$ref() == null
                        || !allOfParentRefs.contains(getSimpleRef(subSchema.get$ref())))
                .toList();
        return filtered.isEmpty() ? schemas : filtered;
    }

    /**
     * Checks whether at least one {@link SecurityRequirement} in {@code requirements} is non-empty.
     *
     * @param requirements the security requirement list (may be {@code null})
     * @return {@code true} when at least one requirement declares a scheme name
     */
    public static boolean hasNonEmptySecurityRequirement(List<SecurityRequirement> requirements) {
        return requirements != null && requirements.stream().anyMatch(req -> req != null && !req.isEmpty());
    }

    /**
     * Checks whether {@code openAPI} defines at least one security scheme in {@code components.securitySchemes}.
     *
     * @param openAPI the OpenAPI model (may be {@code null})
     * @return {@code true} when {@code components.securitySchemes} is non-empty
     */
    public static boolean hasSecuritySchemes(OpenAPI openAPI) {
        return openAPI != null
                && openAPI.getComponents() != null
                && !CatsUtil.isEmpty(openAPI.getComponents().getSecuritySchemes());
    }

    /**
     * Checks whether {@code operation} explicitly opts out of authentication via {@code security: []}
     * (operation-level {@code security} is present and every requirement entry is empty).
     *
     * @param operation the OpenAPI operation (may be {@code null})
     * @return {@code true} when the operation explicitly declares empty security requirements
     */
    public static boolean isExplicitlyPublic(Operation operation) {
        return operation != null
                && operation.getSecurity() != null
                && !hasNonEmptySecurityRequirement(operation.getSecurity());
    }

    /**
     * Checks whether the declared response code keys include {@code 401} or the {@code 4XX} range.
     *
     * @param responseCodes the declared response status keys (may be {@code null})
     * @return {@code true} when {@code 401} or {@code 4XX} is declared
     */
    public static boolean declares401(Set<String> responseCodes) {
        return responseCodes != null && responseCodes.stream()
                .anyMatch(code -> "401".equals(code) || "4XX".equalsIgnoreCase(code));
    }
}
