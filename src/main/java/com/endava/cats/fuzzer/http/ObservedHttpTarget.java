package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.WordUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Restricts follow-up requests to observed, same-origin URLs under the configured API base path.
 */
final class ObservedHttpTarget {
    private ObservedHttpTarget() {
    }

    /**
     * Returns the API-relative path only when the target is safe to replay against the configured server.
     */
    static Optional<String> relativePath(ApiArguments arguments, String target) {
        if (StringUtils.isBlank(target) || StringUtils.isBlank(arguments.getServer())) {
            return Optional.empty();
        }
        try {
            URI base = URI.create(arguments.getServer());
            URI uri = URI.create(target).normalize();
            if (!isSameOrigin(base, uri) || hasUnsafeComponents(uri)) {
                return Optional.empty();
            }
            String basePath = base.getRawPath();
            String prefix = basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;
            return uri.getRawPath().startsWith(prefix + "/")
                    ? Optional.of(uri.getRawPath().substring(prefix.length())) : Optional.empty();
        } catch (IllegalArgumentException | NullPointerException _) {
            return Optional.empty();
        }
    }

    /**
     * Returns the API-relative path for a previously sent request URL, ignoring any query parameters.
     */
    static Optional<String> relativeRequestPath(ApiArguments arguments, String requestUrl) {
        if (StringUtils.isBlank(requestUrl)) {
            return Optional.empty();
        }
        int queryIndex = requestUrl.indexOf('?');
        String withoutQuery = queryIndex >= 0 ? requestUrl.substring(0, queryIndex) : requestUrl;
        return relativePath(arguments, withoutQuery);
    }

    private static boolean isSameOrigin(URI base, URI target) {
        return List.of("http", "https").contains(base.getScheme()) &&
                base.getScheme().equalsIgnoreCase(target.getScheme()) &&
                base.getHost().equalsIgnoreCase(target.getHost()) && port(base) == port(target);
    }

    private static boolean hasUnsafeComponents(URI target) {
        return target.getUserInfo() != null || target.getRawQuery() != null || target.getRawFragment() != null ||
                target.getRawPath() == null || target.getRawPath().matches("(?i).*%(?:2f|5c|2e).*");
    }

    /**
     * Returns the item path only when a POST 201 Location or a POST 200/201 JSON response body identifier
     * proves that this run created that exact item.
     */
    static Optional<String> ownedPath(RuntimeResourcePool pool, ApiArguments arguments, String itemTemplate,
                                      String itemUrl) {
        int index = itemTemplate.lastIndexOf("/{");
        if (index < 1 || !itemTemplate.endsWith("}")) {
            return Optional.empty();
        }
        String collection = itemTemplate.substring(0, index);
        String parameterName = itemTemplate.substring(index + 2, itemTemplate.length() - 1);
        Optional<String> target = relativeRequestPath(arguments, itemUrl);
        if (target.isEmpty() || !matchesTemplate(itemTemplate, target.get())) {
            return Optional.empty();
        }
        return pool.successfulExchanges(collection, HttpMethod.POST).stream()
                .map(exchange -> createdItemPath(arguments, collection, parameterName, exchange))
                .flatMap(Optional::stream)
                .filter(target.get()::equals).findFirst();
    }

    /**
     * Lists concrete item paths created during this run for the supplied item template (e.g. {@code /orders/{id}}).
     */
    static List<String> ownedPaths(RuntimeResourcePool pool, ApiArguments arguments, String itemTemplate) {
        int index = itemTemplate == null ? -1 : itemTemplate.lastIndexOf("/{");
        if (pool == null || index < 1 || !itemTemplate.endsWith("}")) {
            return List.of();
        }
        String collection = itemTemplate.substring(0, index);
        String parameterName = itemTemplate.substring(index + 2, itemTemplate.length() - 1);
        return pool.successfulExchanges(collection, HttpMethod.POST).stream()
                .map(exchange -> createdItemPath(arguments, collection, parameterName, exchange))
                .flatMap(Optional::stream)
                .filter(path -> matchesTemplate(itemTemplate, path))
                .distinct()
                .toList();
    }

    private static Optional<String> createdItemPath(ApiArguments arguments, String collectionTemplate,
                                                    String parameterName,
                                                    RuntimeResourcePool.SuccessfulExchange exchange) {
        if (hasCreatedResourceLocation(exchange)) {
            Optional<String> fromLocation = resolvedLocation(exchange.url(), exchange.location())
                    .flatMap(url -> relativePath(arguments, url));
            if (fromLocation.isPresent()) {
                return fromLocation;
            }
        }
        if ((exchange.wireStatus() != 200 && exchange.wireStatus() != 201) || StringUtils.isBlank(exchange.responseBody())) {
            return Optional.empty();
        }
        Optional<String> collectionPath = relativeRequestPath(arguments, exchange.url())
                .map(path -> path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path)
                .filter(path -> matchesTemplate(collectionTemplate, path));
        return collectionPath.flatMap(s -> extractCreatedId(exchange, collectionTemplate, parameterName)
                .map(id -> s + "/" + id));
    }

    private static Optional<String> extractCreatedId(RuntimeResourcePool.SuccessfulExchange exchange,
                                                     String collectionTemplate, String parameterName) {
        String responseBody = exchange.responseBody();
        if (!JsonUtils.isValidJson(responseBody)) {
            return extractScalarCreatedId(exchange.wireStatus(), responseBody);
        }
        try {
            JsonElement element = JsonUtils.parseAsJsonElement(responseBody);
            if (!element.isJsonObject()) {
                return Optional.empty();
            }
            JsonObject object = element.getAsJsonObject();
            Set<String> candidateNames = candidateIdNames(collectionTemplate, parameterName);
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                if (entry.getValue() != null && entry.getValue().isJsonPrimitive()
                        && candidateNames.contains(normalize(entry.getKey()))) {
                    String value = entry.getValue().getAsString();
                    if (StringUtils.isNotBlank(value) && !value.contains("/")) {
                        return Optional.of(value);
                    }
                }
            }
            return Optional.empty();
        } catch (RuntimeException _) {
            return Optional.empty();
        }
    }

    private static Optional<String> extractScalarCreatedId(int status, String responseBody) {
        if (status != 201 || responseBody == null) {
            return Optional.empty();
        }
        String trimmed = StringUtils.unwrap(responseBody.trim(), '"');
        return trimmed.matches("[A-Za-z0-9_-]{1,64}") ? Optional.of(trimmed) : Optional.empty();
    }

    private static Set<String> candidateIdNames(String collectionTemplate, String parameterName) {
        String resource = normalize(collectionTemplate.substring(collectionTemplate.lastIndexOf('/') + 1));
        Set<String> candidates = new LinkedHashSet<>();
        candidates.add(normalize(parameterName));
        for (String idSuffix : List.of("id", "uuid", "guid")) {
            candidates.add(idSuffix);
            for (String form : WordUtils.nounForms(resource)) {
                candidates.add(form + idSuffix);
            }
        }
        return Set.copyOf(candidates);
    }

    /**
     * Finds the latest successful write ({@code PUT} or {@code PATCH}) to a resource proven to have been created in
     * this run.
     */
    static Optional<OwnedWrite> latestOwnedWrite(RuntimeResourcePool pool, ApiArguments arguments,
                                                 String path, HttpMethod method) {
        return latestOwnedWrite(pool, arguments, path, method, _ -> true);
    }

    static Optional<OwnedWrite> latestOwnedWrite(RuntimeResourcePool pool, ApiArguments arguments,
                                                 String path, HttpMethod method,
                                                 Predicate<RuntimeResourcePool.SuccessfulExchange> filter) {
        return pool.successfulExchanges(path, method).reversed().stream()
                .filter(filter)
                .filter(write -> JsonUtils.isValidJson(write.requestBody()))
                .map(write -> ownedPath(pool, arguments, path, write.url())
                        .map(owned -> new OwnedWrite(owned, write.requestBody())))
                .flatMap(Optional::stream)
                .findFirst();
    }

    /**
     * Finds a successful {@code PUT} to a resource proven to exist in this run: either a {@code PUT} that returned
     * {@code 201 Created} on the path itself, or a {@code PUT} to a resource created by {@code POST}.
     */
    static Optional<OwnedWrite> latestPutTarget(RuntimeResourcePool pool, ApiArguments arguments, String path) {
        return latestOwnedWrite(pool, arguments, path, HttpMethod.PUT, exchange -> exchange.wireStatus() == 201)
                .or(() -> latestCreatedPut(pool, arguments, path))
                .or(() -> latestOwnedWrite(pool, arguments, path, HttpMethod.PUT));
    }

    private static Optional<OwnedWrite> latestCreatedPut(RuntimeResourcePool pool, ApiArguments arguments, String path) {
        return pool.successfulExchanges(path, HttpMethod.PUT).reversed().stream()
                .filter(write -> write.wireStatus() == 201 && JsonUtils.isValidJson(write.requestBody()))
                .map(write -> relativeRequestPath(arguments, write.url())
                        .filter(relative -> matchesTemplate(path, relative))
                        .map(relative -> new OwnedWrite(relative, write.requestBody())))
                .flatMap(Optional::stream)
                .findFirst();
    }

    record OwnedWrite(String path, String body) {
    }

    private static String normalize(String name) {
        return WordUtils.normalizeAlphaNumeric(name);
    }

    static boolean hasCreatedResourceLocation(RuntimeResourcePool.SuccessfulExchange exchange) {
        return exchange.wireStatus() == 201 && exchange.location() != null;
    }

    /**
     * Matches a concrete URL path to a documented OpenAPI path template, without crossing path segments.
     */
    static boolean matchesTemplate(String template, String path) {
        List<String> expected = Arrays.asList(template.split("/", -1));
        List<String> actual = Arrays.asList(path.split("/", -1));
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            if (isTemplateSegment(expected.get(i))) {
                if (actual.get(i).isBlank()) {
                    return false;
                }
            } else if (!expected.get(i).equals(actual.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTemplateSegment(String segment) {
        return segment.matches("\\{[^/]+}");
    }

    /**
     * Resolves relative Location values against the original request URL before validating the destination.
     */
    static Optional<String> resolvedLocation(String requestUrl, String location) {
        try {
            return Optional.of(URI.create(requestUrl).resolve(URI.create(location)).toString());
        } catch (IllegalArgumentException | NullPointerException _) {
            return Optional.empty();
        }
    }

    private static int port(URI uri) {
        return uri.getPort() < 0 ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80) : uri.getPort();
    }
}
