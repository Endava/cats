package com.endava.cats.io;

import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.dsl.DynamicValueResolver;
import com.endava.cats.dsl.api.Parser;
import com.endava.cats.dsl.impl.EnvVariableParser;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FieldCorrelationRule;
import com.endava.cats.io.RefDataMapInserter.CoercedValue;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.strategy.FieldReplacement;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.google.gson.JsonElement;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.InvalidPathException;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.JsonPathException;
import com.jayway.jsonpath.PathNotFoundException;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static com.endava.cats.util.CatsDSLWords.ADDITIONAL_PROPERTIES;

final class RefDataPayloadRewriter {
    private static final Object SUBSTITUTE_FOR_NULL = "SET_TO_NULL";
    private record RefDataEntry(String target, String field, Object value, boolean allowInsertion) {
    }

    private record RewriteContext(ServiceData data, Map<String, Object> fields, RefDataMapInserter inserter) {
    }

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(RefDataPayloadRewriter.class);
    private final FilesArguments filesArguments;
    private final AuthArguments authArguments;
    private final ReportingArguments reportingArguments;
    private final RuntimeResourcePool runtimeResourcePool;

    RefDataPayloadRewriter(FilesArguments filesArguments, AuthArguments authArguments,
                           ReportingArguments reportingArguments, RuntimeResourcePool runtimeResourcePool) {
        this.filesArguments = filesArguments;
        this.authArguments = authArguments;
        this.reportingArguments = reportingArguments;
        this.runtimeResourcePool = runtimeResourcePool;
    }

    String replacePayloadWithRefData(ServiceData data, String initialPayload) {
        if (!data.getPayloadFormat().supportsNamedFields() || !data.isReplaceRefData() || "null".equals(initialPayload)) {
            logger.note("Bypassing reference data replacement for path {}!", data.getRelativePath());
            return initialPayload;
        }
        Map<String, Object> refDataForCurrentPath = FilesArguments.resolveRefData(
                filesArguments, data.getRelativePath(), data.getHttpMethod());
        logger.debug("Payload reference data replacement: path {} has the following reference data: {}",
                data.getRelativePath(), SensitiveDataPolicy.maskFieldsForDisplay(refDataForCurrentPath, reportingArguments));

        String payload = applyRefData(data, initialPayload, refDataForCurrentPath);
        payload = CatsUtil.setAdditionalPropertiesToPayload(refDataForCurrentPath, payload);
        logger.debug("Final payload after reference data replacement: {}",
                SensitiveDataPolicy.maskPayloadForDisplay(payload, reportingArguments));
        return payload;
    }

    private String applyRefData(ServiceData data, String payload, Map<String, Object> refData) {
        Map<String, Object> fields = extractRefDataWithoutAdditionalProperties(refData);
        Map<String, String> pooled = runtimeResourcePool == null ? Map.of() : runtimeResourcePool.resolvePathParameters(data);
        // DELETE requests use fresh pooled IDs in place of saved path parameters.
        fields.putAll(pooled);
        if (fields.isEmpty()) {
            return payload;
        }
        RefDataMapInserter inserter = new RefDataMapInserter(data);
        RewriteContext context = new RewriteContext(data, fields, inserter);
        String rewritten = payload;
        for (Map.Entry<String, Object> field : fields.entrySet()) {
            String rawKey = field.getKey();
            String resolvedKey = resolveLocationPrefixedKey(data, rewritten, rawKey);
            String target = resolveTargetKey(rewritten, resolvedKey);
            Object resolved = resolveRefDataValue(field.getValue(), target, rewritten);
            Object value = pooled.containsKey(rawKey) && data.hasRequestBody() ? withExistingType(resolved, target, rewritten) : resolved;
            RefDataEntry entry = new RefDataEntry(target, FieldCorrelationEvaluator.normalizeFieldPath(target),
                    value, !pooled.containsKey(rawKey) && !namesOnlyUrlParameter(data, target));
            rewritten = applyEntry(data, entry, rewritten, inserter);
            rewritten = mirrorCompatibleCollidingQuery(context, rawKey, entry, rewritten);
        }
        return rewritten;
    }

    /**
     * Path parameters are text, but a body field with the same name can be a number.
     */
    private static Object withExistingType(Object pooled, String target, String payload) {
        if (!(JsonUtils.getVariableFromJson(payload, target) instanceof Number existing)) {
            return pooled;
        }
        try {
            return new BigDecimal(String.valueOf(pooled).strip());
        } catch (NumberFormatException _) {
            return existing;
        }
    }

    /**
     * Open bodies accept any field, but values pinned for path and query parameters are only meant for the URL.
     */
    private static boolean namesOnlyUrlParameter(ServiceData data, String field) {
        String path = FieldCorrelationEvaluator.normalizeFieldPath(field);
        String root = StringUtils.substringBefore(path, "#");
        if (!data.hasRequestBody() || (data.getRequestPropertyTypes() != null && data.getRequestPropertyTypes().containsKey(root))) {
            return false;
        }
        String unprefixed = StringUtils.substringBefore(StringUtils.substringAfter(path, "#"), "#");
        return switch (root) {
            case "path" -> isPathParameter(data, unprefixed) || isPathParameter(data, path);
            case "query" -> isQueryParameter(data, unprefixed) || isQueryParameter(data, root);
            default -> isPathParameter(data, path) || isQueryParameter(data, root);
        };
    }

    private static boolean isPathParameter(ServiceData data, String name) {
        return OpenApiUtils.getPathVariables(StringUtils.defaultIfBlank(data.getContractPath(), data.getRelativePath())).contains(name);
    }

    private static boolean isQueryParameter(ServiceData data, String name) {
        return data.getQueryParams() != null && data.getQueryParams().contains(name);
    }

    private String mirrorCompatibleCollidingQuery(RewriteContext context, String rawKey,
                                                  RefDataEntry entry, String payload) {
        ServiceData data = context.data();
        if (data.hasRequestBody() || !data.hasCollidingQueryParam(rawKey) || hasExplicitQueryOverride(context.fields(), rawKey)) {
            return payload;
        }
        if (entry.value() == null || ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(entry.value()))) {
            return payload;
        }
        String querySlot = data.queryParamPayloadKey(rawKey);
        if (!isCompatibleWithCollidingQuerySchema(data, querySlot, entry.value())) {
            return payload;
        }
        RefDataEntry queryEntry = new RefDataEntry(querySlot, querySlot, entry.value(), entry.allowInsertion());
        return applyEntry(data, queryEntry, payload, context.inserter());
    }

    private static boolean hasExplicitQueryOverride(Map<String, Object> fields, String rawKey) {
        return fields.containsKey("query#" + rawKey) || fields.containsKey("query." + rawKey);
    }

    private static boolean isCompatibleWithCollidingQuerySchema(ServiceData data, String querySlot, Object value) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(
                data.lookupFieldSchema(querySlot, RequestTarget.Location.QUERY), data.getSchemaMap());
        if (resolved == null) {
            return true;
        }
        if (CatsModelUtils.isArraySchema(resolved)) {
            return value instanceof Collection<?>;
        }
        if (CatsModelUtils.isObjectSchema(resolved)) {
            return value instanceof Map<?, ?>;
        }
        return data.allowedFieldValues(querySlot, RequestTarget.Location.QUERY).test(value);
    }

    private static String resolveLocationPrefixedKey(ServiceData data, String payload, String rawKey) {
        if (data.hasRequestBody() || rawKey == null) {
            return rawKey;
        }
        String queryRest = stripLocationPrefix(rawKey, "query");
        if (queryRest != null && !hasTopLevelJsonObject(payload, "query")) {
            int sep = firstSeparatorIndex(queryRest);
            String wireRoot = sep < 0 ? queryRest : queryRest.substring(0, sep);
            if (data.getQueryParams() != null && data.getQueryParams().contains(wireRoot)) {
                String payloadRoot = data.queryParamPayloadKey(wireRoot);
                return sep < 0 ? payloadRoot : payloadRoot + queryRest.substring(sep);
            }
        }
        String pathRest = stripLocationPrefix(rawKey, "path");
        if (pathRest != null && !hasTopLevelJsonObject(payload, "path")
                && OpenApiUtils.getPathVariables(data.getRelativePath()).contains(pathRest)) {
            return pathRest;
        }
        return rawKey;
    }

    private static String stripLocationPrefix(String rawKey, String location) {
        if (rawKey.startsWith(location + "#") || rawKey.startsWith(location + ".")) {
            return rawKey.substring(location.length() + 1);
        }
        return null;
    }

    private static int firstSeparatorIndex(String path) {
        int hash = path.indexOf('#');
        int dot = path.indexOf('.');
        if (hash < 0) {
            return dot;
        }
        return dot < 0 ? hash : Math.min(hash, dot);
    }

    private static boolean hasTopLevelJsonObject(String payload, String key) {
        if (!JsonUtils.isValidJson(payload)) {
            return false;
        }
        JsonElement root = JsonUtils.parseAsJsonElement(payload);
        return root != null && root.isJsonObject() && root.getAsJsonObject().has(key)
                && root.getAsJsonObject().get(key).isJsonObject();
    }

    String applyConfiguredFieldCorrelations(ServiceData data, String payload) {
        if (!data.isReplaceRefData()) {
            return payload;
        }
        try {
            List<FieldCorrelationRule> rules = filesArguments.getConfiguredCorrelations();
            if (rules.isEmpty()) {
                return payload;
            }
            Set<String> protectedFields = collectProtectedPayloadFields(data);
            String pathKey = Optional.ofNullable(data.getContractPath()).orElse(data.getRelativePath());
            return FieldCorrelationEvaluator.applyRequestCorrelations(
                    pathKey, data.getHttpMethod(), payload, rules, buildDynamicContext(data), protectedFields);
        } catch (Exception e) {
            logger.debug("Unable to apply field correlation rules", e);
            return payload;
        }
    }

    void registerSensitiveFieldIfPresent(String fieldPath, String rawExpression, String resolvedValue) {
        if (reportingArguments == null || StringUtils.isBlank(resolvedValue)
                || EnvVariableParser.isMissing(resolvedValue)
                || ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(resolvedValue)
                || SUBSTITUTE_FOR_NULL.equals(resolvedValue)) {
            return;
        }
        SensitiveDataPolicy.extractEnvVariableName(rawExpression)
                .ifPresent(envVar -> reportingArguments.registerSensitiveField(fieldPath, envVar, resolvedValue, rawExpression));
    }

    private static Map<String, Object> extractRefDataWithoutAdditionalProperties(Map<String, Object> refDataForCurrentPath) {
        return refDataForCurrentPath.entrySet().stream()
                .filter(e -> !e.getKey().matches(ADDITIONAL_PROPERTIES))
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> Objects.requireNonNullElse(e.getValue(), SUBSTITUTE_FOR_NULL),
                        (_, last) -> last,
                        LinkedHashMap::new));
    }

    private String applyEntry(ServiceData data, RefDataEntry entry, String payload, RefDataMapInserter inserter) {
        boolean fuzzedTarget = isFuzzedTarget(data, entry.target(), entry.field());
        // Direct matches retain the strategy's value merge. Related selectors must leave the mutation intact.
        if (!fuzzedTarget && inserter.protectsExistingValue(entry.field())) {
            logger.debug("Skipping refData key {} because a related field is deliberately mutated", entry.target());
            return payload;
        }
        if (ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(entry.value()))) {
            return fuzzedTarget ? payload : inserter.omit(payload, entry.target(), entry.field());
        }
        if (RefDataMapInserter.selectsRootArrayEntry(entry.field(), payload)) {
            return fuzzedTarget ? payload : rewriteRootArray(entry, payload, inserter);
        }
        return replaceExisting(entry, payload, fuzzedTarget, inserter);
    }

    private String rewriteRootArray(RefDataEntry entry, String payload, RefDataMapInserter inserter) {
        // The general replacement strategy prefixes root arrays with [*]. This path already selects its items.
        String result = payload;
        try {
            CoercedValue coerced = inserter.coerceExisting(payload, entry.target(), entry.field(), entry.value());
            DocumentContext document = JsonPath.parse(payload);
            CatsUtil.replaceOldValueWithNewOne(RefDataPath.escapeWhitespaceKeys(entry.target()), document,
                    coerced.value(), coerced.preserveString());
            result = document.jsonString();
        } catch (PathNotFoundException _) {
            // Missing map entries still have to pass the schema and omission checks below.
        } catch (InvalidPathException _) {
            return payload;
        }
        return entry.allowInsertion() ? insertMissing(entry, result, inserter) : result;
    }

    private String replaceExisting(RefDataEntry entry, String payload, boolean fuzzedTarget, RefDataMapInserter inserter) {
        try {
            CoercedValue coerced = fuzzedTarget
                    ? new CoercedValue(entry.value(), false)
                    : inserter.coerceExisting(payload, entry.target(), entry.field(), entry.value());
            logger.debug("Replacing field {} with value {}", entry.target(),
                    SensitiveDataPolicy.maskFieldValueForDisplay(entry.target(), coerced.value(), reportingArguments));
            FuzzingStrategy strategy = FuzzingStrategy.replace().withData(coerced.value());
            String selector = RefDataPath.escapeWhitespaceKeys(entry.target());
            String replaced = new FieldReplacement(selector, strategy, fuzzedTarget, coerced.preserveString()).replaceIn(payload).json();
            return entry.allowInsertion() && (entry.field().contains("[*]") || JsonUtils.isJsonArray(replaced))
                    ? insertMissing(entry, replaced, inserter)
                    : replaced;
        } catch (PathNotFoundException _) {
            logger.debug("Ref data key {} was not found within the payload!", entry.target());
            return entry.allowInsertion() ? insertMissing(entry, payload, inserter) : payload;
        } catch (InvalidPathException _) {
            logger.debug("Ref data key {} is not a valid selector", entry.target());
            return payload;
        }
    }

    private String insertMissing(RefDataEntry entry, String payload, RefDataMapInserter inserter) {
        try {
            return inserter.insert(payload, entry.field(), entry.value());
        } catch (JsonPathException _) {
            logger.debug("Ref data key {} could not be added to the payload", entry.field());
            return payload;
        }
    }

    private static String resolveTargetKey(String payload, String rawKey) {
        if (rawKey != null && RefDataPath.startsWithArraySelector(rawKey) && JsonUtils.isJsonArray(payload)) {
            return "$" + rawKey;
        }
        return (!JsonUtils.isFieldInJson(payload, rawKey) && rawKey != null && rawKey.contains("."))
                ? FieldCorrelationEvaluator.normalizeFieldPath(rawKey)
                : rawKey;
    }

    private Object resolveRefDataValue(Object rawValue, String targetKey, String payload) {
        Object resolved = rawValue;
        if (rawValue instanceof String str) {
            Map<String, String> context = new HashMap<>(authArguments.getDynamicVariablesContext());
            context.put(Parser.REQUEST, payload);
            resolved = DynamicValueResolver.resolveAsTypedValue(str, context);
            if (resolved != null) {
                registerSensitiveFieldIfPresent(targetKey, str, String.valueOf(resolved));
            }
        }
        return SUBSTITUTE_FOR_NULL.equals(String.valueOf(resolved)) ? null : resolved;
    }

    private static Set<String> collectProtectedPayloadFields(ServiceData data) {
        return data.getAllMutationTargets().stream()
                .filter(t -> t.location() == RequestTarget.Location.BODY || t.location() == RequestTarget.Location.QUERY)
                .map(t -> data.payloadPath(t.location(), FieldCorrelationEvaluator.normalizeFieldPath(t.name())))
                .collect(Collectors.toSet());
    }

    private Map<String, String> buildDynamicContext(ServiceData data) {
        Map<String, String> context = new HashMap<>(authArguments.getDynamicVariablesContext());
        context.putAll(data.getDynamicVariables());
        return context;
    }

    private static boolean isFuzzedTarget(ServiceData data, String rawKey, String normalizedKey) {
        RequestTarget.Location specific = specificParameterLocation(data, rawKey);
        if (specific != null) {
            return data.isFuzzedField(normalizedKey, specific)
                    || (!normalizedKey.equals(rawKey) && data.isFuzzedField(rawKey, specific));
        }
        return isFuzzedAtAnyPayloadLocation(data, normalizedKey)
                || (!normalizedKey.equals(rawKey) && isFuzzedAtAnyPayloadLocation(data, rawKey));
    }

    private static RequestTarget.Location specificParameterLocation(ServiceData data, String key) {
        if (data.isAliasedQueryParam(key)) {
            return RequestTarget.Location.QUERY;
        }
        if (!data.hasRequestBody() && data.hasCollidingQueryParam(key)) {
            return RequestTarget.Location.PATH;
        }
        return null;
    }

    private static boolean isFuzzedAtAnyPayloadLocation(ServiceData data, String fieldKey) {
        return data.isFuzzedField(fieldKey, RequestTarget.Location.BODY)
                || data.isFuzzedField(fieldKey, RequestTarget.Location.PATH)
                || data.isFuzzedField(fieldKey, RequestTarget.Location.QUERY);
    }
}
