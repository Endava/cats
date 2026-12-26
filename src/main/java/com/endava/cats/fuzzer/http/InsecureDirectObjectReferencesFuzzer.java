package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.generator.simple.NumberGenerator;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.QueryParamAliases;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.RequestTargetResolver;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.google.gson.JsonElement;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Fuzzer that detects Insecure Direct Object Reference (IDOR) vulnerabilities.
 * <p>
 * IDOR occurs when an application exposes internal object references (like database IDs)
 * and fails to verify that the user has authorization to access the referenced object.
 * </p>
 * <p>
 * This fuzzer identifies ID-like fields in the request and replaces them with different values
 * to check if the API returns data belonging to other users/resources.
 * </p>
 */
@HttpFuzzer
@Singleton
public class InsecureDirectObjectReferencesFuzzer implements Fuzzer {
    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(InsecureDirectObjectReferencesFuzzer.class);

    private static final Pattern ID_SUFFIX_PATTERN = Pattern.compile(".*[_-]?(?:id|uuid|guid)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_ID_PATTERN = Pattern.compile("^\\d+$");
    private static final Pattern UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;
    private final FilesArguments filesArguments;
    private final RuntimeResourcePool runtimeResourcePool;
    private final Set<String> selfCreatedAlternativeIds = ConcurrentHashMap.newKeySet();

    /**
     * Creates a new InsecureDirectObjectReferencesFuzzer instance.
     *
     * @param simpleExecutor   the executor used to run the fuzz logic
     * @param testCaseListener the test case listener for reporting results
     * @param filesArguments   the user supplied files configuration
     */
    public InsecureDirectObjectReferencesFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener, FilesArguments filesArguments) {
        this(simpleExecutor, testCaseListener, filesArguments, null);
    }

    /**
     * Creates a new InsecureDirectObjectReferencesFuzzer instance.
     *
     * @param simpleExecutor      the executor used to run the fuzz logic
     * @param testCaseListener    the test case listener for reporting results
     * @param filesArguments      the user supplied files configuration
     * @param runtimeResourcePool the pool holding captured runtime resource identifiers
     */
    @Inject
    public InsecureDirectObjectReferencesFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener,
                                                FilesArguments filesArguments, RuntimeResourcePool runtimeResourcePool) {
        this.simpleExecutor = simpleExecutor;
        this.testCaseListener = testCaseListener;
        this.filesArguments = filesArguments;
        this.runtimeResourcePool = runtimeResourcePool;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (HttpMethod.requiresBody(data.getMethod())) {
            fuzzBodyMethodUrlIdParameters(data);
            return;
        }
        Set<String> allFields = data.getRequestPropertyTypes().keySet();
        List<String> idFields = findIdFields(allFields, data);

        if (idFields.isEmpty()) {
            LOGGER.skip("No ID-like fields found in the request");
            return;
        }

        LOGGER.info("Found {} ID-like field(s) to test for IDOR: {}", idFields.size(), idFields);

        for (String idField : idFields) {
            if (!isIdFieldRefData(data, idField)) {
                fuzzIdField(data, idField);
            } else {
                LOGGER.skip("Field {} is reference data, skipping",
                        QueryParamAliases.toWireName(data.getQueryParamAliases(), idField));
            }
        }
    }

    private void fuzzBodyMethodUrlIdParameters(FuzzingData data) {
        Set<String> pathVariables = extractPathVariables(data.getPath());
        List<UrlIdTarget> targets = new ArrayList<>();
        findIdFields(pathVariables).forEach(param -> targets.add(new UrlIdTarget(param, param, true)));
        if (data.getQueryParams() != null) {
            findIdFields(data.getQueryParams()).forEach(param ->
                    targets.add(new UrlIdTarget(param,
                            QueryParamAliases.toPayloadKey(data.getQueryParamAliases(), param), false)));
        }
        if (targets.isEmpty()) {
            LOGGER.skip("No ID-like URL parameters found for {} request", data.getMethod());
            return;
        }
        LOGGER.info("Found {} ID-like URL parameter(s) to test for IDOR on {}: {}", targets.size(), data.getMethod(), targets);
        for (UrlIdTarget target : targets) {
            if (isUrlTargetRefData(data, target)) {
                LOGGER.skip("Parameter {} is reference data, skipping", target.wireName());
                continue;
            }
            fuzzUrlIdParameter(data, target);
        }
    }

    private record UrlIdTarget(String wireName, String payloadKey, boolean pathParameter) {
    }

    private boolean isIdFieldRefData(FuzzingData data, String idField) {
        if (FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(), idField)) {
            return true;
        }
        if (QueryParamAliases.isAliasedKey(data.getQueryParamAliases(), idField)) {
            return FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(),
                    "query." + QueryParamAliases.toWireName(data.getQueryParamAliases(), idField));
        }
        return !data.sendsRequestBody() && QueryParamAliases.hasCollidingWireName(data.getQueryParamAliases(), idField)
                && FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(), "path." + idField);
    }

    private boolean isUrlTargetRefData(FuzzingData data, UrlIdTarget target) {
        String prefixed = (target.pathParameter() ? "path." : "query.") + target.wireName();
        return FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(), prefixed)
                || FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(), target.wireName());
    }

    private void fuzzUrlIdParameter(FuzzingData data, UrlIdTarget target) {
        String rawPathParams = data.getPathParamsPayload();
        if (StringUtils.isBlank(rawPathParams) || !JsonUtils.isValidJson(rawPathParams)) {
            LOGGER.debug("No path/query parameters payload available for {}, skipping", target.wireName());
            return;
        }
        String enrichedPathParams = resolveBasePathParamsPayload(data);
        Object currentValue = JsonUtils.getVariableFromJson(enrichedPathParams, target.payloadKey());
        if (JsonUtils.isNotSet(String.valueOf(currentValue))) {
            currentValue = JsonUtils.getVariableFromJson(rawPathParams, target.payloadKey());
        }
        if (JsonUtils.isNotSet(String.valueOf(currentValue))) {
            LOGGER.debug("Parameter {} has no value set, skipping", target.wireName());
            return;
        }
        Object resolvedCurrentValue = currentValue;
        boolean stringTyped = isStringTypedSchema(
                findParameterSchema(data, target.wireName(), target.pathParameter()), resolvedCurrentValue);
        List<Object> alternativeIds = generateAlternativeIds(resolvedCurrentValue, stringTyped);
        RequestTarget mutationTarget = target.pathParameter()
                ? RequestTarget.path(target.wireName())
                : RequestTarget.query(target.wireName());

        for (Object alternativeId : alternativeIds) {
            String fuzzedPathParams = CatsUtil.justReplaceField(rawPathParams, target.payloadKey(), alternativeId).json();
            simpleExecutor.execute(
                    SimpleExecutorContext.builder()
                            .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_AA)
                            .fuzzingData(data)
                            .logger(LOGGER)
                            .scenario("Replace ID parameter [%s] with alternative value [%s] to test for IDOR vulnerability. Original value: [%s]"
                                    .formatted(target.wireName(), alternativeId, resolvedCurrentValue))
                            .fuzzer(this)
                            .payload(data.getPayload())
                            .pathParamsPayload(fuzzedPathParams)
                            .mutationTargets(List.of(mutationTarget))
                            .responseProcessor((response, fuzzingData) ->
                                    checkForIdorVulnerability(response, fuzzingData, resolvedCurrentValue, alternativeId))
                            .build()
            );
        }
    }

    private String resolveBasePathParamsPayload(FuzzingData data) {
        if (runtimeResourcePool == null || StringUtils.isBlank(data.getPathParamsPayload())) {
            return data.getPathParamsPayload();
        }
        try {
            return Optional.ofNullable(runtimeResourcePool.previewEnrichedPathParamsPayload(ServiceData.from(data).build()))
                    .orElse(data.getPathParamsPayload());
        } catch (RuntimeException _) {
            return data.getPathParamsPayload();
        }
    }

    private static Set<String> extractPathVariables(String path) {
        if (StringUtils.isBlank(path)) {
            return Set.of();
        }
        Set<String> variables = new LinkedHashSet<>();
        Arrays.stream(OpenApiUtils.getPathElements(path))
                .filter(segment -> segment.startsWith("{") && segment.endsWith("}") && segment.length() > 2)
                .map(segment -> segment.substring(1, segment.length() - 1))
                .forEach(variables::add);
        return variables;
    }

    private static Schema<?> findParameterSchema(FuzzingData data, String paramName, boolean pathParameter) {
        if (data.getPathItem() == null) {
            return null;
        }
        String expectedIn = pathParameter ? "path" : "query";
        Operation operation = data.getMethod() != null ? HttpMethod.getOperation(data.getMethod(), data.getPathItem()) : null;
        Stream<Parameter> pathParams = Optional.ofNullable(data.getPathItem().getParameters()).stream().flatMap(List::stream);
        Stream<Parameter> opParams = operation != null && operation.getParameters() != null
                ? operation.getParameters().stream() : Stream.empty();
        return Stream.concat(opParams, pathParams)
                .map(param -> resolveParameter(data, param))
                .filter(param -> param != null && paramName.equals(param.getName()) && expectedIn.equals(param.getIn()))
                .map(param -> CatsModelUtils.resolveSchema(param.getSchema(), OpenApiUtils.getComponentSchemas(data.getOpenApi())))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    private static Parameter resolveParameter(FuzzingData data, Parameter parameter) {
        if (parameter == null || StringUtils.isBlank(parameter.get$ref()) || data.getOpenApi() == null
                || data.getOpenApi().getComponents() == null || data.getOpenApi().getComponents().getParameters() == null) {
            return parameter;
        }
        return data.getOpenApi().getComponents().getParameters()
                .getOrDefault(CatsModelUtils.getSimpleRef(parameter.get$ref()), parameter);
    }

    private List<String> findIdFields(Set<String> allFields) {
        return findIdFields(allFields, null);
    }

    private List<String> findIdFields(Set<String> allFields, FuzzingData data) {
        List<String> idFields = new ArrayList<>();

        for (String field : allFields) {
            String candidate = data == null ? field
                    : QueryParamAliases.toWireName(data.getQueryParamAliases(), field);
            String fieldName = getSimpleFieldName(candidate);
            if (isIdField(fieldName)) {
                idFields.add(field);
            }
        }

        return idFields;
    }

    private String getSimpleFieldName(String field) {
        if (field.contains("#")) {
            return field.substring(field.lastIndexOf('#') + 1);
        }
        return field;
    }

    private boolean isIdField(String fieldName) {
        return ID_SUFFIX_PATTERN.matcher(fieldName).matches();
    }

    private void fuzzIdField(FuzzingData data, String idField) {
        String basePayload = resolveBasePayload(data);
        Object currentValue = JsonUtils.getVariableFromJson(basePayload, idField);
        if (JsonUtils.isNotSet(String.valueOf(currentValue))) {
            currentValue = JsonUtils.getVariableFromJson(data.getPayload(), idField);
        }

        String displayField = QueryParamAliases.toWireName(data.getQueryParamAliases(), idField);
        if (JsonUtils.isNotSet(String.valueOf(currentValue))) {
            LOGGER.debug("Field {} has no value set, skipping", displayField);
            return;
        }

        Object resolvedCurrentValue = currentValue;
        boolean stringTyped = isStringTypedField(data, idField, resolvedCurrentValue);
        List<Object> alternativeIds = generateAlternativeIds(resolvedCurrentValue, stringTyped);

        for (Object alternativeId : alternativeIds) {
            String fuzzedPayload = CatsUtil.justReplaceField(data.getPayload(), idField, alternativeId).json();

            simpleExecutor.execute(
                    SimpleExecutorContext.builder()
                            .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_AA)
                            .fuzzingData(data)
                            .logger(LOGGER)
                            .scenario("Replace ID field [%s] with alternative value [%s] to test for IDOR vulnerability. Original value: [%s]"
                                    .formatted(displayField, alternativeId, resolvedCurrentValue))
                            .fuzzer(this)
                            .payload(fuzzedPayload)
                            .mutationTargets(RequestTargetResolver.resolvePayloadField(data, idField))
                            .responseProcessor((response, fuzzingData) ->
                                    checkForIdorVulnerability(response, fuzzingData, resolvedCurrentValue, alternativeId))
                            .build()
            );
        }
    }

    private String resolveBasePayload(FuzzingData data) {
        if (runtimeResourcePool == null || data.getPayload() == null) {
            return data.getPayload();
        }
        try {
            return Optional.ofNullable(runtimeResourcePool.previewEnrichedPayload(ServiceData.from(data).build(), data.getPayload()))
                    .orElse(data.getPayload());
        } catch (RuntimeException _) {
            return data.getPayload();
        }
    }

    private static boolean isStringTypedField(FuzzingData data, String idField, Object currentValue) {
        Schema<?> schema = data.getRequestPropertyTypes() != null ? data.getRequestPropertyTypes().get(idField) : null;
        return isStringTypedSchema(schema, currentValue);
    }

    private static boolean isStringTypedSchema(Schema<?> schema, Object currentValue) {
        if (schema != null) {
            if (CatsModelUtils.isStringSchema(schema)) {
                return true;
            }
            if (CatsModelUtils.isNumberSchema(schema) || CatsModelUtils.isIntegerSchema(schema)) {
                return false;
            }
        }
        return currentValue instanceof String;
    }

    private List<Object> generateAlternativeIds(Object currentValue, boolean stringTyped) {
        List<Object> alternatives = new ArrayList<>();
        String valueStr = String.valueOf(currentValue);

        if (UUID_PATTERN.matcher(valueStr).matches()) {
            alternatives.add(CatsRandom.uuid());
            alternatives.add("00000000-0000-0000-0000-000000000000");
            alternatives.add("11111111-1111-1111-1111-111111111111");
        } else if (NUMERIC_ID_PATTERN.matcher(valueStr).matches()) {
            BigInteger numericValue = new BigInteger(valueStr);
            List<Object> numericAlternatives = List.of(
                    numericValue.add(BigInteger.ONE),
                    numericValue.subtract(BigInteger.ONE),
                    1L,
                    0L,
                    NumberGenerator.generateRandomLong(1, 999999));
            numericAlternatives.stream()
                    .map(candidate -> stringTyped ? String.valueOf(candidate) : candidate)
                    .forEach(alternatives::add);
        } else {
            alternatives.add(valueStr + "_other");
            alternatives.add("other_" + valueStr);
            alternatives.add("test_user_id");
            alternatives.add(CatsRandom.uuid());
        }

        return alternatives.stream()
                .filter(alternative -> !String.valueOf(alternative).equals(valueStr))
                .filter(alternative -> !selfCreatedAlternativeIds.contains(String.valueOf(alternative)))
                .filter(alternative -> runtimeResourcePool == null || !runtimeResourcePool.isKnownPoolValue(alternative))
                .distinct()
                .toList();
    }

    private void checkForIdorVulnerability(CatsResponse response, FuzzingData data, Object currentValue, Object alternativeId) {
        int responseCode = response.getResponseCode();

        if (ResponseCodeFamily.is2xxCode(responseCode)) {
            if (data.getMethod() == HttpMethod.POST) {
                selfCreatedAlternativeIds.add(String.valueOf(alternativeId));
            }
            if (isUnverifiableSuccessfulResponse(response)) {
                testCaseListener.reportResultInfo(LOGGER, data,
                        "Heuristic IDOR check inconclusive",
                        "Request with modified ID returned success [%s], but the response was empty or incomplete and does not demonstrate resource exposure."
                                .formatted(response.responseCodeAsString()));
                return;
            }

            if (responseContainsIdValue(response.getBody(), alternativeId)) {
                testCaseListener.reportResultError(LOGGER, data,
                        CatsResultFactory.Reason.POTENTIAL_IDOR.value(),
                        ("Request with modified ID returned success [%s] and the response contains the alternative ID [%s]. " +
                                "This is a heuristic signal only because resource ownership was not verified.")
                                .formatted(response.responseCodeAsString(), alternativeId));
                return;
            }

            String details = responseContainsIdValue(response.getBody(), currentValue)
                    ? "The response still contains the original ID [%s], so the mutation may have been ignored.".formatted(currentValue)
                    : "The response does not contain the alternative ID [%s], so resource exposure could not be established.".formatted(alternativeId);
            testCaseListener.reportResultInfo(LOGGER, data, "Heuristic IDOR check inconclusive", details);
            return;
        }

        if (ResponseCodeFamily.is4xxCode(responseCode)) {
            testCaseListener.reportResultInfo(LOGGER, data,
                    "IDOR payload rejected",
                    "Request with modified ID correctly returned %s - access properly denied or resource not found"
                            .formatted(response.responseCodeAsString()));
            return;
        }

        if (ResponseCodeFamily.is5xxCode(responseCode)) {
            testCaseListener.reportResultError(LOGGER, data,
                    CatsResultFactory.Reason.SERVER_ERROR.value(),
                    "Server returned %d error when processing modified ID. This may indicate improper error handling."
                            .formatted(responseCode));
            return;
        }

        testCaseListener.reportResultError(LOGGER, data,
                CatsResultFactory.Reason.UNEXPECTED_RESPONSE_CODE.value(),
                "Received unexpected response code %d for IDOR payload. Expected [4XX] for proper access control."
                        .formatted(responseCode));
    }

    private boolean isUnverifiableSuccessfulResponse(CatsResponse response) {
        if (response.getResponseCode() == 204 || response.isBodyTruncated() || response.getBody() == null || response.getBody().isBlank()) {
            return true;
        }
        if (!JsonUtils.isValidJson(response.getBody())) {
            return false;
        }

        JsonElement body = JsonUtils.parseAsJsonElement(response.getBody());
        return body.isJsonNull() || (body.isJsonObject() && body.getAsJsonObject().isEmpty()) ||
                (body.isJsonArray() && body.getAsJsonArray().isEmpty());
    }

    private boolean responseContainsIdValue(String responseBody, Object expectedValue) {
        if (!JsonUtils.isValidJson(responseBody)) {
            return false;
        }
        return containsIdValue(JsonUtils.parseAsJsonElement(responseBody), String.valueOf(expectedValue));
    }

    private boolean containsIdValue(JsonElement element, String expectedValue) {
        if (element == null || element.isJsonNull()) {
            return false;
        }
        if (element.isJsonArray()) {
            for (JsonElement item : element.getAsJsonArray()) {
                if (containsIdValue(item, expectedValue)) {
                    return true;
                }
            }
            return false;
        }
        if (!element.isJsonObject()) {
            return false;
        }

        return element.getAsJsonObject().entrySet().stream().anyMatch(entry ->
                (isIdField(entry.getKey()) && entry.getValue().isJsonPrimitive() &&
                        expectedValue.equals(entry.getValue().getAsJsonPrimitive().getAsString())) ||
                        containsIdValue(entry.getValue(), expectedValue));
    }

    @Override
    public String description() {
        return "detects heuristic IDOR signals by replacing ID fields and verifying alternative IDs in successful responses";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.HEAD, HttpMethod.TRACE);
    }
}
