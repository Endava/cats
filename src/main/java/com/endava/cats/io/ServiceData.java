package com.endava.cats.io;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.util.MultipartMutation;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.QueryParamAliases;
import com.endava.cats.model.QueryParameterSerialization;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.ContentTypeUtils;
import io.swagger.v3.oas.models.media.Schema;
import lombok.Builder;
import lombok.Getter;
import lombok.Singular;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * DTO holding all data needed to do a call to a service.
 */
@Builder
@Getter
public class ServiceData {
    private static final BigDecimal INT32_MIN = BigDecimal.valueOf(Integer.MIN_VALUE);
    private static final BigDecimal INT32_MAX = BigDecimal.valueOf(Integer.MAX_VALUE);
    private static final BigDecimal INT64_MIN = BigDecimal.valueOf(Long.MIN_VALUE);
    private static final BigDecimal INT64_MAX = BigDecimal.valueOf(Long.MAX_VALUE);
    private static final Pattern TIME_PATTERN = Pattern.compile(
            "^([01]\\d|2[0-3]):[0-5]\\d:([0-5]\\d|60)(\\.\\d+)?([zZ]|[+-]([01]\\d|2[0-3]):[0-5]\\d)?$");
    private static final Pattern DURATION_PATTERN = Pattern.compile(
            "^P(?=\\d|T\\d)(?:\\d+Y)?(?:\\d+M)?(?:\\d+W)?(?:\\d+D)?(?:T(?=\\d)(?:\\d+H)?(?:\\d+M)?(?:\\d+(?:\\.\\d+)?S)?)?$");

    /**
     * Explicit builder type kept visible to Javadoc and other source-level API tools.
     * Lombok augments this class with the generated builder fields and methods.
     */
    public static class ServiceDataBuilder {
        private ServiceDataBuilder() {
        }
    }

    private final String contractPath;
    private final String relativePath;
    /** Optional raw HTTP request-target written verbatim on the wire, bypassing URL normalization. */
    private final String rawRequestTarget;
    private final Collection<CatsHeader> headers;
    private final String payload;
    /** The generated payload before a fuzzer applied mutations. */
    private final String originalPayload;
    private final HttpMethod httpMethod;
    private final String contentType;
    private final String acceptHeader;
    private final String pathParamsPayload;
    @Builder.Default
    private final boolean replaceRefData = true;
    @Builder.Default
    private final boolean replaceUrlParams = true;
    @Builder.Default
    private final boolean validJson = true;
    /**
     * Set to true if headers supplied by the user will be added or false otherwise.
     * There are Fuzzers which needs this level of control.
     */
    @Builder.Default
    private final boolean addUserHeaders = true;
    /**
     * Header names (case-insensitive) explicitly set or omitted by a flow/step that must not
     * be overwritten or re-added by lower-precedence {@code --headers} / {@code -H} defaults.
     */
    @Builder.Default
    private final Set<String> protectedHeaders = Set.of();
    /**
     * Any header that will get removed before sending the request to the service.
     */
    @Builder.Default
    private final Set<String> skippedHeaders = new HashSet<>();
    /** Field names used by response-error validation. */
    @Singular
    private final Set<String> responseValidationFields;
    @Singular
    private final Set<RequestTarget> mutationTargets;
    @Builder.Default
    private final Set<String> pathParams = new HashSet<>();
    @Builder.Default
    private final Set<String> queryParams = new HashSet<>();
    @Builder.Default
    private final Map<String, String> queryParamAliases = Map.of();
    @Builder.Default
    private final Map<String, QueryParameterSerialization> queryParameterSerializations = Map.of();
    @Builder.Default
    private final Map<String, Set<String>> enumValuesByField = Map.of();
    @Builder.Default
    private final Set<String> discriminatorFields = Set.of();
    private final Schema<?> reqSchema;
    private final Schema<?> requestBodySchema;
    @Builder.Default
    private final Map<String, Schema> schemaMap = Map.of();
    @Builder.Default
    private final Map<String, Schema> requestPropertyTypes = Map.of();
    @Builder.Default
    private final Map<String, Schema> parameterPropertyTypes = Map.of();
    /** Variables supplied by a custom fuzzer for resolving dynamic request values. */
    @Builder.Default
    private final Map<String, String> dynamicVariables = Map.of();
    /** Changes the encoded multipart body right before it is sent. */
    private final MultipartMutation multipartMutation;
    /** Set when the test explicitly expects an HTTP 429 response and must not retry on rate limiting. */
    @Builder.Default
    private final boolean expectsRateLimit = false;
    /** Set when the OpenAPI operation documents only 3xx redirect responses (no 2xx), so redirects are never auto-followed. */
    @Builder.Default
    private final boolean redirectOnlyOperation = false;
    /** Explicit override for whether the operation sends a request body (supports body-carrying GET/DELETE and body-less POST/PUT/PATCH). */
    private final Boolean sendsRequestBody;
    /** Optional WFC auth identity name to use for this call instead of the primary identity. */
    private final String identity;

    public boolean isSendsRequestBody() {
        return Boolean.TRUE.equals(sendsRequestBody);
    }

    public boolean hasRequestBody() {
        return hasRequestBody(this);
    }

    public static boolean hasRequestBody(ServiceData data) {
        if (data == null) {
            return false;
        }
        if (data.sendsRequestBody != null) {
            return data.sendsRequestBody;
        }
        HttpMethod currentMethod = data.getHttpMethod();
        return currentMethod != null && HttpMethod.requiresBody(currentMethod);
    }

    /**
     * Creates a service-call builder populated with the operation metadata shared by all executors.
     * Executors only need to override the request parts they deliberately change.
     *
     * @param data generated operation and payload data
     * @return a builder initialized with the common service-call data
     */
    public static ServiceDataBuilder from(FuzzingData data) {
        return builder()
                .relativePath(data.getPath())
                .contractPath(data.getContractPath())
                .headers(data.getHeaders())
                .payload(data.getPayload())
                .originalPayload(data.getPayload())
                .queryParams(data.getQueryParams())
                .queryParamAliases(data.getQueryParamAliases() == null ? Map.of() : data.getQueryParamAliases())
                .queryParameterSerializations(data.getQueryParameterSerializations())
                .enumValuesByField(extractEnumValuesByField(data))
                .discriminatorFields(extractDiscriminatorFields(data))
                .reqSchema(data.getReqSchema())
                .requestBodySchema(data.getRequestBodySchema())
                .schemaMap(data.getSchemaMap() == null ? Map.of() : data.getSchemaMap())
                .requestPropertyTypes(data.getRequestPropertyTypes() == null ? Map.of() : data.getRequestPropertyTypes())
                .parameterPropertyTypes(data.getParameterPropertyTypes() == null ? Map.of() : data.getParameterPropertyTypes())
                .httpMethod(data.getMethod())
                .sendsRequestBody(FuzzingData.sendsRequestBody(data))
                .redirectOnlyOperation(data.isRedirectOnlyOperation())
                .contentType(data.getFirstRequestContentType())
                .acceptHeader(resolveAcceptHeader(data))
                .pathParamsPayload(data.getPathParamsPayload());
    }

    private static Map<String, Set<String>> extractEnumValuesByField(FuzzingData data) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        collectEnumValuesFromMap(data.getRequestPropertyTypes(), data.getSchemaMap(), result);
        return result.isEmpty() ? Map.of() : Map.copyOf(result);
    }

    private static void collectEnumValuesFromMap(Map<String, Schema> propertyTypes, Map<String, Schema> schemas,
                                                 Map<String, Set<String>> result) {
        if (propertyTypes == null || propertyTypes.isEmpty()) {
            return;
        }
        propertyTypes.forEach((field, rawSchema) -> {
            Schema<?> leaf = resolveLeafSchema(rawSchema, schemas);
            if (field == null || leaf == null) {
                return;
            }
            Set<String> allowed = extractAllowedValues(leaf);
            if (!allowed.isEmpty()) {
                result.put(field, Set.copyOf(allowed));
            }
        });
    }

    private static Set<String> extractAllowedValues(Schema<?> schema) {
        Set<String> allowed = new LinkedHashSet<>();
        if (schema.getConst() != null) {
            allowed.add(String.valueOf(schema.getConst()));
        }
        if (schema.getEnum() != null) {
            for (Object item : schema.getEnum()) {
                if (item != null) {
                    allowed.add(String.valueOf(item));
                }
            }
        }
        return allowed;
    }

    static Schema<?> resolveLeafSchema(Schema<?> rawSchema, Map<String, Schema> schemas) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(rawSchema, schemas);
        if (resolved != null && CatsModelUtils.isArraySchema(resolved) && resolved.getItems() != null) {
            return CatsModelUtils.resolveSchema(resolved.getItems(), schemas);
        }
        return resolved;
    }

    Schema<?> lookupFieldSchema(String fieldPath, RequestTarget.Location location) {
        if (fieldPath == null) {
            return null;
        }
        if ((location == RequestTarget.Location.PATH || location == RequestTarget.Location.QUERY)
                && parameterPropertyTypes != null && parameterPropertyTypes.containsKey(fieldPath)) {
            return parameterPropertyTypes.get(fieldPath);
        }
        if (requestPropertyTypes != null && requestPropertyTypes.containsKey(fieldPath)) {
            return requestPropertyTypes.get(fieldPath);
        }
        Schema<?> parameterSchema = parameterPropertyTypes != null ? parameterPropertyTypes.get(fieldPath) : null;
        if (parameterSchema != null) {
            return parameterSchema;
        }
        Schema<?> mapValueSchema = lookupMapValueSchema(fieldPath, location);
        return mapValueSchema != null ? mapValueSchema : lookupInRootSchema(fieldPath, location);
    }

    private Schema<?> lookupInRootSchema(String fieldPath, RequestTarget.Location location) {
        Schema<?> root = rootSchemaFor(location);
        if (root == null) {
            return null;
        }
        Schema<?> current = root;
        for (String segment : fieldPath.split("#")) {
            if (segment.isEmpty()) {
                return null;
            }
            current = findPropertySchema(current, segment, identitySet());
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private Schema<?> rootSchemaFor(RequestTarget.Location location) {
        if (location == RequestTarget.Location.BODY) {
            return requestBodySchema != null ? requestBodySchema : reqSchema;
        }
        return hasRequestBody() ? null : reqSchema;
    }

    private Schema<?> findPropertySchema(Schema<?> schema, String propertyName, Set<Schema<?>> visited) {
        Schema<?> resolved = unwrapArrayItems(CatsModelUtils.resolveSchema(schema, schemaMap));
        if (resolved == null || !visited.add(resolved)) {
            return null;
        }
        if (resolved.getProperties() != null && resolved.getProperties().containsKey(propertyName)) {
            return resolved.getProperties().get(propertyName);
        }
        Schema<?> fromAllOf = findPropertyInAllOf(resolved.getAllOf(), propertyName, visited);
        if (fromAllOf != null) {
            return fromAllOf;
        }
        Schema<?> fromUnion = findUniquePropertyInUnion(resolved, propertyName, visited);
        return fromUnion != null ? fromUnion : additionalPropertiesSchema(resolved);
    }

    private Schema<?> unwrapArrayItems(Schema<?> schema) {
        Schema<?> current = schema;
        Set<Schema<?>> seen = identitySet();
        while (current != null && seen.add(current) && CatsModelUtils.isArraySchema(current) && current.getItems() != null) {
            current = CatsModelUtils.resolveSchema(current.getItems(), schemaMap);
        }
        return current;
    }

    private Schema<?> findPropertyInAllOf(List<Schema> branches, String propertyName, Set<Schema<?>> visited) {
        if (branches == null || branches.isEmpty()) {
            return null;
        }
        return branches.stream()
                .map(branch -> findPropertySchema(branch, propertyName, visited))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    private Schema<?> findUniquePropertyInUnion(Schema<?> schema, String propertyName, Set<Schema<?>> visited) {
        List<Schema> branches = schema.getOneOf() != null && !schema.getOneOf().isEmpty()
                ? schema.getOneOf() : schema.getAnyOf();
        if (branches == null || branches.isEmpty()) {
            return null;
        }
        Set<Schema<?>> uniqueMatches = identitySet();
        branches.stream()
                .<Schema<?>>map(branch -> findPropertySchema(branch, propertyName, visited))
                .filter(Objects::nonNull)
                .forEach(uniqueMatches::add);
        return uniqueMatches.size() == 1 ? uniqueMatches.iterator().next() : null;
    }

    /**
     * Map entries are recorded once under a synthetic name, while runtime targets use the actual entry key
     * (e.g. {@code jobParams#key}). When the parent is a map and the key is not a declared property,
     * the entry is constrained by the map's {@code additionalProperties} schema.
     */
    private Schema<?> lookupMapValueSchema(String fieldPath, RequestTarget.Location location) {
        int separator = fieldPath.lastIndexOf('#');
        if (separator <= 0) {
            return null;
        }
        Schema<?> parent = lookupFieldSchema(fieldPath.substring(0, separator), location);
        String key = fieldPath.substring(separator + 1);
        if (parent == null || findInAllOfChain(parent, schema -> mayDeclareKey(schema, key), identitySet()) != null) {
            return null;
        }
        return findInAllOfChain(parent, ServiceData::additionalPropertiesSchema, identitySet());
    }

    private <T> T findInAllOfChain(Schema<?> schema, Function<Schema<?>, T> extractor, Set<Schema<?>> visited) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(schema, schemaMap);
        if (resolved == null || !visited.add(resolved)) {
            return null;
        }
        T found = extractor.apply(resolved);
        if (found != null || resolved.getAllOf() == null) {
            return found;
        }
        return resolved.getAllOf().stream()
                .map(branch -> findInAllOfChain(branch, extractor, visited))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    private static Set<Schema<?>> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static Boolean mayDeclareKey(Schema<?> schema, String key) {
        boolean declared = (schema.getProperties() != null && schema.getProperties().containsKey(key))
                || (schema.getPatternProperties() != null && !schema.getPatternProperties().isEmpty());
        return declared ? Boolean.TRUE : null;
    }

    private static Schema<?> additionalPropertiesSchema(Schema<?> schema) {
        return schema.getAdditionalProperties() instanceof Schema<?> valueSchema && valueSchema.getBooleanSchemaValue() == null
                ? valueSchema : null;
    }

    public boolean isUniqueItemsArrayField(String fieldPath, RequestTarget.Location location) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(lookupFieldSchema(fieldPath, location), schemaMap);
        return resolved != null && CatsModelUtils.isArraySchema(resolved) && Boolean.TRUE.equals(resolved.getUniqueItems());
    }

    /**
     * Checks if the contract declares a field as base64 text.
     *
     * @param fieldPath field path or parameter name
     * @param location  request location
     * @return true if the declared format is {@code byte}
     */
    public boolean isBase64Field(String fieldPath, RequestTarget.Location location) {
        Schema<?> leaf = resolveLeafSchema(lookupFieldSchema(fieldPath, location), schemaMap);
        return leaf != null && "byte".equalsIgnoreCase(leaf.getFormat());
    }

    public boolean isAllowedEnumValue(String fieldPath, Object candidateValue) {
        if (enumValuesByField == null || enumValuesByField.isEmpty() || candidateValue == null) {
            return true;
        }
        Set<String> allowed = enumValuesByField.get(fieldPath);
        return allowed == null || allowed.isEmpty() || allowed.contains(String.valueOf(candidateValue));
    }

    public boolean isAllowedFieldValue(String fieldPath, Object candidateValue) {
        return isAllowedFieldValue(fieldPath, RequestTarget.Location.BODY, candidateValue);
    }

    public boolean isAllowedFieldValue(String fieldPath, RequestTarget.Location location, Object candidateValue) {
        return allowedFieldValues(fieldPath, location).test(candidateValue);
    }

    /**
     * Checks several values of the same field while looking up its schema only once.
     *
     * @param fieldPath field path or parameter name
     * @param location  request location
     * @return a check accepting the values allowed by the contract, and {@code null}
     */
    public Predicate<Object> allowedFieldValues(String fieldPath, RequestTarget.Location location) {
        if (fieldPath == null) {
            return _ -> true;
        }
        Schema<?> rawFieldSchema = lookupFieldSchema(fieldPath, location);
        Schema<?> resolvedContainer = CatsModelUtils.resolveSchema(rawFieldSchema, schemaMap);
        if (hasArrayLevelEnumOrConst(resolvedContainer)) {
            return Objects::isNull;
        }
        Schema<?> leaf = resolveLeafSchema(rawFieldSchema, schemaMap);
        if (leaf == null) {
            return candidateValue -> isAllowedEnumValue(fieldPath, candidateValue);
        }
        Set<String> allowed = extractAllowedValues(leaf);
        return candidateValue -> candidateValue == null || isAllowedBySchema(leaf, allowed, candidateValue);
    }

    private static boolean hasArrayLevelEnumOrConst(Schema<?> schema) {
        return schema != null && CatsModelUtils.isArraySchema(schema)
                && (schema.getConst() != null || (schema.getEnum() != null && !schema.getEnum().isEmpty()));
    }

    private static boolean isAllowedBySchema(Schema<?> leaf, Set<String> allowed, Object candidateValue) {
        String candidateStr = String.valueOf(candidateValue);
        if (!allowed.isEmpty() && !allowed.contains(candidateStr)) {
            return false;
        }
        return matchesSchemaPrimitiveType(leaf, candidateValue, candidateStr)
                && matchesLengthAndPattern(leaf, candidateStr)
                && matchesNumericBounds(leaf, candidateStr)
                && CatsModelUtils.isValueMatchingSchemaFormat(leaf, candidateStr)
                && matchesExtendedRuntimeFormat(leaf.getFormat(), candidateStr);
    }

    private static boolean matchesLengthAndPattern(Schema<?> leaf, String candidateStr) {
        if (leaf.getMinLength() != null && candidateStr.length() < leaf.getMinLength()) {
            return false;
        }
        if (leaf.getMaxLength() != null && candidateStr.length() > leaf.getMaxLength()) {
            return false;
        }
        if (StringUtils.isNotBlank(leaf.getPattern())) {
            try {
                return candidateStr.matches(leaf.getPattern());
            } catch (RuntimeException _) {
                // ignore non-Java regex syntax
            }
        }
        return true;
    }

    private static boolean matchesNumericBounds(Schema<?> leaf, String candidateStr) {
        if (!CatsModelUtils.isIntegerSchema(leaf) && !CatsModelUtils.isNumberSchema(leaf)) {
            return true;
        }
        try {
            BigDecimal candidate = new BigDecimal(candidateStr.trim());
            return isOrdered(leaf.getMinimum(), candidate, leaf.getExclusiveMinimum())
                    && isOrdered(leaf.getExclusiveMinimumValue(), candidate, true)
                    && isOrdered(candidate, leaf.getMaximum(), leaf.getExclusiveMaximum())
                    && isOrdered(candidate, leaf.getExclusiveMaximumValue(), true);
        } catch (NumberFormatException _) {
            return true;
        }
    }

    private static boolean isOrdered(BigDecimal lower, BigDecimal upper, Boolean exclusive) {
        if (lower == null || upper == null) {
            return true;
        }
        int order = lower.compareTo(upper);
        return order < 0 || (order == 0 && !Boolean.TRUE.equals(exclusive));
    }

    private static boolean matchesSchemaPrimitiveType(Schema<?> leaf, Object candidateValue, String candidateStr) {
        boolean isString = CatsModelUtils.isStringSchema(leaf);
        boolean isInteger = CatsModelUtils.isIntegerSchema(leaf);
        boolean isNumber = CatsModelUtils.isNumberSchema(leaf);
        boolean isBoolean = CatsModelUtils.isBooleanSchema(leaf);
        if (!isString && !isInteger && !isNumber && !isBoolean) {
            return true;
        }
        return isString
                || (isInteger && isIntegerValue(candidateValue, candidateStr))
                || (isNumber && isNumericValue(candidateValue, candidateStr))
                || (isBoolean && isBooleanValue(candidateValue, candidateStr));
    }

    private static boolean isIntegerValue(Object candidateValue, String candidateStr) {
        if (candidateValue instanceof Byte || candidateValue instanceof Short
                || candidateValue instanceof Integer || candidateValue instanceof Long
                || candidateValue instanceof BigInteger) {
            return true;
        }
        if (candidateValue instanceof Boolean) {
            return false;
        }
        String trimmed = candidateStr.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            return false;
        }
        try {
            return new BigDecimal(trimmed).stripTrailingZeros().scale() <= 0;
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private static boolean isNumericValue(Object candidateValue, String candidateStr) {
        if (candidateValue instanceof Double d) {
            return Double.isFinite(d);
        }
        if (candidateValue instanceof Float f) {
            return Float.isFinite(f);
        }
        if (candidateValue instanceof Number) {
            return true;
        }
        if (candidateValue instanceof Boolean) {
            return false;
        }
        String trimmed = candidateStr.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            return false;
        }
        try {
            new BigDecimal(trimmed);
            return true;
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private static boolean isBooleanValue(Object candidateValue, String candidateStr) {
        if (candidateValue instanceof Boolean) {
            return true;
        }
        String trimmed = candidateStr.trim();
        return "true".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed);
    }

    public static boolean isValidRuntimeFormat(String format, String value) {
        if (StringUtils.isBlank(format) || value == null) {
            return true;
        }
        return CatsModelUtils.isValueMatchingSchemaFormat(new Schema<>().format(format), value)
                && matchesExtendedRuntimeFormat(format, value);
    }

    private static boolean matchesExtendedRuntimeFormat(String format, String value) {
        if (format == null) {
            return true;
        }
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "email", "idn-email" -> isPlausibleEmail(value);
            case "byte" -> isValidBase64(value);
            case "uri", "url" -> isValidUri(value);
            case "int32" -> isIntegerInRange(value, INT32_MIN, INT32_MAX);
            case "int64" -> isIntegerInRange(value, INT64_MIN, INT64_MAX);
            case "float" -> isFiniteFloat(value);
            case "double" -> isFiniteDouble(value);
            case "time" -> isValidTime(value);
            case "duration" -> isValidDuration(value);
            default -> true;
        };
    }

    private static boolean isIntegerInRange(String value, BigDecimal min, BigDecimal max) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.length() > 64) {
            return false;
        }
        try {
            BigDecimal candidate = new BigDecimal(trimmed);
            return candidate.stripTrailingZeros().scale() <= 0
                    && candidate.compareTo(min) >= 0 && candidate.compareTo(max) <= 0;
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private static boolean isFiniteFloat(String value) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        try {
            return Float.isFinite(Float.parseFloat(value.trim()));
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private static boolean isFiniteDouble(String value) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        try {
            return Double.isFinite(Double.parseDouble(value.trim()));
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private static boolean isValidTime(String value) {
        return value != null && TIME_PATTERN.matcher(value).matches();
    }

    private static boolean isValidDuration(String value) {
        return value != null && DURATION_PATTERN.matcher(value).matches();
    }

    private static boolean isValidUri(String value) {
        if (StringUtils.isBlank(value) || value.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        try {
            return URI.create(value).getScheme() != null;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static boolean isPlausibleEmail(String value) {
        if (StringUtils.isBlank(value) || value.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        int at = value.indexOf('@');
        if (at <= 0 || at != value.lastIndexOf('@') || at >= value.length() - 3) {
            return false;
        }
        String domain = value.substring(at + 1);
        int dot = domain.lastIndexOf('.');
        return dot > 0 && dot < domain.length() - 1;
    }

    private static boolean isValidBase64(String value) {
        if (value == null || value.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        try {
            Base64.getDecoder().decode(value);
            return true;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    public boolean isDiscriminatorOrConstantField(String fieldPath, String fieldName) {
        if (enumValuesByField != null) {
            Set<String> allowed = enumValuesByField.get(fieldPath);
            if (allowed != null && allowed.size() == 1) {
                return true;
            }
        }
        if (discriminatorFields == null || discriminatorFields.isEmpty()) {
            return false;
        }
        return (fieldPath != null && discriminatorFields.contains(fieldPath.toLowerCase(Locale.ROOT)))
                || (fieldName != null && discriminatorFields.contains(fieldName.toLowerCase(Locale.ROOT)));
    }

    private static Set<String> extractDiscriminatorFields(FuzzingData data) {
        Set<String> discriminators = new LinkedHashSet<>();
        addDiscriminatorFromSchema(data.getReqSchema(), discriminators);
        if (data.getRequestPropertyTypes() != null) {
            data.getRequestPropertyTypes().values().forEach(schema -> addDiscriminatorFromSchema(schema, discriminators));
        }
        if (data.getSchemaMap() != null) {
            data.getSchemaMap().values().forEach(schema -> addDiscriminatorFromSchema(schema, discriminators));
        }
        return discriminators.isEmpty() ? Set.of() : Set.copyOf(discriminators);
    }

    private static void addDiscriminatorFromSchema(Schema<?> schema, Set<String> discriminators) {
        if (schema != null && schema.getDiscriminator() != null
                && schema.getDiscriminator().getPropertyName() != null
                && !schema.getDiscriminator().getPropertyName().isBlank()) {
            discriminators.add(schema.getDiscriminator().getPropertyName().trim().toLowerCase(Locale.ROOT));
        }
    }

    private static String resolveAcceptHeader(FuzzingData data) {
        return ContentTypeUtils.resolveAcceptHeader(data.getResponseContentTypes());
    }

    public PayloadFormat getPayloadFormat() {
        return PayloadFormat.from(contentType);
    }

    /**
     * Returns the request parts explicitly marked as mutated by the executor.
     *
     * @return all mutation targets in deterministic order
     */
    public List<RequestTarget> getAllMutationTargets() {
        return mutationTargets.stream()
                .sorted(RequestTarget.ordering())
                .toList();
    }

    public boolean isQueryParamPayloadKey(String key) {
        return QueryParamAliases.isQueryParamKey(this.queryParams, this.queryParamAliases, key);
    }

    public boolean isAliasedQueryParam(String field) {
        return QueryParamAliases.isAliasedKey(this.queryParamAliases, field);
    }

    public boolean hasCollidingQueryParam(String wireName) {
        return QueryParamAliases.hasCollidingWireName(this.queryParamAliases, wireName);
    }

    public String queryParamWireName(String field) {
        return QueryParamAliases.toWireName(this.queryParamAliases, field);
    }

    public String queryParamPayloadKey(String wireName) {
        return QueryParamAliases.toPayloadKey(this.queryParamAliases, wireName);
    }

    /**
     * Checks whether a field at the supplied request location is deliberately mutated.
     * @param field field path or parameter name
     * @param location request location
     * @return true when correlation or reference data must preserve the mutation
     */
    public boolean isFuzzedField(String field, RequestTarget.Location location) {
        String wireName = location == RequestTarget.Location.QUERY ? queryParamWireName(field) : field;
        return mutationTargets.stream()
                .anyMatch(target -> target.location() == location
                        && (target.name().equalsIgnoreCase(field) || target.name().equalsIgnoreCase(wireName)));
    }

    /**
     * Checks whether a header is deliberately mutated.
     *
     * @param headerName header name
     * @return true when supplied header data must preserve the mutation
     */
    public boolean isFuzzedHeader(String headerName) {
        return mutationTargets.stream().anyMatch(target -> target.location() == RequestTarget.Location.HEADER &&
                        target.name().equalsIgnoreCase(headerName));
    }

    /**
     * Checks whether the request carries any declared mutation metadata.
     *
     * @return true when the request carries mutation metadata
     */
    public boolean hasDeclaredMutation() {
        return !mutationTargets.isEmpty();
    }
}
