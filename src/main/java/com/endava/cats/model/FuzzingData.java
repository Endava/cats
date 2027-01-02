package com.endava.cats.model;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.ContentTypeUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Schema;
import lombok.Builder;
import lombok.Getter;
import lombok.ToString;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Represents data used in the fuzzing process.
 */
@Builder(toBuilder = true)
@Getter
@ToString
public class FuzzingData {
    /**
     * Represents an empty string.
     */
    public static final String EMPTY = "";
    /**
     * Marks a response body that the contract documents without an example, so there is nothing to compare a response with.
     */
    public static final String UNDESCRIBED_BODY = "";
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(FuzzingData.class);
    private final HttpMethod method;
    private final String contractPath;
    private final String path;
    private final Set<CatsHeader> headers;
    @Builder.Default
    private final Set<CatsHeader> cookies = Collections.emptySet();
    private final String payload;
    private final Set<String> responseCodes;
    private final Schema reqSchema;
    /** Schema of the selected request media type, including the container for a root array. */
    private final Schema<?> requestBodySchema;
    private final PathItem pathItem;
    private final Map<String, Schema> schemaMap;
    /** Documented response examples by response code; see {@link #UNDESCRIBED_BODY}. An empty list means no documented body. */
    private final Map<String, List<String>> responses;
    @Builder.Default
    private final Map<String, Map<String, Schema<?>>> responseSchemaDefinitions = Collections.emptyMap();
    private final Map<String, Schema> requestPropertyTypes;
    @Builder.Default
    private final Map<String, Schema> parameterPropertyTypes = Collections.emptyMap();
    private final List<String> requestContentTypes;
    private final String selectedRequestContentType;
    private final Set<String> queryParams;
    @Builder.Default
    private final Map<String, String> queryParamAliases = Collections.emptyMap();
    @Builder.Default
    private final Map<String, QueryParameterSerialization> queryParameterSerializations = Collections.emptyMap();
    private final OpenAPI openApi;
    private final List<String> tags;
    private final String reqSchemaName;
    /*these are cached after the first computation*/
    private Set<String> allFields;
    private Set<String> allFieldsByHttpMethod;
    private Set<Set<String>> allFieldsSetOfSets;
    private List<String> allRequiredFields;
    private Set<CatsField> allFieldsAsCatsFields;
    private Set<String> generatedFieldPrefixes;
    private Set<String> allReadOnlyFields;
    private Set<String> allWriteOnlyFields;
    private String processedPayload;
    private Set<String> targetFields;
    private int selfReferenceDepth;
    private int limitNumberOfFields;
    private String pathParamsPayload;
    private boolean isRequestBodyRequired;
    private Boolean hasRequestBody;
    @Builder.Default
    private final boolean inferredPath = false;
    private final String sourceContractPath;

    public boolean isHasRequestBody() {
        return Boolean.TRUE.equals(hasRequestBody);
    }

    public boolean sendsRequestBody() {
        return sendsRequestBody(this);
    }

    public static boolean sendsRequestBody(FuzzingData data) {
        if (data == null) {
            return false;
        }
        if (data.hasRequestBody != null) {
            return data.hasRequestBody;
        }
        HttpMethod currentMethod = data.getMethod();
        return currentMethod != null && HttpMethod.requiresBody(currentMethod);
    }

    @Builder.Default
    private final Map<String, List<String>> responseContentTypes = Collections.emptyMap();

    @Builder.Default
    private List<String> includeFieldTypes = Collections.emptyList();

    @Builder.Default
    private List<String> skipFieldTypes = Collections.emptyList();

    @Builder.Default
    private List<String> includeFieldFormats = Collections.emptyList();

    @Builder.Default
    private List<String> skipFieldFormats = Collections.emptyList();

    @Builder.Default
    private List<String> skippedFieldsForAllFuzzers = Collections.emptyList();

    @Builder.Default
    private List<String> skippedFuzzersForPath = Collections.emptyList();

    @Builder.Default
    private Set<Object> examples = new HashSet<>();

    @Builder.Default
    private Map<String, Set<String>> responseHeaders = Collections.emptyMap();

    /**
     * Checks if the given field is a query param.
     *
     * @param field the name of the field
     * @return true if field is query param, false otherwise
     */
    public boolean isQueryParam(String field) {
        return QueryParamAliases.isQueryParamKey(this.queryParams, this.queryParamAliases, field);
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
     * Gets the processed payload associated with the fuzzing data.
     * <p>
     * If the processed payload is not already set, it will be generated by removing
     * elements related to read and write operations from the original payload.
     *
     * @return The processed payload.
     */
    public String getPayload() {
        if (processedPayload == null) {
            processedPayload = this.removeReadWrite();
        }

        return processedPayload;
    }

    /**
     * Checks if a fuzzer should be skipped for this path based on operation extensions.
     *
     * @param fuzzerName the name of the fuzzer to check
     * @return true if the fuzzer should be skipped, false otherwise
     */
    public boolean shouldSkipFuzzerForPath(String fuzzerName) {
        return skippedFuzzersForPath.stream()
                .anyMatch(skipped -> fuzzerName.toLowerCase(Locale.ROOT).contains(skipped.toLowerCase(Locale.ROOT)));
    }

    private String removeReadWrite() {
        if (this.sendsRequestBody()) {
            return this.removeReadOnlyFields(this.getAllReadOnlyFields());
        }
        return this.removeReadOnlyFields(this.getAllWriteOnlyFields());
    }

    private String removeReadOnlyFields(Set<String> fieldsToRemove) {
        String result = payload;
        for (String readOnlyField : fieldsToRemove) {
            result = JsonUtils.deleteNode(result, readOnlyField);
        }

        return result;
    }

    private Set<CatsField> getFields(Schema<?> schema, String prefix) {
        return getFields(schema, new FieldScope(prefix, Collections.newSetFromMap(new IdentityHashMap<>()),
                Collections.newSetFromMap(new IdentityHashMap<>()), false), Set.of());
    }

    /**
     * Tracks the schemas already walked for the object found at a {@code #}-separated prefix.
     *
     * @param prefix           the prefix of the object
     * @param visited          schemas whose properties were already collected
     * @param expandedMappings schemas whose discriminator mapping was already expanded
     * @param inherited        whether the current schema is reached through the {@code allOf} of a declared schema, in which
     *                         case its mapped schemas are siblings of the object rather than possible types of it
     */
    private record FieldScope(String prefix, Set<Schema<?>> visited, Set<Schema<?>> expandedMappings, boolean inherited) {
        private FieldScope withInherited(boolean newInherited) {
            return new FieldScope(prefix, visited, expandedMappings, newInherited);
        }
    }

    private Set<CatsField> getFields(Schema<?> schema, FieldScope scope, Set<String> inheritedRequired) {
        String prefix = scope.prefix();
        logger.trace("Getting fields for prefix: {}", prefix);
        if (schema == null || JsonUtils.isCyclicReference(prefix, selfReferenceDepth)) {
            return Collections.emptySet();
        }
        String schemaName = declaredSchemaName(schema);
        if (schema.get$ref() != null) {
            schema = resolveReference(schema.get$ref());
        }
        if (schema == null) {
            return Collections.emptySet();
        }

        Set<CatsField> catsFields = new HashSet<>();
        if (scope.visited().add(schema)) {
            Set<String> effectiveRequired = collectEffectiveRequired(schema, inheritedRequired);
            addPropertyFields(schema, prefix, effectiveRequired, catsFields);
            addComposedSchemaFields(schema, scope.withInherited(scope.inherited() || schemaName != null), effectiveRequired, catsFields);
        }
        addDiscriminatorMappedFields(schema, schemaName, scope, catsFields);

        return catsFields.stream()
                .filter(catsField -> this.getRequestPropertyTypes().get(catsField.getName()) != null)
                .collect(Collectors.toSet());
    }

    private String declaredSchemaName(Schema<?> schema) {
        String reference = schema.get$ref() == null && schema.equals(reqSchema) ? reqSchemaName : schema.get$ref();
        String name = CatsModelUtils.getSimpleRef(reference);
        boolean declared = name != null && CatsModelUtils.isNotGeneratedPattern(name)
                && !CatsModelUtils.isUnmappedAlias(schema.get$ref() == null ? schema : resolveReference(name), name, this::resolveReference);
        return declared ? name : null;
    }

    private Schema resolveReference(String reference) {
        return schemaMap == null ? null : schemaMap.get(CatsModelUtils.getSimpleRef(reference));
    }

    private void addPropertyFields(Schema<?> schema, String prefix, Set<String> effectiveRequired, Set<CatsField> catsFields) {
        if (schema.getProperties() == null) {
            return;
        }
        for (Map.Entry<String, Schema> prop : schema.getProperties().entrySet()) {
            String childPrefix = prefix.isEmpty() ? prop.getKey() : prefix + "#" + prop.getKey();
            Schema<?> propValue = prop.getValue();
            Schema<?> resolvedProp = Optional.ofNullable(CatsModelUtils.resolveSchema(propValue, schemaMap)).orElse(propValue);
            catsFields.add(CatsField.builder()
                    .name(childPrefix)
                    .schema(resolvedProp)
                    .required(effectiveRequired.contains(prop.getKey()))
                    .readOnly(Boolean.TRUE.equals(propValue.getReadOnly()) || Boolean.TRUE.equals(resolvedProp.getReadOnly()))
                    .writeOnly(Boolean.TRUE.equals(propValue.getWriteOnly()) || Boolean.TRUE.equals(resolvedProp.getWriteOnly()))
                    .build());
            if (getGeneratedFieldPrefixes().contains(childPrefix)) {
                catsFields.addAll(this.getFields(propValue, childPrefix));
            }
        }
    }

    /**
     * Only fields present in the generated request are kept, so nested schemas are walked only below the
     * {@code #}-separated prefixes of generated field names.
     */
    private Set<String> getGeneratedFieldPrefixes() {
        if (generatedFieldPrefixes == null) {
            generatedFieldPrefixes = Optional.ofNullable(requestPropertyTypes).orElseGet(Map::of).entrySet().stream()
                    .filter(entry -> entry.getKey() != null && entry.getValue() != null)
                    .flatMap(entry -> fieldPrefixes(entry.getKey()))
                    .collect(Collectors.toUnmodifiableSet());
        }
        return generatedFieldPrefixes;
    }

    private static Stream<String> fieldPrefixes(String fieldName) {
        return IntStream.range(0, fieldName.length())
                .filter(index -> fieldName.charAt(index) == '#')
                .mapToObj(index -> fieldName.substring(0, index));
    }

    private void addComposedSchemaFields(Schema<?> schema, FieldScope scope, Set<String> effectiveRequired, Set<CatsField> catsFields) {
        FieldScope variantScope = scope.withInherited(false);
        if (schema.getAllOf() != null) {
            schema.getAllOf().forEach(item -> catsFields.addAll(this.getFields(item, scope, effectiveRequired)));
        }
        if (schema.getOneOf() != null) {
            schema.getOneOf().forEach(item -> catsFields.addAll(this.getFields(item, variantScope, Set.of())));
        }
        if (schema.getAnyOf() != null) {
            schema.getAnyOf().forEach(item -> catsFields.addAll(this.getFields(item, variantScope, Set.of())));
        }
    }

    private void addDiscriminatorMappedFields(Schema<?> schema, String schemaName, FieldScope scope, Set<CatsField> catsFields) {
        if (scope.inherited() || !scope.expandedMappings().add(schema)) {
            return;
        }
        CatsModelUtils.findMappedDiscriminator(schema, schemaName, this::resolveReference)
                .stream().flatMap(discriminator -> discriminator.getMapping().values().stream())
                .map(mappedRef -> new Schema<>().$ref(mappedRef))
                .forEach(mapped -> catsFields.addAll(this.getFields(mapped, scope, Set.of())));
    }

    @SuppressWarnings("unchecked")
    private Set<String> collectEffectiveRequired(Schema<?> schema, Set<String> inheritedRequired) {
        Set<String> effective = new LinkedHashSet<>(inheritedRequired);
        if (schema.getRequired() != null) {
            effective.addAll(schema.getRequired());
        }
        if (schema.getAllOf() != null) {
            for (Schema<?> sub : schema.getAllOf()) {
                Schema<?> resolved = CatsModelUtils.resolveSchema(sub, schemaMap);
                if (resolved != null && resolved.getRequired() != null) {
                    effective.addAll(resolved.getRequired());
                }
            }
        }
        return effective;
    }

    /**
     * Gets a set containing the names of all read-only fields associated with the fuzzing data.
     * <p>
     * If the set of all read-only fields is not already computed, it will be generated by filtering
     * the CatsFields representing read-only fields and extracting their names.
     *
     * @return A set containing the names of all read-only fields.
     */
    private Set<String> getAllReadOnlyFields() {
        if (allReadOnlyFields == null) {
            allReadOnlyFields = this.getAllFieldsAsCatsFields().stream().filter(CatsField::isReadOnly).map(CatsField::getName).collect(Collectors.toSet());
        }
        return allReadOnlyFields;
    }

    /**
     * Gets a set containing the names of all write-only fields associated with the fuzzing data.
     * <p>
     * If the set of all write-only fields is not already computed, it will be generated by filtering
     * the CatsFields representing write-only fields and extracting their names.
     *
     * @return A set containing the names of all write-only fields.
     */
    private Set<String> getAllWriteOnlyFields() {
        if (allWriteOnlyFields == null) {
            allWriteOnlyFields = this.getAllFieldsAsCatsFields().stream().filter(CatsField::isWriteOnly).map(CatsField::getName).collect(Collectors.toSet());
        }
        return allWriteOnlyFields;
    }

    /**
     * Gets a list containing the names of all required fields associated with the fuzzing data.
     * <p>
     * If the list of all required fields is not already computed, it will be generated by filtering
     * the CatsFields representing required fields and extracting their names.
     *
     * @return A list containing the names of all required fields.
     */
    public List<String> getAllRequiredFields() {
        if (allRequiredFields == null) {
            allRequiredFields = this.getAllFieldsAsCatsFields().stream().filter(CatsField::isRequired).map(CatsField::getName).toList();
        }
        return allRequiredFields;
    }

    /**
     * Gets a set of CatsFields representing all fields associated with the fuzzing data.
     * <p>
     * If the set of all fields is not already computed, it will be generated by obtaining the fields
     * from the specified request schema and filtering them based on inclusion and exclusion criteria.
     *
     * @return A set of CatsFields representing all fields associated with the fuzzing data.
     */
    public Set<CatsField> getAllFieldsAsCatsFields() {
        if (allFieldsAsCatsFields == null) {
            allFieldsAsCatsFields = this.getFields(reqSchema, EMPTY);
            if (!includeFieldTypes.isEmpty()) {
                allFieldsAsCatsFields.removeIf(catsField -> includeFieldTypes.stream().noneMatch(type -> CatsModelUtils.isType(catsField.getSchema(), type)));
            }
            if (!includeFieldFormats.isEmpty()) {
                allFieldsAsCatsFields.removeIf(catsField -> !includeFieldFormats.contains(Optional.ofNullable(catsField.getSchema().getFormat()).orElse(EMPTY)));
            }
            allFieldsAsCatsFields.removeIf(catsField -> skipFieldTypes.stream().anyMatch(type -> CatsModelUtils.isType(catsField.getSchema(), type)));
            allFieldsAsCatsFields.removeIf(catsField -> skipFieldFormats.contains(Optional.ofNullable(catsField.getSchema().getFormat()).orElse(EMPTY)));
            allFieldsAsCatsFields.removeIf(catsField -> skippedFieldsForAllFuzzers.stream()
                    .anyMatch(skippedField -> QueryParamAliases.matchesFieldSelector(
                            queryParamAliases, catsField.getName(), skippedField)));
        }

        return allFieldsAsCatsFields;
    }

    /**
     * Gets a set of field names associated with the fuzzing data based on the HTTP method.
     * <p>
     * If the HTTP method requires a request body, the method returns fields that are not marked as read-only.
     * If the HTTP method does not require a request body, the method returns fields that are not marked as write-only.
     *
     * @return A set of field names associated with the fuzzing data based on the HTTP method.
     */
    public Set<String> getAllFieldsByHttpMethod() {
        if (allFieldsByHttpMethod == null) {
            Set<String> excluded = this.sendsRequestBody() ? this.getAllReadOnlyFields() : this.getAllWriteOnlyFields();
            List<String> eligible = getAllFields().stream()
                    .filter(field -> !excluded.contains(field))
                    .collect(Collectors.toList());
            if (limitNumberOfFields > 0 && limitNumberOfFields < eligible.size()) {
                Collections.shuffle(eligible, CatsRandom.seeded());
                eligible = eligible.subList(0, limitNumberOfFields);
            }
            allFieldsByHttpMethod = new LinkedHashSet<>(eligible);
        }
        return allFieldsByHttpMethod;
    }

    private Set<String> getAllFields() {
        if (allFields == null) {
            List<String> list = this.getAllFieldsAsCatsFields().stream().map(CatsField::getName).collect(Collectors.toList());
            if (limitNumberOfFields > 0 && limitNumberOfFields < list.size()) {
                Collections.shuffle(list, CatsRandom.seeded());
            }
            allFields = new LinkedHashSet<>(list);
        }

        return allFields;
    }

    /**
     * Filters {@link #getAllFieldsByHttpMethod()} by evaluating the fast {@code schemaFilter} first, checking
     * {@link JsonUtils#isFieldInJson(String, String)} only on matching fields, and capping the
     * result at {@code maxFields} when {@code maxFields > 0}.
     *
     * @param schemaFilter fast schema/name predicate evaluated before parsing the JSON payload
     * @param maxFields    maximum number of fields to return ({@code <= 0} means unlimited)
     * @return matching fields present in {@link #getPayload()}
     */
    public static Set<String> filterFieldsInPayload(FuzzingData data, Predicate<String> schemaFilter, int maxFields) {
        long limit = maxFields > 0 ? maxFields : Long.MAX_VALUE;
        return data.getAllFieldsByHttpMethod()
                .stream()
                .filter(schemaFilter)
                .filter(field -> JsonUtils.isFieldInJson(data.getPayload(), field))
                .limit(limit)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Gets a set of sets of field names based on the specified set fuzzing strategy and maximum fields to remove.
     *
     * @param setFuzzingStrategy The set fuzzing strategy to determine how sets of fields are generated.
     * @param maxFieldsToRemove  The maximum number of fields to remove when using the specified strategy.
     * @return A set of sets of field names generated using the specified set fuzzing strategy.
     */
    public Set<Set<String>> getAllFields(SetFuzzingStrategy setFuzzingStrategy, int maxFieldsToRemove) {
        return getAllFields(setFuzzingStrategy, maxFieldsToRemove, BinaryCoveringArray.DEFAULT_STRENGTH);
    }

    /**
     * Gets a set of sets of field names based on the specified set fuzzing strategy, maximum fields to remove,
     * and interaction strength (used when {@code setFuzzingStrategy == SetFuzzingStrategy.PAIRWISE}).
     *
     * @param setFuzzingStrategy  The set fuzzing strategy to determine how sets of fields are generated.
     * @param maxFieldsToRemove   The maximum number of fields to remove when using the {@code SIZE} strategy.
     * @param interactionStrength The covering-array interaction strength (2 or 3) when using {@code PAIRWISE}.
     * @return A set of sets of field names generated using the specified set fuzzing strategy.
     */
    public Set<Set<String>> getAllFields(SetFuzzingStrategy setFuzzingStrategy, int maxFieldsToRemove, int interactionStrength) {
        if (allFieldsSetOfSets == null) {
            Set<Set<String>> sets = switch (setFuzzingStrategy) {
                case POWERSET -> SetFuzzingStrategy.powerSet(this.getAllFields());
                case SIZE -> SetFuzzingStrategy.getAllSetsWithMinSize(this.getAllFields(), maxFieldsToRemove);
                case PAIRWISE -> this.getPairwiseFields(interactionStrength);
                default -> SetFuzzingStrategy.removeOneByOne(this.getAllFields());
            };
            sets.remove(Collections.emptySet());
            allFieldsSetOfSets = sets;
        }
        return allFieldsSetOfSets;
    }

    private Set<Set<String>> getPairwiseFields(int interactionStrength) {
        int effectiveStrength = interactionStrength >= 3 ? 3 : BinaryCoveringArray.DEFAULT_STRENGTH;
        Set<String> all = this.getAllFields();
        Set<String> required = new HashSet<>(this.getAllRequiredFields());
        Set<String> optional = all.stream()
                .filter(Predicate.not(required::contains))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Set<String>> sets = new LinkedHashSet<>(SetFuzzingStrategy.removeOneByOne(all));
        sets.addAll(BinaryCoveringArray.generate(optional, effectiveStrength));
        return sets;
    }

    /**
     * Returns the first element from the content types.
     *
     * @return the first element from the content types.
     */
    public String getFirstRequestContentType() {
        return Optional.ofNullable(selectedRequestContentType).orElseGet(requestContentTypes::getFirst);
    }

    public PayloadFormat getPayloadFormat() {
        String contentType = selectedRequestContentType;
        if (contentType == null && requestContentTypes != null && !requestContentTypes.isEmpty()) {
            contentType = requestContentTypes.getFirst();
        }
        return PayloadFormat.from(contentType);
    }

    public boolean isRootTextPayload() {
        return getPayloadFormat() == PayloadFormat.TEXT && CatsModelUtils.isStringSchema(reqSchema);
    }

    /**
     * Enumeration representing different set fuzzing strategies for generating sets of field names.
     */
    public enum SetFuzzingStrategy {
        /**
         * Generates the powerset of the field names, considering all possible combinations.
         */
        POWERSET,

        /**
         * Generates sets of field names with a specified minimum size up to a maximum number of fields to remove.
         */
        SIZE,

        /**
         * Generates sets of field names by removing one field at a time.
         */
        ONEBYONE,

        /**
         * Generates {@link #ONEBYONE} sets plus a binary covering array over optional fields.
         */
        PAIRWISE;

        private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(SetFuzzingStrategy.class);

        /**
         * Returns all possible subsets of the given set
         *
         * @param originalSet initial set
         * @param <T>         type of data within the set
         * @return a set of sets with all possible combinations
         */
        public static <T> Set<Set<T>> powerSet(Set<T> originalSet) {
            Set<Set<T>> sets = new HashSet<>();
            if (originalSet.isEmpty()) {
                sets.add(new HashSet<>());
                return sets;
            }
            List<T> list = new ArrayList<>(originalSet);
            T head = list.getFirst();
            Set<T> rest = new HashSet<>(list.subList(1, list.size()));
            for (Set<T> set : powerSet(rest)) {
                Set<T> newSet = new HashSet<>();
                newSet.add(head);
                newSet.addAll(set);
                sets.add(newSet);
                sets.add(set);
            }
            return sets;
        }


        /**
         * Returns all possible subsets of size K of the given list
         *
         * @param elements list of elements to accumulate
         * @param k        size
         * @return a set of sets
         */
        private static Set<Set<String>> getAllSubsetsOfSize(List<String> elements, int k) {
            List<List<String>> result = new ArrayList<>();
            backtrack(elements, k, 0, result, new ArrayList<>());
            return result.stream().map(HashSet::new).collect(Collectors.toSet());
        }

        private static void backtrack(List<String> elements, int k, int startIndex, List<List<String>> result,
                                      List<String> partialList) {
            if (k == partialList.size()) {
                result.add(new ArrayList<>(partialList));
                return;
            }
            for (int i = startIndex; i < elements.size(); i++) {
                partialList.add(elements.get(i));
                backtrack(elements, k, i + 1, result, partialList);
                partialList.removeLast();
            }
        }


        /**
         * Returns a Set of sets with possibilities of removing one field at a time form the original set.
         *
         * @param elements a given Set
         * @param <T>      the type of the elements
         * @return a Set of incremental Sets obtained by removing one element at a time from the original Set
         */
        public static <T> Set<Set<T>> removeOneByOne(Set<T> elements) {
            Set<Set<T>> result = new LinkedHashSet<>();
            for (T t : elements) {
                Set<T> subset = new LinkedHashSet<>();
                subset.add(t);
                result.add(subset);
            }
            return result;
        }

        /**
         * Returns all the sets obtained by removing at max {@code maxFieldsToRemove}
         *
         * @param allFields         all fields from the request, including fully qualified fields
         * @param maxFieldsToRemove number of max fields to remove
         * @return a Set of Sets with all fields combinations
         */
        public static Set<Set<String>> getAllSetsWithMinSize(Set<String> allFields, int maxFieldsToRemove) {
            Set<Set<String>> sets = new HashSet<>();
            if (maxFieldsToRemove == 0) {
                LOGGER.note("fieldsSubsetMinSize is ZERO, the value will be changed to {}", allFields.size() / 2);
                maxFieldsToRemove = allFields.size() / 2;
            } else if (allFields.size() < maxFieldsToRemove) {
                LOGGER.note("fieldsSubsetMinSize is bigger than the number of fields, the value will be changed to {}", allFields.size());
                maxFieldsToRemove = allFields.size();
            }
            for (int i = maxFieldsToRemove; i >= 1; i--) {
                sets.addAll(getAllSubsetsOfSize(new ArrayList<>(allFields), i));
            }
            return sets;
        }
    }

    public Optional<Schema<?>> getResponseSchema(String responseCode, String responseRange, String contentType) {
        Map<String, Map<String, Schema<?>>> definitions = Optional.ofNullable(responseSchemaDefinitions)
                .orElseGet(Collections::emptyMap);
        for (String candidate : Arrays.asList(responseCode, responseRange, "default")) {
            Optional<Map<String, Schema<?>>> entryForCode = definitions.entrySet().stream()
                    .filter(entry -> entry.getKey() != null && entry.getKey().equalsIgnoreCase(candidate))
                    .map(Map.Entry::getValue)
                    .findFirst();
            if (entryForCode.isEmpty()) {
                continue;
            }
            Map<String, Schema<?>> schemasByContentType = entryForCode.get();
            Optional<Schema<?>> matchingSchema = schemasByContentType.entrySet().stream()
                    .filter(entry -> ContentTypeUtils.areContentTypesEquivalent(entry.getKey(), contentType))
                    .map(Map.Entry::getValue)
                    .findFirst();
            if (matchingSchema.isPresent()) {
                return matchingSchema;
            }
            if (schemasByContentType.size() == 1) {
                return Optional.ofNullable(schemasByContentType.values().iterator().next());
            }
            if (candidate != null && candidate.equals(responseCode)) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the list of content types corresponding to the response code.
     *
     * @param responseCode the http response code
     * @return associated content types as defined in the contract
     */
    public List<String> getContentTypesByResponseCode(String responseCode) {
        return findDeclaredContentTypes(responseCode).orElse(List.of("application/json"));
    }

    /**
     * Checks whether the OpenAPI contract explicitly declares response media types for the given status code or range.
     *
     * @param responseCode  exact HTTP status code (e.g. {@code "302"})
     * @param responseRange status code range (e.g. {@code "3XX"})
     * @return {@code true} when at least one content type is explicitly declared in the contract
     */
    public boolean hasDeclaredContentTypes(String responseCode, String responseRange) {
        return findDeclaredContentTypes(responseCode, responseRange).isPresent();
    }

    private Optional<List<String>> findDeclaredContentTypes(String responseCode) {
        String responseRange = responseCode != null && responseCode.length() == 3
                ? responseCode.charAt(0) + "XX" : null;
        return findDeclaredContentTypes(responseCode, responseRange);
    }

    private Optional<List<String>> findDeclaredContentTypes(String responseCode, String responseRange) {
        if (responseContentTypes == null || responseContentTypes.isEmpty()) {
            return Optional.empty();
        }
        if (responseCode != null && responseContentTypes.containsKey(responseCode)) {
            List<String> exact = responseContentTypes.get(responseCode);
            return exact == null || exact.isEmpty() ? Optional.empty() : Optional.of(exact);
        }
        if (responseRange == null) {
            return Optional.empty();
        }
        return responseContentTypes.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getKey().equalsIgnoreCase(responseRange))
                .map(Map.Entry::getValue)
                .filter(types -> types != null && !types.isEmpty())
                .findFirst();
    }

    /**
     * Returns the documented HTTP redirect status codes ({@code 301}, {@code 302}, {@code 303}, {@code 307},
     * {@code 308}, or {@code 3XX}) declared for this operation in the OpenAPI contract.
     *
     * @return sorted immutable list of documented redirect codes
     */
    public List<String> getDocumentedRedirectCodes() {
        if (responseCodes == null || responseCodes.isEmpty()) {
            return List.of();
        }
        return responseCodes.stream()
                .filter(FuzzingData::isDocumentedRedirectCode)
                .map(code -> code.toUpperCase(Locale.ROOT))
                .distinct()
                .sorted()
                .toList();
    }

    /**
     * Checks whether this operation documents redirect responses ({@code 301}/{@code 302}/{@code 303}/{@code 307}/
     * {@code 308}/{@code 3XX}) and no {@code 2xx} responses (e.g., short-link or OAuth redirect endpoints).
     *
     * @return {@code true} when the operation is a redirect-only endpoint
     */
    public boolean isRedirectOnlyOperation() {
        if (responseCodes == null || responseCodes.isEmpty()) {
            return false;
        }
        boolean hasRedirect = responseCodes.stream().anyMatch(FuzzingData::isDocumentedRedirectCode);
        boolean has2xx = responseCodes.stream().anyMatch(code -> code != null && code.startsWith("2"));
        return hasRedirect && !has2xx;
    }

    private static boolean isDocumentedRedirectCode(String code) {
        if (code == null) {
            return false;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        return Set.of("301", "302", "303", "307", "308", "3XX").contains(normalized);
    }
}
