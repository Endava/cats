package com.endava.cats.openapi;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.generator.format.api.ValidDataFormat;
import com.endava.cats.generator.simple.StringGenerator;
import com.endava.cats.util.AddressDomainClassifier;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.WordUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.util.NumericBounds;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import lombok.Getter;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A modified version of {@code  org.openapitools.codegen.examples.ExampleGenerator} that takes into consideration several other request
 * setups including complex objects, array of objects, self-referencing objects, multi-level oneOf/anyOf, etc.
 * <p>
 * This is a <b>stateful</b> object. Don't use it through dependency injection.
 * <p>
 * Supported String formats:
 * <ul>
 *     <li>uuid</li>
 *     <li>date</li>
 *     <li>date-time</li>
 *     <li>email</li>
 *     <li>ip</li>
 *     <li>ipv4</li>
 *     <li>ipv6</li>
 *     <li>password</li>
 *     <li>byte</li>
 *     <li>uri/url</li>
 * </ul>
 */
public class OpenAPIModelGeneratorV2 {
    public static final String SYNTH_SCHEMA_NAME = CatsModelUtils.SYNTH_SCHEMA_NAME;
    public static final String DEFAULT_STRING_WHEN_GENERATION_FAILS = "addOrChangeOrSimplifyThePattern";
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final int DEFAULT_INTEGER_RANGE = 19;
    private static final BigDecimal MAX = new BigDecimal("99999999999");
    public static final int LIMIT_OF_EXAMPLES = 500;
    private static final int MAX_PATTERN_PROPERTIES_ENTRIES = 20;
    public static final int REQUEST_TOTAL_DEPTH = 200;
    private static final int MAX_DISTINCT_ARRAY_ITEM_ATTEMPTS = 20;
    private static final int MAX_REMEMBERED_DISCRIMINATORS = 1_000;
    static final int MAX_COMPLETE_GENERATION_NODES = 200_000;
    private static final String COMPACT_SAMPLE_NOTICE = "Generated sample for %s was too large to serialize. CATS regenerated it "
            + "expanding each schema once; repeated occurrences of a schema contain only its required properties.";
    private static final int MAX_STRING_ALL_OF_ATTEMPTS_PER_PATTERN = 10;
    private static final int ISO_UTC_TIMESTAMP_LENGTH = 20;
    private static final String DEFAULT_TEMPORAL_START_VALUE = "2026-01-01T00:00:00Z";
    private static final String DEFAULT_TEMPORAL_END_VALUE = "2026-01-02T00:00:00Z";
    private static final List<String[]> NUMERIC_BOUND_PREFIX_PAIRS = List.of(
            new String[]{"min", "max"},
            new String[]{"minimum", "maximum"},
            new String[]{"start", "end"},
            new String[]{"from", "to"},
            new String[]{"low", "high"});
    private static final Set<String> SMALL_POSITIVE_INTEGER_LEAVES = Set.of(
            "page", "pagenumber", "pageindex", "offset", "quantity", "count",
            "size", "pagesize", "limit", "perpage", "timeout", "timeoutms", "maxwait");
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(OpenAPIModelGeneratorV2.class);
    private final Random random;
    private final ProcessingArguments.ExamplesFlags examplesFlags;
    private final CatsGlobalContext globalContext;
    private final ValidDataFormat validDataFormat;
    private final int selfReferenceDepth;
    private final Map<String, Integer> callStackCounter;
    private final boolean useDefaults;
    private final int maxArraySize;
    private final Map<String, List<GeneratedExample>> examplesCache = new HashMap<>();
    private final Map<String, String> shortCacheKeys = new HashMap<>();
    private final Map<Discriminator, String> discriminatorCacheKeys = new IdentityHashMap<>();
    private final Deque<Discriminator> activeDiscriminators = new ArrayDeque<>();
    private final Deque<ActiveUnionContext> activeUnionContexts = new ArrayDeque<>();
    private final Set<Schema<?>> activeComposedSchemas = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Schema<?>> activeMappingUnions = Collections.newSetFromMap(new IdentityHashMap<>());
    private String currentSchemaName;
    private String currentAddressDomain = "";
    private DiscriminatorValueInference discriminatorValueInference;

    private record ActiveUnionContext(Schema<?> ownerSchema, List<String> siblingNames, String cacheKey) {
    }

    /**
     * How a schema is used by the object being generated.
     *
     * @param subtype the declared schema inheriting this one through {@code allOf}, or {@code null} when it is not inherited
     * @param variant whether the schema was already selected from a {@code oneOf} or {@code anyOf}
     */
    private record SchemaUsage(String subtype, boolean variant, boolean inherited) {
        private static final SchemaUsage DIRECT = new SchemaUsage(null, false, false);
        private static final SchemaUsage SELECTED_VARIANT = new SchemaUsage(null, true, false);

        private static SchemaUsage inheritedBy(String subtype) {
            return new SchemaUsage(subtype, false, true);
        }

        /**
         * Inherited schemas contribute only their own properties, and a selected subtype is not replaced by its own subtypes.
         */
        private boolean allowsSubtypesOf(Schema<?> schema) {
            return subtype == null && !(variant && CatsModelUtils.isComposedSchema(schema));
        }

        private String cacheKey() {
            return equals(DIRECT) ? "" : "_%s_%s_%s".formatted(subtype, variant, inherited);
        }
    }

    private record GenerationCheckpoint(int propertiesDepth, Map<String, Schema> requestDataTypes, Map<String, Integer> callStackCounter) {
    }

    @Getter
    private final Map<String, Schema> requestDataTypes = new LinkedHashMap<>();

    private String currentProperty = "";
    private int currentPropertiesDepth;
    private final String discriminatorCasing;
    private String currentRequiredProperty = "";
    private boolean bypassExamplesCache;
    private boolean bypassDeclaredExamples;
    private int arrayItemVariantDepth;
    private boolean countingGeneratedNodes;
    private int generatedNodes;
    private boolean completeGenerationAbandoned;
    private Set<String> compactAllOfRequirements = Set.of();
    private boolean compactMode;
    private boolean requiredPropertiesOnly;
    private boolean optionalProperty;
    private final Set<String> expandedSchemas = new HashSet<>();
    private int maxExamples;
    private final ExampleValueValidator exampleValidator;
    private final AdditionalPropertiesPruner additionalPropertiesPruner;
    private final VariantPropertyTypeResolver variantPropertyTypeResolver;

    /**
     * Constructs an OpenAPIModelGeneratorV2 with the specified configuration.
     *
     * @param catsGlobalContext   The global context for CATS.
     * @param validDataFormat     The format to use for generating valid data.
     * @param useExamplesArgument Flag indicating whether to use examples from the OpenAPI specification.
     * @param selfReferenceDepth  The maximum depth for generating self-referencing models.
     * @param useDefaults         Whether to use default values if available
     * @param maxArraySize        The maximum size for arrays
     */
    public OpenAPIModelGeneratorV2(CatsGlobalContext catsGlobalContext, ValidDataFormat validDataFormat, ProcessingArguments.ExamplesFlags useExamplesArgument, int selfReferenceDepth, boolean useDefaults, int maxArraySize) {
        this(catsGlobalContext, validDataFormat, useExamplesArgument, selfReferenceDepth, useDefaults, maxArraySize, "UPPER_SNAKE_CASE");
    }

    /**
     * Constructs an OpenAPIModelGeneratorV2 with the specified configuration.
     *
     * @param catsGlobalContext   The global context for CATS.
     * @param validDataFormat     The format to use for generating valid data.
     * @param useExamplesArgument Flag indicating whether to use examples from the OpenAPI specification.
     * @param selfReferenceDepth  The maximum depth for generating self-referencing models.
     * @param useDefaults         Whether to use default values if available
     * @param maxArraySize        The maximum size for arrays
     * @param discriminatorCasing The casing convention for discriminator values
     */
    public OpenAPIModelGeneratorV2(CatsGlobalContext catsGlobalContext, ValidDataFormat validDataFormat, ProcessingArguments.ExamplesFlags useExamplesArgument, int selfReferenceDepth, boolean useDefaults, int maxArraySize, String discriminatorCasing) {
        this.globalContext = catsGlobalContext;
        this.random = CatsRandom.instance();
        this.examplesFlags = useExamplesArgument;
        this.selfReferenceDepth = selfReferenceDepth;
        this.validDataFormat = validDataFormat;
        this.callStackCounter = new HashMap<>();
        this.useDefaults = useDefaults;
        this.maxArraySize = maxArraySize;
        this.discriminatorCasing = discriminatorCasing;
        this.maxExamples = LIMIT_OF_EXAMPLES;

        this.exampleValidator = ExampleValueValidator.strict(catsGlobalContext.getSchemaMap(), catsGlobalContext::getSchemaFromReference);
        this.additionalPropertiesPruner = new AdditionalPropertiesPruner(catsGlobalContext::getSchemaFromReference, exampleValidator, ExampleValueValidator.Direction.REQUEST);
        this.variantPropertyTypeResolver = new VariantPropertyTypeResolver(catsGlobalContext.getSchemaMap(), catsGlobalContext::getSchemaFromReference, exampleValidator);
    }

    public OpenAPIModelGeneratorV2 withMaxExamples(int customMaxExamples) {
        this.maxExamples = customMaxExamples > 0 ? Math.min(LIMIT_OF_EXAMPLES, customMaxExamples) : LIMIT_OF_EXAMPLES;
        return this;
    }

    private void addExampleAndKeepDepth(String propertyName, Schema<?> propertySchema, GeneratedExample propertyExample,
                                        Map<String, Object> newExample, Set<String> requiredFields,
                                        List<GeneratedExample> combinedExamples) {
        logger.trace("addExampleAndKeepDepth for property {}", propertyName);
        switch (propertyExample.value()) {
            case Map map when map.get(null) != null -> newExample.put(propertyName, map.values().iterator().next());
            case SyntheticWrapper wrapper when wrapper.containsKey(propertyName) -> newExample.put(propertyName, wrapper.get(propertyName));
            case Map map when shouldUnwrapPropertyMap(map, propertySchema, propertyName) ->
                    newExample.put(propertyName, map.get(propertyName));
            case null, default -> newExample.put(propertyName, propertyExample.value());
        }
        requiredFields.addAll(propertyExample.requiredFields());
        combinedExamples.add(new GeneratedExample(newExample, requiredFields));
    }

    private boolean shouldUnwrapPropertyMap(Map<?, ?> map, Schema<?> propertySchema, String propertyName) {
        Object nested = map.get(propertyName);
        if (nested == null || !isNotCyclingReference(propertyName)) {
            return false;
        }
        return (map.size() == 1 || nested instanceof Map<?, ?>) && !propertyDeclaresOwnField(propertySchema, propertyName);
    }

    private boolean propertyDeclaresOwnField(Schema<?> propertySchema, String propertyName) {
        return propertyDeclaresOwnField(propertySchema, propertyName, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private boolean propertyDeclaresOwnField(Schema<?> propertySchema, String propertyName, Set<Schema<?>> visited) {
        if (propertySchema == null || propertyName == null || !visited.add(propertySchema)) {
            return false;
        }
        if (propertySchema.getProperties() != null && propertySchema.getProperties().containsKey(propertyName)) {
            return true;
        }
        if (propertySchema.get$ref() != null
                && propertyDeclaresOwnField(globalContext.getSchemaFromReference(propertySchema.get$ref()), propertyName, visited)) {
            return true;
        }
        return anySubSchemaDeclaresField(propertySchema.getAllOf(), propertyName, visited)
                || anySubSchemaDeclaresField(propertySchema.getOneOf(), propertyName, visited)
                || anySubSchemaDeclaresField(propertySchema.getAnyOf(), propertyName, visited);
    }

    private boolean anySubSchemaDeclaresField(List<Schema> subSchemas, String propertyName, Set<Schema<?>> visited) {
        return subSchemas != null && subSchemas.stream()
                .anyMatch(sub -> sub != null && propertyDeclaresOwnField(sub, propertyName, visited));
    }

    private boolean isNotCyclingReference(String propertyName) {
        return Arrays.stream(currentProperty.split("#", -1)).noneMatch(entry -> entry.equalsIgnoreCase(propertyName));
    }

    private boolean isNullSchema(Schema<?> innerType) {
        if (innerType == null) {
            return true;
        }
        Schema<?> resolved = innerType.get$ref() != null
                ? globalContext.getSchemaFromReference(innerType.get$ref())
                : innerType;
        if (resolved == null) {
            return false;
        }
        if (resolved.getEnum() != null && !resolved.getEnum().isEmpty()
                && resolved.getEnum().stream().allMatch(Objects::isNull)) {
            return true;
        }
        if (resolved.getConst() instanceof NullNode) {
            return true;
        }
        return (resolved.getType() == null || "null".equalsIgnoreCase(resolved.getType()))
                && resolved.get$ref() == null && !CatsModelUtils.isComposedSchema(resolved)
                && resolved.getProperties() == null && CatsUtil.isEmpty(resolved.getTypes())
                && !hasUntypedAssertionKeywords(resolved);
    }

    private static boolean hasUntypedAssertionKeywords(Schema<?> schema) {
        return schema.getConst() != null
                || !CatsUtil.isEmpty(schema.getEnum())
                || schema.getAdditionalProperties() != null
                || !CatsUtil.isEmpty(schema.getPatternProperties())
                || schema.getMinProperties() != null || schema.getMaxProperties() != null
                || schema.getItems() != null
                || schema.getPattern() != null || schema.getFormat() != null
                || schema.getMinLength() != null || schema.getMaxLength() != null
                || schema.getMinimum() != null || schema.getMaximum() != null
                || schema.getExample() != null || schema.getDefault() != null;
    }


    private boolean isExplicitNullSchema(Schema<?> schema) {
        Schema<?> resolved = schema != null && schema.get$ref() != null ? globalContext.getSchemaFromReference(schema.get$ref()) : schema;
        if (resolved == null) {
            return false;
        }
        Set<String> types = CatsUtil.isEmpty(resolved.getTypes()) ? Collections.singleton(resolved.getType()) : resolved.getTypes();
        return Set.of("null").equals(types) || resolved.getConst() instanceof NullNode
                || (!CatsUtil.isEmpty(resolved.getEnum()) && resolved.getEnum().stream().allMatch(Objects::isNull) && allowsNullSchema(resolved));
    }

    private static boolean allowsNullSchema(Schema<?> schema) {
        if (Boolean.TRUE.equals(schema.getNullable())) {
            return true;
        }
        if (!CatsUtil.isEmpty(schema.getTypes())) {
            return schema.getTypes().contains("null");
        }
        return schema.getType() == null || "null".equalsIgnoreCase(schema.getType());
    }

    public List<String> generate(String modelName) {
        return generateWithMetadata(modelName).stream().map(GeneratedPayload::payload).toList();
    }

    /**
     * Generates example payloads together with the required fields belonging to the exact schema variant that produced each payload.
     *
     * @param modelName the schema name
     * @return generated payloads and their variant-specific required fields
     */
    public List<GeneratedPayload> generateWithMetadata(String modelName) {
        if (modelName == null) {
            currentProperty = "";
            return Collections.emptyList();
        }
        final Schema schema = this.globalContext.getSchemaFromReference(modelName);
        if (schema == null) {
            this.globalContext.recordError("Schema is not declared: " + modelName);
            return List.of(new GeneratedPayload("{}", List.of()));
        }
        List<GeneratedPayload> examples = generateCompletePayloads(modelName, schema)
                .orElseGet(() -> generateCompactPayloads(modelName, schema));
        return examples.isEmpty() ? List.of(new GeneratedPayload("{}", List.of())) : examples;
    }

    private Optional<List<GeneratedPayload>> generateCompletePayloads(String modelName, Schema<?> schema) {
        GenerationCheckpoint checkpoint = new GenerationCheckpoint(currentPropertiesDepth, new LinkedHashMap<>(requestDataTypes), new HashMap<>(callStackCounter));
        List<GeneratedExample> generated = generateCountingNodes(modelName, schema);
        Optional<List<GeneratedPayload>> payloads = completeGenerationAbandoned
                ? Optional.empty() : serializeWithinLimit(modelName, schema, generated);
        if (payloads.isEmpty()) {
            restore(checkpoint);
        }
        return payloads;
    }

    private List<GeneratedExample> generateCountingNodes(String modelName, Schema<?> schema) {
        generatedNodes = 0;
        completeGenerationAbandoned = false;
        countingGeneratedNodes = true;
        try {
            return generateExamplesForSchema(modelName, schema);
        } finally {
            countingGeneratedNodes = false;
        }
    }

    private Optional<List<GeneratedPayload>> serializeWithinLimit(String modelName, Schema<?> schema, List<GeneratedExample> generated) {
        List<Optional<GeneratedPayload>> payloads = limitToMaxExamples(generated).stream()
                .map(example -> serializeWithinLimit(modelName, schema, example))
                .toList();
        return payloads.stream().allMatch(Optional::isPresent)
                ? Optional.of(payloads.stream().flatMap(Optional::stream).toList()) : Optional.empty();
    }

    private Optional<GeneratedPayload> serializeWithinLimit(String modelName, Schema<?> schema, GeneratedExample example) {
        Object sample = unwrapRootExample(modelName, example.value());
        return JsonUtils.serializeSampleWithinLimit(sample, globalContext::recordError)
                .map(json -> new GeneratedPayload(json, List.copyOf(example.requiredFields()),
                        variantPropertyTypeResolver.resolve(schema, json, requestDataTypes)));
    }

    private void restore(GenerationCheckpoint checkpoint) {
        currentPropertiesDepth = checkpoint.propertiesDepth();
        requestDataTypes.clear();
        requestDataTypes.putAll(checkpoint.requestDataTypes());
        callStackCounter.clear();
        callStackCounter.putAll(checkpoint.callStackCounter());
        examplesCache.clear();
        completeGenerationAbandoned = false;
    }

    private List<GeneratedPayload> generateCompactPayloads(String modelName, Schema<?> schema) {
        logger.debug("Sample for {} is too large, regenerating it expanding each schema once", modelName);
        compactMode = true;
        try {
            List<GeneratedExample> generated = generateExamplesForSchema(modelName, schema);
            globalContext.recordError(COMPACT_SAMPLE_NOTICE.formatted(modelName));
            return limitToMaxExamples(generated).stream()
                    .map(example -> serializeSample(modelName, schema, example))
                    .toList();
        } finally {
            compactMode = false;
            expandedSchemas.clear();
        }
    }

    private List<GeneratedExample> limitToMaxExamples(List<GeneratedExample> generated) {
        return generated.stream().limit(maxExamples).toList();
    }

    private GeneratedPayload serializeSample(String modelName, Schema<?> schema, GeneratedExample example) {
        Object sample = unwrapRootExample(modelName, example.value());
        String json = JsonUtils.serializeSample(sample, globalContext::recordError);
        return new GeneratedPayload(json, List.copyOf(example.requiredFields()),
                variantPropertyTypeResolver.resolve(schema, json, requestDataTypes));
    }

    private Object unwrapRootExample(String modelName, Object generatedExample) {
        if (generatedExample instanceof Map map && map.get(null) != null) {
            generatedExample = map.get(null);
        }

        if (generatedExample instanceof SyntheticWrapper map && map.get(modelName) != null) {
            // If the generated example is a map of size 1, and it contains the model name as a key, we return the value of that key
            // If it has a bigger size, we merge the properties of the model with the additional properties. This happens when model uses allOf with one of the schemes
            // having additionalProperties i.e. MapSchema
            if (map.size() == 1) {
                generatedExample = map.get(modelName);
            } else if (map.get(modelName) instanceof Map additionalProperties) {
                map.remove(modelName);
                map.putAll(additionalProperties);
            }
        }

        return generatedExample;
    }

    private <T> Object getExampleFromStringSchema(String propertyName, Schema<T> property) {
        logger.trace("getExampleFromStringSchema. String property {}", propertyName);

        if (Integer.valueOf(0).equals(property.getMaxLength())) {
            return "";
        }
        if (property.getMinLength() != null || property.getMaxLength() != null) {
            return generateAndRecordIfExceptionThrown(propertyName, property.getPattern(),
                    () -> StringGenerator.generateValueBasedOnMinMax(property));
        }
        if (CatsModelUtils.isDecimalSchema(property)) {
            return generateBigDecimal(property).toPlainString();
        }
        if (property.getPattern() != null) {
            return generateAndRecordIfExceptionThrown(propertyName, property.getPattern(),
                    () -> StringGenerator.generate(property.getPattern(), -1, -1));
        }
        logger.trace("No constraints, generating alphanumeric string based on property length {}", propertyName);
        return StringGenerator.generate(StringGenerator.ALPHANUMERIC_PLUS, 2, DEFAULT_STRING_WHEN_GENERATION_FAILS.length());
    }

    private BigDecimal generateBigDecimal(Schema<?> schema) {
        NumericBounds declared = NumericBounds.of(schema);
        BigDecimal max = ObjectUtils.firstNonNull(declared.max(), MAX);
        BigDecimal min = ObjectUtils.firstNonNull(declared.min(), max.compareTo(BigDecimal.ONE) > 0 ? BigDecimal.ONE : max.subtract(BigDecimal.TEN));

        BigDecimal value = min.add(max.subtract(min).multiply(BigDecimal.valueOf(random.nextDouble()))).setScale(2, RoundingMode.HALF_UP);
        return declared.closestTo(value);
    }

    /**
     * Turns a schema with a discriminator mapping into a {@code oneOf} of its mapped schemas. The declared schemas are shared
     * by every operation, so the {@code oneOf} is a new schema and none of them is changed.
     */
    private Schema expandDiscriminatorMapping(String schemaName, Schema<?> schema, SchemaUsage usage) {
        if (!usage.allowsSubtypesOf(schema)) {
            return schema;
        }
        return CatsModelUtils.findMappedDiscriminator(schema, schemaName, globalContext::getSchemaFromReference)
                .<Schema>map(this::createMappingUnion)
                .orElse(schema);
    }

    private Schema<?> createMappingUnion(Discriminator discriminator) {
        List<Schema> mappedSchemas = discriminator.getMapping().values().stream()
                .<Schema>map(mappedRef -> new Schema<>().$ref(mappedRef))
                .filter(mapped -> globalContext.getSchemaFromReference(mapped.get$ref()) != null)
                .toList();
        if (mappedSchemas.isEmpty()) {
            return null;
        }
        Schema<?> mappingUnion = new Schema<>();
        mappingUnion.setOneOf(mappedSchemas);
        mappingUnion.setDiscriminator(discriminator);
        activeMappingUnions.add(mappingUnion);
        globalContext.recordDiscriminator(currentProperty, discriminator, List.of());
        return mappingUnion;
    }

    /**
     * Finds the name under which the contract declares the schema being generated.
     *
     * @return the simple schema name, or {@code null} for inline schemas and for aliases of other schemas
     */
    private String declaredSchemaName(String name, String schemaRef, Schema<?> schema) {
        String candidate = CatsModelUtils.getSimpleRef(schemaRef != null ? schemaRef : name);
        boolean declared = candidate != null && CatsModelUtils.isNotGeneratedPattern(candidate)
                && Objects.equals(globalContext.getSchemaMap().get(candidate), schema)
                && !CatsModelUtils.isUnmappedAlias(schema, candidate, globalContext::getSchemaFromReference);
        return declared ? candidate : null;
    }

    private List<GeneratedExample> getFromCacheOrExample(String cacheKey, Schema schema) {
        if (!bypassExamplesCache && examplesCache.containsKey(cacheKey)) {
            return examplesCache.get(cacheKey);
        }

        Object fromExample = extractExampleFromSchema(schema,
                examplesFlags.useSchemaExamples() && !bypassDeclaredExamples);
        if (fromExample != null) {
            return List.of(new GeneratedExample(formatExampleAsMap(fromExample),
                    collectRequiredFields(schema, currentRequiredProperty, Collections.newSetFromMap(new IdentityHashMap<>()))));
        }
        return List.of();
    }

    private List<GeneratedExample> generateExamplesForSchema(String name, Schema schema) {
        return generateExamplesForSchema(name, schema, SchemaUsage.DIRECT);
    }

    /**
     * Generates the examples of a schema.
     *
     * @param name    the property or schema name the examples are generated for
     * @param schema  the schema
     * @param usage   how the schema is used by the object being generated
     * @return the generated examples
     */
    private List<GeneratedExample> generateExamplesForSchema(String name, Schema schema, SchemaUsage usage) {
        logger.trace("generateExamplesForSchema for schema {}", name);
        if (isUnregisteredCyclicReference(name)) {
            return List.of();
        }
        String cacheKey = buildExamplesCacheKey(name, schema, usage);

        List<GeneratedExample> fromCacheOrExample = getFromCacheOrExample(cacheKey, schema);
        if (!fromCacheOrExample.isEmpty()) {
            return fromCacheOrExample;
        }

        String schemaRef = schema.get$ref();
        boolean resolvedFromRef = schemaRef != null;
        List<String> refSiblingRequired = resolvedFromRef ? schema.getRequired() : null;
        if (resolvedFromRef) {
            schema = globalContext.getSchemaFromReference(schemaRef);
        }

        fromCacheOrExample = getFromCacheOrExample(cacheKey, schema);
        if (!fromCacheOrExample.isEmpty()) {
            return withSiblingRequiredFields(fromCacheOrExample, refSiblingRequired);
        }

        String schemaName = usage.subtype() != null ? usage.subtype() : declaredSchemaName(name, schemaRef, schema);
        schema = expandDiscriminatorMapping(schemaName, schema, usage);

        if (schema == null) {
            return List.of();
        }

        if (CatsModelUtils.isComposedSchema(schema) && !activeComposedSchemas.add(schema)) {
            return fallbackForActiveComposedSchema(schema, name, refSiblingRequired);
        }

        schema = copyIfResolvedPrimitive(resolvedFromRef, schema);
        recordRequestSchema(currentProperty, schema);

        SchemaVisit visit = new SchemaVisit(schemaName, name, usage.variant() ? schemaName : CatsModelUtils.getSimpleRef(schemaRef), usage.inherited());
        List<GeneratedExample> examples = buildExamplesWithSiblingRequired(visit, schema, refSiblingRequired);
        if (!bypassExamplesCache) {
            examplesCache.put(cacheKey, examples);
        }

        return examples;
    }

    private boolean isUnregisteredCyclicReference(String name) {
        /* When checking for cyclic references make sure we exclude schema names. Some OpenAPI specs are generated by frameworks,
        so they might generate schema names that might seem cyclic such as: Body_Create_a_previously_generated_voice_v1_voice_generation_create_voice_post
         */
        return JsonUtils.isCyclicReference(currentProperty, selfReferenceDepth) && globalContext.getSchemaFromReference(name) == null;
    }

    private String buildExamplesCacheKey(String name, Schema<?> schema, SchemaUsage usage) {
        Discriminator activeDiscriminator = activeDiscriminators.peek();
        ActiveUnionContext activeUnion = activeUnionContexts.peek();
        String discriminatorCacheKey = buildDiscriminatorCacheKey(activeDiscriminator, activeUnion);
        return currentRequiredProperty + "_" + name + "_" + schema.hashCode() + discriminatorCacheKey + usage.cacheKey();
    }

    private List<GeneratedExample> fallbackForActiveComposedSchema(Schema schema, String name, List<String> refSiblingRequired) {
        if (hasNonEmptyProperties(schema)) {
            return withSiblingRequiredFields(traverseSchemaProperties(schema, name), refSiblingRequired);
        }
        return List.of();
    }

    private static Schema copyIfResolvedPrimitive(boolean resolvedFromRef, Schema schema) {
        return resolvedFromRef && CatsModelUtils.isPrimitiveSchema(schema) ? CatsModelUtils.copySchema(schema) : schema;
    }

    /**
     * @param schemaName     the declared name of the schema
     * @param name           the property for which the examples are created
     * @param referencedName the name by which the schema is referenced, or null for inline schemas
     * @param inherited      whether the schema only contributes properties to another one
     */
    private record SchemaVisit(String schemaName, String name, String referencedName, boolean inherited) {
    }

    private List<GeneratedExample> buildExamplesWithSiblingRequired(SchemaVisit visit, Schema<?> schema, List<String> siblingRequired) {
        if (CatsUtil.isEmpty(siblingRequired)) {
            return buildExamplesOfDeclaredSchema(visit, schema);
        }
        Set<String> extraRequired = siblingRequired.stream()
                .map(req -> appendRequiredProperty(currentRequiredProperty, req))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> previous = compactAllOfRequirements;
        compactAllOfRequirements = new HashSet<>(previous);
        compactAllOfRequirements.addAll(extraRequired);
        try {
            return withSiblingRequiredFields(buildExamplesOfDeclaredSchema(visit, schema), siblingRequired);
        } finally {
            compactAllOfRequirements = previous;
        }
    }

    private List<GeneratedExample> withSiblingRequiredFields(List<GeneratedExample> examples, List<String> siblingRequired) {
        if (CatsUtil.isEmpty(siblingRequired) || examples.isEmpty()) {
            return examples;
        }
        Set<String> extraRequired = siblingRequired.stream()
                .map(req -> appendRequiredProperty(currentRequiredProperty, req))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return examples.stream()
                .map(ex -> {
                    Set<String> merged = new LinkedHashSet<>(ex.requiredFields());
                    merged.addAll(extraRequired);
                    return new GeneratedExample(ex.value(), merged);
                })
                .toList();
    }

    private List<GeneratedExample> buildExamplesOfDeclaredSchema(SchemaVisit visit, Schema schema) {
        String previousSchemaName = currentSchemaName;
        String previousAddressDomain = currentAddressDomain;
        currentSchemaName = visit.schemaName();
        String siblingDomain = AddressDomainClassifier.classifySiblings(schema.getProperties());
        if (!siblingDomain.isEmpty()) {
            currentAddressDomain = siblingDomain;
        }
        try {
            return buildExamplesForVisit(visit.name(), schema, visit.referencedName(), visit.inherited());
        } finally {
            currentSchemaName = previousSchemaName;
            currentAddressDomain = previousAddressDomain;
            activeComposedSchemas.remove(schema);
            activeMappingUnions.remove(schema);
        }
    }

    private List<GeneratedExample> buildExamplesForVisit(String name, Schema schema, String referencedName, boolean inherited) {
        if (!compactMode || referencedName == null) {
            return buildExamplesForSchema(name, schema, inherited);
        }
        boolean previousRequiredPropertiesOnly = requiredPropertiesOnly;
        requiredPropertiesOnly = !expandedSchemas.add(referencedName) && schema.getMinProperties() == null;
        try {
            return emptyObjectWhenNothingRequired(buildExamplesForSchema(name, schema, inherited), schema);
        } finally {
            requiredPropertiesOnly = previousRequiredPropertiesOnly;
        }
    }

    /**
     * The depth limits can leave nothing to send, but an empty object is closer to the contract than a missing required one.
     */
    private List<GeneratedExample> resolveDeclaredProperty(String propertyName, Schema<?> property, boolean required) {
        boolean previousOptionalProperty = optionalProperty;
        optionalProperty = !required;
        List<GeneratedExample> examples = resolvePropertyToExamples(propertyName, property);
        optionalProperty = previousOptionalProperty;
        return examples.isEmpty() && required && isObject(property) ? List.of(GeneratedExample.of(new LinkedHashMap<>())) : examples;
    }

    private boolean isObject(Schema<?> schema) {
        Schema<?> resolved = resolveSchemaReference(schema);
        return isOwnObject(resolved)
                || (CatsModelUtils.hasAllOf(resolved) && resolved.getAllOf().stream().map(this::resolveSchemaReference).anyMatch(this::isOwnObject));
    }

    private boolean isOwnObject(Schema<?> schema) {
        return schema != null && (CatsModelUtils.isObjectSchema(schema) || CatsModelUtils.isMapSchema(schema) || hasImplicitObjectProperties(schema));
    }

    private List<GeneratedExample> emptyObjectWhenNothingRequired(List<GeneratedExample> examples, Schema<?> schema) {
        if (examples.isEmpty() && requiredPropertiesOnly
                && (CatsModelUtils.isObjectSchema(schema) || hasImplicitObjectProperties(schema))) {
            return new ArrayList<>(List.of(GeneratedExample.of(new LinkedHashMap<>())));
        }
        return examples;
    }

    private List<GeneratedExample> buildExamplesForSchema(String name, Schema schema, boolean inherited) {
        if (isInlineStringChoice(schema)) {
            return generateStringChoices(name, schema).stream().map(value -> namedExample(name, value)).toList();
        }
        boolean hasOneOfOrAnyOf = CatsModelUtils.hasOneOf(schema) || CatsModelUtils.hasAnyOf(schema);
        boolean hasProperties = hasNonEmptyProperties(schema) && !CatsModelUtils.isArraySchema(schema);
        List<GeneratedExample> parentPropertyExamples = hasProperties && hasOneOfOrAnyOf
                ? traverseSchemaProperties(schema, name, !CatsModelUtils.hasOnlyRequiredOptions(schema)) : new ArrayList<>();
        List<GeneratedExample> examples = hasProperties && !hasOneOfOrAnyOf
                ? new ArrayList<>(traverseSchemaProperties(schema, name)) : new ArrayList<>();

        if (CatsModelUtils.hasAllOf(schema)) {
            examples = resolveAllOfExamples(name, schema, examples);
        }
        if (hasOneOfOrAnyOf) {
            examples = handleAnyOrOneOf(name, schema, parentPropertyExamples, examples);
        }
        if (CatsModelUtils.isArraySchema(schema) && (!hasOneOfOrAnyOf || examples.isEmpty())) {
            examples = combineExampleLists(examples, resolveArraySchemaProperties(name, schema));
        }
        if (examples.isEmpty() && !hasProperties && CatsModelUtils.isMapSchema(schema)) {
            GeneratedExample mapExample = createMapExample(schema);
            examples = List.of(new GeneratedExample(namedExample(name, mapExample.value()).value(), mapExample.requiredFields()));
        }
        List<GeneratedExample> resolved = examples.isEmpty() ? defaultExampleFor(name, schema) : examples;
        if (inherited) {
            return resolved;
        }
        resolved = applyConditionalSchemas(schema, resolved);
        return enforceMaxProperties(schema, populateMissingUndeclaredRequiredProperties(schema, resolved));
    }

    private List<GeneratedExample> applyConditionalSchemas(Schema<?> schema, List<GeneratedExample> examples) {
        if (examples.isEmpty() || schema == null) {
            return examples;
        }
        List<Schema<?>> conditionals = new ArrayList<>();
        collectConditionalSchemas(schema, conditionals, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (conditionals.isEmpty()) {
            return examples;
        }
        List<GeneratedExample> current = examples;
        Set<Schema<?>> activeBranches = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Schema<?> conditional : conditionals) {
            current = current.stream()
                    .flatMap(example -> applyConditionalSchema(schema, conditional, example, activeBranches).stream())
                    .limit(maxExamples)
                    .toList();
        }
        return current;
    }

    private void collectConditionalSchemas(Schema<?> schema, List<Schema<?>> out, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        if (hasConditionalBranch(resolved)) {
            out.add(resolved);
        }
        if (resolved.getAllOf() != null) {
            resolved.getAllOf().forEach(branch -> collectConditionalSchemas(branch, out, visited));
        }
    }

    private static boolean hasConditionalBranch(Schema<?> schema) {
        return schema != null && schema.getIf() != null && (schema.getThen() != null || schema.getElse() != null);
    }

    private List<GeneratedExample> applyConditionalSchema(Schema<?> rootSchema, Schema<?> conditional,
                                                          GeneratedExample example, Set<Schema<?>> activeBranches) {
        Optional<CarriedObject> carried = CarriedObject.from(example);
        if (carried.isEmpty()) {
            return List.of(example);
        }
        Optional<JsonNode> node = toJsonNode(carried.get().target());
        if (node.isEmpty()) {
            return List.of(example);
        }
        boolean matched = exampleValidator.validate(node.get(), conditional.getIf(), ExampleValueValidator.Direction.REQUEST, true).isEmpty();
        Schema<?> branch = resolveSchemaReference(matched ? conditional.getThen() : conditional.getElse());
        if (branch == null || !activeBranches.add(branch)) {
            return List.of(example);
        }
        try {
            return applyConditionalBranch(rootSchema, branch, example, activeBranches);
        } finally {
            activeBranches.remove(branch);
        }
    }

    private List<GeneratedExample> applyConditionalBranch(Schema<?> rootSchema, Schema<?> branch,
                                                          GeneratedExample example, Set<Schema<?>> activeBranches) {
        List<GeneratedExample> updated = CatsModelUtils.hasOnlyRequiredOptions(branch)
                ? selectRequiredProperties(branch, List.of(example), rootSchema)
                : List.of(applyConditionalBranchConstraints(rootSchema, branch, example));
        if (!hasConditionalBranch(branch) && CatsUtil.isEmpty(branch.getAllOf())) {
            return updated;
        }
        List<Schema<?>> nested = new ArrayList<>();
        collectConditionalSchemas(branch, nested, Collections.newSetFromMap(new IdentityHashMap<>()));
        List<GeneratedExample> result = updated;
        for (Schema<?> nestedCond : nested) {
            result = result.stream()
                    .flatMap(ex -> applyConditionalSchema(rootSchema, nestedCond, ex, activeBranches).stream())
                    .limit(maxExamples)
                    .toList();
        }
        return result;
    }

    private GeneratedExample applyConditionalBranchConstraints(Schema<?> rootSchema, Schema<?> branch, GeneratedExample example) {
        Optional<CarriedObject> carried = CarriedObject.from(example);
        List<String> branchRequired = Optional.ofNullable(branch.getRequired()).orElse(Collections.emptyList());
        Map<String, Schema> branchProps = Optional.ofNullable(branch.getProperties()).orElse(Collections.emptyMap());
        if (carried.isEmpty() || (branchRequired.isEmpty() && branchProps.isEmpty())) {
            return example;
        }
        Map<String, Object> updatedTarget = copyTargetMap(carried.get().target());
        Set<String> updatedRequired = new LinkedHashSet<>(example.requiredFields());
        for (String req : branchRequired) {
            updatedRequired.add(appendRequiredProperty(currentRequiredProperty, req));
            if (!updatedTarget.containsKey(req)) {
                Schema<?> propSchema = findDeclaredPropertySchema(req, branch, rootSchema);
                if (propSchema != null) {
                    updatedTarget.put(req, resolvePropertyToExample(req, propSchema));
                }
            }
        }
        for (Map.Entry<String, Schema> entry : branchProps.entrySet()) {
            String key = entry.getKey();
            Schema<?> propSchema = entry.getValue();
            if (shouldOverrideConditionalProperty(updatedTarget, key, propSchema)) {
                updatedTarget.put(key, resolvePropertyToExample(key, propSchema));
            }
        }
        return carried.get().rewrap(updatedTarget, updatedRequired);
    }

    private boolean shouldOverrideConditionalProperty(Map<String, Object> target, String key, Schema<?> propSchema) {
        if (propSchema == null || !target.containsKey(key)) {
            return false;
        }
        return toJsonNode(target.get(key))
                .map(node -> !exampleValidator.validate(node, propSchema, ExampleValueValidator.Direction.REQUEST, true).isEmpty())
                .orElse(false);
    }

    private Schema<?> findDeclaredPropertySchema(String propertyName, Schema<?> primary, Schema<?> fallback) {
        Schema<?> fromPrimary = lookupPropertySchema(primary, propertyName, Collections.newSetFromMap(new IdentityHashMap<>()));
        return fromPrimary != null ? fromPrimary
                : lookupPropertySchema(fallback, propertyName, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private Schema<?> lookupPropertySchema(Schema<?> schema, String propertyName, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return null;
        }
        if (resolved.getProperties() != null && resolved.getProperties().containsKey(propertyName)) {
            return resolved.getProperties().get(propertyName);
        }
        if (resolved.getAllOf() != null) {
            for (Schema<?> branch : resolved.getAllOf()) {
                Schema<?> found = lookupPropertySchema(branch, propertyName, visited);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Map<String, Object> copyTargetMap(Map<String, Object> target) {
        return target instanceof SyntheticWrapper ? new SyntheticWrapper(target) : new LinkedHashMap<>(target);
    }

    private static Optional<JsonNode> toJsonNode(Object value) {
        try {
            return Optional.ofNullable(Json.mapper().valueToTree(value));
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    private List<GeneratedExample> populateMissingUndeclaredRequiredProperties(Schema<?> schema, List<GeneratedExample> examples) {
        if (examples.isEmpty() || schema == null || CatsModelUtils.hasOneOf(schema) || CatsModelUtils.hasAnyOf(schema)) {
            return examples;
        }
        Set<String> requiredNames = new LinkedHashSet<>();
        Set<String> declaredKeys = new HashSet<>();
        collectAllOfRequiredAndProperties(schema, requiredNames, declaredKeys, Collections.newSetFromMap(new IdentityHashMap<>()));
        List<String> undeclaredRequired = requiredNames.stream()
                .filter(Predicate.not(declaredKeys::contains))
                .filter(key -> !isDiscriminatorProperty(schema, key) && activeDiscriminatorsFor(key).isEmpty())
                .toList();
        if (undeclaredRequired.isEmpty() || hasClosedAdditionalProperties(schema, Collections.newSetFromMap(new IdentityHashMap<>()))) {
            return examples;
        }
        Schema<?> additionalSchema = findAdditionalPropertiesSchema(schema, Collections.newSetFromMap(new IdentityHashMap<>()));
        return examples.stream()
                .map(example -> addMissingRequiredKeys(example, undeclaredRequired, additionalSchema))
                .toList();
    }

    private record CarriedObject(String carrierKey, Map<String, Object> target, boolean carried) {
        @SuppressWarnings("unchecked")
        static Optional<CarriedObject> from(GeneratedExample example) {
            if (!(example.value() instanceof Map<?, ?> map)) {
                return Optional.empty();
            }
            if (map instanceof SyntheticWrapper && map.size() == 1) {
                String key = String.valueOf(map.keySet().iterator().next());
                return map.get(key) instanceof Map<?, ?> inner
                        ? Optional.of(new CarriedObject(key, (Map<String, Object>) inner, true))
                        : Optional.empty();
            }
            return Optional.of(new CarriedObject(null, (Map<String, Object>) map, false));
        }

        GeneratedExample rewrap(Map<String, Object> updatedTarget, Set<String> requiredFields) {
            Map<String, Object> value = carried ? wrapCarriedMap(carrierKey, updatedTarget) : updatedTarget;
            return new GeneratedExample(value, requiredFields);
        }
    }

    private GeneratedExample addMissingRequiredKeys(GeneratedExample example, List<String> missingKeys, Schema<?> additionalSchema) {
        return CarriedObject.from(example)
                .map(obj -> addMissingRequiredKeysToTarget(example, obj, missingKeys, additionalSchema))
                .orElse(example);
    }

    private GeneratedExample addMissingRequiredKeysToTarget(GeneratedExample example, CarriedObject obj,
                                                            List<String> missingKeys, Schema<?> additionalSchema) {
        List<String> toAdd = missingKeys.stream().filter(key -> !obj.target().containsKey(key)).toList();
        if (toAdd.isEmpty()) {
            return example;
        }
        Map<String, Object> updatedTarget = obj.target() instanceof SyntheticWrapper
                ? new SyntheticWrapper(obj.target()) : new LinkedHashMap<>(obj.target());
        Set<String> updatedRequired = new LinkedHashSet<>(example.requiredFields());
        for (String key : toAdd) {
            Object val = additionalSchema != null ? resolvePropertyToExample(key, additionalSchema) : null;
            updatedTarget.put(key, val != null ? val : StringGenerator.generate(StringGenerator.ALPHANUMERIC_PLUS, 2, 10));
            updatedRequired.add(appendRequiredProperty(currentRequiredProperty, key));
        }
        return obj.rewrap(updatedTarget, updatedRequired);
    }

    private boolean hasClosedAdditionalProperties(Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return false;
        }
        if (isClosedAdditionalProperties(resolved)) {
            return true;
        }
        return resolved.getAllOf() != null && resolved.getAllOf().stream()
                .anyMatch(branch -> hasClosedAdditionalProperties(branch, visited));
    }

    private static boolean isClosedAdditionalProperties(Schema<?> schema) {
        Object additional = schema.getAdditionalProperties();
        return Boolean.FALSE.equals(additional)
                || (additional instanceof Schema<?> s && Boolean.FALSE.equals(s.getBooleanSchemaValue()));
    }

    private Schema<?> findAdditionalPropertiesSchema(Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return null;
        }
        if (resolved.getAdditionalProperties() instanceof Schema<?> addSchema && addSchema.getBooleanSchemaValue() == null) {
            return addSchema;
        }
        if (resolved.getAllOf() != null) {
            for (Schema<?> branch : resolved.getAllOf()) {
                Schema<?> found = findAdditionalPropertiesSchema(branch, visited);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private List<GeneratedExample> enforceMaxProperties(Schema<?> schema, List<GeneratedExample> examples) {
        int maxProps = effectiveMaxProperties(schema, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (maxProps == Integer.MAX_VALUE || examples.isEmpty()) {
            return examples;
        }
        Set<String> directRequired = new LinkedHashSet<>();
        collectAllOfRequiredAndProperties(schema, directRequired, new HashSet<>(), Collections.newSetFromMap(new IdentityHashMap<>()));
        return examples.stream()
                .map(example -> trimExampleToMaxProperties(example, schema, directRequired, maxProps))
                .toList();
    }

    private int effectiveMaxProperties(Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return Integer.MAX_VALUE;
        }
        int max = resolved.getMaxProperties() != null ? resolved.getMaxProperties() : Integer.MAX_VALUE;
        if (resolved.getAllOf() != null) {
            for (Schema<?> branch : resolved.getAllOf()) {
                max = Math.min(max, effectiveMaxProperties(branch, visited));
            }
        }
        return max;
    }

    private GeneratedExample trimExampleToMaxProperties(GeneratedExample example, Schema<?> schema,
                                                        Set<String> directRequired, int maxProps) {
        return CarriedObject.from(example)
                .filter(obj -> obj.target().size() > maxProps)
                .map(obj -> obj.rewrap(trimToMaxProperties(obj.target(), schema, directRequired, maxProps), example.requiredFields()))
                .orElse(example);
    }

    private Map<String, Object> trimToMaxProperties(Map<String, Object> target, Schema<?> schema, Set<String> directRequired, int maxProps) {
        Map<String, Object> trimmed = target instanceof SyntheticWrapper ? new SyntheticWrapper() : new LinkedHashMap<>();
        target.entrySet().stream()
                .filter(entry -> directRequired.contains(entry.getKey())
                        || isDiscriminatorProperty(schema, entry.getKey())
                        || !activeDiscriminatorsFor(entry.getKey()).isEmpty())
                .forEach(entry -> trimmed.put(entry.getKey(), entry.getValue()));
        for (Map.Entry<String, Object> entry : target.entrySet()) {
            if (trimmed.size() >= maxProps) {
                break;
            }
            trimmed.putIfAbsent(entry.getKey(), entry.getValue());
        }
        return trimmed;
    }

    private static boolean hasNonEmptyProperties(Schema<?> schema) {
        return schema != null && schema.getProperties() != null && !schema.getProperties().isEmpty();
    }

    private List<GeneratedExample> resolveAllOfExamples(String name, Schema schema, List<GeneratedExample> examples) {
        List<GeneratedExample> allOfExamples = scalarAllOfConstraints(schema).isEmpty()
                ? resolveAllOfSchemaProperties(schema, name) : defaultExampleFor(name, schema);
        return pruneDisallowedAdditionalProperties(null, schema, applySharedAllOfPropertyConstraints(schema, combineExampleLists(examples, allOfExamples)));
    }

    private List<GeneratedExample> pruneDisallowedAdditionalProperties(String propertyName, Schema<?> schema, List<GeneratedExample> examples) {
        return examples.stream().map(example -> pruneDisallowedAdditionalProperties(propertyName, schema, example)).toList();
    }

    @SuppressWarnings("unchecked")
    private GeneratedExample pruneDisallowedAdditionalProperties(String propertyName, Schema<?> schema, GeneratedExample example) {
        if (!(example.value() instanceof Map<?, ?> map)) {
            return example;
        }
        Set<String> requiredKeys = example.requiredFields().stream()
                .map(path -> path.substring(path.lastIndexOf('#') + 1))
                .collect(Collectors.toSet());
        if (map instanceof SyntheticWrapper && map.size() == 1) {
            String carrierKey = (String) map.keySet().iterator().next();
            return pruneCarriedMap(schema, example, carrierKey, requiredKeys);
        }
        if (isPropertyCarrier(propertyName, schema, map) && map.get(propertyName) instanceof Map<?, ?>) {
            return pruneCarriedMap(schema, example, propertyName, requiredKeys);
        }
        Map<?, ?> pruned = additionalPropertiesPruner.prune(schema, map, requiredKeys);
        return pruned == map ? example : new GeneratedExample(pruned, example.requiredFields());
    }

    @SuppressWarnings("unchecked")
    private GeneratedExample pruneCarriedMap(Schema<?> schema, GeneratedExample example, String carrierKey, Set<String> requiredKeys) {
        Map<String, Object> map = (Map<String, Object>) example.value();
        if (!(map.get(carrierKey) instanceof Map<?, ?> carried)) {
            return example;
        }
        Map<?, ?> prunedCarried = additionalPropertiesPruner.prune(schema, carried, requiredKeys);
        if (prunedCarried == carried) {
            return example;
        }
        Map<String, Object> carrier = map instanceof SyntheticWrapper ? new SyntheticWrapper() : new HashMap<>();
        carrier.putAll(map);
        carrier.put(carrierKey, prunedCarried);
        return new GeneratedExample(carrier, example.requiredFields());
    }

    private boolean isPropertyCarrier(String propertyName, Schema<?> schema, Map<?, ?> map) {
        return propertyName != null && map.containsKey(propertyName)
                && (map instanceof SyntheticWrapper || shouldUnwrapPropertyMap(map, schema, propertyName));
    }

    private List<GeneratedExample> defaultExampleFor(String name, Schema schema) {
        Object resolvedExample = resolvePropertyToExample(name, schema);
        if (resolvedExample == null) {
            return new ArrayList<>();
        }
        return new ArrayList<>(List.of(namedExample(name, resolvedExample)));
    }

    private static GeneratedExample namedExample(String name, Object value) {
        String key = name != null && name.endsWith(".items") ? name.substring(0, name.lastIndexOf('.')) : name;
        return GeneratedExample.of(new SyntheticWrapper(key, value));
    }

    /**
     * Returns all required fields declared by a schema. This is used only when a request example replaces the generated payload and
     * therefore cannot be associated with one of the generated composition variants.
     *
     * @param modelName the schema name
     * @return required field paths, using {@code #} as the nesting separator
     */
    public List<String> getRequiredFields(String modelName) {
        return getRequiredFields(modelName, null);
    }

    /**
     * Returns required fields declared by a schema for a concrete example payload, resolving discriminator subtypes
     * and {@code oneOf}/{@code anyOf} branches against the example JSON.
     *
     * @param modelName   the schema name
     * @param exampleJson the serialized example payload, or {@code null} for schema-only collection
     * @return required field paths, using {@code #} as the nesting separator
     */
    public List<String> getRequiredFields(String modelName, String exampleJson) {
        Schema<?> raw = globalContext.getSchemaMap().get(modelName);
        Schema<?> schema = raw != null ? raw : globalContext.getSchemaFromReference(modelName);
        if (schema == null) {
            return List.of();
        }
        JsonElement exampleNode = parseExampleJson(exampleJson);
        return List.copyOf(collectRequiredFields(schema, exampleNode, "", Collections.newSetFromMap(new IdentityHashMap<>())));
    }

    /**
     * Resolves per-variant property schemas for a concrete example payload, preserving branch-specific
     * constraints when {@code oneOf}/{@code anyOf} options declare the same property with different rules.
     *
     * @param modelName            the schema name
     * @param exampleJson          the serialized example payload
     * @param baseRequestDataTypes the baseline request property types map
     * @return per-variant property types map for {@code exampleJson}
     */
    public Map<String, Schema> resolvePropertyTypes(String modelName, String exampleJson, Map<String, Schema> baseRequestDataTypes) {
        Schema<?> raw = globalContext.getSchemaMap().get(modelName);
        Schema<?> schema = raw != null ? raw : globalContext.getSchemaFromReference(modelName);
        return variantPropertyTypeResolver.resolve(schema, exampleJson, baseRequestDataTypes);
    }

    private static JsonElement parseExampleJson(String exampleJson) {
        if (StringUtils.isBlank(exampleJson) || !JsonUtils.isValidJson(exampleJson)) {
            return null;
        }
        return JsonUtils.parseAsJsonElement(exampleJson);
    }

    private List<GeneratedExample> handleAnyOrOneOf(String name, Schema schema, List<GeneratedExample> parentPropertyExamples, List<GeneratedExample> examples) {
        List<GeneratedExample> baseExamples = !parentPropertyExamples.isEmpty() ? parentPropertyExamples : examples;
        if (!baseExamples.isEmpty() && CatsModelUtils.hasOnlyRequiredOptions(schema)) {
            List<GeneratedExample> selected = selectRequiredProperties(schema, baseExamples);
            return !parentPropertyExamples.isEmpty() ? combineExampleLists(examples, selected) : selected;
        }
        List<GeneratedExample> oneOfAnyOfExamples = resolveAnyOfOneOfSchemaProperties(name, schema);
        if (parentPropertyExamples.isEmpty()) {
            return combineExampleLists(examples, oneOfAnyOfExamples.stream().limit(maxExamples).toList());
        }
        return combineExampleLists(examples, mergeOneOfWithParentExamples(oneOfAnyOfExamples, parentPropertyExamples));
    }

    /**
     * The options declare no properties of their own, they only say which properties of the parent must be sent together.
     * All parent properties satisfy any {@code anyOf} option, while {@code oneOf} needs the properties of the other options removed.
     */
    private List<GeneratedExample> selectRequiredProperties(Schema<?> schema, List<GeneratedExample> parentExamples) {
        return selectRequiredProperties(schema, parentExamples, schema);
    }

    private List<GeneratedExample> selectRequiredProperties(Schema<?> schema, List<GeneratedExample> parentExamples, Schema<?> propertySource) {
        List<Set<String>> options = requiredOptions(schema);
        boolean oneOf = CatsModelUtils.hasOneOf(schema);
        return (oneOf ? options : options.subList(0, 1)).stream()
                .flatMap(option -> selectOption(parentExamples, option,
                        oneOf ? requiredByOthers(schema, propertySource, options, option) : Set.of(), propertySource))
                .limit(maxExamples)
                .toList();
    }

    private static List<Set<String>> requiredOptions(Schema<?> schema) {
        List<Set<String>> options = CatsModelUtils.getChoiceBranches(schema).stream()
                .<Schema<?>>map(option -> option)
                .<Set<String>>map(option -> new LinkedHashSet<>(option.getRequired()))
                .toList();
        if (schema.getProperties() == null) {
            return options;
        }
        List<Set<String>> declared = options.stream().filter(schema.getProperties().keySet()::containsAll).toList();
        return declared.isEmpty() ? options : declared;
    }

    private static Set<String> requiredByOthers(Schema<?> schema, Schema<?> parentSchema,
                                                List<Set<String>> options, Set<String> selected) {
        Set<String> others = options.stream().flatMap(Set::stream).collect(Collectors.toSet());
        others.removeAll(selected);
        Optional.ofNullable(schema.getRequired()).ifPresent(others::removeAll);
        if (parentSchema != null && parentSchema != schema) {
            Optional.ofNullable(parentSchema.getRequired()).ifPresent(others::removeAll);
        }
        return others;
    }

    private record RequiredOptionSelection(Set<String> keys, Set<String> paths, Set<String> excluded, Schema<?> propertySource) {
    }

    private Stream<GeneratedExample> selectOption(List<GeneratedExample> parentExamples, Set<String> option,
                                                  Set<String> excluded, Schema<?> propertySource) {
        Set<String> optionFields = option.stream()
                .map(required -> appendRequiredProperty(currentRequiredProperty, required))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        RequiredOptionSelection selection = new RequiredOptionSelection(option, optionFields, excluded, propertySource);
        return parentExamples.stream().map(parent -> withRequiredFields(parent, selection));
    }

    private GeneratedExample withRequiredFields(GeneratedExample parent, RequiredOptionSelection selection) {
        Optional<CarriedObject> carried = CarriedObject.from(parent);
        if (carried.isEmpty()) {
            return parent;
        }
        Map<String, Object> properties = copyTargetMap(carried.get().target());
        properties.keySet().removeAll(selection.excluded());
        for (String key : selection.keys()) {
            if (!properties.containsKey(key)) {
                Schema<?> propSchema = lookupPropertySchema(selection.propertySource(), key, Collections.newSetFromMap(new IdentityHashMap<>()));
                if (propSchema != null) {
                    properties.put(key, resolvePropertyToExample(key, propSchema));
                }
            }
        }
        Set<String> requiredFields = new LinkedHashSet<>(parent.requiredFields());
        selection.excluded().stream()
                .map(key -> appendRequiredProperty(currentRequiredProperty, key))
                .forEach(excludedPath -> requiredFields.removeIf(req -> req.equals(excludedPath) || req.startsWith(excludedPath + "#")));
        requiredFields.addAll(selection.paths());
        return carried.get().rewrap(properties, requiredFields);
    }

    private List<GeneratedExample> mergeOneOfWithParentExamples(List<GeneratedExample> oneOfAnyOfExamples,
                                                                List<GeneratedExample> parentPropertyExamples) {
        if (oneOfAnyOfExamples.isEmpty()) {
            return parentPropertyExamples;
        }
        List<GeneratedExample> mergedExamples = new ArrayList<>();
        for (GeneratedExample oneOfExample : oneOfAnyOfExamples) {
            for (GeneratedExample parentExample : parentPropertyExamples) {
                if (mergedExamples.size() >= maxExamples) {
                    return mergedExamples;
                }
                mergedExamples.add(mergeParentIntoUnionVariant(oneOfExample, parentExample));
            }
        }
        return mergedExamples;
    }

    private GeneratedExample mergeParentIntoUnionVariant(GeneratedExample variantExample, GeneratedExample parentExample) {
        Set<String> mergedRequired = unionRequiredFields(variantExample, parentExample);
        Map<String, Object> parentProps = CarriedObject.from(parentExample)
                .map(CarriedObject::target)
                .orElseGet(Map::of);
        return CarriedObject.from(variantExample)
                .map(obj -> {
                    Map<String, Object> merged = new LinkedHashMap<>(obj.target());
                    parentProps.forEach(merged::putIfAbsent);
                    return obj.rewrap(merged, mergedRequired);
                })
                .orElse(variantExample);
    }

    private Map formatExampleAsMap(Object fromExample) {
        if (!(fromExample instanceof Map) && !(fromExample instanceof ObjectNode)) {
            Map<String, Object> example = new HashMap<>();
            example.put(null, fromExample);
            return example;
        }
        return (Map) preserveExplicitNulls(fromExample);
    }

    /**
     * Deep-copies an example into plain maps/lists, keeping explicit JSON {@code null} values as {@link NullNode}
     * so they are neither dropped during serialization nor mistaken for absent keys during validation.
     */
    private static Object preserveExplicitNulls(Object value) {
        return switch (value) {
            case null -> NullNode.getInstance();
            case JsonNode node when node.isNull() -> NullNode.getInstance();
            case JsonNode node when node.isContainerNode() ->
                    preserveExplicitNulls(JsonUtils.getSimpleObjectMapper().convertValue(node, Object.class));
            case Map<?, ?> map -> {
                Map<Object, Object> copy = new LinkedHashMap<>();
                map.forEach((key, item) -> copy.put(key, preserveExplicitNulls(item)));
                yield copy;
            }
            case Collection<?> collection -> collection.stream().map(OpenAPIModelGeneratorV2::preserveExplicitNulls).toList();
            default -> value;
        };
    }

    private List<GeneratedExample> traverseSchemaProperties(Schema schema, String name) {
        return traverseSchemaProperties(schema, name, false);
    }

    private List<GeneratedExample> traverseSchemaProperties(Schema schema, String name, boolean skipDiscriminator) {
        logger.trace("traverseSchemaProperties for schema {}, skipDiscriminator: {}", name, skipDiscriminator);
        List<GeneratedExample> examples = new ArrayList<>();

        Set<String> composedRequirements = resolveComposedRequiredFields(schema);
        Set<Map.Entry<String, Schema>> properties = schema.getProperties().entrySet();
        Set<String> requiredProperties = new HashSet<>(Optional.ofNullable(schema.getRequired()).orElse(Collections.emptyList()));
        for (Map.Entry<String, Schema> entry : properties) {
            String propertyName = entry.getKey();
            Schema property = entry.getValue();
            String requiredPropertyPath = appendRequiredProperty(currentRequiredProperty, propertyName);
            boolean isRequired = isPropertyRequired(propertyName, requiredPropertyPath, requiredProperties, composedRequirements);

            if (shouldSkipProperty(schema, propertyName, isRequired, skipDiscriminator)) {
                continue;
            }
            currentPropertiesDepth++;

            List<GeneratedExample> propertyExamples = resolveTraversedPropertyExamples(schema, name, propertyName, property, isRequired);
            if (!propertyExamples.isEmpty()) {
                examples = combineExamples(examples, propertyName, property, propertyExamples, requiredPropertyPath, isRequired);
                currentPropertiesDepth--;
            }
        }
        examples.forEach(example -> normalizeNumericPairRelationships(asMap(example), schema.getProperties()));

        return examples;
    }

    private Set<String> resolveComposedRequiredFields(Schema schema) {
        return requiredPropertiesOnly && schema.getAllOf() != null
                ? collectAllOfRequiredFields(schema, currentRequiredProperty) : Set.of();
    }

    private boolean isPropertyRequired(String propertyName, String requiredPropertyPath,
                                       Set<String> requiredProperties, Set<String> composedRequirements) {
        return requiredProperties.contains(propertyName)
                || compactAllOfRequirements.contains(requiredPropertyPath)
                || composedRequirements.contains(requiredPropertyPath);
    }

    private boolean shouldSkipProperty(Schema schema, String propertyName, boolean isRequired, boolean skipDiscriminator) {
        // Cap total cyclic/empty property expansions across self-referential response schemas,
        // while still allowing required sibling properties to be populated.
        boolean depthCapped = currentPropertiesDepth >= REQUEST_TOTAL_DEPTH
                && (!isRequired || currentPropertiesDepth >= REQUEST_TOTAL_DEPTH * 4);
        return depthCapped
                || omitsOptionalPropertyOfRepeatedSchema(schema, propertyName, isRequired)
                || leavesDiscriminatorToVariants(schema, propertyName, skipDiscriminator);
    }

    private List<GeneratedExample> resolveTraversedPropertyExamples(Schema schema, String name, String propertyName,
                                                                    Schema property, boolean isRequired) {
        if (schema.getDiscriminator() != null && schema.getDiscriminator().getPropertyName().equalsIgnoreCase(propertyName)) {
            Object discriminatorExample = matchToEnumOrEmpty(currentSchemaNameOr(name), property, propertyName, schema);
            globalContext.recordDiscriminator(currentProperty, schema.getDiscriminator(), List.of(discriminatorExample));
            recordRequestSchema(currentProperty + "#" + propertyName, withMappingValues(property, schema.getDiscriminator()));
            return List.of(GeneratedExample.of(discriminatorExample));
        }
        return resolveDeclaredProperty(propertyName, property, isRequired);
    }

    private String currentSchemaNameOr(String name) {
        return currentSchemaName != null ? currentSchemaName : name;
    }

    private static Schema<?> withMappingValues(Schema<?> property, Discriminator discriminator) {
        if (!hasNonEmptyMapping(discriminator) || property.get$ref() != null) {
            return property;
        }
        List<Object> mappingKeys = new ArrayList<>(discriminator.getMapping().keySet());
        if (!CatsUtil.isEmpty(property.getEnum())
                && mappingKeys.stream().anyMatch(key -> !isAllowedByDeclaredEnum(Objects.toString(key, ""), property))) {
            return property;
        }
        Schema<Object> restricted = (Schema<Object>) CatsModelUtils.copySchema(property);
        restricted.setEnum(mappingKeys);
        return restricted;
    }

    private boolean omitsOptionalPropertyOfRepeatedSchema(Schema<?> schema, String propertyName, boolean isRequired) {
        return requiredPropertiesOnly && !isRequired && !isDiscriminatorProperty(schema, propertyName);
    }

    private static boolean isDiscriminatorProperty(Schema<?> schema, String propertyName) {
        return schema.getDiscriminator() != null && propertyName.equalsIgnoreCase(schema.getDiscriminator().getPropertyName());
    }

    /**
     * The value of a union discriminator depends on the selected variant, so the parent does not generate it.
     */
    private static boolean leavesDiscriminatorToVariants(Schema<?> schema, String propertyName, boolean skipDiscriminator) {
        return isDiscriminatorProperty(schema, propertyName) && (skipDiscriminator
                || ((CatsModelUtils.hasOneOf(schema) || CatsModelUtils.hasAnyOf(schema)) && !CatsModelUtils.hasOnlyRequiredOptions(schema)));
    }

    private void normalizeNumericPairRelationships(Map<String, Object> map, Map<String, Schema> properties) {
        if (map == null || map.size() < 2) {
            return;
        }
        List<String> numericKeys = map.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getValue() instanceof Number)
                .filter(entry -> !hasFixedEnumOrConst(properties, entry.getKey()))
                .map(Map.Entry::getKey)
                .toList();
        for (String lowerKey : numericKeys) {
            for (String upperKey : numericKeys) {
                swapIfOutOfOrder(map, lowerKey, upperKey, properties);
            }
        }
    }

    private boolean hasFixedEnumOrConst(Map<String, Schema> properties, String key) {
        Schema<?> propSchema = resolvePropertySchema(properties, key);
        return propSchema != null && (propSchema.getConst() != null || !CatsUtil.isEmpty(propSchema.getEnum()));
    }

    private void swapIfOutOfOrder(Map<String, Object> map, String lowerKey, String upperKey, Map<String, Schema> properties) {
        if (lowerKey.equals(upperKey) || !isLowerBoundOf(lowerKey, upperKey)) {
            return;
        }
        Number lowerVal = (Number) map.get(lowerKey);
        Number upperVal = (Number) map.get(upperKey);
        if (lowerVal != null && upperVal != null
                && isIntegralNumber(lowerVal) == isIntegralNumber(upperVal)
                && lowerVal.doubleValue() > upperVal.doubleValue()
                && withinDeclaredNumericSchema(properties, lowerKey, upperVal)
                && withinDeclaredNumericSchema(properties, upperKey, lowerVal)) {
            map.put(lowerKey, upperVal);
            map.put(upperKey, lowerVal);
        }
    }

    private boolean withinDeclaredNumericSchema(Map<String, Schema> properties, String key, Number candidate) {
        Schema<?> propSchema = resolvePropertySchema(properties, key);
        if (propSchema == null) {
            return true;
        }
        List<Schema> alternatives = Optional.ofNullable(propSchema.getOneOf()).orElse(Optional.ofNullable(propSchema.getAnyOf()).orElse(List.of()));
        if (!alternatives.isEmpty() && alternatives.stream().map(this::resolveSchemaReference)
                .filter(option -> CatsModelUtils.isIntegerSchema(option) || CatsModelUtils.isNumberSchema(option))
                .noneMatch(option -> NumericSchemaIntersection.matches(candidate, List.of(option)))) {
            return false;
        }
        List<Schema<?>> composed = scalarAllOfConstraints(propSchema);
        return NumericSchemaIntersection.matches(candidate, composed.isEmpty() ? List.of(propSchema) : composed);
    }

    private Schema<?> resolvePropertySchema(Map<String, Schema> properties, String key) {
        if (properties == null) {
            return null;
        }
        Schema<?> propSchema = properties.get(key);
        return propSchema != null && propSchema.get$ref() != null
                ? globalContext.getSchemaFromReference(propSchema.get$ref())
                : propSchema;
    }

    private static boolean isIntegralNumber(Number number) {
        return number instanceof Integer || number instanceof Long || number instanceof Short || number instanceof Byte;
    }

    private static boolean isLowerBoundOf(String candidateLower, String candidateUpper) {
        String lower = WordUtils.normalizeLeaf(candidateLower);
        String upper = WordUtils.normalizeLeaf(candidateUpper);
        if (lower.equals(upper) || upper.length() < 3) {
            return false;
        }
        for (String[] pair : NUMERIC_BOUND_PREFIX_PAIRS) {
            if (lower.startsWith(pair[0]) && upper.startsWith(pair[1]) &&
                    lower.substring(pair[0].length()).equals(upper.substring(pair[1].length()))) {
                return true;
            }
        }
        String upperStem = upper.startsWith("total") && upper.length() > 5 ? upper.substring(5) : upper;
        if (lower.equals("per" + upperStem)) {
            return false;
        }
        return lower.length() > upperStem.length() + 2 && lower.endsWith(upperStem);
    }

    private List<GeneratedExample> resolveAllOfSchemaProperties(Schema schema, String propertyName) {
        logger.trace("resolveAllOfSchemaProperties for schema {}", propertyName);
        List<GeneratedExample> examples = new ArrayList<>();
        keepOriginalSchema(propertyName, schema);

        Schema parentWithDiscriminator = Optional.ofNullable(firstSchemaWithDiscriminator(schema.getAllOf()))
                .orElse(schema.getDiscriminator() != null ? schema : null);
        String discriminatorPropertyName = parentWithDiscriminator == null ? null
                : parentWithDiscriminator.getDiscriminator().getPropertyName();

        Discriminator allOfDiscriminator = parentWithDiscriminator == null ? null : parentWithDiscriminator.getDiscriminator();
        boolean pushedDiscriminator = allOfDiscriminator != null && !allOfDiscriminator.equals(activeDiscriminators.peek());
        if (pushedDiscriminator) {
            activeDiscriminators.push(allOfDiscriminator);
        }
        IdentityHashMap<Schema<?>, Discriminator> previousSubDiscriminators = propagateDiscriminatorToAllOfSubSchemas(schema, allOfDiscriminator);
        try {
            List<Schema> schemas = schema.getAllOf().stream()
                    .filter(iteratingSchema -> !isNullSchema((Schema<?>) iteratingSchema))
                    .filter(iteratingSchema -> schema.getAllOf().size() == 1
                            || !CatsModelUtils.isEmptyObjectSchema((Schema<?>) iteratingSchema)
                            || ((Schema<?>) iteratingSchema).getMinProperties() != null)
                    .toList();
            Set<String> allOfRequiredFields = collectAllOfRequiredFields(schema, currentRequiredProperty);
            mergeAllOfBranches(propertyName, schemas, examples, allOfRequiredFields);

            // If a discriminator was found, ensure it's populated with the correct value
            if (discriminatorPropertyName != null && !examples.isEmpty()) {
                applyDiscriminatorValue(propertyName, parentWithDiscriminator, discriminatorPropertyName, examples);
            }
            if (!allOfRequiredFields.isEmpty()) {
                examples = examples.stream()
                        .map(ex -> {
                            Set<String> mergedReq = new LinkedHashSet<>(ex.requiredFields());
                            mergedReq.addAll(allOfRequiredFields);
                            return new GeneratedExample(ex.value(), mergedReq);
                        })
                        .toList();
            }
        } finally {
            restoreDiscriminators(previousSubDiscriminators);
            if (pushedDiscriminator) {
                activeDiscriminators.pop();
            }
        }

        return examples;
    }

    private void mergeAllOfBranches(String propertyName, List<Schema> schemas, List<GeneratedExample> examples,
                                    Set<String> requiredFields) {
        // A branch can require a property declared by a sibling. Keep its full path while pruning repeated refs.
        Set<String> previous = compactAllOfRequirements;
        if (compactMode && !requiredFields.isEmpty()) {
            compactAllOfRequirements = new HashSet<>(previous);
            compactAllOfRequirements.addAll(requiredFields);
        }
        try {
            for (Schema subSchema : schemas) {
                mergeAllOfExamples(generateExamplesForSchema(propertyName, subSchema, SchemaUsage.inheritedBy(currentSchemaName)), examples);
            }
        } finally {
            compactAllOfRequirements = previous;
        }
    }

    private IdentityHashMap<Schema<?>, Discriminator> propagateDiscriminatorToAllOfSubSchemas(Schema<?> schema, Discriminator discriminator) {
        IdentityHashMap<Schema<?>, Discriminator> previousDiscriminators = new IdentityHashMap<>();
        if (discriminator == null || schema.getAllOf() == null) {
            return previousDiscriminators;
        }
        for (Schema<?> allOfSchema : schema.getAllOf()) {
            Schema<?> resolvedSchema = allOfSchema.get$ref() != null
                    ? globalContext.getSchemaFromReference(allOfSchema.get$ref())
                    : allOfSchema;
            if (resolvedSchema != null && resolvedSchema.getDiscriminator() == null
                    && resolvedSchema.getProperties() != null
                    && resolvedSchema.getProperties().keySet().stream().anyMatch(discriminator.getPropertyName()::equalsIgnoreCase)) {
                previousDiscriminators.put(resolvedSchema, null);
                resolvedSchema.setDiscriminator(discriminator);
            }
        }
        return previousDiscriminators;
    }

    private Schema firstSchemaWithDiscriminator(List<?> schemas) {
        for (Object allOfSchemaObj : schemas) {
            Schema allOfSchema = (Schema) allOfSchemaObj;
            Schema resolvedSchema = allOfSchema.get$ref() != null
                    ? globalContext.getSchemaFromReference(allOfSchema.get$ref())
                    : allOfSchema;
            if (resolvedSchema != null && resolvedSchema.getDiscriminator() != null) {
                return resolvedSchema;
            }
        }
        return null;
    }

    private void mergeAllOfExamples(List<GeneratedExample> subExamples, List<GeneratedExample> examples) {
        if (subExamples.isEmpty()) {
            return;
        }
        // Every object alternative must also satisfy the preceding allOf branches.
        boolean combine = !examples.isEmpty() && objectExamples(examples) && objectExamples(subExamples);
        List<GeneratedExample> merged = combine ? crossMergeAllOfExamples(subExamples, examples)
                : subExamples.stream().limit(maxExamples).toList();
        examples.clear();
        examples.addAll(merged);
    }

    private static boolean objectExamples(List<GeneratedExample> examples) {
        return examples.stream().allMatch(example -> example.value() instanceof Map<?, ?>);
    }

    private List<GeneratedExample> crossMergeAllOfExamples(List<GeneratedExample> subExamples,
                                                           List<GeneratedExample> existingExamples) {
        List<GeneratedExample> merged = new ArrayList<>();
        for (GeneratedExample subExample : subExamples) {
            for (GeneratedExample existingExample : existingExamples) {
                if (merged.size() >= maxExamples) {
                    return merged;
                }
                merged.add(mergeExamples(existingExample, subExample));
            }
        }
        return merged;
    }

    private void applyDiscriminatorValue(String propertyName, Schema parentWithDiscriminator,
                                          String discriminatorPropertyName, List<GeneratedExample> examples) {
        Schema<?> propertySchema = resolveDiscriminatorPropertySchema(parentWithDiscriminator, discriminatorPropertyName);
        String discriminatorValue = matchToEnumOrEmpty(
                currentSchemaNameOr(propertyName),
                propertySchema,
                discriminatorPropertyName,
                parentWithDiscriminator).toString();

        for (GeneratedExample generatedExample : examples) {
            Map<String, Object> example = asMap(generatedExample);
            // Only set if not already set or if it's empty
            Object currentValue = example.get(discriminatorPropertyName);
            if (currentValue == null || currentValue.toString().isEmpty()) {
                example.put(discriminatorPropertyName, discriminatorValue);
            }
        }
    }

    private static Schema<?> resolveDiscriminatorPropertySchema(Schema<?> parentWithDiscriminator,
                                                                String discriminatorPropertyName) {
        if (parentWithDiscriminator == null) {
            return new Schema<>();
        }
        if (parentWithDiscriminator.getProperties() != null) {
            Schema<?> prop = parentWithDiscriminator.getProperties().get(discriminatorPropertyName);
            if (prop != null) {
                return prop;
            }
        }
        return parentWithDiscriminator;
    }


    private List<GeneratedExample> resolveAnyOfOneOfSchemaProperties(String propertyName, Schema<?> schema) {
        if (isInlineStringChoice(schema)) {
            return generateStringChoices(propertyName, schema).stream().map(GeneratedExample::of).toList();
        }
        return resolveUnionVariants(propertyName, schema);
    }

    private List<GeneratedExample> resolveUnionVariants(String propertyName, Schema<?> schema) {
        logger.trace("resolveAnyOfOneOfSchemaProperties for schema {}", propertyName);
        IdentityHashMap<Schema<?>, Discriminator> previousDiscriminators = mapDiscriminator(schema, CatsModelUtils.getChoiceBranches(schema));
        boolean pushedDiscriminator = schema.getDiscriminator() != null;
        if (pushedDiscriminator) {
            activeDiscriminators.push(schema.getDiscriminator());
        }
        List<GeneratedExample> examples = new ArrayList<>();
        boolean pushedUnionContext = false;
        try {
            List<Schema> branches = CatsModelUtils.getChoiceBranches(schema);
            List<Schema> nonNullBranches = branches.stream().filter(iteratingSchema -> !isNullSchema(iteratingSchema)).toList();
            List<Schema> schemas = activeMappingUnions.contains(schema) ? nonNullBranches
                    : CatsModelUtils.filterPolymorphicBaseSchemas(nonNullBranches, globalContext::getSchemaFromReference);
            schemas = filterUnsatisfiableUnionBranches(schemas);
            schemas = filterUnconstrainedEmptyUnionBranches(schema, schemas);
            if (schemas.isEmpty() && branches.stream().anyMatch(this::isExplicitNullSchema)) {
                examples.add(namedExample(propertyName, NullNode.getInstance()));
            }
            List<String> siblingNames = extractRefSimpleNames(schemas);
            if (!siblingNames.isEmpty()) {
                activeUnionContexts.push(new ActiveUnionContext(schema, siblingNames, shortCacheKey("_u_" + siblingNames)));
                pushedUnionContext = true;
            }

            for (Schema subSchema : schemas) {
                if (examples.size() >= maxExamples) {
                    break;
                }
                appendVariantExamples(propertyName, schema, subSchema, examples);
            }
        } finally {
            if (pushedUnionContext) {
                activeUnionContexts.pop();
            }
            if (pushedDiscriminator) {
                activeDiscriminators.pop();
            }
            restoreDiscriminators(previousDiscriminators);
        }

        return withComposedRequiredFields(schema, examples);
    }

    private List<GeneratedExample> withComposedRequiredFields(Schema<?> schema, List<GeneratedExample> examples) {
        Set<String> composedRequiredFields = Optional.ofNullable(schema.getRequired()).orElse(Collections.emptyList()).stream()
                .map(required -> appendRequiredProperty(currentRequiredProperty, required))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (composedRequiredFields.isEmpty()) {
            return examples;
        }
        return examples.stream()
                .map(example -> {
                    Set<String> requiredFields = new LinkedHashSet<>(example.requiredFields());
                    requiredFields.addAll(composedRequiredFields);
                    return new GeneratedExample(example.value(), requiredFields);
                })
                .toList();
    }

    private List<Schema> filterUnsatisfiableUnionBranches(List<Schema> schemas) {
        if (schemas.size() <= 1) {
            return schemas;
        }
        List<Schema> satisfiable = schemas.stream()
                .filter(branch -> !isUnsatisfiableClosedComposedSchema(branch, Collections.newSetFromMap(new IdentityHashMap<>()))
                        && !isUnsatisfiablePatternSchema(branch))
                .toList();
        return satisfiable.isEmpty() ? schemas : satisfiable;
    }

    private List<Schema> filterUnconstrainedEmptyUnionBranches(Schema<?> parentSchema, List<Schema> schemas) {
        if (schemas.size() <= 1) {
            return schemas;
        }
        List<Schema> constrained = schemas.stream()
                .filter(branch -> !isUnconstrainedEmptySchema(branch))
                .toList();
        List<Schema> candidates = constrained.isEmpty() ? schemas : constrained;
        return filterEmptyObjectUnionBranches(parentSchema, candidates);
    }

    private List<Schema> filterEmptyObjectUnionBranches(Schema<?> parentSchema, List<Schema> schemas) {
        if (schemas.size() <= 1 || parentSchema.getDiscriminator() != null) {
            return schemas;
        }
        List<Schema> populated = schemas.stream()
                .filter(branch -> !isEmptyObjectSchema(branch))
                .toList();
        if (populated.isEmpty() || populated.size() == schemas.size()) {
            return schemas;
        }
        boolean safeToDrop = !CatsModelUtils.hasOneOf(parentSchema)
                || populated.stream().noneMatch(this::mayMatchObjectValue);
        return safeToDrop ? populated : schemas;
    }

    private boolean isUnconstrainedEmptySchema(Schema<?> schema) {
        Schema<?> resolved = resolveSchemaReference(schema);
        return resolved != null
                && resolved.get$ref() == null
                && CatsModelUtils.getPrimaryType(resolved) == null
                && hasNoSchemaConstraints(resolved);
    }

    private boolean isEmptyObjectSchema(Schema<?> schema) {
        Schema<?> resolved = resolveSchemaReference(schema);
        return resolved != null
                && resolved.get$ref() == null
                && "object".equals(CatsModelUtils.getPrimaryType(resolved))
                && hasNoSchemaConstraints(resolved);
    }

    private boolean mayMatchObjectValue(Schema<?> schema) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null) {
            return true;
        }
        return CatsModelUtils.getPrimaryType(resolved) == null
                || isObjectLikeSchema(resolved)
                || CatsModelUtils.isComposedSchema(resolved);
    }

    private static boolean hasNoSchemaConstraints(Schema<?> resolved) {
        return CatsUtil.isEmpty(resolved.getProperties())
                && CatsUtil.isEmpty(resolved.getPatternProperties())
                && CatsUtil.isEmpty(resolved.getAllOf())
                && CatsUtil.isEmpty(resolved.getOneOf())
                && CatsUtil.isEmpty(resolved.getAnyOf())
                && resolved.getItems() == null
                && resolved.getAdditionalProperties() == null
                && CatsUtil.isEmpty(resolved.getEnum())
                && resolved.getConst() == null
                && resolved.getExample() == null
                && CatsUtil.isEmpty(resolved.getExamples())
                && resolved.getDefault() == null
                && resolved.getMinProperties() == null
                && resolved.getMaxProperties() == null
                && resolved.getNot() == null
                && resolved.getIf() == null
                && CatsUtil.isEmpty(resolved.getRequired());
    }

    private boolean isUnsatisfiablePatternSchema(Schema<?> schema) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || resolved.getPattern() == null) {
            return false;
        }
        String pattern = resolved.getPattern();
        return ".^".equals(pattern) || "$^".equals(pattern);
    }

    private boolean isUnsatisfiableClosedComposedSchema(Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return false;
        }
        if (isClosedAdditionalProperties(resolved)
                && CatsUtil.isEmpty(resolved.getProperties())
                && CatsUtil.isEmpty(resolved.getPatternProperties())
                && (requiresAtLeastOneProperty(resolved, Collections.newSetFromMap(new IdentityHashMap<>()))
                        || composedBranchesDeclareProperties(resolved, Collections.newSetFromMap(new IdentityHashMap<>())))) {
            return true;
        }
        return resolved.getAllOf() != null && resolved.getAllOf().stream()
                .anyMatch(branch -> isUnsatisfiableClosedComposedSchema(branch, visited));
    }

    private boolean composedBranchesDeclareProperties(Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return false;
        }
        if (resolved.getAllOf() != null && resolved.getAllOf().stream()
                .anyMatch(branch -> branchDeclaresProperties(branch, visited))) {
            return true;
        }
        List<Schema> choiceBranches = CatsModelUtils.hasOneOf(resolved) ? resolved.getOneOf() : resolved.getAnyOf();
        return !CatsUtil.isEmpty(choiceBranches)
                && choiceBranches.stream().anyMatch(branch -> branchDeclaresProperties(branch, visited));
    }

    private boolean branchDeclaresProperties(Schema<?> branch, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(branch);
        if (resolved == null) {
            return false;
        }
        return hasNonEmptyProperties(resolved) || composedBranchesDeclareProperties(resolved, visited);
    }

    private boolean requiresAtLeastOneProperty(Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return false;
        }
        if (!CatsUtil.isEmpty(resolved.getRequired())
                || (resolved.getMinProperties() != null && resolved.getMinProperties() > 0)) {
            return true;
        }
        if (resolved.getAllOf() != null
                && resolved.getAllOf().stream().anyMatch(branch -> requiresAtLeastOneProperty(branch, visited))) {
            return true;
        }
        List<Schema> choiceBranches = CatsModelUtils.hasOneOf(resolved) ? resolved.getOneOf() : resolved.getAnyOf();
        return !CatsUtil.isEmpty(choiceBranches)
                && choiceBranches.stream().allMatch(branch -> requiresAtLeastOneProperty(branch, visited));
    }

    private void appendVariantExamples(String propertyName, Schema<?> parentSchema, Schema subSchema,
                                       List<GeneratedExample> examples) {
        if (hasValidRef(subSchema)) {
            appendReferencedVariantExamples(propertyName, parentSchema, subSchema, examples);
            return;
        }
        for (GeneratedExample generatedExample : generateExamplesForSchema(propertyName, subSchema)) {
            if (examples.size() >= maxExamples) {
                return;
            }
            examples.add(applyUnionDiscriminatorIfMissing(parentSchema, null, generatedExample));
        }
    }

    private void appendReferencedVariantExamples(String propertyName, Schema<?> parentSchema, Schema<?> subSchema,
                                                 List<GeneratedExample> examples) {
        Schema<?> resolved = globalContext.getSchemaFromReference(subSchema.get$ref());
        if (resolved == null) {
            return;
        }
        String schemaName = CatsModelUtils.getSimpleRefUsingOAT(subSchema.get$ref());
        List<GeneratedExample> variantExamples = generateExamplesForSchema(schemaName, resolved, SchemaUsage.SELECTED_VARIANT);
        if (variantExamples.isEmpty() && isMarkerVariantOf(resolved, parentSchema)) {
            variantExamples = List.of(GeneratedExample.of(new LinkedHashMap<>()));
        }
        for (GeneratedExample variantExample : variantExamples) {
            if (examples.size() >= maxExamples) {
                return;
            }
            GeneratedExample wrapped = wrapReferencedVariant(propertyName, schemaName, resolved, variantExample);
            examples.add(applyUnionDiscriminatorIfMissing(parentSchema, schemaName, wrapped));
        }
    }

    private boolean isMarkerVariantOf(Schema<?> variant, Schema<?> parentSchema) {
        if (parentSchema.getDiscriminator() == null || hasNonEmptyProperties(variant)
                || (variant.getRequired() != null && !variant.getRequired().isEmpty())) {
            return false;
        }
        if (CatsModelUtils.isEmptyObjectSchema(variant)) {
            return true;
        }
        return variant.getAllOf() != null && !variant.getAllOf().isEmpty()
                && variant.getAllOf().stream().allMatch(part -> isEmptyOrActiveSchema(part, parentSchema));
    }

    private boolean isEmptyOrActiveSchema(Schema<?> part, Schema<?> parentSchema) {
        Schema<?> resolved = resolveSchemaReference(part);
        return resolved == parentSchema || activeComposedSchemas.contains(resolved)
                || CatsModelUtils.isEmptyObjectSchema(resolved);
    }

    private GeneratedExample applyUnionDiscriminatorIfMissing(Schema<?> parentSchema, String branchSchemaName,
                                                              GeneratedExample example) {
        Discriminator discriminator = parentSchema.getDiscriminator();
        if (discriminator == null || StringUtils.isBlank(discriminator.getPropertyName())) {
            return example;
        }
        String discPropName = discriminator.getPropertyName();
        return CarriedObject.from(example)
                .filter(obj -> isMissingOrEmpty(obj.target().get(discPropName)))
                .flatMap(obj -> resolveUnionDiscriminatorValue(parentSchema, branchSchemaName, discPropName)
                        .map(discValue -> withUnionDiscriminator(parentSchema, obj, example.requiredFields(), discValue)))
                .orElse(example);
    }

    private GeneratedExample withUnionDiscriminator(Schema<?> parentSchema, CarriedObject obj,
                                                    Set<String> requiredFields, Object discValue) {
        Discriminator discriminator = parentSchema.getDiscriminator();
        String discPropName = discriminator.getPropertyName();
        Map<String, Object> updated = new LinkedHashMap<>(obj.target());
        updated.put(discPropName, discValue);
        globalContext.recordDiscriminator(currentProperty, discriminator, List.of(discValue));
        recordParentDiscriminatorSchema(parentSchema, discriminator);
        return obj.rewrap(updated, requiredFields);
    }

    private void recordParentDiscriminatorSchema(Schema<?> parentSchema, Discriminator discriminator) {
        String discPropName = discriminator.getPropertyName();
        Schema<?> discPropSchema = parentSchema.getProperties() != null ? parentSchema.getProperties().get(discPropName) : null;
        if (discPropSchema != null) {
            String discPath = StringUtils.isBlank(currentProperty) ? discPropName : currentProperty + "#" + discPropName;
            recordRequestSchema(discPath, withMappingValues(discPropSchema, discriminator));
        }
    }

    private Optional<Object> resolveUnionDiscriminatorValue(Schema<?> parentSchema, String branchSchemaName,
                                                            String discPropName) {
        Object value;
        if (branchSchemaName != null) {
            Schema<?> discPropSchema = resolveDiscriminatorPropertySchema(parentSchema, discPropName);
            value = matchToEnumOrEmpty(branchSchemaName, discPropSchema, discPropName, parentSchema);
        } else if (parentSchema.getProperties() != null && parentSchema.getProperties().get(discPropName) != null) {
            value = resolvePropertyToExample(discPropName, parentSchema.getProperties().get(discPropName));
        } else {
            return Optional.empty();
        }
        return isMissingOrEmpty(value) ? Optional.empty() : Optional.of(value);
    }

    private static boolean isMissingOrEmpty(Object value) {
        return value == null || value.toString().isEmpty();
    }

    private GeneratedExample wrapReferencedVariant(String propertyName, String schemaName, Schema<?> resolved, GeneratedExample variantExample) {
        Map<String, Object> wrappedExample = new SyntheticWrapper();
        wrappedExample.put(propertyName, unwrapReferencedVariantValue(schemaName, resolved, variantExample.value()));
        return new GeneratedExample(wrappedExample, variantExample.requiredFields());
    }

    private Object unwrapReferencedVariantValue(String schemaName, Schema<?> resolved, Object rawValue) {
        if (!(rawValue instanceof Map<?, ?> variantValue)) {
            return rawValue;
        }
        if (variantValue.size() == 1 && variantValue.containsKey(null)) {
            return variantValue.get(null);
        }
        boolean unwrap = variantValue instanceof SyntheticWrapper || !propertyDeclaresOwnField(resolved, schemaName);
        return unwrap && variantValue.containsKey(schemaName) ? variantValue.get(schemaName) : variantValue;
    }

    private static Schema getArrayItemsOrDefault(Schema schema) {
        Schema items = schema != null ? schema.getItems() : null;
        if (items == null) {
            return new Schema<>().type("string").description("TODO default missing array inner type to string");
        }
        return items;
    }

    private List<GeneratedExample> resolveArraySchemaProperties(String propertyName, Schema schema) {
        logger.trace("resolveArraySchemaProperties for schema {}", propertyName);
        List<GeneratedExample> examples = new ArrayList<>();
        List<GeneratedExample> arrayExamples = generateArrayExamples(propertyName, schema);

        for (GeneratedExample arrayExample : arrayExamples) {
            Map<String, Object> newExample = new SyntheticWrapper();
            newExample.put(propertyName, arrayExample.value());
            examples.add(new GeneratedExample(newExample, arrayExample.requiredFields()));
        }

        return examples;
    }

    private Object unwrapArrayItem(String propertyName, Object itemExample, Schema<?> itemSchema) {
        if (itemExample instanceof Map<?, ?> map) {
            return unwrapMappedArrayItem(propertyName, map, itemSchema);
        }

        if (itemExample instanceof List<?> list) {
            return list.stream().map(innerObj -> {
                if (innerObj instanceof Map map) {
                    return Optional.ofNullable(map.get(propertyName)).orElse(Optional.ofNullable(map.get(null)).orElse(innerObj));
                }
                return innerObj;
            }).toList();
        }

        return itemExample;
    }

    private Object unwrapMappedArrayItem(String propertyName, Map<?, ?> map, Schema<?> itemSchema) {
        if (map instanceof SyntheticWrapper && map.size() == 1) {
            return map.values().iterator().next();
        }
        if (!(map instanceof SyntheticWrapper) && CatsModelUtils.isMapSchema(resolveSchemaReference(itemSchema))) {
            return map;
        }
        Object value = propertyDeclaresOwnField(itemSchema, propertyName) ? null : map.get(propertyName);
        if (value == null && map.size() == 1) {
            Map.Entry<?, ?> onlyEntry = map.entrySet().iterator().next();
            String key = onlyEntry.getKey() != null ? String.valueOf(onlyEntry.getKey()) : null;
            boolean scalarWrapped = !CatsModelUtils.isObjectSchema(itemSchema)
                    && !CatsModelUtils.isMapSchema(itemSchema)
                    && !(onlyEntry.getValue() instanceof Map<?, ?>)
                    && (key == null || !propertyDeclaresOwnField(itemSchema, key));
            if (!isObjectLikeArrayItem(itemSchema) || scalarWrapped) {
                value = onlyEntry.getValue();
            }
        }
        return value != null ? value : map;
    }

    private boolean isObjectLikeArrayItem(Schema<?> itemSchema) {
        if (itemSchema == null) {
            return false;
        }
        Schema<?> referenced = itemSchema.get$ref() != null
                ? globalContext.getSchemaFromReference(itemSchema.get$ref())
                : null;
        Schema<?> resolved = referenced != null ? referenced : itemSchema;
        return CatsModelUtils.isObjectSchema(resolved)
                || CatsModelUtils.isMapSchema(resolved)
                || hasNonEmptyProperties(resolved)
                || CatsModelUtils.isComposedSchema(resolved);
    }

    int getArrayLength(Schema<?> property) {
        if (property == null) {
            return Math.clamp(this.maxArraySize, 1, 2);
        }
        Integer declaredMax = property.getMaxItems();
        if (Integer.valueOf(0).equals(declaredMax)
                && (property.getMinItems() == null || property.getMinItems() <= 0)) {
            return 0;
        }
        int min = Optional.ofNullable(property.getMinItems()).orElse(1);

        int maxFromEnum = Optional.ofNullable(property.getItems())
                .map(Schema::getEnum)
                .map(List::size)
                .orElse(0);

        int max = declaredMax != null && declaredMax > 0
                ? (maxFromEnum > 0 ? Math.min(declaredMax, maxFromEnum) : declaredMax)
                : (maxFromEnum > 0 ? maxFromEnum : min + 1);
        if (max < min) {
            max = min;
        }

        logger.debug("Clamping array size between {} and {}, array size {}", min, max, this.maxArraySize);
        return Math.clamp(this.maxArraySize, min, max);
    }

    private List<GeneratedExample> resolvePropertyToExamples(String propertyName, Schema property) {
        return resolvePropertyToExamples(propertyName, property, false);
    }

    private List<GeneratedExample> resolvePropertyToExamples(String propertyName, Schema property, boolean arrayItem) {
        logger.trace("resolvePropertyToExamples for property {}", propertyName);
        List<GeneratedExample> examples = new ArrayList<>();
        if (abandonsCompleteGeneration()) {
            return examples;
        }
        String previousProperty = currentProperty;
        String previousRequiredProperty = currentRequiredProperty;

        currentProperty = StringUtils.isBlank(previousProperty) ? propertyName : previousProperty + "#" + propertyName;
        if (!arrayItem) {
            currentRequiredProperty = appendRequiredProperty(previousRequiredProperty, propertyName);
        }
        if (property == null) {
            currentProperty = previousProperty;
            currentRequiredProperty = previousRequiredProperty;
            return examples;
        }
        if (JsonUtils.isCyclicReference(currentProperty, selfReferenceDepth)) {
            currentProperty = previousProperty;
            currentRequiredProperty = previousRequiredProperty;
            return cyclicArrayFallback(property, arrayItem);
        }

        recordRequestSchema(currentProperty, property);

        String previousSchemaName = currentSchemaName;
        currentSchemaName = null;
        resolveBySchemaType(propertyName, property, examples);
        currentSchemaName = previousSchemaName;

        currentProperty = previousProperty;
        currentRequiredProperty = previousRequiredProperty;

        return examples;
    }

    private void resolveBySchemaType(String propertyName, Schema property, List<GeneratedExample> examples) {
        if (resolveSubstantiveChoiceProperty(propertyName, property, examples)) {
            return;
        }
        if (CatsModelUtils.isArraySchema(property)) {
            createExamplesArray(propertyName, property, examples);
        } else if (!hasNonEmptyProperties(property) && CatsModelUtils.isMapSchema(property)) {
            examples.add(createMapExample(property));
        } else if (!StringUtils.isEmpty(property.get$ref())) {
            addRefExample(propertyName, property, examples);
        } else if (CatsModelUtils.isObjectSchemaUsingOAT(property) || hasImplicitObjectProperties(property)
                || (hasNonEmptyProperties(property) && CatsModelUtils.isMapSchema(property))) {
            examples.addAll(generateExamplesForSchema(propertyName, property));
        } else if (CatsModelUtils.hasAllOf(property) && scalarAllOfConstraints(property).isEmpty()) {
            List<GeneratedExample> allOfExamples = resolveAllOfSchemaProperties(property, propertyName);
            examples.addAll(pruneDisallowedAdditionalProperties(propertyName, property, applySharedAllOfPropertyConstraints(property, allOfExamples)));
        } else if (CatsModelUtils.isOneOf(property) || CatsModelUtils.isAnyOf(property)) {
            examples.addAll(resolveAnyOfOneOfSchemaProperties(propertyName, property));
        } else {
            Object example = resolvePropertyToExample(propertyName, property);
            if (example != null) {
                examples.add(GeneratedExample.of(example));
            }
        }
    }

    private boolean resolveSubstantiveChoiceProperty(String propertyName, Schema<?> property, List<GeneratedExample> examples) {
        if (!StringUtils.isEmpty(property.get$ref())
                || !(CatsModelUtils.hasOneOf(property) || CatsModelUtils.hasAnyOf(property))
                || !hasSubstantiveChoiceBranches(property)) {
            return false;
        }
        boolean combinesWithOtherStructure = CatsModelUtils.hasAllOf(property)
                || hasNonEmptyProperties(property);
        examples.addAll(combinesWithOtherStructure
                ? generateExamplesForSchema(propertyName, property)
                : resolveAnyOfOneOfSchemaProperties(propertyName, property));
        return true;
    }

    private static boolean hasSubstantiveChoiceBranches(Schema<?> schema) {
        return CatsModelUtils.getChoiceBranches(schema).stream()
                .anyMatch(OpenAPIModelGeneratorV2::isSubstantiveChoiceBranch);
    }

    private static boolean isSubstantiveChoiceBranch(Schema<?> branch) {
        return branch != null && (StringUtils.isNotBlank(branch.get$ref())
                || CatsModelUtils.getPrimaryType(branch) != null
                || branch.getItems() != null
                || !CatsUtil.isEmpty(branch.getProperties())
                || !CatsUtil.isEmpty(branch.getAllOf())
                || !CatsUtil.isEmpty(branch.getOneOf())
                || !CatsUtil.isEmpty(branch.getAnyOf())
                || !CatsUtil.isEmpty(branch.getEnum())
                || branch.getConst() != null);
    }

    private boolean abandonsCompleteGeneration() {
        if (countingGeneratedNodes && ++generatedNodes > MAX_COMPLETE_GENERATION_NODES) {
            completeGenerationAbandoned = true;
        }
        return completeGenerationAbandoned;
    }

    private GeneratedExample createMapExample(Schema property) {
        if (property.getMaxProperties() != null && property.getMaxProperties() <= 0) {
            return GeneratedExample.of(new HashMap<>());
        }
        Map<String, Object> mapExample = new LinkedHashMap<>();
        Schema additionalProperties = CatsModelUtils.getAdditionalProperties(property);
        int minProps = Optional.ofNullable(property.getMinProperties()).orElse(1);
        int maxProps = property.getMaxProperties() != null ? property.getMaxProperties() : MAX_PATTERN_PROPERTIES_ENTRIES;
        int upperBound = Math.min(maxProps, MAX_PATTERN_PROPERTIES_ENTRIES);
        int targetEntries = Math.clamp(minProps, 1, upperBound);
        Set<String> requiredFields = new LinkedHashSet<>();
        for (int index = 0; index < targetEntries; index++) {
            List<GeneratedExample> valueExamples = resolvePropertyToExamples("value", additionalProperties);
            String mapKey = generateAdditionalPropertyKey("value", property, index, mapExample.keySet());
            for (GeneratedExample valueExample : valueExamples) {
                mapExample.put(mapKey, unwrapMapValueExample("value", valueExample.value(), additionalProperties));
                requiredFields.addAll(valueExample.requiredFields());
            }
        }
        return new GeneratedExample(mapExample, requiredFields);
    }

    private Object unwrapMapValueExample(String syntheticKey, Object value, Schema<?> valueSchema) {
        if (value instanceof SyntheticWrapper wrapper && wrapper.size() == 1) {
            return wrapper.values().iterator().next();
        }
        if (value instanceof Map<?, ?> map && map.size() == 1) {
            if (map.containsKey(null)) {
                return map.get(null);
            }
            if (map.containsKey(syntheticKey) && !propertyDeclaresOwnField(valueSchema, syntheticKey)) {
                return map.get(syntheticKey);
            }
        }
        return value;
    }

    private void addRefExample(String propertyName, Schema property, List<GeneratedExample> examples) {
        Schema<?> resolved = globalContext.getSchemaFromReference(property.get$ref());
        if (resolved != null && CatsModelUtils.isPrimitiveSchema(resolved)) {
            Schema<?> schemaToRecord = CatsModelUtils.copySchema(resolved);
            if (property.getDefault() != null && schemaToRecord.getDefault() == null) {
                schemaToRecord.setDefault(property.getDefault());
            }
            recordRequestSchema(currentProperty, schemaToRecord);
            Object value = resolvePropertyToExample(propertyName, schemaToRecord);
            if (value != null) {
                examples.add(GeneratedExample.of(value));
            }
            return;
        }
        examples.addAll(generateExamplesForSchema(propertyName, property));
    }

    private void createExamplesArray(String propertyName, Schema property, List<GeneratedExample> examples) {
        Object arrayExample = extractExampleFromSchema(property,
                examplesFlags.usePropertyExamples() && !bypassDeclaredExamples);
        if (arrayExample != null) {
            examples.add(new GeneratedExample(arrayExample,
                    collectRequiredFields(property, currentRequiredProperty, Collections.newSetFromMap(new IdentityHashMap<>()))));
            return;
        }
        Object arrayEnumValue = extractArrayEnumOrConst(property);
        if (arrayEnumValue != null) {
            examples.add(new GeneratedExample(arrayEnumValue, Collections.emptySet()));
            return;
        }

        String itemsKey = propertyName + ".items";
        examples.addAll(generateArrayExamples(itemsKey, property));
    }

    private Object extractArrayEnumOrConst(Schema<?> property) {
        if (property == null) {
            return null;
        }
        if (property.getConst() instanceof Collection<?> || (property.getConst() instanceof JsonNode node && node.isArray())) {
            return property.getConst();
        }
        if (CatsUtil.isEmpty(property.getEnum())) {
            return null;
        }
        List<?> arrayChoices = property.getEnum().stream()
                .filter(item -> item instanceof Collection<?> || (item instanceof JsonNode node && node.isArray()))
                .toList();
        return arrayChoices.isEmpty() ? null : arrayChoices.get(CatsRandom.instance().nextInt(arrayChoices.size()));
    }

    private List<GeneratedExample> generateArrayExamples(String propertyName, Schema<?> arraySchema) {
        Schema<?> itemSchema = getArrayItemsOrDefault(arraySchema);
        int arraySize = getArrayLength(arraySchema);
        boolean uniqueItems = Boolean.TRUE.equals(arraySchema.getUniqueItems());
        UnaryOperator<Object> itemMapper = item -> unwrapArrayItem(propertyName, item, itemSchema);

        if (arraySize <= 0) {
            return List.of(new GeneratedExample(List.of(), Collections.emptySet()));
        }
        if (CatsModelUtils.isFreeFormSchema(itemSchema)) {
            List<Object> items = new ArrayList<>();
            for (int itemIndex = 0; itemIndex < arraySize; itemIndex++) {
                items.add(getFreeFormArrayItem(itemIndex));
            }
            return List.of(new GeneratedExample(items, Collections.emptySet()));
        }

        List<GeneratedExample> templates = arrayItemVariantDepth == 0
                ? resolvePropertyToExamples(propertyName, itemSchema, true)
                : generateFreshArrayItemExamples(propertyName, itemSchema);
        if (templates.isEmpty()) {
            return fallbackEmptyOrTerminalArrayExamples(propertyName, arraySchema, itemSchema, itemMapper);
        }

        List<GeneratedExample> arrays = new ArrayList<>();
        for (int variantIndex = 0; variantIndex < templates.size(); variantIndex++) {
            arrays.add(createArrayVariant(propertyName, itemSchema, arraySize, itemMapper, uniqueItems,
                    templates.get(variantIndex), variantIndex));
        }
        return arrays;
    }

    private List<GeneratedExample> fallbackEmptyOrTerminalArrayExamples(String propertyName, Schema<?> arraySchema,
                                                                        Schema<?> itemSchema,
                                                                        UnaryOperator<Object> itemMapper) {
        if (completeGenerationAbandoned
                || !referencesActiveComposedSchema(itemSchema, Collections.newSetFromMap(new IdentityHashMap<>()))) {
            return List.of();
        }
        if (allowsEmptyArray(arraySchema)) {
            return List.of(new GeneratedExample(List.of(), Collections.emptySet()));
        }
        List<GeneratedExample> terminalTemplates = resolveTerminalRecursiveUnionItem(propertyName, itemSchema);
        if (terminalTemplates.isEmpty()) {
            return List.of();
        }
        int arraySize = getArrayLength(arraySchema);
        boolean uniqueItems = Boolean.TRUE.equals(arraySchema.getUniqueItems());
        return List.of(createArrayVariant(propertyName, itemSchema, arraySize, itemMapper, uniqueItems,
                terminalTemplates.getFirst(), 0));
    }

    private List<GeneratedExample> cyclicArrayFallback(Schema<?> property, boolean arrayItem) {
        if (arrayItem) {
            return List.of();
        }
        Schema<?> resolved = resolveSchemaReference(property);
        return resolved != null && CatsModelUtils.isArraySchema(resolved) && allowsEmptyArray(resolved)
                ? List.of(new GeneratedExample(List.of(), Collections.emptySet()))
                : List.of();
    }

    private static boolean allowsEmptyArray(Schema<?> arraySchema) {
        return arraySchema.getMinItems() == null || arraySchema.getMinItems() <= 0;
    }

    private List<GeneratedExample> resolveTerminalRecursiveUnionItem(String propertyName, Schema<?> itemSchema) {
        Schema<?> resolved = resolveSchemaReference(itemSchema);
        if (resolved == null || !activeComposedSchemas.contains(resolved)
                || (!CatsModelUtils.hasOneOf(resolved) && !CatsModelUtils.hasAnyOf(resolved))) {
            return List.of();
        }
        String previousProperty = currentProperty;
        currentProperty = StringUtils.isBlank(previousProperty) ? propertyName : previousProperty + "#" + propertyName;
        try {
            return JsonUtils.isCyclicReference(currentProperty, selfReferenceDepth)
                    ? List.of()
                    : generateSingleNonRecursiveBranch(propertyName, resolved);
        } finally {
            currentProperty = previousProperty;
        }
    }

    private List<GeneratedExample> generateSingleNonRecursiveBranch(String propertyName, Schema<?> unionSchema) {
        List<Schema> branches = CatsModelUtils.getChoiceBranches(unionSchema).stream()
                .filter(branch -> !isNullSchema(branch))
                .filter(branch -> !referencesActiveComposedSchema(branch, Collections.newSetFromMap(new IdentityHashMap<>())))
                .toList();
        if (branches.isEmpty()) {
            return List.of();
        }
        IdentityHashMap<Schema<?>, Discriminator> previousDiscriminators = mapDiscriminator(unionSchema, branches);
        Discriminator disc = unionSchema.getDiscriminator();
        if (disc != null) {
            activeDiscriminators.push(disc);
        }
        try {
            return firstTerminalBranchExample(propertyName, unionSchema, branches);
        } finally {
            if (disc != null) {
                activeDiscriminators.pop();
            }
            restoreDiscriminators(previousDiscriminators);
        }
    }

    private List<GeneratedExample> firstTerminalBranchExample(String propertyName, Schema<?> unionSchema,
                                                              List<Schema> branches) {
        List<GeneratedExample> parentExamples = hasNonEmptyProperties(unionSchema) && !CatsModelUtils.isArraySchema(unionSchema)
                ? traverseSchemaProperties(unionSchema, propertyName, !CatsModelUtils.hasOnlyRequiredOptions(unionSchema))
                : List.of();
        for (Schema<?> branch : branches) {
            List<GeneratedExample> branchExamples = new ArrayList<>();
            appendVariantExamples(propertyName, unionSchema, branch, branchExamples);
            if (!branchExamples.isEmpty()) {
                List<GeneratedExample> first = List.of(branchExamples.getFirst());
                List<GeneratedExample> merged = parentExamples.isEmpty()
                        ? first
                        : mergeOneOfWithParentExamples(first, parentExamples);
                return withComposedRequiredFields(unionSchema, merged);
            }
        }
        return List.of();
    }

    private boolean referencesActiveComposedSchema(Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaReference(schema);
        if (resolved == null || !visited.add(resolved)) {
            return false;
        }
        if (activeComposedSchemas.contains(resolved)) {
            return true;
        }
        if (resolved.getItems() != null && referencesActiveComposedSchema(resolved.getItems(), visited)) {
            return true;
        }
        if (resolved.getAdditionalProperties() instanceof Schema<?> addSchema
                && referencesActiveComposedSchema(addSchema, visited)) {
            return true;
        }
        if (resolved.getProperties() != null && resolved.getProperties().values().stream()
                .anyMatch(prop -> referencesActiveComposedSchema(prop, visited))) {
            return true;
        }
        return CatsModelUtils.getComposedSchemas(resolved).stream()
                .anyMatch(sub -> referencesActiveComposedSchema(sub, visited));
    }

    private GeneratedExample createArrayVariant(String propertyName, Schema itemSchema, int arraySize,
                                                 UnaryOperator<Object> itemMapper, boolean uniqueItems,
                                                 GeneratedExample template, int variantIndex) {
        List<Object> items = new ArrayList<>();
        Set<String> requiredFields = new LinkedHashSet<>();

        for (int itemIndex = 0; itemIndex < arraySize; itemIndex++) {
            GeneratedExample itemExample = resolveDistinctArrayItem(propertyName, itemSchema, itemMapper,
                    uniqueItems, template, variantIndex, items);
            Object item = itemMapper.apply(itemExample.value());
            if (uniqueItems && containsEquivalent(items, item)) {
                logger.debug("Could not generate {} unique items for array {}", arraySize, propertyName);
                break;
            }
            items.add(item);
            requiredFields.addAll(itemExample.requiredFields());
        }
        return new GeneratedExample(items, requiredFields);
    }

    private GeneratedExample resolveDistinctArrayItem(String propertyName, Schema itemSchema,
                                                      UnaryOperator<Object> itemMapper, boolean uniqueItems,
                                                      GeneratedExample template, int variantIndex,
                                                      List<Object> existingItems) {
        boolean generateDistinctNestedItems = uniqueItems || arrayItemVariantDepth == 0;
        GeneratedExample itemExample = (existingItems.isEmpty() || !generateDistinctNestedItems)
                ? template
                : generateArrayItemVariant(propertyName, itemSchema, variantIndex, template, uniqueItems);
        Object item = itemMapper.apply(itemExample.value());
        boolean avoidDuplicateObjectItems = shouldAvoidDuplicateObjectItems(
                uniqueItems, generateDistinctNestedItems, item, itemSchema);
        int maxAttempts = uniqueItems ? MAX_DISTINCT_ARRAY_ITEM_ATTEMPTS : 1;
        int attempts = 0;
        while (avoidDuplicateObjectItems && containsEquivalent(existingItems, item) && attempts++ < maxAttempts) {
            Object previousAttempt = item;
            itemExample = generateArrayItemVariant(propertyName, itemSchema, variantIndex, template, true);
            item = itemMapper.apply(itemExample.value());
            if (Objects.deepEquals(previousAttempt, item)) {
                break;
            }
        }
        return itemExample;
    }

    private static boolean shouldAvoidDuplicateObjectItems(boolean uniqueItems, boolean generateDistinctNestedItems,
                                                           Object item, Schema itemSchema) {
        if (uniqueItems) {
            return true;
        }
        return generateDistinctNestedItems && item instanceof Map<?, ?> &&
                itemSchema.getOneOf() == null && itemSchema.getAnyOf() == null;
    }

    private static Object getFreeFormArrayItem(int itemIndex) {
        return switch (itemIndex) {
            case 0 -> "cats";
            case 1 -> 42;
            case 2 -> true;
            case 3 -> Map.of("cats", "fuzzy");
            case 4 -> List.of("cats");
            case 5 -> null;
            default -> "cats" + itemIndex;
        };
    }

    private GeneratedExample generateArrayItemVariant(String propertyName, Schema itemSchema, int variantIndex,
                                                       GeneratedExample fallback, boolean ignoreDeclaredExamples) {
        arrayItemVariantDepth++;
        try {
            List<GeneratedExample> generated = generateFreshArrayItemExamples(propertyName, itemSchema,
                    ignoreDeclaredExamples);
            return variantIndex < generated.size() ? generated.get(variantIndex) : fallback;
        } finally {
            arrayItemVariantDepth--;
        }
    }

    private List<GeneratedExample> generateFreshArrayItemExamples(String propertyName, Schema itemSchema) {
        return generateFreshArrayItemExamples(propertyName, itemSchema, false);
    }

    private List<GeneratedExample> generateFreshArrayItemExamples(String propertyName, Schema itemSchema,
                                                                   boolean ignoreDeclaredExamples) {
        boolean previousBypassExamplesCache = bypassExamplesCache;
        boolean previousBypassDeclaredExamples = bypassDeclaredExamples;
        bypassExamplesCache = true;
        bypassDeclaredExamples = ignoreDeclaredExamples;
        try {
            return resolvePropertyToExamples(propertyName, itemSchema, true);
        } finally {
            bypassExamplesCache = previousBypassExamplesCache;
            bypassDeclaredExamples = previousBypassDeclaredExamples;
        }
    }

    private static boolean containsEquivalent(List<Object> items, Object candidate) {
        return items.stream().anyMatch(item -> Objects.deepEquals(item, candidate));
    }

    private IdentityHashMap<Schema<?>, Discriminator> mapDiscriminator(Schema<?> composedSchema, List<Schema> anyOf) {
        IdentityHashMap<Schema<?>, Discriminator> previousDiscriminators = new IdentityHashMap<>();
        Set<Schema<?>> seenTargets = Collections.newSetFromMap(new IdentityHashMap<>());
        if (composedSchema.getDiscriminator() != null) {
            logger.trace("Mapping discriminator for schema {}", composedSchema.getName());
            globalContext.recordDiscriminator(currentProperty, composedSchema.getDiscriminator(), List.of());
            for (Schema<?> anyOfSchema : anyOf) {
                Discriminator discriminator = new Discriminator();
                discriminator.setPropertyName(composedSchema.getDiscriminator().getPropertyName());
                Schema<?> targetSchema = anyOfSchema.get$ref() != null
                        ? globalContext.getSchemaFromReference(anyOfSchema.get$ref())
                        : anyOfSchema;
                if (targetSchema != null) {
                    if (seenTargets.add(targetSchema)) {
                        previousDiscriminators.put(targetSchema, targetSchema.getDiscriminator());
                    }
                    targetSchema.setDiscriminator(discriminator);
                }
            }
        }
        return previousDiscriminators;
    }

    private void restoreDiscriminators(IdentityHashMap<Schema<?>, Discriminator> previousDiscriminators) {
        previousDiscriminators.forEach(Schema::setDiscriminator);
    }

    private List<Discriminator> activeDiscriminatorsFor(String propertyName) {
        return activeDiscriminators.stream()
                .filter(discriminator -> DiscriminatorMappings.mapsProperty(discriminator, propertyName))
                .toList();
    }

    private String buildDiscriminatorCacheKey(Discriminator activeDiscriminator, ActiveUnionContext activeUnion) {
        return (activeDiscriminator == null ? "" : discriminatorCacheKey(activeDiscriminator))
                + (activeUnion == null ? "" : activeUnion.cacheKey());
    }

    private String discriminatorCacheKey(Discriminator discriminator) {
        if (discriminatorCacheKeys.size() >= MAX_REMEMBERED_DISCRIMINATORS) {
            discriminatorCacheKeys.clear();
        }
        return discriminatorCacheKeys.computeIfAbsent(discriminator,
                current -> shortCacheKey("_" + current.getPropertyName() + "_" + current.getMapping()));
    }

    /**
     * Mappings and unions might list thousands of schemas, so each distinct text is replaced by a short key. Schema names cannot
     * contain {@code #}, which keeps it separate from the other parts of the cache key.
     */
    private String shortCacheKey(String text) {
        return shortCacheKeys.computeIfAbsent(text, _ -> "#" + shortCacheKeys.size());
    }

    @SuppressWarnings("rawtypes")
    private static List<String> extractRefSimpleNames(List<Schema> schemas) {
        return schemas.stream()
                .map(Schema::get$ref)
                .filter(StringUtils::isNotBlank)
                .map(CatsModelUtils::getSimpleRefUsingOAT)
                .distinct()
                .toList();
    }

    private DiscriminatorValueInference discriminatorValueInference() {
        if (discriminatorValueInference == null) {
            discriminatorValueInference = new DiscriminatorValueInference(globalContext.getSchemaMap());
        }
        return discriminatorValueInference;
    }

    private Object matchToEnumOrEmpty(String name, Schema innerSchema, String propertyName, Schema<?> ownerSchema) {
        Schema resolveInnerSchema = Optional.ofNullable(globalContext.getSchemaFromReference(innerSchema.get$ref())).orElse(innerSchema);
        List<Discriminator> activeCandidates = activeDiscriminatorsFor(propertyName);

        // First, try to find the discriminator value using the mapping (schema name -> enum value).
        // Active union discriminators are searched first so a variant shared across unions uses its
        // owning union's mapping; remaining global discriminators sharing the property name follow.
        String resultFromMapping = DiscriminatorMappings.valueMappedToSchema(activeCandidates, name)
                .orElseGet(() -> globalContext.getDiscriminatorValueMappedToSchema(propertyName, name));

        if (!resultFromMapping.isEmpty() && isAllowedByDeclaredEnum(resultFromMapping, resolveInnerSchema)) {
            return resultFromMapping;
        }

        String result = matchDirectEnum(name, resolveInnerSchema);
        if (result.isEmpty()) {
            result = DiscriminatorMappings.valueContainedInSchemaName(activeCandidates, name)
                    .orElseGet(() -> globalContext.getDiscriminatorValueContainedInSchemaName(propertyName, name));
        }

        if (result.isEmpty() && !CatsUtil.isEmpty(resolveInnerSchema.getEnum())) {
            return resolveInnerSchema.getEnum().stream()
                    .filter(Objects::nonNull)
                    .map(Object::toString)
                    .findFirst()
                    .orElse("");
        }

        if (result.isEmpty() && name != null && !hasOwningExplicitMapping(ownerSchema, resolveInnerSchema)) {
            result = inferDiscriminatorFromContract(name, propertyName, ownerSchema).orElse("");
        }

        // If still empty, try to infer from schema name (for allOf pattern without explicit mapping)
        // Detect casing convention from enum values or existing discriminator mappings
        if (result.isEmpty() && name != null) {
            String detectedCasing = detectCasingConvention(resolveInnerSchema);
            result = WordUtils.convertToDetectedCasing(name, detectedCasing);
        }


        return result;
    }

    private static boolean isAllowedByDeclaredEnum(String candidate, Schema<?> schema) {
        if (CatsUtil.isEmpty(schema.getEnum())) {
            return true;
        }
        return schema.getEnum().stream()
                .filter(Objects::nonNull)
                .map(Object::toString)
                .anyMatch(candidate::equals);
    }

    private static String matchDirectEnum(String name, Schema<?> resolvedSchema) {
        if (name == null || CatsUtil.isEmpty(resolvedSchema.getEnum())) {
            return "";
        }
        List<String> enumStrings = resolvedSchema.getEnum().stream()
                .filter(Objects::nonNull)
                .map(Object::toString)
                .toList();
        String normalizedName = DiscriminatorValueInference.normalizeIdentifier(name);
        Optional<String> exact = enumStrings.stream()
                .filter(value -> normalizedName.equals(DiscriminatorValueInference.normalizeIdentifier(value)))
                .findFirst();
        if (exact.isPresent()) {
            return exact.get();
        }
        String lowerName = name.toLowerCase(Locale.ROOT);
        return enumStrings.stream()
                .filter(value -> lowerName.contains(value.toLowerCase(Locale.ROOT)))
                .max(Comparator.comparingInt(String::length))
                .orElse("");
    }

    private boolean hasOwningExplicitMapping(Schema<?> ownerSchema, Schema<?> resolveInnerSchema) {
        return hasNonEmptyMapping(ownerSchema != null ? ownerSchema.getDiscriminator() : null)
                || hasNonEmptyMapping(resolveInnerSchema.getDiscriminator())
                || hasNonEmptyMapping(activeDiscriminators.peek());
    }

    private static boolean hasNonEmptyMapping(Discriminator discriminator) {
        return discriminator != null && !CatsUtil.isEmpty(discriminator.getMapping());
    }

    private Optional<String> inferDiscriminatorFromContract(String name, String propertyName, Schema<?> ownerSchema) {
        ActiveUnionContext activeUnion = activeUnionContexts.peek();
        List<String> siblingNames = activeUnion != null ? activeUnion.siblingNames() : List.of();
        Schema<?> contextSchema = ownerSchema != null ? ownerSchema
                : (activeUnion != null ? activeUnion.ownerSchema() : null);
        DiscriminatorValueInference.DiscriminatorContext context = new DiscriminatorValueInference.DiscriminatorContext(
                contextSchema, null, propertyName, siblingNames);
        Optional<String> inferred = discriminatorValueInference().inferValue(name, context);
        if (inferred.isPresent() || activeUnion == null || Objects.equals(activeUnion.ownerSchema(), contextSchema)) {
            return inferred;
        }
        DiscriminatorValueInference.DiscriminatorContext unionContext = new DiscriminatorValueInference.DiscriminatorContext(
                activeUnion.ownerSchema(), null, propertyName, siblingNames);
        return discriminatorValueInference().inferValue(name, unionContext);
    }

    private String detectCasingConvention(Schema schema) {
        // Try to detect from enum values first
        List<Object> enumValues = Optional.ofNullable(schema.getEnum()).orElse(List.of());
        if (!enumValues.isEmpty()) {
            String firstEnum = enumValues.getFirst().toString();
            return WordUtils.detectCasingFromString(firstEnum);
        }

        // Try to detect from the schema's own (or active union's) discriminator mapping only
        Discriminator discriminator = schema.getDiscriminator() != null
                ? schema.getDiscriminator()
                : activeDiscriminators.peek();
        if (discriminator != null && discriminator.getMapping() != null) {
            Optional<String> mappingKey = discriminator.getMapping().keySet().stream().findFirst();
            if (mappingKey.isPresent()) {
                return WordUtils.detectCasingFromString(mappingKey.get());
            }
        }

        return this.discriminatorCasing;
    }


    /**
     * Keep the original schema in the global context for future reference. This is useful when using cross path references
     * which will reference the original schema which needs to be a ComposedSchema. Something like: #/paths/~1application.list/post/requestBody/content/application~1json/schema/allOf/0.
     *
     * @param propertyName   the name of the property
     * @param composedSchema the composed schema
     */
    private void keepOriginalSchema(String propertyName, Schema<?> composedSchema) {
        String keyToKeep = CatsModelUtils.getSimpleRef(propertyName) + CatsGlobalContext.ORIGINAL;
        globalContext.getSchemaMap().put(keyToKeep, composedSchema);
    }

    private Set<String> collectAllOfRequiredFields(Schema<?> schema, String parentPrefix) {
        Set<String> requiredNames = new LinkedHashSet<>();
        Set<String> propertyKeys = new LinkedHashSet<>();
        collectAllOfRequiredAndProperties(schema, requiredNames, propertyKeys, Collections.newSetFromMap(new IdentityHashMap<>()));
        Set<String> result = new LinkedHashSet<>();
        for (String req : requiredNames) {
            if (propertyKeys.contains(req)) {
                result.add(appendRequiredProperty(parentPrefix, req));
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private void collectAllOfRequiredAndProperties(Schema<?> schema, Set<String> requiredNames,
                                                   Set<String> propertyKeys, Set<Schema<?>> visited) {
        if (schema == null) {
            return;
        }
        if (schema.get$ref() != null && schema.getRequired() != null) {
            requiredNames.addAll(schema.getRequired());
        }
        Schema<?> resolved = schema.get$ref() != null ? globalContext.getSchemaFromReference(schema.get$ref()) : schema;
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        if (resolved.getRequired() != null) {
            requiredNames.addAll(resolved.getRequired());
        }
        if (resolved.getProperties() != null) {
            propertyKeys.addAll(resolved.getProperties().keySet());
        }
        if (resolved.getAllOf() != null) {
            for (Object sub : resolved.getAllOf()) {
                if (sub instanceof Schema<?> subSchema) {
                    collectAllOfRequiredAndProperties(subSchema, requiredNames, propertyKeys, visited);
                }
            }
        }
    }

    private List<GeneratedExample> combineExamples(List<GeneratedExample> existingExamples, String propertyName,
                                                   Schema<?> propertySchema, List<GeneratedExample> propertyExamples,
                                                   String requiredPropertyPath, boolean required) {
        logger.trace("combineExamples for property {}", propertyName);
        List<GeneratedExample> combinedExamples = new ArrayList<>();

        if (existingExamples.isEmpty()) {
            for (GeneratedExample propertyExample : propertyExamples) {
                if (combinedExamples.size() >= maxExamples) {
                    break;
                }
                Map<String, Object> newExample = new HashMap<>();
                Set<String> requiredFields = new LinkedHashSet<>();
                if (required) {
                    requiredFields.add(requiredPropertyPath);
                }
                addExampleAndKeepDepth(propertyName, propertySchema, propertyExample, newExample, requiredFields, combinedExamples);
            }
        } else {
            for (GeneratedExample existingExample : existingExamples) {
                if (combinedExamples.size() >= maxExamples) {
                    break;
                }
                for (GeneratedExample propertyExample : propertyExamples) {
                    if (combinedExamples.size() >= maxExamples) {
                        break;
                    }
                    Map<String, Object> newExample = new HashMap<>(asMap(existingExample));
                    Set<String> requiredFields = new LinkedHashSet<>(existingExample.requiredFields());
                    if (required) {
                        requiredFields.add(requiredPropertyPath);
                    }
                    addExampleAndKeepDepth(propertyName, propertySchema, propertyExample, newExample, requiredFields, combinedExamples);
                }
            }
        }

        return combinedExamples.stream()
                .limit(Math.min(combinedExamples.size(), maxExamples))
                .toList();
    }

    public Object extractExampleFromSchema(Schema<?> schema, boolean flagEnabled) {
        if (schema == null) {
            return null;
        }
        logger.trace("extractExampleFromSchema for schema {}, flag {}", schema.getName(), flagEnabled);
        if (!flagEnabled) {
            return null;
        }
        Object formatted = formatExampleIfNeeded(schema, resolveDeclaredExample(schema));
        if (formatted instanceof String str && StringUtils.isNotBlank(schema.getPattern())
                && !CatsModelUtils.isValueMatchingPattern(schema.getPattern(), str)) {
            return null;
        }
        Object preserved = formatted == null ? null : preserveExplicitNulls(formatted);
        return isExampleConformingToSchema(schema, preserved) ? preserved : null;
    }

    private Object resolveDeclaredExample(Schema<?> schema) {
        Object result = schema.getExample();
        if (result == null && schema.getExamples() != null && !schema.getExamples().isEmpty()) {
            result = schema.getExamples().getFirst();
        }
        //check if this is a ref to the #/components/example section or a ref to another schema
        if (Objects.toString(result).contains("\"$ref\"")) {
            String refValue = String.valueOf(JsonUtils.getVariableFromJson(Objects.toString(result), "$ref"));
            if (refValue != null) {
                result = globalContext.getObjectFromPathsReference(refValue);
            }
        }
        return result;
    }

    private boolean isExampleConformingToSchema(Schema<?> schema, Object example) {
        if (example == null) {
            return false;
        }
        if (example instanceof byte[]) {
            return true;
        }
        try {
            return exampleValidator.acceptsExample(Json.mapper().valueToTree(example), schema, ExampleValueValidator.Direction.REQUEST);
        } catch (IllegalArgumentException _) {
            return true;
        }
    }

    private <T> Object generateStringValue(String propertyName, Schema<T> propertySchema) {
        if (propertyName == null || !CatsModelUtils.isStringSchema(propertySchema)
                || Integer.valueOf(0).equals(propertySchema.getMaxLength())) {
            return null;
        }
        if (syntheticSchema(propertyName)) {
            return propertySchema.getFormat() != null ? validDataFormat.generate(propertySchema, "") : null;
        }
        String isoTimestamp = inferUnformattedTemporalValue(propertyName, propertySchema);
        if (isoTimestamp != null) {
            return isoTimestamp;
        }

        String propertyForGeneration = currentProperty.endsWith(propertyName) ? currentProperty : currentProperty + "#" + propertyName;
        Object generated = validDataFormat.generate(withAddressDomainContext(propertySchema, propertyForGeneration), propertyForGeneration);
        if (generated instanceof String str && propertySchema.getFormat() == null
                && (!isWithinLengthBounds(str, propertySchema) || !matchesDeclaredSchemaPattern(str, propertySchema))) {
            return null;
        }
        return generated;
    }

    private Schema<?> withAddressDomainContext(Schema<?> propertySchema, String propertyPath) {
        if (propertySchema == null || propertyPath == null
                || !propertyPath.toLowerCase(Locale.ROOT).contains("address")
                || !AddressDomainClassifier.readDomainExtension(propertySchema).isEmpty()) {
            return propertySchema;
        }
        String domain = !currentAddressDomain.isEmpty()
                ? currentAddressDomain
                : (globalContext == null ? "" : StringUtils.defaultString(globalContext.getContractAddressDomain()));
        if (domain.isEmpty()) {
            return propertySchema;
        }
        Schema<?> enriched = CatsModelUtils.copySchema(propertySchema);
        enriched.addExtension(CatsModelUtils.X_CATS_DOMAIN_CONTEXT, domain);
        return enriched;
    }

    private static boolean matchesDeclaredSchemaPattern(String value, Schema<?> schema) {
        return schema.getPattern() == null || matchesSchemaPattern(schema.getPattern(), value);
    }

    private static boolean isWithinLengthBounds(String value, Schema<?> schema) {
        int length = value.codePointCount(0, value.length());
        return (schema.getMinLength() == null || length >= schema.getMinLength())
                && (schema.getMaxLength() == null || length <= schema.getMaxLength());
    }

    private static String inferUnformattedTemporalValue(String propertyName, Schema<?> propertySchema) {
        if (propertySchema.getFormat() != null || propertySchema.getPattern() != null || propertySchema.getEnum() != null) {
            return null;
        }
        if ((propertySchema.getMinLength() != null && propertySchema.getMinLength() > ISO_UTC_TIMESTAMP_LENGTH)
                || (propertySchema.getMaxLength() != null && propertySchema.getMaxLength() < ISO_UTC_TIMESTAMP_LENGTH)) {
            return null;
        }
        return switch (WordUtils.normalizeLeaf(propertyName)) {
            case "from", "startdate", "starttime", "since", "datefrom", "timefrom" -> DEFAULT_TEMPORAL_START_VALUE;
            case "to", "enddate", "endtime", "until", "dateto", "timeto" -> DEFAULT_TEMPORAL_END_VALUE;
            default -> null;
        };
    }

    private <T> Object getEnumOrDefault(Schema<T> propertySchema) {
        if (propertySchema.getConst() != null) {
            return propertySchema.getConst() instanceof NullNode ? NullNode.getInstance() : propertySchema.getConst();
        }
        Object enumValue = selectEnumValue(propertySchema, resolveEnumCandidates(propertySchema));
        if (enumValue != null) {
            return enumValue;
        }
        return resolveValidDefaultValue(propertySchema);
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> resolveEnumCandidates(Schema<T> propertySchema) {
        List<T> enumValues = propertySchema.getEnum();
        if (!CatsUtil.isEmpty(enumValues)) {
            return enumValues;
        }
        if (propertySchema.getExtensions() != null
                && propertySchema.getExtensions().get("x-extensible-enum") instanceof List<?> extensibleEnum) {
            List<T> candidates = (List<T>) extensibleEnum;
            List<T> nonUnknown = candidates.stream()
                    .filter(Objects::nonNull)
                    .filter(val -> !"UNKNOWN".equalsIgnoreCase(String.valueOf(val)))
                    .toList();
            return nonUnknown.isEmpty() ? candidates : nonUnknown;
        }
        return List.of();
    }

    private <T> Object selectEnumValue(Schema<T> propertySchema, List<T> enumValues) {
        if (CatsUtil.isEmpty(enumValues)) {
            return null;
        }
        List<T> nonNullEnumValues = enumValues.stream()
                .filter(Objects::nonNull)
                .toList();
        if (!nonNullEnumValues.isEmpty()) {
            List<T> conforming = nonNullEnumValues.stream()
                    .filter(candidate -> isEnumCandidateConforming(propertySchema, candidate))
                    .toList();
            List<T> pool = conforming.isEmpty() ? nonNullEnumValues : conforming;
            return pool.get(CatsRandom.instance().nextInt(pool.size()));
        }
        return allowsNullSchema(propertySchema) ? enumValues.getFirst() : null;
    }

    private static boolean isEnumCandidateConforming(Schema<?> schema, Object candidate) {
        if (!matchesDeclaredEnumType(schema, candidate)) {
            return false;
        }
        if (candidate instanceof Number num) {
            try {
                return CatsModelUtils.isWithinNumericConstraints(schema, new BigDecimal(num.toString()));
            } catch (NumberFormatException _) {
                return false;
            }
        }
        if (candidate instanceof String str) {
            return isValidDefaultValue(schema, str);
        }
        return true;
    }

    private static boolean matchesDeclaredEnumType(Schema<?> schema, Object candidate) {
        Set<String> declaredTypes = declaredEnumTypes(schema);
        if (declaredTypes.isEmpty()) {
            return true;
        }
        return declaredTypes.stream().anyMatch(type -> matchesJavaEnumType(type, candidate));
    }

    private static Set<String> declaredEnumTypes(Schema<?> schema) {
        if (schema.getTypes() != null && !schema.getTypes().isEmpty()) {
            return schema.getTypes().stream().filter(Objects::nonNull).collect(Collectors.toSet());
        }
        String primary = CatsModelUtils.getPrimaryType(schema);
        return primary != null ? Set.of(primary) : Set.of();
    }

    private static boolean matchesJavaEnumType(String type, Object candidate) {
        return switch (type) {
            case "string" -> candidate instanceof CharSequence
                    || candidate instanceof UUID
                    || candidate instanceof TemporalAccessor
                    || candidate instanceof Date
                    || candidate instanceof byte[];
            case "integer" -> isIntegralEnumCandidate(candidate);
            case "number" -> candidate instanceof Number;
            case "boolean" -> candidate instanceof Boolean;
            case "array" -> candidate instanceof Collection<?>;
            case "object" -> candidate instanceof Map<?, ?>;
            default -> true;
        };
    }

    private static boolean isIntegralEnumCandidate(Object candidate) {
        if (!(candidate instanceof Number num)) {
            return false;
        }
        try {
            return new BigDecimal(num.toString()).stripTrailingZeros().scale() <= 0;
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private <T> Object resolveValidDefaultValue(Schema<T> propertySchema) {
        if (propertySchema.getDefault() == null || !useDefaults) {
            return null;
        }
        Object formattedDefault = formatExampleIfNeeded(propertySchema, propertySchema.getDefault());
        if (formattedDefault == null || !isValidDefaultValue(propertySchema, formattedDefault)) {
            return null;
        }
        Object preserved = preserveExplicitNulls(formattedDefault);
        return isExampleConformingToSchema(propertySchema, preserved) ? preserved : null;
    }

    private static boolean isValidDefaultValue(Schema<?> schema, Object defaultValue) {
        if (!(defaultValue instanceof String str)) {
            return true;
        }
        int length = str.codePointCount(0, str.length());
        if (schema.getMinLength() != null && length < schema.getMinLength()) {
            return false;
        }
        if (schema.getMaxLength() != null && length > schema.getMaxLength()) {
            return false;
        }
        if (schema.getPattern() != null && !matchesSchemaPattern(schema.getPattern(), str)) {
            return false;
        }
        return CatsModelUtils.isValueMatchingSchemaFormat(schema, str);
    }

    private static boolean matchesSchemaPattern(String pattern, String value) {
        try {
            return StringGenerator.containsPattern(value, CatsModelUtils.compilePattern(pattern));
        } catch (PatternSyntaxException _) {
            return true;
        }
    }

    private boolean syntheticSchema(String currentProperty) {
        return currentProperty.startsWith(SYNTH_SCHEMA_NAME);
    }

    <T> Object formatExampleIfNeeded(Schema<T> property, Object example) {
        if (example == null) {
            return null;
        }
        Object typed = coerceExampleToSchemaType(property, example);
        if (typed == null) {
            return null;
        }
        example = typed;
        if (CatsModelUtils.isDateSchema(property)) {
            return formatTemporalExample(property, example,
                    value -> DATE_FORMATTER.format(LocalDate.ofInstant(convertExample(value, Date.class).toInstant(), ZoneId.systemDefault())));
        }
        if (CatsModelUtils.isDateTimeSchema(property)) {
            return formatTemporalExample(property, example,
                    value -> convertExample(value, OffsetDateTime.class).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        }
        if (CatsModelUtils.isBinarySchema(property) || CatsModelUtils.isByteArraySchema(property)) {
            try {
                byte[] bytes = example instanceof byte[] b ? b : String.valueOf(example).getBytes(StandardCharsets.UTF_8);
                return Base64.getDecoder().decode(bytes);
            } catch (IllegalArgumentException _) {
                return CatsModelUtils.isByteArraySchema(property) ? null : example;
            }
        }
        if (example instanceof String s && s.contains("\n")) {
            return s.replace("\n", "");
        }
        return example;
    }

    private static Object formatTemporalExample(Schema<?> property, Object example, Function<Object, String> formatter) {
        if (example instanceof String str && !CatsModelUtils.isValueMatchingFormat(property, str)) {
            return null;
        }
        try {
            return formatter.apply(example);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    private static <T> T convertExample(Object example, Class<T> type) {
        return JsonUtils.getSimpleObjectMapper().convertValue(example, type);
    }

    private static Object coerceExampleToSchemaType(Schema<?> property, Object example) {
        if (CatsModelUtils.isArraySchema(property) && !(example instanceof Collection<?>) && !(example instanceof JsonNode n && n.isArray())) {
            return parseJsonExample(example, List.class);
        }
        if ((CatsModelUtils.isObjectSchema(property) || CatsModelUtils.isMapSchema(property))
                && !(example instanceof Map<?, ?>) && !(example instanceof JsonNode n && n.isObject())) {
            return parseJsonExample(example, Map.class);
        }
        if (CatsModelUtils.isIntegerSchema(property) && example instanceof String s) {
            return parseLongOrNull(s);
        }
        if (CatsModelUtils.isNumberSchema(property) && example instanceof String s) {
            return parseDecimalOrNull(s);
        }
        if (CatsModelUtils.isBooleanSchema(property) && example instanceof String s) {
            return parseBooleanOrNull(s);
        }
        return example;
    }

    private static Object parseJsonExample(Object example, Class<?> expectedType) {
        if (!(example instanceof String s)) {
            return null;
        }
        String trimmed = s.trim();
        boolean shapeOk = (expectedType == List.class && trimmed.startsWith("["))
                || (expectedType == Map.class && trimmed.startsWith("{"));
        if (!shapeOk) {
            return null;
        }
        try {
            return JsonUtils.getSimpleObjectMapper().readValue(trimmed, expectedType);
        } catch (Exception _) {
            return null;
        }
    }

    private static Long parseLongOrNull(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException _) {
            return null;
        }
    }

    private static BigDecimal parseDecimalOrNull(String s) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException _) {
            return null;
        }
    }

    private static @Nullable Boolean parseBooleanOrNull(String s) {
        String trimmed = s.trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private List<GeneratedExample> combineExampleLists(List<GeneratedExample> list1, List<GeneratedExample> list2) {
        logger.trace("combineExampleLists");
        if (list1.isEmpty()) {
            return list2;
        }
        if (list2.isEmpty()) {
            return list1;
        }

        List<GeneratedExample> combined = new ArrayList<>();
        for (GeneratedExample example1 : list1) {
            for (GeneratedExample example2 : list2) {
                combined.add(mergeExamples(example1, example2));
            }
        }
        return combined;
    }

    private Object resolvePropertyToExample(String propertyName, Schema propertySchema, boolean useExamples) {
        logger.trace("resolvePropertyToExample for property {}", propertyName);
        //examples will take first priority
        Object example = this.extractExampleFromSchema(propertySchema, useExamples && !bypassDeclaredExamples);
        if (example != null) {
            logger.trace("Example set in swagger spec, returning example: '{}'", example);
            return example;
        }

        List<Schema<?>> constraints = scalarAllOfConstraints(propertySchema);
        if (!constraints.isEmpty()) {
            keepOriginalSchema(propertyName, propertySchema);
            boolean string = inferScalarAllOfKind(propertySchema) == ScalarKind.STRING;
            Object previous = existingScalarAllOfCandidate(propertyName, propertySchema, constraints, string);
            recordRequestSchema(currentProperty, effectiveScalarSchema(constraints, string));
            return previous != null ? previous : generateScalarIntersection(propertyName, constraints, string);
        }

        Object enumOrDefault = this.getEnumOrDefault(propertySchema);
        if (enumOrDefault != null) {
            return enumOrDefault;
        }
        if (isExplicitNullSchema(propertySchema)) {
            return NullNode.getInstance();
        }

        Object generatedValueFromFormat = this.generateStringValue(propertyName, propertySchema);
        if (generatedValueFromFormat != null) {
            return generatedValueFromFormat;
        }

        return generateExampleBySchemaType(propertyName, propertySchema);
    }

    private List<Schema<?>> scalarAllOfConstraints(Schema<?> schema) {
        if (CatsUtil.isEmpty(schema.getAllOf())) {
            return List.of();
        }
        ScalarKind kind = inferScalarAllOfKind(schema);
        if (kind == ScalarKind.UNKNOWN) {
            return List.of();
        }
        List<Schema<?>> constraints = new ArrayList<>();
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        return collectScalarConstraints(schema, kind == ScalarKind.STRING, constraints, visited) ? constraints : List.of();
    }

    private static Schema<?> effectiveScalarSchema(List<Schema<?>> constraints, boolean string) {
        Schema<?> base = constraints.stream()
                .filter(part -> CatsModelUtils.getPrimaryType(part) != null)
                .findFirst()
                .map(CatsModelUtils::copySchema)
                .orElseGet(() -> new Schema<>().type(string ? "string" : "number"));
        for (Schema<?> part : constraints) {
            mergeScalarConstraintInto(base, part);
        }
        applyScalarAnnotations(base, constraints);
        return base;
    }

    /**
     * Keeps the access flags declared by any part, and the example and default closest to the property, as fuzzers read them from
     * the recorded schema.
     */
    private static void applyScalarAnnotations(Schema<?> target, List<Schema<?>> parts) {
        if (parts.stream().anyMatch(part -> Boolean.TRUE.equals(part.getReadOnly()))) {
            target.setReadOnly(true);
        }
        if (parts.stream().anyMatch(part -> Boolean.TRUE.equals(part.getWriteOnly()))) {
            target.setWriteOnly(true);
        }
        parts.stream().map(Schema::getExample).filter(Objects::nonNull).findFirst().ifPresent(target::setExample);
        parts.stream().map(Schema::getDefault).filter(Objects::nonNull).findFirst().ifPresent(target::setDefault);
    }

    private static List<Object> commonEnumValues(List<?> current, List<?> added) {
        if (CatsUtil.isEmpty(current)) {
            return new ArrayList<>(added);
        }
        Set<String> accepted = added.stream().map(String::valueOf).collect(Collectors.toSet());
        List<Object> common = current.stream().filter(value -> accepted.contains(String.valueOf(value))).collect(Collectors.toCollection(ArrayList::new));
        return common.isEmpty() ? new ArrayList<>(current) : common;
    }

    @SuppressWarnings("unchecked")
    private static void mergeScalarConstraintInto(Schema<?> target, Schema<?> source) {
        if (source.getPattern() != null && target.getPattern() == null) {
            target.setPattern(source.getPattern());
        }
        if (source.getFormat() != null && target.getFormat() == null) {
            target.setFormat(source.getFormat());
        }
        if (source.getConst() != null && target.getConst() == null) {
            target.setConst(source.getConst());
        }
        if (!CatsUtil.isEmpty(source.getEnum())) {
            ((Schema<Object>) target).setEnum(commonEnumValues(target.getEnum(), source.getEnum()));
        }
        if (source.getMinLength() != null) {
            target.setMinLength(target.getMinLength() == null
                    ? source.getMinLength() : Math.max(target.getMinLength(), source.getMinLength()));
        }
        if (source.getMaxLength() != null) {
            target.setMaxLength(target.getMaxLength() == null
                    ? source.getMaxLength() : Math.min(target.getMaxLength(), source.getMaxLength()));
        }
        NumericSchemaIntersection.tighten(target, source);
    }

    private enum ScalarKind {
        STRING, NUMERIC, UNKNOWN
    }

    private ScalarKind inferScalarAllOfKind(Schema<?> schema) {
        if (CatsModelUtils.isStringSchema(schema)) {
            return ScalarKind.STRING;
        }
        if (isNumericSchema(schema)) {
            return ScalarKind.NUMERIC;
        }
        if (CatsModelUtils.getPrimaryType(schema) != null) {
            return ScalarKind.UNKNOWN;
        }
        return inferBranchScalarKind(schema, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private ScalarKind inferBranchScalarKind(Schema<?> schema, Set<Schema<?>> visited) {
        if (schema == null || !visited.add(schema)) {
            return ScalarKind.UNKNOWN;
        }
        if (CatsModelUtils.isStringSchema(schema)) {
            return ScalarKind.STRING;
        }
        if (isNumericSchema(schema)) {
            return ScalarKind.NUMERIC;
        }
        if (schema.get$ref() != null) {
            ScalarKind refKind = inferBranchScalarKind(globalContext.getSchemaFromReference(schema.get$ref()), visited);
            if (refKind != ScalarKind.UNKNOWN) {
                return refKind;
            }
        }
        if (schema.getAllOf() != null) {
            for (Schema<?> branch : schema.getAllOf()) {
                ScalarKind branchKind = inferBranchScalarKind(branch, visited);
                if (branchKind != ScalarKind.UNKNOWN) {
                    return branchKind;
                }
            }
        }
        return ScalarKind.UNKNOWN;
    }

    private Object existingScalarAllOfCandidate(String propertyName, Schema<?> schema, List<Schema<?>> constraints, boolean string) {
        List<Schema> branches = schema.getAllOf();
        if (branches.stream().anyMatch(branch -> branch.get$ref() != null || !CatsUtil.isEmpty(branch.getAllOf()))
                || branches.stream().noneMatch(branch -> CatsModelUtils.getPrimaryType(branch) != null)) {
            return null;
        }
        Predicate<Object> matches;
        try {
            matches = scalarIntersectionValidator(constraints, string);
        } catch (IllegalArgumentException _) {
            return null;
        }
        return resolveAllOfSchemaProperties(schema, propertyName).stream()
                .flatMap(OpenAPIModelGeneratorV2::singleExampleValue).filter(matches).findFirst().orElse(null);
    }

    private static Stream<Object> singleExampleValue(GeneratedExample generated) {
        Map<String, Object> example = asMap(generated);
        return example.size() == 1 ? example.values().stream() : Stream.empty();
    }

    private boolean collectScalarConstraints(Schema<?> schema, boolean string, List<Schema<?>> constraints, Set<Schema<?>> visited) {
        if (schema == null || !isScalarConstraint(schema, string)) {
            return false;
        }
        if (!visited.add(schema)) {
            return true;
        }
        constraints.add(schema);
        if (schema.get$ref() != null
                && !collectScalarConstraints(globalContext.getSchemaFromReference(schema.get$ref()), string, constraints, visited)) {
            return false;
        }
        return schema.getAllOf() == null || schema.getAllOf().stream()
                .allMatch(branch -> collectScalarConstraints(branch, string, constraints, visited));
    }

    private List<GeneratedExample> applySharedAllOfPropertyConstraints(Schema<?> schema, List<GeneratedExample> examples) {
        if (examples.isEmpty()) {
            return examples;
        }
        Map<String, List<Schema<?>>> properties = new LinkedHashMap<>();
        collectAllOfProperties(schema, properties, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (properties.values().stream().noneMatch(definitions -> definitions.size() > 1)) {
            return examples;
        }
        List<GeneratedExample> repaired = new ArrayList<>(examples);
        properties.forEach((name, definitions) -> {
            if (definitions.size() > 1) {
                applySharedScalarConstraints(name, definitions, repaired);
            }
        });
        return repaired;
    }

    private void collectAllOfProperties(Schema<?> schema, Map<String, List<Schema<?>>> properties, Set<Schema<?>> visited) {
        if (schema == null || !visited.add(schema)) {
            return;
        }
        if (schema.getProperties() != null) {
            schema.getProperties().forEach((name, field) -> properties.computeIfAbsent(name, ignored -> new ArrayList<>()).add(field));
        }
        if (schema.get$ref() != null) {
            collectAllOfProperties(globalContext.getSchemaFromReference(schema.get$ref()), properties, visited);
        }
        if (schema.getAllOf() != null) {
            schema.getAllOf().forEach(branch -> collectAllOfProperties(branch, properties, visited));
        }
    }

    private void applySharedScalarConstraints(String name, List<Schema<?>> definitions, List<GeneratedExample> examples) {
        List<Schema<?>> resolved = definitions.stream()
                .map(this::resolveSchemaReference)
                .filter(Objects::nonNull)
                .toList();
        boolean string = resolved.stream().anyMatch(CatsModelUtils::isStringSchema);
        if (!string && resolved.stream().noneMatch(OpenAPIModelGeneratorV2::isNumericSchema)) {
            return;
        }
        List<Schema<?>> parts = new ArrayList<>();
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        if (!definitions.stream().allMatch(definition -> collectScalarConstraints(definition, string, parts, visited))) {
            return;
        }
        recordSharedAllOfScalarSchema(name, parts, string);
        resolveScalarValidator(parts, string)
                .ifPresent(matches -> replaceNonMatchingExamples(name, parts, string, matches, examples));
    }

    private void recordSharedAllOfScalarSchema(String name, List<Schema<?>> parts, boolean string) {
        String fieldPath = StringUtils.isBlank(currentProperty) || currentProperty.equals(name)
                ? name : currentProperty + "#" + name;
        recordRequestSchema(fieldPath, effectiveScalarSchema(parts, string));
    }

    private static Optional<Predicate<Object>> resolveScalarValidator(List<Schema<?>> parts, boolean string) {
        try {
            return Optional.of(scalarIntersectionValidator(parts, string));
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    private record CarriedTarget(String carrierKey, Map<String, Object> previous, Map<String, Object> target) {
    }

    private void replaceNonMatchingExamples(String name, List<Schema<?>> parts, boolean string,
                                            Predicate<Object> matches, List<GeneratedExample> examples) {
        Object replacement = null;
        for (int index = 0; index < examples.size(); index++) {
            GeneratedExample example = examples.get(index);
            CarriedTarget carried = resolveNonMatchingTarget(example, name, matches);
            if (carried == null) {
                continue;
            }
            if (replacement == null) {
                replacement = generateScalarIntersection(name, parts, string);
                if (!matches.test(replacement)) {
                    return;
                }
            }
            examples.set(index, buildUpdatedExample(example, carried, name, replacement));
        }
    }

    @SuppressWarnings("unchecked")
    private CarriedTarget resolveNonMatchingTarget(GeneratedExample example, String name, Predicate<Object> matches) {
        if (!(example.value() instanceof Map<?, ?>)) {
            return null;
        }
        Map<String, Object> previous = asMap(example);
        String carrierKey = previous instanceof SyntheticWrapper && previous.size() == 1
                ? previous.keySet().iterator().next() : null;
        Map<String, Object> target = carrierKey != null && previous.get(carrierKey) instanceof Map<?, ?> carried
                ? (Map<String, Object>) carried : previous;
        if (!target.containsKey(name) || matches.test(target.get(name))) {
            return null;
        }
        return new CarriedTarget(carrierKey, previous, target);
    }

    private static GeneratedExample buildUpdatedExample(GeneratedExample example, CarriedTarget carried,
                                                        String name, Object replacement) {
        // Branch examples may also be stored in the generator cache.
        Map<String, Object> target = carried.target();
        Map<String, Object> updatedTarget = target instanceof SyntheticWrapper ? new SyntheticWrapper(target) : new HashMap<>(target);
        updatedTarget.put(name, replacement);
        Map<String, Object> updated = carried.carrierKey() != null && target != carried.previous()
                ? wrapCarriedMap(carried.carrierKey(), updatedTarget) : updatedTarget;
        return new GeneratedExample(updated, example.requiredFields());
    }

    private static Map<String, Object> wrapCarriedMap(String carrierKey, Map<String, Object> carried) {
        Map<String, Object> wrapper = new SyntheticWrapper();
        wrapper.put(carrierKey, carried);
        return wrapper;
    }

    private Schema<?> resolveSchemaReference(Schema<?> schema) {
        return schema != null && schema.get$ref() != null
                ? globalContext.getSchemaFromReference(schema.get$ref()) : schema;
    }

    private static boolean isNumericSchema(Schema<?> schema) {
        return CatsModelUtils.isIntegerSchema(schema) || CatsModelUtils.isNumberSchema(schema);
    }

    private static boolean isScalarConstraint(Schema<?> schema, boolean string) {
        return isScalarConstraintShape(schema, string) && !CatsModelUtils.hasOneOf(schema) && !CatsModelUtils.hasAnyOf(schema);
    }

    private static boolean isScalarConstraintShape(Schema<?> schema, boolean string) {
        return schema != null
                && (CatsModelUtils.getPrimaryType(schema) == null || (string ? CatsModelUtils.isStringSchema(schema) : isNumericSchema(schema)))
                && schema.get$dynamicRef() == null
                && CatsUtil.isEmpty(schema.getProperties()) && schema.getDiscriminator() == null
                && schema.getNot() == null && schema.getIf() == null;
    }

    /**
     * Indicates that request body generation needs the containing string schema as well as its alternatives.
     * @param schema the request body schema
     * @return whether selecting request bodies branch by branch would lose constraints
     */
    public static boolean requiresWholeStringChoice(Schema<?> schema) {
        return isInlineStringChoice(schema) && (hasStringConstraints(schema)
                || stringChoiceBranches(schema).stream().anyMatch(branch -> !CatsModelUtils.isStringSchema(branch))
                || hasOverlappingStringValues(stringChoiceBranches(schema)));
    }

    private static boolean isInlineStringChoice(Schema<?> schema) {
        if (!hasInlineStringChoiceShape(schema)) {
            return false;
        }
        List<Schema> branches = stringChoiceBranches(schema);
        boolean hasStringType = CatsModelUtils.isStringSchema(schema)
                || branches.stream().anyMatch(CatsModelUtils::isStringSchema);
        return hasStringType
                && branches.stream().allMatch(OpenAPIModelGeneratorV2::isInlineStringChoiceBranch)
                && needsInlineStringChoiceHandling(schema, branches);
    }

    private static boolean hasInlineStringChoiceShape(Schema<?> schema) {
        return schema != null
                && CatsModelUtils.hasOneOf(schema) != CatsModelUtils.hasAnyOf(schema)
                && schema.get$ref() == null
                && CatsUtil.isEmpty(schema.getAllOf())
                && isScalarConstraintShape(schema, true);
    }

    private static boolean needsInlineStringChoiceHandling(Schema<?> schema, List<Schema> branches) {
        return hasStringConstraints(schema)
                || branches.stream().anyMatch(branch -> !CatsModelUtils.isStringSchema(branch))
                || (CatsModelUtils.hasOneOf(schema) && hasNonTrivialOneOfBranches(branches));
    }

    private static boolean hasNonTrivialOneOfBranches(List<Schema> branches) {
        return branches.stream().anyMatch(branch -> allowedStrings(branch) == null)
                || hasOverlappingStringValues(branches);
    }

    private static boolean isInlineStringChoiceBranch(Schema<?> branch) {
        return branch != null && branch.get$ref() == null && CatsUtil.isEmpty(branch.getAllOf())
                && isScalarConstraint(branch, true) && (CatsModelUtils.isStringSchema(branch) || hasStringConstraints(branch));
    }

    private static boolean hasStringConstraints(Schema<?> schema) {
        return schema.getPattern() != null || schema.getMinLength() != null || schema.getMaxLength() != null
                || schema.getFormat() != null || schema.getEnum() != null || schema.getConst() != null;
    }

    private static List<?> allowedStrings(Schema<?> schema) {
        return schema.getConst() != null ? List.of(schema.getConst()) : schema.getEnum();
    }

    private static boolean hasOverlappingStringValues(List<Schema> branches) {
        Set<Object> seen = new HashSet<>();
        for (Schema<?> branch : branches) {
            List<?> allowed = allowedStrings(branch);
            if (allowed != null) {
                Set<?> strings = new HashSet<>(allowed);
                if (strings.stream().filter(String.class::isInstance).anyMatch(value -> !seen.add(value))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Schema> stringChoiceBranches(Schema<?> schema) {
        return CatsModelUtils.hasOneOf(schema) ? schema.getOneOf() : schema.getAnyOf();
    }

    /**
     * Generates one value for each alternative. When every value matches several {@code oneOf} alternatives, no value is valid.
     * One which fits an alternative is still used for required fields, because APIs are more likely to accept it than a missing field.
     */
    private List<String> generateStringChoices(String propertyName, Schema<?> parent) {
        List<StringChoice> choices = collectStringChoices(propertyName, parent, CatsModelUtils.hasOneOf(parent));
        if (choices.isEmpty() && !optionalProperty && CatsModelUtils.hasOneOf(parent)) {
            choices = collectStringChoices(propertyName, parent, false).stream().limit(1).toList();
            if (!choices.isEmpty()) {
                globalContext.recordError("The values of the property '%s' match more than one oneOf alternative.".formatted(propertyName));
            }
        }
        if (choices.isEmpty()) {
            globalContext.recordError("A valid string could not be generated for the property '%s' using its alternatives.".formatted(propertyName));
        }
        Schema<?> requestSchema = choices.stream().map(StringChoice::branch).<Schema<?>>reduce(parent,
                (current, branch) -> stringChoiceRequestSchema(parent, branch, current), (_, last) -> last);
        recordRequestSchema(currentProperty, requestSchema);
        return choices.stream().map(StringChoice::value).distinct().toList();
    }

    private record StringChoice(String value, Schema<?> branch) {
    }

    private List<StringChoice> collectStringChoices(String propertyName, Schema<?> parent, boolean exclusive) {
        List<StringChoice> choices = new ArrayList<>();
        try {
            List<Schema> branches = stringChoiceBranches(parent);
            Predicate<String> validChoice = buildStringChoiceValidator(branches, exclusive);
            for (Schema<?> branch : branches) {
                if (choices.stream().map(StringChoice::value).distinct().count() >= maxExamples) {
                    break;
                }
                generateStringChoiceBranch(propertyName, parent, branch, validChoice).ifPresent(value -> choices.add(new StringChoice(value, branch)));
            }
        } catch (IllegalArgumentException _) {
            // An invalid pattern can prevent validating the enclosing choice.
        }
        return choices;
    }

    /**
     * Picks the schema field fuzzers see for a string choice. A parent declaring {@code type: string} stays the
     * request schema. A parent that only lists alternatives carries no type, so the string branch that produced
     * the generated value is used instead; otherwise fuzzers would no longer recognise the field as a string.
     */
    private static Schema<?> stringChoiceRequestSchema(Schema<?> parent, Schema<?> generatedBranch, Schema<?> current) {
        boolean branchDescribesString = !CatsModelUtils.isStringSchema(parent) && CatsModelUtils.isStringSchema(generatedBranch);
        return branchDescribesString ? generatedBranch : current;
    }

    private static Predicate<String> buildStringChoiceValidator(List<Schema> branches, boolean oneOf) {
        if (!oneOf) {
            return candidate -> true;
        }
        List<StringConstraints> choices = branches.stream().map(branch -> StringConstraints.from(List.of(branch))).toList();
        return candidate -> matchesExactlyOneChoice(candidate, choices);
    }

    /**
     * Applies {@code oneOf} exclusivity using only what can be decided. A branch whose format is not validated accepts
     * every value, so it cannot prove an overlap: it only vouches for a candidate that no decidable branch matches.
     */
    private static boolean matchesExactlyOneChoice(String candidate, List<StringConstraints> choices) {
        long decidableMatches = choices.stream()
                .filter(StringConstraints::isDecidable)
                .filter(choice -> choice.matches(candidate))
                .limit(2)
                .count();
        boolean undecidableMatch = choices.stream()
                .filter(Predicate.not(StringConstraints::isDecidable))
                .anyMatch(choice -> choice.matches(candidate));
        return decidableMatches == 1 || (decidableMatches == 0 && undecidableMatch);
    }

    private Optional<String> generateStringChoiceBranch(String propertyName, Schema<?> parent, Schema<?> branch, Predicate<String> validChoice) {
        try {
            StringConstraints combined = StringConstraints.from(List.of(parent, branch));
            Object example = existingStringChoiceCandidate(propertyName, branch);
            String value = example instanceof String text && combined.matches(text) && validChoice.test(text)
                    ? text : sampleMatchingString(propertyName, combined, validChoice);
            return Optional.ofNullable(value);
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    private Object existingStringChoiceCandidate(String propertyName, Schema<?> branch) {
        if (!CatsModelUtils.isStringSchema(branch)) {
            return extractExampleFromSchema(branch, examplesFlags.useSchemaExamples() && !bypassDeclaredExamples);
        }
        return generateExamplesForSchema(propertyName, branch).stream().flatMap(OpenAPIModelGeneratorV2::singleExampleValue)
                .filter(String.class::isInstance).findFirst().orElse(null);
    }

    private static Predicate<Object> scalarIntersectionValidator(List<Schema<?>> parts, boolean string) {
        if (string) {
            StringConstraints constraints = StringConstraints.from(parts);
            return value -> value instanceof String text && constraints.matches(text);
        }
        return value -> NumericSchemaIntersection.matches(value, parts);
    }

    private Object generateScalarIntersection(String propertyName, List<Schema<?>> constraints, boolean string) {
        Object example = validIntersectionExample(constraints, string);
        if (example != null) {
            return example;
        }
        if (string) {
            return generateStringAllOf(propertyName, constraints);
        }
        BigDecimal value = NumericSchemaIntersection.generate(constraints, useDefaults);
        if (value == null) {
            globalContext.recordError("A valid number could not be generated for the property '%s' using its allOf constraints.".formatted(propertyName));
        }
        return value;
    }

    private Object validIntersectionExample(List<Schema<?>> constraints, boolean string) {
        if (!examplesFlags.useSchemaExamples() || bypassDeclaredExamples) {
            return null;
        }
        try {
            Predicate<Object> matches = scalarIntersectionValidator(constraints, string);
            for (Schema<?> schema : constraints.reversed()) {
                Object example = extractExampleFromSchema(schema, true);
                if (matches.test(example)) {
                    return example;
                }
            }
        } catch (IllegalArgumentException _) {
            // Generation reports an invalid constraint if it cannot produce a value.
        }
        return null;
    }

    private String generateStringAllOf(String propertyName, List<Schema<?>> constraints) {
        List<String> expressions = constraints.stream().map(Schema::getPattern).filter(Objects::nonNull).distinct().toList();
        return generateAndRecordIfExceptionThrown(propertyName, expressions.toString(), () -> {
            String value = sampleMatchingString(propertyName, StringConstraints.from(constraints, expressions), candidate -> true);
            if (value == null) {
                throw new IllegalArgumentException("No string found matching allOf constraints");
            }
            return value;
        });
    }

    private String sampleMatchingString(String propertyName, StringConstraints combined, Predicate<String> additionalCheck) {
        if (combined.min() > combined.max()) {
            return null;
        }
        Predicate<String> matches = candidate -> combined.matches(candidate) && additionalCheck.test(candidate);
        List<?> allowedValues = firstAllowedStringValues(combined.parts()).orElse(null);
        if (allowedValues != null) {
            return allowedValues.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .filter(matches)
                    .findFirst()
                    .orElse(null);
        }
        return sampleDefaultString(combined.parts(), matches)
                .orElseGet(() -> sampleGeneratedString(propertyName, combined, matches));
    }

    private static Optional<List<?>> firstAllowedStringValues(List<Schema<?>> constraints) {
        return constraints.stream()
                .filter(constraint -> constraint.getConst() != null || constraint.getEnum() != null)
                .findFirst()
                .map(constraint -> constraint.getConst() != null ? List.of(constraint.getConst()) : constraint.getEnum());
    }

    private Optional<String> sampleDefaultString(List<Schema<?>> constraints, Predicate<String> matches) {
        if (!useDefaults) {
            return Optional.empty();
        }
        return constraints.stream()
                .map(Schema::getDefault)
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .filter(matches)
                .findFirst();
    }

    private String sampleGeneratedString(String propertyName, StringConstraints combined, Predicate<String> matches) {
        int min = combined.min();
        int max = combined.max();
        String format = combined.parts().stream().map(Schema::getFormat).filter(Objects::nonNull).findFirst().orElse(null);
        int generationMax = max > StringGenerator.DEFAULT_MAX_LENGTH
                ? Math.clamp(StringGenerator.DEFAULT_MAX_WHEN_NOT_PRESENT, min, max) : max;
        Schema<String> generationSchema = new Schema<String>().type("string").format(format).minLength(min).maxLength(generationMax);
        if (generateStringValue(propertyName, generationSchema) instanceof String value && matches.test(value)) {
            return value;
        }
        String sampled = sampleBoundedString(generationSchema, combined.patterns(), min, generationMax, matches);
        if (sampled != null) {
            return sampled;
        }
        return matches.test("") ? "" : null;
    }

    private static String sampleBoundedString(Schema<String> generationSchema, List<Pattern> patterns,
                                              int min, int generationMax, Predicate<String> matches) {
        if (generationMax <= 0) {
            return null;
        }
        String value = patterns.isEmpty()
                ? sampleUnconstrainedString(generationSchema, min, generationMax, matches)
                : sampleStringPatterns(patterns, min, generationMax, matches);
        return value != null && matches.test(value) ? value : null;
    }

    private static String sampleUnconstrainedString(Schema<String> generationSchema, int min, int generationMax, Predicate<String> matches) {
        String candidate = StringGenerator.generateValueBasedOnMinMax(generationSchema);
        if (candidate != null && matches.test(candidate)) {
            return candidate;
        }
        int[] boundaryLengths = min > 0 && min != generationMax ? new int[]{min, generationMax} : new int[]{generationMax};
        for (int length : boundaryLengths) {
            String boundary = StringGenerator.generate(StringGenerator.ALPHANUMERIC_PLUS, length, length);
            if (matches.test(boundary)) {
                return boundary;
            }
        }
        return null;
    }

    private static String sampleStringPatterns(List<Pattern> patterns, int min, int max, Predicate<String> matches) {
        List<String> fragments = new ArrayList<>();
        for (Pattern pattern : patterns) {
            PatternSample sample = sampleSinglePattern(pattern, min, max, matches);
            if (sample.exactMatch() != null) {
                return sample.exactMatch();
            }
            if (sample.shortestFragment() != null) {
                fragments.add(sample.shortestFragment());
            }
        }

        // Separate substring patterns may need different parts of the same string.
        String joined = String.join("", fragments);
        if (matches.test(joined)) {
            return joined;
        }
        String reversed = String.join("", fragments.reversed());
        return matches.test(reversed) ? reversed : null;
    }

    private static PatternSample sampleSinglePattern(Pattern pattern, int min, int max, Predicate<String> matches) {
        String fragment = null;
        for (int attempt = 0; attempt < MAX_STRING_ALL_OF_ATTEMPTS_PER_PATTERN; attempt++) {
            String value = tryGeneratePatternValue(pattern, attempt == 0 ? 0 : min, max);
            if (value == null) {
                break;
            }
            if (matches.test(value)) {
                return new PatternSample(value, fragment);
            }
            fragment = shorterMatchingFragment(fragment, value, pattern);
        }
        return new PatternSample(null, fragment);
    }

    private static String tryGeneratePatternValue(Pattern pattern, int min, int max) {
        try {
            return StringGenerator.generate(pattern.pattern(), min, max);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    private static String shorterMatchingFragment(String current, String candidate, Pattern pattern) {
        boolean shorter = current == null || candidate.length() < current.length();
        return shorter && StringGenerator.containsPattern(candidate, pattern) ? candidate : current;
    }

    private record PatternSample(String exactMatch, String shortestFragment) {
    }

    private record StringConstraints(List<Schema<?>> parts, int min, int max, List<Pattern> patterns) {
        private static StringConstraints from(List<Schema<?>> parts) {
            return from(parts, parts.stream().map(Schema::getPattern).filter(Objects::nonNull).distinct().toList());
        }

        private static StringConstraints from(List<Schema<?>> parts, List<String> expressions) {
            int min = Math.max(0, parts.stream().map(Schema::getMinLength).filter(Objects::nonNull).mapToInt(Integer::intValue).max().orElse(0));
            int max = parts.stream().map(Schema::getMaxLength).filter(Objects::nonNull).mapToInt(Integer::intValue).min().orElse(Integer.MAX_VALUE);
            return new StringConstraints(parts, min, max, expressions.stream().map(CatsModelUtils::compilePattern).toList());
        }

        private boolean isDecidable() {
            return parts.stream().allMatch(CatsModelUtils::isSchemaFormatValidated);
        }

        private boolean matches(String value) {
            int length = value.codePointCount(0, value.length());
            return length >= min && length <= max
                    && parts.stream().allMatch(part -> matchesStringConstraint(part, value))
                    && patterns.stream().allMatch(pattern -> StringGenerator.containsPattern(value, pattern));
        }

        private static boolean matchesStringConstraint(Schema<?> schema, String value) {
            return !Boolean.FALSE.equals(schema.getBooleanSchemaValue())
                    && (schema.getConst() == null || value.equals(schema.getConst()))
                    && (schema.getEnum() == null || schema.getEnum().contains(value))
                    && CatsModelUtils.isValueMatchingSchemaFormat(schema, value);
        }
    }

    private Object resolvePropertyToExample(String propertyName, Schema propertySchema) {
        return resolvePropertyToExample(propertyName, propertySchema, examplesFlags.usePropertyExamples());
    }

    private <T> Object generateExampleBySchemaType(String propertyName, Schema<T> propertySchema) {
        if (CatsModelUtils.isStringSchema(propertySchema)) {
            return this.getExampleFromStringSchema(propertyName, propertySchema);
        }
        if (CatsModelUtils.isBooleanSchema(propertySchema)) {
            return this.getExampleFromBooleanSchema();
        }
        if (CatsModelUtils.isNumberSchema(propertySchema)) {
            return this.getExampleFromNumberSchema(propertyName, propertySchema);
        }
        if (CatsModelUtils.isIntegerSchema(propertySchema)) {
            return this.getExampleFromIntegerSchema(propertyName, propertySchema);
        }
        if (isObjectLikeSchema(propertySchema)) {
            return this.getExampleForObjectSchema(propertySchema);
        }
        if (propertySchema.getAdditionalProperties() instanceof Schema) {
            return this.getExampleFromAdditionalPropertiesSchema(propertyName, propertySchema);
        }
        if (isUntypedFreeFormProperty(propertySchema)) {
            return generateExampleForUntypedProperty(propertySchema);
        }
        if (isNonStandardDeclaredType(propertySchema)) {
            return generateExampleForNonStandardType(propertySchema);
        }
        return null;
    }

    private boolean isObjectLikeSchema(Schema<?> propertySchema) {
        return CatsModelUtils.isObjectSchema(propertySchema)
                || isOpenAdditionalPropertiesObject(propertySchema)
                || isImplicitObjectConstraintSchema(propertySchema);
    }

    private boolean isUntypedFreeFormProperty(Schema<?> propertySchema) {
        return StringUtils.isNotBlank(currentProperty)
                && !Boolean.FALSE.equals(propertySchema.getBooleanSchemaValue())
                && CatsModelUtils.getPrimaryType(propertySchema) == null
                && !CatsModelUtils.isComposedSchema(propertySchema)
                && propertySchema.get$ref() == null;
    }

    private Object generateExampleForUntypedProperty(Schema<?> propertySchema) {
        if (propertySchema.getFormat() != null) {
            Object formatted = validDataFormat.generate(propertySchema, currentProperty);
            if (formatted != null) {
                return formatted;
            }
        }
        Object declared = extractExampleFromSchema(propertySchema, true);
        return declared != null ? declared : StringGenerator.generate(StringGenerator.ALPHANUMERIC_PLUS, 2, 10);
    }

    private Object generateExampleForNonStandardType(Schema<?> propertySchema) {
        Object declared = resolveDeclaredExample(propertySchema);
        if (declared != null) {
            return declared;
        }
        return propertySchema.getDefault() != null
                ? propertySchema.getDefault()
                : StringGenerator.generate(StringGenerator.ALPHANUMERIC_PLUS, 2, 10);
    }

    private static boolean isImplicitObjectConstraintSchema(Schema<?> schema) {
        return schema != null
                && CatsModelUtils.getPrimaryType(schema) == null
                && !CatsModelUtils.isComposedSchema(schema)
                && !CatsModelUtils.isArraySchema(schema)
                && schema.get$ref() == null
                && (!CatsUtil.isEmpty(schema.getProperties()) || !CatsUtil.isEmpty(schema.getRequired())
                        || schema.getMinProperties() != null || schema.getMaxProperties() != null
                        || !CatsUtil.isEmpty(schema.getPatternProperties()));
    }

    private static boolean isNonStandardDeclaredType(Schema<?> schema) {
        String type = CatsModelUtils.getPrimaryType(schema);
        return type != null && !Set.of("string", "integer", "number", "boolean", "array", "object", "null")
                .contains(type.toLowerCase(Locale.ROOT));
    }

    private <T> Object getExampleForObjectSchema(Schema<T> property) {
        Object example = extractExampleFromSchema(property, examplesFlags.usePropertyExamples() && !bypassDeclaredExamples);
        if (example != null) {
            return example;
        }
        if (CatsModelUtils.isEmptyObjectSchema(property) || isOpenAdditionalPropertiesObject(property)
                || isImplicitObjectConstraintSchema(property)) {
            return buildFreeFormObjectExample(property);
        }
        return isPatternPropertiesOnlyObject(property) ? buildPatternPropertiesObjectExample(property) : null;
    }

    private static boolean hasImplicitObjectProperties(Schema<?> schema) {
        return !CatsUtil.isEmpty(schema.getProperties())
                && schema.getType() == null
                && CatsUtil.isEmpty(schema.getTypes())
                && !CatsModelUtils.isComposedSchema(schema)
                && schema.get$ref() == null;
    }

    private static boolean isOpenAdditionalPropertiesObject(Schema<?> property) {
        boolean objectOrUntyped = CatsModelUtils.isObjectSchema(property)
                || CatsModelUtils.isType(property, "object")
                || (property.getType() == null && CatsUtil.isEmpty(property.getTypes()));
        boolean openAdditional = Boolean.TRUE.equals(property.getAdditionalProperties())
                || (property.getAdditionalProperties() instanceof Schema<?> addSchema
                        && Boolean.TRUE.equals(addSchema.getBooleanSchemaValue()));
        return objectOrUntyped
                && openAdditional
                && CatsUtil.isEmpty(property.getProperties())
                && CatsUtil.isEmpty(property.getPatternProperties())
                && !CatsModelUtils.isComposedSchema(property)
                && property.get$ref() == null;
    }

    private static boolean isPatternPropertiesOnlyObject(Schema<?> property) {
        return CatsUtil.isEmpty(property.getProperties()) && !CatsUtil.isEmpty(property.getPatternProperties())
                && !CatsModelUtils.isComposedSchema(property) && property.get$ref() == null;
    }

    private Map<String, Object> buildPatternPropertiesObjectExample(Schema<?> property) {
        int minProperties = Math.min(Optional.ofNullable(property.getMinProperties()).orElse(0), MAX_PATTERN_PROPERTIES_ENTRIES);
        Map.Entry<String, Schema> firstPattern = property.getPatternProperties().entrySet().iterator().next();
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < minProperties; i++) {
            String key = generatePatternPropertyKey(firstPattern.getKey(), result, i);
            result.put(key, Optional.ofNullable(resolvePropertyToExample(key, firstPattern.getValue())).orElse("value"));
        }
        return result;
    }

    private static String generatePatternPropertyKey(String pattern, Map<String, Object> existing, int index) {
        String candidate = generateFromPatternOrNull(pattern);
        return candidate != null && !existing.containsKey(candidate) ? candidate : "key" + (index + 1);
    }

    private static String generateFromPatternOrNull(String pattern) {
        try {
            return StringGenerator.generate(pattern, 1, 8);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    private Map<String, Object> buildFreeFormObjectExample(Schema<?> property) {
        int minProps = property.getMinProperties() != null ? property.getMinProperties() : 0;
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < minProps; i++) {
            String key = generateAdditionalPropertyKey("property", property, i, result.keySet());
            result.put(key, "value");
        }
        return result;
    }

    private Object getExampleFromBooleanSchema() {
        return random.nextBoolean();
    }

    private Object getExampleFromIntegerSchema(String propertyName, Schema<?> property) {
        NumericBounds bounds = integerBounds(propertyName, NumericBounds.of(property).asIntegers());
        BigDecimal value = BigDecimal.valueOf((long) randomNumber(toDouble(bounds.min()), toDouble(bounds.max())));
        long result = snapToMultipleOf(value, property, bounds).longValue();

        if (CatsModelUtils.isShortIntegerSchema(property)) {
            return (int) result;
        }
        return result;
    }

    private static NumericBounds integerBounds(String propertyName, NumericBounds declared) {
        if (declared.max() != null) {
            return declared.isEmpty() ? new NumericBounds(declared.max(), false, declared.max(), false) : declared;
        }
        boolean offset = propertyName != null && propertyName.toLowerCase(Locale.ROOT).endsWith("offset");
        BigDecimal min = ObjectUtils.firstNonNull(declared.min(), offset ? BigDecimal.ZERO : BigDecimal.ONE);
        BigDecimal max = isPaginationPageProperty(propertyName) ? min : min.add(BigDecimal.valueOf(DEFAULT_INTEGER_RANGE));
        return new NumericBounds(min, false, max, false);
    }

    private static boolean isPaginationPageProperty(String propertyName) {
        return propertyName != null && SMALL_POSITIVE_INTEGER_LEAVES.contains(WordUtils.normalizeLeaf(propertyName));
    }

    private Object getExampleFromNumberSchema(String propertyName, Schema<?> property) {
        NumericBounds bounds = numberBounds(propertyName, NumericBounds.of(property));
        double raw = randomNumber(toDouble(bounds.min()), toDouble(bounds.max()));
        BigDecimal value = BigDecimal.valueOf(raw);
        if (!bounds.contains(value) && !bounds.isEmpty()) {
            value = bounds.min() != null && bounds.max() != null ? bounds.middle() : bounds.closestTo(value);
        }
        if (hasPositiveStep(property)) {
            return snapToMultipleOf(value, property, bounds);
        }
        if (CatsModelUtils.isFloatSchema(property)) {
            return value.floatValue();
        }
        return value.doubleValue();
    }

    private static NumericBounds numberBounds(String propertyName, NumericBounds declared) {
        if (declared.min() != null || declared.max() != null || propertyName == null) {
            return declared;
        }
        String leaf = WordUtils.normalizeLeaf(propertyName);
        if (leaf.equals("lat") || leaf.endsWith("latitude")) {
            return new NumericBounds(BigDecimal.valueOf(-90), false, BigDecimal.valueOf(90), false);
        }
        if (leaf.equals("lon") || leaf.equals("lng") || leaf.endsWith("longitude")) {
            return new NumericBounds(BigDecimal.valueOf(-180), false, BigDecimal.valueOf(180), false);
        }
        return declared;
    }

    private static Double toDouble(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    private static boolean hasPositiveStep(Schema<?> property) {
        return property.getMultipleOf() != null && property.getMultipleOf().signum() > 0;
    }

    private static BigDecimal snapToMultipleOf(BigDecimal value, Schema<?> property, NumericBounds bounds) {
        if (!hasPositiveStep(property)) {
            return value;
        }
        BigDecimal step = property.getMultipleOf();
        return bounds.multipleNextTo(value, step).orElseGet(() -> value.divide(step, 0, RoundingMode.DOWN).multiply(step));
    }

    Map<String, Object> getExampleFromAdditionalPropertiesSchema(String propertyName, Schema property) {
        logger.trace("getExampleFromAdditionalPropertiesSchema for property {}", propertyName);
        if (globalContext.getAdditionalProperties().containsKey(propertyName)) {
            return globalContext.getAdditionalProperties().get(propertyName);
        }
        Map<String, Object> mp = new HashMap<>();
        String mapKey = generateAdditionalPropertyKey(propertyName, property);

        if (property.getName() != null && property.getPropertyNames() == null) {
            mp.put(property.getName(), resolvePropertyToExample(propertyName, (Schema) property.getAdditionalProperties()));
        } else if (((Schema) property.getAdditionalProperties()).get$ref() != null) {
            Schema innerSchema = (Schema) property.getAdditionalProperties();
            Schema addPropSchema = this.globalContext.getSchemaFromReference(innerSchema.get$ref());
            if (isCyclicAdditionalPropertiesCall()) {
                return Map.of();
            }
            mp.put(mapKey, resolvePropertyToExample(propertyName, addPropSchema));
        } else {
            mp.put(mapKey, resolvePropertyToExample(propertyName, (Schema) property.getAdditionalProperties()));
        }

        globalContext.getAdditionalProperties().put(propertyName, mp);
        return mp;
    }

    private String generateAdditionalPropertyKey(String propertyName, Schema<?> property) {
        String fallback = property.getName();
        return property.getPropertyNames() == null && fallback != null ? fallback : generateAdditionalPropertyKey(propertyName, property, 0, Set.of());
    }

    private String generateAdditionalPropertyKey(String propertyName, Schema<?> property, int index, Set<String> usedKeys) {
        Schema<?> propertyNames = property.getPropertyNames();
        if (propertyNames != null) {
            String generatedKey = generateKeyFromPropertyNames(propertyName, propertyNames, index, usedKeys);
            if (generatedKey != null) {
                return generatedKey;
            }
        }
        return index == 0 ? "key" : "key" + (index + 1);
    }

    private String generateKeyFromPropertyNames(String propertyName, Schema<?> propertyNames, int index, Set<String> usedKeys) {
        Schema<?> resolved = resolveSchemaRef(propertyNames);
        if (resolved == null) {
            return null;
        }
        if (!CatsUtil.isEmpty(resolved.getEnum())) {
            List<String> validEnumKeys = resolved.getEnum().stream()
                    .filter(Objects::nonNull)
                    .map(Object::toString)
                    .filter(key -> !key.isEmpty())
                    .toList();
            if (validEnumKeys.isEmpty()) {
                return null;
            }
            return validEnumKeys.stream()
                    .filter(Predicate.not(usedKeys::contains))
                    .findFirst()
                    .orElseGet(() -> validEnumKeys.get(index % validEnumKeys.size()));
        }
        Schema<?> keySchema = ensureStringKeySchema(resolved);
        String lastCandidate = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            Object generated = resolvePropertyToExample(propertyName + "#propertyName", keySchema, false);
            if (generated instanceof String key && !key.isEmpty()) {
                lastCandidate = key;
                if (!usedKeys.contains(key)) {
                    return key;
                }
            }
        }
        return lastCandidate;
    }

    private static Schema<?> ensureStringKeySchema(Schema<?> schema) {
        if (CatsModelUtils.getPrimaryType(schema) != null || CatsModelUtils.isComposedSchema(schema)) {
            return schema;
        }
        Schema<?> copy = CatsModelUtils.copySchema(schema);
        copy.setType("string");
        return copy;
    }

    /**
     * This is only used for additionalProperties that are refer themselves.
     *
     * @return true if this is a cyclic call, false otherwise
     */
    private boolean isCyclicAdditionalPropertiesCall() {
        int currentCount = callStackCounter.getOrDefault(currentProperty, 0);
        if (currentCount > selfReferenceDepth) {
            callStackCounter.remove(currentProperty);
            return true;
        }
        callStackCounter.put(currentProperty, currentCount + 1);
        return false;
    }

    double randomNumber(Double min, Double max) {
        if (min != null && max != null) {
            double range = max - min;
            if (range == 0.0) {
                return min;
            }
            return random.nextDouble() * range + min;
        } else if (min != null) {
            return random.nextDouble() * 100000.0 + min;
        } else if (max != null) {
            if (max == 0.0) {
                return 0.0;
            }
            return max > 0 ? random.nextDouble() * max : max - random.nextDouble() * 100000.0;
        } else {
            return random.nextDouble() * 100000.0;
        }
    }

    private boolean hasValidRef(Schema schema) {
        if (schema.get$ref() != null) {
            Schema resolved = globalContext.getSchemaFromReference(schema.get$ref());
            return resolved != null;
        }
        return false;
    }

    private static GeneratedExample mergeExamples(GeneratedExample first, GeneratedExample second) {
        Object merged = mergeObjectValues(branchObject(first), branchObject(second));
        return new GeneratedExample(merged, unionRequiredFields(first, second));
    }

    private static Object branchObject(GeneratedExample example) {
        if (example.value() instanceof SyntheticWrapper wrapper && wrapper.size() == 1
                && wrapper.values().iterator().next() instanceof Map<?, ?> object) {
            return object;
        }
        return example.value();
    }

    private static Object mergeObjectValues(Object first, Object second) {
        if (second instanceof NullNode && first instanceof Map<?, ?>) {
            return first;
        }
        if (!(first instanceof Map<?, ?> left) || !(second instanceof Map<?, ?> right)) {
            return second;
        }
        // Branch maps may be cached and reused in another variant.
        Map<Object, Object> merged = new LinkedHashMap<>(left);
        right.forEach((key, value) -> merged.put(key, mergeObjectValues(merged.get(key), value)));
        return merged;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(GeneratedExample example) {
        return (Map<String, Object>) example.value();
    }

    private static Set<String> unionRequiredFields(GeneratedExample... examples) {
        Set<String> requiredFields = new LinkedHashSet<>();
        for (GeneratedExample example : examples) {
            requiredFields.addAll(example.requiredFields());
        }
        return requiredFields;
    }

    private static String appendRequiredProperty(String parent, String property) {
        return StringUtils.isBlank(parent) ? property : parent + "#" + property;
    }

    private Set<String> collectRequiredFields(Schema<?> schema, String parent, Set<Schema<?>> visited) {
        return collectRequiredFields(schema, null, parent, visited);
    }

    private Set<String> collectRequiredFields(Schema<?> schema, JsonElement exampleNode, String parent, Set<Schema<?>> visited) {
        RequiredWalk walk = new RequiredWalk(visited, new LinkedHashSet<>());
        collectRequiredFields(schema, exampleNode, parent, walk);
        return walk.requiredFields();
    }

    private void collectRequiredFields(Schema<?> schema, JsonElement exampleNode, String parent, RequiredWalk walk) {
        Schema<?> resolved = resolveSchemaRef(schema);
        if (resolved == null) {
            return;
        }
        if (exampleNode != null && exampleNode.isJsonArray() && !CatsModelUtils.isArraySchema(resolved)) {
            collectRequiredFieldsForArrayElements(resolved, exampleNode, parent, walk);
            return;
        }
        if (!walk.visited().add(resolved)) {
            return;
        }

        try {
            if (schema.get$ref() != null && !CatsUtil.isEmpty(schema.getRequired())) {
                schema.getRequired().stream()
                        .map(req -> appendRequiredProperty(parent, req))
                        .forEach(walk.requiredFields()::add);
            }
            collectPropertyRequiredFields(resolved, exampleNode, parent, walk);
            collectArrayItemsRequiredFields(resolved, exampleNode, parent, walk);
            collectAllOfBranchRequiredFields(resolved, exampleNode, parent, walk);
            collectPolymorphicRequiredFields(resolved, exampleNode, parent, walk);
            collectConditionalRequiredFields(resolved, exampleNode, parent, walk);
        } finally {
            walk.visited().remove(resolved);
        }
    }

    private void collectConditionalRequiredFields(Schema<?> schema, JsonElement exampleNode, String parent, RequiredWalk walk) {
        if (!hasConditionalBranch(schema) || exampleNode == null || !exampleNode.isJsonObject()) {
            return;
        }
        try {
            JsonNode node = Json.mapper().readTree(exampleNode.toString());
            boolean matched = exampleValidator.validate(node, schema.getIf(), ExampleValueValidator.Direction.REQUEST, true).isEmpty();
            Schema<?> branch = resolveSchemaRef(matched ? schema.getThen() : schema.getElse());
            if (branch != null) {
                collectRequiredFields(branch, exampleNode, parent, walk);
            }
        } catch (JsonProcessingException _) {
            // Unparseable example snippet; skip conditional branch evaluation.
        }
    }

    private Schema<?> resolveSchemaRef(Schema<?> schema) {
        if (schema == null) {
            return null;
        }
        return schema.get$ref() != null ? globalContext.getSchemaFromReference(schema.get$ref()) : schema;
    }

    private void collectPropertyRequiredFields(Schema<?> schema, JsonElement exampleNode, String parent, RequiredWalk walk) {
        Set<String> requiredProperties = new HashSet<>(Optional.ofNullable(schema.getRequired()).orElse(Collections.emptyList()));
        Map<String, Schema> properties = Optional.ofNullable(schema.getProperties()).orElse(Collections.emptyMap());
        JsonObject exampleObj = exampleNode != null && exampleNode.isJsonObject() ? exampleNode.getAsJsonObject() : null;

        for (Map.Entry<String, Schema> property : properties.entrySet()) {
            String propName = property.getKey();
            String propertyPath = appendRequiredProperty(parent, propName);
            boolean isRequired = requiredProperties.contains(propName);
            if (isRequired) {
                walk.requiredFields().add(propertyPath);
            }
            JsonElement childNode = exampleObj != null ? exampleObj.get(propName) : null;
            boolean hasNonNullChild = childNode != null && !childNode.isJsonNull();
            if (hasNonNullChild || exampleObj == null || isRequired) {
                collectRequiredFields(property.getValue(), hasNonNullChild ? childNode : null, propertyPath, walk);
            }
        }
        requiredProperties.stream()
                .filter(Predicate.not(properties::containsKey))
                .map(req -> appendRequiredProperty(parent, req))
                .forEach(walk.requiredFields()::add);
    }

    private void collectArrayItemsRequiredFields(Schema<?> schema, JsonElement exampleNode, String parent, RequiredWalk walk) {
        if (schema.getItems() == null) {
            return;
        }
        if (exampleNode != null && exampleNode.isJsonArray()) {
            collectRequiredFieldsForArrayElements(schema.getItems(), exampleNode, parent, walk);
        } else {
            collectRequiredFields(schema.getItems(), null, parent, walk);
        }
    }

    private void collectRequiredFieldsForArrayElements(Schema<?> itemSchema, JsonElement arrayNode,
                                                       String parent, RequiredWalk walk) {
        if (arrayNode.getAsJsonArray().isEmpty()) {
            collectRequiredFields(itemSchema, null, parent, walk);
            return;
        }
        for (JsonElement element : arrayNode.getAsJsonArray()) {
            collectRequiredFields(itemSchema, element, parent, walk);
        }
    }

    private void collectAllOfBranchRequiredFields(Schema<?> schema, JsonElement exampleNode, String parent, RequiredWalk walk) {
        if (schema.getAllOf() == null) {
            return;
        }
        walk.requiredFields().addAll(collectAllOfRequiredFields(schema, parent));
        for (Schema<?> subSchema : schema.getAllOf()) {
            collectRequiredFields(subSchema, exampleNode, parent, walk);
        }
    }

    private void collectPolymorphicRequiredFields(Schema<?> schema, JsonElement exampleNode, String parent, RequiredWalk walk) {
        Optional<Schema<?>> discriminatorSubtype = resolveDiscriminatorSubtype(schema, exampleNode);
        if (discriminatorSubtype.isPresent()) {
            collectRequiredFields(discriminatorSubtype.get(), exampleNode, parent, walk);
            return;
        }
        List<Schema<?>> candidates = CatsModelUtils.filterPolymorphicBaseSchemas(
                        CatsModelUtils.getChoiceBranches(schema), globalContext::getSchemaFromReference)
                .stream()
                .<Schema<?>>map(s -> (Schema<?>) s)
                .filter(candidate -> !isNullSchema(candidate) || isRequiredOnlyChoice(candidate, exampleNode))
                .toList();
        if (candidates.isEmpty()) {
            return;
        }
        List<Schema<?>> selected = exampleNode != null && exampleNode.isJsonObject()
                ? selectMatchingVariants(candidates, exampleNode.getAsJsonObject(), CatsModelUtils.hasOneOf(schema))
                : candidates;
        for (Schema<?> composedSchema : selected) {
            collectRequiredFields(composedSchema, exampleNode, parent, walk);
        }
    }

    private static boolean isRequiredOnlyChoice(Schema<?> candidate, JsonElement exampleNode) {
        return exampleNode != null && exampleNode.isJsonObject() && !CatsUtil.isEmpty(candidate.getRequired());
    }

    private Optional<Schema<?>> resolveDiscriminatorSubtype(Schema<?> schema, JsonElement exampleNode) {
        if (schema.getDiscriminator() == null || exampleNode == null || !exampleNode.isJsonObject()) {
            return Optional.empty();
        }
        String propertyName = schema.getDiscriminator().getPropertyName();
        if (StringUtils.isBlank(propertyName)) {
            return Optional.empty();
        }
        JsonElement discElement = exampleNode.getAsJsonObject().get(propertyName);
        if (discElement == null || !discElement.isJsonPrimitive()) {
            return Optional.empty();
        }
        String discValue = discElement.getAsString();
        Schema<?> target = lookupMappedDiscriminatorSchema(schema.getDiscriminator().getMapping(), discValue)
                .orElseGet(() -> lookupImplicitDiscriminatorSchema(schema, discValue));
        return target != null && !target.equals(schema) ? Optional.of(target) : Optional.empty();
    }

    private Optional<Schema<?>> lookupMappedDiscriminatorSchema(Map<String, String> mapping, String discValue) {
        if (CatsUtil.isEmpty(mapping)) {
            return Optional.empty();
        }
        String mappedRef = mapping.get(discValue);
        if (mappedRef == null) {
            mappedRef = mapping.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(discValue))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
        }
        return Optional.ofNullable(mappedRef).map(globalContext::getSchemaFromReference);
    }

    private Schema<?> lookupImplicitDiscriminatorSchema(Schema<?> schema, String discValue) {
        for (Schema<?> variant : CatsModelUtils.getChoiceBranches(schema)) {
            if (variant.get$ref() != null && CatsModelUtils.getSimpleRef(variant.get$ref()).equalsIgnoreCase(discValue)) {
                return globalContext.getSchemaFromReference(variant.get$ref());
            }
        }
        return globalContext.getSchemaMap().containsKey(discValue)
                ? globalContext.getSchemaFromReference(discValue)
                : null;
    }

    private List<Schema<?>> selectMatchingVariants(List<Schema<?>> candidates, JsonObject exampleObj, boolean isOneOf) {
        List<VariantMatch> compatible = candidates.stream()
                .map(candidate -> scoreVariant(candidate, exampleObj))
                .filter(VariantMatch::compatible)
                .toList();
        if (compatible.isEmpty()) {
            return List.of();
        }
        if (isOneOf) {
            return compatible.stream()
                    .max(Comparator.comparingInt(VariantMatch::score))
                    .map(match -> List.<Schema<?>>of(match.schema()))
                    .orElse(List.of());
        }
        return compatible.stream().map(VariantMatch::schema).toList();
    }

    private VariantMatch scoreVariant(Schema<?> candidate, JsonObject exampleObj) {
        return scoreVariant(candidate, exampleObj, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private VariantMatch scoreVariant(Schema<?> candidate, JsonObject exampleObj, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchemaRef(candidate);
        if (resolved == null || !isObjectCompatibleVariant(resolved) || !visited.add(resolved)) {
            return new VariantMatch(candidate, false, 0);
        }
        try {
            Set<String> requiredNames = new LinkedHashSet<>();
            Map<String, Schema<?>> properties = new LinkedHashMap<>();
            collectDirectPropertiesAndRequired(candidate, requiredNames, properties, Collections.newSetFromMap(new IdentityHashMap<>()));

            boolean allRequiredPresent = requiredNames.stream()
                    .filter(req -> !isReadOnlySchema(properties.get(req)))
                    .allMatch(exampleObj::has);
            if (!allRequiredPresent || hasEnumOrConstConflict(properties, exampleObj)) {
                return new VariantMatch(candidate, false, 0);
            }
            int baseScore = (int) properties.keySet().stream().filter(exampleObj::has).count() * 10 + requiredNames.size();
            return bestNestedVariantScore(resolved, exampleObj, visited)
                    .map(nestedScore -> new VariantMatch(candidate, true, baseScore + nestedScore))
                    .orElseGet(() -> new VariantMatch(candidate, false, 0));
        } finally {
            visited.remove(resolved);
        }
    }

    private static boolean isObjectCompatibleVariant(Schema<?> resolved) {
        if (CatsModelUtils.isObjectSchema(resolved)) {
            return true;
        }
        boolean hasStructure = !CatsUtil.isEmpty(resolved.getProperties())
                || !CatsUtil.isEmpty(resolved.getRequired())
                || !CatsUtil.isEmpty(resolved.getAllOf())
                || !CatsModelUtils.getChoiceBranches(resolved).isEmpty();
        return hasStructure || (!CatsModelUtils.isPrimitiveSchema(resolved) && !CatsModelUtils.isArraySchema(resolved));
    }

    /** Returns 0 when there are no nested variants, and empty when none of them is compatible with the example. */
    private Optional<Integer> bestNestedVariantScore(Schema<?> resolved, JsonObject exampleObj, Set<Schema<?>> visited) {
        List<Schema<?>> nested = CatsModelUtils.filterPolymorphicBaseSchemas(
                        CatsModelUtils.getChoiceBranches(resolved), globalContext::getSchemaFromReference)
                .stream()
                .<Schema<?>>map(s -> (Schema<?>) s)
                .filter(sub -> !isNullSchema(sub) || isRequiredOnlyChoice(sub, exampleObj))
                .toList();
        if (nested.isEmpty()) {
            return Optional.of(0);
        }
        return nested.stream()
                .map(sub -> scoreVariant(sub, exampleObj, visited))
                .filter(VariantMatch::compatible)
                .map(VariantMatch::score)
                .max(Comparator.naturalOrder());
    }

    @SuppressWarnings("unchecked")
    private void collectDirectPropertiesAndRequired(Schema<?> schema, Set<String> requiredNames,
                                                    Map<String, Schema<?>> properties, Set<Schema<?>> visited) {
        if (schema != null && schema.get$ref() != null && schema.getRequired() != null) {
            requiredNames.addAll(schema.getRequired());
        }
        Schema<?> resolved = resolveSchemaRef(schema);
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        if (resolved.getRequired() != null) {
            requiredNames.addAll(resolved.getRequired());
        }
        if (resolved.getProperties() != null) {
            resolved.getProperties().forEach((k, v) -> properties.putIfAbsent(String.valueOf(k), v));
        }
        if (resolved.getAllOf() != null) {
            resolved.getAllOf().forEach(sub -> collectDirectPropertiesAndRequired(sub, requiredNames, properties, visited));
        }
    }

    private boolean hasEnumOrConstConflict(Map<String, Schema<?>> properties, JsonObject exampleObj) {
        return properties.entrySet().stream()
                .anyMatch(entry -> hasPropertyEnumOrConstConflict(entry.getKey(), entry.getValue(), exampleObj));
    }

    private boolean hasPropertyEnumOrConstConflict(String key, Schema<?> schema, JsonObject exampleObj) {
        JsonElement val = exampleObj.get(key);
        if (val == null || !val.isJsonPrimitive()) {
            return false;
        }
        Schema<?> prop = resolveSchemaRef(schema);
        if (prop == null) {
            return false;
        }
        if (prop.getConst() != null && !String.valueOf(prop.getConst()).equals(val.getAsString())) {
            return true;
        }
        return !CatsUtil.isEmpty(prop.getEnum())
                && prop.getEnum().stream().noneMatch(e -> e != null && String.valueOf(e).equals(val.getAsString()));
    }

    private boolean isReadOnlySchema(Schema<?> schema) {
        if (schema == null) {
            return false;
        }
        if (Boolean.TRUE.equals(schema.getReadOnly())) {
            return true;
        }
        Schema<?> resolved = resolveSchemaRef(schema);
        return resolved != null && Boolean.TRUE.equals(resolved.getReadOnly());
    }

    private record RequiredWalk(Set<Schema<?>> visited, Set<String> requiredFields) {
    }

    private record VariantMatch(Schema<?> schema, boolean compatible, int score) {
    }

    private void recordRequestSchema(String propertyName, Schema<?> schema) {
        if (schema == null) {
            return;
        }
        requestDataTypes.put(propertyName, schema);
        //this is a bit of a hack that might be abused in the future to include a full object as extension. currently it only holds the field name
        schema.addExtension(CatsModelUtils.X_CATS_FIELD_NAME, propertyName);
        if (schema.getDiscriminator() != null) {
            globalContext.recordDiscriminator(currentProperty, schema.getDiscriminator(), List.of());
        }
    }

    /**
     * Tries to execute a given supplier and records any exceptions thrown in the global context.
     *
     * @param toExecute    the supplier to execute
     * @param propertyName the name of the property to be used for recording exceptions
     * @param pattern      the pattern to be used for recording exceptions and that failed to generate a valid string
     * @return the result of the supplier execution, or null if an exception is thrown
     */
    public String generateAndRecordIfExceptionThrown(String propertyName, String pattern, Supplier<String> toExecute) {
        try {
            return toExecute.get();
        } catch (Exception _) {
            globalContext.recordError("A valid string could not be generated for the property '" + propertyName + "' using the pattern '" + pattern + "'. Please consider either changing the pattern or simplifying it.");
            return DEFAULT_STRING_WHEN_GENERATION_FAILS;
        }
    }

    /**
     * Marks a {@code {name: value}} map created only to carry a generated value up to its parent property, so it can be
     * told apart from a real object example that happens to declare a property with the same name.
     */
    private static final class SyntheticWrapper extends HashMap<String, Object> {
        private SyntheticWrapper() {
            super();
        }

        private SyntheticWrapper(String key, Object value) {
            put(key, value);
        }

        private SyntheticWrapper(Map<String, Object> entries) {
            super(entries);
        }
    }

    private record GeneratedExample(Object value, Set<String> requiredFields) {
        private GeneratedExample {
            requiredFields = Collections.unmodifiableSet(new LinkedHashSet<>(requiredFields));
        }

        private static GeneratedExample of(Object value) {
            return new GeneratedExample(value, Collections.emptySet());
        }
    }

    /**
     * A generated JSON payload together with the required fields and property schemas for the exact schema
     * composition variant used to create it.
     *
     * @param payload        generated JSON payload
     * @param requiredFields required field paths, using {@code #} as the nesting separator
     * @param propertyTypes  per-variant property schemas keyed by {@code #}-separated field path
     */
    public record GeneratedPayload(String payload, List<String> requiredFields, Map<String, Schema> propertyTypes) {
        public GeneratedPayload {
            requiredFields = List.copyOf(requiredFields);
            propertyTypes = propertyTypes == null || propertyTypes.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(propertyTypes));
        }

        public GeneratedPayload(String payload, List<String> requiredFields) {
            this(payload, requiredFields, Map.of());
        }
    }
}
