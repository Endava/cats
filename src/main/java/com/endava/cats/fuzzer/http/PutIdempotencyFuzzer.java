package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.pool.VolatileFieldRegistry;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonElement;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Repeats the same successful PUT twice on a resource created in this run and compares the two GET representations.
 * Both GETs must succeed before the comparison can establish whether repeated PUTs changed resource state.
 */
@HttpFuzzer
@SecondPhaseFuzzer
@Singleton
public class PutIdempotencyFuzzer implements Fuzzer {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(PutIdempotencyFuzzer.class);
    private final RuntimeResourcePool pool;
    private final ApiArguments arguments;
    private final FilterArguments filterArguments;
    private final SimpleExecutor executor;
    private final TestCaseListener listener;
    private final VolatileFieldRegistry volatileFieldRegistry;

    /** Creates a bounded PUT replay check with an isolated volatile-field registry. */
    public PutIdempotencyFuzzer(RuntimeResourcePool pool, ApiArguments arguments, FilterArguments filterArguments,
                                SimpleExecutor executor, TestCaseListener listener) {
        this(pool, arguments, filterArguments, executor, listener, new VolatileFieldRegistry());
    }

    /** Creates a bounded PUT replay check using only resources owned by the current run. */
    @Inject
    public PutIdempotencyFuzzer(RuntimeResourcePool pool, ApiArguments arguments, FilterArguments filterArguments,
                                SimpleExecutor executor, TestCaseListener listener,
                                VolatileFieldRegistry volatileFieldRegistry) {
        this.pool = pool;
        this.arguments = arguments;
        this.filterArguments = filterArguments;
        this.executor = executor;
        this.listener = listener;
        this.volatileFieldRegistry = volatileFieldRegistry;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (!hasInScopeReadWithoutConditionalHeaders(data)) {
            logger.skip("PUT idempotency needs an in-scope item GET without conditional headers for {}", data.getPath());
            return;
        }
        Optional<ObservedHttpTarget.OwnedWrite> baseline =
                ObservedHttpTarget.latestOwnedWrite(pool, arguments, data.getPath(), HttpMethod.PUT);
        if (baseline.isEmpty()) {
            logger.skip("No successful PUT to a resource created by POST 201 Location was observed for {}", data.getPath());
            return;
        }
        checkRepeatedPut(data, baseline.get());
    }

    private boolean hasInScopeReadWithoutConditionalHeaders(FuzzingData data) {
        return data.getMethod() == HttpMethod.PUT && data.getPathItem() != null && data.getPathItem().getGet() != null &&
                filterArguments.isHttpMethodSupplied(HttpMethod.GET) && data.getHeaders() != null &&
                data.getHeaders().stream().noneMatch(header -> header.getName().equalsIgnoreCase("If-Match") ||
                        header.getName().equalsIgnoreCase("If-None-Match"));
    }

    /** Stops the sequence as soon as a step fails, preventing further writes to an unverified resource. */
    private void checkRepeatedPut(FuzzingData data, ObservedHttpTarget.OwnedWrite baseline) {
        if (!repeatPut(data, baseline)) {
            return;
        }
        Optional<String> before = readAfterPut(data, baseline.path(), null);
        if (before.isEmpty()) {
            return;
        }
        if (repeatPut(data, baseline)) {
            readAfterPut(data, baseline.path(), before.get());
        }
    }

    private boolean repeatPut(FuzzingData data, ObservedHttpTarget.OwnedWrite baseline) {
        AtomicBoolean succeeded = new AtomicBoolean();
        executor.execute(SimpleExecutorContext.builder().fuzzer(this).logger(logger).fuzzingData(data)
                .path(baseline.path()).payload(baseline.body()).replaceRefData(false).replaceUrlParams(false)
                .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                .scenario("Repeat a previously successful PUT on a resource created in this run")
                .responseProcessor((response, context) -> {
                    succeeded.set(isSuccessful(response));
                    reportPutResponse(response, context, succeeded.get());
                }).build());
        return succeeded.get();
    }

    private void reportPutResponse(CatsResponse response, FuzzingData data, boolean succeeded) {
        if (ResponseCodeFamily.is5xxCode(response.getResponseCode())) {
            listener.reportResultError(logger, data, Reason.PUT_RETRY_SERVER_ERROR.value(), "Repeating a successful PUT returned {}", response.responseCodeAsString());
            return;
        }
        if (!succeeded) {
            listener.reportResultWarn(logger, data, Reason.PUT_RETRY_REJECTED.value(), "Repeating a successful PUT returned {}", response.responseCodeAsString());
            return;
        }
        if (response.getResponseCode() == ResponseCodeFamily.STATUS_CREATED) {
            listener.reportResultError(logger, data, Reason.REPEATED_CREATE_PUT.value(),
                    "Repeating a successful PUT on an existing resource returned 201 Created instead of 200 OK or 204 No Content");
            return;
        }
        listener.reportResultInfo(logger, data, "Repeated PUT returned {}", response.responseCodeAsString());
    }

    /** Returns a comparable state snapshot, if the GET response contains a complete JSON object. */
    private Optional<String> readAfterPut(FuzzingData data, String path, String beforeBody) {
        AtomicReference<String> snapshot = new AtomicReference<>();
        executor.execute(SimpleExecutorContext.builder().fuzzer(this).logger(logger).fuzzingData(data)
                .httpMethod(HttpMethod.GET).path(path).payload("{}").replaceRefData(false).replaceUrlParams(false)
                .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                .scenario("Compare resource state after a repeated identical PUT")
                .responseProcessor((response, context) -> reportReadResponse(response, context, path, beforeBody, snapshot))
                .build());
        return Optional.ofNullable(snapshot.get());
    }

    /** Compares stable JSON fields from the GET after the first and second identical PUTs. */
    private void reportReadResponse(CatsResponse response, FuzzingData data, String targetPath, String beforeBody,
                                    AtomicReference<String> snapshot) {
        if (ResponseCodeFamily.is5xxCode(response.getResponseCode())) {
            listener.reportResultError(logger, data, Reason.PUT_RETRY_BROKE_READ.value(), "GET after PUT returned {}", response.responseCodeAsString());
            return;
        }
        if (!isComparableGet(response)) {
            listener.reportResultInfo(logger, data, "Cannot compare PUT state (GET returned {})", response.responseCodeAsString());
            return;
        }
        JsonElement state = JsonUtils.parseAsJsonElement(response.getBody());
        if (!state.isJsonObject()) {
            listener.reportResultInfo(logger, data, "PUT state comparison requires an object response");
            return;
        }
        String afterBody = response.getBody();
        snapshot.set(afterBody);
        if (beforeBody == null) {
            listener.reportResultInfo(logger, data, "Captured resource state after the first repeated PUT");
            return;
        }
        judgeStateDifference(data, targetPath, beforeBody, afterBody);
    }

    private void judgeStateDifference(FuzzingData data, String targetPath, String beforeBody, String afterBody) {
        String operationPath = data.getPath();
        Optional<Set<String>> allDiffs = VolatileFieldRegistry.diffJsonBodies(beforeBody, afterBody);
        if (allDiffs.isEmpty()) {
            listener.reportResultInfo(logger, data,
                    "Cannot compare PUT state (GET response bodies could not be diffed)");
            return;
        }
        Set<String> ignoredVolatile = new LinkedHashSet<>();
        List<String> remaining = filterNonVolatile(operationPath, allDiffs.get(), ignoredVolatile);
        if (remaining.isEmpty() || !needsVolatilityProbe(operationPath, remaining)) {
            reportDiffVerdict(data, new DiffSummary(remaining, ignoredVolatile, Set.of()));
            return;
        }
        ComparisonTarget target = new ComparisonTarget(data, targetPath, beforeBody, afterBody);
        ProbeVerdict verdict = probeAndRefineDiffs(target, remaining, ignoredVolatile);
        reportDiffVerdict(data, new DiffSummary(verdict.remaining(), ignoredVolatile, verdict.localVolatileLengths()));
    }

    private ProbeVerdict probeAndRefineDiffs(ComparisonTarget target, List<String> remaining,
                                             Set<String> ignoredVolatile) {
        String operationPath = target.data().getPath();
        Set<String> preProbeIgnored = Set.copyOf(ignoredVolatile);
        CatsResponse freshProbe = probeVolatility(target, operationPath);
        Optional<Set<String>> persistent = resolveProbeResponse(target.data(), target.targetPath(), freshProbe)
                .flatMap(resp -> VolatileFieldRegistry.persistentDiffs(
                        target.beforeBody(), target.afterBody(), resp.getBody(), preProbeIgnored::contains));
        if (persistent.isEmpty()) {
            return new ProbeVerdict(filterNonVolatile(operationPath, Set.copyOf(remaining), ignoredVolatile), Set.of());
        }
        return summarizePersistentDiffs(operationPath, remaining, persistent.get(), ignoredVolatile);
    }

    private ProbeVerdict summarizePersistentDiffs(String operationPath, List<String> remaining,
                                                  Set<String> persistentSet, Set<String> ignoredVolatile) {
        Set<String> localVolatileLengths = remaining.stream()
                .filter(VolatileFieldRegistry::isSyntheticLengthPath)
                .filter(Predicate.not(persistentSet::contains))
                .collect(Collectors.toUnmodifiableSet());
        remaining.stream()
                .filter(Predicate.not(persistentSet::contains))
                .filter(path -> volatileFieldRegistry.volatilePaths(operationPath).contains(path))
                .forEach(ignoredVolatile::add);
        return new ProbeVerdict(persistentSet.stream().sorted().toList(), localVolatileLengths);
    }

    private CatsResponse probeVolatility(ComparisonTarget target, String operationPath) {
        AtomicReference<CatsResponse> freshProbe = new AtomicReference<>();
        volatileFieldRegistry.probe(operationPath, target.afterBody(), () -> {
            CatsResponse response = replayGet(target.data(), target.targetPath());
            freshProbe.set(response);
            return response;
        });
        return freshProbe.get();
    }

    private Optional<CatsResponse> resolveProbeResponse(FuzzingData data, String targetPath,
                                                        CatsResponse existingFreshProbe) {
        CatsResponse probeResponse = existingFreshProbe != null ? existingFreshProbe : replayGet(data, targetPath);
        return probeResponse != null && isComparableGet(probeResponse) ? Optional.of(probeResponse) : Optional.empty();
    }

    private List<String> filterNonVolatile(String operationPath, Set<String> paths, Set<String> ignoredVolatile) {
        return paths.stream().sorted()
                .filter(path -> {
                    if (volatileFieldRegistry.isWriteVolatile(operationPath, path)) {
                        ignoredVolatile.add(path);
                        return false;
                    }
                    return true;
                })
                .toList();
    }

    private boolean needsVolatilityProbe(String operationPath, List<String> paths) {
        return paths.stream().anyMatch(path -> !volatileFieldRegistry.isLearnedStable(operationPath, path));
    }

    private void reportDiffVerdict(FuzzingData data, DiffSummary summary) {
        String operationPath = data.getPath();
        Set<String> learned = new LinkedHashSet<>();
        summary.ignoredVolatile().stream()
                .filter(path -> volatileFieldRegistry.volatilePaths(operationPath).contains(path))
                .forEach(learned::add);
        learned.addAll(summary.localVolatileLengths());
        List<String> learnedIgnored = learned.stream().sorted().toList();
        if (summary.remaining().isEmpty()) {
            reportUnchangedVerdict(data, learnedIgnored);
            return;
        }
        String suffix = learnedIgnored.isEmpty() ? "" : " (ignored volatile fields: %s)".formatted(String.join(", ", learnedIgnored));
        listener.reportResultWarn(logger, data, Reason.PUT_NOT_IDEMPOTENT.value(),
                "Resource state changed after repeating the identical PUT: %s%s"
                        .formatted(String.join(", ", summary.remaining()), suffix));
    }

    private void reportUnchangedVerdict(FuzzingData data, List<String> learnedIgnored) {
        if (learnedIgnored.isEmpty()) {
            listener.reportResultInfo(logger, data, "Resource state did not change after repeating the identical PUT");
            return;
        }
        listener.reportResultInfo(logger, data,
                "Resource state did not change after repeating the identical PUT (ignored volatile fields: {})",
                String.join(", ", learnedIgnored));
    }

    private record ComparisonTarget(FuzzingData data, String targetPath, String beforeBody, String afterBody) {
    }

    private record ProbeVerdict(List<String> remaining, Set<String> localVolatileLengths) {
    }

    private record DiffSummary(List<String> remaining, Set<String> ignoredVolatile, Set<String> localVolatileLengths) {
    }

    private CatsResponse replayGet(FuzzingData data, String targetPath) {
        return executor.replay(SimpleExecutorContext.builder().fuzzer(this).logger(logger).fuzzingData(data)
                .httpMethod(HttpMethod.GET).path(targetPath).payload("{}")
                .replaceRefData(false).replaceUrlParams(false)
                .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                .scenario("Probe GET volatility after repeated PUT")
                .build());
    }

    static boolean isVolatileField(String key) {
        return VolatileFieldRegistry.isHeuristicVolatileField(key);
    }

    private boolean isSuccessful(CatsResponse response) {
        return ResponseCodeFamily.is2xxCode(response.getResponseCode());
    }

    private boolean isComparableGet(CatsResponse response) {
        return isSuccessful(response) && !response.isBodyTruncated() && JsonUtils.isValidJson(response.getBody());
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.TRACE);
    }

    @Override
    public String description() {
        return "repeat a successful PUT twice on a resource created in the current run and compare resulting GET state";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(getClass().getSimpleName());
    }
}
