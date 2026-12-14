package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.RepairHint;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.error.mask.ErrorSignatureMasker;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Coverage-seeding fuzzer that repairs unresolved operations using error-body feedback,
 * simultaneous unconstrained-string domain projection, and ddmin-style optional-field partitioning.
 */
@Singleton
@HttpFuzzer
public class ErrorGuidedInputRepairFuzzer implements Fuzzer {
    static final int MAX_PROBES = 12;
    private static final int MAX_HILL_CLIMB_PROBES = 6;

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(ErrorGuidedInputRepairFuzzer.class);
    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;
    private final RuntimeResourcePool runtimeResourcePool;

    @Inject
    public ErrorGuidedInputRepairFuzzer(SimpleExecutor simpleExecutor,
                                        TestCaseListener testCaseListener,
                                        RuntimeResourcePool runtimeResourcePool) {
        this.simpleExecutor = simpleExecutor;
        this.testCaseListener = testCaseListener;
        this.runtimeResourcePool = runtimeResourcePool;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (!isEligible(data)) {
            return;
        }
        RepairSession session = new RepairSession(data.getPayload());
        CatsResponse initial = executeProbe(data, session, data.getPayload(),
                "Probe unresolved operation to capture error-body hints for input repair");
        if (session.isDone() || initial == null) {
            return;
        }
        runErrorGuidedHillClimb(data, session, initial);
        if (!session.isDone()) {
            runCandidates(data, session, InputRepairPlanner.buildSimultaneousStringProjections(session.currentPayload, data),
                    "Project unconstrained string fields simultaneously to small numeric strings");
        }
        if (!session.isDone()) {
            runCandidates(data, session, InputRepairPlanner.buildOptionalFieldDdminSubsets(session.currentPayload, data),
                    "Partition optional fields via ddmin halving to isolate valid parameter subset");
        }
    }

    private boolean isEligible(FuzzingData data) {
        String payload = data.getPayload();
        if (JsonUtils.isEmptyPayload(payload) || !JsonUtils.isValidJson(payload)
                || !JsonUtils.parseAsJsonElement(payload).isJsonObject()) {
            logger.skip("Skip error-guided repair because payload is not a non-empty JSON object");
            return false;
        }
        if (runtimeResourcePool != null
                && runtimeResourcePool.hasSucceededWithUnmodifiedRequest(data.getContractPath(), data.getMethod())) {
            logger.skip("Skip error-guided repair because operation already succeeded with a 2XX baseline");
            return false;
        }
        return true;
    }

    private void runErrorGuidedHillClimb(FuzzingData data, RepairSession session, CatsResponse initialResponse) {
        CatsResponse currentResponse = initialResponse;
        ErrorSignature currentSignature = signatureOf(currentResponse);
        int hillClimbProbes = 0;

        while (!session.isDone() && hillClimbProbes < MAX_HILL_CLIMB_PROBES) {
            Map<String, String> sentFields = InputRepairPlanner.extractSentPrimitiveFields(session.currentPayload);
            RepairHint hint = ErrorResponseHintExtractor.extract(currentResponse.getBody(), sentFields);
            if (!hint.isActionable()) {
                return;
            }
            Optional<ProbeResult> improved = tryRepairBlamedFields(data, session, hint, currentSignature);
            if (improved.isEmpty()) {
                return;
            }
            hillClimbProbes++;
            currentResponse = improved.get().response();
            currentSignature = improved.get().signature();
        }
    }

    private Optional<ProbeResult> tryRepairBlamedFields(FuzzingData data, RepairSession session,
                                                        RepairHint hint, ErrorSignature baselineSignature) {
        for (String field : hint.blamedFields()) {
            for (int attempt = 0; attempt < 2 && !session.isDone(); attempt++) {
                Optional<String> repaired = InputRepairPlanner.applyDomainRepair(
                        session.currentPayload, data, field, hint, attempt);
                if (repaired.isEmpty() || session.alreadyTried(repaired.get())) {
                    continue;
                }
                CatsResponse response = executeProbe(data, session, repaired.get(),
                        "Repair blamed field [%s] using [%s] cue from server error body".formatted(field, hint.domain()));
                if (session.recovered || response == null) {
                    return Optional.empty();
                }
                ErrorSignature nextSignature = signatureOf(response);
                if (didRepairProgress(field, response, baselineSignature, nextSignature, repaired.get())) {
                    session.currentPayload = repaired.get();
                    return Optional.of(new ProbeResult(response, nextSignature));
                }
            }
        }
        return Optional.empty();
    }

    private boolean didRepairProgress(String repairedField, CatsResponse nextResponse,
                                      ErrorSignature previousSignature, ErrorSignature nextSignature,
                                      String repairedPayload) {
        if (!previousSignature.equals(nextSignature)) {
            return true;
        }
        Map<String, String> updatedFields = InputRepairPlanner.extractSentPrimitiveFields(repairedPayload);
        RepairHint nextHint = ErrorResponseHintExtractor.extract(nextResponse.getBody(), updatedFields);
        return !nextHint.blamedFields().isEmpty() && !nextHint.blamedFields().contains(repairedField);
    }

    private void runCandidates(FuzzingData data, RepairSession session, List<String> candidates, String scenario) {
        for (String candidate : candidates) {
            if (session.isDone()) {
                return;
            }
            if (!session.alreadyTried(candidate)) {
                executeProbe(data, session, candidate, scenario);
            }
        }
    }

    private CatsResponse executeProbe(FuzzingData data, RepairSession session, String payload, String scenario) {
        session.recordAttempt(payload);
        CatsResponse[] captured = new CatsResponse[1];
        simpleExecutor.execute(SimpleExecutorContext.builder()
                .fuzzingData(data)
                .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                .expectedSpecificResponseCode("2XX")
                .fuzzer(this)
                .payload(payload)
                .scenario(scenario)
                .logger(logger)
                .responseProcessor((response, fuzzData) -> {
                    captured[0] = response;
                    reportProbeOutcome(response, fuzzData, session);
                })
                .build());
        return captured[0];
    }

    private void reportProbeOutcome(CatsResponse response, FuzzingData data, RepairSession session) {
        if (response == null) {
            return;
        }
        int code = response.getResponseCode();
        if (ResponseCodeFamily.is2xxCode(code)) {
            session.recovered = true;
            testCaseListener.reportResultInfo(logger, data,
                    "Error-guided input repair recovered a valid 2XX response ({})", response.responseCodeAsString());
        } else if (ResponseCodeFamily.is5xxCode(code)) {
            testCaseListener.reportResultError(logger, data, CatsResultFactory.Reason.SERVER_ERROR.value(),
                    "Error-guided input repair probe triggered server error {}", response.responseCodeAsString());
        } else {
            testCaseListener.reportResultInfo(logger, data,
                    "Error-guided input repair probe inconclusive (HTTP {})", response.responseCodeAsString());
        }
    }

    private static ErrorSignature signatureOf(CatsResponse response) {
        String body = response == null ? "" : response.getBody();
        String fallback = response == null ? "" : response.responseCodeAsString();
        return ErrorSignatureMasker.signatureOf(body, fallback, RequestVocabulary.EMPTY);
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.TRACE, HttpMethod.OPTIONS);
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    @Override
    public String description() {
        return "repair failing requests using error-body feedback, joint string-domain projection, and optional-field partitioning";
    }

    private record ProbeResult(CatsResponse response, ErrorSignature signature) {
    }

    private static final class RepairSession {
        private String currentPayload;
        private int probesUsed;
        private boolean recovered;
        private final Set<String> triedPayloads = new HashSet<>();

        private RepairSession(String initialPayload) {
            this.currentPayload = initialPayload;
        }

        private boolean isDone() {
            return recovered || probesUsed >= MAX_PROBES;
        }

        private boolean alreadyTried(String payload) {
            return triedPayloads.contains(payload);
        }

        private void recordAttempt(String payload) {
            triedPayloads.add(payload);
            probesUsed++;
        }
    }
}
