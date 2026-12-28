package com.endava.cats.util;

import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.openapi.overlay.OpenApiOverlayApplier;
import com.endava.cats.openapi.overlay.OverlayApplyResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.ExternalDocumentation;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.tags.Tag;
import io.swagger.v3.parser.core.extensions.SwaggerParserExtension;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Holds operations for interacting with OpenAPI objects.
 */
public abstract class OpenApiUtils {
    /** Maximum number of code points in an OpenAPI YAML document. */
    public static final int MAX_YAML_CODE_POINTS = 99_999_999;

    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(OpenApiUtils.class);
    private static final Pattern VERSION_PATH = Pattern.compile("(?:v|version)(\\d+(?:\\.\\d+){0,2})");

    private static final Pattern VERSION_HEADER = Pattern.compile("(v\\d+)");

    private static final Set<String> PAGINATION = Set.of("limit", "offset", "page", "size", "pagesize", "pagenumber", "sort", "perpage", "datefrom", "dateto", "datestart", "dateend");

    private static final Set<String> MONITORING_MATCHES = Set.of("[version\\d*\\.?|v\\d+\\.?]/status", "/status", ".*/health", ".*/healthcheck", ".*/health-check", ".*/monitoring/status", ".*/ping", ".*/healthz", ".*/monitor", ".*/monitoring");
    private static final List<Pattern> MONITORING_PATTERNS = MONITORING_MATCHES.stream().map(Pattern::compile).toList();

    private OpenApiUtils() {
        //ntd
    }

    /**
     * Reads an OpenAPI spec file. Can parse both 2.x and 3.x specs.
     *
     * @param location the location of the OpenAPI spec
     * @return an OpenAPI object with all details from the OpenAPI spec
     * @throws IOException if there is a problem accessing the spec file
     */
    public static OpenAPI readOpenApi(String location) throws IOException {
        return readOpenApi(location, List.of(), false);
    }

    /**
     * Reads an OpenAPI spec file and applies the given OpenAPI Overlay 1.0/1.1 files in order.
     *
     * @param location      the location of the OpenAPI spec
     * @param overlays      overlay files to apply sequentially
     * @param strictOverlay when {@code true}, fail with usage error if an overlay action matches zero nodes
     * @return an OpenAPI object with overlays applied
     * @throws IOException if there is a problem accessing the spec file
     */
    public static OpenAPI readOpenApi(String location, List<File> overlays, boolean strictOverlay) throws IOException {
        return readAsParseResult(location, overlays, strictOverlay).getSwaggerParseResult().getOpenAPI();
    }

    /**
     * Reads an OpenAPI spec from raw YAML/JSON string contents (supports both OpenAPI 3.x and Swagger 2.0).
     *
     * @param contents raw OpenAPI specification text
     * @return parsed OpenAPI object, or {@code null} if invalid
     */
    public static OpenAPI readOpenApiFromContents(String contents) {
        ParseOptions options = defaultParseOptions();
        SwaggerParseResult parseResult = new Yaml12OpenApiParser().readContents(contents, null, options);
        if (parseResult != null && parseResult.getOpenAPI() != null) {
            return parseResult.getOpenAPI();
        }
        SwaggerParseResult swaggerResult = new FormAwareSwaggerConverter().readContents(contents, null, options);
        return swaggerResult != null ? swaggerResult.getOpenAPI() : null;
    }

    /**
     * Reads an OpenAPI spec file. Can parse both 2.x and 3.x specs.
     *
     * @param location the location of the OpenAPI spec
     * @return an SwaggerParseResult having both OpenAPI spec details and parse result error messages
     * @throws IOException if there is a problem accessing the spec file
     */
    public static OpenApiParseResult readAsParseResult(String location) throws IOException {
        return readAsParseResult(location, List.of(), false);
    }

    /**
     * Reads an OpenAPI spec file and applies the given OpenAPI Overlay files in order.
     *
     * @param location the location of the OpenAPI spec
     * @param overlays overlay files to apply sequentially
     * @return parse result with overlays applied
     * @throws IOException if there is a problem accessing the spec file
     */
    public static OpenApiParseResult readAsParseResult(String location, List<File> overlays) throws IOException {
        return readAsParseResult(location, overlays, false);
    }

    /**
     * Reads an OpenAPI spec file and applies the given OpenAPI Overlay 1.0/1.1 files in order.
     *
     * @param location      the location of the OpenAPI spec
     * @param overlays      overlay files to apply sequentially
     * @param strictOverlay when {@code true}, fail with usage error if an overlay action matches zero nodes
     * @return parse result with overlays applied
     * @throws IOException if there is a problem accessing the spec file
     */
    public static OpenApiParseResult readAsParseResult(String location, List<File> overlays, boolean strictOverlay) throws IOException {
        return readAsParseResult(location, overlays, strictOverlay, false);
    }

    /**
     * Reads the effective contract for validation, keeping Swagger 2 conversion metadata out of diagnostics.
     *
     * @param location the location of the OpenAPI spec
     * @param overlays OpenAPI Overlays to apply in order
     * @param strictOverlay whether unmatched overlay targets are errors
     * @return the parsed contract and its diagnostics
     * @throws IOException if the contract or overlays cannot be read
     */
    public static OpenApiParseResult readForValidation(String location, List<File> overlays, boolean strictOverlay) throws IOException {
        return readAsParseResult(location, overlays, strictOverlay, true);
    }

    private static OpenApiParseResult readAsParseResult(String location, List<File> overlays, boolean strictOverlay,
                                                        boolean forValidation) throws IOException {
        if (overlays == null || overlays.isEmpty()) {
            return readBaseAsParseResult(location, forValidation);
        }
        return readWithOverlays(location, overlays, strictOverlay, forValidation);
    }

    private static OpenApiParseResult readBaseAsParseResult(String location, boolean forValidation) throws IOException {
        OpenApiParseResult openApiParseResult = new OpenApiParseResult();
        ParseOptions options = defaultParseOptions();

        SwaggerParseResult parseResult = getOpenAPI(new Yaml12OpenApiParser(), location, options);
        if (parseResult.getOpenAPI() == null && hasDuplicateFieldError(parseResult)) {
            parseResult = reparseDeduplicatedOpenApiV3(location, options, parseResult);
        }
        boolean isOpenAPIValidSpec = parseResult.getOpenAPI() != null;

        if (isOpenAPIValidSpec) {
            openApiParseResult.setVersion(OpenApiParseResult.OpenApiVersion.fromSwaggerVersion(parseResult.getOpenAPI().getSpecVersion()));
            recoverLegacyInlineParameterTypes(parseResult.getOpenAPI(), location);
        } else {
            //it might be a Swagger 2.0 spec
            parseResult = readSwagger2(location, options, forValidation);
            openApiParseResult.setVersion(OpenApiParseResult.OpenApiVersion.V20);
        }
        LOGGER.debug("Messages {}", parseResult.getMessages());
        openApiParseResult.setSwaggerParseResult(parseResult);
        return openApiParseResult;
    }

    private static SwaggerParseResult readSwagger2(String location, ParseOptions options, boolean forValidation) throws IOException {
        FormAwareSwaggerConverter converter = new FormAwareSwaggerConverter();
        if (!forValidation) {
            return getOpenAPI(converter, location, options);
        }
        ParseOptions conversionOptions = new ParseOptions();
        conversionOptions.setResolve(true);
        SwaggerParseResult converted = getOpenAPI(converter, location, conversionOptions);
        return Swagger2Validation.reparse(converted, options);
    }

    private static ParseOptions defaultParseOptions() {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        return options;
    }

    private static OpenApiParseResult readWithOverlays(String location, List<File> overlays, boolean strictOverlay,
                                                       boolean forValidation) throws IOException {
        JsonNode rawTree = readSelfContainedLocalOpenApiV3Tree(location);
        if (rawTree != null) {
            return parseOverlaidTree(rawTree, overlays, strictOverlay, location);
        }
        OpenApiParseResult flattenedResult = readBaseAsParseResult(location, forValidation);
        OpenAPI flattenedApi = flattenedResult.getSwaggerParseResult() != null
                ? flattenedResult.getSwaggerParseResult().getOpenAPI() : null;
        if (flattenedApi == null) {
            return flattenedResult;
        }
        JsonNode flattenedTree = forValidation && flattenedResult.getVersion() == OpenApiParseResult.OpenApiVersion.V20
                ? Swagger2Validation.serialize(flattenedApi) : serializeOpenApiToTree(flattenedApi);
        return parseOverlaidTree(flattenedTree, overlays, strictOverlay, location);
    }

    private static JsonNode readSelfContainedLocalOpenApiV3Tree(String location) throws IOException {
        if (location == null || location.startsWith("http")) {
            return null;
        }
        String contents = Files.readString(Paths.get(location), StandardCharsets.UTF_8);
        JsonNode tree = parseJsonOrYamlTree(contents);
        if (tree == null || !tree.isObject() || !tree.has("openapi") || hasExternalRef(tree)) {
            return null;
        }
        return tree;
    }

    /**
     * Checks if a contract declares OpenAPI 3.0. Like Swagger Parser, it also accepts versions without a patch number.
     *
     * @param version the value of the {@code openapi} field, possibly null
     * @return true for versions such as {@code 3.0} and {@code 3.0.3}
     */
    public static boolean isOpenApi30(String version) {
        return version != null && version.startsWith("3.0");
    }

    static boolean hasExternalRef(JsonNode node) {
        if (node == null) {
            return false;
        }
        if (node.isObject()) {
            JsonNode ref = node.get("$ref");
            if (ref != null && ref.isTextual() && !ref.asText().startsWith("#")) {
                return true;
            }
            return node.properties().stream().anyMatch(entry -> hasExternalRef(entry.getValue()));
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (hasExternalRef(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static JsonNode serializeOpenApiToTree(OpenAPI openAPI) {
        ObjectMapper swaggerMapper = openAPI.getSpecVersion() == SpecVersion.V31
                ? Json31.mapper() : Json.mapper();
        return swaggerMapper.valueToTree(openAPI);
    }

    /**
     * Inspects a local OpenAPI 3.x specification for operation responses declared via {@code $ref} to
     * {@code #/components/responses/<Name>} before Swagger Parser inlines them.
     *
     * @param location local path to the OpenAPI specification
     * @return map of {@code path + "\0" + methodLower + "\0" + responseCode} to component response name
     */
    public static Map<String, String> readComponentResponseRefs(String location) {
        if (location == null || location.startsWith("http")) {
            return Map.of();
        }
        try {
            JsonNode root = parseJsonOrYamlTree(Files.readString(Paths.get(location), StandardCharsets.UTF_8));
            JsonNode paths = root != null ? root.get("paths") : null;
            if (paths == null || !paths.isObject()) {
                return Map.of();
            }
            Map<String, String> refs = new HashMap<>();
            paths.properties().forEach(pathEntry -> collectPathResponseRefs(pathEntry.getKey(), pathEntry.getValue(), refs));
            return Collections.unmodifiableMap(refs);
        } catch (IOException _) {
            return Map.of();
        }
    }

    private static void collectPathResponseRefs(String path, JsonNode pathNode, Map<String, String> target) {
        if (pathNode == null || !pathNode.isObject()) {
            return;
        }
        pathNode.properties().forEach(opEntry -> {
            JsonNode responses = opEntry.getValue().get("responses");
            if (responses != null && responses.isObject()) {
                String methodLower = opEntry.getKey().toLowerCase(Locale.ROOT);
                responses.properties().forEach(respEntry -> {
                    String ref = respEntry.getValue().path("$ref").asText(null);
                    if (ref != null && ref.startsWith("#/components/responses/")) {
                        String name = ref.substring("#/components/responses/".length());
                        target.put(path + "\0" + methodLower + "\0" + respEntry.getKey(), name);
                    }
                });
            }
        });
    }

    /**
     * Returns the set of schema names explicitly declared under {@code components.schemas} in a local OpenAPI 3.x
     * contract file (before Swagger Parser flattens inline schemas into synthetic {@code inline_response_*} names).
     *
     * @param location local path to the OpenAPI specification
     * @return unmodifiable set of declared component schema names, or empty set if unavailable
     */
    public static Set<String> readDeclaredComponentSchemas(String location) {
        if (location == null || location.startsWith("http")) {
            return Set.of();
        }
        try {
            JsonNode root = parseJsonOrYamlTree(Files.readString(Paths.get(location), StandardCharsets.UTF_8));
            JsonNode schemas = root != null ? root.path("components").path("schemas") : null;
            if (schemas == null || !schemas.isObject()) {
                return Set.of();
            }
            Set<String> names = new LinkedHashSet<>();
            schemas.properties().forEach(entry -> names.add(entry.getKey()));
            return Collections.unmodifiableSet(names);
        } catch (IOException _) {
            return Set.of();
        }
    }

    private static OpenApiParseResult parseOverlaidTree(JsonNode baseTree, List<File> overlays,
                                                        boolean strictOverlay, String location) throws IOException {
        OverlayApplyResult applied = OpenApiOverlayApplier.apply(baseTree, overlays, strictOverlay);
        String overlaidJson = new ObjectMapper().writeValueAsString(applied.document());
        SwaggerParseResult parseResult = new Yaml12OpenApiParser().readContents(overlaidJson, null, defaultParseOptions());
        OpenApiParseResult result = new OpenApiParseResult();
        if (parseResult != null && parseResult.getOpenAPI() != null) {
            result.setVersion(OpenApiParseResult.OpenApiVersion.fromSwaggerVersion(parseResult.getOpenAPI().getSpecVersion()));
            recoverLegacyInlineParameterTypes(parseResult.getOpenAPI(), location);
        }
        result.setSwaggerParseResult(parseResult);
        return result;
    }

    private static boolean hasDuplicateFieldError(SwaggerParseResult parseResult) {
        return parseResult != null && parseResult.getMessages() != null &&
                parseResult.getMessages().stream()
                        .filter(Objects::nonNull)
                        .anyMatch(msg -> msg.toLowerCase(Locale.ROOT).contains("duplicate field"));
    }

    private static SwaggerParseResult reparseDeduplicatedOpenApiV3(String location, ParseOptions options,
                                                                   SwaggerParseResult fallback) {
        if (location == null || location.startsWith("http")) {
            return fallback;
        }
        try {
            String contents = Files.readString(Paths.get(location), StandardCharsets.UTF_8);
            JsonNode tree = parseJsonOrYamlTree(contents);
            if (tree == null || !tree.has("openapi")) {
                return fallback;
            }
            String deduplicatedJson = new ObjectMapper().writeValueAsString(tree);
            SwaggerParseResult reparsed = new Yaml12OpenApiParser().readContents(deduplicatedJson, null, options);
            return reparsed != null && reparsed.getOpenAPI() != null ? reparsed : fallback;
        } catch (IOException _) {
            return fallback;
        }
    }

    static JsonNode parseJsonOrYamlTree(String contents) throws IOException {
        if (StringUtils.isBlank(contents)) {
            return null;
        }
        ObjectMapper reader = contents.stripLeading().startsWith("{")
                ? new ObjectMapper()
                : new ObjectMapper(new YAMLFactory());
        return reader.readTree(contents);
    }

    private static void recoverLegacyInlineParameterTypes(OpenAPI openAPI, String location) {
        if (openAPI == null || openAPI.getPaths() == null || location == null || location.startsWith("http")) {
            return;
        }
        if (!hasSchemalessParameters(openAPI)) {
            return;
        }
        try {
            JsonNode root = parseJsonOrYamlTree(Files.readString(Paths.get(location), StandardCharsets.UTF_8));
            JsonNode pathsNode = root != null ? root.get("paths") : null;
            if (pathsNode == null || !pathsNode.isObject()) {
                return;
            }
            openAPI.getPaths().forEach((pathKey, pathItem) ->
                    recoverPathItemParameterTypes(pathItem, pathsNode.get(pathKey)));
        } catch (IOException _) {
            // ignore unreadable path
        }
    }

    private static boolean hasSchemalessParameters(OpenAPI openAPI) {
        return openAPI.getPaths().values().stream()
                .filter(Objects::nonNull)
                .flatMap(OpenApiUtils::allParametersOf)
                .anyMatch(OpenApiUtils::isSchemalessParameter);
    }

    private static Stream<Parameter> allParametersOf(PathItem pathItem) {
        List<Parameter> all = new ArrayList<>();
        if (pathItem.getParameters() != null) {
            all.addAll(pathItem.getParameters());
        }
        if (pathItem.readOperations() != null) {
            pathItem.readOperations().stream()
                    .filter(op -> op != null && op.getParameters() != null)
                    .forEach(op -> all.addAll(op.getParameters()));
        }
        return all.stream().filter(Objects::nonNull);
    }

    private static boolean isSchemalessParameter(Parameter param) {
        return param.getSchema() == null && param.getContent() == null && param.get$ref() == null;
    }

    private static void recoverPathItemParameterTypes(PathItem pathItem, JsonNode rawPathItem) {
        if (pathItem == null || rawPathItem == null || !rawPathItem.isObject()) {
            return;
        }
        applyRawParameterTypes(pathItem.getParameters(), rawPathItem.get("parameters"));
        if (pathItem.readOperationsMap() == null) {
            return;
        }
        pathItem.readOperationsMap().forEach((method, op) -> {
            if (op != null && method != null) {
                JsonNode rawOp = rawPathItem.get(method.name().toLowerCase(Locale.ROOT));
                if (rawOp != null && rawOp.isObject()) {
                    applyRawParameterTypes(op.getParameters(), rawOp.get("parameters"));
                }
            }
        });
    }

    private static void applyRawParameterTypes(List<Parameter> params, JsonNode rawParams) {
        if (params == null || rawParams == null || !rawParams.isArray()) {
            return;
        }
        for (Parameter param : params) {
            if (param != null && isSchemalessParameter(param) && param.getName() != null) {
                findRawParameterNode(rawParams, param.getName(), param.getIn())
                        .ifPresent(rawNode -> applyLegacySchemaFromNode(param, rawNode));
            }
        }
    }

    private static Optional<JsonNode> findRawParameterNode(JsonNode rawParams, String name, String in) {
        for (JsonNode node : rawParams) {
            if (node != null && name.equals(node.path("name").asText(null))
                    && (in == null || in.equalsIgnoreCase(node.path("in").asText(null)))) {
                return Optional.of(node);
            }
        }
        return Optional.empty();
    }

    private static void applyLegacySchemaFromNode(Parameter param, JsonNode rawNode) {
        String type = rawNode.path("type").asText(null);
        if (StringUtils.isBlank(type)) {
            return;
        }
        Schema<?> schema = new Schema<>().type(type);
        String format = rawNode.path("format").asText(null);
        if (StringUtils.isNotBlank(format)) {
            schema.setFormat(format);
        }
        param.setSchema(schema);
    }

    private static SwaggerParseResult getOpenAPI(SwaggerParserExtension parserExtension, String location, ParseOptions options) throws IOException {
        if (location.startsWith("http")) {
            LOGGER.debug("Load remote contract {}", location);
            return parserExtension.readLocation(location, null, options);
        } else {
            LOGGER.debug("Load local contract {}", location);
            String contents = Files.readString(Paths.get(location), StandardCharsets.UTF_8);
            SwaggerParseResult result = parserExtension.readLocation(Paths.get(location).toAbsolutePath().toString(), null, options);
            if (result == null || result.getOpenAPI() == null) {
                return parserExtension.readContents(contents, null, options);
            }
            return result;
        }
    }

    /**
     * Retrieves the media type from the given content based on the specified content type.
     * The content is a map where keys are content types, and values are associated media types.
     *
     * @param content     The content map containing content types and associated media types.
     * @param contentType The content type for which the media type is to be retrieved.
     * @return The media type associated with the specified content type, or the default media type if not found.
     */
    public static MediaType getMediaTypeFromContent(Content content, String contentType) {
        content.forEach((key, value) -> LOGGER.debug("key {} contentType {}", key, contentType));
        return content.entrySet().stream()
                .filter(contentEntry -> ContentTypeUtils.matchesContentType(contentEntry.getKey(), contentType))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElseGet(() -> content.get(contentType));
    }

    /**
     * Retrieves and aggregates schemas from the specified OpenAPI definition based on the provided content types.
     * The method considers schemas from request bodies and responses in the OpenAPI definition.
     *
     * @param openAPI         The OpenAPI definition containing components such as schemas, request bodies, and responses.
     * @param contentTypeList A list of content types for which schemas should be retrieved.
     * @return A map of schemas, where keys are schema names and values are corresponding Schema objects.
     */
    public static Map<String, Schema> getSchemas(OpenAPI openAPI, List<String> contentTypeList) {
        Components components = openAPI.getComponents();
        Map<String, Schema> schemas = Optional.ofNullable(components)
                .map(Components::getSchemas)
                .map(HashMap::new)
                .orElseGet(HashMap::new);

        for (String contentType : contentTypeList) {
            Optional.ofNullable(components)
                    .map(Components::getRequestBodies)
                    .orElseGet(Collections::emptyMap)
                    .forEach((key, value) -> addToSchemas(schemas, key, value.get$ref(), value.getContent(), contentType));
        }
        Optional.ofNullable(components)
                .map(Components::getResponses)
                .orElseGet(Collections::emptyMap)
                .forEach((key, value) -> addToSchemas(schemas, key, value.get$ref(), value.getContent(), JsonUtils.JSON_WILDCARD));

        return schemas;
    }

    /**
     * Retrieves the examples from the specified OpenAPI definition.
     *
     * @param openAPI The OpenAPI definition containing components such as examples.
     * @return A map of examples, where keys are example names and values are corresponding Example objects.
     */
    public static Map<String, Example> getExamples(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getComponents())
                .map(Components::getExamples)
                .orElse(Collections.emptyMap());
    }


    private static void addToSchemas(Map<String, Schema> schemas, String schemaName, String ref, Content content, String contentType) {
        Schema<?> schemaToAdd = new Schema();
        if (ref == null && hasContentType(content, List.of(contentType))) {
            LOGGER.debug("Getting schema {} for content-type {}", schemaName, contentType);
            Schema<?> refSchema = getMediaTypeFromContent(content, contentType).getSchema();

            if (refSchema != null) {
                if (refSchema.get$ref() != null) {
                    ref = refSchema.get$ref();
                    String schemaKey = ref.substring(ref.lastIndexOf('/') + 1);
                    schemaToAdd = schemas.get(schemaKey);
                } else if (CatsModelUtils.isArraySchema(refSchema)) {
                    Schema<?> items = refSchema.getItems();
                    ref = items != null ? items.get$ref() : null;
                    refSchema.set$ref(ref);
                    schemaToAdd = refSchema;
                }
            }
        } else if (content != null && !content.isEmpty() && schemas.get(schemaName) == null) {
            /*it means it wasn't already added with another content type*/
            LOGGER.warn("Content-Type not supported. Found: {} for {}", content.keySet(), schemaName);
        }
        schemas.putIfAbsent(schemaName, schemaToAdd);
    }

    /**
     * Checks if the provided Content object contains any of the specified content types.
     *
     * @param content     The Content object to check for content types.
     * @param contentType A list of content types to search for in the Content object.
     * @return true if any of the specified content types are found, false otherwise.
     */
    public static boolean hasContentType(Content content, List<String> contentType) {
        return content != null && content.keySet().stream()
                .anyMatch(contentKey -> contentType.stream()
                        .anyMatch(contentItem -> ContentTypeUtils.matchesContentType(contentKey, contentItem))
                );
    }

    /**
     * Extracts path elements from the given path, excluding version path elements.
     *
     * @param path The path from which to extract elements.
     * @return An array of path elements excluding version path elements.
     */
    public static String[] getPathElements(String path) {
        return Arrays.stream(path.substring(1).split("/"))
                .filter(pathElement -> !VERSION_PATH.matcher(pathElement).matches())
                .toArray(String[]::new);
    }

    /**
     * Returns all variables from the given path. An element is considered a variable
     * if it's enclosed by {}.
     *
     * @param path the given path
     * @return a set of path variables in the form: {var1}, {var2}, etc.
     */
    public static Set<String> getPathVariables(String path) {
        Set<String> parameters = new LinkedHashSet<>();
        if (StringUtils.isBlank(path)) {
            return parameters;
        }
        String pathOnly = stripQueryAndFragment(path);
        Pattern pattern = Pattern.compile("\\{(.*?)}");
        Matcher matcher = pattern.matcher(pathOnly);

        while (matcher.find()) {
            parameters.add(matcher.group(1));
        }

        return parameters;
    }

    /**
     * Some contracts declare a query or a fragment as part of the path, such as {@code /orders/{id}?view=full} or {@code /orders#create}.
     *
     * @param path the path declared by the contract
     * @return the part which is sent as the path of the request
     */
    public static String stripQueryAndFragment(String path) {
        int queryIdx = path.indexOf('?');
        int fragmentIdx = path.indexOf('#');
        int cut = path.length();
        if (queryIdx >= 0) {
            cut = Math.min(cut, queryIdx);
        }
        if (fragmentIdx >= 0) {
            cut = Math.min(cut, fragmentIdx);
        }
        return path.substring(0, cut);
    }

    /**
     * Checks if the given path element is not a path variable.
     *
     * @param pathElement The path element to check.
     * @return true if the path element is not a path variable, false otherwise.
     */
    public static boolean isNotAPathVariable(String pathElement) {
        return !isAPathVariable(pathElement);
    }

    /**
     * Checks if the given path element represents a path variable.
     *
     * @param pathElement The path element to check.
     * @return true if the path element represents a path variable, false otherwise.
     */
    public static boolean isAPathVariable(String pathElement) {
        return pathElement.startsWith("{");
    }

    /**
     * Retrieves the total number of operations (HTTP methods) defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path information.
     * @return The total number of operations across all paths.
     */
    public static int getNumberOfOperations(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getPaths()).orElse(new io.swagger.v3.oas.models.Paths())
                .values()
                .stream()
                .mapToInt(OpenApiUtils::countPathOperations)
                .sum();
    }

    /**
     * Checks that a parsed contract has paths for commands that operate on documented endpoints.
     *
     * @param openAPI the parsed contract
     */
    public static void requireOperationPaths(OpenAPI openAPI) {
        if (openAPI == null || (openAPI.getPaths() == null && !allowsMissingPaths(openAPI))) {
            throw new IllegalArgumentException("Provided OpenAPI specs are invalid!");
        }
        if (openAPI.getPaths() == null || openAPI.getPaths().values().stream()
                .filter(Objects::nonNull)
                .map(item -> item.get$ref() == null ? item : resolvePathItem(openAPI, item.get$ref()))
                .filter(Objects::nonNull).noneMatch(item -> countPathOperations(item) > 0)) {
            throw new CatsUsageException("No operations defined in the OpenAPI contract.");
        }
    }

    /**
     * Resolves local path item references for both operation discovery and payload generation.
     *
     * @param api parsed contract
     * @param reference local path or component reference
     * @return the referenced path item, or null for missing or circular references
     */
    public static PathItem resolvePathItem(OpenAPI api, String reference) {
        Set<String> visited = new HashSet<>();
        String current = reference;
        while (api != null && current != null && visited.add(current)) {
            PathItem item = localPathItem(api, current);
            if (item == null || item.get$ref() == null) {
                return item;
            }
            current = item.get$ref();
        }
        return null;
    }

    private static PathItem localPathItem(OpenAPI api, String reference) {
        String paths = "#/paths/";
        String components = "#/components/pathItems/";
        if (reference.startsWith(paths) && api.getPaths() != null) {
            return api.getPaths().get(decodePointerSegment(reference.substring(paths.length())));
        }
        if (reference.startsWith(components) && api.getComponents() != null && api.getComponents().getPathItems() != null) {
            return api.getComponents().getPathItems().get(decodePointerSegment(reference.substring(components.length())));
        }
        return null;
    }

    /**
     * Decodes a JSON pointer segment from a local OpenAPI reference.
     *
     * @param rawSegment an escaped JSON pointer segment in a URI fragment
     * @return the original key, preserving literal plus signs
     */
    public static String decodePointerSegment(String rawSegment) {
        String unescaped = rawSegment.replace("~1", "/").replace("~0", "~");
        if (!unescaped.contains("%")) {
            return unescaped;
        }
        try {
            return URLDecoder.decode(unescaped.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            return unescaped;
        }
    }

    private static boolean allowsMissingPaths(OpenAPI openAPI) {
        return openAPI.getSpecVersion() == SpecVersion.V31
                && (openAPI.getWebhooks() != null || openAPI.getComponents() != null);
    }

    /**
     * Retrieves a set of names representing the request bodies defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing components such as request bodies.
     * @return A set of names representing the request bodies.
     */
    public static Set<String> getRequestBodies(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getComponents().getRequestBodies())
                .orElse(Collections.emptyMap()).keySet();
    }

    /**
     * Retrieves a set of names representing the schemas defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing components such as schemas.
     * @return A set of names representing the schemas.
     */
    public static Set<String> getSchemas(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getComponents().getSchemas())
                .orElse(new HashMap<>()).keySet();
    }

    /**
     * Retrieves a set of names representing the responses defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing components such as responses.
     * @return A set of names representing the responses.
     */
    public static Set<String> getResponses(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getComponents().getResponses())
                .orElse(Collections.emptyMap()).keySet();
    }

    /**
     * Retrieves a set of names representing the security schemes defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing components such as security schemes.
     * @return A set of names representing the security schemes.
     */
    public static Set<String> getSecuritySchemes(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getComponents().getSecuritySchemes())
                .orElse(Collections.emptyMap()).keySet();
    }

    /**
     * Retrieves a set of names representing the parameters defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing components such as parameters.
     * @return A set of names representing the parameters.
     */
    public static Set<String> getParameters(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getComponents().getParameters())
                .orElse(Collections.emptyMap()).keySet();
    }

    /**
     * Retrieves a set of header names defined in the components section of the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing components information.
     * @return A set of header names defined in the components section.
     */
    public static Set<String> getHeaders(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getComponents().getHeaders())
                .orElse(Collections.emptyMap()).keySet();
    }

    /**
     * Retrieves a set of formatted server information from the OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing server information.
     * @return A set of formatted server information, including URL and description.
     */
    public static Set<String> getServers(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getServers()).orElse(Collections.emptyList()).stream()
                .map(server -> server.getUrl() + " - " + Optional.ofNullable(server.getDescription()).orElse("missing description"))
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves a set of deprecated headers from the operations defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing paths and operations.
     * @return A set of deprecated headers across all operations.
     */
    public static Set<String> getDeprecatedHeaders(OpenAPI openAPI) {
        return openAPI.getPaths().values().stream()
                .flatMap(pathItem -> deprecatedHeadersFromOperations(pathItem.getGet(), pathItem.getPut(), pathItem.getPost(),
                        pathItem.getHead(), pathItem.getPatch(), pathItem.getDelete(),
                        pathItem.getOptions(), pathItem.getTrace()).stream())
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves the information (metadata) from the given OpenAPI specification.
     * If information is not present, a default information object is returned.
     *
     * @param openAPI The OpenAPI specification containing information about the API.
     * @return The information object from the OpenAPI specification or a default information object.
     */
    public static Info getInfo(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getInfo()).orElse(defaultInfo());
    }

    /**
     * Retrieves the documentation URL from the external documentation section of the given OpenAPI specification.
     * If the external documentation section is not present, a default documentation URL is returned.
     *
     * @param openAPI The OpenAPI specification containing external documentation information.
     * @return The documentation URL from the OpenAPI specification or a default documentation URL.
     */
    public static String getDocumentationUrl(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getExternalDocs()).orElse(OpenApiUtils.defaultDocumentation()).getUrl();
    }

    /**
     * Retrieves a set of extension keys from the extensions section of the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing extension information.
     * @return A set of extension keys from the OpenAPI specification.
     */
    public static Set<String> getExtensions(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getExtensions()).orElse(Collections.emptyMap()).keySet();
    }

    /**
     * Retrieves a set of identifiers for deprecated operations from the paths defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path and operation information.
     * @return A set of identifiers for deprecated operations.
     */
    public static Set<String> getDeprecatedOperations(OpenAPI openAPI) {
        return openAPI.getPaths().entrySet().stream()
                .flatMap(entry -> entry.getValue().readOperationsMap().entrySet().stream()
                        .filter(operationEntry -> operationEntry.getValue().getDeprecated() != null && operationEntry.getValue().getDeprecated())
                        .map(operationEntry -> Optional.ofNullable(operationEntry.getValue().getOperationId()).orElse(operationEntry.getKey() + " " + entry.getKey()))
                        .collect(Collectors.toSet()).stream())
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves a set of identifiers for operations missing description or summary from the paths defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path and operation information.
     * @return A set of identifiers for operations that are missing both description and summary.
     */
    public static Set<String> getOperationsMissingDescription(OpenAPI openAPI) {
        return openAPI.getPaths().entrySet().stream()
                .flatMap(entry -> entry.getValue().readOperationsMap().entrySet().stream()
                        .filter(operationEntry -> StringUtils.isBlank(operationEntry.getValue().getDescription()) && StringUtils.isBlank(operationEntry.getValue().getSummary()))
                        .map(operationEntry -> Optional.ofNullable(operationEntry.getValue().getOperationId()).orElse(operationEntry.getKey() + " " + entry.getKey())))
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves a set of monitoring endpoints from the paths defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path information.
     * @return A set of monitoring endpoints based on predefined matches.
     */
    public static Set<String> getMonitoringEndpoints(OpenAPI openAPI) {
        return openAPI.getPaths().keySet().stream()
                .filter(OpenApiUtils::isMonitoringEndpoint)
                .collect(Collectors.toSet());
    }

    /**
     * Checks if the given path is a monitoring endpoint, such as a health check or status path.
     *
     * @param path the path to check
     * @return true if the path matches one of the predefined monitoring patterns, false otherwise
     */
    public static boolean isMonitoringEndpoint(String path) {
        return MONITORING_PATTERNS.stream().anyMatch(pattern -> pattern.matcher(path).matches());
    }

    /**
     * Retrieves a set of paths that are missing proper pagination support in the GET operation parameters.
     *
     * @param openAPI The OpenAPI specification containing path and operation information.
     * @return A set of paths missing pagination support in the GET operation parameters.
     */
    public static Set<String> getPathsMissingPaginationSupport(OpenAPI openAPI) {
        return openAPI.getPaths().entrySet()
                .stream()
                .filter(entry -> entry.getKey().contains("/"))
                .filter(entry -> !entry.getKey().substring(entry.getKey().lastIndexOf("/")).contains("{"))
                .filter(entry -> entry.getValue().getGet() != null)
                .filter(entry -> entry.getValue().getGet().getParameters() != null)
                .filter(entry -> entry.getValue().getGet()
                        .getParameters()
                        .stream()
                        .filter(parameter -> "query".equalsIgnoreCase(parameter.getIn()))
                        .filter(parameter -> PAGINATION.contains(parameter.getName()
                                .replaceAll("[-_]", "")
                                .toLowerCase(Locale.ROOT)))
                        .count() < 2)
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves a set of all produces headers from the operations defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path and operation information.
     * @return A set of all produces headers across all operations.
     */
    public static Set<String> getAllProducesHeaders(OpenAPI openAPI) {
        return openAPI.getPaths().values().stream()
                .flatMap(pathItem -> responseContentTypeFromOperation(pathItem.getGet(), pathItem.getPut(), pathItem.getPost(),
                        pathItem.getHead(), pathItem.getPatch(), pathItem.getDelete(),
                        pathItem.getOptions(), pathItem.getTrace()).stream())
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves a set of all consumes headers from the operations defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path and operation information.
     * @return A set of all consumes headers across all operations.
     */
    public static Set<String> getAllConsumesHeaders(OpenAPI openAPI) {
        return openAPI.getPaths().values().stream()
                .flatMap(pathItem -> requestContentTypeFromOperation(pathItem.getGet(), pathItem.getPut(), pathItem.getPost(),
                        pathItem.getHead(), pathItem.getPatch(), pathItem.getDelete(),
                        pathItem.getOptions(), pathItem.getTrace()).stream())
                .collect(Collectors.toSet());
    }

    private static Set<String> responseContentTypeFromOperation(Operation... operations) {
        return Arrays.stream(operations)
                .filter(Objects::nonNull)
                .map(Operation::getResponses)
                .filter(Objects::nonNull)
                .flatMap(apiResponses -> apiResponses.values().stream())
                .map(ApiResponse::getContent)
                .filter(Objects::nonNull)
                .flatMap(content -> content.keySet().stream())
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    private static Set<String> requestContentTypeFromOperation(Operation... operations) {
        return Arrays.stream(operations)
                .filter(Objects::nonNull)
                .map(Operation::getRequestBody)
                .filter(Objects::nonNull)
                .map(RequestBody::getContent)
                .filter(Objects::nonNull)
                .flatMap(content -> content.keySet().stream())
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves a sorted set of all response codes from the operations defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path and operation information.
     * @return A sorted set of all response codes across all operations.
     */
    public static Set<String> getAllResponseCodes(OpenAPI openAPI) {
        return openAPI.getPaths().values().stream()
                .flatMap(pathItem -> responseCodesFromOperations(pathItem.getGet(),
                        pathItem.getPut(), pathItem.getPost(),
                        pathItem.getHead(), pathItem.getPatch(), pathItem.getDelete(),
                        pathItem.getOptions(), pathItem.getTrace()).stream())
                .sorted()
                .collect(LinkedHashSet::new, LinkedHashSet::add, LinkedHashSet::addAll);
    }

    /**
     * Retrieves a set of response codes from the given operations.
     *
     * @param operations The operations to extract response codes from.
     * @return A set of response codes from the specified operations.
     */
    public static Set<String> responseCodesFromOperations(Operation... operations) {
        return Arrays.stream(operations)
                .filter(Objects::nonNull)
                .map(Operation::getResponses)
                .filter(Objects::nonNull)
                .flatMap(apiResponses -> apiResponses.keySet().stream())
                .collect(Collectors.toSet());

    }

    /**
     * Retrieves a set of used HTTP methods from the operations defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path and operation information.
     * @return A set of used HTTP methods across all operations.
     */
    public static Set<String> getUsedHttpMethods(OpenAPI openAPI) {
        return openAPI.getPaths().values().stream().flatMap(
                        pathItem -> pathItem.readOperationsMap().keySet().stream())
                .map(Enum::name)
                .collect(Collectors.toSet());
    }

    /**
     * Searches for headers in the OpenAPI specification that contain specified header names.
     *
     * @param openAPI             The OpenAPI specification containing path and operation information.
     * @param containsHeaderNames The header names to search for.
     * @return A set of headers that contain the specified header names.
     */
    public static Set<String> searchHeader(OpenAPI openAPI, String... containsHeaderNames) {
        Set<String> result = getHeaders(openAPI).stream()
                .filter(header -> Arrays.stream(containsHeaderNames)
                        .anyMatch(headerNameToContain -> header.toLowerCase(Locale.ROOT)
                                .replaceAll("[_-]", "")
                                .contains(headerNameToContain)))
                .collect(HashSet::new, HashSet::add, HashSet::addAll);

        result.addAll(openAPI.getPaths().values().stream()
                .flatMap(pathItem -> headersFromOperation(containsHeaderNames, pathItem.getGet(), pathItem.getPut(), pathItem.getPost(),
                        pathItem.getHead(), pathItem.getPatch(), pathItem.getDelete(),
                        pathItem.getOptions(), pathItem.getTrace()).stream())
                .collect(Collectors.toSet()));

        return result;
    }

    /**
     * Retrieves a set of all tags from the OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing tag information.
     * @return A set of all tag names.
     */
    public static Set<String> getAllTags(OpenAPI openAPI) {
        return Optional.ofNullable(openAPI.getTags())
                .orElse(Collections.emptyList())
                .stream()
                .map(Tag::getName)
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves a set of tag defined at operation level.
     *
     * @param openAPI The OpenAPI specification containing path and operation information.
     * @return A set of operation tags defined in the OpenAPI specification.
     */
    public static Set<String> getOperationTags(OpenAPI openAPI) {
        return openAPI.getPaths().values().stream()
                .flatMap(pathItem -> pathItem.readOperationsMap().values().stream())
                .filter(Objects::nonNull)
                .map(Operation::getTags)
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves headers from the given operations that match specified header names.
     *
     * @param headerNames The header names to match.
     * @param operations  The operations to extract headers from.
     * @return A set of headers from the specified operations that match the specified header names.
     */
    public static Set<String> headersFromOperation(String[] headerNames, Operation... operations) {
        return Arrays.stream(operations)
                .filter(Objects::nonNull)
                .map(Operation::getParameters)
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .filter(parameter -> "header".equals(parameter.getIn()))
                .map(Parameter::getName)
                .filter(Objects::nonNull)
                .filter(parameter ->
                        Arrays.stream(headerNames)
                                .anyMatch(headerNameToContain -> parameter.toLowerCase(Locale.ROOT)
                                        .replaceAll("[_-]", "")
                                        .contains(headerNameToContain)))
                .collect(Collectors.toSet());
    }

    private static Set<String> deprecatedHeadersFromOperations(Operation... operations) {
        return Arrays.stream(operations)
                .filter(Objects::nonNull)
                .map(Operation::getParameters)
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .filter(parameter -> "header".equals(parameter.getIn()))
                .filter(parameter -> parameter.getDeprecated() != null && parameter.getDeprecated())
                .map(Parameter::getName)
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves query parameters from the given operations.
     *
     * @param operations The operations to extract query parameters from.
     * @return A set of query parameter names from the specified operations.
     */
    public static Set<String> queryParametersFromOperations(Operation... operations) {
        return Arrays.stream(operations)
                .filter(Objects::nonNull)
                .map(Operation::getParameters)
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .filter(parameter -> "query".equals(parameter.getIn()))
                .map(Parameter::getName)
                .collect(Collectors.toSet());
    }

    /**
     * Retrieves API versions from the paths and servers defined in the given OpenAPI specification.
     *
     * @param openAPI The OpenAPI specification containing path and server information.
     * @return A set of API versions extracted from paths and servers.
     */
    public static Set<String> getApiVersions(OpenAPI openAPI) {
        Set<String> versions = openAPI.getPaths().keySet()
                .stream()
                .flatMap(path -> Arrays.stream(path.split("/"))
                        .filter(pathElement -> VERSION_PATH.matcher(pathElement).matches()))
                .collect(Collectors.toSet());

        Optional.ofNullable(openAPI.getServers()).orElse(List.of())
                .forEach(server ->
                        versions.addAll(Arrays.stream(server.getUrl().split("/"))
                                .filter(pathElement ->
                                        VERSION_PATH.matcher(pathElement).matches())
                                .toList()));

        Set<String> versionHeaders = new HashSet<>();
        versionHeaders.addAll(getAllConsumesHeaders(openAPI));
        versionHeaders.addAll(getAllProducesHeaders(openAPI));

        versionHeaders.forEach(header -> {
            Matcher matcher = VERSION_HEADER.matcher(header);
            if (matcher.find()) {
                versions.add(matcher.group(1));
            }
        });

        versions.addAll(searchHeader(openAPI, "apiversion", "acceptversion", "xversion"));

        return versions;
    }

    private static Info defaultInfo() {
        return new Info().description("missing description").version("missing version").title("missing title");
    }

    private static ExternalDocumentation defaultDocumentation() {
        return new ExternalDocumentation().url("missing url");
    }

    /**
     * Counts the number of operations defined in the given PathItem.
     *
     * @param pathItem The PathItem containing operations.
     * @return The number of operations defined in the specified PathItem.
     */
    public static int countPathOperations(PathItem pathItem) {
        return pathItem.readOperationsMap().size();
    }

    /**
     * Returns the component schemas map from the given OpenAPI specification, or an empty map if absent.
     *
     * @param openAPI the OpenAPI specification
     * @return the map of component schemas
     */
    @SuppressWarnings("rawtypes")
    public static Map<String, Schema> getComponentSchemas(OpenAPI openAPI) {
        if (openAPI != null && openAPI.getComponents() != null && openAPI.getComponents().getSchemas() != null) {
            return openAPI.getComponents().getSchemas();
        }
        return Collections.emptyMap();
    }

    /**
     * Resolves a {@link Parameter} that may reference {@code #/components/parameters/...}.
     *
     * @param parameter the parameter to resolve
     * @param openAPI   the OpenAPI specification
     * @return the resolved parameter, or the original parameter if not a reference or unresolved
     */
    public static Parameter resolveParameter(Parameter parameter, OpenAPI openAPI) {
        if (parameter != null && parameter.get$ref() != null
                && openAPI != null && openAPI.getComponents() != null
                && openAPI.getComponents().getParameters() != null) {
            Parameter resolved = openAPI.getComponents().getParameters()
                    .get(CatsModelUtils.getSimpleRef(parameter.get$ref()));
            if (resolved != null) {
                return resolved;
            }
        }
        return parameter;
    }

    /**
     * Resolves a {@link RequestBody} that may reference {@code #/components/requestBodies/...}.
     *
     * @param body    the request body to resolve
     * @param openAPI the OpenAPI specification
     * @return the resolved request body, or the original request body if not a reference or unresolved
     */
    public static RequestBody resolveRequestBody(RequestBody body, OpenAPI openAPI) {
        if (body != null && body.getContent() == null && body.get$ref() != null
                && openAPI != null && openAPI.getComponents() != null
                && openAPI.getComponents().getRequestBodies() != null) {
            RequestBody resolved = openAPI.getComponents().getRequestBodies()
                    .get(CatsModelUtils.getSimpleRef(body.get$ref()));
            if (resolved != null) {
                return resolved;
            }
        }
        return body;
    }

    /**
     * Resolves an {@link ApiResponse} that may reference {@code #/components/responses/...}.
     *
     * @param response the API response to resolve
     * @param openAPI  the OpenAPI specification
     * @return the resolved API response, or the original API response if not a reference or unresolved
     */
    public static ApiResponse resolveApiResponse(ApiResponse response, OpenAPI openAPI) {
        if (response != null && response.get$ref() != null
                && openAPI != null && openAPI.getComponents() != null
                && openAPI.getComponents().getResponses() != null) {
            ApiResponse resolved = openAPI.getComponents().getResponses()
                    .get(CatsModelUtils.getSimpleRef(response.get$ref()));
            if (resolved != null) {
                return resolved;
            }
        }
        return response;
    }

    /**
     * Collects and resolves all parameters declared at the {@link PathItem} and {@link Operation} levels.
     *
     * @param pathItem  the path item
     * @param operation the operation
     * @param openAPI   the OpenAPI specification
     * @return list of resolved non-null parameters
     */
    public static List<Parameter> collectPathAndOperationParameters(PathItem pathItem, Operation operation, OpenAPI openAPI) {
        List<Parameter> raw = new ArrayList<>();
        if (pathItem != null && pathItem.getParameters() != null) {
            raw.addAll(pathItem.getParameters());
        }
        if (operation != null && operation.getParameters() != null) {
            raw.addAll(operation.getParameters());
        }
        return raw.stream()
                .map(p -> resolveParameter(p, openAPI))
                .filter(Objects::nonNull)
                .toList();
    }

}
