package com.endava.cats.pool;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.WordUtils;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Learns volatile and stable response fields (and headers) per operation by observing repeated reads in the same
 * write epoch and via on-demand read-twice probes. Serves as the single source of truth for field and header
 * volatility across CATS comparison oracles and reporting, falling back to name heuristics only when no empirical
 * observation exists.
 */
@Singleton
public class VolatileFieldRegistry {
    static final int MAX_RESOURCES = 512;
    static final int MAX_PATHS_PER_OPERATION = 2_000;
    private static final int MAX_HEADERS_PER_OPERATION = 256;
    private static final int SERVER_GENERATED_MIN_WRITES = 3;

    private static final Set<String> WRITE_VOLATILE_FIELDS = Set.of(
            "version", "revision", "etag", "timestamp");

    private static final Set<String> HEURISTIC_VOLATILE_FIELDS = Set.of(
            "version", "revision", "etag", "timestamp",
            "traceid", "requestid", "correlationid", "spanid", "xrequestid");

    private static final Set<String> HEURISTIC_VOLATILE_HEADERS = Set.of(
            "date", "etag", "x-request-id", "x-correlation-id",
            "server", "age", "expires", "cf-ray", "x-amzn-trace-id", "set-cookie");

    private static final Set<HttpMethod> WRITE_METHODS = Set.of(
            HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE);

    private static final Set<String> NON_IDENTITY_REQUEST_HEADERS = Set.of(
            "user-agent", "x-cats-trace-id", "x-request-id", "x-correlation-id",
            "traceparent", "tracestate", "date", "content-length");

    private static final String DEFAULT_IDENTITY_SCOPE = "";

    private final Map<ReadKey, ObservedRead> lastReads = lruMap(MAX_RESOURCES);
    private final Map<ReadKey, ObservedHeaders> lastHeaders = lruMap(MAX_RESOURCES);
    private final Map<String, Long> resourceEpochs = lruMap(MAX_RESOURCES * 2);
    private final Map<String, OperationVolatility> operations = new LinkedHashMap<>();
    private final Map<String, VolatilityProbe> probeCache = new LinkedHashMap<>();
    private long globalWriteEpoch;

    /**
     * How a volatile field was identified.
     */
    public enum DetectionSource {
        PASSIVE("passive"),
        PROBE("probe"),
        NAME("name");

        private final String label;

        DetectionSource(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * Result of an active read-twice volatility probe.
     *
     * @param newlyDiscoveredVolatilePaths paths discovered as volatile by this probe
     * @param allVolatilePaths             all learned volatile paths for the operation after the probe
     * @param probeSucceeded               whether the probe received a comparable 2xx JSON response
     * @param probeBody                    raw body returned by the probe read, or {@code null}
     */
    public record VolatilityProbe(Set<String> newlyDiscoveredVolatilePaths, Set<String> allVolatilePaths,
                                  boolean probeSucceeded, String probeBody) {
        static VolatilityProbe failed(Set<String> existingVolatile) {
            return new VolatilityProbe(Set.of(), existingVolatile, false, null);
        }
    }

    /**
     * Reportable record of a volatile field detected for an operation.
     *
     * @param operationPath OpenAPI contract path
     * @param jsonPath      normalized JSON path (e.g. {@code $.items[].lastSeen})
     * @param source        how volatility was detected ({@code PASSIVE}, {@code PROBE}, or {@code NAME})
     */
    public record VolatileFieldRecord(String operationPath, String jsonPath, DetectionSource source) {
    }

    /**
     * Decides whether {@code jsonPath} is volatile for {@code operationPath}.
     * Decision order: (1) learned volatile, (2) learned stable (overrides name heuristic), (3) name heuristic fallback.
     *
     * @param operationPath OpenAPI path template (e.g. {@code /items/{id}})
     * @param jsonPath      field name or normalized JSON path (e.g. {@code $.items[].lastSeen})
     * @return {@code true} when the field should be treated as volatile
     */
    public synchronized boolean isVolatile(String operationPath, String jsonPath) {
        String path = JsonVolatilityDiff.normalizePath(jsonPath);
        if (path.isEmpty()) {
            return false;
        }
        OperationVolatility op = StringUtils.isBlank(operationPath) ? null : operations.get(operationPath);
        if (op != null && op.isLearnedVolatile(path)) {
            return true;
        }
        if (op != null && op.stablePaths.contains(path)) {
            return false;
        }
        if (isHeuristicVolatileField(JsonVolatilityDiff.leafKey(path))) {
            recordHeuristicHit(operationPath, path);
            return true;
        }
        return false;
    }

    /**
     * Decides whether {@code jsonPath} is volatile across write comparisons (such as repeated PUTs or read-after-write).
     * Combines read volatility ({@link #isVolatile(String, String)}) with write-mutated audit-timestamp and
     * optimistic-locking fields ({@code version}, {@code revision}, {@code etag}, {@code updatedAt}, etc.) that stay
     * constant across GETs yet legitimately change on every write.
     *
     * @param operationPath OpenAPI path template
     * @param jsonPath      field name or normalized JSON path
     * @return {@code true} when write-comparison oracles should ignore changes on this path
     */
    public synchronized boolean isWriteVolatile(String operationPath, String jsonPath) {
        if (isVolatile(operationPath, jsonPath)) {
            return true;
        }
        String path = JsonVolatilityDiff.normalizePath(jsonPath);
        return !path.isEmpty() && isWriteAuditOrVersionField(JsonVolatilityDiff.leafKey(path));
    }

    private static boolean isWriteAuditOrVersionField(String key) {
        if (StringUtils.isBlank(key)) {
            return false;
        }
        return WRITE_VOLATILE_FIELDS.contains(WordUtils.normalizeAlphaNumeric(key))
                || WordUtils.isAuditTimestampField(key);
    }

    /**
     * Checks whether {@code jsonPath} has already been empirically proven stable across at least two reads.
     *
     * @param operationPath OpenAPI path template
     * @param jsonPath      field name or normalized JSON path
     * @return {@code true} when proven stable and not volatile
     */
    public synchronized boolean isLearnedStable(String operationPath, String jsonPath) {
        String path = JsonVolatilityDiff.normalizePath(jsonPath);
        OperationVolatility op = StringUtils.isBlank(operationPath) ? null : operations.get(operationPath);
        return op != null && !path.isEmpty() && !op.isLearnedVolatile(path) && op.stablePaths.contains(path);
    }

    /**
     * Decides whether a response header is volatile for {@code operationPath}.
     * Falls back to standard volatile HTTP headers when no empirical observation exists.
     *
     * @param operationPath OpenAPI path template
     * @param headerName    HTTP header name (case-insensitive)
     * @return {@code true} when the header should be treated as volatile
     */
    public synchronized boolean isVolatileHeader(String operationPath, String headerName) {
        if (StringUtils.isBlank(headerName)) {
            return false;
        }
        String normalized = headerName.trim().toLowerCase(Locale.ROOT);
        OperationVolatility op = StringUtils.isBlank(operationPath) ? null : operations.get(operationPath);
        if (op != null && op.volatileHeaders.contains(normalized)) {
            return true;
        }
        if (op != null && op.stableHeaders.contains(normalized)) {
            return false;
        }
        return isHeuristicVolatileHeader(normalized);
    }

    /**
     * Returns all empirically learned volatile JSON paths ({@link DetectionSource#PASSIVE} or
     * {@link DetectionSource#PROBE}) for {@code operationPath}.
     *
     * @param operationPath OpenAPI path template
     * @return unmodifiable set of learned volatile JSON paths
     */
    public synchronized Set<String> volatilePaths(String operationPath) {
        OperationVolatility op = StringUtils.isBlank(operationPath) ? null : operations.get(operationPath);
        return op == null ? Set.of() : op.learnedVolatilePaths();
    }

    /**
     * Returns all JSON paths empirically proven equal across at least two reads for {@code operationPath}.
     *
     * @param operationPath OpenAPI path template
     * @return unmodifiable set of learned stable JSON paths
     */
    public synchronized Set<String> stablePaths(String operationPath) {
        OperationVolatility op = StringUtils.isBlank(operationPath) ? null : operations.get(operationPath);
        return op == null ? Set.of() : Set.copyOf(op.stablePaths);
    }

    /**
     * Returns whether at least one pair of reads has been compared for {@code operationPath}.
     *
     * @param operationPath OpenAPI path template
     * @return {@code true} when empirical observations exist for the operation
     */
    public synchronized boolean hasObservations(String operationPath) {
        OperationVolatility op = StringUtils.isBlank(operationPath) ? null : operations.get(operationPath);
        return op != null && op.hasReadObservations;
    }

    /**
     * Returns whether a field appears to be computed/generated by the server rather than persisted as sent.
     * A path is server-generated only when observed across at least 3 writes, never matching any sent value
     * (including on the parent collection POST), and not appearing to be a prefix truncation.
     *
     * @param operationPath OpenAPI path template
     * @param jsonPath      field name or normalized JSON path
     * @return {@code true} when empirically identified as server-generated
     */
    public synchronized boolean isServerGenerated(String operationPath, String jsonPath) {
        String path = JsonVolatilityDiff.normalizePath(jsonPath);
        if (StringUtils.isBlank(operationPath) || path.isEmpty()) {
            return false;
        }
        OperationVolatility op = operations.get(operationPath);
        if (op == null) {
            return false;
        }
        WriteMatchStats stats = op.writeStats.get(path);
        if (stats == null || !stats.isServerGenerated()) {
            return false;
        }
        return !matchedOnParentCollection(operationPath, path);
    }

    /**
     * Passively observes a GET response body for {@code resourceUrl} at the given {@code writeEpoch}.
     * When a previous read of the same URL occurred in the same write epoch, differing paths are marked
     * volatile ({@link DetectionSource#PASSIVE}) and equal paths are marked stable.
     *
     * @param resourceUrl   concrete resource URL
     * @param operationPath OpenAPI path template
     * @param body          raw JSON response body
     * @param writeEpoch    write epoch active at the time of this read
     */
    public synchronized void observeRead(String resourceUrl, String operationPath, String body, long writeEpoch) {
        observeRead(resourceUrl, operationPath, DEFAULT_IDENTITY_SCOPE, body, writeEpoch);
    }

    /**
     * Passively observes a GET response body for {@code (resourceUrl, identityScope)} at the given {@code writeEpoch}.
     * Only reads made under the same identity scope are compared, preventing identity-dependent fields from being
     * misclassified as volatile.
     *
     * @param resourceUrl   concrete resource URL
     * @param operationPath OpenAPI path template
     * @param identityScope caller identity scope key
     * @param body          raw JSON response body
     * @param writeEpoch    write epoch active at the time of this read
     */
    public synchronized void observeRead(String resourceUrl, String operationPath, String identityScope,
                                         String body, long writeEpoch) {
        if (StringUtils.isBlank(resourceUrl) || StringUtils.isBlank(operationPath)) {
            return;
        }
        Optional<JsonSnapshot.SnapshotNode> currentOpt = JsonVolatilityDiff.snapshot(body);
        if (currentOpt.isEmpty()) {
            return;
        }
        ReadKey readKey = new ReadKey(normalizeResourceUrl(resourceUrl), StringUtils.defaultString(identityScope));
        JsonSnapshot.SnapshotNode current = currentOpt.get();
        ObservedRead previous = lastReads.get(readKey);
        if (previous != null && previous.writeEpoch() == writeEpoch && previous.operationPath().equals(operationPath)) {
            JsonVolatilityDiff.DiffResult diff = JsonVolatilityDiff.diff(previous.snapshot(), current);
            applyDiff(operationPath, diff, DetectionSource.PASSIVE, Set.of());
        }
        lastReads.put(readKey, new ObservedRead(operationPath, writeEpoch, current));
    }

    /**
     * Passively observes response headers for {@code resourceUrl} at the given {@code writeEpoch}.
     *
     * @param resourceUrl   concrete resource URL
     * @param operationPath OpenAPI path template
     * @param headers       response header map
     * @param writeEpoch    write epoch active at the time of this read
     */
    public synchronized void observeResponseHeaders(String resourceUrl, String operationPath,
                                                    Map<String, String> headers, long writeEpoch) {
        observeResponseHeaders(resourceUrl, operationPath, DEFAULT_IDENTITY_SCOPE, headers, writeEpoch);
    }

    /**
     * Passively observes response headers for {@code (resourceUrl, identityScope)} at the given {@code writeEpoch}.
     *
     * @param resourceUrl   concrete resource URL
     * @param operationPath OpenAPI path template
     * @param identityScope caller identity scope key
     * @param headers       response header map
     * @param writeEpoch    write epoch active at the time of this read
     */
    public synchronized void observeResponseHeaders(String resourceUrl, String operationPath, String identityScope,
                                                    Map<String, String> headers, long writeEpoch) {
        if (StringUtils.isBlank(resourceUrl) || StringUtils.isBlank(operationPath) || headers == null || headers.isEmpty()) {
            return;
        }
        Map<String, String> normalized = normalizeHeaders(headers);
        ReadKey readKey = new ReadKey(normalizeResourceUrl(resourceUrl), StringUtils.defaultString(identityScope));
        ObservedHeaders previous = lastHeaders.get(readKey);
        if (previous != null && previous.writeEpoch() == writeEpoch && previous.operationPath().equals(operationPath)) {
            applyHeaderDiff(operationPath, previous.headers(), normalized);
        }
        lastHeaders.put(readKey, new ObservedHeaders(operationPath, writeEpoch, normalized));
    }

    /**
     * Executes a standalone read-twice probe (two back-to-back calls to {@code read}) for {@code operationPath}.
     * Results are cached per operation for the run.
     *
     * @param operationPath OpenAPI path template
     * @param read          supplier issuing one GET request
     * @return probe result describing newly discovered and cumulative volatile paths
     */
    public VolatilityProbe probe(String operationPath, Supplier<CatsResponse> read) {
        if (StringUtils.isBlank(operationPath) || read == null) {
            return VolatilityProbe.failed(Set.of());
        }
        VolatilityProbe cached = cachedProbe(operationPath);
        if (cached != null) {
            return cached;
        }
        CatsResponse first = read.get();
        if (!isComparableResponse(first)) {
            return VolatilityProbe.failed(volatilePaths(operationPath));
        }
        return probe(operationPath, first.getBody(), read);
    }

    /**
     * Executes an on-demand single-GET probe against an already-fetched {@code baselineBody} before an oracle
     * reports a finding. Results are cached per operation for the run.
     *
     * @param operationPath OpenAPI path template
     * @param baselineBody  the oracle's already-fetched response body
     * @param read          supplier issuing one extra GET request
     * @return probe result describing newly discovered and cumulative volatile paths
     */
    public VolatilityProbe probe(String operationPath, String baselineBody, Supplier<CatsResponse> read) {
        if (StringUtils.isBlank(operationPath) || StringUtils.isBlank(baselineBody) || read == null) {
            return VolatilityProbe.failed(volatilePaths(operationPath));
        }
        VolatilityProbe cached = cachedProbe(operationPath);
        if (cached != null) {
            return cached;
        }
        Set<String> volatileBefore = volatilePaths(operationPath);
        CatsResponse probeResponse = read.get();
        if (!isComparableResponse(probeResponse)) {
            return VolatilityProbe.failed(volatilePaths(operationPath));
        }
        return recordProbeResult(operationPath, baselineBody, probeResponse.getBody(), volatileBefore);
    }

    /**
     * Advances the write epoch for {@code requestUrl}, its parent collection, and any cached descendants.
     *
     * @param requestUrl concrete request URL of the non-GET write
     * @return new global write epoch value
     */
    public synchronized long recordWrite(String requestUrl) {
        globalWriteEpoch++;
        if (StringUtils.isBlank(requestUrl)) {
            return globalWriteEpoch;
        }
        String writeKey = resourceEpochKey(requestUrl);
        resourceEpochs.put(writeKey, globalWriteEpoch);
        bumpRelatedResourceEpochs(writeKey, globalWriteEpoch);
        return globalWriteEpoch;
    }

    /**
     * Returns the current write epoch for {@code resourceUrl}.
     *
     * @param resourceUrl concrete resource URL
     * @return active write epoch (0 when no writes to this resource or its hierarchy have occurred)
     */
    public synchronized long currentWriteEpoch(String resourceUrl) {
        if (StringUtils.isBlank(resourceUrl)) {
            return 0L;
        }
        return resourceEpochs.getOrDefault(resourceEpochKey(resourceUrl), 0L);
    }

    /**
     * Single passive observation hook invoked whenever CATS records a completed HTTP exchange.
     *
     * @param data     service call metadata
     * @param request  sent request
     * @param response received response
     */
    public synchronized void observeExchange(ServiceData data, CatsRequest request, CatsResponse response) {
        if (data == null || request == null || response == null || data.getHttpMethod() == null) {
            return;
        }
        String operationPath = StringUtils.isNotBlank(data.getContractPath())
                ? data.getContractPath() : data.getRelativePath();
        if (StringUtils.isBlank(operationPath)) {
            return;
        }
        if (WRITE_METHODS.contains(data.getHttpMethod())) {
            recordWrite(request.getUrl());
            if (isTrackableWriteResponse(data, response)) {
                observeWrite(operationPath, request.getPayload(), request.getUrl(), response.getBody());
            }
            return;
        }
        if (isEligiblePassiveItemGet(data, operationPath, response)) {
            String identityScope = identityScope(data, request);
            long epoch = currentWriteEpoch(request.getUrl());
            observeRead(request.getUrl(), operationPath, identityScope, response.getBody(), epoch);
            observeResponseHeaders(request.getUrl(), operationPath, identityScope, headerMap(response), epoch);
        }
    }

    /**
     * Observes a successful write request/response pair to learn which response fields are server-generated.
     *
     * @param operationPath OpenAPI path template
     * @param requestBody   sent request body
     * @param requestUrl    sent request URL
     * @param responseBody  2xx response body
     */
    public synchronized void observeWrite(String operationPath, String requestBody, String requestUrl, String responseBody) {
        if (StringUtils.isBlank(operationPath) || StringUtils.isBlank(responseBody)) {
            return;
        }
        Map<String, Set<String>> responsePrimitives = JsonVolatilityDiff.primitiveStringsByPath(responseBody);
        if (responsePrimitives.isEmpty()) {
            return;
        }
        RequestVocabulary vocab = RequestVocabulary.from(requestBody, requestUrl, operationPath);
        Set<String> sentAllValues = collectSentValues(vocab, requestBody);
        Map<String, Set<String>> sentByPath = JsonVolatilityDiff.primitiveStringsByPath(requestBody);
        OperationVolatility op = operations.computeIfAbsent(operationPath, _ -> new OperationVolatility());
        responsePrimitives.forEach((path, returnedValues) ->
                recordWriteFieldMatch(op, path, returnedValues, sentAllValues, sentByPath.get(path)));
    }

    /**
     * Returns volatile fields grouped by operation path for {@code cats-summary-report.json}.
     *
     * @return unmodifiable sorted map of operation path to sorted JSON paths
     */
    public synchronized Map<String, List<String>> volatileFieldsByOperation() {
        Map<String, List<String>> summary = new LinkedHashMap<>();
        operations.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    List<String> paths = entry.getValue().volatilePaths.keySet().stream().sorted().toList();
                    if (!paths.isEmpty()) {
                        summary.put(entry.getKey(), paths);
                    }
                });
        return Map.copyOf(summary);
    }

    /**
     * Returns all volatile field records (operation, path, detection source) sorted for HTML reporting.
     *
     * @return immutable sorted list of volatile field records
     */
    public synchronized List<VolatileFieldRecord> allVolatileFieldRecords() {
        return operations.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .flatMap(entry -> entry.getValue().volatilePaths.entrySet().stream()
                        .sorted(Map.Entry.comparingByKey())
                        .map(field -> new VolatileFieldRecord(entry.getKey(), field.getKey(), field.getValue())))
                .sorted(Comparator.comparing(VolatileFieldRecord::operationPath)
                        .thenComparing(VolatileFieldRecord::jsonPath))
                .toList();
    }

    /**
     * Clears all learned volatility state between runs.
     */
    public synchronized void clear() {
        lastReads.clear();
        lastHeaders.clear();
        resourceEpochs.clear();
        operations.clear();
        probeCache.clear();
        globalWriteEpoch = 0L;
    }

    /**
     * Single source of truth for name-based volatile field fallback heuristics.
     *
     * @param key property key name
     * @return {@code true} when the key matches known volatile or audit-timestamp naming conventions
     */
    public static boolean isHeuristicVolatileField(String key) {
        if (StringUtils.isBlank(key)) {
            return false;
        }
        return HEURISTIC_VOLATILE_FIELDS.contains(WordUtils.normalizeAlphaNumeric(key))
                || WordUtils.isAuditTimestampField(key);
    }

    /**
     * Single source of truth for standard volatile HTTP response header names.
     *
     * @param headerName HTTP header name
     * @return {@code true} when the header is a standard volatile response header
     */
    public static boolean isHeuristicVolatileHeader(String headerName) {
        return StringUtils.isNotBlank(headerName)
                && HEURISTIC_VOLATILE_HEADERS.contains(headerName.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Diffs two JSON bodies using normalized paths and unordered-array multiset comparison.
     *
     * @param firstBody  earlier JSON body
     * @param secondBody later JSON body
     * @return set of differing normalized JSON paths, or empty if either body is not a valid JSON container
     */
    public static Optional<Set<String>> diffJsonBodies(String firstBody, String secondBody) {
        return JsonVolatilityDiff.diffBodies(firstBody, secondBody)
                .map(JsonVolatilityDiff.DiffResult::differingPaths);
    }

    /**
     * Appends an object property key to a normalized JSON path, using dot notation for simple identifiers and
     * escaped bracket notation ({@code ['...']}) for keys containing path delimiters.
     *
     * @param parentPath parent normalized JSON path (e.g. {@code $} or {@code $.items[]})
     * @param key        object property key
     * @return collision-free child JSON path
     */
    public static String appendObjectKey(String parentPath, String key) {
        return JsonVolatilityDiff.appendObjectKey(parentPath, key);
    }

    /**
     * Checks whether {@code path} is a synthetic array-cardinality marker ({@code <path>#length}) rather than
     * a JSON field path.
     *
     * @param path normalized diff path
     * @return {@code true} for synthetic array-length diff markers
     */
    public static boolean isSyntheticLengthPath(String path) {
        return JsonVolatilityDiff.isSyntheticLengthPath(path);
    }

    /**
     * Performs a 3-way structural comparison of {@code beforeBody}, {@code afterBody}, and {@code probeBody}
     * pivoted on the shared {@code afterBody} snapshot tree, returning paths whose PUT-induced changes persisted
     * into the confirmation read {@code probeBody}.
     *
     * @param beforeBody  response body before the repeated operation
     * @param afterBody   response body after the repeated operation
     * @param probeBody   response body from an immediate follow-up confirmation read
     * @param ignoredPath predicate matching paths already known to be write-volatile before the confirmation read
     * @return persistent differing paths, or empty if any body is not a valid JSON container
     */
    public static Optional<Set<String>> persistentDiffs(String beforeBody, String afterBody, String probeBody,
                                                        Predicate<String> ignoredPath) {
        return JsonVolatilityDiff.persistentDiffs(beforeBody, afterBody, probeBody, ignoredPath);
    }

    private synchronized VolatilityProbe cachedProbe(String operationPath) {
        return probeCache.get(operationPath);
    }

    private synchronized VolatilityProbe recordProbeResult(String operationPath, String baselineBody,
                                                           String probeBody, Set<String> volatileBefore) {
        Optional<JsonVolatilityDiff.DiffResult> diffOpt = JsonVolatilityDiff.diffBodies(baselineBody, probeBody);
        if (diffOpt.isEmpty()) {
            return VolatilityProbe.failed(volatilePaths(operationPath));
        }
        JsonVolatilityDiff.DiffResult diff = diffOpt.get();
        applyDiff(operationPath, diff, DetectionSource.PROBE, volatileBefore);
        Set<String> newlyDiscovered = diff.volatileCandidatePaths().stream()
                .filter(path -> !JsonVolatilityDiff.isSyntheticLengthPath(path))
                .filter(path -> !volatileBefore.contains(path))
                .collect(Collectors.toUnmodifiableSet());
        VolatilityProbe result = new VolatilityProbe(newlyDiscovered, volatilePaths(operationPath), true, probeBody);
        probeCache.put(operationPath, result);
        return result;
    }

    private void applyDiff(String operationPath, JsonVolatilityDiff.DiffResult diff,
                           DetectionSource source, Set<String> previousLearnedVolatile) {
        OperationVolatility op = operations.computeIfAbsent(operationPath, _ -> new OperationVolatility());
        op.hasReadObservations = true;
        diff.volatileCandidatePaths().stream()
                .filter(path -> !JsonVolatilityDiff.isSyntheticLengthPath(path))
                .forEach(path -> op.markVolatile(path, source, previousLearnedVolatile));
        diff.equalPaths().forEach(op::markStable);
    }

    private void applyHeaderDiff(String operationPath, Map<String, String> previous, Map<String, String> current) {
        OperationVolatility op = operations.computeIfAbsent(operationPath, _ -> new OperationVolatility());
        Set<String> allNames = new LinkedHashSet<>(previous.keySet());
        allNames.addAll(current.keySet());
        for (String name : allNames) {
            if (Objects.equals(previous.get(name), current.get(name))) {
                op.markStableHeader(name);
            } else {
                op.markVolatileHeader(name);
            }
        }
    }

    private void recordHeuristicHit(String operationPath, String path) {
        if (StringUtils.isBlank(operationPath)) {
            return;
        }
        OperationVolatility op = operations.computeIfAbsent(operationPath, _ -> new OperationVolatility());
        if (!op.volatilePaths.containsKey(path) && op.volatilePaths.size() < MAX_PATHS_PER_OPERATION) {
            op.volatilePaths.put(path, DetectionSource.NAME);
        }
    }

    private void bumpRelatedResourceEpochs(String writeKey, long epoch) {
        Set<String> tracked = new LinkedHashSet<>(resourceEpochs.keySet());
        lastReads.keySet().forEach(key -> tracked.add(resourceEpochKey(key.normalizedUrl())));
        lastHeaders.keySet().forEach(key -> tracked.add(resourceEpochKey(key.normalizedUrl())));
        for (String existing : tracked) {
            if (isRelatedResource(writeKey, existing)) {
                resourceEpochs.put(existing, epoch);
            }
        }
    }

    private static boolean isRelatedResource(String writeKey, String candidateKey) {
        return writeKey.equals(candidateKey)
                || candidateKey.startsWith(writeKey + "/")
                || writeKey.startsWith(candidateKey + "/");
    }

    private boolean matchedOnParentCollection(String operationPath, String path) {
        int lastParam = operationPath.lastIndexOf("/{");
        if (lastParam < 1) {
            return false;
        }
        OperationVolatility parent = operations.get(operationPath.substring(0, lastParam));
        if (parent == null) {
            return false;
        }
        WriteMatchStats parentStats = parent.writeStats.get(path);
        return parentStats != null && parentStats.everMatchedSentValue;
    }

    private static Set<String> collectSentValues(RequestVocabulary vocab, String requestBody) {
        Set<String> values = new LinkedHashSet<>();
        vocab.values().forEach(value -> values.add(JsonVolatilityDiff.canonicalComparable(value)));
        values.addAll(JsonVolatilityDiff.allPrimitiveStrings(requestBody));
        return values;
    }

    private static void recordWriteFieldMatch(OperationVolatility op, String path, Set<String> returnedValues,
                                              Set<String> sentAllValues, Set<String> sentAtSamePath) {
        if (op.writeStats.size() >= MAX_PATHS_PER_OPERATION && !op.writeStats.containsKey(path)) {
            return;
        }
        WriteMatchStats stats = op.writeStats.computeIfAbsent(path, _ -> new WriteMatchStats());
        stats.observations++;
        for (String returned : returnedValues) {
            if (sentAllValues.contains(JsonVolatilityDiff.canonicalComparable(returned))) {
                stats.everMatchedSentValue = true;
            }
            if (JsonVolatilityDiff.isPrefixTruncation(returned, sentAtSamePath)) {
                stats.looksLikeTruncation = true;
            }
        }
    }

    private static boolean isEligiblePassiveItemGet(ServiceData data, String operationPath, CatsResponse response) {
        return data.getHttpMethod() == HttpMethod.GET
                && operationPath.contains("{")
                && isComparableResponse(response)
                && StringUtils.isBlank(data.getRawRequestTarget())
                && !data.hasDeclaredMutation()
                && Optional.ofNullable(data.getSkippedHeaders()).orElse(Set.of()).isEmpty();
    }

    private static boolean isTrackableWriteResponse(ServiceData data, CatsResponse response) {
        return data.getHttpMethod() != HttpMethod.DELETE
                && isComparableResponse(response)
                && StringUtils.isBlank(data.getRawRequestTarget());
    }

    private static boolean isComparableResponse(CatsResponse response) {
        if (response == null || response.isBodyTruncated()) {
            return false;
        }
        int code = response.getResponseCode();
        return ResponseCodeFamily.is2xxCode(code) && code != 204 && code != 205
                && StringUtils.isNotBlank(response.getBody());
    }

    private static Map<String, String> headerMap(CatsResponse response) {
        if (response.getHeaders() == null || response.getHeaders().isEmpty()) {
            return Map.of();
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (KeyValuePair<String, String> header : response.getHeaders()) {
            if (header != null && StringUtils.isNotBlank(header.getKey())) {
                map.put(header.getKey(), Objects.toString(header.getValue(), ""));
            }
        }
        return map;
    }

    private static Map<String, String> normalizeHeaders(Map<String, String> headers) {
        Map<String, String> normalized = new LinkedHashMap<>();
        headers.forEach((key, value) -> {
            if (StringUtils.isNotBlank(key)) {
                normalized.put(key.trim().toLowerCase(Locale.ROOT), Objects.toString(value, ""));
            }
        });
        return Map.copyOf(normalized);
    }

    private static String normalizeResourceUrl(String url) {
        String withoutFragment = StringUtils.substringBefore(url.trim(), "#");
        return withoutFragment.length() > 1 && withoutFragment.endsWith("/")
                ? withoutFragment.substring(0, withoutFragment.length() - 1)
                : withoutFragment;
    }

    private static String resourceEpochKey(String url) {
        return normalizeResourceUrl(StringUtils.substringBefore(url.trim(), "?"));
    }

    private static <K, V> Map<K, V> lruMap(int maxEntries) {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxEntries;
            }
        };
    }

    private static String identityScope(ServiceData data, CatsRequest request) {
        String explicitIdentity = StringUtils.defaultString(data.getIdentity()).trim();
        String headersHash = hashIdentityHeaders(request.getHeaders());
        return (data.isAddUserHeaders() ? "auth:" : "anon:") + explicitIdentity + ":" + headersHash;
    }

    private static String hashIdentityHeaders(List<KeyValuePair<String, Object>> headers) {
        if (headers == null || headers.isEmpty()) {
            return "";
        }
        List<String> canonical = headers.stream()
                .filter(header -> header != null && StringUtils.isNotBlank(header.getKey()))
                .filter(header -> !NON_IDENTITY_REQUEST_HEADERS.contains(
                        header.getKey().trim().toLowerCase(Locale.ROOT)))
                .map(header -> header.getKey().trim().toLowerCase(Locale.ROOT)
                        + "=" + Objects.toString(header.getValue(), ""))
                .sorted()
                .toList();
        return canonical.isEmpty() ? "" : sha256Hex(String.join("\n", canonical));
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private record ReadKey(String normalizedUrl, String identityScope) {
    }

    private record ObservedRead(String operationPath, long writeEpoch, JsonSnapshot.SnapshotNode snapshot) {
    }

    private record ObservedHeaders(String operationPath, long writeEpoch, Map<String, String> headers) {
    }

    private static final class WriteMatchStats {
        private int observations;
        private boolean everMatchedSentValue;
        private boolean looksLikeTruncation;

        private boolean isServerGenerated() {
            return observations >= SERVER_GENERATED_MIN_WRITES && !everMatchedSentValue && !looksLikeTruncation;
        }
    }

    private static final class OperationVolatility {
        private final Map<String, DetectionSource> volatilePaths = new LinkedHashMap<>();
        private final Set<String> stablePaths = new LinkedHashSet<>();
        private final Set<String> volatileHeaders = new LinkedHashSet<>();
        private final Set<String> stableHeaders = new LinkedHashSet<>();
        private final Map<String, WriteMatchStats> writeStats = new LinkedHashMap<>();
        private boolean hasReadObservations;

        private boolean isLearnedVolatile(String path) {
            DetectionSource source = volatilePaths.get(path);
            return source == DetectionSource.PASSIVE || source == DetectionSource.PROBE;
        }

        private Set<String> learnedVolatilePaths() {
            return volatilePaths.entrySet().stream()
                    .filter(entry -> entry.getValue() == DetectionSource.PASSIVE || entry.getValue() == DetectionSource.PROBE)
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toUnmodifiableSet());
        }

        private void markVolatile(String path, DetectionSource source, Set<String> previousLearnedVolatile) {
            stablePaths.remove(path);
            if (volatilePaths.size() >= MAX_PATHS_PER_OPERATION && !volatilePaths.containsKey(path)) {
                return;
            }
            if (source == DetectionSource.PROBE && !previousLearnedVolatile.contains(path)) {
                volatilePaths.put(path, DetectionSource.PROBE);
            } else if (!isLearnedVolatile(path)) {
                volatilePaths.put(path, source);
            }
        }

        private void markStable(String path) {
            if (isLearnedVolatile(path)) {
                return;
            }
            if (volatilePaths.get(path) == DetectionSource.NAME) {
                volatilePaths.remove(path);
            }
            if (stablePaths.size() < MAX_PATHS_PER_OPERATION) {
                stablePaths.add(path);
            }
        }

        private void markVolatileHeader(String header) {
            stableHeaders.remove(header);
            if (volatileHeaders.size() < MAX_HEADERS_PER_OPERATION) {
                volatileHeaders.add(header);
            }
        }

        private void markStableHeader(String header) {
            if (!volatileHeaders.contains(header) && stableHeaders.size() < MAX_HEADERS_PER_OPERATION) {
                stableHeaders.add(header);
            }
        }
    }
}
