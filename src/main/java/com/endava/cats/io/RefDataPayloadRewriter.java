package com.endava.cats.io;

import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.dsl.DynamicValueResolver;
import com.endava.cats.dsl.api.Parser;
import com.endava.cats.dsl.impl.EnvVariableParser;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FieldCorrelationRule;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.jayway.jsonpath.PathNotFoundException;
import org.apache.commons.lang3.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static com.endava.cats.util.CatsDSLWords.ADDITIONAL_PROPERTIES;

final class RefDataPayloadRewriter {
    private static final Object SUBSTITUTE_FOR_NULL = "SET_TO_NULL";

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

        Map<String, Object> effectiveRefData = extractRefDataWithoutAdditionalProperties(refDataForCurrentPath, data);
        String payload = initialPayload;
        for (Map.Entry<String, Object> entry : effectiveRefData.entrySet()) {
            payload = replaceRefDataEntry(data, entry, payload);
        }
        payload = CatsUtil.setAdditionalPropertiesToPayload(refDataForCurrentPath, payload);
        logger.debug("Final payload after reference data replacement: {}",
                SensitiveDataPolicy.maskPayloadForDisplay(payload, reportingArguments));
        return payload;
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

    private Map<String, Object> extractRefDataWithoutAdditionalProperties(Map<String, Object> refDataForCurrentPath,
                                                                          ServiceData data) {
        Map<String, Object> refData = refDataForCurrentPath.entrySet().stream()
                .filter(e -> !e.getKey().matches(ADDITIONAL_PROPERTIES))
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> Objects.requireNonNullElse(e.getValue(), SUBSTITUTE_FOR_NULL)));
        /*this will override refData for DELETE requests in order to provide valid entities that will get deleted*/
        if (runtimeResourcePool != null) {
            refData.putAll(runtimeResourcePool.resolvePathParameters(data));
        }
        return refData;
    }

    private String replaceRefDataEntry(ServiceData data, Map.Entry<String, Object> entry, String payload) {
        String rawKey = entry.getKey();
        String targetKey = resolveTargetKey(payload, rawKey);
        Object refDataValue = resolveRefDataValue(entry.getValue(), targetKey, payload);
        try {
            String fuzzedFieldKey = FieldCorrelationEvaluator.normalizeFieldPath(targetKey);
            if (isAncestorOfFuzzedField(data, fuzzedFieldKey) || isDescendantOfFuzzedField(data, fuzzedFieldKey)) {
                logger.debug("Skipping refData key {} because a related field is deliberately mutated", targetKey);
                return payload;
            }
            boolean fuzzedTarget = isFuzzedTarget(data, targetKey, fuzzedFieldKey);
            if (ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(refDataValue))) {
                return fuzzedTarget ? payload : JsonUtils.deleteNode(payload, targetKey);
            }
            logger.debug("Replacing field {} with value {}", targetKey,
                    SensitiveDataPolicy.maskFieldValueForDisplay(targetKey, refDataValue, reportingArguments));
            FuzzingStrategy fuzzingStrategy = FuzzingStrategy.replace().withData(refDataValue);
            return FuzzingStrategy.replaceField(payload, targetKey, fuzzingStrategy, fuzzedTarget).json();
        } catch (PathNotFoundException _) {
            logger.debug("Ref data key {} was not found within the payload!", targetKey);
            return payload;
        }
    }

    private static String resolveTargetKey(String payload, String rawKey) {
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
                .map(t -> FieldCorrelationEvaluator.normalizeFieldPath(t.name()))
                .collect(Collectors.toSet());
    }

    private Map<String, String> buildDynamicContext(ServiceData data) {
        Map<String, String> context = new HashMap<>(authArguments.getDynamicVariablesContext());
        context.putAll(data.getDynamicVariables());
        return context;
    }

    private static boolean isFuzzedTarget(ServiceData data, String rawKey, String normalizedKey) {
        return isFuzzedAtAnyPayloadLocation(data, normalizedKey)
                || (!normalizedKey.equals(rawKey) && isFuzzedAtAnyPayloadLocation(data, rawKey));
    }

    private static boolean isFuzzedAtAnyPayloadLocation(ServiceData data, String fieldKey) {
        return data.isFuzzedField(fieldKey, RequestTarget.Location.BODY)
                || data.isFuzzedField(fieldKey, RequestTarget.Location.PATH)
                || data.isFuzzedField(fieldKey, RequestTarget.Location.QUERY);
    }

    private static boolean isAncestorOfFuzzedField(ServiceData data, String normalizedKey) {
        if (StringUtils.isBlank(normalizedKey)) {
            return false;
        }
        String prefix = normalizedKey + "#";
        return data.getAllMutationTargets().stream()
                .filter(target -> target.location() == RequestTarget.Location.BODY
                        || target.location() == RequestTarget.Location.QUERY)
                .map(target -> FieldCorrelationEvaluator.normalizeFieldPath(target.name()))
                .anyMatch(targetPath -> targetPath.regionMatches(true, 0, prefix, 0, prefix.length()));
    }

    private static boolean isDescendantOfFuzzedField(ServiceData data, String normalizedKey) {
        if (StringUtils.isBlank(normalizedKey)) {
            return false;
        }
        return data.getAllMutationTargets().stream()
                .filter(target -> target.location() == RequestTarget.Location.BODY
                        || target.location() == RequestTarget.Location.QUERY)
                .map(target -> FieldCorrelationEvaluator.normalizeFieldPath(target.name()))
                .filter(StringUtils::isNotBlank)
                .anyMatch(targetPath -> normalizedKey.regionMatches(true, 0, targetPath + "#", 0, targetPath.length() + 1));
    }
}
