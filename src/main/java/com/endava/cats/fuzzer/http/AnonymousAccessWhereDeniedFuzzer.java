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
import com.endava.cats.fuzzer.http.AccessPolicySupport.ReplayTarget;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.SecurityFinding;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ConsoleUtils;
import jakarta.inject.Singleton;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Verifies WFC 307 ({@code SECURITY_IGNORE_ANONYMOUS}): removing credentials must never grant {@code 2xx} access
 * to an operation that returned {@code 401} or {@code 403} to proven-valid credentials.
 */
@Singleton
@HttpFuzzer
@SecondPhaseFuzzer(triggers = SecondPhaseFuzzer.Trigger.RUN_COMPLETED)
public class AnonymousAccessWhereDeniedFuzzer implements Fuzzer {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final Set<String> processedOperations = new HashSet<>();
    private final AtomicLong lastLedgerGeneration = new AtomicLong(-1);

    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;
    private final AccessPolicySupport support;

    private record Candidate(Identity.Identified deniedIdentity,
                             ReplayTarget deniedTarget,
                             ReplayTarget validProofY,
                             Optional<ReplayTarget> fallbackValidTarget,
                             boolean priorAnonymousSuccess) {
    }

    public AnonymousAccessWhereDeniedFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener,
                                            AccessPolicySupport support) {
        this.simpleExecutor = simpleExecutor;
        this.testCaseListener = testCaseListener;
        this.support = support;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (!markUnprocessed(data)) {
            return;
        }
        Optional<Candidate> candidate = findCandidate(new Operation(data.getPath(), data.getMethod()));
        if (candidate.isEmpty()) {
            logger.skip("No proven-valid identity was denied (401/403) on {} {}", data.getMethod(), data.getPath());
            return;
        }
        runProbe(data, candidate.get());
    }

    private void runProbe(FuzzingData data, Candidate candidate) {
        AuthenticationTargets auth = support.resolveAuthenticationTargets(data);
        SimpleExecutorContext context = support.anonymousReplayContext(
                this, logger, data, candidate.deniedTarget(), auth,
                new AccessPolicySupport.ReplayReporting(
                        ResponseCodeFamilyPredefined.FOURXX,
                        "Replay %s %s anonymously after proven-valid identity '%s' received %d"
                                .formatted(data.getMethod(), data.getPath(), candidate.deniedIdentity().name(),
                                        candidate.deniedTarget().snapshot().statusCode()),
                        (response, fuzzData) -> judgeAnonymousReplay(response, fuzzData, candidate, auth)));
        simpleExecutor.execute(context);
    }

    private void judgeAnonymousReplay(CatsResponse anonResponse, FuzzingData data, Candidate candidate, AuthenticationTargets auth) {
        CatsResponse effectiveResponse = maybeReplayWithValidInputFallback(anonResponse, data, candidate, auth);
        if (effectiveResponse == null || effectiveResponse.getResponseCode() == 429) {
            testCaseListener.reportResultInfo(logger, data, "Inconclusive: anonymous confirmation replay was throttled or empty");
            return;
        }
        int code = effectiveResponse.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(code)) {
            testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "Anonymous replay returned server error {}", code);
            return;
        }
        if (!ResponseCodeFamily.is2xxCode(code)) {
            testCaseListener.reportResultInfo(logger, data,
                    "Anonymous replay was rejected with {}; access control enforced", code);
            return;
        }
        confirmCredentialsValidAndReport(effectiveResponse, data, candidate);
    }

    private CatsResponse maybeReplayWithValidInputFallback(CatsResponse anonResponse, FuzzingData data,
                                                           Candidate candidate, AuthenticationTargets auth) {
        int code = anonResponse.getResponseCode();
        if ((code != 400 && code != 422) || candidate.fallbackValidTarget().isEmpty()) {
            return anonResponse;
        }
        SimpleExecutorContext fallbackCtx = support.anonymousReplayContext(
                this, logger, data, candidate.fallbackValidTarget().get(), auth);
        return simpleExecutor.replay(fallbackCtx);
    }

    private void confirmCredentialsValidAndReport(CatsResponse anonResponse, FuzzingData data, Candidate candidate) {
        String identityName = candidate.deniedIdentity().name();
        if (!support.isSessionHealthy(identityName)) {
            testCaseListener.reportResultInfo(logger, data,
                    "Inconclusive: session for identity '{}' was reported lost", identityName);
            return;
        }
        support.requestReauthenticationIfWfc(identityName);
        SimpleExecutorContext proofContext = support.authenticatedReplayContext(
                this, logger, data, candidate.validProofY(), identityName);
        CatsResponse proofResponse = simpleExecutor.replay(proofContext);
        if (proofResponse == null || proofResponse.getResponseCode() == 429
                || !ResponseCodeFamily.is2xxCode(proofResponse.getResponseCode())
                || !support.isSessionHealthy(identityName)) {
            testCaseListener.reportResultInfo(logger, data,
                    "Inconclusive: identity '{}' could not be confirmed valid on protected operation {} (status {})",
                    identityName, candidate.validProofY().snapshot().operation(),
                    proofResponse == null ? "null" : proofResponse.responseCodeAsString());
            return;
        }
        String priorNote = candidate.priorAnonymousSuccess() ? " (also observed 2xx anonymously earlier in the run)" : "";
        String message = "Anonymous %s %s returned %d while proven-valid identity '%s' (confirmed %d on %s) received %d%s"
                .formatted(data.getMethod(), data.getPath(), anonResponse.getResponseCode(), identityName,
                        proofResponse.getResponseCode(), candidate.validProofY().snapshot().operation(),
                        candidate.deniedTarget().snapshot().statusCode(), priorNote);
        testCaseListener.reportSecurityFinding(logger, data, anonResponse,
                new SecurityFinding(Reason.ANONYMOUS_ACCESS_WHERE_DENIED.value(), message, FindingConfidence.CONFIRMED));
    }

    private Optional<Candidate> findCandidate(Operation opX) {
        boolean priorAnon = support.ledger().first(opX, Identity.anonymous(), StatusClass.TWO_XX).isPresent();
        return support.ledger().identifiedUsers().stream()
                .filter(id -> support.isSessionHealthy(id.name()))
                .map(id -> buildCandidate(opX, id, priorAnon))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private Optional<Candidate> buildCandidate(Operation opX, Identity.Identified identity, boolean priorAnon) {
        Optional<Snapshot> deniedSnap = support.ledger().first(opX, identity, StatusClass.FORBIDDEN)
                .or(() -> support.ledger().first(opX, identity, StatusClass.UNAUTHORIZED));
        Optional<ReplayTarget> deniedTarget = deniedSnap.flatMap(snap ->
                support.replayRelativePath(snap.url()).map(path -> new ReplayTarget(snap, path)));
        if (deniedTarget.isEmpty()) {
            return Optional.empty();
        }
        Optional<ReplayTarget> proofY = support.findProvenValidProof(opX, identity);
        if (proofY.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Candidate(identity, deniedTarget.get(), proofY.get(),
                findFallbackValidTarget(opX, identity), priorAnon));
    }

    private Optional<ReplayTarget> findFallbackValidTarget(Operation opX, Identity.Identified deniedIdentity) {
        return support.ledger().snapshotsFor(opX, StatusClass.TWO_XX).stream()
                .filter(snap -> snap.identity().isIdentified() && !snap.identity().equals(deniedIdentity))
                .map(snap -> support.replayRelativePath(snap.url()).map(path -> new ReplayTarget(snap, path)))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private boolean markUnprocessed(FuzzingData data) {
        long generation = support.ledger().generation();
        if (lastLedgerGeneration.getAndSet(generation) != generation) {
            processedOperations.clear();
        }
        return processedOperations.add(data.getMethod() + " " + data.getPath());
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.OPTIONS, HttpMethod.TRACE);
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    @Override
    public String description() {
        return "verify that removing credentials never grants 2xx access to an endpoint that denied proven-valid credentials";
    }
}
