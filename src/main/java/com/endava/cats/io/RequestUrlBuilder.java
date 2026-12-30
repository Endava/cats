package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.dsl.DynamicValueResolver;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.QueryParameterSerialization;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.CatsDSLWords;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.google.common.base.Splitter;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import okhttp3.HttpUrl;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class RequestUrlBuilder {
    private static final Pattern QUERY_PLACEHOLDER = Pattern.compile("([^=]*)=\\{([^{}]+)}");
    private static final Pattern FORM_PARAMETER_PREFIX = Pattern.compile("^[\\w.\\[\\]%-]+=");

    private record UrlParameters(JsonObject values, boolean malformed) {
        private static final UrlParameters EMPTY = new UrlParameters(null, false);
        private static final UrlParameters MALFORMED_PAYLOAD = new UrlParameters(null, true);
    }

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
            return authQueryApplier.apply(resolveExplicitPath(decodedUrl, processedPayload, pathParamsPayload, data));
        }
        String url = resolveEntityOrNonEntityUrl(data, processedPayload, pathParamsPayload, baseUrl);
        if (data.hasRequestBody()) {
            url = addPathParamsIfNotReplaced(url, pathParamsPayload);
            url = addQueryParamsFromPathParamsPayload(url, data, pathParamsPayload);
        }
        url = addAdditionalQueryParams(url, data);
        url = authQueryApplier.apply(url);
        logger.debug("Replaced URL: {}", SensitiveDataPolicy.maskUrlForDisplay(url, reportingArguments));
        return url;
    }

    private String resolveExplicitPath(String url, String payload, String pathParamsPayload, ServiceData data) {
        boolean bodyMutation = data.getAllMutationTargets().contains(RequestTarget.requestBody());
        UrlParameters parameters = readProcessedParameters(payload, data, bodyMutation);
        String path = replacePathParams(url, parameters.values(), data);
        JsonObject urlParameters = data.hasRequestBody() ? readUrlParameters(pathParamsPayload, true).values() : parameters.values();
        return resolveQueryPlaceholders(resolveMissingPathParams(path, pathParamsPayload, data, parameters.malformed()), urlParameters, data, true);
    }

    /**
     * Some contracts declare the query as part of the path, such as {@code /sessions?key={key}&active={active}}. Placeholders are replaced when
     * they have a value, and left out otherwise. Declared query parameters are already added to the URL on their own, except for explicit paths.
     */
    private String resolveQueryPlaceholders(String url, JsonObject parameters, ServiceData data, boolean explicitPath) {
        Set<String> declared = Set.copyOf(List.of(queryOf(StringUtils.defaultIfBlank(data.getContractPath(), data.getRelativePath())).split("&")));
        String query = queryOf(url);
        if (declared.stream().noneMatch(pair -> QUERY_PLACEHOLDER.matcher(pair).matches())) {
            return url;
        }
        String resolved = Arrays.stream(query.split("&")).map(pair -> declared.contains(pair) ? resolveQueryPlaceholder(pair, parameters, data, explicitPath) : pair)
                .filter(Predicate.not(String::isEmpty)).collect(Collectors.joining("&"));
        String withoutFragment = StringUtils.substringBefore(url, "#");
        return StringUtils.substringBefore(withoutFragment, "?") + (resolved.isEmpty() ? "" : "?" + resolved) + url.substring(withoutFragment.length());
    }

    private static String queryOf(String url) {
        return StringUtils.substringAfter(StringUtils.substringBefore(url, "#"), "?");
    }

    private String resolveQueryPlaceholder(String pair, JsonObject parameters, ServiceData data, boolean explicitPath) {
        Matcher placeholder = QUERY_PLACEHOLDER.matcher(pair);
        if (!placeholder.matches()) {
            return pair;
        }
        String queryName = placeholder.group(1);
        String name = placeholder.group(2);
        if (!explicitPath && data.declaresQueryParam(name)) {
            return "";
        }
        data.getPathParams().add(name);
        boolean suppliedByUser = !explicitPath && filesArguments.getAdditionalQueryParamsForPath(data.getRelativePath()).containsKey(queryName);
        Optional<JsonElement> value = suppliedByUser ? Optional.empty() : queryPlaceholderValue(name, parameters, data);
        return value.map(element -> serializeQueryPlaceholder(queryName, name, element, data)).orElse("");
    }

    private String serializeQueryPlaceholder(String queryName, String name, JsonElement value, ServiceData data) {
        List<KeyValuePair<String, String>> values = queryName.equals(name) && data.declaresQueryParam(name) && !value.isJsonNull()
                ? buildQueryParameter(name, value, data) : List.of(new KeyValuePair<>(queryName, formatJsonElementPathValue(value)));
        return values.stream().map(pair -> CatsUtil.urlEncodePathSegment(pair.getKey()) + "=" + CatsUtil.urlEncodePathSegment(pair.getValue()))
                .collect(Collectors.joining("&"));
    }

    private Optional<JsonElement> queryPlaceholderValue(String name, JsonObject parameters, ServiceData data) {
        boolean fuzzed = data.isFuzzedField(name, RequestTarget.Location.PATH) || data.isFuzzedField(name, RequestTarget.Location.QUERY);
        Map<String, Object> refData = fuzzed || data.hasResolvedUrlParams() || !data.isReplaceRefData()
                ? Map.of() : Optional.ofNullable(FilesArguments.resolveRefData(filesArguments, data.getRelativePath(), data.getHttpMethod())).orElse(Map.of());
        Optional<Object> pinned = Stream.of("path#", "path.", "query#", "query.", "").map(prefix -> refData.get(prefix + name)).filter(Objects::nonNull).findFirst();
        return pinned.isEmpty() ? Optional.ofNullable(parameters).map(values -> values.get(name))
                : pinned.map(String::valueOf).filter(Predicate.not(ServiceCaller.CATS_REMOVE_FIELD::equalsIgnoreCase))
                .map(value -> new JsonPrimitive(DynamicValueResolver.resolve(value, authArguments.getDynamicVariablesContext())));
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
        JsonObject urlParameters = readUrlParameters(data.hasRequestBody() ? pathParamsPayload : processedPayload, true).values();
        String resolved = resolveRemainingPathPlaceholders(resolveQueryPlaceholders(rawTarget, urlParameters, data, true), data, processedPayload, pathParamsPayload);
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
        JsonObject topLevel = readUrlParameters(pathParamsPayload, true).values();
        String updatedUrl = url;
        for (String pathVariable : pathVariables) {
            String pathValue = resolveTopLevelPathValue(topLevel, pathParamsPayload, pathVariable);
            updatedUrl = updatedUrl.replace("{" + pathVariable + "}", CatsUtil.urlEncodePathSegment(pathValue));
        }
        return updatedUrl;
    }

    String addQueryParamsFromPathParamsPayload(String url, ServiceData data, String pathParamsPayload) {
        Map<String, Object> refData = data.isReplaceRefData()
                ? FilesArguments.resolveRefData(filesArguments, data.getRelativePath(), data.getHttpMethod())
                : Map.of();
        String urlParamsPayload = withPinnedFields(StringUtils.defaultIfEmpty(pathParamsPayload, "{}"), data, refData);
        JsonObject topLevel = readUrlParameters(urlParamsPayload, true).values();
        Set<String> queryParams = sentQueryParams(data, refData, topLevel);
        if (queryParams.isEmpty()) {
            return url;
        }
        HttpUrl existingUrl = HttpUrl.get(url);
        HttpUrl.Builder httpUrl = existingUrl.newBuilder();
        stripBareDeclaredQueryPlaceholders(httpUrl, existingUrl, queryParams);
        logger.debug("Adding query params {} from pathParamsPayload {} for body method", queryParams,
                SensitiveDataPolicy.maskPayloadForDisplay(urlParamsPayload, reportingArguments));
        for (String queryParam : queryParams) {
            if (appendExplicitQueryRefData(httpUrl, queryParam, refData, data)) {
                continue;
            }
            String payloadKey = data.queryParamPayloadKey(queryParam);
            if (topLevel.has(payloadKey)) {
                appendDirectQueryElement(httpUrl, queryParam, topLevel.get(payloadKey), data);
            } else {
                queryElementFromJson(urlParamsPayload, payloadKey)
                        .ifPresent(element -> appendDirectQueryElement(httpUrl, queryParam, element, data));
            }
        }
        return httpUrl.build().toString();
    }

    /**
     * Pins can also be for a field of a query object, such as {@code query.filter.status}.
     */
    private String withPinnedFields(String urlParamsPayload, ServiceData data, Map<String, Object> refData) {
        String updated = urlParamsPayload;
        for (Map.Entry<String, Object> pin : refData.entrySet()) {
            String path = FieldCorrelationEvaluator.normalizeFieldPath(StringUtils.defaultString(pin.getKey()));
            String field = Strings.CS.removeStart(path, "query#");
            if (!field.contains("#") || !data.declaresQueryParam(StringUtils.substringBefore(field, "#")) || !RefDataPayloadRewriter.namesOnlyUrlParameter(data, path)
                    || data.isFuzzedField(field, RequestTarget.Location.QUERY)) {
                continue;
            }
            Object value = pin.getValue() instanceof String text ? DynamicValueResolver.resolveAsTypedValue(text, buildDynamicContext(data)) : pin.getValue();
            updated = ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(value)) ? JsonUtils.deleteNode(updated, field)
                    : FieldCorrelationEvaluator.setOrInsertField(updated, field, value, true);
        }
        return updated;
    }

    /**
     * Optional query parameters are not generated for requests with a body, but they are still sent when they have a value or are pinned.
     */
    private Set<String> sentQueryParams(ServiceData data, Map<String, Object> refData, JsonObject urlParams) {
        Set<String> names = new LinkedHashSet<>(Optional.ofNullable(data.getQueryParams()).orElse(Set.of()));
        Set<String> pathVariables = OpenApiUtils.getPathVariables(StringUtils.defaultIfBlank(data.getContractPath(), data.getRelativePath()));
        Set<String> configured = filesArguments.getAdditionalQueryParamsForPath(data.getRelativePath()).keySet();
        data.declaredQueryParams().stream().filter(Predicate.not(configured::contains))
                .filter(name -> hasOwnValue(urlParams, name, data, pathVariables) || findQueryRefDataKey(refData, name, data) != null)
                .sorted().forEach(names::add);
        return names;
    }

    private static boolean hasOwnValue(JsonObject urlParams, String name, ServiceData data, Set<String> pathVariables) {
        String payloadKey = data.queryParamPayloadKey(name);
        return urlParams != null && urlParams.has(payloadKey) && !pathVariables.contains(payloadKey);
    }

    private static String findQueryRefDataKey(Map<String, Object> refData, String name, ServiceData data) {
        String explicitKey = findExplicitLocationKey(refData, "query", name);
        boolean pinnedByName = explicitKey == null && data.hasRequestBody() && refData.containsKey(name)
                && !OpenApiUtils.getPathVariables(data.getRelativePath()).contains(name) && RefDataPayloadRewriter.namesOnlyUrlParameter(data, name);
        return pinnedByName ? name : explicitKey;
    }

    private boolean appendExplicitQueryRefData(HttpUrl.Builder httpUrl, String queryParam,
                                               Map<String, Object> refData, ServiceData data) {
        String explicitKey = findQueryRefDataKey(refData, queryParam, data);
        if (explicitKey == null || data.isFuzzedField(queryParam, RequestTarget.Location.QUERY)) {
            return false;
        }
        Object rawValue = refData.get(explicitKey);
        if (rawValue == null || ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(rawValue))) {
            return true;
        }
        Object resolved = rawValue instanceof String text
                ? DynamicValueResolver.resolveAsTypedValue(text, buildDynamicContext(data))
                : rawValue;
        if (resolved == null) {
            return true;
        }
        String serialized = JsonUtils.serialize(resolved);
        if (serialized != null) {
            appendDirectQueryElement(httpUrl, queryParam, JsonParser.parseString(serialized), data);
        }
        return true;
    }

    private static String findExplicitLocationKey(Map<String, Object> refData, String location, String name) {
        if (refData == null || refData.isEmpty()) {
            return null;
        }
        String hashKey = location + "#" + name;
        if (refData.containsKey(hashKey)) {
            return hashKey;
        }
        String dotKey = location + "." + name;
        return refData.containsKey(dotKey) ? dotKey : null;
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
            String withUrlParams = filesArguments.replacePathWithUrlParams(baseUrl);
            return replacePathWithRefData(data, resolveQueryPlaceholders(withUrlParams, readUrlParameters(pathParamsPayload, true).values(), data, false));
        }
        boolean mutatedBodyOnNonBodyMethod = data.getAllMutationTargets().contains(RequestTarget.requestBody());
        UrlParameters primaryParams = readPrimaryParameters(processedPayload, pathParamsPayload, data, mutatedBodyOnNonBodyMethod);
        String path = filesArguments.replacePathWithUrlParams(baseUrl);
        String url = primaryParams.values() == null
                ? replacePathWithRefData(data, path) : replacePathParams(path, primaryParams.values(), data);
        url = resolveQueryPlaceholders(resolveMissingPathParams(url, pathParamsPayload, data, primaryParams.malformed()), primaryParams.values(), data, false);
        return mutatedBodyOnNonBodyMethod ? url : addUriParams(primaryParams.values(), data, url);
    }

    private static UrlParameters readPrimaryParameters(String payload, String pathParamsPayload, ServiceData data, boolean bodyMutation) {
        if (bodyMutation && StringUtils.isNotEmpty(pathParamsPayload)) {
            return readUrlParameters(pathParamsPayload, true);
        }
        return readProcessedParameters(payload, data, bodyMutation);
    }

    private static UrlParameters readProcessedParameters(String payload, ServiceData data, boolean bodyMutation) {
        if (!data.hasRequestBody() && !bodyMutation && data.getPayloadFormat() == PayloadFormat.FORM
                && hasFormParameterPrefix(payload)) {
            return readFormParameters(payload);
        }
        return readUrlParameters(payload, data.isValidJson());
    }

    private void appendDirectQueryElement(HttpUrl.Builder httpUrl, String queryParam, JsonElement element, ServiceData data) {
        if (element != null && !element.isJsonNull()) {
            buildQueryParameter(queryParam, element, data)
                    .forEach(param -> httpUrl.addQueryParameter(param.getKey(), param.getValue()));
        }
    }

    private static Optional<JsonElement> queryElementFromJson(String pathParamsPayload, String payloadKey) {
        return Optional.ofNullable(JsonUtils.getVariableFromJson(pathParamsPayload, payloadKey))
                .filter(value -> !JsonUtils.NOT_SET.equals(String.valueOf(value)))
                .map(JsonUtils::serialize)
                .map(JsonParser::parseString);
    }

    private String addUriParams(JsonObject parameters, ServiceData data, String currentUrl) {
        HttpUrl existingUrl = HttpUrl.get(currentUrl);
        HttpUrl.Builder httpUrl = existingUrl.newBuilder();
        stripBareDeclaredQueryPlaceholders(httpUrl, existingUrl, data.getQueryParams());
        if (parameters == null) {
            return httpUrl.build().toString();
        }
        buildQueryParameters(parameters, data)
                .forEach(param -> httpUrl.addQueryParameter(param.getKey(), param.getValue()));
        return httpUrl.build().toString();
    }

    private static void stripBareDeclaredQueryPlaceholders(HttpUrl.Builder builder, HttpUrl existing, Set<String> declaredQueryParams) {
        if (existing.querySize() == 0 || declaredQueryParams == null || declaredQueryParams.isEmpty()) {
            return;
        }
        for (String name : existing.queryParameterNames()) {
            if (declaredQueryParams.contains(name)) {
                List<String> values = existing.queryParameterValues(name);
                if (!values.isEmpty() && values.stream().allMatch(Objects::isNull)) {
                    builder.removeAllQueryParameters(name);
                }
            }
        }
    }

    private String replacePathWithRefData(ServiceData data, String currentUrl) {
        Map<String, Object> currentPathRefData = FilesArguments.resolveRefData(filesArguments, data.getRelativePath(), data.getHttpMethod());
        logger.debug("Path reference data replacement: path {} has the following reference data: {}",
                data.getRelativePath(), SensitiveDataPolicy.maskFieldsForDisplay(currentPathRefData, reportingArguments));
        if (data.hasResolvedUrlParams() || currentUrl == null || currentPathRefData == null || currentPathRefData.isEmpty()) {
            return currentUrl;
        }
        String updatedUrl = currentUrl;
        for (Map.Entry<String, Object> entry : currentPathRefData.entrySet()) {
            String pathVar = resolvePathRefDataVar(entry.getKey(), currentPathRefData);
            if (pathVar != null) {
                String valueToReplace = DynamicValueResolver.resolve(String.valueOf(entry.getValue()), authArguments.getDynamicVariablesContext());
                updatedUrl = updatedUrl.replace("{" + pathVar + "}", CatsUtil.urlEncodePathSegment(valueToReplace));
                data.getPathParams().add(pathVar);
            }
        }
        return updatedUrl;
    }

    private static String resolvePathRefDataVar(String key, Map<String, Object> currentPathRefData) {
        if (key.startsWith("query#") || key.startsWith("query.")) {
            return null;
        }
        boolean explicitPathKey = key.startsWith("path#") || key.startsWith("path.");
        String pathVar = explicitPathKey ? key.substring("path.".length()) : key;
        if (!explicitPathKey && findExplicitLocationKey(currentPathRefData, "path", pathVar) != null) {
            return null;
        }
        return pathVar;
    }

    private String replacePathParams(String path, JsonObject parameters, ServiceData data) {
        if (path == null || parameters == null) {
            return path;
        }
        Set<String> pathVariables = OpenApiUtils.getPathVariables(path);
        if (pathVariables.isEmpty()) {
            return path;
        }
        String payloadAsJson = parameters.toString();
        String currentPath = path;
        for (String pathVariable : pathVariables) {
            data.getPathParams().add(pathVariable);
            if (parameters.has(pathVariable)) {
                currentPath = currentPath.replace("{" + pathVariable + "}",
                        CatsUtil.urlEncodePathSegment(formatJsonElementPathValue(parameters.get(pathVariable))));
                continue;
            }
            Object pathElementValue = JsonUtils.getVariableFromJson(payloadAsJson, pathVariable);
            if (!JsonUtils.NOT_SET.equals(pathElementValue) || data.isFuzzedField(pathVariable, RequestTarget.Location.PATH)) {
                currentPath = currentPath.replace("{" + pathVariable + "}",
                        CatsUtil.urlEncodePathSegment(formatPathVariableValue(pathElementValue)));
            }
        }
        return currentPath;
    }

    private String resolveMissingPathParams(String url, String pathParamsPayload, ServiceData data, boolean malformedPayload) {
        if (!url.contains("{")) {
            return url;
        }
        String resolved = replacePathParams(url, readUrlParameters(pathParamsPayload, true).values(), data);
        return malformedPayload ? replaceRemovedParams(resolved) : addPathParamsIfNotReplaced(resolved, null);
    }

    private String resolveRemainingPathPlaceholders(String rawTarget, ServiceData data,
                                                    String processedPayload, String pathParamsPayload) {
        if (!rawTarget.contains("{")) {
            return rawTarget;
        }
        String resolved = data.isReplaceUrlParams()
                ? replacePathWithRefData(data, filesArguments.replacePathWithUrlParams(rawTarget))
                : rawTarget;
        if (data.hasRequestBody()) {
            return replaceRemovedParams(addPathParamsIfNotReplaced(resolved, pathParamsPayload));
        }
        boolean bodyMutation = data.getAllMutationTargets().contains(RequestTarget.requestBody());
        UrlParameters parameters = readPrimaryParameters(processedPayload, pathParamsPayload, data, bodyMutation);
        resolved = replacePathParams(resolved, parameters.values(), data);
        return resolveMissingPathParams(resolved, pathParamsPayload, data, false);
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

    private static String resolveTopLevelPathValue(JsonObject topLevel, String pathParamsPayload, String pathVariable) {
        if (topLevel != null && topLevel.has(pathVariable)) {
            return formatJsonElementPathValue(topLevel.get(pathVariable));
        }
        return formatPathVariableValue(JsonUtils.getVariableFromJson(pathParamsPayload, pathVariable));
    }

    private static String formatJsonElementPathValue(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return "null";
        }
        return element.isJsonPrimitive() ? element.getAsString() : element.toString();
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

    private List<KeyValuePair<String, String>> buildQueryParameters(JsonObject parameters, ServiceData data) {
        Map<String, QueryParameterSerialization> serializations = Optional.ofNullable(data.getQueryParameterSerializations())
                .orElseGet(Collections::emptyMap);
        List<KeyValuePair<String, String>> queryParams = new ArrayList<>();
        for (Map.Entry<String, JsonElement> child : parameters.entrySet()) {
            appendChildQueryParameters(child, serializations, data, queryParams);
        }
        return queryParams;
    }

    private static UrlParameters readUrlParameters(String payload, boolean declaredValid) {
        if (StringUtils.isBlank(payload)) {
            return UrlParameters.EMPTY;
        }
        if (!declaredValid && !JsonUtils.isSyntacticallyValidJson(payload)) {
            return UrlParameters.MALFORMED_PAYLOAD;
        }
        try {
            JsonElement parsed = hasFormParameterPrefix(payload)
                    ? JsonUtils.parseOrConvertToJsonElement(payload) : JsonUtils.parseAsJsonElement(payload);
            if (parsed instanceof JsonObject object) {
                return new UrlParameters(object, false);
            }
            return !declaredValid || JsonUtils.isSyntacticallyValidJson(payload)
                    ? UrlParameters.EMPTY : UrlParameters.MALFORMED_PAYLOAD;
        } catch (JsonParseException _) {
            return UrlParameters.MALFORMED_PAYLOAD;
        }
    }

    private static boolean hasFormParameterPrefix(String payload) {
        return payload != null && FORM_PARAMETER_PREFIX.matcher(payload).find();
    }

    private static UrlParameters readFormParameters(String payload) {
        JsonObject parameters = new JsonObject();
        try {
            for (String pair : Splitter.on('&').split(payload)) {
                String[] parts = pair.split("=", 2);
                if (parts.length != 2 || parts[0].isEmpty()) {
                    return UrlParameters.MALFORMED_PAYLOAD;
                }
                String name = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                String value = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                appendFormParameter(parameters, name, value);
            }
            return new UrlParameters(parameters, false);
        } catch (IllegalArgumentException _) {
            return UrlParameters.MALFORMED_PAYLOAD;
        }
    }

    private static void appendFormParameter(JsonObject parameters, String name, String value) {
        JsonElement existing = parameters.get(name);
        if (existing == null) {
            parameters.addProperty(name, value);
            return;
        }
        if (existing instanceof JsonArray values) {
            values.add(value);
            return;
        }
        JsonArray values = new JsonArray();
        values.add(existing);
        values.add(value);
        parameters.add(name, values);
    }

    private void appendChildQueryParameters(Map.Entry<String, JsonElement> child,
                                            Map<String, QueryParameterSerialization> serializations,
                                            ServiceData data, List<KeyValuePair<String, String>> queryParams) {
        String key = child.getKey();
        JsonElement value = child.getValue();
        boolean queryPayloadKey = data.isQueryParamPayloadKey(key);
        boolean namedQueryParameter = queryPayloadKey
                || (!data.hasCollidingQueryParam(key) && serializations.containsKey(key))
                || CatsDSLWords.isExtraField(key);
        if (value.isJsonObject() && !namedQueryParameter && !data.getPathParams().contains(key)) {
            queryParams.addAll(buildQueryParameters(value.getAsJsonObject(), data));
            return;
        }
        if (data.getPathParams().contains(key) && !queryPayloadKey && !CatsDSLWords.isExtraField(key)) {
            return;
        }
        if (value.isJsonNull()) {
            logger.debug("Not adding null query parameter {}", key);
            return;
        }
        queryParams.addAll(buildQueryParameter(data.queryParamWireName(key), value, data));
    }

    private List<KeyValuePair<String, String>> buildQueryParameter(String name, JsonElement value, ServiceData data) {
        QueryParameterSerialization serialization = Optional.ofNullable(data.getQueryParameterSerializations())
                .orElseGet(Collections::emptyMap)
                .getOrDefault(name, QueryParameterSerialization.defaults());
        if (value.isJsonObject()) {
            Set<String> topLevelQueryParams = Optional.ofNullable(data.getQueryParams()).orElseGet(Collections::emptySet);
            return buildObjectQueryParameter(name, value.getAsJsonObject(), serialization, topLevelQueryParams);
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
                                                                         QueryParameterSerialization serialization,
                                                                         Set<String> topLevelQueryParams) {
        if (QueryParameterSerialization.DEEP_OBJECT.equals(serialization.style())) {
            List<KeyValuePair<String, String>> parameters = new ArrayList<>();
            value.entrySet().forEach(entry -> addDeepObjectQueryParameters(
                    name + "[" + entry.getKey() + "]", entry.getValue(), parameters));
            return List.copyOf(parameters);
        }
        if (QueryParameterSerialization.FORM.equals(serialization.style()) && serialization.explode()) {
            List<KeyValuePair<String, String>> parameters = new ArrayList<>();
            value.entrySet().stream()
                    .filter(entry -> entry.getKey().equals(name) || !topLevelQueryParams.contains(entry.getKey()))
                    .forEach(entry -> addFormExplodedObjectProperty(entry.getKey(), entry.getValue(), parameters));
            return List.copyOf(parameters);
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

    private static void addFormExplodedObjectProperty(String propertyName, JsonElement propertyValue,
                                                      List<KeyValuePair<String, String>> parameters) {
        if (propertyValue == null || propertyValue.isJsonNull()) {
            return;
        }
        if (propertyValue instanceof JsonArray array) {
            queryParameterValues(array).forEach(item -> parameters.add(new KeyValuePair<>(propertyName, item)));
            return;
        }
        parameters.add(new KeyValuePair<>(propertyName, queryParameterValue(propertyValue)));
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
