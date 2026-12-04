package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.inject.Singleton;

import java.util.Collection;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Fuzzer that will bypass common authentication headers.
 */
@Singleton
@HttpFuzzer
public class BypassAuthenticationFuzzer implements Fuzzer {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(BypassAuthenticationFuzzer.class);
    private final FilesArguments filesArguments;
    private final SimpleExecutor simpleExecutor;
    private final ServiceCaller serviceCaller;

    /**
     * Creates a new BypassAuthenticationFuzzer instance.
     *
     * @param ce             the executor
     * @param filesArguments files arguments
     * @param serviceCaller  service caller
     */
    public BypassAuthenticationFuzzer(SimpleExecutor ce, FilesArguments filesArguments, ServiceCaller serviceCaller) {
        this.simpleExecutor = ce;
        this.filesArguments = filesArguments;
        this.serviceCaller = serviceCaller;
    }

    @Override
    public void fuzz(FuzzingData data) {
        Set<String> authenticationHeaders = this.getAuthenticationHeaderProvided(data);
        Set<String> authenticationQueryParams = this.getAuthenticationQueryParamsProvided();
        if (authenticationHeaders.isEmpty() && authenticationQueryParams.isEmpty()) {
            logger.skip("No authentication header or query parameter provided.");
            return;
        }
        simpleExecutor.execute(
                SimpleExecutorContext.builder()
                        .fuzzer(this)
                        .logger(logger)
                        .fuzzingData(data)
                        .payload(data.getPayload())
                        .scenario(buildScenario(authenticationHeaders, authenticationQueryParams))
                        .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_AA)
                        .skippedHeaders(authenticationHeaders)
                        .mutationTargets(Stream.concat(
                                authenticationHeaders.stream().map(RequestTarget::header),
                                authenticationQueryParams.stream().map(RequestTarget::query)).toList())
                        .build());
    }

    private static String buildScenario(Set<String> headers, Set<String> queryParams) {
        if (queryParams.isEmpty()) {
            return "Send a happy flow bypassing authentication. Removed headers " + headers;
        }
        if (headers.isEmpty()) {
            return "Send a happy flow bypassing authentication. Removed query params " + queryParams;
        }
        return "Send a happy flow bypassing authentication. Removed headers " + headers + " and query params " + queryParams;
    }

    Set<String> getAuthenticationQueryParamsProvided() {
        return Optional.ofNullable(serviceCaller.getAuthenticationQueryParamNames()).orElse(Collections.emptySet());
    }

    Set<String> getAuthenticationHeaderProvided(FuzzingData data) {
        Set<String> authenticationHeadersInContract = data.getHeaders().stream().map(CatsHeader::getName)
                .filter(this::isAuthenticationHeader).collect(Collectors.toSet());
        Set<String> authenticationHeadersInFile = FilesArguments.resolveHeaders(filesArguments, data.getPath(), data.getMethod())
                .keySet().stream().filter(this::isAuthenticationHeader)
                .collect(Collectors.toSet());
        Set<String> authenticationHeadersFromWfc = Optional.ofNullable(serviceCaller.getAuthenticationHeaderNames()).orElse(Collections.emptySet());

        return Stream.of(authenticationHeadersInContract, authenticationHeadersInFile, authenticationHeadersFromWfc).flatMap(Collection::stream).collect(Collectors.toSet());
    }

    private boolean isAuthenticationHeader(String header) {
        return serviceCaller.isAuthenticationHeader(header);
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    @Override
    public String description() {
        return "check if an authentication header is supplied; if yes try to make requests without it";
    }
}
