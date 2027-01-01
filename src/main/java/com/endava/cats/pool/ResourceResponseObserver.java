package com.endava.cats.pool;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.RequestTarget;
import com.google.gson.JsonObject;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Extracts resource value maps and deletion signals from completed HTTP responses for {@link RuntimeResourcePool}.
 */
final class ResourceResponseObserver {
    private static final Pattern RESPONSE_ROOT_PREFIX = Pattern.compile("^\\$(?:\\[\\d*])?\\.");
    private static final Pattern ARRAY_INDEX_SEGMENT = Pattern.compile("\\[\\d*]");

    private record ResponseObjectContext(ServiceData data, CatsResponse response, Map<String, StoredValue> pathValues,
                                         List<JsonObject> requestObjects, boolean singleResponseObject,
                                         boolean alignedRequestObjects, StoredValue locationIdentifier,
                                         String collectionResource, String inferredCollectionKey) {
    }

    private ResourceResponseObserver() {
    }

    static void observe(ServiceData data, String effectiveRequestPayload,
                        CatsResponse response, Map<String, StoredValue> pathValues,
                        BiConsumer<Map<String, StoredValue>, Boolean> resourceAdder,
                        Runnable deletionHandler) {
        List<JsonObject> requestObjects = unfuzzedRequestObjects(data, effectiveRequestPayload);
        if (response.isBodyTruncated()) {
            addFromLocation(data, response, pathValues, requestObjects, resourceAdder, deletionHandler);
            return;
        }
        if (isUnmatchedCollectionGet(data, response)) {
            addResourceFromReusableIndicators(data, response, pathValues, resourceAdder);
            return;
        }
        observeResponseObjects(data, effectiveRequestPayload, response, pathValues, requestObjects, resourceAdder, deletionHandler);
    }

    static String normalizeFieldPath(String fieldPath) {
        if (StringUtils.isBlank(fieldPath)) {
            return "";
        }
        String strippedRoot = RESPONSE_ROOT_PREFIX.matcher(fieldPath.trim()).replaceFirst("");
        String normalized = ARRAY_INDEX_SEGMENT.matcher(strippedRoot).replaceAll("").replace('#', '.');
        return normalized.toLowerCase(Locale.ROOT);
    }

    private static List<JsonObject> unfuzzedRequestObjects(ServiceData data, String effectiveRequestPayload) {
        return data.hasRequestBody() && !ResourceValueExtractor.isRequestBodyFuzzed(data)
                ? ResourceValueExtractor.requestObjects(effectiveRequestPayload) : List.of();
    }

    private static boolean isUnmatchedCollectionGet(ServiceData data, CatsResponse response) {
        return data.getHttpMethod() == HttpMethod.GET &&
                (!ResourceSemanticNaming.isCollectionPath(data.getRelativePath()) ||
                        !ResourceValueExtractor.isCollectionResponse(response.getBody()));
    }

    private static void addResourceFromReusableIndicators(ServiceData data, CatsResponse response,
                                                          Map<String, StoredValue> pathValues,
                                                          BiConsumer<Map<String, StoredValue>, Boolean> resourceAdder) {
        boolean reusableHeaders = ResourceValueExtractor.collectResponseHeaders(response, pathValues);
        boolean reusableItemPath = !ResourceSemanticNaming.isCollectionPath(data.getRelativePath()) && !pathValues.isEmpty();
        boolean fuzzed = ResourceValueExtractor.isFuzzedRequest(data);
        if (ResourceSemanticNaming.isCollectionPath(data.getRelativePath())
                && ResourceValueExtractor.collectRootObjectPrimitives(response.getBody(), pathValues)) {
            removeMutatedResponseValues(data, pathValues);
            if (!pathValues.isEmpty()) {
                resourceAdder.accept(pathValues, fuzzed);
                return;
            }
        }
        if (reusableHeaders || reusableItemPath) {
            resourceAdder.accept(pathValues, fuzzed);
        }
    }

    private static void observeResponseObjects(ServiceData data, String effectiveRequestPayload,
                                               CatsResponse response, Map<String, StoredValue> pathValues,
                                               List<JsonObject> requestObjects,
                                               BiConsumer<Map<String, StoredValue>, Boolean> resourceAdder,
                                               Runnable deletionHandler) {
        List<ResponseObject> responseObjects = ResourceValueExtractor.responseObjects(
                response.getBody(), data.getHttpMethod() == HttpMethod.GET);
        if (responseObjects.isEmpty()) {
            addFromLocation(data, response, pathValues, requestObjects, resourceAdder, deletionHandler);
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
                resourceAdder.accept(collectResponseObjectValues(context, responseObject, i), fuzzedRequest);
            } else if (singleResponseObject && !pathValues.isEmpty() && data.getHttpMethod() != HttpMethod.GET) {
                deletionHandler.run();
            }
        }
        if (!singleResponseObject) {
            Map<String, StoredValue> headerValues = new LinkedHashMap<>(pathValues);
            if (ResourceValueExtractor.collectResponseHeaders(response, headerValues)) {
                resourceAdder.accept(headerValues, fuzzedRequest);
            }
        }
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

    private static Map<String, StoredValue> collectResponseObjectValues(ResponseObjectContext context,
                                                                        ResponseObject responseObject, int index) {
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
        if (!mutatedPaths.isEmpty()) {
            values.entrySet().removeIf(entry -> isMutatedResponseValue(entry, mutatedPaths));
        }
    }

    private static boolean isMutatedResponseValue(Map.Entry<String, StoredValue> entry, Set<String> mutatedPaths) {
        if (!entry.getValue().sourceLocation().startsWith("response.body.")) {
            return false;
        }
        String responsePath = normalizeFieldPath(entry.getKey());
        return mutatedPaths.stream()
                .anyMatch(mutated -> responsePath.equals(mutated) || responsePath.startsWith(mutated + "."));
    }

    private static void assignFallbackIdentifier(String relativePath, Optional<StoredValue> locationIdentifier,
                                                 Map<String, StoredValue> values) {
        if (ResourceValueExtractor.hasResourceIdentifier(values, relativePath)) {
            return;
        }
        locationIdentifier.or(() -> ResourceValueExtractor.wrapperIdentifier(values))
                .ifPresent(value -> values.put("id", value));
    }

    private static void addFromLocation(ServiceData data, CatsResponse response,
                                        Map<String, StoredValue> pathValues, List<JsonObject> requestObjects,
                                        BiConsumer<Map<String, StoredValue>, Boolean> resourceAdder,
                                        Runnable deletionHandler) {
        if (requestObjects.size() == 1 && ResourceSemanticNaming.hasInactiveLifecycleState(requestObjects.getFirst())) {
            if (!pathValues.isEmpty() && data.getHttpMethod() != HttpMethod.GET) {
                deletionHandler.run();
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
        resourceAdder.accept(values, ResourceValueExtractor.isFuzzedRequest(data));
    }
}
