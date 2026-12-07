package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.WordUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Evaluates whether a {@code 2XX} {@code GET} response after a {@code DELETE} represents a corroborated
 * soft-delete rather than a failed hard-delete.
 */
final class SoftDeleteDetector {
    private static final Set<String> NEGATED_ACTIVE_FLAGS = Set.of("active", "isactive", "enabled", "isenabled");
    private static final Set<String> STRONG_DELETED_FLAGS = Set.of("deleted", "isdeleted", "softdeleted", "issoftdeleted");
    private static final Set<String> GENERAL_INACTIVE_FLAGS = Set.of(
            "archived", "isarchived", "disabled", "isdisabled", "inactive", "isinactive",
            "revoked", "isrevoked", "deactivated", "isdeactivated", "cancelled", "canceled");
    private static final Set<String> STRONG_DELETED_TIMESTAMPS = Set.of(
            "deletedat", "deletedon", "deleteddate", "deletedtimestamp");
    private static final Set<String> GENERAL_INACTIVE_TIMESTAMPS = Set.of(
            "archivedat", "deactivatedat", "revokedat", "disabledat",
            "cancelledat", "canceledat", "removedat", "terminatedat");
    private static final Set<String> LIFECYCLE_STATUS_KEYS = Set.of(
            "state", "status", "lifecyclestate", "resourcestate", "recordstate");
    private static final Set<String> STRONG_DELETED_STATUS_VALUES = Set.of("deleted", "softdeleted", "purged");
    private static final Set<String> GENERAL_INACTIVE_STATUS_VALUES = Set.of(
            "inactive", "archived", "disabled", "deactivated", "revoked",
            "cancelled", "canceled", "terminated", "closed", "void", "voided", "removed", "expired");
    private static final Pattern SOFT_DELETE_ACTION_PATTERN = Pattern.compile(
            "(?i)\\b(?:soft[- ]?delet|inactivat|deactivat|archiv|disabl|revok|cancel|tombston)\\w*\\b");
    private static final Pattern MARK_INACTIVE_PATTERN = Pattern.compile(
            "(?i)\\bmark(?:s|ed|ing)?\\s+(?:as\\s+)?(?:deleted|inactive|disabled|archived)\\b");

    record InactiveMarker(String normalizedKey, String displayValue, boolean strongTombstone) {
    }

    private SoftDeleteDetector() {
    }

    static Optional<String> verifySoftDelete(CatsResponse response, FuzzingData data, RuntimeResourcePool pool,
                                             ApiArguments apiArguments, String relativePath) {
        if (!ResponseCodeFamily.is2xxCode(response.getResponseCode())) {
            return Optional.empty();
        }
        Optional<InactiveMarker> postMarker = findInactiveMarker(response.getBody());
        if (postMarker.isEmpty()) {
            return Optional.empty();
        }
        Optional<String> preBody = findPreDeleteBody(pool, apiArguments, data.getPath(), relativePath);
        boolean wasAlreadyInactive = preBody.flatMap(SoftDeleteDetector::findInactiveMarker).isPresent();
        if (isSoftDeleteDocumented(data.getPathItem())) {
            return Optional.of("documented soft-delete confirmed by %s".formatted(postMarker.get().displayValue()));
        }
        if (preBody.isPresent() && !wasAlreadyInactive) {
            return Optional.of("resource transitioned to inactive state (%s) after DELETE".formatted(postMarker.get().displayValue()));
        }
        if (postMarker.get().strongTombstone() && !wasAlreadyInactive) {
            return Optional.of("deletion tombstone set (%s) after DELETE".formatted(postMarker.get().displayValue()));
        }
        return Optional.empty();
    }

    static Optional<InactiveMarker> findInactiveMarker(String responseBody) {
        if (StringUtils.isBlank(responseBody) || !JsonUtils.isValidJson(responseBody)) {
            return Optional.empty();
        }
        JsonElement element = JsonUtils.parseAsJsonElement(responseBody);
        if (element == null || !element.isJsonObject()) {
            return Optional.empty();
        }
        return findInactiveMarker(element.getAsJsonObject());
    }

    static Optional<InactiveMarker> findInactiveMarker(JsonObject object) {
        InactiveMarker fallback = null;
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            Optional<InactiveMarker> marker = inspectProperty(entry.getKey(), entry.getValue());
            if (marker.isEmpty()) {
                continue;
            }
            if (marker.get().strongTombstone()) {
                return marker;
            }
            if (fallback == null) {
                fallback = marker.get();
            }
        }
        return Optional.ofNullable(fallback);
    }

    private static Optional<InactiveMarker> inspectProperty(String rawKey, JsonElement value) {
        if (value == null || !value.isJsonPrimitive()) {
            return Optional.empty();
        }
        String normKey = WordUtils.normalizeAlphaNumeric(rawKey);
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (primitive.isBoolean()) {
            return inspectBooleanProperty(rawKey, normKey, primitive.getAsBoolean());
        }
        if (isPresentTimestamp(primitive) && (STRONG_DELETED_TIMESTAMPS.contains(normKey) || GENERAL_INACTIVE_TIMESTAMPS.contains(normKey))) {
            return Optional.of(new InactiveMarker(normKey, rawKey + "=<set>", STRONG_DELETED_TIMESTAMPS.contains(normKey)));
        }
        if (primitive.isString() && LIFECYCLE_STATUS_KEYS.contains(normKey)) {
            return inspectStatusProperty(rawKey, normKey, primitive.getAsString());
        }
        return Optional.empty();
    }

    private static Optional<InactiveMarker> inspectBooleanProperty(String rawKey, String normKey, boolean boolVal) {
        if (!boolVal && NEGATED_ACTIVE_FLAGS.contains(normKey)) {
            return Optional.of(new InactiveMarker(normKey, rawKey + "=false", false));
        }
        if (boolVal && STRONG_DELETED_FLAGS.contains(normKey)) {
            return Optional.of(new InactiveMarker(normKey, rawKey + "=true", true));
        }
        if (boolVal && GENERAL_INACTIVE_FLAGS.contains(normKey)) {
            return Optional.of(new InactiveMarker(normKey, rawKey + "=true", false));
        }
        return Optional.empty();
    }

    private static Optional<InactiveMarker> inspectStatusProperty(String rawKey, String normKey, String statusVal) {
        String normVal = WordUtils.normalizeAlphaNumeric(statusVal);
        if (STRONG_DELETED_STATUS_VALUES.contains(normVal)) {
            return Optional.of(new InactiveMarker(normKey, rawKey + "=" + statusVal, true));
        }
        if (GENERAL_INACTIVE_STATUS_VALUES.contains(normVal)) {
            return Optional.of(new InactiveMarker(normKey, rawKey + "=" + statusVal, false));
        }
        return Optional.empty();
    }

    private static boolean isPresentTimestamp(JsonPrimitive primitive) {
        if (primitive.isString()) {
            return StringUtils.isNotBlank(primitive.getAsString());
        }
        return primitive.isNumber() && primitive.getAsDouble() > 0;
    }

    static boolean isSoftDeleteDocumented(PathItem pathItem) {
        if (pathItem == null || pathItem.getDelete() == null) {
            return false;
        }
        Operation deleteOp = pathItem.getDelete();
        if (matchesSoftDeleteDoc(deleteOp.getSummary()) || matchesSoftDeleteDoc(deleteOp.getDescription())) {
            return true;
        }
        if (deleteOp.getResponses() == null) {
            return false;
        }
        return deleteOp.getResponses().entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getKey().startsWith("2"))
                .map(Map.Entry::getValue)
                .map(ApiResponse::getDescription)
                .anyMatch(SoftDeleteDetector::matchesSoftDeleteDoc);
    }

    private static boolean matchesSoftDeleteDoc(String text) {
        return StringUtils.isNotBlank(text)
                && (SOFT_DELETE_ACTION_PATTERN.matcher(text).find() || MARK_INACTIVE_PATTERN.matcher(text).find());
    }

    private static Optional<String> findPreDeleteBody(RuntimeResourcePool pool, ApiArguments apiArguments,
                                                      String contractPath, String relativePath) {
        if (pool == null || StringUtils.isBlank(contractPath) || StringUtils.isBlank(relativePath)) {
            return Optional.empty();
        }
        String normalizedTarget = normalizePath(relativePath);
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.PUT, HttpMethod.PATCH)) {
            Optional<String> match = latestMatchingItemBody(pool, apiArguments, contractPath, method, normalizedTarget);
            if (match.isPresent()) {
                return match;
            }
        }
        return latestMatchingCreatedBody(pool, apiArguments, contractPath, normalizedTarget);
    }

    private static Optional<String> latestMatchingItemBody(RuntimeResourcePool pool, ApiArguments apiArguments,
                                                           String contractPath, HttpMethod method, String normalizedTarget) {
        return pool.successfulExchanges(contractPath, method).reversed().stream()
                .filter(exchange -> StringUtils.isNotBlank(exchange.responseBody()))
                .filter(exchange -> normalizedTarget.equals(resolveRelativePath(apiArguments, exchange.url())))
                .map(RuntimeResourcePool.SuccessfulExchange::responseBody)
                .findFirst();
    }

    private static Optional<String> latestMatchingCreatedBody(RuntimeResourcePool pool, ApiArguments apiArguments,
                                                              String contractPath, String normalizedTarget) {
        int lastSlash = contractPath.lastIndexOf("/{");
        if (lastSlash < 1 || !contractPath.endsWith("}")) {
            return Optional.empty();
        }
        String collectionPath = contractPath.substring(0, lastSlash);
        String itemId = normalizedTarget.substring(normalizedTarget.lastIndexOf('/') + 1);
        return pool.successfulExchanges(collectionPath, HttpMethod.POST).reversed().stream()
                .filter(exchange -> StringUtils.isNotBlank(exchange.responseBody()))
                .filter(exchange -> matchesCreatedItem(apiArguments, exchange, normalizedTarget, itemId))
                .map(RuntimeResourcePool.SuccessfulExchange::responseBody)
                .findFirst();
    }

    private static boolean matchesCreatedItem(ApiArguments apiArguments, RuntimeResourcePool.SuccessfulExchange exchange,
                                              String normalizedTarget, String itemId) {
        if (StringUtils.isNotBlank(exchange.location())) {
            String locPath = resolveRelativePath(apiArguments, exchange.location());
            if (normalizedTarget.equals(locPath)) {
                return true;
            }
        }
        return StringUtils.isNotBlank(itemId) && exchange.responseBody().contains("\"" + itemId + "\"");
    }

    private static String resolveRelativePath(ApiArguments apiArguments, String url) {
        String resolved = CheckDeletedResourcesNotAvailableFuzzer.getRelativePath(url, apiArguments);
        return resolved == null ? null : normalizePath(resolved);
    }

    private static String normalizePath(String path) {
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }
}
