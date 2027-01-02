package com.endava.cats.fuzzer.fields;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Sends a valid request containing only fields marked as required in the OpenAPI contract.
 */
@Singleton
@FieldFuzzer
public class OnlyRequiredFieldsFuzzer implements Fuzzer {
    private static final int MAX_FALLBACK_CANDIDATES = 12;
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(OnlyRequiredFieldsFuzzer.class);
    private final SimpleExecutor simpleExecutor;

    /**
     * Creates a new OnlyRequiredFieldsFuzzer instance.
     *
     * @param simpleExecutor the executor
     */
    @Inject
    public OnlyRequiredFieldsFuzzer(SimpleExecutor simpleExecutor) {
        this.simpleExecutor = simpleExecutor;
    }

    @Override
    public void fuzz(FuzzingData data) {
        boolean bodyMethod = data.sendsRequestBody();
        String payload = RequiredOnlyPayloadGenerator.generate(
                data.getPayload(), data.getAllRequiredFields(), RequiredOnlyPayloadGenerator.GenerationContext.from(data));
        RequestTarget target = bodyMethod
                ? RequestTarget.requestBody()
                : RequestTarget.query("Optional parameters");

        boolean[] failed = {false};
        simpleExecutor.execute(SimpleExecutorContext.builder()
                .fuzzingData(data)
                .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                .fuzzer(this)
                .payload(payload)
                .mutationTarget(target)
                .scenario("Send a request containing only required fields")
                .responseProcessor((response, fuzzData) -> {
                    failed[0] = !ResponseCodeFamily.is2xxCode(response.getResponseCode());
                    simpleExecutor.reportDefaultResult(logger, fuzzData, response, ResponseCodeFamilyPredefined.TWOXX, true, true);
                })
                .logger(logger)
                .build());

        if (!failed[0]) {
            return;
        }
        List<String> fallbacks = RequiredOnlyPayloadGenerator.generateFallbackMinimalPayloads(
                data.getPayload(), data.getAllRequiredFields(), payload, data.getRequestPropertyTypes(), MAX_FALLBACK_CANDIDATES);
        Set<CatsHeader> requiredHeadersOnly = requiredOnly(data.getHeaders());
        Set<CatsHeader> requiredCookiesOnly = requiredOnly(data.getCookies());
        boolean droppedOptionalHeaders = requiredHeadersOnly != null && requiredHeadersOnly.size() < data.getHeaders().size();
        boolean droppedOptionalCookies = requiredCookiesOnly != null && requiredCookiesOnly.size() < data.getCookies().size();
        if ((droppedOptionalHeaders || droppedOptionalCookies) && fallbacks.isEmpty()) {
            fallbacks = List.of(payload);
        }
        for (String fallbackPayload : fallbacks) {
            if (!failed[0]) {
                break;
            }
            simpleExecutor.execute(SimpleExecutorContext.builder()
                    .fuzzingData(data)
                    .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                    .fuzzer(this)
                    .payload(fallbackPayload)
                    .headers(requiredHeadersOnly)
                    .cookies(requiredCookiesOnly)
                    .mutationTarget(target)
                    .scenario("Send a request containing required fields and minimal optional fields")
                    .responseProcessor((response, fuzzData) -> {
                        failed[0] = !ResponseCodeFamily.is2xxCode(response.getResponseCode());
                        simpleExecutor.reportDefaultResult(logger, fuzzData, response, ResponseCodeFamilyPredefined.TWOXX, true, true);
                    })
                    .logger(logger)
                    .build());
        }
    }

    private static Set<CatsHeader> requiredOnly(Set<CatsHeader> params) {
        return params == null ? null : params.stream()
                .filter(CatsHeader::isRequired)
                .collect(Collectors.toSet());
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    @Override
    public String description() {
        return "send a request containing only required fields and expect a 2XX response";
    }
}
