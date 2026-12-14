package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.dsl.DynamicValueResolver;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.QueryParameterSerialization;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.CatsDSLWords;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.HttpUrl;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

final class RequestUrlBuilder {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(RequestUrlBuilder.class);
    private final ApiArguments apiArguments;
    private final AuthArguments authArguments;
    private final FilesArguments filesArguments;
    private final ReportingArguments reportingArguments;

    RequestUrlBuilder(ApiArguments apiArguments, AuthArguments authArguments,
                      FilesArguments filesArguments, ReportingArguments reportingArguments) {
        this.apiArguments = apiArguments;
        this.authArguments = authArguments;
        this.filesArguments = filesArguments;
        this.reportingArguments = reportingArguments;
    }

    String constructUrl(ServiceData data, String processedPayload, String pathParamsPayload,
                        UnaryOperator<String> authQueryApplier) {
        String baseUrl = apiArguments.getServer() + data.getRelativePath();
        String decodedUrl = CatsUtil.unescapeCurlyBrackets(baseUrl);
        logger.debug("Decoded URL: {}", SensitiveDataPolicy.maskUrlForDisplay(decodedUrl, reportingArguments));
        if (!data.isReplaceUrlParams()) {
            String actualUrl = replacePathParams(decodedUrl, processedPayload, data);
            return authQueryApplier.apply(replaceRemovedParams(actualUrl));
        }
        String url = resolveEntityOrNonEntityUrl(data, processedPayload, pathParamsPayload, baseUrl);
        url = addPathParamsIfNotReplaced(url, pathParamsPayload);
        if (data.hasRequestBody()) {
            url = addQueryParamsFromPathParamsPayload(url, data, pathParamsPayload);
        }
        url = addAdditionalQueryParams(url, data);
        url = authQueryApplier.apply(url);
        logger.debug("Replaced URL: {}", SensitiveDataPolicy.maskUrlForDisplay(url, reportingArguments));
        return url;
    }

    String resolveRawRequestTarget(ServiceData data, String processedPayload,
                                   String pathParamsPayload, String constructedUrl) {
        String rawTarget = data.getRawRequestTarget();
        if (StringUtils.isBlank(rawTarget)) {
            return null;
        }
        if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")) {
            return rawTarget;
        }
        String resolved = resolveRemainingPathPlaceholders(rawTarget, data, processedPayload, pathParamsPayload);
        String basePath = extractServerBasePath(apiArguments.getServer());
        if (!basePath.isEmpty() && !resolved.equals(basePath) && !resolved.startsWith(basePath + "/")) {
            resolved = resolved.startsWith("/") ? basePath + resolved : basePath + "/" + resolved;
        }
        return appendConstructedQuery(resolved, constructedUrl);
    }

    String addPathParamsIfNotReplaced(String url, String pathParamsPayload) {
        logger.debug("Using the following path params payload {} for path {}",
                SensitiveDataPolicy.maskPayloadForDisplay(pathParamsPayload, reportingArguments),
                SensitiveDataPolicy.maskUrlForDisplay(url, reportingArguments));
        Set<String> pathVariables = OpenApiUtils.getPathVariables(url);
        logger.debug("Path variables found in the URL: {}", pathVariables);
        String updatedUrl = url;
        for (String pathVariable : pathVariables) {
            Object rawValue = JsonUtils.getVariableFromJson(pathParamsPayload, pathVariable);
            String pathValue = formatPathVariableValue(rawValue);
            updatedUrl = updatedUrl.replace("{" + pathVariable + "}", CatsUtil.urlEncodePathSegment(pathValue));
        }
        return updatedUrl;
    }

    String addQueryParamsFromPathParamsPayload(String url, ServiceData data, String pathParamsPayload) {
        Set<String> queryParams = data.getQueryParams();
        if (StringUtils.isEmpty(pathParamsPayload) || queryParams.isEmpty()) {
            return url;
        }
        logger.debug("Adding query params {} from pathParamsPayload {} for body method", queryParams,
                SensitiveDataPolicy.maskPayloadForDisplay(pathParamsPayload, reportingArguments));
        HttpUrl.Builder httpUrl = HttpUrl.get(url).newBuilder();
        for (String queryParam : queryParams) {
            appendQueryParamFromJson(httpUrl, queryParam, pathParamsPayload, data);
        }
        return httpUrl.build().toString();
    }

    String addAdditionalQueryParams(String startingUrl, ServiceData data) {
        return addAdditionalQueryParams(startingUrl, data.getRelativePath(), buildDynamicContext(data));
    }

    String addAdditionalQueryParams(String startingUrl, String currentPath, Map<String, String> context) {
        HttpUrl.Builder httpUrl = HttpUrl.get(startingUrl).newBuilder();
        for (Map.Entry<String, Object> queryParamEntry : filesArguments.getAdditionalQueryParamsForPath(currentPath).entrySet()) {
            String value = DynamicValueResolver.resolve(String.valueOf(queryParamEntry.getValue()), context);
            httpUrl.addQueryParameter(queryParamEntry.getKey(), value);
        }
        return httpUrl.build().toString();
    }

    private String resolveEntityOrNonEntityUrl(ServiceData data, String processedPayload,
                                               String pathParamsPayload, String baseUrl) {
        if (data.hasRequestBody()) {
            return getPathWithRefDataReplacedForHttpEntityRequests(data, baseUrl);
        }
        boolean mutatedBodyOnNonBodyMethod = data.getAllMutationTargets().contains(RequestTarget.requestBody());
        String pathSourcePayload = mutatedBodyOnNonBodyMethod && StringUtils.isNotEmpty(pathParamsPayload)
                ? pathParamsPayload : processedPayload;
        String url = getPathWithRefDataReplacedForNonHttpEntityRequests(data, pathSourcePayload, baseUrl);
        return mutatedBodyOnNonBodyMethod ? url : addUriParams(processedPayload, data, url);
    }

    private void appendQueryParamFromJson(HttpUrl.Builder httpUrl, String queryParam,
                                          String pathParamsPayload, ServiceData data) {
        Object paramValue = JsonUtils.getVariableFromJson(pathParamsPayload, queryParam);
        if (paramValue == null || JsonUtils.NOT_SET.equals(String.valueOf(paramValue))) {
            return;
        }
        String serializedValue = JsonUtils.serialize(paramValue);
        if (serializedValue != null) {
            buildQueryParameter(queryParam, JsonParser.parseString(serializedValue), data)
                    .forEach(param -> httpUrl.addQueryParameter(param.getKey(), param.getValue()));
        }
    }

    private String addUriParams(String processedPayload, ServiceData data, String currentUrl) {
        if (StringUtils.isEmpty(processedPayload) || "null".equalsIgnoreCase(processedPayload)) {
            return currentUrl;
        }
        HttpUrl.Builder httpUrl = HttpUrl.get(currentUrl).newBuilder();
        buildQueryParameters(processedPayload, data)
                .forEach(param -> httpUrl.addQueryParameter(param.getKey(), param.getValue()));
        return httpUrl.build().toString();
    }

    private String getPathWithRefDataReplacedForNonHttpEntityRequests(ServiceData data, String processedPayload, String startingUrl) {
        String actualUrl = filesArguments.replacePathWithUrlParams(startingUrl);
        if (StringUtils.isNotEmpty(processedPayload)) {
            actualUrl = replacePathParams(actualUrl, processedPayload, data);
            return replaceRemovedParams(actualUrl);
        }
        return replacePathWithRefData(data, actualUrl);
    }

    private String getPathWithRefDataReplacedForHttpEntityRequests(ServiceData data, String startingUrl) {
        String actualUrl = filesArguments.replacePathWithUrlParams(startingUrl);
        return replacePathWithRefData(data, actualUrl);
    }

    private String replacePathWithRefData(ServiceData data, String currentUrl) {
        Map<String, Object> currentPathRefData = FilesArguments.resolveRefData(filesArguments, data.getRelativePath(), data.getHttpMethod());
        logger.debug("Path reference data replacement: path {} has the following reference data: {}",
                data.getRelativePath(), SensitiveDataPolicy.maskFieldsForDisplay(currentPathRefData, reportingArguments));
        if (currentUrl == null || currentPathRefData == null || currentPathRefData.isEmpty()) {
            return currentUrl;
        }
        String updatedUrl = currentUrl;
        for (Map.Entry<String, Object> entry : currentPathRefData.entrySet()) {
            String valueToReplace = DynamicValueResolver.resolve(String.valueOf(entry.getValue()), authArguments.getDynamicVariablesContext());
            updatedUrl = updatedUrl.replace("{" + entry.getKey() + "}", CatsUtil.urlEncodePathSegment(valueToReplace));
            data.getPathParams().add(entry.getKey());
        }
        return updatedUrl;
    }

    private String replacePathParams(String path, String processedPayload, ServiceData data) {
        if (path == null) {
            return null;
        }
        Set<String> pathVariables = OpenApiUtils.getPathVariables(path);
        if (pathVariables.isEmpty()) {
            return path;
        }
        String payloadAsJson = JsonUtils.parseOrConvertToJsonElement(processedPayload).toString();
        String currentPath = path;
        for (String pathVariable : pathVariables) {
            Object pathElementValue = JsonUtils.getVariableFromJson(payloadAsJson, pathVariable);
            data.getPathParams().add(pathVariable);
            currentPath = currentPath.replace("{" + pathVariable + "}",
                    CatsUtil.urlEncodePathSegment(formatPathVariableValue(pathElementValue)));
        }
        return currentPath;
    }

    private String resolveRemainingPathPlaceholders(String rawTarget, ServiceData data,
                                                    String processedPayload, String pathParamsPayload) {
        if (!rawTarget.contains("{")) {
            return rawTarget;
        }
        String resolved = data.isReplaceUrlParams()
                ? replacePathWithRefData(data, filesArguments.replacePathWithUrlParams(rawTarget))
                : rawTarget;
        if (!data.hasRequestBody() && StringUtils.isNotEmpty(processedPayload)) {
            resolved = replacePathParams(resolved, processedPayload, data);
        }
        resolved = addPathParamsIfNotReplaced(resolved, pathParamsPayload);
        return replaceRemovedParams(resolved);
    }

    static String extractServerBasePath(String server) {
        if (StringUtils.isBlank(server)) {
            return "";
        }
        try {
            String rawPath = URI.create(server).getRawPath();
            if (StringUtils.isBlank(rawPath) || "/".equals(rawPath)) {
                return "";
            }
            return rawPath.endsWith("/") ? rawPath.substring(0, rawPath.length() - 1) : rawPath;
        } catch (IllegalArgumentException _) {
            return "";
        }
    }

    private static String appendConstructedQuery(String target, String constructedUrl) {
        if (target.contains("?") || StringUtils.isBlank(constructedUrl)) {
            return target;
        }
        int queryStart = constructedUrl.indexOf('?');
        return queryStart >= 0 ? target + constructedUrl.substring(queryStart) : target;
    }

    private static String replaceRemovedParams(String path) {
        return path.replaceAll("\\{(.*?)}", "");
    }

    private static String formatPathVariableValue(Object value) {
        if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
            String serialized = JsonUtils.serialize(value);
            if (serialized != null) {
                return serialized;
            }
        }
        return String.valueOf(value);
    }

    private List<KeyValuePair<String, String>> buildQueryParameters(String payload, ServiceData data) {
        JsonElement jsonElement = JsonUtils.parseOrConvertToJsonElement(payload);
        if (!jsonElement.isJsonObject()) {
            return List.of();
        }
        Map<String, QueryParameterSerialization> serializations = Optional.ofNullable(data.getQueryParameterSerializations())
                .orElseGet(Collections::emptyMap);
        List<KeyValuePair<String, String>> queryParams = new ArrayList<>();
        for (Map.Entry<String, JsonElement> child : ((JsonObject) jsonElement).entrySet()) {
            appendChildQueryParameters(child, serializations, data, queryParams);
        }
        return queryParams;
    }

    private void appendChildQueryParameters(Map.Entry<String, JsonElement> child,
                                            Map<String, QueryParameterSerialization> serializations,
                                            ServiceData data, List<KeyValuePair<String, String>> queryParams) {
        String key = child.getKey();
        JsonElement value = child.getValue();
        boolean namedQueryParameter = data.getQueryParams().contains(key)
                || serializations.containsKey(key)
                || CatsDSLWords.isExtraField(key);
        if (value.isJsonObject() && !namedQueryParameter && !data.getPathParams().contains(key)) {
            queryParams.addAll(buildQueryParameters(value.toString(), data));
            return;
        }
        if (data.getPathParams().contains(key) && !data.getQueryParams().contains(key) && !CatsDSLWords.isExtraField(key)) {
            return;
        }
        if (value.isJsonNull()) {
            logger.debug("Not adding null query parameter {}", key);
            return;
        }
        queryParams.addAll(buildQueryParameter(key, value, data));
    }

    private List<KeyValuePair<String, String>> buildQueryParameter(String name, JsonElement value, ServiceData data) {
        QueryParameterSerialization serialization = Optional.ofNullable(data.getQueryParameterSerializations())
                .orElseGet(Collections::emptyMap)
                .getOrDefault(name, QueryParameterSerialization.defaults());
        if (value.isJsonObject()) {
            return buildObjectQueryParameter(name, value.getAsJsonObject(), serialization);
        }
        if (!value.isJsonArray()) {
            return List.of(new KeyValuePair<>(name, value.getAsString()));
        }
        List<String> values = queryParameterValues(value.getAsJsonArray());
        if (values.isEmpty()) {
            return Collections.emptyList();
        }
        if (QueryParameterSerialization.FORM.equals(serialization.style()) && serialization.explode()) {
            return values.stream().map(item -> new KeyValuePair<>(name, item)).toList();
        }
        return List.of(new KeyValuePair<>(name, String.join(queryParameterDelimiter(serialization), values)));
    }

    private List<KeyValuePair<String, String>> buildObjectQueryParameter(String name, JsonObject value,
                                                                         QueryParameterSerialization serialization) {
        if (QueryParameterSerialization.DEEP_OBJECT.equals(serialization.style())) {
            List<KeyValuePair<String, String>> parameters = new ArrayList<>();
            value.entrySet().forEach(entry -> addDeepObjectQueryParameters(
                    name + "[" + entry.getKey() + "]", entry.getValue(), parameters));
            return List.copyOf(parameters);
        }
        if (QueryParameterSerialization.FORM.equals(serialization.style()) && serialization.explode()) {
            return value.entrySet().stream()
                    .filter(entry -> !entry.getValue().isJsonNull())
                    .map(entry -> new KeyValuePair<>(entry.getKey(), queryParameterValue(entry.getValue())))
                    .toList();
        }
        List<String> values = new ArrayList<>();
        value.entrySet().stream()
                .filter(entry -> !entry.getValue().isJsonNull())
                .forEach(entry -> {
                    values.add(entry.getKey());
                    values.add(queryParameterValue(entry.getValue()));
                });
        return values.isEmpty()
                ? Collections.emptyList()
                : List.of(new KeyValuePair<>(name, String.join(queryParameterDelimiter(serialization), values)));
    }

    private static String queryParameterDelimiter(QueryParameterSerialization serialization) {
        return switch (serialization.style()) {
            case "spaceDelimited" -> " ";
            case "pipeDelimited" -> "|";
            default -> ",";
        };
    }

    private void addDeepObjectQueryParameters(String name, JsonElement value,
                                              List<KeyValuePair<String, String>> parameters) {
        if (value.isJsonNull()) {
            return;
        }
        if (value.isJsonObject()) {
            value.getAsJsonObject().entrySet().forEach(entry -> addDeepObjectQueryParameters(
                    name + "[" + entry.getKey() + "]", entry.getValue(), parameters));
        } else if (value.isJsonArray()) {
            value.getAsJsonArray().forEach(item -> addDeepObjectQueryParameters(name, item, parameters));
        } else {
            parameters.add(new KeyValuePair<>(name, value.getAsString()));
        }
    }

    private static List<String> queryParameterValues(Iterable<JsonElement> values) {
        List<String> result = new ArrayList<>();
        values.forEach(item -> {
            if (!item.isJsonNull()) {
                result.add(queryParameterValue(item));
            }
        });
        return result;
    }

    private static String queryParameterValue(JsonElement value) {
        return value.isJsonPrimitive() ? value.getAsString() : value.toString();
    }

    private Map<String, String> buildDynamicContext(ServiceData data) {
        Map<String, String> context = new HashMap<>(authArguments.getDynamicVariablesContext());
        context.putAll(data.getDynamicVariables());
        return context;
    }
}
