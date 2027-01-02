package com.endava.cats.factory;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FieldCorrelationRule;
import com.endava.cats.generator.format.api.ValidDataFormat;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.NoMediaType;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.QueryParamAliases;
import com.endava.cats.model.QueryParameterSerialization;
import com.endava.cats.openapi.ExampleValueValidator;
import com.endava.cats.openapi.OpenAPIModelGeneratorV2;
import com.endava.cats.openapi.OpenAPIModelGeneratorV2.GeneratedPayload;
import com.endava.cats.util.CatsDSLWords;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ContentTypeUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.endava.cats.openapi.OpenAPIModelGeneratorV2.SYNTH_SCHEMA_NAME;

/**
 * This class is responsible for creating {@link FuzzingData} objects based on the supplied OpenApi paths
 */
@ApplicationScoped
public class FuzzingDataFactory {
    private static final int REQUEST_ARRAY_SIZE = 2;
    private static final Pattern ISO_DATE_PREFIX = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(FuzzingDataFactory.class);
    private final FilesArguments filesArguments;
    private final ProcessingArguments processingArguments;
    private final CatsGlobalContext globalContext;
    private final ValidDataFormat validDataFormat;
    private final FilterArguments filterArguments;
    private final IdentityHashMap<Schema<?>, GenerationResult> generatedRequestExamplesCache = new IdentityHashMap<>();

    /**
     * Constructs a new {@code FuzzingDataFactory} with the specified arguments.
     *
     * @param filesArguments      the arguments related to files and paths
     * @param processingArguments the arguments related to data processing
     * @param catsGlobalContext   the global context for Cats
     * @param validDataFormat     the valid data format for fuzzing
     * @param filterArguments     the arguments for filtering data
     */
    @Inject
    public FuzzingDataFactory(FilesArguments filesArguments, ProcessingArguments processingArguments, CatsGlobalContext catsGlobalContext, ValidDataFormat validDataFormat, FilterArguments filterArguments) {
        this.filesArguments = filesArguments;
        this.processingArguments = processingArguments;
        this.globalContext = catsGlobalContext;
        this.validDataFormat = validDataFormat;
        this.filterArguments = filterArguments;
    }

    /**
     * Generates payload templates without the operation filters used by live and dry-run test plans.
     *
     * @param path the selected contract path
     * @param item the path item
     * @param openAPI the contract
     * @return the generated templates for the path
     */
    public List<FuzzingData> fromPathItemForGeneration(String path, PathItem item, OpenAPI openAPI) {
        FuzzingDataFactory generator = new FuzzingDataFactory(filesArguments, processingArguments, globalContext,
                validDataFormat, new FilterArguments());
        return generator.fromPathItem(path, item, openAPI);
    }

    /**
     * Checks whether a path has a declared operation selected by the method, tag, operation ID and deprecation filters.
     * This check does not generate payloads or consume the run's random seed.
     */
    public boolean hasSelectedOperation(PathItem item, Predicate<HttpMethod> operationInScope) {
        PathItem resolved = item.get$ref() == null ? item : globalContext.getPathItemFromReference(item.get$ref());
        return resolved != null && HttpMethod.OPERATIONS.keySet().stream()
                .filter(filterArguments::isHttpMethodSupplied)
                .filter(operationInScope)
                .map(method -> HttpMethod.getOperation(method, resolved))
                .filter(Objects::nonNull)
                .anyMatch(operation -> !isDeprecated(operation) && !isNotIncludedTag(operation) && !isNotIncludedOperationId(operation));
    }

    /**
     * Creates a list of FuzzingData objects that will be used to fuzz the provided PathItems. The reason there is more than one FuzzingData object is due
     * to cases when the contract uses OneOf or AnyOf composite objects which causes the payload to have more than one variation.
     *
     * @param path    the path from the contract
     * @param item    the PathItem containing the details about the interaction with the path
     * @param openAPI the OpenAPI object
     * @return a list of FuzzingData items representing a template that will be used to apply the Fuzzers on
     */
    public List<FuzzingData> fromPathItem(String path, PathItem item, OpenAPI openAPI) {
        if (item.get$ref() != null) {
            PathItem resolved = globalContext.getPathItemFromReference(item.get$ref());
            if (resolved == null) {
                globalContext.recordError("PathItem definition for %s could not be resolved".formatted(item.get$ref()));
                return new ArrayList<>();
            }
            item = resolved;
        }
        List<FuzzingData> fuzzingDataList = new ArrayList<>();
        if (item.getPost() != null) {
            logger.debug("Identified POST method for path {}", path);
            fuzzingDataList.addAll(this.getFuzzDataForPost(path, item, item.getPost(), openAPI));
        }

        if (item.getPut() != null) {
            logger.debug("Identified PUT method for path {}", path);
            fuzzingDataList.addAll(this.getFuzzDataForPut(path, item, item.getPut(), openAPI));
        }

        if (item.getPatch() != null) {
            logger.debug("Identified PATCH method for path {}", path);
            fuzzingDataList.addAll(this.getFuzzDataForPatch(path, item, item.getPatch(), openAPI));
        }

        if (item.getGet() != null) {
            logger.debug("Identified GET method for path {}", path);
            fuzzingDataList.addAll(this.getFuzzingDataForGet(path, item, item.getGet(), openAPI));
        }

        if (item.getDelete() != null) {
            logger.debug("Identified DELETE method for path {}", path);
            fuzzingDataList.addAll(this.getFuzzingDataForDelete(path, item, item.getDelete(), openAPI));
        }

        if (item.getHead() != null) {
            logger.debug("Identified HEAD method for path {}", path);
            fuzzingDataList.addAll(this.getFuzzDataForNonBodyMethods(path, item, item.getHead(), openAPI, HttpMethod.HEAD));
        }

        if (item.getTrace() != null) {
            logger.debug("Identified TRACE method for path {}", path);
            fuzzingDataList.addAll(this.getFuzzDataForNonBodyMethods(path, item, item.getTrace(), openAPI, HttpMethod.TRACE));
        }

        if (item.getOptions() != null) {
            logger.debug("Identified OPTIONS method for path {}", path);
            fuzzingDataList.addAll(this.getFuzzingDataForOptions(path, item, item.getOptions(), openAPI));
        }

        return fuzzingDataList;
    }


    /**
     * We filter the query parameters out of the synthetic schema created for the GET requests.
     *
     * @param schema the current ObjectSchema
     * @return a Set with all the query parameters
     */
    private Set<String> extractQueryParams(Schema<?> schema) {
        if (schema.getProperties() == null) {
            return Collections.emptySet();
        }
        return schema.getProperties().entrySet().stream()
                .filter(entry -> entry.getValue().getName() != null && entry.getValue().getName().endsWith("|query"))
                .map(FuzzingDataFactory::wireQueryParamName)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Map<String, String> extractQueryParamAliases(Schema<?> schema) {
        if (schema.getProperties() == null) {
            return Map.of();
        }
        Map<String, String> aliases = new LinkedHashMap<>();
        schema.getProperties().forEach((propertyKey, propertySchema) -> {
            if (propertySchema.getName() != null && propertySchema.getName().endsWith("|query")) {
                String wireName = wireQueryParamName(Map.entry(propertyKey, propertySchema));
                if (!propertyKey.equals(wireName)) {
                    aliases.put(propertyKey, wireName);
                }
            }
        });
        return aliases.isEmpty() ? Map.of() : Collections.unmodifiableMap(aliases);
    }

    /**
     * Optional query parameters are not generated for requests with a body, but they can be pinned or set by functional flows.
     */
    private static Map<String, String> withOptionalCollisions(String path, Map<String, String> generated, Set<String> declaredNames) {
        Map<String, String> aliases = new LinkedHashMap<>(generated);
        OpenApiUtils.getPathVariables(path).stream().filter(declaredNames::contains).filter(Predicate.not(generated::containsValue))
                .forEach(name -> aliases.put(QueryParamAliases.allocate(name, aliases.keySet()), name));
        return Collections.unmodifiableMap(aliases);
    }

    private static String wireQueryParamName(Map.Entry<String, Schema> entry) {
        String taggedName = entry.getValue().getName();
        return taggedName != null && taggedName.endsWith("|query")
                ? taggedName.substring(0, taggedName.length() - "|query".length())
                : entry.getKey();
    }

    Map<String, QueryParameterSerialization> extractQueryParameterSerializations(List<Parameter> parameters) {
        return getResolvedParameters(parameters).stream()
                .filter(parameter -> "query".equalsIgnoreCase(parameter.getIn()) && StringUtils.isNotBlank(parameter.getName()))
                .collect(Collectors.toMap(Parameter::getName, parameter -> {
                    String style = Optional.ofNullable(parameter.getStyle())
                            .map(Parameter.StyleEnum::toString)
                            .orElse(QueryParameterSerialization.FORM);
                    boolean explode = Optional.ofNullable(parameter.getExplode())
                            .orElse(QueryParameterSerialization.FORM.equals(style));
                    return new QueryParameterSerialization(style, explode);
                }, (_, replacement) -> replacement));
    }

    /**
     * In order to increase re-usability we will create a synthetic Schema object that will resemble the Schemas used by POST requests.
     * This will allow us to use the same code to fuzz the requests.
     * We will also do another "hack" so that required Parameters are also marked as required in their corresponding schema
     * <p>
     * Parameters supplied via the `urlParams` argument are not fuzzed.
     *
     * @param operationParameters the parameters defined in the OpenAPI contract
     * @return a Schema associated with the GET request which resembles the model for POST
     */
    private Schema<?> createSyntheticSchemaForGet(List<Parameter> operationParameters, boolean bodyMethod) {
        Schema<?> syntheticSchema = CatsModelUtils.newObjectSchema();
        syntheticSchema.setProperties(new LinkedHashMap<>());
        List<String> required = new ArrayList<>();

        List<Parameter> resolvedParams = this.getResolvedParameters(operationParameters);
        resolvedParams.stream()
                .filter(p -> "path".equalsIgnoreCase(p.getIn()))
                .forEach(p -> addSyntheticParameter(syntheticSchema, required, p, bodyMethod));
        resolvedParams.stream()
                .filter(p -> !"path".equalsIgnoreCase(p.getIn()))
                .forEach(p -> addSyntheticParameter(syntheticSchema, required, p, bodyMethod));
        syntheticSchema.setRequired(required);
        return syntheticSchema;
    }

    private void addSyntheticParameter(Schema<?> syntheticSchema, List<String> required, Parameter parameter, boolean bodyMethod) {
        if (!isFuzzableGetParameter(parameter)) {
            return;
        }
        Schema<?> schemaCopy = buildParameterSchemaCopy(parameter);
        if (bodyMethod && "query".equalsIgnoreCase(parameter.getIn())
                && !Boolean.TRUE.equals(parameter.getRequired())
                && schemaCopy.getDefault() == null && schemaCopy.getExample() == null) {
            return;
        }
        if (isAlreadyAdded(syntheticSchema, schemaCopy)) {
            return;
        }
        // only a path parameter can still use the name at this point
        String propertyKey = "query".equalsIgnoreCase(parameter.getIn()) && syntheticSchema.getProperties().containsKey(parameter.getName())
                ? QueryParamAliases.allocate(parameter.getName(), syntheticSchema.getProperties().keySet()) : parameter.getName();
        syntheticSchema.addProperty(propertyKey, schemaCopy);
        if (Boolean.TRUE.equals(parameter.getRequired())) {
            required.add(propertyKey);
        }
    }

    /**
     * Contracts can declare the same parameter twice, in which case the first declaration is used.
     */
    private static boolean isAlreadyAdded(Schema<?> syntheticSchema, Schema<?> parameterSchema) {
        return syntheticSchema.getProperties().values().stream()
                .anyMatch(existing -> parameterSchema.getName().equals(existing.getName()));
    }

    private boolean isFuzzableGetParameter(Parameter parameter) {
        boolean isPathOrQuery = "path".equalsIgnoreCase(parameter.getIn()) || "query".equalsIgnoreCase(parameter.getIn());
        return isPathOrQuery && StringUtils.isNotBlank(parameter.getName()) && filesArguments.isNotUrlParam(parameter.getName());
    }

    private Schema<?> buildParameterSchemaCopy(Parameter parameter) {
        Schema<?> originalSchema = Optional.ofNullable(parameter.getSchema()).orElseGet(() -> fallbackParameterSchema(parameter));
        Schema<?> schemaCopy = isUntypedEmptyParameterSchema(originalSchema)
                ? copyUntypedParameterAsString(originalSchema)
                : CatsModelUtils.copySchema(originalSchema);
        if (schemaCopy.get$ref() != null && globalContext.getSchemaFromReference(schemaCopy.get$ref()) == null) {
            globalContext.recordError("Parameter schema %s is not declared; falling back to string".formatted(schemaCopy.get$ref()));
            schemaCopy.set$ref(null);
            schemaCopy.setType("string");
        }
        schemaCopy.setName(parameter.getName() + "|" + parameter.getIn());
        if (schemaCopy.getExample() == null) {
            schemaCopy.setExample(getParameterExample(parameter));
        }
        if (StringUtils.isBlank(schemaCopy.getDescription()) && StringUtils.isNotBlank(parameter.getDescription())) {
            schemaCopy.setDescription(parameter.getDescription());
        }
        return schemaCopy;
    }

    /**
     * Gets the {@code example} of a parameter, or its first named example which is valid.
     */
    private Object getParameterExample(Parameter parameter) {
        if (parameter.getExample() != null || parameter.getExamples() == null) {
            return parameter.getExample();
        }
        ExampleValueValidator validator = ExampleValueValidator.strict(globalContext.getSchemaMap(), globalContext::getSchemaFromReference);
        return parameter.getExamples().values().stream()
                .filter(Objects::nonNull)
                .map(example -> example.get$ref() != null ? resolveExampleReference(example.get$ref()) : example.getValue())
                .filter(Objects::nonNull)
                .filter(value -> parameter.getSchema() == null || validator.acceptsExample(Json.mapper().valueToTree(value), parameter.getSchema(), ExampleValueValidator.Direction.REQUEST))
                .findFirst()
                .orElse(null);
    }

    private static Schema<Object> copyUntypedParameterAsString(Schema<?> originalSchema) {
        Schema<Object> copy = new Schema<>();
        copy.setType("string");
        copy.setExample(originalSchema.getExample());
        copy.setDefault(originalSchema.getDefault());
        if (originalSchema.getEnum() != null) {
            copy.setEnum(new ArrayList<>(originalSchema.getEnum()));
        }
        return copy;
    }

    private static boolean isUntypedEmptyParameterSchema(Schema<?> schema) {
        return schema.get$ref() == null
                && schema.getType() == null
                && CatsUtil.isEmpty(schema.getTypes())
                && CatsUtil.isEmpty(schema.getProperties())
                && schema.getItems() == null
                && schema.getAdditionalProperties() == null
                && !CatsModelUtils.isComposedSchema(schema);
    }

    private static Schema<?> fallbackParameterSchema(Parameter parameter) {
        Schema<?> fallback = new Schema<>();
        if (parameter.getExtensions() != null && parameter.getExtensions().get("type") instanceof String extType) {
            fallback.setType(extType);
        } else {
            fallback.setType("string");
        }
        return fallback;
    }

    List<Parameter> getResolvedParameters(List<Parameter> operationParameters) {
        return Optional.ofNullable(operationParameters)
                .orElseGet(Collections::emptyList)
                .stream()
                .map(parameter -> {
                    if (parameter.get$ref() != null) {
                        Parameter param = (Parameter) globalContext.getObjectFromPathsReference(parameter.get$ref());
                        if (param == null) {
                            globalContext.recordError("Parameter definition for %s could not be resolved. It's either missing or is incorrect".formatted(parameter.get$ref()));
                        }
                        return param;
                    }
                    return parameter;
                })
                .filter(Objects::nonNull)
                .toList();
    }

    private static final int MAX_VENDOR_JSON_MEDIA_TYPES = 4;

    private List<FuzzingData> getFuzzDataForPost(String path, PathItem item, Operation operation, OpenAPI openAPI) {
        return this.getFuzzDataForBodyOrParamMethod(path, item, operation, HttpMethod.POST, openAPI);
    }

    private List<FuzzingData> getFuzzDataForPut(String path, PathItem item, Operation operation, OpenAPI openAPI) {
        return this.getFuzzDataForBodyOrParamMethod(path, item, operation, HttpMethod.PUT, openAPI);
    }

    private List<FuzzingData> getFuzzDataForPatch(String path, PathItem item, Operation operation, OpenAPI openAPI) {
        return this.getFuzzDataForBodyOrParamMethod(path, item, operation, HttpMethod.PATCH, openAPI);
    }

    private List<FuzzingData> getFuzzDataForBodyOrParamMethod(String path, PathItem item, Operation operation, HttpMethod method, OpenAPI openAPI) {
        if (resolveRequestBody(operation, openAPI) == null && hasFuzzableUrlParameters(item, operation)) {
            return getFuzzDataForNonBodyMethods(path, item, operation, openAPI, method);
        }
        return this.getFuzzDataForHttpMethod(path, item, operation, method, openAPI);
    }

    private boolean hasFuzzableUrlParameters(PathItem item, Operation operation) {
        return this.getResolvedParameters(mergeParameters(item, operation)).stream()
                .anyMatch(this::isFuzzableGetParameter);
    }

    private List<FuzzingData> getFuzzingDataForDelete(String path, PathItem item, Operation operation, OpenAPI openAPI) {
        if (hasDeclaredRequestBody(operation, openAPI)) {
            return this.getFuzzDataForHttpMethod(path, item, operation, HttpMethod.DELETE, openAPI);
        }
        return getFuzzDataForNonBodyMethods(path, item, operation, openAPI, HttpMethod.DELETE);
    }

    private List<FuzzingData> getFuzzingDataForGet(String path, PathItem item, Operation operation, OpenAPI openAPI) {
        if (hasDeclaredRequestBody(operation, openAPI)) {
            return this.getFuzzDataForHttpMethod(path, item, operation, HttpMethod.GET, openAPI);
        }
        return getFuzzDataForNonBodyMethods(path, item, operation, openAPI, HttpMethod.GET);
    }

    private List<FuzzingData> getFuzzingDataForOptions(String path, PathItem item, Operation operation, OpenAPI openAPI) {
        if (hasDeclaredRequestBody(operation, openAPI)) {
            return this.getFuzzDataForHttpMethod(path, item, operation, HttpMethod.OPTIONS, openAPI);
        }
        return getFuzzDataForNonBodyMethods(path, item, operation, openAPI, HttpMethod.OPTIONS);
    }

    private boolean hasDeclaredRequestBody(Operation operation, OpenAPI openAPI) {
        RequestBody requestBody = resolveRequestBody(operation, openAPI);
        if (requestBody == null || requestBody.getContent() == null || requestBody.getContent().isEmpty()) {
            return false;
        }
        SelectedMediaType selected = this.getMediaType(operation, openAPI);
        return selected != null && isSupportedRequestContentType(selected.contentType())
                && selected.mediaType() != null && selected.mediaType().getSchema() != null;
    }

    private RequestBody resolveRequestBody(Operation operation, OpenAPI openAPI) {
        if (operation == null || operation.getRequestBody() == null) {
            return null;
        }
        RequestBody requestBody = operation.getRequestBody();
        String ref = requestBody.get$ref();
        if (ref == null) {
            return requestBody;
        }
        RequestBody resolved = openAPI != null && openAPI.getComponents() != null && openAPI.getComponents().getRequestBodies() != null
                ? openAPI.getComponents().getRequestBodies().get(CatsModelUtils.getSimpleRef(ref))
                : null;
        if (resolved == null && globalContext.getObjectFromPathsReference(ref) instanceof RequestBody fromPath) {
            resolved = fromPath;
        }
        if (resolved == null) {
            return requestBody;
        }
        if (resolved.get$ref() != null && globalContext.getObjectFromPathsReference(resolved.get$ref()) instanceof RequestBody fromPath) {
            return fromPath;
        }
        return resolved;
    }

    /**
     * The reason we get more than one {@code FuzzingData} objects is related to the usage of {@code anyOf, oneOf or allOf} elements inside the contract definition.
     * The method will compute all the possible combinations so that it covers all payload definitions.
     *
     * @param path      the current path
     * @param item      the current PathItem
     * @param operation the current OpenAPI Operation
     * @param method    the current HTTP method
     * @return a list  of FuzzingData used to Fuzz
     */
    private List<FuzzingData> getFuzzDataForHttpMethod(String path, PathItem item, Operation operation, HttpMethod method, OpenAPI openAPI) {
        globalContext.recordPathAndMethod(path, method);
        if (this.shouldSkipOperation(path, method, operation)) {
            return Collections.emptyList();
        }

        List<SelectedMediaType> supportedMediaTypes = this.selectSupportedMediaTypes(path, method, operation, openAPI);
        if (supportedMediaTypes.isEmpty()) {
            return Collections.emptyList();
        }

        List<FuzzingData> fuzzingDataList = new ArrayList<>();
        KeyValuePair<String, Schema<?>> paramsSchema = this.createSyntheticSchemaForGet(item, operation, true);
        //we need this in order to be able to generate path params if not supplied by the user
        GenerationResult paramsGeneration = this.getRequestPayloadsSamples(null, paramsSchema.getKey());
        String pathParamsExample = paramsGeneration.examplePayloads().getFirst();
        Map<String, Schema> parameterPropertyTypes = paramsGeneration.requestDataTypes();
        Set<String> queryParams = this.extractQueryParams(paramsSchema.getValue());
        Map<String, QueryParameterSerialization> queryParameterSerializations =
                this.extractQueryParameterSerializations(mergeParameters(item, operation));
        Map<String, String> queryParamAliases = withOptionalCollisions(path, this.extractQueryParamAliases(paramsSchema.getValue()), queryParameterSerializations.keySet());
        logger.debug("Query params for path {}, method {}: {}", path, method, queryParams);

        Map<String, List<String>> responses = this.getDocumentedResponseBodies(operation);
        Map<String, Map<String, Schema<?>>> responseSchemaDefinitions = this.getResponseSchemaDefinitions(operation);
        Map<String, List<String>> responsesContentTypes = this.getResponseContentTypes(operation);
        List<String> requestContentTypes = this.getRequestContentTypes(operation, openAPI);
        Map<String, Set<String>> responseHeaders = this.getResponseHeaders(operation);
        logger.debug("Request content types for path {}, method {}: {}", path, method, requestContentTypes);

        boolean requestBodyRequired = this.isRequestBodyRequired(operation, openAPI);
        boolean declaredRequestBody = this.hasDeclaredRequestBody(operation, openAPI);
        List<FieldCorrelationRule> correlationRules = loadConfiguredCorrelationRules();

        for (SelectedMediaType selectedMediaType : supportedMediaTypes) {
            MediaType mediaType = selectedMediaType.mediaType();
            List<String> reqSchemaNames = this.getCurrentRequestSchemaName(mediaType);
            logger.debug("Request schema names identified for path {}, method {}: {}", path, method, reqSchemaNames);
            Set<Object> examples = this.extractExamples(mediaType);
            for (String reqSchemaName : reqSchemaNames) {
                GenerationResult generationResult = this.getRequestPayloadsSamples(mediaType, reqSchemaName);
                Schema<?> requestSchema = resolveRequestSchema(mediaType, reqSchemaName);
                fuzzingDataList.addAll(generationResult.generatedPayloads().stream()
                        .map(generatedPayload -> FuzzingData.builder()
                                .method(method).path(path)
                                .contractPath(path)
                                .headers(this.extractHeaders(item, operation))
                                .cookies(this.extractCookies(item, operation))
                                .payload(generatedPayload.payload())
                                .allRequiredFields(mergeCorrelationRequiredFields(
                                        path, method, generatedPayload.payload(), generatedPayload.requiredFields(), correlationRules))
                                .responseCodes(operation.getResponses().keySet())
                                .reqSchema(requestSchema)
                                .requestBodySchema(mediaType.getSchema())
                                .pathItem(item).responseContentTypes(responsesContentTypes)
                                .requestContentTypes(requestContentTypes)
                                .selectedRequestContentType(selectedMediaType.contentType())
                                .isRequestBodyRequired(requestBodyRequired)
                                .hasRequestBody(declaredRequestBody)
                                .schemaMap(globalContext.getSchemaMap())
                                .responses(responses)
                                .responseSchemaDefinitions(responseSchemaDefinitions)
                                .requestPropertyTypes(buildRequestPropertyTypes(selectedMediaType, generatedPayload, generationResult))
                                .parameterPropertyTypes(parameterPropertyTypes)
                                .openApi(openAPI)
                                .tags(operation.getTags())
                                .reqSchemaName(reqSchemaName)
                                .examples(examples)
                                .selfReferenceDepth(processingArguments.getSelfReferenceDepth())
                                .limitNumberOfFields(processingArguments.getLimitNumberOfFields())
                                .includeFieldTypes(filterArguments.getFieldTypes())
                                .skipFieldTypes(filterArguments.getSkipFieldTypes())
                                .includeFieldFormats(filterArguments.getFieldFormats())
                                .skipFieldFormats(filterArguments.getSkipFieldFormats())
                                .skippedFieldsForAllFuzzers(filterArguments.getSkipFieldsToBeSkippedForAllFuzzers())
                                .skippedFuzzersForPath(fuzzersToSkipForOperation(item, operation, method, path))
                                .responseHeaders(responseHeaders)
                                .pathParamsPayload(pathParamsExample)
                                .queryParams(queryParams)
                                .queryParamAliases(queryParamAliases)
                                .queryParameterSerializations(queryParameterSerializations)
                                .build()).toList());
            }
        }

        return List.copyOf(fuzzingDataList);
    }

    private boolean shouldSkipOperation(String path, HttpMethod method, Operation operation) {
        if (this.isDeprecated(operation)) {
            logger.info("Operation {} {} is deprecated and --skipDeprecatedOperations is on", path, method);
            return true;
        }
        if (this.isNotIncludedTag(operation)) {
            logger.info("Operation {} {} will be skipped as tag is not included", path, method);
            return true;
        }
        if (this.isNotIncludedOperationId(operation)) {
            logger.info("Operation {} {} will be skipped as operationId [{}] is not included", path, method, operation.getOperationId());
            return true;
        }
        return false;
    }

    private List<SelectedMediaType> selectSupportedMediaTypes(String path, HttpMethod method, Operation operation, OpenAPI openAPI) {
        List<SelectedMediaType> selectedMediaTypes = this.getMediaTypes(operation, openAPI);
        if (selectedMediaTypes.isEmpty()) {
            logger.warn("No supported request content type found for path {}, method {}. Supported payload formats are JSON, form, multipart, XML, plain text, NDJSON and binary", path, method);
            return Collections.emptyList();
        }
        List<SelectedMediaType> supportedMediaTypes = selectedMediaTypes.stream()
                .filter(smt -> isSupportedRequestContentType(smt.contentType()))
                .toList();
        if (supportedMediaTypes.isEmpty()) {
            logger.warn("Request content type {} is not supported for path {}, method {}. Supported payload formats are JSON, form, multipart, XML, plain text, NDJSON and binary",
                    selectedMediaTypes.getFirst().contentType(), path, method);
        }
        return supportedMediaTypes;
    }

    private Map<String, Schema> buildRequestPropertyTypes(SelectedMediaType selectedMediaType, GeneratedPayload generatedPayload, GenerationResult generationResult) {
        Map<String, Schema> baseTypes = generatedPayload.propertyTypes().isEmpty()
                ? generationResult.requestDataTypes()
                : generatedPayload.propertyTypes();
        Map<String, Schema> requestPropertyTypes = new LinkedHashMap<>(baseTypes);
        MediaType mediaType = selectedMediaType.mediaType();
        if (PayloadFormat.from(selectedMediaType.contentType()) == PayloadFormat.TEXT && CatsModelUtils.isStringSchema(mediaType.getSchema())) {
            requestPropertyTypes.put("$", mediaType.getSchema());
        }
        return requestPropertyTypes;
    }

    private Schema<?> resolveRequestSchema(MediaType mediaType, String reqSchemaName) {
        if (mediaType instanceof NoMediaType) {
            return NoMediaType.EMPTY_BODY_SCHEMA;
        }
        return Optional.ofNullable(globalContext.getSchemaFromReference(reqSchemaName)).orElseGet(Schema::new);
    }

    private boolean isRequestBodyRequired(Operation operation, OpenAPI openAPI) {
        RequestBody requestBody = resolveRequestBody(operation, openAPI);
        return requestBody != null && Boolean.TRUE.equals(requestBody.getRequired());
    }

    private boolean isDeprecated(Operation operation) {
        return operation.getDeprecated() != null && operation.getDeprecated() && filterArguments.isSkipDeprecated();
    }

    private boolean isNotIncludedTag(Operation operation) {
        boolean isNotIncluded = !filterArguments.getTags().isEmpty() &&
                (operation.getTags() == null || operation.getTags().stream().noneMatch(tag -> filterArguments.getTags().contains(tag)));

        boolean isSkipped = !filterArguments.getSkippedTags().isEmpty() && operation.getTags() != null &&
                operation.getTags()
                        .stream()
                        .anyMatch(tag -> filterArguments.getSkippedTags().contains(tag));

        return isNotIncluded || isSkipped;
    }

    private boolean isNotIncludedOperationId(Operation operation) {
        String operationId = operation.getOperationId();

        boolean isNotIncluded = !filterArguments.getOperationIds().isEmpty() &&
                (operationId == null || filterArguments.getOperationIds().stream()
                        .noneMatch(operationId::equalsIgnoreCase));

        boolean isSkipped = !filterArguments.getSkipOperationIds().isEmpty() && operationId != null &&
                filterArguments.getSkipOperationIds().stream()
                        .anyMatch(operationId::equalsIgnoreCase);

        return isNotIncluded || isSkipped;
    }

    /**
     * Parameters required to construct a synthetic {@link FuzzingData} template for an inferred undocumented path.
     */
    public record InferredPathRequest(String path, String sourcePath, HttpMethod method, PathItem pathItem, OpenAPI openAPI) {
    }

    /**
     * Builds a synthetic {@link FuzzingData} for an inferred undocumented path without recording it in
     * {@link CatsGlobalContext} or applying tag/operationId filters.
     *
     * @param request inferred path specification carrying inherited path/header parameters
     * @return synthetic {@link FuzzingData} ready for Wave 5 discovery and follow-up fuzzing
     */
    public FuzzingData forInferredPath(InferredPathRequest request) {
        Operation operation = new Operation().responses(new io.swagger.v3.oas.models.responses.ApiResponses());
        boolean bodyMethod = HttpMethod.requiresBody(request.method());
        KeyValuePair<String, Schema<?>> syntheticSchema = createSyntheticSchemaForGet(request.pathItem(), operation, false);
        GenerationResult generationResult = this.getRequestPayloadsSamples(null, syntheticSchema.getKey());
        String pathParamsJson = generationResult.generatedPayloads().isEmpty()
                ? "{}" : generationResult.generatedPayloads().getFirst().payload();
        String payload = bodyMethod ? "{}" : pathParamsJson;
        List<String> contentTypes = this.getRequestContentTypes(operation, request.openAPI());

        return FuzzingData.builder()
                .method(request.method())
                .path(request.path())
                .contractPath(request.path())
                .sourceContractPath(request.sourcePath())
                .inferredPath(true)
                .headers(this.extractHeaders(request.pathItem(), operation))
                .cookies(this.extractCookies(request.pathItem(), operation))
                .payload(payload)
                .pathParamsPayload(pathParamsJson)
                .allRequiredFields(Collections.emptyList())
                .responseCodes(Collections.emptySet())
                .reqSchema(syntheticSchema.getValue())
                .pathItem(request.pathItem())
                .schemaMap(globalContext.getSchemaMap())
                .responses(Collections.emptyMap())
                .responseSchemaDefinitions(Collections.emptyMap())
                .responseContentTypes(Collections.emptyMap())
                .requestPropertyTypes(generationResult.requestDataTypes())
                .parameterPropertyTypes(generationResult.requestDataTypes())
                .requestContentTypes(contentTypes)
                .selectedRequestContentType(contentTypes.isEmpty() ? "application/json" : contentTypes.getFirst())
                .hasRequestBody(bodyMethod)
                .queryParams(Collections.emptySet())
                .queryParameterSerializations(Collections.emptyMap())
                .openApi(request.openAPI())
                .tags(Collections.emptyList())
                .reqSchemaName(syntheticSchema.getKey())
                .selfReferenceDepth(processingArguments.getSelfReferenceDepth())
                .limitNumberOfFields(processingArguments.getLimitNumberOfFields())
                .includeFieldTypes(filterArguments.getFieldTypes())
                .skipFieldTypes(filterArguments.getSkipFieldTypes())
                .includeFieldFormats(filterArguments.getFieldFormats())
                .skipFieldFormats(filterArguments.getSkipFieldFormats())
                .skippedFieldsForAllFuzzers(filterArguments.getSkipFieldsToBeSkippedForAllFuzzers())
                .skippedFuzzersForPath(filterArguments.getFuzzersToSkipForOperation(request.method(), request.path()))
                .responseHeaders(Collections.emptyMap())
                .build();
    }

    /**
     * A similar FuzzingData object will be created for GET or DELETE requests. The "payload" will be a JSON with all the query or path params.
     * In order to achieve this a synthetic object is created that will act as a root object holding all the query or path params as child schemas.
     * The method returns a list of FuzzingData as you might have oneOf operations which will create multiple payloads.
     *
     * @param path      the current path
     * @param item      the current path item
     * @param openAPI   the full OpenAPI object
     * @param operation the OpenApi operation
     * @return a list of FuzzingData objects
     */
    private List<FuzzingData> getFuzzDataForNonBodyMethods(String path, PathItem item, Operation operation, OpenAPI openAPI, HttpMethod method) {
        globalContext.recordPathAndMethod(path, method);
        if (this.isDeprecated(operation)) {
            logger.info("Operation {} {} is deprecated and --skipDeprecatedOperations is on; skipping", path, method);
            return Collections.emptyList();
        }
        if (this.isNotIncludedTag(operation)) {
            logger.info("Operation {} {} will be skipped as tag is not included", path, method);
            return Collections.emptyList();
        }
        if (this.isNotIncludedOperationId(operation)) {
            logger.info("Operation {} {} will be skipped as operationId [{}] is not included", path, method, operation.getOperationId());
            return Collections.emptyList();
        }

        KeyValuePair<String, Schema<?>> syntheticSchema = createSyntheticSchemaForGet(item, operation);
        Set<String> queryParams = this.extractQueryParams(syntheticSchema.getValue());
        Map<String, String> queryParamAliases = this.extractQueryParamAliases(syntheticSchema.getValue());
        Map<String, QueryParameterSerialization> queryParameterSerializations =
                this.extractQueryParameterSerializations(mergeParameters(item, operation));
        logger.debug("Query params for path {}, method {}: {}", path, method, queryParams);

        GenerationResult generationResult = this.getRequestPayloadsSamples(null, syntheticSchema.getKey());
        Map<String, List<String>> responsesContentTypes = this.getResponseContentTypes(operation);
        Map<String, List<String>> responses = this.getDocumentedResponseBodies(operation);
        Map<String, Map<String, Schema<?>>> responseSchemaDefinitions = this.getResponseSchemaDefinitions(operation);
        List<String> requestContentTypes = this.getRequestContentTypes(operation, openAPI);
        Map<String, Set<String>> responseHeaders = this.getResponseHeaders(operation);

        logger.debug("Request content types for path {}, method {}: {}", path, method, requestContentTypes);

        List<FieldCorrelationRule> correlationRules = loadConfiguredCorrelationRules();
        return generationResult.generatedPayloads().stream()
                .map(generatedPayload -> FuzzingData.builder()
                        .method(method).path(path)
                        .contractPath(path)
                        .headers(this.extractHeaders(item, operation))
                        .cookies(this.extractCookies(item, operation))
                        .payload(generatedPayload.payload())
                        .allRequiredFields(mergeCorrelationRequiredFields(
                                path, method, generatedPayload.payload(), generatedPayload.requiredFields(), correlationRules))
                        .responseCodes(operation.getResponses().keySet())
                        .reqSchema(syntheticSchema.getValue())
                        .pathItem(item)
                        .schemaMap(globalContext.getSchemaMap())
                        .responses(responses)
                        .responseSchemaDefinitions(responseSchemaDefinitions)
                        .responseContentTypes(responsesContentTypes)
                        .requestPropertyTypes(generationResult.requestDataTypes())
                        .requestContentTypes(requestContentTypes)
                        .hasRequestBody(false)
                        .queryParams(queryParams)
                        .queryParamAliases(queryParamAliases)
                        .queryParameterSerializations(queryParameterSerializations)
                        .openApi(openAPI)
                        .tags(operation.getTags())
                        .reqSchemaName(syntheticSchema.getKey())
                        .selfReferenceDepth(processingArguments.getSelfReferenceDepth())
                        .limitNumberOfFields(processingArguments.getLimitNumberOfFields())
                        .includeFieldTypes(filterArguments.getFieldTypes())
                        .skipFieldTypes(filterArguments.getSkipFieldTypes())
                        .includeFieldFormats(filterArguments.getFieldFormats())
                        .skipFieldFormats(filterArguments.getSkipFieldFormats())
                        .skippedFieldsForAllFuzzers(filterArguments.getSkipFieldsToBeSkippedForAllFuzzers())
                        .skippedFuzzersForPath(fuzzersToSkipForOperation(item, operation, method, path))
                        .responseHeaders(responseHeaders)
                        .build())
                .toList();
    }

    private List<FieldCorrelationRule> loadConfiguredCorrelationRules() {
        if (filesArguments == null) {
            return List.of();
        }
        return filesArguments.getConfiguredCorrelations();
    }

    List<String> mergeCorrelationRequiredFields(String path, HttpMethod method, String payload,
                                                List<String> baseRequiredFields,
                                                List<FieldCorrelationRule> correlationRules) {
        if (correlationRules == null || correlationRules.isEmpty()) {
            return baseRequiredFields;
        }
        String effectivePayload = applyRefDataForCorrelationAnalysis(path, method, payload);
        Set<String> extra = FieldCorrelationEvaluator.collectRequiredFieldsFromCorrelations(path, method, effectivePayload, correlationRules);
        if (extra.isEmpty()) {
            return baseRequiredFields;
        }
        Set<String> merged = new LinkedHashSet<>(Optional.ofNullable(baseRequiredFields).orElse(List.of()));
        merged.addAll(extra);
        return new ArrayList<>(merged);
    }

    private String applyRefDataForCorrelationAnalysis(String path, HttpMethod method, String payload) {
        if (StringUtils.isBlank(payload) || !JsonUtils.isValidJson(payload)) {
            return payload;
        }
        Map<String, Object> refData = FilesArguments.resolveRefData(filesArguments, path, method);
        if (refData.isEmpty()) {
            return payload;
        }
        String current = payload;
        for (Map.Entry<String, Object> entry : refData.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.matches(CatsDSLWords.ADDITIONAL_PROPERTIES)) {
                continue;
            }
            if (ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(entry.getValue()))) {
                current = JsonUtils.isFieldInJson(current, key) ? JsonUtils.deleteNode(current, key) : current;
            } else if (JsonUtils.isFieldInJson(current, key)) {
                current = CatsUtil.justReplaceField(current, key, entry.getValue()).json();
            }
        }
        return current;
    }

    private List<String> fuzzersToSkipForOperation(PathItem item, Operation operation, HttpMethod method, String path) {
        return Stream.concat(
                        filterArguments.getFuzzersToSkipForOperationExtensions(mergeExtensions(item, operation)).stream(),
                        filterArguments.getFuzzersToSkipForOperation(method, path).stream())
                .distinct()
                .toList();
    }

    private static Map<String, Object> mergeExtensions(PathItem item, Operation operation) {
        Map<String, Object> pathExt = item != null && item.getExtensions() != null ? item.getExtensions() : Collections.emptyMap();
        Map<String, Object> opExt = operation != null && operation.getExtensions() != null ? operation.getExtensions() : Collections.emptyMap();
        if (pathExt.isEmpty()) {
            return opExt;
        }
        if (opExt.isEmpty()) {
            return pathExt;
        }
        Map<String, Object> merged = new LinkedHashMap<>(pathExt);
        merged.putAll(opExt);
        return merged;
    }

    private KeyValuePair<String, Schema<?>> createSyntheticSchemaForGet(PathItem pathItem, Operation operation) {
        return createSyntheticSchemaForGet(pathItem, operation, false);
    }

    private KeyValuePair<String, Schema<?>> createSyntheticSchemaForGet(PathItem pathItem, Operation operation, boolean bodyMethod) {
        List<Parameter> mergedParameters = mergeParameters(pathItem, operation);
        Schema<?> syntheticSchema = this.createSyntheticSchemaForGet(mergedParameters, bodyMethod);
        String synthKey = SYNTH_SCHEMA_NAME + (operation.getOperationId() != null
                ? operation.getOperationId()
                : Integer.toUnsignedString(System.identityHashCode(operation)));
        globalContext.getSchemaMap().put(synthKey, syntheticSchema);

        return new KeyValuePair<>(synthKey, syntheticSchema);
    }

    /**
     * Merges path-level parameters with operation-level parameters.
     * Per the OpenAPI specification, parameters defined at the path item level are inherited by all operations
     * on that path, unless overridden at the operation level. A parameter is considered overridden when
     * the operation defines a parameter with the same {@code name} and {@code in} values.
     *
     * @param pathItem  the current PathItem which may contain path-level parameters
     * @param operation the current Operation which may contain operation-level parameters
     * @return a merged list of parameters with operation-level parameters taking precedence
     */
    List<Parameter> mergeParameters(PathItem pathItem, Operation operation) {
        List<Parameter> operationParams = Optional.ofNullable(operation.getParameters()).orElse(Collections.emptyList());
        List<Parameter> pathParams = Optional.ofNullable(pathItem.getParameters()).orElse(Collections.emptyList());

        if (pathParams.isEmpty()) {
            return operationParams;
        }

        Set<String> operationParamKeys = operationParams.stream()
                .map(this::parameterKey)
                .collect(Collectors.toSet());

        List<Parameter> merged = new ArrayList<>(operationParams);
        for (Parameter pathParam : pathParams) {
            if (!operationParamKeys.contains(parameterKey(pathParam))) {
                merged.add(pathParam);
            }
        }
        return merged;
    }

    private String parameterKey(Parameter parameter) {
        if (parameter.get$ref() != null) {
            Parameter resolved = (Parameter) globalContext.getObjectFromPathsReference(parameter.get$ref());
            if (resolved != null) {
                return (resolved.getName() + "|" + resolved.getIn()).toLowerCase(Locale.ROOT);
            }
            return parameter.get$ref().toLowerCase(Locale.ROOT);
        }
        return (parameter.getName() + "|" + parameter.getIn()).toLowerCase(Locale.ROOT);
    }

    Set<Object> extractExamples(MediaType mediaType) {
        Set<Object> examples = new HashSet<>();
        if (mediaType == null) {
            return examples;
        }
        Object directExample = resolveDirectExampleRef(mediaType.getExample());
        examples.add(Optional.ofNullable(directExample).orElse(""));
        if (mediaType.getExamples() != null) {
            examples.addAll(mediaType.getExamples().values()
                    .stream()
                    .map(Example::getValue)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet()));

            examples.addAll(mediaType.getExamples().values()
                    .stream()
                    .filter(example -> example.get$ref() != null)
                    .map(example -> resolveExampleReference(example.get$ref()))
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet()));
        }
        examples.remove("");
        return examples;
    }

    private Object resolveDirectExampleRef(Object rawExample) {
        if (rawExample == null) {
            return null;
        }
        String ref = extractExampleRef(rawExample);
        if (ref == null) {
            return rawExample;
        }
        Object resolved = resolveExampleReference(ref);
        return resolved != null ? resolved : rawExample;
    }

    private static String extractExampleRef(Object rawExample) {
        if (rawExample instanceof Map<?, ?> map && map.size() == 1 && map.get("$ref") instanceof String ref) {
            return ref;
        }
        if (rawExample instanceof ObjectNode node && node.size() == 1 && node.has("$ref")) {
            return node.get("$ref").asText(null);
        }
        return null;
    }

    private Object resolveExampleReference(String ref) {
        if (StringUtils.isBlank(ref)) {
            return null;
        }
        String normalizedRef = ref.endsWith("/value") && ref.startsWith("#/components/examples/")
                ? ref.substring(0, ref.length() - "/value".length())
                : ref;
        Example exampleFromSchemaMap = globalContext.getExampleMap().get(CatsModelUtils.getSimpleRef(normalizedRef));
        if (exampleFromSchemaMap != null) {
            return exampleFromSchemaMap.getValue();
        }

        String nestedExample = resolveNestedExampleValue(normalizedRef);
        if (nestedExample != null) {
            return nestedExample;
        }

        Object resolved = globalContext.getObjectFromPathsReference(normalizedRef);
        return resolved instanceof Example example ? example.getValue() : resolved;
    }

    private String resolveNestedExampleValue(String ref) {
        if (!ref.contains("/value/")) {
            return null;
        }
        String[] exampleKeys = ref.replace("#/components/examples/", "")
                .replace("value/", "")
                .split("/", -1);
        if (exampleKeys.length < 2) {
            return null;
        }
        Example parent = globalContext.getExampleMap().get(exampleKeys[0]);
        if (parent != null && parent.getValue() instanceof ObjectNode obj && obj.has(exampleKeys[1])
                && obj.get(exampleKeys[1]).has("value")) {
            return obj.get(exampleKeys[1]).get("value").toString();
        }
        return null;
    }


    /**
     * We get the definition name for each request type. This also includes cases when we have AnyOf or OneOf schemas.
     *
     * @param mediaType the media type extracted from the Operation
     * @return a list of request scheme names from the current media type
     */
    private List<String> getCurrentRequestSchemaName(MediaType mediaType) {
        if (mediaType instanceof NoMediaType) {
            return List.of(NoMediaType.EMPTY_BODY);
        }
        List<String> reqSchemas = new ArrayList<>();
        Schema<?> schema = mediaType.getSchema();
        if (schema != null) {
            String currentRequestSchema = requestSchemaRef(schema);
            if (currentRequestSchema != null) {
                reqSchemas.add(CatsModelUtils.getSimpleRef(currentRequestSchema));
            } else if ((CatsModelUtils.hasOneOf(schema) || CatsModelUtils.hasAnyOf(schema)) && !OpenAPIModelGeneratorV2.requiresWholeStringChoice(schema)) {
                addComposedSchemaNames(schema, reqSchemas);
            } else {
                reqSchemas.add(calculateSchemaRef(schema));
            }
        }
        return reqSchemas;
    }

    private static String requestSchemaRef(Schema<?> schema) {
        String ref = schema.get$ref();
        if (ref == null && CatsModelUtils.isArraySchema(schema)) {
            Schema<?> items = schema.getItems();
            ref = items != null ? items.get$ref() : null;
        }
        return ref;
    }

    private void addComposedSchemaNames(Schema<?> composedSchema, List<String> reqSchemas) {
        if (composedSchema.getAnyOf() != null) {
            composedSchema.getAnyOf().forEach(innerSchema -> reqSchemas.add(calculateSchemaRef(innerSchema)));
        }
        if (composedSchema.getOneOf() != null) {
            composedSchema.getOneOf().forEach(innerSchema -> reqSchemas.add(calculateSchemaRef(innerSchema)));
        }
    }

    private String calculateSchemaRef(Schema innerSchema) {
        if (innerSchema.get$ref() == null) {
            String refForSchema = SYNTH_SCHEMA_NAME + CatsRandom.alphabetic(5);
            globalContext.putSchemaReference(refForSchema, innerSchema);
            return refForSchema;
        }
        return CatsModelUtils.getSimpleRef(innerSchema.get$ref());
    }

    private List<SelectedMediaType> getMediaTypes(Operation operation, OpenAPI openAPI) {
        RequestBody requestBody = resolveRequestBody(operation, openAPI);
        if (requestBody == null || requestBody.getContent() == null) {
            SelectedMediaType single = this.getMediaType(operation, openAPI);
            return single == null ? List.of() : List.of(single);
        }
        Content content = requestBody.getContent();
        if (!processingArguments.isCustomContentTypeSupplied()) {
            List<SelectedMediaType> jsonMediaTypes = content.entrySet().stream()
                    .filter(entry -> ContentTypeUtils.matchesContentType(entry.getKey(), JsonUtils.JSON_WILDCARD))
                    .limit(MAX_VENDOR_JSON_MEDIA_TYPES)
                    .map(entry -> new SelectedMediaType(entry.getKey(), entry.getValue()))
                    .toList();
            if (!jsonMediaTypes.isEmpty()) {
                return jsonMediaTypes;
            }
        }
        SelectedMediaType single = this.getMediaType(operation, openAPI);
        return single == null ? List.of() : List.of(single);
    }

    private SelectedMediaType getMediaType(Operation operation, OpenAPI openAPI) {
        RequestBody requestBody = resolveRequestBody(operation, openAPI);
        if (requestBody == null) {
            return new SelectedMediaType(noBodyRequestContentType(operation), new NoMediaType());
        }
        Content content = requestBody.getContent();
        if (content == null) {
            return new SelectedMediaType(defaultRequestContentType(), new NoMediaType());
        }
        for (String contentType : processingArguments.getContentType()) {
            Optional<Map.Entry<String, MediaType>> selected = content.entrySet().stream()
                    .filter(entry -> ContentTypeUtils.matchesContentType(entry.getKey(), contentType))
                    .findFirst();
            if (selected.isPresent()) {
                return new SelectedMediaType(selected.get().getKey(), selected.get().getValue());
            }
        }
        MediaType wildcard = content.get("*/*");
        if (wildcard != null) {
            return new SelectedMediaType(defaultRequestContentType(), wildcard);
        }
        MediaType blankMediaType = content.get("");
        if (blankMediaType != null) {
            return new SelectedMediaType(defaultRequestContentType(), blankMediaType);
        }
        if (!processingArguments.isCustomContentTypeSupplied()
                && processingArguments.getContentType() != null
                && processingArguments.getContentType().size() > 1) {
            MediaType multipart = content.get("multipart/form-data");
            if (multipart != null) {
                return new SelectedMediaType("multipart/form-data", multipart);
            }
        }
        return null;
    }

    private String defaultRequestContentType() {
        return Optional.ofNullable(processingArguments.getDefaultContentType()).orElse("application/json");
    }

    private String noBodyRequestContentType(Operation operation) {
        if (!processingArguments.isCustomContentTypeSupplied()
                && "application/json".equalsIgnoreCase(defaultRequestContentType())
                && operation != null
                && operation.getParameters() != null
                && operation.getParameters().stream().anyMatch(p -> p != null && "query".equalsIgnoreCase(p.getIn()))) {
            return "application/x-www-form-urlencoded";
        }
        return defaultRequestContentType();
    }

    private boolean isSupportedRequestContentType(String contentType) {
        return PayloadFormat.from(contentType) != PayloadFormat.UNKNOWN;
    }

    static boolean hasContent(Operation operation) {
        return operation.getRequestBody() != null && operation.getRequestBody().getContent() != null;
    }

    private GenerationResult getRequestPayloadsSamples(MediaType mediaType, String reqSchemaName) {
        if (mediaType instanceof NoMediaType) {
            return new GenerationResult(List.of(new GeneratedPayload("{}", List.of())), Map.of());
        }
        OpenAPIModelGeneratorV2 generator = new OpenAPIModelGeneratorV2(globalContext, validDataFormat, processingArguments.examplesFlags(),
                processingArguments.getSelfReferenceDepth(), processingArguments.isUseDefaults(), REQUEST_ARRAY_SIZE,
                processingArguments.getDiscriminatorCasing()).withMaxExamples(processingArguments.getLimitXxxOfCombinations());

        /* Event though the media type might have an example set, we still generate samples in order to properly map each field with its corresponding data type*/
        GenerationResult generated = this.generateRequestSamples(reqSchemaName, generator);
        List<GeneratedPayload> result = generated.generatedPayloads();
        if (mediaType != null && CatsModelUtils.isArraySchema(mediaType.getSchema())) {
            result = result.stream()
                    .map(generatedPayload -> wrapTopLevelArrayPayload(mediaType.getSchema(), generatedPayload))
                    .toList();
        }

        if (mediaType != null && processingArguments.isUseRequestBodyExamples()) {
            List<GeneratedPayload> examples = prepareValidRequestBodyExamples(
                    mediaType, reqSchemaName, generator, generated.requestDataTypes());
            if (!examples.isEmpty()) {
                result = new ArrayList<>(examples);
            }
        }

        result = mergeMediaTypeSiblingRequired(mediaType, result);
        return new GenerationResult(result, generated.requestDataTypes());
    }

    private static List<GeneratedPayload> mergeMediaTypeSiblingRequired(MediaType mediaType, List<GeneratedPayload> payloads) {
        if (mediaType == null || mediaType.getSchema() == null || CatsUtil.isEmpty(mediaType.getSchema().getRequired())) {
            return payloads;
        }
        List<String> siblingRequired = mediaType.getSchema().getRequired();
        return payloads.stream()
                .map(payload -> {
                    Set<String> merged = new LinkedHashSet<>(payload.requiredFields());
                    merged.addAll(siblingRequired);
                    return new GeneratedPayload(payload.payload(), List.copyOf(merged), payload.propertyTypes());
                })
                .toList();
    }

    private List<GeneratedPayload> prepareValidRequestBodyExamples(MediaType mediaType, String reqSchemaName,
                                                                   OpenAPIModelGeneratorV2 generator,
                                                                   Map<String, Schema> requestDataTypes) {
        Schema<?> rootSchema = resolveRequestBodyRootSchema(mediaType.getSchema(), reqSchemaName);
        return extractExamples(mediaType).stream()
                .map(example -> serializeAndCoerceRequestExample(example, rootSchema))
                .filter(Objects::nonNull)
                .map(json -> normalizeExampleDateFields(json, requestDataTypes))
                .map(json -> new GeneratedPayload(json, generator.getRequiredFields(reqSchemaName, json),
                        generator.resolvePropertyTypes(reqSchemaName, json, requestDataTypes)))
                .filter(candidate -> isCompatibleWithRootSchema(candidate.payload(), rootSchema, candidate.requiredFields(),
                        candidate.propertyTypes().isEmpty() ? requestDataTypes : candidate.propertyTypes()))
                .toList();
    }

    private Schema<?> resolveRequestBodyRootSchema(Schema<?> mediaSchema, String reqSchemaName) {
        if (mediaSchema != null && mediaSchema.get$ref() != null) {
            Schema<?> resolved = globalContext.getSchemaFromReference(mediaSchema.get$ref());
            if (resolved != null) {
                return resolved;
            }
        }
        if (mediaSchema != null && (CatsModelUtils.isArraySchema(mediaSchema) || CatsModelUtils.isObjectSchema(mediaSchema))) {
            return mediaSchema;
        }
        Schema<?> fromContext = globalContext.getSchemaFromReference(reqSchemaName);
        return fromContext != null ? fromContext : mediaSchema;
    }

    private static String serializeAndCoerceRequestExample(Object example, Schema<?> rootSchema) {
        if (example instanceof String str && (CatsModelUtils.isArraySchema(rootSchema) || CatsModelUtils.isObjectSchema(rootSchema))) {
            String trimmed = str.trim();
            if ((trimmed.startsWith("[") || trimmed.startsWith("{")) && JsonUtils.isValidJson(trimmed)) {
                return unwrapSingleArrayWrapperIfNeeded(trimmed, rootSchema);
            }
        }
        return unwrapSingleArrayWrapperIfNeeded(JsonUtils.serialize(example), rootSchema);
    }

    private static String unwrapSingleArrayWrapperIfNeeded(String json, Schema<?> rootSchema) {
        if (rootSchema == null || !CatsModelUtils.isArraySchema(rootSchema) || !JsonUtils.isValidJson(json)) {
            return json;
        }
        JsonElement element = JsonUtils.parseAsJsonElement(json);
        if (element.isJsonObject() && element.getAsJsonObject().size() == 1) {
            JsonElement soleValue = element.getAsJsonObject().entrySet().iterator().next().getValue();
            if (soleValue.isJsonArray()) {
                return JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(soleValue);
            }
        }
        return json;
    }

    private static String normalizeExampleDateFields(String json, Map<String, Schema> requestDataTypes) {
        if (requestDataTypes == null || requestDataTypes.isEmpty() || !JsonUtils.isValidJson(json)) {
            return json;
        }
        JsonElement root = JsonUtils.parseAsJsonElement(json);
        if (!root.isJsonObject()) {
            return json;
        }
        boolean modified = normalizeDateFieldsRecursive(root.getAsJsonObject(), "", requestDataTypes);
        return modified ? JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(root) : json;
    }

    private static boolean normalizeDateFieldsRecursive(JsonObject obj, String prefix,
                                                        Map<String, Schema> requestDataTypes) {
        boolean modified = false;
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            String path = prefix.isEmpty() ? entry.getKey() : prefix + "#" + entry.getKey();
            JsonElement val = entry.getValue();
            if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isString()) {
                modified |= normalizeDatePrimitive(obj, entry.getKey(), val.getAsString(), requestDataTypes.get(path));
            } else if (val.isJsonObject()) {
                modified |= normalizeDateFieldsRecursive(val.getAsJsonObject(), path, requestDataTypes);
            } else if (val.isJsonArray()) {
                modified |= normalizeDateFieldsInArray(val, path, requestDataTypes);
            }
        }
        return modified;
    }

    private static boolean normalizeDatePrimitive(JsonObject obj, String key, String text, Schema<?> propSchema) {
        if (propSchema == null || !CatsModelUtils.isDateSchema(propSchema)) {
            return false;
        }
        if (text.length() > 10 && text.charAt(10) == 'T' && ISO_DATE_PREFIX.matcher(text.substring(0, 10)).matches()) {
            obj.addProperty(key, text.substring(0, 10));
            return true;
        }
        return false;
    }

    private static boolean normalizeDateFieldsInArray(JsonElement arrayEl, String path,
                                                      Map<String, Schema> requestDataTypes) {
        boolean modified = false;
        for (JsonElement item : arrayEl.getAsJsonArray()) {
            if (item.isJsonObject()) {
                modified |= normalizeDateFieldsRecursive(item.getAsJsonObject(), path, requestDataTypes);
            }
        }
        return modified;
    }

    private boolean isCompatibleWithRootSchema(String json, Schema<?> rootSchema, List<String> requiredFields,
                                               Map<String, Schema> requestDataTypes) {
        if (rootSchema == null || StringUtils.isBlank(json)) {
            return true;
        }
        JsonNode node;
        try {
            node = Json.mapper().readTree(json);
        } catch (JsonProcessingException _) {
            return false;
        }
        if (node.isObject() && node.size() == 1 && node.has("$ref")) {
            return false;
        }
        if (node.isObject() && !CatsModelUtils.isComposedSchema(rootSchema)
                && !hasAllWritableTopLevelRequired(node, rootSchema, requiredFields, requestDataTypes)) {
            return false;
        }
        return ExampleValueValidator.strict(globalContext.getSchemaMap(), globalContext::getSchemaFromReference)
                .acceptsExample(node, rootSchema, ExampleValueValidator.Direction.REQUEST);
    }

    private boolean hasAllWritableTopLevelRequired(JsonNode obj, Schema<?> rootSchema, List<String> requiredFields,
                                                   Map<String, Schema> requestDataTypes) {
        if (requiredFields == null) {
            return true;
        }
        return requiredFields.stream()
                .filter(req -> req != null && !req.contains("#"))
                .filter(req -> !isReadOnlyProperty(rootSchema, req, requestDataTypes))
                .allMatch(obj::has);
    }

    private boolean isReadOnlyProperty(Schema<?> rootSchema, String propertyName, Map<String, Schema> requestDataTypes) {
        Schema<?> prop = rootSchema.getProperties() != null ? rootSchema.getProperties().get(propertyName) : null;
        if (prop == null && requestDataTypes != null) {
            prop = requestDataTypes.get(propertyName);
        }
        if (prop == null) {
            return false;
        }
        if (Boolean.TRUE.equals(prop.getReadOnly())) {
            return true;
        }
        Schema<?> resolved = prop.get$ref() != null ? globalContext.getSchemaFromReference(prop.get$ref()) : null;
        return resolved != null && Boolean.TRUE.equals(resolved.getReadOnly());
    }

    private static GeneratedPayload wrapTopLevelArrayPayload(Schema<?> arraySchema, GeneratedPayload generatedPayload) {
        if (JsonUtils.isJsonArray(generatedPayload.payload())) {
            return generatedPayload;
        }
        boolean singleElement = Boolean.TRUE.equals(arraySchema.getUniqueItems())
                || (arraySchema.getMaxItems() != null && arraySchema.getMaxItems() <= 1);
        String arrayPayload = singleElement
                ? "[" + generatedPayload.payload() + "]"
                : "[" + generatedPayload.payload() + "," + generatedPayload.payload() + "]";
        return new GeneratedPayload(arrayPayload, generatedPayload.requiredFields(), generatedPayload.propertyTypes());
    }

    private GenerationResult generateRequestSamples(String reqSchemaName, OpenAPIModelGeneratorV2 generator) {
        String onlySchemaName = CatsModelUtils.getSimpleRef(reqSchemaName);
        Schema<?> requestSchema = globalContext.getSchemaFromReference(reqSchemaName);
        if (processingArguments.isCachePayloads() && generatedRequestExamplesCache.containsKey(requestSchema)) {
            logger.debug("Example and required fields for schema name {} already generated, using cached value", onlySchemaName);
            return generatedRequestExamplesCache.get(requestSchema);
        }

        long t0 = System.currentTimeMillis();
        logger.debug("Starting to generate example and required fields for schema name {}", reqSchemaName);
        List<GeneratedPayload> examples = generator.generateWithMetadata(reqSchemaName);
        logger.debug("Finish generating example and required fields for schema name {}, took {}ms", reqSchemaName,
                System.currentTimeMillis() - t0);
        if (processingArguments.getLimitXxxOfCombinations() > 0 && examples.size() > processingArguments.getLimitXxxOfCombinations()) {
            examples = List.copyOf(examples.subList(0, processingArguments.getLimitXxxOfCombinations()));
        }

        GenerationResult result = new GenerationResult(examples, Collections.unmodifiableMap(new LinkedHashMap<>(generator.getRequestDataTypes())));
        if (processingArguments.isCachePayloads()) {
            generatedRequestExamplesCache.put(requestSchema, result);
        }
        return result;
    }

    private List<String> generateSample(String reqSchemaName, OpenAPIModelGeneratorV2 generator) {
        String onlySchemaName = CatsModelUtils.getSimpleRef(reqSchemaName);
        if (globalContext.isExampleAlreadyGenerated(onlySchemaName) && processingArguments.isCachePayloads()) {
            logger.debug("Example for schema name {} already generated, using cached value", onlySchemaName);
            return globalContext.getGeneratedExamplesCache().get(onlySchemaName);
        }

        long t0 = System.currentTimeMillis();
        logger.debug("Starting to generate example for schema name {}", reqSchemaName);
        List<String> examples = generator.generate(reqSchemaName);
        logger.debug("Finish generating example for schema name {}, took {}ms", reqSchemaName, (System.currentTimeMillis() - t0));

        if (processingArguments.getLimitXxxOfCombinations() > 0) {
            int maxCombinations = Math.min(processingArguments.getLimitXxxOfCombinations(), examples.size());
            examples = examples.stream()
                    .limit(maxCombinations)
                    .toList();
        }
        logger.debug("Cached example for schema name {}", onlySchemaName);
        globalContext.addGeneratedExample(onlySchemaName, examples);
        return examples;
    }

    private List<String> getRequestContentTypes(Operation operation, OpenAPI openAPI) {
        List<String> requests = new ArrayList<>();
        RequestBody requestBody = resolveRequestBody(operation, openAPI);
        if (requestBody != null) {
            Content defaultContent = buildDefaultContent();
            requests.addAll(declaredMediaTypes(Optional.ofNullable(requestBody.getContent()).orElse(defaultContent)));
        } else {
            requests.add(noBodyRequestContentType(operation));
        }
        return requests;
    }

    private static List<String> declaredMediaTypes(Content content) {
        return content.keySet().stream().map(ContentTypeUtils::withoutSpacesAroundSlash).toList();
    }

    private Content buildDefaultContent() {
        Content defaultContent = new Content();
        defaultContent.addMediaType(processingArguments.getDefaultContentType(), new MediaType().schema(new Schema<>()));
        return defaultContent;
    }

    private Map<String, Set<String>> getResponseHeaders(Operation operation) {
        Map<String, Set<String>> responses = new HashMap<>();
        for (String responseCode : operation.getResponses().keySet()) {
            ApiResponse apiResponse = operation.getResponses().get(responseCode);
            if (apiResponse.get$ref() != null) {
                Object potentialApiResponse = globalContext.getApiResponseFromReference(apiResponse.get$ref());
                if (potentialApiResponse instanceof ApiResponse apiResponseCasted) {
                    apiResponse = apiResponseCasted;
                }
            }

            responses.put(responseCode, Optional.ofNullable(apiResponse.getHeaders()).orElse(Collections.emptyMap())
                    .entrySet()
                    .stream()
                    .filter(entry -> entry.getValue().getDeprecated() == null || !entry.getValue().getDeprecated())
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet()));
        }

        return responses;
    }


    private Map<String, Map<String, Schema<?>>> getResponseSchemaDefinitions(Operation operation) {
        Map<String, Map<String, Schema<?>>> responseSchemas = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        operation.getResponses().forEach((responseCode, response) -> {
            ApiResponse resolvedResponse = response;
            if (response.get$ref() != null) {
                Object referencedResponse = globalContext.getApiResponseFromReference(response.get$ref());
                if (referencedResponse instanceof ApiResponse apiResponse) {
                    resolvedResponse = apiResponse;
                }
            }
            Map<String, Schema<?>> schemasByContentType = new LinkedHashMap<>();
            Optional.ofNullable(resolvedResponse.getContent()).orElseGet(Content::new)
                    .forEach((contentType, mediaType) -> {
                        if (mediaType != null && mediaType.getSchema() != null) {
                            schemasByContentType.put(ContentTypeUtils.withoutSpacesAroundSlash(contentType), mediaType.getSchema());
                        }
                    });
            responseSchemas.put(responseCode, Map.copyOf(schemasByContentType));
        });
        return Collections.unmodifiableMap(responseSchemas);
    }

    private Map<String, List<String>> getResponseContentTypes(Operation operation) {
        Map<String, List<String>> responses = new HashMap<>();
        for (String responseCode : operation.getResponses().keySet()) {
            ApiResponse apiResponse = operation.getResponses().get(responseCode);
            if (apiResponse.get$ref() != null) {
                Object potentialApiResponse = globalContext.getApiResponseFromReference(apiResponse.get$ref());
                if (potentialApiResponse instanceof ApiResponse apiResponseCasted) {
                    apiResponse = apiResponseCasted;
                }
            }
            Content content = apiResponse.getContent();
            if (content == null || content.isEmpty()) {
                if (is3xxResponseKey(responseCode)) {
                    responses.put(responseCode, List.of());
                    continue;
                }
                content = buildDefaultContent();
            }
            responses.put(responseCode, new ArrayList<>(declaredMediaTypes(content)));
        }

        return responses;
    }

    private static boolean is3xxResponseKey(String responseCode) {
        return responseCode != null && responseCode.length() == 3 && responseCode.charAt(0) == '3';
    }

    /**
     * Collects the response examples documented for each response code. Responses are validated against their schemas, so the
     * examples are compared with the received responses only when the contract declares no schema for them.
     *
     * @param operation the current OpenAPI operation
     * @return the documented examples by response code, {@link FuzzingData#UNDESCRIBED_BODY} when a body is documented without
     * an example, or an empty list when no body is documented
     */
    private Map<String, List<String>> getDocumentedResponseBodies(Operation operation) {
        Map<String, List<String>> responses = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        operation.getResponses().forEach((responseCode, response) -> responses.put(responseCode, documentedBodies(resolveResponse(response))));
        return responses;
    }

    private ApiResponse resolveResponse(ApiResponse response) {
        return response.get$ref() != null && globalContext.getApiResponseFromReference(response.get$ref()) instanceof ApiResponse resolved
                ? resolved : response;
    }

    private List<String> documentedBodies(ApiResponse response) {
        if (response.get$ref() != null) {
            recordUndeclaredSchema(response.get$ref());
            return List.of(FuzzingData.UNDESCRIBED_BODY);
        }
        if (!OpenApiUtils.hasContentType(response.getContent(), processingArguments.getContentType())) {
            return List.of();
        }
        recordUndeclaredSchemas(response.getContent());
        List<String> examples = processingArguments.isUseResponseBodyExamples() ? responseExamples(response.getContent()) : List.of();
        return examples.isEmpty() ? List.of(FuzzingData.UNDESCRIBED_BODY) : examples;
    }

    private void recordUndeclaredSchemas(Content content) {
        content.values().stream()
                .filter(Objects::nonNull)
                .map(MediaType::getSchema)
                .filter(Objects::nonNull)
                .map(schema -> schema.getItems() != null ? schema.getItems() : schema)
                .map(Schema::get$ref)
                .filter(reference -> reference != null && globalContext.getSchemaFromReference(reference) == null)
                .forEach(this::recordUndeclaredSchema);
    }

    private void recordUndeclaredSchema(String reference) {
        globalContext.recordError("Schema is not declared: " + reference);
    }

    private List<String> responseExamples(Content content) {
        MediaType mediaType = Optional.ofNullable(content.get(processingArguments.getDefaultContentType()))
                .orElseGet(() -> processingArguments.getContentType().stream()
                        .map(contentType -> OpenApiUtils.getMediaTypeFromContent(content, contentType))
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null));
        return extractExamples(mediaType).stream().map(JsonUtils::serialize).filter(Objects::nonNull).toList();
    }

    private Set<CatsHeader> extractHeaders(PathItem pathItem, Operation operation) {
        return extractParametersByLocation(pathItem, operation, "header");
    }

    private Set<CatsHeader> extractCookies(PathItem pathItem, Operation operation) {
        return extractParametersByLocation(pathItem, operation, "cookie");
    }

    private Set<CatsHeader> extractParametersByLocation(PathItem pathItem, Operation operation, String location) {
        Set<CatsHeader> parameters = new LinkedHashSet<>();
        List<Parameter> mergedParameters = this.getResolvedParameters(mergeParameters(pathItem, operation));
        for (Parameter param : mergedParameters) {
            if (location.equalsIgnoreCase(param.getIn()) && StringUtils.isNotBlank(param.getName())) {
                parameters.add(toCatsParameter(param, location));
            }
        }
        return parameters;
    }

    private CatsHeader toCatsParameter(Parameter param, String location) {
        this.inlineSchemaIfNeeded(param);
        Schema<?> resolvedSchema = resolveHeaderSchema(param.getSchema(), getParameterExample(param), 0);
        try {
            return CatsHeader.fromHeaderParameter(param, resolvedSchema);
        } catch (IllegalArgumentException _) {
            String pattern = resolvedSchema != null ? resolvedSchema.getPattern() : null;
            globalContext.recordError("A valid string could not be generated for the " + location + " '" + param.getName() + "' using the pattern '" + pattern + "'. Please consider either changing the pattern or simplifying it.");
            return CatsHeader.from(param.getName(), OpenAPIModelGeneratorV2.DEFAULT_STRING_WHEN_GENERATION_FAILS, param.getRequired(),
                    Optional.ofNullable(resolvedSchema).map(Schema::getFormat).orElse(null));
        }
    }

    private Schema<?> resolveHeaderSchema(Schema<?> schema, Object parameterExample, int depth) {
        if (schema == null) {
            return null;
        }
        Schema<?> resolved = resolveHeaderRef(schema, parameterExample);
        if (depth >= 3) {
            return resolved;
        }
        if (CatsModelUtils.isArraySchema(resolved) && resolved.getItems() != null && resolved.getItems().get$ref() != null) {
            Schema<?> copy = CatsModelUtils.copySchema(resolved);
            copy.setItems(resolveHeaderSchema(resolved.getItems(), null, depth + 1));
            return copy;
        }
        if (CatsModelUtils.isObjectSchema(resolved) && !CatsUtil.isEmpty(resolved.getProperties())) {
            Map<String, Schema> resolvedProps = new LinkedHashMap<>();
            boolean changed = false;
            for (Map.Entry<String, Schema> entry : resolved.getProperties().entrySet()) {
                Schema<?> resolvedProp = resolveHeaderSchema(entry.getValue(), null, depth + 1);
                changed |= resolvedProp != entry.getValue();
                resolvedProps.put(entry.getKey(), resolvedProp);
            }
            if (changed) {
                Schema<?> copy = CatsModelUtils.copySchema(resolved);
                copy.setProperties(resolvedProps);
                return copy;
            }
        }
        return resolved;
    }

    private Schema<?> resolveHeaderRef(Schema<?> schema, Object parameterExample) {
        Schema<?> resolved = schema;
        Object siblingExample = schema.getExample() != null ? schema.getExample() : parameterExample;
        if (schema.get$ref() != null) {
            Schema<?> referenced = globalContext.getSchemaFromReference(schema.get$ref());
            if (referenced != null) {
                resolved = referenced;
            }
        }
        if (siblingExample != null && resolved.getExample() == null) {
            Schema<?> copy = CatsModelUtils.copySchema(resolved);
            copy.setExample(siblingExample);
            return copy;
        }
        return resolved;
    }

    /**
     * If the parameter does not have a schema, we need to inline it.
     *
     * @param parameter the current parameter
     */
    private void inlineSchemaIfNeeded(Parameter parameter) {
        if (parameter.getSchema() != null || parameter.getContent() == null) {
            return;
        }

        Schema<?> schema = parameter.getContent().values().iterator().next().getSchema();

        parameter.setSchema(schema);

        List<String> examples = this.generateSample(schema.get$ref(), new OpenAPIModelGeneratorV2(globalContext, validDataFormat, processingArguments.examplesFlags(),
                processingArguments.getSelfReferenceDepth(), processingArguments.isUseDefaults(), REQUEST_ARRAY_SIZE, processingArguments.getDiscriminatorCasing()));

        schema.setExample(examples.getFirst());
    }

    private record SelectedMediaType(String contentType, MediaType mediaType) {
        private SelectedMediaType {
            contentType = ContentTypeUtils.withoutSpacesAroundSlash(contentType);
        }
    }

    public record GenerationResult(List<GeneratedPayload> generatedPayloads, Map<String, Schema> requestDataTypes) {
        public List<String> examplePayloads() {
            return generatedPayloads.stream().map(GeneratedPayload::payload).toList();
        }
    }
}
