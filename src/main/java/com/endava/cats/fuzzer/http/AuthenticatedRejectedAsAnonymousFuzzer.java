package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.auth.session.AccessOutcomeLedger.Identity;
import com.endava.cats.auth.session.AccessOutcomeLedger.Operation;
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
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ConsoleUtils;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Verifies WFC 305 ({@code SECURITY_NOT_RECOGNIZED_AUTHENTICATED}): a request carrying proven-valid credentials
 * must not be answered with {@code 401 Unauthorized} when the same credentials succeed on another protected operation.
 */
@Singleton
@HttpFuzzer
@SecondPhaseFuzzer(triggers = SecondPhaseFuzzer.Trigger.RUN_COMPLETED)
public class AuthenticatedRejectedAsAnonymousFuzzer implements Fuzzer {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final Set<String> processedOperations = new HashSet<>();
    private final AtomicLong lastLedgerGeneration = new AtomicLong(-1);

    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;
    private final AccessPolicySupport support;

    private record Candidate(Identity.Identified identity, ReplayTarget targetX, ReplayTarget proofY) {
    }

    public AuthenticatedRejectedAsAnonymousFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener,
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
        if (support.isLoginOperation(data.getPath(), data.getMethod())) {
            logger.skip("Skipping login endpoint {} {} where 401 reflects body credentials rather than session identity",
                    data.getMethod(), data.getPath());
            return;
        }
        Optional<Candidate> candidate = findCandidate(new Operation(data.getPath(), data.getMethod()));
        if (candidate.isEmpty()) {
            logger.skip("No proven-valid identity observed 401 on {} {}", data.getMethod(), data.getPath());
            return;
        }
        runProbe(data, candidate.get());
    }

    private void runProbe(FuzzingData data, Candidate candidate) {
        support.requestReauthenticationIfWfc(candidate.identity().name());
        SimpleExecutorContext context = support.authenticatedReplayContext(
                this, logger, data, candidate.targetX(), candidate.identity().name(),
                new AccessPolicySupport.ReplayReporting(
                        ResponseCodeFamilyPredefined.FOURXX_TWOXX,
                        "Replay %s %s as proven-valid identity '%s' to verify it does not return 401 Unauthorized"
                                .formatted(data.getMethod(), data.getPath(), candidate.identity().name()),
                        (response, fuzzData) -> judgeReplay(response, fuzzData, candidate)));
        simpleExecutor.execute(context);
    }

    private void judgeReplay(CatsResponse responseX, FuzzingData data, Candidate candidate) {
        int codeX = responseX.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(codeX)) {
            testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "Confirmation replay returned server error {}", codeX);
            return;
        }
        if (codeX != ResponseCodeFamily.STATUS_UNAUTHORIZED) {
            testCaseListener.reportResultInfo(logger, data,
                    "Confirmation replay returned {} instead of 401 for identity '{}'; no 401-vs-403 mismatch",
                    codeX, candidate.identity().name());
            return;
        }
        if (isScopeOrStepUpChallenge(responseX)) {
            testCaseListener.reportResultInfo(logger, data,
                    "Confirmation replay returned 401 with an OAuth2 scope or step-up auth WWW-Authenticate challenge for identity '{}'; not a 401-vs-403 mismatch",
                    candidate.identity().name());
            return;
        }
        if (!support.isSessionHealthy(candidate.identity().name())) {
            testCaseListener.reportResultInfo(logger, data,
                    "Inconclusive: session for identity '{}' was reported lost", candidate.identity().name());
            return;
        }
        confirmCredentialsStillValidOnY(data, candidate);
    }

    private void confirmCredentialsStillValidOnY(FuzzingData data, Candidate candidate) {
        SimpleExecutorContext proofContext = support.authenticatedReplayContext(
                this, logger, data, candidate.proofY(), candidate.identity().name());
        CatsResponse responseY = simpleExecutor.replay(proofContext);
        if (responseY == null || responseY.getResponseCode() == 429
                || !ResponseCodeFamily.is2xxCode(responseY.getResponseCode())
                || !support.isSessionHealthy(candidate.identity().name())) {
            testCaseListener.reportResultInfo(logger, data,
                    "Inconclusive: proof operation {} returned {} for identity '{}'",
                    candidate.proofY().snapshot().operation(),
                    responseY == null ? "null" : responseY.responseCodeAsString(),
                    candidate.identity().name());
            return;
        }
        testCaseListener.reportResultWarn(logger, data, Reason.AUTHENTICATED_REJECTED_AS_ANONYMOUS.value(),
                "Identity '{}' received 401 Unauthorized on {} {} while succeeding with {} on protected operation {} (expected 403 Forbidden per RFC 9110 section 15.5.2)",
                candidate.identity().name(), data.getMethod(), data.getPath(),
                responseY.responseCodeAsString(), candidate.proofY().snapshot().operation());
    }

    private static boolean isScopeOrStepUpChallenge(CatsResponse response) {
        return Optional.ofNullable(response.getHeaders()).orElse(List.of()).stream()
                .filter(header -> header != null && "www-authenticate".equalsIgnoreCase(header.getKey()))
                .map(header -> StringUtils.defaultString(header.getValue()).toLowerCase(Locale.ROOT))
                .anyMatch(val -> val.contains("insufficient_scope") || val.contains("insufficient_user_authentication"));
    }

    private Optional<Candidate> findCandidate(Operation opX) {
        return support.ledger().identifiedUsers().stream()
                .filter(id -> support.isSessionHealthy(id.name()))
                .map(id -> buildCandidate(opX, id))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private Optional<Candidate> buildCandidate(Operation opX, Identity.Identified identity) {
        Optional<ReplayTarget> targetX = support.ledger().first(opX, identity, StatusClass.UNAUTHORIZED)
                .flatMap(snap -> support.replayRelativePath(snap.url()).map(path -> new ReplayTarget(snap, path)));
        if (targetX.isEmpty()) {
            return Optional.empty();
        }
        return support.findProvenValidProof(opX, identity)
                .map(proofY -> new Candidate(identity, targetX.get(), proofY));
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
        return "verify that proven-valid credentials do not receive 401 Unauthorized where 403 Forbidden is expected";
    }
}
