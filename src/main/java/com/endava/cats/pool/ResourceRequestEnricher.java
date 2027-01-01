package com.endava.cats.pool;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.strategy.FieldReplacement;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.WordUtils;
import com.google.common.base.Suppliers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntBiFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Resolves and enriches request payloads, path parameters, and headers using active resources in {@link RuntimeResourcePool}.
 */
final class ResourceRequestEnricher {
    private static final int MIN_FEEDBACK_PENALTY = -5_000;
    private static final Pattern RESPONSE_ARRAY_ROOT = Pattern.compile("^\\$(?:\\.[^.\\[]+)?\\[\\]\\.");

    private final FilesArguments filesArguments;
    private final List<ResourceInstance> resources;
    private final ToIntBiFunction<ResourceInstance, FeedbackLookup> feedbackLookup;
    private final AliasMatcherIndex matcherIndex;

    record FeedbackLookup(String targetPath, TargetField target, String sourceLocation) {
    }

    ResourceRequestEnricher(FilesArguments filesArguments,
                            List<ResourceInstance> resources,
                            ToIntBiFunction<ResourceInstance, FeedbackLookup> feedbackLookup) {
        this.filesArguments = filesArguments;
        this.resources = resources;
        this.feedbackLookup = feedbackLookup;
        this.matcherIndex = new AliasMatcherIndex(resources);
    }

    void register(ResourceInstance resource) {
        matcherIndex.register(resource);
    }

    void clear() {
        matcherIndex.clear();
    }

    String enrichJson(String json, ServiceData data, List<ResourceCorrelation> correlations,
                      Map<ResourceCorrelation, Long> correlationSources,
                      Map<String, ResourceInstance> requestBindings, boolean pathParametersPayload) {
        JsonElement parsedJson = parseJsonOrNull(json);
        if (parsedJson == null || (!parsedJson.isJsonObject() && !parsedJson.isJsonArray())) {
            if (!pathParametersPayload && data.hasRequestBody()) {
                Optional<String> rootScalar = enrichRootScalarBody(json, data, correlations, correlationSources);
                if (rootScalar.isPresent()) {
                    return rootScalar.get();
                }
            }
            return json;
        }

        List<TargetField> targets = orderPathTargetsLeafFirst(
                reusableTargets(parsedJson, data, pathParametersPayload), data.getRelativePath());
        if (targets.isEmpty()) {
            return json;
        }
        boolean checkFuzzerDiff = !pathParametersPayload && StringUtils.isNotBlank(data.getOriginalPayload()) &&
                !data.getOriginalPayload().equals(data.getPayload());
        JsonElement originalRoot = checkFuzzerDiff ? parseJsonOrNull(data.getOriginalPayload()) : null;
        JsonElement payloadRoot = checkFuzzerDiff ? parseJsonOrNull(data.getPayload()) : null;

        EnrichmentSession session = new EnrichmentSession(data, correlations, correlationSources,
                requestBindings, originalRoot, payloadRoot);
        DocumentContext document = JsonPath.parse(json);
        boolean replaced = false;
        for (TargetField target : targets) {
            replaced |= enrichTargetField(document, target, session);
        }
        return replaced ? document.jsonString() : json;
    }

    private static final class EnrichmentSession {
        private final ServiceData data;
        private final List<ResourceCorrelation> correlations;
        private final Map<ResourceCorrelation, Long> correlationSources;
        private final Map<String, ResourceInstance> requestBindings;
        private final JsonElement originalRoot;
        private final JsonElement payloadRoot;
        private ResourceInstance pathBoundResource;

        private EnrichmentSession(ServiceData data, List<ResourceCorrelation> correlations,
                                  Map<ResourceCorrelation, Long> correlationSources,
                                  Map<String, ResourceInstance> requestBindings,
                                  JsonElement originalRoot, JsonElement payloadRoot) {
            this.data = data;
            this.correlations = correlations;
            this.correlationSources = correlationSources;
            this.requestBindings = requestBindings;
            this.originalRoot = originalRoot;
            this.payloadRoot = payloadRoot;
        }
    }

    private static JsonElement parseJsonOrNull(String json) {
        if (StringUtils.isBlank(json)) {
            return null;
        }
        String trimmed = json.trim();
        char first = trimmed.charAt(0);
        if (first != '{' && first != '[') {
            return null;
        }
        try {
            return JsonUtils.parseAsJsonElement(trimmed);
        } catch (RuntimeException _) {
            return null;
        }
    }

    /**
     * Replaces the value of a field with a reusable one, when there is any.
     *
     * @return true if the field was replaced, even with the same value
     */
    private boolean enrichTargetField(DocumentContext document, TargetField target, EnrichmentSession session) {
        ServiceData data = session.data;
        if ((target.location() == RequestTarget.Location.PATH && !data.isReplaceUrlParams()) ||
                hasExplicitValue(data, target) || (target.location() != RequestTarget.Location.BODY && data.isSetByFlowStep(target.path())) || shouldSkipOwnPostIdentifier(data, target)) {
            return false;
        }
        String bindingKey = ResourceSemanticNaming.bindingKey(data.getRelativePath(), target);
        ResourceInstance boundResource = session.requestBindings.getOrDefault(bindingKey,
                target.location() == RequestTarget.Location.PATH ? session.pathBoundResource : null);
        boolean boundOnly = target.location() == RequestTarget.Location.PATH && boundResource != null &&
                boundResource.values().containsKey(target.name());
        Optional<ResolvedValue> resolved = resolve(data.getRelativePath(), target, boundResource, boundOnly, data.getHttpMethod(), data);
        if (resolved.isEmpty()) {
            return false;
        }
        ResolvedValue value = resolved.get();
        boolean mergeFuzzing = isFieldModifiedOrFuzzed(data, target, session.originalRoot, session.payloadRoot);
        if (mergeFuzzing && isFullReplacementMutation(target, session.originalRoot, session.payloadRoot)) {
            return false;
        }
        boolean changed;
        Object replacementValue = coerceReplacementValue(target, value.value());
        boolean preserveString = target.shape().isString();
        try {
            changed = new FieldReplacement(target.path(), FuzzingStrategy.replace().withData(replacementValue), mergeFuzzing, preserveString)
                    .replaceIn(document);
        } catch (RuntimeException _) {
            return false;
        }
        session.requestBindings.put(bindingKey, value.resource());
        if (target.location() == RequestTarget.Location.PATH && session.pathBoundResource == null) {
            session.pathBoundResource = value.resource();
        }
        if (changed || data.getHttpMethod() == HttpMethod.DELETE) {
            recordEnrichmentCorrelation(target, bindingKey, value, session);
        }
        return true;
    }

    private static Object coerceReplacementValue(TargetField target, Object rawValue) {
        if (rawValue == null) {
            return null;
        }
        if (target.shape().isString() && !(rawValue instanceof String)) {
            return String.valueOf(rawValue);
        }
        if (target.shape() == ValueShape.INTEGER_NUMBER && rawValue instanceof String str) {
            try {
                return Long.parseLong(str.trim());
            } catch (NumberFormatException _) {
                return rawValue;
            }
        }
        if (target.shape() == ValueShape.DECIMAL_NUMBER && rawValue instanceof String str) {
            try {
                return new BigDecimal(str.trim());
            } catch (NumberFormatException _) {
                return rawValue;
            }
        }
        return rawValue;
    }

    private static boolean isFieldModifiedOrFuzzed(ServiceData data, TargetField target,
                                                   JsonElement originalRoot, JsonElement payloadRoot) {
        return data.isFuzzedField(target.path(), target.location()) ||
                (originalRoot != null && payloadRoot != null &&
                        !ResourceValueExtractor.valuesAtPath(originalRoot, target.path())
                                .equals(ResourceValueExtractor.valuesAtPath(payloadRoot, target.path())));
    }

    private static boolean isFullReplacementMutation(TargetField target, JsonElement originalRoot, JsonElement payloadRoot) {
        if (originalRoot == null || payloadRoot == null) {
            return false;
        }
        List<JsonElement> origValues = ResourceValueExtractor.valuesAtPath(originalRoot, target.path());
        List<JsonElement> currValues = ResourceValueExtractor.valuesAtPath(payloadRoot, target.path());
        if (origValues.size() != 1 || currValues.size() != 1 ||
                !origValues.getFirst().isJsonPrimitive() || !currValues.getFirst().isJsonPrimitive()) {
            return false;
        }
        Object origVal = ResourceSemanticNaming.primitiveValue(origValues.getFirst().getAsJsonPrimitive());
        Object currVal = ResourceSemanticNaming.primitiveValue(currValues.getFirst().getAsJsonPrimitive());
        return FuzzingStrategy.isFullReplacementMutation(currVal, origVal);
    }

    private static void recordEnrichmentCorrelation(TargetField target, String bindingKey,
                                                    ResolvedValue value, EnrichmentSession session) {
        ResourceCorrelation correlation = ResourceCorrelation.builder()
                .sourceMethod(value.resource().sourceMethod().name())
                .sourcePath(value.resource().sourcePath())
                .sourceLocation(value.storedValue().sourceLocation())
                .target(new RequestTarget(target.location(), target.path()))
                .value(value.value())
                .build();
        session.correlations.add(correlation);
        session.correlationSources.put(correlation, value.resource().sequence());
        session.requestBindings.put(bindingKey, value.resource());
        if (target.location() == RequestTarget.Location.PATH && session.pathBoundResource == null) {
            session.pathBoundResource = value.resource();
        }
    }

    private Optional<String> enrichRootScalarBody(String json, ServiceData data, List<ResourceCorrelation> correlations,
                                                  Map<ResourceCorrelation, Long> correlationSources) {
        if (data.hasDeclaredMutation() || data.getPayloadFormat() == PayloadFormat.BINARY
                || StringUtils.isBlank(json) || StringUtils.isBlank(data.getRelativePath())) {
            return Optional.empty();
        }
        String rawTrimmed = json.trim();
        boolean quotedJsonString = rawTrimmed.length() >= 2 && rawTrimmed.startsWith("\"") && rawTrimmed.endsWith("\"");
        String trimmed = rawTrimmed.replace("\"", "");
        if (trimmed.isEmpty() || trimmed.length() > 128 || trimmed.chars().anyMatch(Character::isWhitespace)) {
            return Optional.empty();
        }
        List<String> segments = ResourceSemanticNaming.pathSegments(data.getRelativePath());
        if (segments.size() < 2 || ResourceSemanticNaming.isTemplateSegment(segments.getLast()) ||
                ResourceSemanticNaming.isTemplateSegment(segments.get(segments.size() - 2))) {
            return Optional.empty();
        }
        String parentResource = ResourceSemanticNaming.normalize(segments.get(segments.size() - 2));
        TargetField target = new TargetField(parentResource + "Id", parentResource + "Id", RequestTarget.Location.BODY, ValueShape.STRING);
        return resolve(data.getRelativePath(), target, null).map(resolved -> {
            ResourceCorrelation correlation = ResourceCorrelation.builder()
                    .sourceMethod(resolved.resource().sourceMethod().name())
                    .sourcePath(resolved.resource().sourcePath())
                    .sourceLocation(resolved.storedValue().sourceLocation())
                    .target(RequestTarget.requestBody())
                    .value(resolved.value())
                    .build();
            correlations.add(correlation);
            correlationSources.put(correlation, resolved.resource().sequence());
            String valueStr = String.valueOf(resolved.value());
            return quotedJsonString && data.getPayloadFormat() != PayloadFormat.TEXT
                    ? JsonUtils.GSON.toJson(valueStr) : valueStr;
        });
    }

    List<TargetField> reusableTargets(String json, ServiceData data, boolean pathParametersPayload) {
        JsonElement root = parseJsonOrNull(json);
        if (root == null) {
            return List.of();
        }
        return reusableTargets(root, data, pathParametersPayload);
    }

    private List<TargetField> reusableTargets(JsonElement root, ServiceData data, boolean pathParametersPayload) {
        List<String> targetSegments = data != null && data.getHttpMethod() == HttpMethod.POST
                ? ResourceSemanticNaming.pathSegments(data.getRelativePath())
                : List.of();
        TargetCollection collection = new TargetCollection(data, pathParametersPayload, targetSegments, new ArrayList<>(), new HashMap<>());
        collectReusableTargets(root, "", collection);
        return collection.targets();
    }

    /**
     * @param nameMatches whether other resources have a value for a field name, as the same names repeat in nested objects
     */
    private record TargetCollection(ServiceData data, boolean pathParametersPayload, List<String> targetSegments,
                                    List<TargetField> targets, Map<String, Boolean> nameMatches) {
    }

    private void collectReusableTargets(JsonElement element, String prefix, TargetCollection collection) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            if (!array.isEmpty()) {
                collectReusableTargets(array.get(0), prefix, collection);
            }
            return;
        }
        if (element.isJsonObject()) {
            element.getAsJsonObject().entrySet().forEach(entry -> collectEntryTarget(entry, prefix, collection));
        }
    }

    private void collectEntryTarget(Map.Entry<String, JsonElement> entry, String prefix, TargetCollection collection) {
        ServiceData data = collection.data();
        String path = prefix.isEmpty() ? entry.getKey() : prefix + "#" + entry.getKey();
        String semanticName = data.queryParamWireName(entry.getKey());
        JsonElement value = entry.getValue();
        if (value.isJsonPrimitive()) {
            if (data.isDiscriminatorOrConstantField(path, semanticName)) {
                return;
            }
            RequestTarget.Location location = targetLocation(data, path, collection.pathParametersPayload());
            if (shouldCollectPrimitiveTarget(location, path, semanticName, collection)) {
                collection.targets().add(new TargetField(path, semanticName, location,
                        ResourceSemanticNaming.valueShape(value.getAsJsonPrimitive())));
            }
        } else if (ResourceValueExtractor.isPrimitiveArray(value)) {
            collectArrayTarget(value.getAsJsonArray(), path, entry.getKey(), collection);
        } else {
            collectReusableTargets(value, path, collection);
        }
    }

    private void collectArrayTarget(JsonArray array, String path, String key, TargetCollection collection) {
        RequestTarget.Location location = targetLocation(collection.data(), path, collection.pathParametersPayload());
        String semanticName = collection.data().queryParamWireName(key);
        if ((array.size() <= 1 || !collection.data().isUniqueItemsArrayField(path, location))
                && isParameterOrIdentifier(location, path, semanticName)) {
            collection.targets().add(new TargetField(path, semanticName, location,
                    ResourceSemanticNaming.valueShape(array.get(0).getAsJsonPrimitive())));
        }
    }

    private boolean shouldCollectPrimitiveTarget(RequestTarget.Location location, String path, String key, TargetCollection collection) {
        if (ResourceSemanticNaming.isPerRequestTraceKey(key)) {
            return false;
        }
        return isParameterOrIdentifier(location, path, key) || collection.nameMatches().computeIfAbsent(key,
                _ -> hasSiblingPostValue(collection.targetSegments(), key) || hasMatchingResourceCollection(collection.targetSegments(), key));
    }

    /** The fields of query objects are only reused when they are identifiers, like the ones of bodies. */
    private static boolean isParameterOrIdentifier(RequestTarget.Location location, String path, String key) {
        return (location != RequestTarget.Location.BODY && !path.contains("#")) ||
                ResourceSemanticNaming.isIdentifierName(key);
    }

    private RequestTarget.Location targetLocation(ServiceData data, String path, boolean pathParametersPayload) {
        String name = StringUtils.substringBefore(path, "#");
        if (pathParametersPayload || !data.hasRequestBody()) {
            if (data.isAliasedQueryParam(name)) {
                return RequestTarget.Location.QUERY;
            }
            if (OpenApiUtils.getPathVariables(data.getRelativePath()).stream().anyMatch(name::equalsIgnoreCase)) {
                return RequestTarget.Location.PATH;
            }
            if (data.getQueryParams() != null && data.getQueryParams().stream().anyMatch(name::equalsIgnoreCase)) {
                return RequestTarget.Location.QUERY;
            }
        }
        return RequestTarget.Location.BODY;
    }

    boolean hasExplicitValue(ServiceData data, TargetField target) {
        if (filesArguments == null) {
            return false;
        }
        String locationPrefix = target.location() == RequestTarget.Location.PATH ? "path#"
                : target.location() == RequestTarget.Location.QUERY ? "query#" : "";
        boolean nested = target.path().contains("#");
        String urlName = nested ? target.path() : target.name();
        boolean hasRefData = FilesArguments.resolveRefData(filesArguments, data.getRelativePath(), data.getHttpMethod())
                .keySet().stream()
                .map(key -> key.replace('.', '#'))
                .anyMatch(key -> key.equalsIgnoreCase(target.path())
                        || (!locationPrefix.isEmpty() && key.equalsIgnoreCase(locationPrefix + urlName))
                        || (target.location() == RequestTarget.Location.QUERY
                                && data.isAliasedQueryParam(target.path())
                                && key.equalsIgnoreCase(target.name())));
        if (hasRefData) {
            return true;
        }
        if (target.location() == RequestTarget.Location.PATH && !filesArguments.isNotUrlParam(target.name())) {
            return true;
        }
        return target.location() == RequestTarget.Location.QUERY && !nested &&
                filesArguments.getAdditionalQueryParamsForPath(data.getRelativePath()).keySet().stream()
                        .anyMatch(key -> key.equalsIgnoreCase(target.name()));
    }

    boolean hasExplicitHeader(ServiceData data, String name) {
        return FilesArguments.resolveHeaders(filesArguments, data.getRelativePath(), data.getHttpMethod())
                .keySet().stream().anyMatch(name::equalsIgnoreCase);
    }

    boolean shouldSkipOwnPostIdentifier(ServiceData data, TargetField target) {
        if (data.getHttpMethod() != HttpMethod.POST || target.location() != RequestTarget.Location.BODY) {
            return false;
        }
        Set<String> targetAliases = ResourceSemanticNaming.semanticAliases(target.path(), target.name());
        boolean topLevelIdentifier = !target.path().contains("#") &&
                ResourceSemanticNaming.SIMPLE_IDENTIFIERS.contains(ResourceSemanticNaming.normalize(target.name()));
        return topLevelIdentifier ||
                ResourceSemanticNaming.primaryResourceIdentifierAliases(data.getRelativePath()).stream()
                        .anyMatch(targetAliases::contains);
    }

    Optional<ResolvedValue> resolve(String targetPath, TargetField target, ResourceInstance boundResource) {
        return resolve(targetPath, target, boundResource, false, null);
    }

    Optional<ResolvedValue> resolve(String targetPath, TargetField target, ResourceInstance boundResource,
                                    boolean boundOnly) {
        return resolve(targetPath, target, boundResource, boundOnly, null);
    }

    private record ResolutionQuery(String targetPath, TargetField target, AliasMatcherIndex.Matcher matcher,
                                   ResourceInstance boundResource, boolean boundOnly, HttpMethod targetMethod,
                                   boolean destructivePathTarget, Set<String> protectedSelfValues,
                                   ServiceData data, Supplier<Predicate<StoredValue>> acceptedValues) {
        ResourceSemanticNaming.TargetMatchContext matchCtx() {
            return matcher.context();
        }
    }

    private record RankedCandidate(ResolvedValue value, int quality) {
        static final RankedCandidate NONE = new RankedCandidate(null, Integer.MIN_VALUE);

        RankedCandidate pickBetter(ResolvedValue candidate, int candidateQuality) {
            return isBeatenBy(candidate, candidateQuality) ? new RankedCandidate(candidate, candidateQuality) : this;
        }

        /** Only checks candidates which would be picked, as comparing them is much faster than validating them. */
        RankedCandidate pickBetter(ResolvedValue candidate, int candidateQuality, Predicate<StoredValue> accepted) {
            return isBeatenBy(candidate, candidateQuality) && accepted.test(candidate.storedValue())
                    ? new RankedCandidate(candidate, candidateQuality) : this;
        }

        private boolean isBeatenBy(ResolvedValue candidate, int candidateQuality) {
            return candidateQuality > quality || (candidateQuality == quality && isHigherRanked(candidate, value));
        }

        private static boolean isHigherRanked(ResolvedValue candidate, ResolvedValue currentBest) {
            if (currentBest == null) {
                return true;
            }
            if (candidate.score() != currentBest.score()) {
                return candidate.score() > currentBest.score();
            }
            return candidate.resource().sequence() > currentBest.resource().sequence();
        }
    }

    Optional<ResolvedValue> resolve(String targetPath, TargetField target, ResourceInstance boundResource,
                                    boolean boundOnly, HttpMethod targetMethod) {
        return resolve(targetPath, target, boundResource, boundOnly, targetMethod, null);
    }

    Optional<ResolvedValue> resolve(String targetPath, TargetField target, ResourceInstance boundResource,
                                    boolean boundOnly, HttpMethod targetMethod, ServiceData data) {
        AliasMatcherIndex.Matcher matcher = matcherIndex.matcherFor(targetPath, target);
        boolean destructivePathTarget = target.location() == RequestTarget.Location.PATH &&
                (targetMethod == HttpMethod.DELETE || targetMethod == HttpMethod.PUT || targetMethod == HttpMethod.PATCH);
        Set<String> protectedSelfValues = destructivePathTarget ? selfIdentityValues(matcher.context().targetPathSegments()) : Set.of();
        ResolutionQuery query = new ResolutionQuery(targetPath, target, matcher,
                boundResource, boundOnly, targetMethod, destructivePathTarget, protectedSelfValues, data,
                Suppliers.memoize(() -> acceptedValues(data, target)));

        RankedCandidate best = RankedCandidate.NONE;
        for (ResourceInstance resource : resources) {
            if (isResourceEligibleForResolve(resource, query)) {
                best = evaluateResourceForResolve(resource, query, best);
            }
        }
        if (best.value() == null && target.location() == RequestTarget.Location.PATH && !boundOnly &&
                !(query.targetMethod() == HttpMethod.DELETE && query.data() != null && query.data().hasDeclaredMutation())) {
            best = evaluateChildPathFallbacks(query, best);
        }
        return Optional.ofNullable(best.value());
    }

    /**
     * Prepares the checks which depend on the schema of the field, so that the schema is only looked up once for all stored values.
     */
    private static Predicate<StoredValue> acceptedValues(ServiceData data, TargetField target) {
        if (data == null) {
            return _ -> true;
        }
        Predicate<Object> allowed = data.allowedFieldValues(target.path(), target.location());
        boolean base64 = data.isBase64Field(target.path(), target.location());
        return value -> !(base64 && isUnpaddedRequestText(value)) && allowed.test(value.value());
    }

    private boolean isResourceEligibleForResolve(ResourceInstance resource, ResolutionQuery query) {
        if (!resource.active()) {
            return false;
        }
        if (query.boundOnly() && (query.boundResource() == null || resource.sequence() != query.boundResource().sequence())) {
            return false;
        }
        return !query.destructivePathTarget() || !isSelfIdentityGetResource(resource);
    }

    private RankedCandidate evaluateResourceForResolve(ResourceInstance resource, ResolutionQuery query,
                                                       RankedCandidate currentBest) {
        List<StoredValue> matchingValues = resource.valuesWithAnyAlias(query.matcher().matchingAliases());
        if (matchingValues.isEmpty()) {
            return currentBest;
        }
        int affinityScore = computeAffinityScore(resource, query);
        int srcPriority = sourcePriority(resource);
        RankedCandidate best = currentBest;
        for (StoredValue value : matchingValues) {
            best = evaluateStoredValueForResolve(resource, value, affinityScore, srcPriority, query, best);
        }
        return best;
    }

    private static int computeAffinityScore(ResourceInstance resource, ResolutionQuery query) {
        int affinityScore = ResourceSemanticNaming.pathAffinity(
                resource.pathSegments(), query.matchCtx().targetPathSegments()) * 1_000;
        if (query.targetMethod() == HttpMethod.DELETE && resource.sourceMethod() == HttpMethod.POST &&
                !Collections.disjoint(resource.resourceNameForms(), query.matchCtx().targetResourceForms())) {
            affinityScore += 1_500;
        }
        return affinityScore;
    }

    private RankedCandidate evaluateStoredValueForResolve(ResourceInstance resource, StoredValue value,
                                                          int affinityScore, int srcPriority,
                                                          ResolutionQuery query, RankedCandidate currentBest) {
        if (!query.protectedSelfValues().isEmpty() && query.protectedSelfValues().contains(String.valueOf(value.value()))) {
            return currentBest;
        }
        boolean fromBody = value.sourceLocation().startsWith("response.body.")
                || value.sourceLocation().startsWith("request.body.");
        if (query.target().location() == RequestTarget.Location.PATH &&
                fromBody &&
                resource.values().containsKey(query.target().name()) &&
                !value.aliases().contains(ResourceSemanticNaming.normalize(query.target().name()))) {
            return currentBest;
        }
        ResourceSemanticNaming.NameMatch match = query.matcher().match(value);
        int similarity = matchedSimilarity(match, value, query.target(), query.matchCtx());
        if (similarity == 0 || isIncompatiblePrimitiveType(query.target(), value)
                || isInvalidPathValue(query.target(), value)) {
            return currentBest;
        }
        int feedback = feedbackScore(resource, value, query.targetPath(), query.target());
        int score = affinityScore +
                similarity * 5 +
                Math.min(50, match.specificity()) * 10 +
                srcPriority + storedValuePriority(value) + feedback;
        ResolvedValue candidate = new ResolvedValue(resource, value, score);
        int quality = candidateQuality(candidate, match, feedback, query.target(), query.matchCtx(), query.boundResource());
        return currentBest.pickBetter(candidate, quality, query.acceptedValues().get());
    }

    /**
     * Base64 without padding is only reused when the API returned it: in an earlier request it is most likely ordinary text.
     */
    private static boolean isUnpaddedRequestText(StoredValue value) {
        return value.sourceLocation().startsWith("request.") && String.valueOf(value.value()).length() % 4 != 0;
    }

    private static boolean isInvalidPathValue(TargetField target, StoredValue value) {
        if (target.location() != RequestTarget.Location.PATH) {
            return false;
        }
        if (value.value() == null) {
            return true;
        }
        String text = String.valueOf(value.value()).trim();
        return text.isEmpty() || ".".equals(text) || "..".equals(text);
    }

    private static boolean isIncompatiblePrimitiveType(TargetField target, StoredValue value) {
        if ((target.shape() == ValueShape.BOOLEAN) != (value.shape() == ValueShape.BOOLEAN)) {
            return true;
        }
        boolean strictNumericTarget = target.location() == RequestTarget.Location.BODY
                || (value.sourceLocation() != null && value.sourceLocation().startsWith("request."));
        if (target.shape() == ValueShape.INTEGER_NUMBER) {
            if (value.shape() == ValueShape.DECIMAL_NUMBER || value.shape() == ValueShape.DECIMAL_STRING) {
                return true;
            }
            if (!value.shape().isNumeric() && strictNumericTarget) {
                return true;
            }
        }
        return target.shape() == ValueShape.DECIMAL_NUMBER && !value.shape().isNumeric() && strictNumericTarget;
    }

    private RankedCandidate evaluateChildPathFallbacks(ResolutionQuery query, RankedCandidate currentBest) {
        RankedCandidate best = currentBest;
        int targetLevel = targetParameterLevel(query.targetPath(), query.target().name());
        for (ResolvedValue candidate : childPathFallbackCandidates(
                query.matchCtx().targetPathSegments(), targetLevel, query.boundResource())) {
            if (isIncompatiblePrimitiveType(query.target(), candidate.storedValue())
                    || isInvalidPathValue(query.target(), candidate.storedValue())) {
                continue;
            }
            int feedback = feedbackScore(candidate.resource(), candidate.storedValue(), query.targetPath(), query.target());
            ResourceSemanticNaming.NameMatch match = query.matcher().match(candidate.storedValue());
            int quality = candidateQuality(candidate, match, feedback, query.target(), query.matchCtx(), query.boundResource());
            best = best.pickBetter(candidate, quality, query.acceptedValues().get());
        }
        return best;
    }

    private record AlternativeQuery(String targetPath, TargetField target, AliasMatcherIndex.Matcher matcher,
                                    String currentValue, boolean canSkipByDirectAlias) {
        ResourceSemanticNaming.TargetMatchContext matchCtx() {
            return matcher.context();
        }
    }

    Optional<String> alternativePathParameterValue(String targetPath, String parameterName, String currentValue) {
        if (StringUtils.isBlank(targetPath) || StringUtils.isBlank(parameterName) || StringUtils.isBlank(currentValue)) {
            return Optional.empty();
        }
        TargetField target = new TargetField(parameterName, parameterName, RequestTarget.Location.PATH,
                ResourceSemanticNaming.stringShape(currentValue));
        AliasMatcherIndex.Matcher matcher = matcherIndex.matcherFor(targetPath, target);
        ResourceSemanticNaming.TargetMatchContext matchCtx = matcher.context();
        boolean canSkipByDirectAlias = matchCtx.digitMatchResource() == null && matchCtx.singleWordTargetPrefix() == null;
        AlternativeQuery query = new AlternativeQuery(targetPath, target, matcher, currentValue, canSkipByDirectAlias);

        RankedCandidate best = RankedCandidate.NONE;
        for (ResourceInstance resource : resources) {
            if (isResourceEligibleForAlternative(resource, query)) {
                int affinityScore = ResourceSemanticNaming.pathAffinity(
                        resource.pathSegments(), matchCtx.targetPathSegments()) * 1_000;
                int srcPriority = sourcePriority(resource);
                for (StoredValue value : resource.values().values()) {
                    best = evaluateStoredValueForAlternative(resource, value, affinityScore, srcPriority, query, best);
                }
            }
        }
        return Optional.ofNullable(best.value())
                .map(ResolvedValue::value)
                .map(String::valueOf)
                .filter(value -> StringUtils.isNotBlank(value) && !value.contains("/"));
    }

    private boolean isResourceEligibleForAlternative(ResourceInstance resource, AlternativeQuery query) {
        if (!resource.active() || resource.fuzzed()) {
            return false;
        }
        if (query.canSkipByDirectAlias() && !resource.hasAnyAlias(query.matchCtx().allDirectAliases())) {
            return false;
        }
        return feedbackScore(resource, null, query.targetPath(), query.target()) >= 0;
    }

    private RankedCandidate evaluateStoredValueForAlternative(ResourceInstance resource, StoredValue value,
                                                              int affinityScore, int srcPriority,
                                                              AlternativeQuery query, RankedCandidate currentBest) {
        ResourceSemanticNaming.NameMatch match = query.matcher().match(value);
        int similarity = matchedSimilarity(match, value, query.target(), query.matchCtx());
        if (similarity == 0 || ResourceSemanticNaming.compatibilityQuality(value, query.target()) <= 0) {
            return currentBest;
        }
        int feedback = feedbackScore(resource, value, query.targetPath(), query.target());
        if (feedback < 0 || ResourceSemanticNaming.sameValue(query.currentValue(), value.value())) {
            return currentBest;
        }
        int score = affinityScore +
                similarity * 5 +
                Math.min(50, match.specificity()) * 10 +
                srcPriority + storedValuePriority(value) + feedback;
        ResolvedValue candidate = new ResolvedValue(resource, value, score);
        if (ResourceSemanticNaming.semanticConfidence(match) < 2) {
            return currentBest;
        }
        int quality = candidateQuality(candidate, match, feedback, query.target(), query.matchCtx(), null);
        return currentBest.pickBetter(candidate, quality);
    }

    ValueShape pathParameterShape(ServiceData data, String name) {
        for (String payload : List.of(Optional.ofNullable(data.getPathParamsPayload()).orElse(""),
                Optional.ofNullable(data.getPayload()).orElse(""))) {
            JsonElement parsed = parseJsonOrNull(payload);
            if (parsed != null && parsed.isJsonObject() && parsed.getAsJsonObject().has(name)) {
                JsonElement member = parsed.getAsJsonObject().get(name);
                if (member != null && member.isJsonPrimitive()) {
                    return ResourceSemanticNaming.valueShape(member.getAsJsonPrimitive());
                }
            }
            if (JsonUtils.isValidJson(payload)) {
                Object value = JsonUtils.getVariableFromJson(payload, name);
                if (!JsonUtils.isNotSet(String.valueOf(value))) {
                    return ResourceSemanticNaming.valueShape(value);
                }
            }
        }
        return ValueShape.STRING;
    }

    boolean wasModifiedByFuzzer(ServiceData data, String path, boolean pathParametersPayload) {
        if (pathParametersPayload || StringUtils.isBlank(data.getOriginalPayload()) ||
                data.getOriginalPayload().equals(data.getPayload())) {
            return false;
        }
        JsonElement originalRoot = parseJsonOrNull(data.getOriginalPayload());
        JsonElement payloadRoot = parseJsonOrNull(data.getPayload());
        if (originalRoot == null || payloadRoot == null) {
            return false;
        }
        return !ResourceValueExtractor.valuesAtPath(originalRoot, path)
                .equals(ResourceValueExtractor.valuesAtPath(payloadRoot, path));
    }

    private List<TargetField> orderPathTargetsLeafFirst(List<TargetField> targets, String relativePath) {
        List<String> pathVariables = new ArrayList<>(OpenApiUtils.getPathVariables(relativePath));
        if (pathVariables.size() < 2) {
            return targets;
        }
        List<TargetField> ordered = new ArrayList<>(targets);
        ordered.sort(Comparator.comparingInt(target -> {
            if (target.location() != RequestTarget.Location.PATH) {
                return Integer.MAX_VALUE;
            }
            for (int i = pathVariables.size() - 1; i >= 0; i--) {
                if (pathVariables.get(i).equalsIgnoreCase(target.name())) {
                    return pathVariables.size() - 1 - i;
                }
            }
            return pathVariables.size();
        }));
        return ordered;
    }

    private boolean isSelfIdentityGetResource(ResourceInstance resource) {
        return resource.sourceMethod() == HttpMethod.GET &&
                ResourceSemanticNaming.SELF_IDENTITY_SEGMENTS.contains(resource.resourceName());
    }

    private Set<String> selfIdentityValues(List<String> targetSegments) {
        return resources.stream()
                .filter(this::isSelfIdentityGetResource)
                .filter(resource -> ResourceSemanticNaming.pathAffinity(resource.pathSegments(), targetSegments) >= 2)
                .flatMap(resource -> resource.values().values().stream())
                .map(StoredValue::value)
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .collect(Collectors.toSet());
    }

    private List<ResolvedValue> childPathFallbackCandidates(List<String> targetSegs, int targetLevel,
                                                            ResourceInstance boundParentResource) {
        if (targetSegs.size() < 2 || targetLevel < 2) {
            return List.of();
        }
        String rootSegment = targetSegs.getFirst();
        Set<String> boundValues = boundParentResource == null ? Set.of() : boundParentResource.values().values().stream()
                .map(StoredValue::value).map(String::valueOf).collect(Collectors.toSet());
        return resources.stream()
                .filter(ResourceInstance::active)
                .filter(resource -> !resource.fuzzed())
                .filter(resource -> {
                    List<String> srcSegs = resource.pathSegments();
                    return srcSegs.size() >= 2 && srcSegs.getFirst().equalsIgnoreCase(rootSegment) &&
                            srcSegs.stream().anyMatch(ResourceSemanticNaming::isTemplateSegment);
                })
                .flatMap(resource -> resource.values().values().stream()
                        .filter(value -> value.aliases().contains("id"))
                        .filter(value -> storedValueLevel(resource, value) == targetLevel)
                        .filter(value -> !boundValues.contains(String.valueOf(value.value())))
                        .map(value -> new ResolvedValue(resource, value,
                                ResourceSemanticNaming.pathAffinity(resource.pathSegments(), targetSegs) * 1_000 +
                                        sourcePriority(resource))))
                .toList();
    }

    private static int targetParameterLevel(String targetPath, String parameterName) {
        int level = 0;
        for (String varName : OpenApiUtils.getPathVariables(targetPath)) {
            level++;
            if (varName.equalsIgnoreCase(parameterName)) {
                return level;
            }
        }
        return level;
    }

    private static int storedValueLevel(ResourceInstance resource, StoredValue value) {
        List<String> srcVars = new ArrayList<>(OpenApiUtils.getPathVariables(resource.sourcePath()));
        String loc = value.sourceLocation();
        if (loc != null && loc.startsWith("request.path.")) {
            String paramName = loc.substring("request.path.".length());
            for (int i = 0; i < srcVars.size(); i++) {
                if (srcVars.get(i).equalsIgnoreCase(paramName)) {
                    return i + 1;
                }
            }
        }
        List<String> segs = resource.pathSegments();
        boolean collectionSource = !segs.isEmpty() && !ResourceSemanticNaming.isTemplateSegment(segs.getLast());
        return collectionSource ? srcVars.size() + 1 : srcVars.size();
    }

    private static int matchedSimilarity(ResourceSemanticNaming.NameMatch match, StoredValue value, TargetField target,
                                         ResourceSemanticNaming.TargetMatchContext matchCtx) {
        if (match.target()) {
            return match.similarity();
        }
        boolean canMatchPartially = match.targetSingular() || matchCtx.digitMatchResource() != null || matchCtx.singleWordTargetPrefix() != null;
        return canMatchPartially && ResourceSemanticNaming.compatibilityQuality(value, target) > 0 ? match.similarity() : 0;
    }

    private int candidateQuality(ResolvedValue candidate, ResourceSemanticNaming.NameMatch match, int feedbackScore, TargetField target,
                                 ResourceSemanticNaming.TargetMatchContext matchCtx, ResourceInstance boundResource) {
        int feedbackQuality = feedbackScore < 0 ? feedbackScore - MIN_FEEDBACK_PENALTY : -MIN_FEEDBACK_PENALTY;
        int compatibilityQuality = ResourceSemanticNaming.compatibilityQuality(candidate.storedValue(), target);
        if (compatibilityQuality > 1 && target != null && target.shape().isNumericString() &&
                (candidate.resource().sourceMethod() != HttpMethod.POST || storedValuePriority(candidate.storedValue()) < 2) &&
                hasActiveNonNumericPostResponseForResource(targetResourceFormsForParameter(target, matchCtx))) {
            compatibilityQuality = 1;
        }
        int semanticConfidence = ResourceSemanticNaming.semanticConfidence(match);
        int bindingQuality = boundResource != null && candidate.resource().sequence() == boundResource.sequence() ? 1 : 0;
        return feedbackQuality * 10_000 + compatibilityQuality * 1_000 + semanticConfidence * 100 +
                bindingQuality * 10 + (candidate.resource().fuzzed() ? 0 : 1);
    }

    private static Set<String> targetResourceFormsForParameter(TargetField target,
                                                               ResourceSemanticNaming.TargetMatchContext matchCtx) {
        if (target == null || target.location() != RequestTarget.Location.PATH) {
            return matchCtx.targetResourceForms();
        }
        Set<String> forms = new LinkedHashSet<>(matchCtx.targetResourceForms());
        forms.addAll(ResourceSemanticNaming.pathParameterResourceForms(matchCtx.targetPathSegments(), target.name()));
        return forms;
    }

    private boolean hasActiveNonNumericPostResponseForResource(Set<String> targetResourceForms) {
        if (targetResourceForms.isEmpty()) {
            return false;
        }
        for (ResourceInstance r : resources) {
            if (r.active() && !r.fuzzed() && r.sourceMethod() == HttpMethod.POST &&
                    !Collections.disjoint(r.resourceNameForms(), targetResourceForms) &&
                    r.values().values().stream().anyMatch(v -> storedValuePriority(v) >= 2 && v.shape() == ValueShape.STRING)) {
                return true;
            }
        }
        return false;
    }

    private int feedbackScore(ResourceInstance resource, StoredValue value, String targetPath, TargetField target) {
        return feedbackLookup.applyAsInt(resource,
                new FeedbackLookup(targetPath, target, value != null ? value.sourceLocation() : null));
    }

    private int sourcePriority(ResourceInstance resource) {
        int methodPriority = resource.sourceMethod() == HttpMethod.POST ? 3 :
                resource.sourceMethod() == HttpMethod.PUT ? 2 : 1;
        return methodPriority * 2 + (resource.fuzzed() ? 0 : 1);
    }

    private int storedValuePriority(StoredValue value) {
        if (value.sourceLocation().startsWith("request.path.")) {
            return 3;
        }
        if (value.sourceLocation().startsWith("response.body.")) {
            String jsonPath = value.sourceLocation().substring("response.body.".length());
            String afterArrayRoot = RESPONSE_ARRAY_ROOT.matcher(jsonPath).replaceFirst("\\$.");
            return ResourceSemanticNaming.isTopLevelResponseKey(afterArrayRoot) ? 2 : 1;
        }
        return value.sourceLocation().startsWith("response.") ? 1 : 0;
    }

    private boolean hasSiblingPostValue(List<String> targetSegments, String fieldName) {
        if (targetSegments.size() < 2) {
            return false;
        }
        String normalizedField = ResourceSemanticNaming.normalize(fieldName);
        for (ResourceInstance resource : resources) {
            if (resource.active() && !resource.fuzzed()
                    && ResourceSemanticNaming.sameParentPath(resource.pathSegments(), targetSegments)
                    && ((resource.sourceMethod() == HttpMethod.POST && resource.requestBodyAliases().contains(normalizedField))
                        || (resource.collectionPath() && "value".equals(normalizedField) && resource.allAliases().contains(normalizedField)))) {
                return true;
            }
        }
        return false;
    }

    private boolean hasMatchingResourceCollection(List<String> targetSegments, String fieldName) {
        String normalizedField = ResourceSemanticNaming.normalize(fieldName);
        if (normalizedField.isEmpty() || ResourceSemanticNaming.SIMPLE_IDENTIFIERS.contains(normalizedField) ||
                ResourceSemanticNaming.isMetadataKey(fieldName)) {
            return false;
        }
        Set<String> fieldForms = expandTargetFieldForms(targetSegments, normalizedField);
        for (ResourceInstance resource : resources) {
            if (!resource.pathSegments().equals(targetSegments) && isMatchingCollectionResource(resource, fieldForms)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> expandTargetFieldForms(List<String> targetSegments, String normalizedField) {
        Set<String> fieldForms = new LinkedHashSet<>(WordUtils.nounForms(normalizedField));
        if (!targetSegments.isEmpty()) {
            String targetPath = String.join(" ", targetSegments);
            for (String headForm : ResourceSemanticNaming.headWordFormsOfResourcePath(targetPath)) {
                fieldForms.add(headForm + normalizedField);
            }
        }
        return fieldForms;
    }

    private static boolean isMatchingCollectionResource(ResourceInstance resource, Set<String> fieldForms) {
        if (!resource.active() || resource.fuzzed() || (!resource.collectionPath() && resource.sourceMethod() != HttpMethod.POST)) {
            return false;
        }
        boolean matchesResourceNoun = !Collections.disjoint(resource.resourceNameForms(), fieldForms) ||
                resource.resourceNameForms().stream()
                        .anyMatch(form -> fieldForms.stream().anyMatch(f -> (f.startsWith(form) || f.endsWith(form)) && f.length() > form.length()));
        return matchesResourceNoun &&
                (!Collections.disjoint(resource.allAliases(), fieldForms)
                        || !Collections.disjoint(resource.allAliases(), resource.resourceNameForms()));
    }

    boolean hasLiveResourceFor(String path, Set<String> observedProducers) {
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
        boolean parentCollectionProduced = parentCollectionPath != null && isObservedProducerPath(parentCollectionPath, observedProducers);
        for (int i = variables.size() - 1; i >= 0; i--) {
            String variable = variables.get(i);
            TargetField target = new TargetField(variable, variable, RequestTarget.Location.PATH, ValueShape.STRING);
            String bindingKey = ResourceSemanticNaming.bindingKey(path, target);
            ResourceInstance bound = requestBindings.getOrDefault(bindingKey, pathBoundResource[0]);
            boolean boundOnly = bound != null && bound.values().containsKey(variable);
            ResolvedValue resolved = resolve(path, target, bound, boundOnly, null, null).orElse(null);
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
                && feedbackScore(resolved.resource(), resolved.storedValue(), path, target) >= 0;
    }

    private static boolean isAllowedLeafProducer(ResolvedValue resolved, String parentCollectionPath, String itemPath) {
        String sourcePath = normalizeTemplatePath(resolved.resource().sourcePath());
        return isAllowedLeafProducerSourcePath(sourcePath, parentCollectionPath, itemPath);
    }

    private static boolean isObservedProducerPath(String candidatePath, Set<String> observedProducers) {
        return observedProducers.stream().anyMatch(entry -> {
            int space = entry.indexOf(' ');
            return space >= 0 && candidatePath.equals(normalizeTemplatePath(entry.substring(space + 1)));
        });
    }

    private static boolean isAllowedLeafProducerSourcePath(String sourcePath, String parentCollectionPath, String itemPath) {
        if (sourcePath == null || sourcePath.equals(parentCollectionPath) || sourcePath.equals(itemPath)) {
            return true;
        }
        if (singleLiteralSubSegment(sourcePath, parentCollectionPath) != null) {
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
        return tail.isEmpty() || tail.contains("/") || tail.startsWith("{") ? null : tail;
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
        return lastSlash <= 0 || !trimmed.startsWith("{", lastSlash + 1) ? null : trimmed.substring(0, lastSlash);
    }
}
