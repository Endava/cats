package com.endava.cats.report;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RequestProvenance;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.report.error.mask.GenericMasks;
import com.endava.cats.util.KeyValuePair;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Identifies the request a test sent, so a comparison can tell whether two runs sent the same request: the HTTP method,
 * the request target with its query, the payload and the headers the fuzzer targeted. The server address and generated
 * references (timestamps, UUIDs, hashes) are left out, because they differ between runs that otherwise send the same
 * request. Numbers are kept: a random resource id decides whether a request hits an existing resource. Headers the
 * fuzzer did not target are left out, since CATS stamps per-test values such as the test id into them.
 */
public final class RequestFingerprint {
    private static final Pattern ORIGIN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]*");

    private RequestFingerprint() {
    }

    /**
     * Computes the fingerprint of the request a test sent, including the headers it targeted.
     *
     * @param testCase the test case, possibly null
     * @return 16 hex characters, or {@code null} without a request
     */
    public static String of(CatsTestCase testCase) {
        if (testCase == null) {
            return null;
        }
        List<RequestTarget> targets = Optional.ofNullable(testCase.getRequestProvenance()).map(RequestProvenance::getMutationTargets).orElse(List.of());
        return of(testCase.getRequest(), targets);
    }

    /**
     * Computes the fingerprint of a request that targeted no header.
     *
     * @param request the request, possibly null
     * @return 16 hex characters, or {@code null} without a request
     */
    public static String of(CatsRequest request) {
        return of(request, List.of());
    }

    /**
     * Computes the fingerprint of a request.
     *
     * @param request the request, possibly null
     * @param targets what the fuzzer changed; the values of targeted headers become part of the fingerprint
     * @return 16 hex characters, or {@code null} without a request
     */
    public static String of(CatsRequest request, Collection<RequestTarget> targets) {
        if (request == null) {
            return null;
        }
        String canonical = Stream.concat(Stream.of(StringUtils.defaultString(request.getHttpMethod()).toUpperCase(Locale.ROOT),
                        masked(requestTarget(request)), masked(request.getPayload()), masked(request.getEncodedBody())),
                targetedHeaders(request, targets)).collect(Collectors.joining("\n"));
        return DigestUtils.sha256Hex(canonical).substring(0, 16);
    }

    private static String requestTarget(CatsRequest request) {
        String target = StringUtils.defaultIfBlank(request.getRawRequestTarget(), request.getUrl());
        return ORIGIN.matcher(StringUtils.defaultString(target)).replaceFirst("");
    }

    private static Stream<String> targetedHeaders(CatsRequest request, Collection<RequestTarget> targets) {
        return Optional.ofNullable(targets).orElse(List.of()).stream().filter(Objects::nonNull)
                .filter(target -> target.location() == RequestTarget.Location.HEADER)
                .map(target -> target.name().toLowerCase(Locale.ROOT)).distinct().sorted()
                .map(name -> "header:" + name + "=" + masked(headerValues(request, name)));
    }

    private static String headerValues(CatsRequest request, String name) {
        return Optional.ofNullable(request.getHeaders()).orElse(List.of()).stream().filter(Objects::nonNull)
                .filter(header -> name.equalsIgnoreCase(header.getKey())).map(KeyValuePair::getValue)
                .map(value -> Objects.toString(value, "")).collect(Collectors.joining(","));
    }

    private static String masked(String value) {
        return GenericMasks.normalizeReferences(StringUtils.defaultString(value));
    }
}
