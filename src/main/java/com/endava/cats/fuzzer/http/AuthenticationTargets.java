package com.endava.cats.fuzzer.http;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import org.apache.commons.lang3.StringUtils;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Discovers authentication headers and query parameters active for an operation so security fuzzers
 * can strip them consistently without duplicating auth-header lookup logic.
 */
record AuthenticationTargets(Set<String> headers, Set<String> queryParams) {

    static AuthenticationTargets resolve(FuzzingData data, FilesArguments filesArguments, ServiceCaller serviceCaller) {
        return resolve(data, filesArguments, serviceCaller, data.getMethod());
    }

    static AuthenticationTargets resolve(FuzzingData data, FilesArguments filesArguments,
                                         ServiceCaller serviceCaller, HttpMethod targetMethod) {
        String lookupPath = StringUtils.defaultIfBlank(data.getContractPath(), data.getPath());
        Set<String> contractHeaders = Optional.ofNullable(data.getHeaders()).orElse(Set.of()).stream()
                .map(CatsHeader::getName)
                .filter(serviceCaller::isAuthenticationHeader)
                .collect(Collectors.toSet());
        Set<String> fileHeaders = Stream.of(data.getMethod(), targetMethod)
                .distinct()
                .flatMap(method -> FilesArguments.resolveHeaders(filesArguments, lookupPath, method).keySet().stream())
                .filter(serviceCaller::isAuthenticationHeader)
                .collect(Collectors.toSet());
        Set<String> runtimeHeaders = Optional.ofNullable(serviceCaller.getAuthenticationHeaderNames()).orElse(Set.of());
        Set<String> allHeaders = Stream.of(contractHeaders, fileHeaders, runtimeHeaders)
                .flatMap(Collection::stream)
                .collect(Collectors.toUnmodifiableSet());
        Set<String> queryParams = Set.copyOf(
                Optional.ofNullable(serviceCaller.getAuthenticationQueryParamNames()).orElse(Set.of()));
        return new AuthenticationTargets(allHeaders, queryParams);
    }

    boolean isEmpty() {
        return headers.isEmpty() && queryParams.isEmpty();
    }

    List<RequestTarget> toMutationTargets() {
        return Stream.concat(
                headers.stream().map(RequestTarget::header),
                queryParams.stream().map(RequestTarget::query)).toList();
    }

    List<RequestTarget> toMutationTargetsWith(RequestTarget extra) {
        return Stream.concat(toMutationTargets().stream(), Stream.of(extra)).toList();
    }
}
