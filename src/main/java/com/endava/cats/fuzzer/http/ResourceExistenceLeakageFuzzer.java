package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.auth.session.AccessOutcomeLedger.Identity;
import com.endava.cats.auth.session.AccessOutcomeLedger.Operation;
import com.endava.cats.auth.session.AccessOutcomeLedger.Snapshot;
import com.endava.cats.auth.session.AccessOutcomeLedger.StatusClass;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ConsoleUtils;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * Verifies WFC 304 ({@code SECURITY_EXISTENCE_LEAKAGE}): a {@code GET} item endpoint must not reveal whether a
 * protected resource exists by answering {@code 403} for one identifier and {@code 404} for another, unless the
 * caller owns an ancestor resource (RFC 9110 section 15.5.4).
 */
@Singleton
@HttpFuzzer
@SecondPhaseFuzzer(triggers = SecondPhaseFuzzer.Trigger.RUN_COMPLETED)
public class ResourceExistenceLeakageFuzzer implements Fuzzer {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final Set<String> processedPaths = new HashSet<>();
    private final AtomicLong lastLedgerGeneration = new AtomicLong(-1);

    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;
    private final AccessPolicySupport support;
    private final RuntimeResourcePool runtimeResourcePool;

    private record LeakCandidate(String identityName, String path403, String id403, String path404, String id404) {
    }

    public ResourceExistenceLeakageFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener,
                                          AccessPolicySupport support, RuntimeResourcePool runtimeResourcePool) {
        this.simpleExecutor = simpleExecutor;
        this.testCaseListener = testCaseListener;
        this.support = support;
        this.runtimeResourcePool = runtimeResourcePool;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (data.getMethod() != HttpMethod.GET || !isItemEndpoint(data.getPath()) || !markUnprocessed(data)) {
            return;
        }
        Optional<LeakCandidate> candidate = findLedgerCandidate(data.getPath())
                .or(() -> findMultiIdentityCandidate(data.getPath()));
        if (candidate.isEmpty()) {
            logger.skip("No 403/404 existence-leakage pair available for GET {}", data.getPath());
            return;
        }
        runProbe(data, candidate.get());
    }

    private void runProbe(FuzzingData data, LeakCandidate candidate) {
        String wfcIdentity = support.wfcIdentityOrNull(candidate.identityName());
        SimpleExecutorContext context = buildGetContext(data, candidate.path403(), wfcIdentity,
                ResponseCodeFamilyPredefined.FOURXX_TWOXX,
                "Probe GET %s with id '%s' (expecting 403) and '%s' (expecting 404) as '%s' to check existence leakage"
                        .formatted(data.getPath(), candidate.id403(), candidate.id404(), candidate.identityName()),
                (response, fuzzData) -> judgeForbiddenReplay(response, fuzzData, candidate, wfcIdentity));
        simpleExecutor.execute(context);
    }

    private void judgeForbiddenReplay(CatsResponse response403, FuzzingData data, LeakCandidate candidate, String wfcIdentity) {
        int code = response403.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(code)) {
            testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "Existence-leakage confirmation probe returned server error {}", code);
            return;
        }
        if (code != ResponseCodeFamily.STATUS_FORBIDDEN) {
            testCaseListener.reportResultInfo(logger, data,
                    "Existence-leakage probe for '{}' returned {} instead of 403; inconclusive",
                    candidate.path403(), code);
            return;
        }
        verifyNotFoundAndAncestor(data, candidate, wfcIdentity);
    }

    private void verifyNotFoundAndAncestor(FuzzingData data, LeakCandidate candidate, String wfcIdentity) {
        CatsResponse response404 = simpleExecutor.replay(buildGetContext(data, candidate.path404(), wfcIdentity));
        if (response404 == null || response404.getResponseCode() == 429) {
            testCaseListener.reportResultInfo(logger, data, "Inconclusive: 404 confirmation replay was throttled or empty");
            return;
        }
        if (ResponseCodeFamily.is5xxCode(response404.getResponseCode())) {
            testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "Existence-leakage 404 probe returned server error {}", response404.getResponseCode());
            return;
        }
        if (response404.getResponseCode() != ResponseCodeFamily.STATUS_NOT_FOUND) {
            testCaseListener.reportResultInfo(logger, data,
                    "Endpoint returned {} for '{}' consistently without 403/404 divergence",
                    response404.responseCodeAsString(), candidate.path404());
            return;
        }
        if (isExcusedByReachableAncestor(data, candidate, wfcIdentity)) {
            return;
        }
        testCaseListener.reportResultWarn(logger, data, Reason.RESOURCE_EXISTENCE_LEAKED.value(),
                "GET {} returned 403 Forbidden for '{}' and 404 Not Found for '{}' using identity '{}', revealing resource existence (RFC 9110 section 15.5.4)",
                data.getPath(), candidate.path403(), candidate.path404(), candidate.identityName());
    }

    private boolean isExcusedByReachableAncestor(FuzzingData data, LeakCandidate candidate, String wfcIdentity) {
        Optional<String> ancestorPath = topAncestorItemPath(data.getPath(), candidate.path404());
        if (ancestorPath.isEmpty()) {
            return false;
        }
        CatsResponse ancestorResponse = simpleExecutor.replay(buildGetContext(data, ancestorPath.get(), wfcIdentity));
        if (ancestorResponse == null || ancestorResponse.getResponseCode() == 429) {
            testCaseListener.reportResultInfo(logger, data,
                    "Inconclusive: ancestor check GET {} could not complete", ancestorPath.get());
            return true;
        }
        if (ResponseCodeFamily.is2xxCode(ancestorResponse.getResponseCode())) {
            testCaseListener.reportResultInfo(logger, data,
                    "Inconclusive: identity '{}' can access ancestor resource {} ({}); 404 on child is excused",
                    candidate.identityName(), ancestorPath.get(), ancestorResponse.responseCodeAsString());
            return true;
        }
        return false;
    }

    private Optional<LeakCandidate> findLedgerCandidate(String contractPath) {
        Operation op = new Operation(contractPath, HttpMethod.GET);
        List<Snapshot> notFoundSnapshots = support.ledger().snapshotsFor(op, StatusClass.NOT_FOUND);
        if (notFoundSnapshots.isEmpty()) {
            return Optional.empty();
        }
        return support.ledger().identifiedUsers().stream()
                .filter(id -> support.isSessionHealthy(id.name()))
                .map(id -> matchLedgerPair(op, id, notFoundSnapshots))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private Optional<LeakCandidate> matchLedgerPair(Operation op, Identity.Identified identity, List<Snapshot> allNotFound) {
        Optional<String> path403Opt = support.ledger().first(op, identity, StatusClass.FORBIDDEN)
                .flatMap(snap -> support.replayRelativePath(snap.url()));
        String id403 = path403Opt.map(ResourceExistenceLeakageFuzzer::lastPathSegment).orElse("");
        if (path403Opt.isEmpty() || !AccessPolicySupport.isSafeResourceId(id403)) {
            return Optional.empty();
        }
        Optional<Snapshot> sameUser404 = support.ledger().first(op, identity, StatusClass.NOT_FOUND)
                .filter(snap -> hasDistinctSafeId(snap, id403));
        Optional<Snapshot> chosen404 = sameUser404.or(() -> allNotFound.stream()
                .filter(snap -> snap.identity().isIdentified() && hasDistinctSafeId(snap, id403))
                .findFirst());
        return chosen404.flatMap(snap -> support.replayRelativePath(snap.url())
                .map(path404 -> new LeakCandidate(identity.name(), path403Opt.get(), id403, path404, lastPathSegment(path404))));
    }

    private Optional<LeakCandidate> findMultiIdentityCandidate(String contractPath) {
        if (!support.hasMultipleActiveIdentities()) {
            return Optional.empty();
        }
        int lastParamIdx = contractPath.lastIndexOf("/{");
        String collectionPath = lastParamIdx > 0 ? contractPath.substring(0, lastParamIdx) : "";
        Optional<String> alternativeIdentity = support.findAlternativeHealthyIdentity(collectionPath);
        if (alternativeIdentity.isEmpty()) {
            return Optional.empty();
        }
        return ObservedHttpTarget.ownedPaths(runtimeResourcePool, support.apiArguments(), contractPath).stream()
                .filter(path -> AccessPolicySupport.isSafeResourceId(lastPathSegment(path)))
                .findFirst()
                .map(ownedPath -> toSystematicCandidate(alternativeIdentity.get(), ownedPath));
    }

    private static LeakCandidate toSystematicCandidate(String secondary, String ownedPath) {
        String existingId = lastPathSegment(ownedPath);
        String missingId = AccessPolicySupport.synthesizeNonExistentId(existingId);
        int lastSlash = ownedPath.lastIndexOf('/');
        String missingPath = ownedPath.substring(0, lastSlash + 1) + missingId;
        return new LeakCandidate(secondary, ownedPath, existingId, missingPath, missingId);
    }

    private boolean hasDistinctSafeId(Snapshot snap404, String id403) {
        return support.replayRelativePath(snap404.url())
                .map(ResourceExistenceLeakageFuzzer::lastPathSegment)
                .filter(id404 -> AccessPolicySupport.isSafeResourceId(id404) && !id404.equals(id403))
                .isPresent();
    }

    private SimpleExecutorContext buildGetContext(FuzzingData data, String relativePath, String wfcIdentity) {
        return buildGetContext(data, relativePath, wfcIdentity, null, null, null);
    }

    private SimpleExecutorContext buildGetContext(FuzzingData data, String relativePath, String wfcIdentity,
                                                  ResponseCodeFamily expectedCode, String scenario,
                                                  BiConsumer<CatsResponse, FuzzingData> processor) {
        return SimpleExecutorContext.builder()
                .fuzzer(this)
                .logger(logger)
                .fuzzingData(data)
                .path(relativePath)
                .httpMethod(HttpMethod.GET)
                .payload("")
                .replaceRefData(false)
                .replaceUrlParams(false)
                .identity(wfcIdentity)
                .expectedResponseCode(expectedCode)
                .scenario(scenario)
                .responseProcessor(processor)
                .build();
    }

    static boolean isItemEndpoint(String path) {
        return StringUtils.isNotBlank(path) && path.lastIndexOf("/{") >= 1 && path.endsWith("}");
    }

    static Optional<String> topAncestorItemPath(String templatePath, String concretePath) {
        if (StringUtils.isAnyBlank(templatePath, concretePath)) {
            return Optional.empty();
        }
        int queryIdx = concretePath.indexOf('?');
        String cleanConcrete = queryIdx >= 0 ? concretePath.substring(0, queryIdx) : concretePath;
        String[] templateSegments = templatePath.split("/", -1);
        String[] concreteSegments = cleanConcrete.split("/", -1);
        if (templateSegments.length != concreteSegments.length) {
            return Optional.empty();
        }
        for (int i = 1; i < templateSegments.length - 1; i++) {
            String seg = templateSegments[i];
            if (seg.startsWith("{") && seg.endsWith("}") && seg.length() > 2) {
                return Optional.of(String.join("/", List.of(concreteSegments).subList(0, i + 1)));
            }
        }
        return Optional.empty();
    }

    private static String lastPathSegment(String path) {
        int queryIdx = path.indexOf('?');
        String clean = queryIdx >= 0 ? path.substring(0, queryIdx) : path;
        int lastSlash = clean.lastIndexOf('/');
        return lastSlash >= 0 ? clean.substring(lastSlash + 1) : clean;
    }

    private boolean markUnprocessed(FuzzingData data) {
        long generation = support.ledger().generation();
        if (lastLedgerGeneration.getAndSet(generation) != generation) {
            processedPaths.clear();
        }
        return processedPaths.add(data.getPath());
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.OPTIONS, HttpMethod.TRACE);
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    @Override
    public String description() {
        return "verify that GET item endpoints do not leak resource existence via 403 Forbidden vs 404 Not Found";
    }
}
