package com.endava.cats.pool;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.OpenApiUtils;
import com.google.gson.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Passively records resource identifiers returned by successful requests and reuses them in later requests.
 * No additional service calls are made by this component.
 */
@ApplicationScoped
public class RuntimeResourcePool {
    private static final int MAX_RESOURCES = 500;
    private static final int MAX_RESOURCES_PER_PATH = 50;
    private static final int MAX_CORRELATION_FEEDBACK = 5_000;
    private static final int MAX_WILDCARD_ACCEPT_OPERATIONS = 500;
    private static final String URL_PATH_SEPARATOR = "/";
    private static final int MAX_FEEDBACK_REWARD = 500;
    private static final Pattern RESPONSE_ROOT_PREFIX = Pattern.compile("^\\$(?:\\[\\d*])?\\.");
    private static final Pattern ARRAY_INDEX_SEGMENT = Pattern.compile("\\[\\d*]");
    private static final int MIN_FEEDBACK_PENALTY = -5_000;
    private static final int SUCCESS_REWARD = 100;
    private static final int NOT_FOUND_PENALTY = -1_000;
    private static final int CONFLICT_PENALTY = -200;

    private final ProcessingArguments processingArguments;
    private final VolatileFieldRegistry volatileFieldRegistry;
    private final List<ResourceInstance> resources = new ArrayList<>();
    private final SuccessfulBaselineStore baselineStore = new SuccessfulBaselineStore();
    private final SuccessfulExchangeRecorder exchangeRecorder = new SuccessfulExchangeRecorder();
    private final ResponseVocabularyStore vocabularyStore = new ResponseVocabularyStore();
    private final ResourceRequestEnricher enricher;
    private final Map<CorrelationFeedbackKey, Integer> correlationFeedback = new LinkedHashMap<>();
    private final Map<PairFeedbackKey, Integer> pairFeedback = new LinkedHashMap<>();
    private final Set<String> observedProducers = new LinkedHashSet<>();
    private final Set<WildcardAcceptKey> wildcardAcceptOperations = ConcurrentHashMap.newKeySet();
    private final IdentityHashMap<ResolvedRequest, Map<ResourceCorrelation, Long>> pendingCorrelationSources = new IdentityHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    /**
     * Creates a runtime resource pool with an isolated volatile field registry.
     *
     * @param processingArguments processing configuration
     * @param filesArguments      user supplied reference and URL data
     */
    public RuntimeResourcePool(ProcessingArguments processingArguments, FilesArguments filesArguments) {
        this(processingArguments, filesArguments, new VolatileFieldRegistry());
    }

    /**
     * Creates a runtime resource pool.
     *
     * @param processingArguments   processing configuration
     * @param filesArguments        user supplied reference and URL data
     * @param volatileFieldRegistry shared registry for passive volatile-field learning
     */
    @Inject
    public RuntimeResourcePool(ProcessingArguments processingArguments, FilesArguments filesArguments,
                               VolatileFieldRegistry volatileFieldRegistry) {
        this.processingArguments = processingArguments;
        this.volatileFieldRegistry = volatileFieldRegistry;
        this.enricher = new ResourceRequestEnricher(filesArguments, resources,
                (resource, lookup) -> correlationFeedbackScore(
                        resource, lookup.sourceLocation(), lookup.targetPath(), lookup.target()));
    }

    /**
     * Enriches identifier-like request fields with values recorded from previous successful responses.
     * Explicit refData/urlParams and deliberate fuzzing always take precedence.
     *
     * @param data             service call data
     * @param processedPayload payload after explicit refData replacement
     * @return enriched payloads and correlations that were actually applied
     */
    public synchronized ResolvedRequest enrich(ServiceData data, String processedPayload) {
        if (!processingArguments.isReuseSuccessfulResources() ||
                (!data.isReplaceRefData() && !data.isReplaceUrlParams()) || resources.isEmpty()) {
            return new ResolvedRequest(processedPayload, data.getPathParamsPayload(), List.of());
        }

        List<ResourceCorrelation> correlations = new ArrayList<>();
        Map<ResourceCorrelation, Long> correlationSources = new LinkedHashMap<>();
        Map<String, ResourceInstance> requestBindings = new LinkedHashMap<>();
        String enrichedPathParams = data.isReplaceUrlParams()
                ? enricher.enrichJson(data.getPathParamsPayload(), data, correlations, correlationSources,
                        requestBindings, true)
                : data.getPathParamsPayload();
        String enrichedPayload = data.isReplaceRefData()
                ? enricher.enrichJson(processedPayload, data, correlations, correlationSources,
                        requestBindings, false)
                : processedPayload;
        ResolvedRequest resolvedRequest = new ResolvedRequest(enrichedPayload, enrichedPathParams, List.copyOf(correlations));
        if (!correlationSources.isEmpty()) {
            pendingCorrelationSources.put(resolvedRequest, Map.copyOf(correlationSources));
            while (pendingCorrelationSources.size() > MAX_CORRELATION_FEEDBACK) {
                pendingCorrelationSources.remove(pendingCorrelationSources.keySet().iterator().next());
            }
        }
        return resolvedRequest;
    }

    /**
     * Returns the payload enriched with captured runtime resource identifiers without registering pending feedback.
     *
     * @param data             service call data
     * @param processedPayload payload to enrich
     * @return enriched payload
     */
    public synchronized String previewEnrichedPayload(ServiceData data, String processedPayload) {
        if (!processingArguments.isReuseSuccessfulResources() || !data.isReplaceRefData() || resources.isEmpty()) {
            return processedPayload;
        }
        List<ResourceCorrelation> correlations = new ArrayList<>();
        Map<ResourceCorrelation, Long> correlationSources = new LinkedHashMap<>();
        Map<String, ResourceInstance> requestBindings = new LinkedHashMap<>();
        enricher.enrichJson(data.getPathParamsPayload(), data, correlations, correlationSources, requestBindings, true);
        return enricher.enrichJson(processedPayload, data, correlations, correlationSources, requestBindings, false);
    }

    /**
     * Returns the path/query parameters payload enriched with captured runtime resource identifiers
     * without registering pending feedback.
     *
     * @param data service call data
     * @return enriched path/query parameters payload
     */
    public synchronized String previewEnrichedPathParamsPayload(ServiceData data) {
        if (!processingArguments.isReuseSuccessfulResources() || !data.isReplaceRefData() || resources.isEmpty()
                || StringUtils.isBlank(data.getPathParamsPayload())) {
            return data.getPathParamsPayload();
        }
        return enricher.enrichJson(data.getPathParamsPayload(), data,
                new ArrayList<>(), new LinkedHashMap<>(), new LinkedHashMap<>(), true);
    }

    public synchronized Map<String, String> resolvePathParameters(ServiceData data) {
        if (!processingArguments.isReuseSuccessfulResources() || data.getHttpMethod() != HttpMethod.DELETE ||
                !data.isReplaceRefData() || !data.isReplaceUrlParams() || resources.isEmpty()) {
            return Map.of();
        }
        Map<String, String> resolvedParameters = new LinkedHashMap<>();
        Map<String, ResourceInstance> requestBindings = new LinkedHashMap<>();
        ResourceInstance[] pathBoundResource = new ResourceInstance[1];
        List<String> pathVariables = new ArrayList<>(OpenApiUtils.getPathVariables(data.getRelativePath()));
        for (int i = pathVariables.size() - 1; i >= 0; i--) {
            String name = pathVariables.get(i);
            TargetField target = new TargetField(name, name, RequestTarget.Location.PATH,
                    enricher.pathParameterShape(data, name));
            if (data.isFuzzedField(name, RequestTarget.Location.PATH) || enricher.hasExplicitValue(data, target)) {
                continue;
            }
            String bindingKey = ResourceSemanticNaming.bindingKey(data.getRelativePath(), target);
            ResourceInstance bound = requestBindings.getOrDefault(bindingKey, pathBoundResource[0]);
            boolean boundOnly = bound != null && bound.values().containsKey(name);
            enricher.resolve(data.getRelativePath(), target, bound, boundOnly, data.getHttpMethod(), data).ifPresent(value -> {
                resolvedParameters.put(name, String.valueOf(value.value()));
                requestBindings.put(bindingKey, value.resource());
                if (pathBoundResource[0] == null) {
                    pathBoundResource[0] = value.resource();
                }
            });
        }
        return Map.copyOf(resolvedParameters);
    }

    public synchronized ResolvedHeaders enrichHeaders(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        return enrichHeaders(data, headers, null);
    }

    public synchronized ResolvedHeaders enrichHeaders(ServiceData data, List<KeyValuePair<String, Object>> headers,
                                                      ResolvedRequest resolvedRequest) {
        if (!processingArguments.isReuseSuccessfulResources() || !data.isReplaceRefData() || resources.isEmpty()) {
            return new ResolvedHeaders(List.copyOf(headers), List.of());
        }
        List<KeyValuePair<String, Object>> enriched = new ArrayList<>(headers);
        List<ResourceCorrelation> correlations = new ArrayList<>();
        Map<String, ResourceInstance> requestBindings = new LinkedHashMap<>();
        ResourceInstance pathResource = resolvedPathResource(data, resolvedRequest).orElse(null);
        if (resolvedRequest != null && !OpenApiUtils.getPathVariables(data.getRelativePath()).isEmpty() &&
                pathResource == null) {
            return new ResolvedHeaders(List.copyOf(headers), List.of());
        }
        headers.stream().map(KeyValuePair::getKey).distinct()
                .forEach(name -> enrichHeader(data, headers, name, pathResource, requestBindings, enriched, correlations));
        return new ResolvedHeaders(List.copyOf(enriched), List.copyOf(correlations));
    }

    private void enrichHeader(ServiceData data, List<KeyValuePair<String, Object>> headers, String name,
                              ResourceInstance pathResource, Map<String, ResourceInstance> requestBindings,
                              List<KeyValuePair<String, Object>> enriched, List<ResourceCorrelation> correlations) {
        if (!ResourceSemanticNaming.isCorrelatableHeader(name) || enricher.hasExplicitHeader(data, name)) {
            return;
        }
        Object currentValue = headers.stream().filter(header -> header.getKey().equalsIgnoreCase(name))
                .map(KeyValuePair::getValue).findFirst().orElse("");
        TargetField target = new TargetField(name, name, RequestTarget.Location.HEADER,
                ResourceSemanticNaming.valueShape(currentValue));
        String bindingKey = ResourceSemanticNaming.bindingKey(data.getRelativePath(), target);
        ResourceInstance boundResource = pathResource == null ? requestBindings.get(bindingKey) : pathResource;
        enricher.resolve(data.getRelativePath(), target, boundResource, pathResource != null).ifPresent(value -> {
            Object replacement = data.isFuzzedHeader(name)
                    ? FuzzingStrategy.mergeFuzzing(currentValue, value.value()) : value.value();
            if (Objects.equals(currentValue, replacement) || !matchesDeclaredHeaderFormat(data, name, replacement)) {
                return;
            }
            for (int i = 0; i < enriched.size(); i++) {
                KeyValuePair<String, Object> header = enriched.get(i);
                if (header.getKey().equalsIgnoreCase(name)) {
                    enriched.set(i, new KeyValuePair<>(header.getKey(), replacement));
                }
            }
            requestBindings.put(bindingKey, value.resource());
            correlations.add(ResourceCorrelation.builder()
                    .sourceMethod(value.resource().sourceMethod().name())
                    .sourcePath(value.resource().sourcePath())
                    .sourceLocation(value.storedValue().sourceLocation())
                    .target(RequestTarget.header(name))
                    .value(value.value())
                    .build());
        });
    }

    private static boolean matchesDeclaredHeaderFormat(ServiceData data, String headerName, Object candidate) {
        if (data.getHeaders() == null || candidate == null) {
            return true;
        }
        return data.getHeaders().stream()
                .filter(header -> header.getName() != null && header.getName().equalsIgnoreCase(headerName))
                .map(CatsHeader::getFormat)
                .filter(StringUtils::isNotBlank)
                .allMatch(format -> ServiceData.isValidRuntimeFormat(format, String.valueOf(candidate)));
    }

    private Optional<ResourceInstance> resolvedPathResource(ServiceData data, ResolvedRequest resolvedRequest) {
        Map<ResourceCorrelation, Long> sources = pendingCorrelationSources.get(resolvedRequest);
        if (sources == null) {
            return Optional.empty();
        }
        Map<String, Long> pathResourceByParam = new LinkedHashMap<>();
        sources.forEach((correlation, resourceSequence) -> {
            if (correlation.getTarget().location() == RequestTarget.Location.PATH) {
                pathResourceByParam.put(correlation.getTarget().name(), resourceSequence);
            }
        });
        if (pathResourceByParam.isEmpty()) {
            return Optional.empty();
        }
        Long resourceSequence = selectLeafPathResourceSequence(data.getRelativePath(), pathResourceByParam);
        if (resourceSequence == null) {
            return Optional.empty();
        }
        return resources.stream().filter(ResourceInstance::active)
                .filter(resource -> resource.sequence() == resourceSequence).findFirst();
    }

    private Long selectLeafPathResourceSequence(String relativePath, Map<String, Long> pathResourceByParam) {
        if (pathResourceByParam.size() == 1) {
            return pathResourceByParam.values().iterator().next();
        }
        List<String> variables = new ArrayList<>(OpenApiUtils.getPathVariables(relativePath));
        for (int i = variables.size() - 1; i >= 0; i--) {
            String variable = variables.get(i);
            for (Map.Entry<String, Long> entry : pathResourceByParam.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(variable)) {
                    return entry.getValue();
                }
            }
        }
        return null;
    }

    public synchronized String applySuccessfulRequestBaseline(ServiceData data) {
        return baselineStore.apply(data, processingArguments.isReuseSuccessfulResources());
    }

    /**
     * Observes a completed request. Successful POST/PUT responses and collection GET responses contribute resources;
     * successful DELETE requests invalidate matching resources.
     *
     * @param data     service call data
     * @param request  final request sent to the service
     * @param response response returned by the service
     */
    public synchronized void observe(ServiceData data, CatsRequest request, CatsResponse response) {
        observe(data, request, response, null);
    }

    public synchronized void observe(ServiceData data, CatsRequest request, CatsResponse response,
                                     ResolvedRequest resolvedRequest) {
        if (response == null) {
            return;
        }
        response = responseForResourceReuse(response);
        volatileFieldRegistry.observeExchange(data, request, response);
        if (!processingArguments.isReuseSuccessfulResources()) {
            return;
        }
        String effectiveRequestPayload = effectiveJsonPayload(request, resolvedRequest);
        exchangeRecorder.recordOperationDiagnostics(data, request, response, resolvedRequest, effectiveRequestPayload,
                this::diagnosticTargets);
        updateCorrelationFeedback(data, response, resolvedRequest);
        if (StringUtils.isBlank(data.getRawRequestTarget()) && data.getHttpMethod() != HttpMethod.DELETE) {
            recordVocabularyOutcomeIfEligible(data, effectiveRequestPayload, response.getResponseCode());
        }
        evictBaselineOnConflict(data, response);
        if (!ResponseCodeFamily.is2xxCode(response.getResponseCode())
                || StringUtils.isNotBlank(data.getRawRequestTarget())) {
            return;
        }
        if (!response.isBodyTruncated()) {
            vocabularyStore.record(data.getRelativePath(), response.getBody());
        }
        exchangeRecorder.recordSuccessfulExchange(data, request, response);
        if (data.getHttpMethod() == HttpMethod.DELETE) {
            markDeleted(data, request.getUrl(), resolvedRequest);
            return;
        }
        baselineStore.store(data, effectiveRequestPayload);
        if (!isResourceProducingMethod(data.getHttpMethod())) {
            return;
        }
        String templatePath = templatePath(data);
        Map<String, StoredValue> pathValues = new LinkedHashMap<>(
                ResourceValueExtractor.extractPathValues(templatePath, request.getUrl()));
        int rawPathValueCount = pathValues.size();
        pathValues.keySet().removeIf(name -> isPathParameterFuzzed(data, name));
        if (isReadWithFuzzedPath(data, pathValues.size() < rawPathValueCount)) {
            return;
        }
        List<JsonObject> requestObjects = unfuzzedRequestObjects(data, effectiveRequestPayload);
        if (response.isBodyTruncated()) {
            addFromLocation(data, request.getUrl(), response, resolvedRequest, pathValues, requestObjects);
            return;
        }
        if (isUnmatchedCollectionGet(data, response)) {
            addResourceFromReusableIndicators(data, response, pathValues);
            return;
        }
        observeResponseObjects(data, request.getUrl(), effectiveRequestPayload, response, resolvedRequest, pathValues, requestObjects);
    }

    private static CatsResponse responseForResourceReuse(CatsResponse response) {
        if (response == null) {
            return null;
        }
        int status = CatsResponse.resourceReuseCode(response);
        return status == response.getResponseCode() ? response : response.toBuilder().responseCode(status).build();
    }

    private List<TargetField> diagnosticTargets(ServiceData data) {
        return exchangeRecorder.buildDiagnosticTargets(data,
                (sd, tf) -> enricher.hasExplicitValue(sd, tf) || enricher.shouldSkipOwnPostIdentifier(sd, tf),
                pathParams -> reusableDiagnosticTargets(data, Boolean.TRUE.equals(pathParams)));
    }

    private List<TargetField> reusableDiagnosticTargets(ServiceData data, boolean pathParams) {
        return enricher.reusableTargets(pathParams ? data.getPathParamsPayload() : data.getPayload(), data, pathParams);
    }

    private void evictBaselineOnConflict(ServiceData data, CatsResponse response) {
        if (response.getResponseCode() == 409 && data.getHttpMethod() == HttpMethod.POST &&
                !ResourceValueExtractor.isRequestBodyFuzzed(data)) {
            baselineStore.evict(data);
        }
    }

    private static boolean isReadWithFuzzedPath(ServiceData data, boolean pathParameterFuzzed) {
        return pathParameterFuzzed && (data.getHttpMethod() == HttpMethod.GET || data.getHttpMethod() == HttpMethod.HEAD);
    }

    private static List<JsonObject> unfuzzedRequestObjects(ServiceData data, String effectiveRequestPayload) {
        return data.hasRequestBody() && !ResourceValueExtractor.isRequestBodyFuzzed(data)
                ? ResourceValueExtractor.requestObjects(effectiveRequestPayload) : List.of();
    }

    private boolean isPathParameterFuzzed(ServiceData data, String name) {
        if (data.isFuzzedField(name, RequestTarget.Location.PATH)) {
            return true;
        }
        return !data.hasRequestBody() && enricher.wasModifiedByFuzzer(data, name, false);
    }

    private static boolean isResourceProducingMethod(HttpMethod method) {
        return method == HttpMethod.POST || method == HttpMethod.PUT || method == HttpMethod.PATCH ||
                method == HttpMethod.GET || method == HttpMethod.HEAD;
    }

    private boolean isUnmatchedCollectionGet(ServiceData data, CatsResponse response) {
        return data.getHttpMethod() == HttpMethod.GET &&
                (!ResourceSemanticNaming.isCollectionPath(data.getRelativePath()) ||
                        !ResourceValueExtractor.isCollectionResponse(response.getBody()));
    }

    private void addResourceFromReusableIndicators(ServiceData data, CatsResponse response, Map<String, StoredValue> pathValues) {
        boolean reusableHeaders = ResourceValueExtractor.collectResponseHeaders(response, pathValues);
        boolean reusableItemPath = !ResourceSemanticNaming.isCollectionPath(data.getRelativePath()) && !pathValues.isEmpty();
        if (ResourceSemanticNaming.isCollectionPath(data.getRelativePath())
                && ResourceValueExtractor.collectRootObjectPrimitives(response.getBody(), pathValues)) {
            removeMutatedResponseValues(data, pathValues);
            if (!pathValues.isEmpty()) {
                addResource(data, pathValues);
                return;
            }
        }
        if (reusableHeaders || reusableItemPath) {
            addResource(data, pathValues);
        }
    }

    private void observeResponseObjects(ServiceData data, String actualUrl, String effectiveRequestPayload,
                                        CatsResponse response, ResolvedRequest resolvedRequest,
                                        Map<String, StoredValue> pathValues, List<JsonObject> requestObjects) {
        List<ResponseObject> responseObjects = ResourceValueExtractor.responseObjects(
                response.getBody(), data.getHttpMethod() == HttpMethod.GET);
        if (responseObjects.isEmpty()) {
            addFromLocation(data, actualUrl, response, resolvedRequest, pathValues, requestObjects);
            return;
        }
        boolean singleResponseObject = responseObjects.size() == 1;
        StoredValue locationIdentifier = singleResponseObject
                ? ResourceValueExtractor.locationIdentifier(response).orElse(null) : null;
        boolean alignedRequestObjects = ResourceValueExtractor.alignedObjectPayloads(
                effectiveRequestPayload, response.getBody(), requestObjects.size(), responseObjects.size());
        boolean fuzzedRequest = ResourceValueExtractor.isFuzzedRequest(data);
        int limit = Math.min(responseObjects.size(), ResourceValueExtractor.MAX_COLLECTION_ITEMS);
        String collectionResource = ResourceSemanticNaming.lastRawResourceSegment(data.getRelativePath());
        ResponseObjectContext context = new ResponseObjectContext(data, response, pathValues, requestObjects,
                singleResponseObject, alignedRequestObjects, locationIdentifier, collectionResource,
                inferCollectionKeyField(data, responseObjects, limit, collectionResource));
        for (int i = 0; i < limit; i++) {
            ResponseObject responseObject = responseObjects.get(i);
            if (!isInactiveResponseObject(context, responseObject, i)) {
                addResource(data, collectResponseObjectValues(context, responseObject, i), fuzzedRequest);
            } else if (singleResponseObject && !pathValues.isEmpty() && data.getHttpMethod() != HttpMethod.GET) {
                markDeleted(data, actualUrl, resolvedRequest);
            }
        }
        if (!singleResponseObject) {
            Map<String, StoredValue> headerValues = new LinkedHashMap<>(pathValues);
            if (ResourceValueExtractor.collectResponseHeaders(response, headerValues)) {
                addResource(data, headerValues, fuzzedRequest);
            }
        }
    }

    private record ResponseObjectContext(ServiceData data, CatsResponse response, Map<String, StoredValue> pathValues,
                                         List<JsonObject> requestObjects, boolean singleResponseObject,
                                         boolean alignedRequestObjects, StoredValue locationIdentifier,
                                         String collectionResource, String inferredCollectionKey) {
    }

    private static String inferCollectionKeyField(ServiceData data, List<ResponseObject> responseObjects, int limit,
                                                  String collectionResource) {
        if (data.getHttpMethod() != HttpMethod.GET || !ResourceSemanticNaming.isCollectionPath(data.getRelativePath())) {
            return null;
        }
        return ResourceValueExtractor.inferObjectArrayKeyField(
                        responseObjects.subList(0, limit).stream().map(ResponseObject::value).toList(),
                        collectionResource)
                .orElse(null);
    }

    private static boolean isInactiveResponseObject(ResponseObjectContext context, ResponseObject responseObject, int index) {
        return context.data().getHttpMethod() != HttpMethod.POST &&
                (ResourceSemanticNaming.hasInactiveLifecycleState(responseObject.value()) ||
                        (context.alignedRequestObjects()
                                && ResourceSemanticNaming.hasInactiveLifecycleState(context.requestObjects().get(index))));
    }

    private Map<String, StoredValue> collectResponseObjectValues(ResponseObjectContext context, ResponseObject responseObject,
                                                                 int index) {
        String relativePath = context.data().getRelativePath();
        Map<String, StoredValue> values = new LinkedHashMap<>(context.pathValues());
        ResourceValueExtractor.collectPrimitiveValues(
                responseObject.value(), responseObject.sourcePrefix(), "response.body.", values);
        removeMutatedResponseValues(context.data(), values);
        if (context.alignedRequestObjects()) {
            ResourceValueExtractor.collectPrimitiveValues(context.requestObjects().get(index), "$.", "request.body.", values);
        }
        if (context.singleResponseObject()) {
            ResourceValueExtractor.collectResponseHeaders(context.response(), values);
        }
        ResourceValueExtractor.collectKeyedMapIdentifier(relativePath, responseObject.value(), values);
        if (!ResourceValueExtractor.hasResourceIdentifier(values, relativePath) && context.inferredCollectionKey() != null) {
            ResourceValueExtractor.applyInferredKeyAlias(
                    context.collectionResource(), responseObject.sourcePrefix() + context.inferredCollectionKey(), values);
        }
        assignFallbackIdentifier(relativePath, Optional.ofNullable(context.locationIdentifier()), values);
        return values;
    }

    private static void removeMutatedResponseValues(ServiceData data, Map<String, StoredValue> values) {
        if (!data.hasDeclaredMutation() || values.isEmpty()) {
            return;
        }
        Set<String> mutatedPaths = data.getAllMutationTargets().stream()
                .filter(target -> target.location() == RequestTarget.Location.BODY
                        || target.location() == RequestTarget.Location.QUERY
                        || target.location() == RequestTarget.Location.PATH)
                .map(target -> normalizeFieldPath(target.name()))
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.toSet());
        if (mutatedPaths.isEmpty()) {
            return;
        }
        values.entrySet().removeIf(entry -> isMutatedResponseValue(entry, mutatedPaths));
    }

    private static boolean isMutatedResponseValue(Map.Entry<String, StoredValue> entry, Set<String> mutatedPaths) {
        if (!entry.getValue().sourceLocation().startsWith("response.body.")) {
            return false;
        }
        String responsePath = normalizeFieldPath(entry.getKey());
        return mutatedPaths.stream()
                .anyMatch(mutated -> responsePath.equals(mutated) || responsePath.startsWith(mutated + "."));
    }

    private static String normalizeFieldPath(String fieldPath) {
        if (StringUtils.isBlank(fieldPath)) {
            return "";
        }
        String strippedRoot = RESPONSE_ROOT_PREFIX.matcher(fieldPath.trim()).replaceFirst("");
        String normalized = ARRAY_INDEX_SEGMENT.matcher(strippedRoot).replaceAll("").replace('#', '.');
        return normalized.toLowerCase(Locale.ROOT);
    }

    private void assignFallbackIdentifier(String relativePath, Optional<StoredValue> locationIdentifier,
                                          Map<String, StoredValue> values) {
        if (ResourceValueExtractor.hasResourceIdentifier(values, relativePath)) {
            return;
        }
        locationIdentifier.or(() -> ResourceValueExtractor.wrapperIdentifier(values))
                .ifPresent(value -> values.put("id", value));
    }

    private void addFromLocation(ServiceData data, String actualUrl, CatsResponse response,
                                 ResolvedRequest resolvedRequest, Map<String, StoredValue> pathValues,
                                 List<JsonObject> requestObjects) {
        if (requestObjects.size() == 1 && ResourceSemanticNaming.hasInactiveLifecycleState(requestObjects.getFirst())) {
            if (!pathValues.isEmpty() && data.getHttpMethod() != HttpMethod.GET) {
                markDeleted(data, actualUrl, resolvedRequest);
            }
            return;
        }
        Map<String, StoredValue> values = new LinkedHashMap<>(pathValues);
        if (requestObjects.size() == 1) {
            ResourceValueExtractor.collectPrimitiveValues(requestObjects.getFirst(), "$.", "request.body.", values);
        }
        ResourceValueExtractor.collectResponseHeaders(response, values);
        Optional<StoredValue> locId = ResourceValueExtractor.locationIdentifier(response);
        if (locId.isPresent()) {
            values.put("id", locId.get());
        } else {
            boolean isPost = data.getHttpMethod() == HttpMethod.POST;
            boolean collectionGet = data.getHttpMethod() == HttpMethod.GET
                    && ResourceSemanticNaming.isCollectionPath(data.getRelativePath());
            ResourceValueExtractor.populateFallbackBodyIdentifier(
                    data.getRelativePath(), isPost, collectionGet, response.getBody(), values);
        }
        addResource(data, values, ResourceValueExtractor.isFuzzedRequest(data));
    }

    private void addResource(ServiceData data, Map<String, StoredValue> values) {
        addResource(data, values, ResourceValueExtractor.isFuzzedRequest(data));
    }

    private void addResource(ServiceData data, Map<String, StoredValue> values, boolean fuzzedRequest) {
        if (values.isEmpty()) {
            return;
        }
        String path = templatePath(data);
        Set<String> resourceIdentifierAliases = ResourceSemanticNaming.resourceIdentifierAliases(path);
        Set<String> resourceNounForms = ResourceSemanticNaming.resourceWithTailWordForms(
                ResourceSemanticNaming.lastRawResourceSegment(path));
        boolean hasRootSimpleIdentifier = values.entrySet().stream()
                .anyMatch(entry -> ResourceSemanticNaming.isTopLevelResponseKey(entry.getKey()) &&
                        entry.getValue().aliases().stream().anyMatch(ResourceSemanticNaming.SIMPLE_IDENTIFIERS::contains));
        Map<String, StoredValue> enrichedValues = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            Set<String> aliases = new LinkedHashSet<>(value.aliases());
            String normKey = ResourceSemanticNaming.normalize(key);
            aliases.add(normKey);
            if (hasRootSimpleIdentifier && !ResourceSemanticNaming.isTopLevelResponseKey(key)) {
                aliases.removeAll(ResourceSemanticNaming.SIMPLE_IDENTIFIERS);
            } else if (value.aliases().stream().anyMatch(ResourceSemanticNaming.SIMPLE_IDENTIFIERS::contains)
                    || (!hasRootSimpleIdentifier && ResourceSemanticNaming.isTopLevelResponseKey(key) && resourceNounForms.contains(normKey))) {
                aliases.add("id");
                aliases.addAll(resourceIdentifierAliases);
            }
            enrichedValues.put(key, value.withAliases(aliases));
        });

        if (!fuzzedRequest && (data.getHttpMethod() == HttpMethod.POST
                || data.getHttpMethod() == HttpMethod.PUT
                || data.getHttpMethod() == HttpMethod.PATCH
                || (data.getHttpMethod() == HttpMethod.GET && ResourceSemanticNaming.isCollectionPath(path)))) {
            observedProducers.add(data.getHttpMethod() + " " + path);
        }
        String primaryId = extractPrimaryIdentifierValue(enrichedValues, resourceIdentifierAliases);
        if (deduplicateExistingResource(data, enrichedValues, fuzzedRequest, resourceIdentifierAliases, primaryId)) {
            return;
        }
        if (!enforcePerPathCap(path, data.getHttpMethod(), fuzzedRequest)) {
            return;
        }
        storeResource(new ResourceInstance(sequence.incrementAndGet(), path, data.getHttpMethod(),
                Collections.unmodifiableMap(enrichedValues), fuzzedRequest, true));
        if (resources.size() > MAX_RESOURCES) {
            evictLeastValuableResource();
        }
    }

    private void storeResource(ResourceInstance resource) {
        resources.add(resource);
        enricher.register(resource);
    }

    private static String templatePath(ServiceData data) {
        return StringUtils.isNotBlank(data.getContractPath()) ? data.getContractPath() : data.getRelativePath();
    }

    private String extractPrimaryIdentifierValue(Map<String, StoredValue> values, Set<String> resourceIdAliases) {
        for (Map.Entry<String, StoredValue> entry : values.entrySet()) {
            if (ResourceSemanticNaming.isTopLevelResponseKey(entry.getKey()) &&
                    entry.getValue().aliases().stream().anyMatch(a ->
                            ResourceSemanticNaming.SIMPLE_IDENTIFIERS.contains(a) || resourceIdAliases.contains(a))) {
                return String.valueOf(entry.getValue().value());
            }
        }
        return null;
    }

    /**
     * Checks whether the given value matches any identifier-like stored value in an active resource in this pool.
     *
     * @param candidate candidate value to check
     * @return true if the value is already present as a resource identifier in the pool
     */
    public synchronized boolean isKnownPoolValue(Object candidate) {
        if (candidate == null) {
            return false;
        }
        for (ResourceInstance resource : resources) {
            if (!resource.active()) {
                continue;
            }
            for (StoredValue stored : resource.values().values()) {
                if (isIdentifierStoredValue(stored) && ResourceSemanticNaming.sameValue(candidate, stored.value())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isIdentifierStoredValue(StoredValue stored) {
        for (String alias : stored.aliases()) {
            if (ResourceSemanticNaming.SIMPLE_IDENTIFIERS.contains(alias) ||
                    alias.endsWith("id") || alias.endsWith("uuid") || alias.endsWith("guid")) {
                return true;
            }
        }
        return false;
    }

    private boolean deduplicateExistingResource(ServiceData data, Map<String, StoredValue> enrichedValues,
                                                boolean fuzzedRequest, Set<String> resourceIdAliases, String primaryId) {
        if (primaryId == null) {
            return false;
        }
        Set<String> incomingForms = ResourceSemanticNaming.nounForms(ResourceSemanticNaming.resourceName(data.getRelativePath()));
        int index = findMatchingResourceIndex(incomingForms, resourceIdAliases, primaryId);
        if (index < 0) {
            return false;
        }
        ResourceInstance existing = resources.get(index);
        if (shouldIgnoreFuzzedGetUpdate(data, fuzzedRequest, existing)) {
            return true;
        }
        existing.values().forEach(enrichedValues::putIfAbsent);
        HttpMethod mergedMethod = existing.sourceMethod() == HttpMethod.POST ? HttpMethod.POST : data.getHttpMethod();
        boolean mergedFuzzed = existing.fuzzed() && fuzzedRequest;
        String mergedPath = existing.sourceMethod() == HttpMethod.POST ? existing.sourcePath() : data.getRelativePath();
        resources.remove(index);
        storeResource(new ResourceInstance(existing.sequence(), mergedPath, mergedMethod,
                Collections.unmodifiableMap(enrichedValues), mergedFuzzed, true));
        return true;
    }

    private int findMatchingResourceIndex(Set<String> incomingForms, Set<String> resourceIdAliases, String primaryId) {
        for (int i = 0; i < resources.size(); i++) {
            ResourceInstance existing = resources.get(i);
            if (existing.active() && !Collections.disjoint(existing.resourceNameForms(), incomingForms) &&
                    primaryId.equals(extractPrimaryIdentifierValue(existing.values(), resourceIdAliases))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean shouldIgnoreFuzzedGetUpdate(ServiceData data, boolean fuzzedRequest, ResourceInstance existing) {
        return fuzzedRequest && data.getHttpMethod() == HttpMethod.GET &&
                (!existing.fuzzed() || existing.sourceMethod() != HttpMethod.GET);
    }

    private boolean enforcePerPathCap(String path, HttpMethod method, boolean fuzzedRequest) {
        int pathCount = 0;
        int evictIndex = -1;
        int bestEvictRank = -1;
        for (int i = 0; i < resources.size(); i++) {
            ResourceInstance r = resources.get(i);
            if (r.sourcePath().equals(path)) {
                pathCount++;
                int rank = evictionRank(r);
                if (rank > bestEvictRank) {
                    bestEvictRank = rank;
                    evictIndex = i;
                }
            }
        }
        if (pathCount < MAX_RESOURCES_PER_PATH) {
            return true;
        }
        if (incomingEvictionRank(method, fuzzedRequest) > bestEvictRank) {
            return false;
        }
        removeResourceAt(evictIndex);
        return true;
    }

    private static int incomingEvictionRank(HttpMethod method, boolean fuzzedRequest) {
        if (fuzzedRequest) {
            return method == HttpMethod.GET ? 4 : 3;
        }
        if (method == HttpMethod.GET) {
            return 2;
        }
        return method == HttpMethod.POST ? 0 : 1;
    }

    private void evictLeastValuableResource() {
        int evictIndex = 0;
        int bestRank = -1;
        for (int i = 0; i < resources.size(); i++) {
            int rank = evictionRank(resources.get(i));
            if (rank > bestRank) {
                bestRank = rank;
                evictIndex = i;
            }
        }
        removeResourceAt(evictIndex);
    }

    private static int evictionRank(ResourceInstance r) {
        if (!r.active()) {
            return 5;
        }
        if (r.fuzzed() && r.sourceMethod() == HttpMethod.GET) {
            return 4;
        }
        if (r.fuzzed()) {
            return 3;
        }
        if (r.sourceMethod() == HttpMethod.GET) {
            return 2;
        }
        return r.sourceMethod() == HttpMethod.POST ? 0 : 1;
    }

    private void removeResourceAt(int index) {
        ResourceInstance removed = resources.remove(index);
        correlationFeedback.keySet().removeIf(key -> key.resourceSequence() == removed.sequence());
    }

    private void markDeleted(ServiceData data, String actualUrl, ResolvedRequest resolvedRequest) {
        Map<String, StoredValue> deletedValues = new LinkedHashMap<>(
                ResourceValueExtractor.extractPathValues(data.getRelativePath(), actualUrl));
        if (resolvedRequest != null && resolvedRequest.correlations() != null) {
            for (ResourceCorrelation correlation : resolvedRequest.correlations()) {
                if (correlation.getTarget().location() == RequestTarget.Location.PATH && correlation.getValue() != null) {
                    String name = correlation.getTarget().name();
                    deletedValues.put(name, new StoredValue(correlation.getValue(), "request.path." + name,
                            Set.of(ResourceSemanticNaming.normalize(name))));
                }
            }
        }
        if (deletedValues.isEmpty()) {
            ResourceValueExtractor.extractIdentifierQueryValues(data, actualUrl).forEach(deletedValues::putIfAbsent);
        }
        if (deletedValues.isEmpty()) {
            return;
        }
        Set<String> deletedPrimitiveStrings = deletedValues.values().stream()
                .map(StoredValue::value)
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .collect(Collectors.toSet());
        baselineStore.evictContainingPrimitiveValues(deletedPrimitiveStrings);
        Map<String, StoredValue> unfuzzedDeletedValues = deletedValues.entrySet().stream()
                .filter(e -> !data.isFuzzedField(e.getKey(), RequestTarget.Location.PATH))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, _) -> a, LinkedHashMap::new));
        Map<String, StoredValue> matchCriteria = unfuzzedDeletedValues.isEmpty() ? deletedValues : unfuzzedDeletedValues;
        String leafKey = pathLeafKey(data.getRelativePath(), matchCriteria);
        List<DeletedValue> deleted = matchCriteria.entrySet().stream()
                .map(entry -> DeletedValue.of(data.getRelativePath(), entry, leafKey)).toList();
        for (int i = 0; i < resources.size(); i++) {
            ResourceInstance resource = resources.get(i);
            if (deleted.stream().allMatch(value -> value.matches(resource))) {
                resources.set(i, resource.deleted());
                correlationFeedback.keySet().removeIf(key -> key.resourceSequence() == resource.sequence());
            }
        }
    }

    private static String pathLeafKey(String relativePath, Map<String, StoredValue> matchCriteria) {
        return OpenApiUtils.getPathVariables(relativePath).stream()
                .reduce((_, last) -> last)
                .filter(matchCriteria::containsKey)
                .orElse(null);
    }

    private record DeletedValue(Object value, Set<String> aliases, boolean optionalAncestor) {
        private static DeletedValue of(String relativePath, Map.Entry<String, StoredValue> deleted, String leafKey) {
            return new DeletedValue(deleted.getValue().value(),
                    ResourceSemanticNaming.deletedAliases(relativePath, deleted.getKey(), deleted.getValue()),
                    leafKey != null && !leafKey.equals(deleted.getKey()));
        }

        private boolean matches(ResourceInstance resource) {
            List<StoredValue> candidates = resource.valuesWithAnyAlias(aliases);
            return (optionalAncestor && candidates.isEmpty())
                    || candidates.stream().anyMatch(stored -> ResourceSemanticNaming.sameValue(stored.value(), value));
        }
    }

    public synchronized List<Object> vocabularyValuesForField(String fieldName) {
        return vocabularyStore.valuesForField(fieldName);
    }

    public synchronized List<VocabularyCandidate> vocabularyCandidatesForField(String operationKey, String fieldName) {
        return vocabularyStore.candidatesForField(operationKey, fieldName);
    }

    public synchronized List<VocabularyCandidate> rankVocabularyCandidates(String operationKey, String fieldName,
                                                                           List<VocabularyCandidate> candidates) {
        return vocabularyStore.rankCandidates(operationKey, fieldName, candidates);
    }

    public synchronized double vocabularyFeedbackScore(String operationKey, String fieldName, String sourceKey) {
        return vocabularyStore.feedbackScoreFor(operationKey, fieldName, sourceKey);
    }

    public synchronized void recordVocabularyFeedback(String operationKey, String fieldName, String sourceKey, int responseCode) {
        vocabularyStore.recordFeedback(operationKey, fieldName, sourceKey, responseCode);
    }

    public synchronized List<String> observedFreeTextValues() {
        return vocabularyStore.observedFreeTextValues();
    }

    private void recordVocabularyOutcomeIfEligible(ServiceData data, String effectiveRequestPayload, int responseCode) {
        boolean fuzzed = ResourceValueExtractor.isFuzzedRequest(data);
        if (!fuzzed) {
            vocabularyStore.recordObservedOutcome(operationKey(data), effectiveRequestPayload, responseCode, Set.of());
            return;
        }
        Set<String> mutatedLeaves = data.getAllMutationTargets().stream()
                .filter(target -> target.location() == RequestTarget.Location.BODY
                        || target.location() == RequestTarget.Location.QUERY
                        || target.location() == RequestTarget.Location.PATH)
                .map(target -> normalizeLeafField(target.name()))
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.toSet());
        if (!mutatedLeaves.isEmpty()) {
            vocabularyStore.recordObservedOutcome(operationKey(data), effectiveRequestPayload, responseCode, mutatedLeaves);
        }
    }

    private static String normalizeLeafField(String targetName) {
        if (StringUtils.isBlank(targetName)) {
            return "";
        }
        String normalized = normalizeFieldPath(targetName);
        int dot = normalized.lastIndexOf('.');
        String leaf = dot >= 0 ? normalized.substring(dot + 1) : normalized;
        return ResourceSemanticNaming.normalize(leaf);
    }

    private static String operationKey(ServiceData data) {
        if (data == null) {
            return "";
        }
        String method = data.getHttpMethod() == null ? "" : data.getHttpMethod().name();
        String path = StringUtils.isNotBlank(data.getContractPath())
                ? data.getContractPath()
                : StringUtils.defaultString(data.getRelativePath());
        return method.isEmpty() || path.isEmpty() ? "" : method + " " + path;
    }

    /**
     * Clears all values captured by the current run.
     */
    public synchronized void clear() {
        resources.clear();
        enricher.clear();
        baselineStore.clear();
        vocabularyStore.clear();
        correlationFeedback.clear();
        pairFeedback.clear();
        observedProducers.clear();
        pendingCorrelationSources.clear();
        exchangeRecorder.clear();
        volatileFieldRegistry.clear();
        wildcardAcceptOperations.clear();
        sequence.set(0);
    }

    /**
     * Records that the operation for the given server recovered from HTTP {@code 406} using {@code Accept: *}&#47;{@code *}.
     *
     * @param server target server base URL
     * @param data   service call metadata
     */
    public void recordWildcardAcceptFallback(String server, ServiceData data) {
        wildcardAcceptKey(server, data)
                .filter(_ -> wildcardAcceptOperations.size() < MAX_WILDCARD_ACCEPT_OPERATIONS)
                .ifPresent(wildcardAcceptOperations::add);
    }

    /**
     * Checks whether the operation for the given server previously recovered from HTTP {@code 406} via {@code Accept: *}&#47;{@code *}.
     *
     * @param server target server base URL
     * @param data   service call metadata
     * @return {@code true} if wildcard {@code Accept} fallback was learned for this operation
     */
    public boolean usesWildcardAcceptFallback(String server, ServiceData data) {
        return !wildcardAcceptOperations.isEmpty()
                && wildcardAcceptKey(server, data).map(wildcardAcceptOperations::contains).orElse(false);
    }

    private static Optional<WildcardAcceptKey> wildcardAcceptKey(String server, ServiceData data) {
        if (data == null || data.getHttpMethod() == null) {
            return Optional.empty();
        }
        String path = StringUtils.isNotBlank(data.getContractPath()) ? data.getContractPath() : data.getRelativePath();
        if (StringUtils.isBlank(path)) {
            return Optional.empty();
        }
        String normalizedServer = StringUtils.stripEnd(Objects.requireNonNullElse(server, "").trim(), URL_PATH_SEPARATOR);
        return Optional.of(new WildcardAcceptKey(normalizedServer, data.getHttpMethod(), path));
    }

    private record WildcardAcceptKey(String server, HttpMethod method, String path) {
    }

    /**
     * Returns the monotonic count of distinct {@code (method, path)} operations that have produced at least one
     * resource in this pool. Unlike {@code resources.size()}, this count is unaffected by {@code MAX_RESOURCES}
     * eviction and only advances when a previously non-producing operation yields a resource for the first time.
     */
    public synchronized long observedResourceCount() {
        return observedProducers.size();
    }

    public synchronized List<UnresolvedOperation> unresolvedOperations() {
        return exchangeRecorder.unresolvedOperations();
    }

    public synchronized boolean hasSucceededWithUnmodifiedRequest(String path, HttpMethod method) {
        return exchangeRecorder.hasSucceededWithUnmodifiedRequest(path, method);
    }

    /**
     * Checks whether all path parameters of the given path can currently be resolved from active resources.
     *
     * @param path the contract path to check
     * @return true when the path has no parameters or every parameter resolves to an active resource
     */
    public synchronized boolean hasLiveResourceFor(String path) {
        if (StringUtils.isBlank(path)) {
            return true;
        }
        List<String> variables = new ArrayList<>(OpenApiUtils.getPathVariables(path));
        if (variables.isEmpty()) {
            return true;
        }
        Map<String, ResourceInstance> requestBindings = new LinkedHashMap<>();
        ResourceInstance[] pathBoundResource = new ResourceInstance[1];
        String normalizedPath = normalizeTemplatePath(path);
        String parentCollectionPath = directParentCollectionPath(normalizedPath);
        boolean parentCollectionProduced = parentCollectionPath != null && isObservedProducerPath(parentCollectionPath);
        for (int i = variables.size() - 1; i >= 0; i--) {
            String variable = variables.get(i);
            TargetField target = new TargetField(variable, variable, RequestTarget.Location.PATH, ValueShape.STRING);
            String bindingKey = ResourceSemanticNaming.bindingKey(path, target);
            ResourceInstance bound = requestBindings.getOrDefault(bindingKey, pathBoundResource[0]);
            boolean boundOnly = bound != null && bound.values().containsKey(variable);
            ResolvedValue resolved = enricher.resolve(path, target, bound, boundOnly, null, null).orElse(null);
            boolean leafVariable = i == variables.size() - 1;
            if (!isLiveResolution(resolved, path, target)
                    || (leafVariable && parentCollectionProduced && !isAllowedLeafProducer(resolved, parentCollectionPath, normalizedPath))) {
                return false;
            }
            requestBindings.put(bindingKey, resolved.resource());
            if (pathBoundResource[0] == null) {
                pathBoundResource[0] = resolved.resource();
            }
        }
        return true;
    }

    private boolean isLiveResolution(ResolvedValue resolved, String path, TargetField target) {
        return resolved != null
                && correlationFeedbackScore(resolved.resource(), resolved.storedValue().sourceLocation(), path, target) >= 0;
    }

    private static boolean isAllowedLeafProducer(ResolvedValue resolved, String parentCollectionPath, String itemPath) {
        String sourcePath = normalizeTemplatePath(resolved.resource().sourcePath());
        return isAllowedLeafProducerSourcePath(sourcePath, parentCollectionPath, itemPath);
    }

    private boolean isObservedProducerPath(String candidatePath) {
        return observedProducers.stream().anyMatch(entry -> {
            int space = entry.indexOf(' ');
            return space >= 0 && candidatePath.equals(normalizeTemplatePath(entry.substring(space + 1)));
        });
    }

    private static boolean isAllowedLeafProducerSourcePath(String sourcePath, String parentCollectionPath, String itemPath) {
        if (sourcePath == null || sourcePath.equals(parentCollectionPath) || sourcePath.equals(itemPath)) {
            return true;
        }
        String parentActionSegment = singleLiteralSubSegment(sourcePath, parentCollectionPath);
        if (parentActionSegment != null) {
            return true;
        }
        String itemSubSegment = singleLiteralSubSegment(sourcePath, itemPath);
        return itemSubSegment != null && !ResourceSemanticNaming.isPlural(itemSubSegment);
    }

    private static String singleLiteralSubSegment(String sourcePath, String prefixPath) {
        if (prefixPath == null || !sourcePath.startsWith(prefixPath + "/")) {
            return null;
        }
        String tail = sourcePath.substring(prefixPath.length() + 1);
        if (tail.isEmpty() || tail.contains("/") || tail.startsWith("{")) {
            return null;
        }
        return tail;
    }

    private static String normalizeTemplatePath(String path) {
        if (path == null) {
            return null;
        }
        return path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
    }

    private static String directParentCollectionPath(String path) {
        String trimmed = normalizeTemplatePath(path);
        if (trimmed == null) {
            return null;
        }
        int lastSlash = trimmed.lastIndexOf('/');
        if (lastSlash <= 0 || !trimmed.startsWith("{", lastSlash + 1)) {
            return null;
        }
        return trimmed.substring(0, lastSlash);
    }

    public synchronized List<SuccessfulExchange> successfulExchanges(String path, HttpMethod method) {
        return exchangeRecorder.successfulExchanges(path, method);
    }

    public synchronized Optional<String> alternativePathParameterValue(String targetPath, String parameterName,
                                                                       String currentValue) {
        return enricher.alternativePathParameterValue(targetPath, parameterName, currentValue);
    }

    public synchronized void discard(ResolvedRequest resolvedRequest) {
        pendingCorrelationSources.remove(resolvedRequest);
    }

    private String effectiveJsonPayload(CatsRequest request, ResolvedRequest resolvedRequest) {
        return ResourceValueExtractor.effectiveJsonPayload(
                request.getPayload(), resolvedRequest != null ? resolvedRequest.payload() : null);
    }

    private void updateCorrelationFeedback(ServiceData data, CatsResponse response, ResolvedRequest resolvedRequest) {
        if (resolvedRequest == null) {
            return;
        }
        Map<ResourceCorrelation, Long> correlationSources = pendingCorrelationSources.remove(resolvedRequest);
        if (correlationSources == null || correlationSources.isEmpty()) {
            return;
        }
        int adjustment = feedbackAdjustment(data, response.getResponseCode(), correlationSources.size());
        if (adjustment == 0) {
            return;
        }
        List<String> pathVariables = new ArrayList<>(OpenApiUtils.getPathVariables(data.getRelativePath()));
        String leafPathVar = pathVariables.isEmpty() ? null : pathVariables.getLast();
        Set<CorrelationFeedbackKey> keys = new LinkedHashSet<>();
        Set<PairFeedbackKey> pairKeys = new LinkedHashSet<>();
        correlationSources.forEach((correlation, resourceSequence) -> {
            if (adjustment < 0 && pathVariables.size() > 1 &&
                    correlation.getTarget().location() == RequestTarget.Location.PATH &&
                    !correlation.getTarget().name().equalsIgnoreCase(leafPathVar)) {
                return;
            }
            keys.add(new CorrelationFeedbackKey(resourceSequence, data.getRelativePath(), correlation.getTarget()));
            if (correlation.getSourcePath() != null && correlation.getSourceLocation() != null) {
                pairKeys.add(new PairFeedbackKey(correlation.getSourcePath(), correlation.getSourceLocation(),
                        data.getRelativePath(), correlation.getTarget()));
            }
        });
        keys.forEach(key -> updateCorrelationFeedback(key, adjustment));
        pairKeys.forEach(pairKey -> updatePairFeedback(pairKey, adjustment));
    }

    private int feedbackAdjustment(ServiceData data, int responseCode, int correlatedTargetsCount) {
        if (ResponseCodeFamily.is2xxCode(responseCode)) {
            return SUCCESS_REWARD;
        }
        if (ResourceValueExtractor.isFuzzedRequest(data)) {
            return 0;
        }
        return switch (responseCode) {
            case 404, 410 -> NOT_FOUND_PENALTY;
            case 409, 422 -> CONFLICT_PENALTY;
            case 400 -> (correlatedTargetsCount == 1 && ResourceValueExtractor.isSingleInputRequest(data)) ||
                    (data.getHttpMethod() == HttpMethod.DELETE && data.getQueryParams().isEmpty())
                    ? CONFLICT_PENALTY : 0;
            default -> 0;
        };
    }

    private void updateCorrelationFeedback(CorrelationFeedbackKey key, int adjustment) {
        correlationFeedback.compute(key, (_, current) -> {
            int previous = Optional.ofNullable(current).orElse(0);
            if (adjustment > 0) {
                return Math.min(MAX_FEEDBACK_REWARD, Math.max(0, previous) + adjustment);
            }
            return Math.max(MIN_FEEDBACK_PENALTY, Math.min(0, previous) + adjustment);
        });
        while (correlationFeedback.size() > MAX_CORRELATION_FEEDBACK) {
            correlationFeedback.remove(correlationFeedback.keySet().iterator().next());
        }
    }

    private void updatePairFeedback(PairFeedbackKey key, int adjustment) {
        pairFeedback.compute(key, (_, current) -> {
            int previous = Optional.ofNullable(current).orElse(0);
            if (adjustment > 0) {
                return Math.min(MAX_FEEDBACK_REWARD, Math.max(0, previous) + adjustment);
            }
            return Math.max(MIN_FEEDBACK_PENALTY, Math.min(0, previous) + adjustment);
        });
        while (pairFeedback.size() > MAX_CORRELATION_FEEDBACK) {
            pairFeedback.remove(pairFeedback.keySet().iterator().next());
        }
    }

    private int correlationFeedbackScore(ResourceInstance resource, String sourceLocation,
                                         String targetPath, TargetField target) {
        RequestTarget reqTarget = new RequestTarget(target.location(), target.path());
        CorrelationFeedbackKey key = new CorrelationFeedbackKey(resource.sequence(), targetPath, reqTarget);
        int instanceScore = correlationFeedback.getOrDefault(key, 0);
        int pairScore = sourceLocation == null ? 0 : pairFeedback.getOrDefault(
                new PairFeedbackKey(resource.sourcePath(), sourceLocation, targetPath, reqTarget), 0);
        return Math.clamp((long) instanceScore + pairScore, MIN_FEEDBACK_PENALTY, MAX_FEEDBACK_REWARD);
    }

    /**
     * Result of applying runtime resource correlations to request data.
     */
    public record ResolvedRequest(String payload, String pathParamsPayload, List<ResourceCorrelation> correlations) {
        public ResolvedRequest {
            correlations = List.copyOf(correlations);
        }
    }

    public record ResolvedHeaders(List<KeyValuePair<String, Object>> headers, List<ResourceCorrelation> correlations) {
        public ResolvedHeaders {
            headers = List.copyOf(headers);
            correlations = List.copyOf(correlations);
        }
    }

    /**
     * Small in-memory evidence snapshot for second-phase checks. Request headers are never copied into this record.
     * The effective status describes the outcome, and the wire status preserves the HTTP semantics.
     */
    public record SuccessfulExchange(String path, HttpMethod method, String url, String requestBody,
                                     int status, int wireStatus, String responseBody, String location, String etag) {
        public SuccessfulExchange(String path, HttpMethod method, String url, String requestBody,
                                  int status, String responseBody, String location, String etag) {
            this(path, method, url, requestBody, status, status, responseBody, location, etag);
        }

        @Override
        public String toString() {
            return "SuccessfulExchange[method=%s, path=%s, status=%d]".formatted(method, path, status);
        }
    }

    /**
     * Why an identifier parameter is considered unresolved.
     */
    public enum UnresolvedReason {
        /**
         * No matching value was captured from earlier successful responses.
         */
        NO_VALUE_CAPTURED,
        /**
         * Values reused from earlier responses always returned 404 or 410.
         */
        CAPTURED_VALUES_NOT_FOUND
    }

    /**
     * Aggregated outcome of the unmodified requests sent to an operation.
     */
    public record OperationOutcome(String path, HttpMethod method, int requests, int successes,
                                   Map<Integer, Integer> statusCodes) {
        public OperationOutcome {
            statusCodes = Collections.unmodifiableMap(new LinkedHashMap<>(statusCodes));
        }
    }

    /**
     * An identifier parameter that could not be resolved at runtime.
     */
    public record UnresolvedParameter(RequestTarget target, UnresolvedReason reason, OperationOutcome producer) {
    }

    /**
     * An operation that never succeeded and depends on unresolved identifier parameters.
     */
    public record UnresolvedOperation(OperationOutcome outcome, List<UnresolvedParameter> parameters) {
    }

    private record CorrelationFeedbackKey(long resourceSequence, String targetPath, RequestTarget target) {
    }

    private record PairFeedbackKey(String sourcePath, String sourceLocation, String targetPath, RequestTarget target) {
    }
}
