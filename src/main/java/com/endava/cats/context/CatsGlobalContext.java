package com.endava.cats.context;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.NoMediaType;
import com.endava.cats.model.ProcessingError;
import com.endava.cats.openapi.OpenApiRefSiblingNormalizer;
import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import com.endava.cats.util.AddressDomainClassifier;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.parser.util.OpenAPIDeserializer;
import jakarta.inject.Singleton;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.MDC;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Holds global variables which should not be recomputed for each path.
 */
@Singleton
@Getter
public class CatsGlobalContext {
    public static final String HTTP_METHOD = "httpMethod";
    public static final String CONTRACT_PATH = "contractPath";
    public static final String ORIGINAL = CatsModelUtils.ORIGINAL_SCHEMA_SUFFIX;
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(CatsGlobalContext.class);
    private final Map<String, Schema> schemaMap = new HashMap<>();
    private final Map<String, Example> exampleMap = new HashMap<>();
    private final Map<String, Map<String, Object>> additionalProperties = new HashMap<>();
    @Getter(AccessLevel.NONE)
    private final DiscriminatorRegistry discriminatorRegistry = new DiscriminatorRegistry();
    private final Set<String> successfulDeletes = new LinkedHashSet<>();
    private final Properties fuzzersConfiguration = new Properties();
    private final Map<String, List<String>> generatedExamplesCache = new HashMap<>();
    private final Set<ProcessingError> recordedErrors = new HashSet<>();
    private final Set<String> errorLeaksKeywords = new HashSet<>();
    private final Set<String> refs = new HashSet<>();

    private CatsConfiguration catsConfiguration;
    @Setter
    private OpenAPI openAPI;
    private List<File> rawContractOverlays = List.of();
    private RawOpenApiDocument cachedRawDocument;
    private boolean rawDocumentLoaded;
    private String contractAddressDomain = "";


    /**
     * Returns the expected HTTP response code from the {@code fuzzersConfig:} section of {@code cats.yml}
     *
     * @param fuzzer the name of the fuzzer
     * @return the value of the property if found or null otherwise
     */
    public String getExpectedResponseCodeConfigured(String fuzzer) {
        return this.fuzzersConfiguration.getProperty(fuzzer);
    }

    /**
     * Gets a property from the fuzzers configuration.
     *
     * @param key the name of the property
     * @return the value of the property if found or null otherwise
     */
    public String getFuzzersConfigurationProperty(String key) {
        return this.fuzzersConfiguration.getProperty(key);
    }

    /**
     * Initializes the global context with the OpenAPI document, content types, fuzzers configuration and Cats configuration.
     *
     * @param openAPI              the OpenAPI document
     * @param contentType          the content types
     * @param fuzzersConfiguration the fuzzers configuration
     * @param catsConfiguration    the Cats configuration
     */
    public void init(OpenAPI openAPI, List<String> contentType, Properties fuzzersConfiguration, CatsConfiguration catsConfiguration,
                     Set<String> errorLeaksKeywords, Set<String> refs) {
        this.schemaMap.clear();
        this.exampleMap.clear();
        this.additionalProperties.clear();
        this.clearDiscriminators();
        this.successfulDeletes.clear();
        this.fuzzersConfiguration.clear();
        this.generatedExamplesCache.clear();
        this.recordedErrors.clear();
        this.errorLeaksKeywords.clear();
        this.refs.clear();
        this.rawContractOverlays = List.of();
        this.cachedRawDocument = null;
        this.rawDocumentLoaded = false;
        this.contractAddressDomain = "";

        OpenApiRefSiblingNormalizer.normalize(openAPI);
        Map<String, Schema> allSchemasFromOpenApi = OpenApiUtils.getSchemas(openAPI, contentType);

        this.getSchemaMap().putAll(allSchemasFromOpenApi);
        this.getSchemaMap().putIfAbsent(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        this.getExampleMap().putAll(OpenApiUtils.getExamples(openAPI));
        this.getFuzzersConfiguration().putAll(fuzzersConfiguration);

        //sometimes OpenAPI generator adds a "" entry
        this.getSchemaMap().remove("");
        this.catsConfiguration = catsConfiguration;
        this.openAPI = openAPI;
        this.contractAddressDomain = AddressDomainClassifier.classifyOpenApi(openAPI, this.schemaMap);
        this.errorLeaksKeywords.addAll(errorLeaksKeywords.stream().map(String::toLowerCase).collect(Collectors.toSet()));
        this.refs.addAll(refs);
    }

    public void setRawContractOverlays(List<File> overlays) {
        this.rawContractOverlays = overlays == null ? List.of() : List.copyOf(overlays);
        this.cachedRawDocument = null;
        this.rawDocumentLoaded = false;
    }

    public void setRawOpenApiDocument(RawOpenApiDocument document) {
        this.cachedRawDocument = document;
        this.rawDocumentLoaded = true;
    }

    public Optional<RawOpenApiDocument> getRawOpenApiDocument() {
        if (!rawDocumentLoaded) {
            String contract = catsConfiguration != null ? catsConfiguration.contract() : null;
            cachedRawDocument = RawOpenApiLoader.load(contract, rawContractOverlays).orElse(null);
            rawDocumentLoaded = true;
        }
        return Optional.ofNullable(cachedRawDocument);
    }

    /**
     * Checks if a property is a discriminator.
     *
     * @param propertyName the name of the property to check
     * @return true if the property is a discriminator, false otherwise
     */
    public boolean isDiscriminator(String propertyName) {
        return discriminatorRegistry.valuesByPath().containsKey(propertyName);
    }

    /**
     * Gets the discriminators recorded so far.
     *
     * @return a read-only view of the recorded discriminators
     */
    public Set<Discriminator> getDiscriminators() {
        return Collections.unmodifiableSet(discriminatorRegistry.discriminators());
    }

    /**
     * Gets the values recorded for each discriminator property path, using {@code #} as the nesting separator.
     *
     * @return a read-only view of the discriminator values by property path
     */
    public Map<String, Set<Object>> getDiscriminatorValues() {
        return Collections.unmodifiableMap(discriminatorRegistry.valuesByPath());
    }

    /**
     * Gets the discriminator property paths recorded so far.
     *
     * @return an immutable snapshot of the discriminator property paths
     */
    public Set<String> getDiscriminatorPaths() {
        return discriminatorRegistry.paths();
    }

    /**
     * Gets a number that changes whenever the set returned by {@link #getDiscriminatorPaths()} changes.
     *
     * @return the current version of the discriminator property paths
     */
    public long getDiscriminatorPathsVersion() {
        return discriminatorRegistry.pathsVersion();
    }

    /**
     * Finds the discriminator value that the recorded discriminators of a property map to the given schema.
     *
     * @param propertyName the discriminator property name
     * @param schemaName   the simple schema name
     * @return the mapped discriminator value, or an empty string when none is mapped
     */
    public String getDiscriminatorValueMappedToSchema(String propertyName, String schemaName) {
        return discriminatorRegistry.valueMappedToSchema(propertyName, schemaName);
    }

    /**
     * Finds the first mapping key of the recorded discriminators of a property that is part of the given schema name.
     *
     * @param propertyName the discriminator property name
     * @param schemaName   the simple schema name
     * @return the discriminator value contained in the schema name, or an empty string when there is none
     */
    public String getDiscriminatorValueContainedInSchemaName(String propertyName, String schemaName) {
        return discriminatorRegistry.valueContainedInSchemaName(propertyName, schemaName);
    }

    /**
     * Removes all recorded discriminators and discriminator values.
     */
    public void clearDiscriminators() {
        discriminatorRegistry.clear();
    }

    /**
     * Records a discriminator in the global context.
     *
     * @param currentProperty the current property being processed
     * @param discriminator   the discriminator to record
     * @param examples        the examples for the discriminator property
     */
    public void recordDiscriminator(String currentProperty, Discriminator discriminator, List<Object> examples) {
        String discriminatorKey = (StringUtils.isBlank(currentProperty) ? "" : currentProperty + "#") + discriminator.getPropertyName();
        Set<Object> discriminatorValuesSet = discriminatorRegistry.register(discriminatorKey, discriminator);
        if (CatsUtil.isNotEmpty(examples)) {
            discriminatorValuesSet.addAll(examples);
        } else {
            logger.warn("No examples found for discriminator property {}", discriminator.getPropertyName());
        }
    }

    /**
     * Checks if the example for a given key has already been generated
     *
     * @param key the key to check
     * @return true if the example has already been generated, false otherwise
     */
    public boolean isExampleAlreadyGenerated(String key) {
        return this.generatedExamplesCache.containsKey(key);
    }

    /**
     * Adds a generated example to the cache
     *
     * @param key      the key to add
     * @param examples the examples to add
     */
    public void addGeneratedExample(String key, List<String> examples) {
        this.generatedExamplesCache.put(key, examples);
    }

    /**
     * Adds a schema to the global context.
     *
     * @param key    the key to add
     * @param schema the schema to add
     */
    public void putSchemaReference(String key, Schema<?> schema) {
        schemaMap.put(key, schema);
    }

    /**
     * Gets a schema from the global context by reference. The reference can be a simple key or a path to a schema in the OpenAPI document.
     * If the reference is a simple key, the schema is retrieved from the schemaMap. If the reference is a path, the schema is traversed.
     *
     * @param reference the reference to get
     * @return the schema if found, null otherwise
     */
    public Schema<?> getSchemaFromReference(String reference) {
        logger.trace("Getting schema from reference {}", reference);
        if (reference == null) {
            return null;
        }
        Object resolvedObject = getSchemaFromSimpleReferenceName(reference);

        if (reference.startsWith("#/components") || reference.startsWith("#/definitions")) {
            resolvedObject = getSchemaFromComponentsDefinitions(reference);
        }

        if (reference.startsWith("#/components") && resolvedObject == null) {
            resolvedObject = getObjectFromPathsReference(reference);
        }

        if (reference.contains("#/paths")) {
            String shortRef = reference.substring(reference.lastIndexOf("#/paths"));
            resolvedObject = getObjectFromPathsReference(shortRef);
        }

        Schema<?> result = switch (resolvedObject) {
            case Parameter parameter -> Optional.ofNullable(resolveParameterRef(parameter, new HashSet<>()))
                    .map(Parameter::getSchema)
                    .orElse(null);
            case Schema<?> schema -> schema;
            case null, default -> null;
        };

        if (result == null && (reference.contains("/definitions/") || reference.contains("/$defs/"))) {
            result = resolveSchemaFromRawDocument(reference);
        }

        if (result != null && result.get$ref() != null && result != NoMediaType.EMPTY_BODY_SCHEMA
                && !result.get$ref().equals(reference)) {
            List<String> siblingRequired = result.getRequired();
            result = mergeRefSiblingRequired(getSchemaFromReference(result.get$ref()), siblingRequired);
        }

        if (result != null) {
            this.schemaMap.putIfAbsent(reference, result);
        }
        return result;
    }

    private static Schema<?> mergeRefSiblingRequired(Schema<?> target, List<String> siblingRequired) {
        if (target == null || CatsUtil.isEmpty(siblingRequired)) {
            return target;
        }
        Schema<?> copy = CatsModelUtils.copySchema(target);
        Set<String> mergedRequired = new LinkedHashSet<>(Optional.ofNullable(copy.getRequired()).orElse(List.of()));
        mergedRequired.addAll(siblingRequired);
        copy.setRequired(new ArrayList<>(mergedRequired));
        return copy;
    }

    /**
     * Gets a path item from the global context by reference.
     *
     * @param reference the reference to get
     * @return the path item if found, null otherwise
     */
    public PathItem getPathItemFromReference(String reference) {
        return OpenApiUtils.resolvePathItem(openAPI, reference);
    }

    /**
     * Gets an ApiResponse from the global context by reference.
     *
     * @param reference the reference to get
     * @return the ApiResponse if found, null otherwise
     */
    public Object getApiResponseFromReference(String reference) {
        return getObjectFromPathsReference(reference);
    }


    /**
     * Records an error in the global context.
     *
     * @param error the error to record
     */
    public void recordError(String error) {
        String contractPath = MDC.get(CONTRACT_PATH);
        String httpMethod = MDC.get(HTTP_METHOD);

        ProcessingError processingError = new ProcessingError(contractPath, httpMethod, error);
        this.recordedErrors.add(processingError);
    }

    /**
     * Prints the recorded errors if present.
     */
    public void writeRecordedErrorsIfPresent() {
        if (recordedErrors.isEmpty()) {
            return;
        }
        ConsoleUtils.emptyLine();
        ConsoleUtils.renderLine(AnsiUtils.boldRed("✖ Errors during execution"));
        recordedErrors.forEach(error -> ConsoleUtils.renderLine("  %s %s".formatted(AnsiUtils.dim("·"), error)));
    }

    /**
     * Gets an object from the global context by reference.
     *
     * @param reference the reference to get
     * @return the object if found, null otherwise
     */
    public Object getObjectFromPathsReference(String reference) {
        return getObjectFromPathsReference(reference, new HashSet<>());
    }

    private Object getObjectFromPathsReference(String reference, Set<String> visited) {
        logger.trace("Getting object from reference {}", reference);
        if (reference == null || !reference.startsWith("#/") || !visited.add(reference)) {
            return null;
        }
        String[] parts = reference.substring(2).split("/", -1);
        int parameterDepth = parameterPointerDepth(parts);
        Parameter declaredParameter = parameterDepth == 0 ? null : resolveDeclaredParameter(parts, parameterDepth, visited);

        Object resolvedDefinition = declaredParameter == null ? openAPI : declaredParameter;
        for (int i = declaredParameter == null ? 0 : parameterDepth; i < parts.length && resolvedDefinition != null; i++) {
            resolvedDefinition = resolvePointerSegment(resolvedDefinition, OpenApiUtils.decodePointerSegment(parts[i]));
        }
        return resolvedDefinition;
    }

    private Object resolvePointerSegment(Object current, String segment) {
        return switch (current) {
            case Map<?, ?> map -> map.get(segment);
            case OpenAPI _ when segment.equals("paths") -> openAPI.getPaths();
            case PathItem item when segment.equalsIgnoreCase("parameters") -> extractParameters(item);
            case PathItem item -> extractOperationFromPathItem(segment, item);
            case Operation operation -> extractFromOperation(segment, operation, current);
            case Parameter parameter -> extractFromParameter(segment, parameter);
            case RequestBody requestBody when segment.equals("content") -> requestBody.getContent();
            case ApiResponse apiResponse -> extractFromApiResponse(segment, apiResponse, current);
            case MediaType mediaType when "schema".equals(segment) -> mediaType.getSchema();
            case MediaType mediaType when "examples".equals(segment) -> mediaType.getExamples();
            case Schema<?> schema when "example".equals(segment) -> schema.getExample();
            case Schema<?> schema when "examples".equals(segment) -> schema.getExamples();
            case Schema<?> schema -> extractFromSchema(segment, schema);
            case List<?> asList -> extractFromList(asList, segment);
            case Object _ when "components".equals(segment) -> openAPI.getComponents();
            case Components components -> extractFromComponents(segment, components);
            case Example example -> example.getValue();
            case ObjectNode node -> node.get(segment);
            case ArrayNode arrayNode -> extractFromArrayNode(arrayNode, segment);
            default -> null;
        };
    }

    private static Object extractFromComponents(String part, Components components) {
        return switch (part.toLowerCase(Locale.ROOT)) {
            case "schemas" -> components.getSchemas();
            case "parameters" -> components.getParameters();
            case "headers" -> components.getHeaders();
            case "requestbodies" -> components.getRequestBodies();
            case "responses" -> components.getResponses();
            case "examples" -> components.getExamples();
            default -> null;
        };
    }

    /**
     * Returns how many segments of a pointer lead to a parameter of a path ({@code paths/~1pets/parameters/0}) or of an operation
     * ({@code paths/~1pets/get/parameters/0}), or 0 when the pointer does not go through a parameter.
     */
    private static int parameterPointerDepth(String[] parts) {
        if (!"paths".equals(parts[0])) {
            return 0;
        }
        if (parts.length > 3 && "parameters".equals(parts[2])) {
            return 4;
        }
        return parts.length > 4 && "parameters".equals(parts[3]) ? 5 : 0;
    }

    /**
     * Finds a parameter by its position in the contract. Positions in the parsed model are different, because the parser adds the
     * parameters of a path to each of its operations.
     */
    private Parameter resolveDeclaredParameter(String[] parts, int depth, Set<String> visited) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return null;
        }
        String pointer = "/" + String.join("/", Arrays.copyOf(parts, depth));
        JsonNode rawParam = getRawOpenApiDocument()
                .map(rawDoc -> resolveRawPointerFollowingRefs(rawDoc.root(), pointer, new HashSet<>()))
                .orElse(null);
        if (!(rawParam instanceof ObjectNode declared)) {
            return null;
        }
        String rawRef = declared.path("$ref").asText("");
        if (!rawRef.isEmpty()) {
            return getObjectFromPathsReference(rawRef, visited) instanceof Parameter refParam ? refParam : null;
        }
        Parameter parsed = depth == 5 ? findOperationParameter(parts, declared.path("name").asText(null), declared.path("in").asText(null)) : null;
        return parsed != null ? parsed : new OpenAPIDeserializer().getParameter(declared, "", new OpenAPIDeserializer.ParseResult().openapi31(isOpenApi31()));
    }

    private Parameter findOperationParameter(String[] parts, String expectedName, String expectedIn) {
        if (expectedName == null || expectedIn == null) {
            return null;
        }
        PathItem pathItem = openAPI.getPaths().get(OpenApiUtils.decodePointerSegment(parts[1]));
        Operation operation = pathItem != null ? extractOperationFromPathItem(OpenApiUtils.decodePointerSegment(parts[2]), pathItem) : null;
        if (operation == null || operation.getParameters() == null) {
            return null;
        }
        return operation.getParameters().stream()
                .filter(candidate -> matchesResolvedParameter(candidate, expectedName, expectedIn))
                .findFirst()
                .orElse(null);
    }

    private boolean matchesResolvedParameter(Parameter candidate, String expectedName, String expectedIn) {
        Parameter resolved = resolveParameterRef(candidate, new HashSet<>());
        return resolved != null && expectedName.equals(resolved.getName()) && expectedIn.equalsIgnoreCase(resolved.getIn());
    }

    private Object extractFromParameter(String part, Parameter parameter) {
        Parameter resolved = resolveParameterRef(parameter, new HashSet<>());
        if (resolved == null) {
            return null;
        }
        return switch (part) {
            case "schema" -> resolved.getSchema();
            case "content" -> resolved.getContent();
            case "example" -> resolved.getExample();
            case "examples" -> resolved.getExamples();
            default -> null;
        };
    }

    private Parameter resolveParameterRef(Parameter parameter, Set<String> visited) {
        Parameter current = parameter;
        while (current != null && current.get$ref() != null && visited.add(current.get$ref())) {
            current = getObjectFromPathsReference(current.get$ref()) instanceof Parameter refParam ? refParam : null;
        }
        return current;
    }

    private static Operation extractOperationFromPathItem(String method, PathItem item) {
        try {
            return item.readOperationsMap().get(PathItem.HttpMethod.valueOf(method.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    private static Object extractFromList(List<?> list, String indexPart) {
        try {
            int index = Integer.parseInt(indexPart);
            return index >= 0 && index < list.size() ? list.get(index) : null;
        } catch (NumberFormatException _) {
            return null;
        }
    }

    private static Object extractFromArrayNode(ArrayNode arrayNode, String indexPart) {
        try {
            int index = Integer.parseInt(indexPart);
            return index >= 0 && index < arrayNode.size() ? arrayNode.get(index) : null;
        } catch (NumberFormatException _) {
            return null;
        }
    }

    private static List<Parameter> extractParameters(PathItem item) {
        List<Parameter> parameters = item.getParameters();
        if (parameters == null) {
            return item.readOperations().getFirst().getParameters();
        }
        return parameters;
    }

    private Object extractFromApiResponse(String part, ApiResponse apiResponse, Object resolvedDefinition) {
        if ("content".equals(part)) {
            resolvedDefinition = apiResponse.getContent();
        } else if ("headers".equals(part)) {
            resolvedDefinition = apiResponse.getHeaders();
        }
        return resolvedDefinition;
    }

    private Object extractFromOperation(String part, Operation operation, Object resolvedDefinition) {
        if (part.equalsIgnoreCase("requestBody")) {
            resolvedDefinition = operation.getRequestBody();
        } else if (part.equals("responses")) {
            resolvedDefinition = operation.getResponses();
        } else if (part.equals("parameters")) {
            resolvedDefinition = operation.getParameters();
        }
        return resolvedDefinition;
    }

    private Object extractFromSchema(String part, Schema<?> schema) {
        String initialSchemaRef = schema.get$ref();
        if (initialSchemaRef != null) {
            schema = getSchemaFromReference(initialSchemaRef);
        }
        if (schema == null) {
            return null;
        }
        return switch (part.toLowerCase(Locale.ROOT)) {
            case "properties" -> schema.getProperties();
            case "items" -> schema.getItems();
            case "allof", "anyof", "oneof" -> extractComposedBranches(part, schema, initialSchemaRef);
            default -> null;
        };
    }

    private Object extractComposedBranches(String part, Schema<?> schema, String initialSchemaRef) {
        Schema<?> target = !CatsModelUtils.isComposedSchema(schema) && initialSchemaRef != null
                ? getSchemaFromReference(initialSchemaRef + ORIGINAL)
                : schema;
        if (target == null) {
            return null;
        }
        return switch (part.toLowerCase(Locale.ROOT)) {
            case "allof" -> target.getAllOf();
            case "anyof" -> target.getAnyOf();
            case "oneof" -> target.getOneOf();
            default -> null;
        };
    }

    private Schema<?> resolveSchemaFromRawDocument(String reference) {
        int hashIndex = reference.indexOf('#');
        if (hashIndex < 0) {
            return null;
        }
        String pointer = reference.substring(hashIndex + 1);
        return getRawOpenApiDocument()
                .map(rawDoc -> resolveRawPointerFollowingRefs(rawDoc.root(), pointer, new HashSet<>()))
                .filter(node -> node.isObject() || node.isBoolean())
                .map(node -> new OpenAPIDeserializer().getSchema(node, "", new OpenAPIDeserializer.ParseResult().openapi31(isOpenApi31())))
                .orElse(null);
    }

    private boolean isOpenApi31() {
        return openAPI != null && openAPI.getSpecVersion() == SpecVersion.V31;
    }

    /**
     * Resolves a JSON pointer against the raw document, following local {@code $ref}s met along the way
     * (e.g. {@code #/paths/.../schema/definitions/x} where {@code schema} is itself a {@code $ref}).
     */
    private static JsonNode resolveRawPointerFollowingRefs(JsonNode root, String pointer, Set<String> visitedRefs) {
        JsonNode current = root;
        for (String token : pointer.substring(pointer.startsWith("/") ? 1 : 0).split("/", -1)) {
            JsonNode next = current == null ? null : RawOpenApiDocument.resolvePointer(current, "/" + token);
            if (next == null && current != null && current.path("$ref").isTextual()) {
                String ref = current.get("$ref").asText();
                JsonNode target = ref.startsWith("#/") && visitedRefs.add(ref) ? resolveRawPointerFollowingRefs(root, ref.substring(1), visitedRefs) : null;
                next = target == null ? null : RawOpenApiDocument.resolvePointer(target, "/" + token);
            }
            current = next;
        }
        return current;
    }

    private Schema getSchemaFromSimpleReferenceName(String reference) {
        return schemaMap.get(reference);
    }

    private Schema getSchemaFromComponentsDefinitions(String reference) {
        return schemaMap.get(CatsModelUtils.getSimpleRef(reference));
    }


    public void recordPathAndMethod(String path, HttpMethod method) {
        MDC.put(CONTRACT_PATH, path);
        MDC.put(HTTP_METHOD, method.toString());
    }
}
