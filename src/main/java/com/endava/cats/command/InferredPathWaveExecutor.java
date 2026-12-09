package com.endava.cats.command;

import com.endava.cats.command.InferredPathCanary.CanaryBaseline;
import com.endava.cats.command.UndocumentedPathInferrer.InferredPathCandidate;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.factory.FuzzingDataFactory.InferredPathRequest;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.fuzzer.fields.CommandInjectionInStringFieldsFuzzer;
import com.endava.cats.fuzzer.fields.NoSqlInjectionInStringFieldsFuzzer;
import com.endava.cats.fuzzer.fields.PathTraversalInStringFieldsFuzzer;
import com.endava.cats.fuzzer.fields.SqlInjectionInStringFieldsFuzzer;
import com.endava.cats.fuzzer.fields.SstiInjectionInStringFieldsFuzzer;
import com.endava.cats.fuzzer.headers.CheckSecurityHeadersFuzzer;
import com.endava.cats.fuzzer.http.BypassAuthenticationFuzzer;
import com.endava.cats.fuzzer.http.MalformedJsonFuzzer;
import com.endava.cats.fuzzer.http.PathNormalizationAclBypassFuzzer;
import com.endava.cats.fuzzer.http.SensitiveDataExposureFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.SecurityFinding;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.util.AnsiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Executes Wave 5 ("Undocumented Paths"): infers undocumented partial/ancestor and previous-version paths
 * from the OpenAPI contract, probes them with soft-404 canary filtering, and runs targeted high-confidence
 * security and HTTP fuzzers on confirmed live endpoints.
 */
final class InferredPathWaveExecutor {
    private static final String WAVE_NAME = "Undocumented Paths";
    private static final Set<HttpMethod> SAFE_WRITE_METHODS = Set.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH);

    private static final Set<Class<?>> LIVE_GET_FUZZERS = Set.of(
            BypassAuthenticationFuzzer.class,
            SensitiveDataExposureFuzzer.class,
            CheckSecurityHeadersFuzzer.class,
            SqlInjectionInStringFieldsFuzzer.class,
            PathTraversalInStringFieldsFuzzer.class,
            CommandInjectionInStringFieldsFuzzer.class,
            NoSqlInjectionInStringFieldsFuzzer.class,
            SstiInjectionInStringFieldsFuzzer.class);

    private static final Set<Class<?>> LIVE_WRITE_FUZZERS = Set.of(
            BypassAuthenticationFuzzer.class,
            MalformedJsonFuzzer.class,
            SqlInjectionInStringFieldsFuzzer.class,
            PathTraversalInStringFieldsFuzzer.class,
            CommandInjectionInStringFieldsFuzzer.class,
            NoSqlInjectionInStringFieldsFuzzer.class);

    private static final Set<Class<?>> AUTH_PROTECTED_FUZZERS = Set.of(
            PathNormalizationAclBypassFuzzer.class);

    private final CatsCommand command;
    private final PrettyLogger logger;
    private final UndocumentedPathDiscoveryFuzzer discoveryFuzzer = new UndocumentedPathDiscoveryFuzzer();

    private record DiscoveryContext(OpenAPI openAPI, Map<String, CanaryBaseline> getCanaries,
                                    Map<String, CanaryBaseline> optionsCanaries, boolean contractProducesHtml) {
    }

    record DiscoveryOutcome(InferredPathCandidate candidate, FuzzingData getData,
                            Set<HttpMethod> liveMethods, boolean authProtected) {
        static DiscoveryOutcome absent(InferredPathCandidate candidate, FuzzingData getData) {
            return new DiscoveryOutcome(candidate, getData, Set.of(), false);
        }

        static DiscoveryOutcome live(InferredPathCandidate candidate, FuzzingData getData, Set<HttpMethod> methods) {
            return new DiscoveryOutcome(candidate, getData, Set.copyOf(methods), false);
        }

        static DiscoveryOutcome authProtected(InferredPathCandidate candidate, FuzzingData getData) {
            return new DiscoveryOutcome(candidate, getData, Set.of(), true);
        }

        boolean hasFollowUpWork() {
            return !liveMethods.isEmpty() || authProtected;
        }
    }

    /** Internal Wave 5 probe fuzzer; not a CDI bean so built-in fuzzer counts remain unchanged. */
    private static final class UndocumentedPathDiscoveryFuzzer implements Fuzzer {
        @Override
        public void fuzz(FuzzingData data) {
            // Executed via SimpleExecutor directly by InferredPathWaveExecutor
        }

        @Override
        public String description() {
            return "probes undocumented paths inferred from the OpenAPI contract with soft-404 canary verification";
        }

        @Override
        public String toString() {
            return "UndocumentedPathDiscovery";
        }
    }

    InferredPathWaveExecutor(CatsCommand command, PrettyLogger logger) {
        this.command = command;
        this.logger = logger;
    }

    boolean isEnabled() {
        return command.processingArguments != null
                && command.processingArguments.isInferUndocumentedPaths()
                && command.processingArguments.getMaxInferredPaths() > 0;
    }

    void runWave(OpenAPI openAPI, List<String> suppliedPaths, int totalWaves) {
        if (!isEnabled()) {
            return;
        }
        List<InferredPathCandidate> candidates = UndocumentedPathInferrer.infer(
                openAPI, suppliedPaths, command.processingArguments.getMaxInferredPaths());
        if (candidates.isEmpty()) {
            logger.note("Wave {}: no undocumented candidate paths inferred from the OpenAPI contract", totalWaves);
            return;
        }
        command.executionEventPublisher.publish(new CatsExecutionEvent.WaveStarted(Instant.now(), totalWaves, totalWaves, WAVE_NAME));
        if (command.testCaseListener != null) {
            command.testCaseListener.notifySummaryWaveStarted(totalWaves, totalWaves, "Inferred");
        }
        logger.start("{} {} {} {}", AnsiUtils.dim("──"),
                AnsiUtils.bold("%d/%d %s".formatted(totalWaves, totalWaves, WAVE_NAME)),
                AnsiUtils.dim("(%d candidate path(s))".formatted(candidates.size())),
                AnsiUtils.dim("─".repeat(16)));
        if (command.filterArguments.isDryRun()) {
            logDryRunCandidates(candidates);
            return;
        }
        executeDiscoveryAndFollowUp(openAPI, candidates);
    }

    private void logDryRunCandidates(List<InferredPathCandidate> candidates) {
        candidates.forEach(candidate -> logger.note("Dry-run inferred path [{}] ({}, derived from [{}])",
                candidate.path(), candidate.kind(), candidate.sourcePath()));
    }

    private void executeDiscoveryAndFollowUp(OpenAPI openAPI, List<InferredPathCandidate> candidates) {
        DiscoveryContext ctx = new DiscoveryContext(openAPI, new HashMap<>(), new HashMap<>(),
                InferredPathCanary.contractDeclaresHtmlResponses(openAPI));
        List<DiscoveryOutcome> activeOutcomes = new ArrayList<>();
        for (InferredPathCandidate candidate : candidates) {
            CatsExecutionCancelledException.check();
            DiscoveryOutcome outcome = probeCandidate(candidate, ctx);
            if (outcome.hasFollowUpWork()) {
                activeOutcomes.add(outcome);
            }
        }
        logger.note("Wave 5 discovery finished: {}/{} inferred path(s) responded as active",
                activeOutcomes.size(), candidates.size());
        activeOutcomes.forEach(outcome -> runFollowUpFuzzers(outcome, openAPI));
    }

    private DiscoveryOutcome probeCandidate(InferredPathCandidate candidate, DiscoveryContext ctx) {
        PathItem syntheticItem = buildSyntheticPathItem(candidate);
        FuzzingData getData = command.fuzzingDataFactory.forInferredPath(
                new InferredPathRequest(candidate.path(), candidate.sourcePath(), HttpMethod.GET, syntheticItem, ctx.openAPI()));
        AtomicReference<DiscoveryOutcome> result = new AtomicReference<>(DiscoveryOutcome.absent(candidate, getData));

        command.testCaseListener.beforeFuzz(UndocumentedPathDiscoveryFuzzer.class, getData.getContractPath(), HttpMethod.GET.name());
        try {
            SimpleExecutor executor = resolveSimpleExecutor();
            executor.execute(SimpleExecutorContext.builder()
                    .fuzzer(discoveryFuzzer)
                    .logger(logger)
                    .fuzzingData(getData)
                    .payload(getData.getPayload())
                    .mutationTarget(RequestTarget.path(candidate.path()))
                    .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX)
                    .scenario("Probe undocumented inferred path [%s] (derived from [%s])".formatted(candidate.path(), candidate.sourcePath()))
                    .responseProcessor((response, data) -> result.set(evaluateProbe(candidate, data, response, ctx)))
                    .build());
        } finally {
            command.testCaseListener.afterFuzz(getData.getContractPath());
        }
        return result.get();
    }

    private DiscoveryOutcome evaluateProbe(InferredPathCandidate candidate, FuzzingData data,
                                           CatsResponse response, DiscoveryContext ctx) {
        if (response == null || response.getResponseCode() >= 900 || response.getResponseCode() <= 0) {
            command.testCaseListener.skipTest(logger, "Inferred path probe did not receive a valid HTTP response");
            return DiscoveryOutcome.absent(candidate, data);
        }
        CanaryBaseline canary = resolveCanary(data, HttpMethod.GET, ctx.getCanaries());
        int code = response.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(code) && !ResponseCodeFamily.isUnimplemented(code) && !canary.is5xx()) {
            command.testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "Inferred undocumented path [{}] (derived from [{}]) returned server error {}",
                    candidate.path(), candidate.sourcePath(), code);
            return DiscoveryOutcome.live(candidate, data, Set.of(HttpMethod.GET));
        }
        if (ResponseCodeFamily.is2xxCode(code)
                && !InferredPathCanary.matchesCanary(response, candidate.path(), canary)
                && !InferredPathCanary.isUnexpectedHtmlFallback(response, ctx.contractProducesHtml())) {
            return handleConfirmed2xx(candidate, data, response, canary, ctx);
        }
        if (code == ResponseCodeFamily.STATUS_METHOD_NOT_ALLOWED && !InferredPathCanary.matchesCanary(response, candidate.path(), canary)) {
            return handleMethodNotAllowed(candidate, data, response, canary);
        }
        return handleNonLiveOrFallback(candidate, data, response, canary, ctx);
    }

    private DiscoveryOutcome handleConfirmed2xx(InferredPathCandidate candidate, FuzzingData data,
                                                CatsResponse response, CanaryBaseline canary, DiscoveryContext ctx) {
        String message = "Inferred undocumented %s path [%s] (derived from [%s]) returned HTTP %d while nonexistent sibling canary returned %d"
                .formatted(HttpMethod.GET, candidate.path(), candidate.sourcePath(), response.getResponseCode(), canary.statusCode());
        command.testCaseListener.reportSecurityFinding(logger, data, response,
                new SecurityFinding(Reason.UNDOCUMENTED_PATH_ACCESSIBLE.value(), message, FindingConfidence.CONFIRMED));
        Set<HttpMethod> live = new LinkedHashSet<>();
        live.add(HttpMethod.GET);
        live.addAll(discoverExtraOptionsMethods(data, ctx, false));
        return DiscoveryOutcome.live(candidate, data, live);
    }

    private DiscoveryOutcome handleMethodNotAllowed(InferredPathCandidate candidate, FuzzingData data,
                                                    CatsResponse response, CanaryBaseline canary) {
        Set<HttpMethod> advertised = new LinkedHashSet<>(InferredPathCanary.parseAllowMethods(response.getHeaders()));
        advertised.removeAll(canary.allowedMethods());
        advertised.remove(HttpMethod.GET);
        if (advertised.isEmpty()) {
            command.testCaseListener.skipTest(logger, "Inferred path returned 405 without distinct allowed methods");
            return DiscoveryOutcome.absent(candidate, data);
        }
        String message = "Inferred undocumented path [%s] (derived from [%s]) returned HTTP 405 advertising methods %s while nonexistent sibling canary returned %d"
                .formatted(candidate.path(), candidate.sourcePath(), advertised, canary.statusCode());
        command.testCaseListener.reportSecurityFinding(logger, data, response,
                new SecurityFinding(Reason.UNDOCUMENTED_PATH_ACCESSIBLE.value(), message, FindingConfidence.FIRM));
        return DiscoveryOutcome.live(candidate, data, advertised);
    }

    private DiscoveryOutcome handleNonLiveOrFallback(InferredPathCandidate candidate, FuzzingData data,
                                                     CatsResponse response, CanaryBaseline canary, DiscoveryContext ctx) {
        int code = response.getResponseCode();
        if ((code == ResponseCodeFamily.STATUS_UNAUTHORIZED || code == ResponseCodeFamily.STATUS_FORBIDDEN)
                && canary.statusCode() == 404) {
            command.testCaseListener.skipTest(logger, "Inferred path returned %d (access denied)".formatted(code));
            return DiscoveryOutcome.authProtected(candidate, data);
        }
        if ((code == 400 || code == 415 || code == 422) && canary.statusCode() == 404) {
            command.testCaseListener.skipTest(logger, "Inferred path returned %d (rejected request)".formatted(code));
            return candidate.hasPathParameters()
                    ? DiscoveryOutcome.live(candidate, data, Set.of(HttpMethod.GET))
                    : DiscoveryOutcome.absent(candidate, data);
        }
        return handleOptionsFallback(candidate, data, response, ctx);
    }

    private DiscoveryOutcome handleOptionsFallback(InferredPathCandidate candidate, FuzzingData data,
                                                   CatsResponse response, DiscoveryContext ctx) {
        Set<HttpMethod> optionsMethods = discoverExtraOptionsMethods(data, ctx, true);
        if (!optionsMethods.isEmpty()) {
            String message = "Inferred undocumented path [%s] (derived from [%s]) advertised methods %s via OPTIONS Allow header"
                    .formatted(candidate.path(), candidate.sourcePath(), optionsMethods);
            command.testCaseListener.reportSecurityFinding(logger, data, response,
                    new SecurityFinding(Reason.UNDOCUMENTED_PATH_ACCESSIBLE.value(), message, FindingConfidence.FIRM));
            return DiscoveryOutcome.live(candidate, data, optionsMethods);
        }
        command.testCaseListener.skipTest(logger,
                "Inferred path returned %d matching nonexistent canary baseline".formatted(response.getResponseCode()));
        return DiscoveryOutcome.absent(candidate, data);
    }

    private Set<HttpMethod> discoverExtraOptionsMethods(FuzzingData data, DiscoveryContext ctx, boolean excludeGet) {
        SimpleExecutor executor = resolveSimpleExecutor();
        CatsResponse optionsResponse = executor.replay(SimpleExecutorContext.builder()
                .fuzzer(discoveryFuzzer)
                .logger(logger)
                .fuzzingData(data)
                .httpMethod(HttpMethod.OPTIONS)
                .payload(data.getPayload())
                .mutationTarget(RequestTarget.path(data.getPath()))
                .build());
        Set<HttpMethod> advertised = new LinkedHashSet<>(InferredPathCanary.parseAllowMethods(
                optionsResponse == null ? List.of() : optionsResponse.getHeaders()));
        if (excludeGet) {
            advertised.remove(HttpMethod.GET);
        }
        if (advertised.isEmpty()) {
            return Set.of();
        }
        CanaryBaseline optionsCanary = resolveCanary(data, HttpMethod.OPTIONS, ctx.optionsCanaries());
        advertised.removeAll(optionsCanary.allowedMethods());
        return Set.copyOf(advertised);
    }

    private CanaryBaseline resolveCanary(FuzzingData data, HttpMethod method, Map<String, CanaryBaseline> cache) {
        String canaryPath = InferredPathCanary.buildSiblingCanaryPath(data.getPath());
        String cacheKey = method.name() + " " + canaryPath;
        return cache.computeIfAbsent(cacheKey, _ -> probeCanary(data, canaryPath, method));
    }

    private CanaryBaseline probeCanary(FuzzingData data, String canaryPath, HttpMethod method) {
        CatsResponse canaryResponse = resolveSimpleExecutor().replay(SimpleExecutorContext.builder()
                .fuzzer(discoveryFuzzer)
                .logger(logger)
                .fuzzingData(data)
                .path(canaryPath)
                .httpMethod(method)
                .payload(data.getPayload())
                .mutationTarget(RequestTarget.path(canaryPath))
                .replaceUrlParams(true)
                .build());
        return InferredPathCanary.fromResponse(canaryResponse, canaryPath);
    }

    private void runFollowUpFuzzers(DiscoveryOutcome outcome, OpenAPI openAPI) {
        InferredPathCandidate candidate = outcome.candidate();
        boolean publicSource = isSourceExplicitlyPublic(openAPI, candidate.sourcePath());
        command.executionEventPublisher.publish(new CatsExecutionEvent.PathStarted(Instant.now(), candidate.path()));
        try {
            if (outcome.liveMethods().contains(HttpMethod.GET)) {
                runSelectedFuzzers(outcome.getData(), LIVE_GET_FUZZERS, publicSource);
            }
            for (HttpMethod writeMethod : outcome.liveMethods()) {
                if (SAFE_WRITE_METHODS.contains(writeMethod) && command.filterArguments.isHttpMethodSupplied(writeMethod)) {
                    FuzzingData writeData = command.fuzzingDataFactory.forInferredPath(new InferredPathRequest(
                            candidate.path(), candidate.sourcePath(), writeMethod, buildSyntheticPathItem(candidate), openAPI));
                    runSelectedFuzzers(writeData, LIVE_WRITE_FUZZERS, publicSource);
                }
            }
            if (outcome.authProtected()) {
                runSelectedFuzzers(outcome.getData(), AUTH_PROTECTED_FUZZERS, false);
            }
        } finally {
            command.executionEventPublisher.publish(new CatsExecutionEvent.PathCompleted(Instant.now(), candidate.path()));
        }
    }

    private void runSelectedFuzzers(FuzzingData data, Set<Class<?>> allowlist, boolean excludeBypassAuth) {
        List<Fuzzer> configured = command.filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(
                Set.of(data.getMethod()), data.getPath());
        List<Fuzzer> selected = configured.stream()
                .filter(fuzzer -> allowlist.contains(fuzzer.getClass()))
                .filter(fuzzer -> !excludeBypassAuth || !(fuzzer instanceof BypassAuthenticationFuzzer))
                .filter(fuzzer -> !Fuzzer.skipsData(fuzzer, data))
                .toList();
        for (Fuzzer fuzzer : selected) {
            CatsExecutionCancelledException.check();
            if (data.shouldSkipFuzzerForPath(fuzzer.toString())) {
                continue;
            }
            runSingleFuzzer(fuzzer, data);
        }
    }

    private void runSingleFuzzer(Fuzzer fuzzer, FuzzingData data) {
        command.testCaseListener.beforeFuzz(fuzzer.getClass(), data.getContractPath(), data.getMethod().name());
        try {
            fuzzer.fuzz(data);
        } finally {
            command.testCaseListener.afterFuzz(data.getContractPath());
        }
    }

    private static PathItem buildSyntheticPathItem(InferredPathCandidate candidate) {
        PathItem item = new PathItem();
        if (!candidate.inheritedParameters().isEmpty()) {
            item.setParameters(new ArrayList<>(candidate.inheritedParameters()));
        }
        return item;
    }

    private static boolean isSourceExplicitlyPublic(OpenAPI openAPI, String sourcePath) {
        if (openAPI == null || openAPI.getPaths() == null || sourcePath == null) {
            return false;
        }
        PathItem item = openAPI.getPaths().get(sourcePath);
        if (item == null || item.readOperations() == null || item.readOperations().isEmpty()) {
            return false;
        }
        return item.readOperations().stream()
                .map(Operation::getSecurity)
                .allMatch(sec -> sec != null && sec.isEmpty());
    }

    private SimpleExecutor resolveSimpleExecutor() {
        return Optional.ofNullable(command.simpleExecutor)
                .orElseGet(() -> new SimpleExecutor(command.testCaseListener, command.serviceCaller));
    }
}
