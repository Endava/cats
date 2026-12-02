package com.endava.cats.fuzzer.api;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.AnnotationUtils;

import java.util.Collections;
import java.util.List;

/**
 * A Fuzzer is the main logical entity of CATS.
 * Each Fuzzer will try to be run against each field from a given request payload or query params.
 * There are certain conditions which may prevent a Fuzzer from running like data types for example.
 * A Fuzzer targeting boolean fields should not be run against a date field.
 * <br/>
 * Implement this in order to provide concrete fuzzing implementations.
 */
public interface Fuzzer {

    /**
     * The actual business logic of the Fuzzer.
     *
     * @param data the data constructed by the {@code com.endava.cats.factory.FuzzingDataFactory}
     */
    void fuzz(FuzzingData data);

    /**
     * Simple description about the logic of the Fuzzer. This is displayed in the console when using {@code --help}
     *
     * @return description
     */
    String description();

    /**
     * Provides a list of HTTP methods that the implementing Fuzzer will not apply to.
     *
     * @return a list of HTTP methods the Fuzzer will skip running
     */
    default List<HttpMethod> skipForHttpMethods() {
        return Collections.emptyList();
    }

    /**
     * Checks whether the given fuzzer should be skipped for the supplied HTTP method.
     * Fuzzers that skip both {@link HttpMethod#HEAD} and {@link HttpMethod#TRACE}, or body-only
     * fuzzers that skip both {@link HttpMethod#GET} and {@link HttpMethod#DELETE}, also skip
     * {@link HttpMethod#OPTIONS}.
     *
     * @param fuzzer the fuzzer to evaluate
     * @param method the HTTP method being considered
     * @return {@code true} if the fuzzer should be skipped for {@code method}
     */
    static boolean skipsHttpMethod(Fuzzer fuzzer, HttpMethod method) {
        List<HttpMethod> skipped = fuzzer.skipForHttpMethods();
        if (skipped.contains(method)) {
            return true;
        }
        if (method != HttpMethod.OPTIONS) {
            return false;
        }
        boolean skipsDiscoveryPeers = skipped.contains(HttpMethod.HEAD) && skipped.contains(HttpMethod.TRACE);
        boolean bodyOnlyFuzzer = skipped.contains(HttpMethod.GET) && skipped.contains(HttpMethod.DELETE);
        return skipsDiscoveryPeers || bodyOnlyFuzzer;
    }

    default boolean isApplicableTo(FuzzingData data) {
        FieldFuzzer fieldFuzzer = AnnotationUtils.findAnnotation(getClass(), FieldFuzzer.class);
        return fieldFuzzer == null || data.getPayloadFormat().supportsNamedFields();
    }

    /**
     * Provides a list of payload fields that the implementing Fuzzer will not apply to.
     *
     * @return a list of payload fields
     */
    default List<String> skipForFields() {
        return Collections.emptyList();
    }
}
