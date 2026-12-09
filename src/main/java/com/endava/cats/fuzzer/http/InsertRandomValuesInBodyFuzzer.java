package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Fuzzer that inserts random values in request bodies.
 */
@HttpFuzzer
@Singleton
public class InsertRandomValuesInBodyFuzzer implements Fuzzer {
    private static final List<BodyMutation> OBJECT_MUTATIONS = List.of(
            prependObjectMember("0:0"),
            prependObjectMember("\"backslash\": \"\\\""),
            prependObjectMember("\"\u0000\":\"\u0000\""),
            prependObjectMember("\u0000:\u0000"),
            prependObjectMember("␀:␀"),
            prependObjectMember("\"nan\": NaN"),
            prependObjectMember("/*cats*/\"k\":\"v\""),
            new BodyMutation("leading comma (,)", inner -> "{," + inner + "}"),
            prependObjectMember("{\"nested\": \"broken\"}"),
            new BodyMutation("trailing comma (,)", inner -> "{" + inner + ",}"));

    private static final List<BodyMutation> ARRAY_MUTATIONS = List.of(
            prependArrayElement("{0}"),
            prependArrayElement("{\"backslash\": \"\\\"}"),
            prependArrayElement("{\"\u0000\":\"\u0000\"}"),
            prependArrayElement("{\u0000:\u0000}"),
            prependArrayElement("{␀:␀}"),
            prependArrayElement("NaN"),
            prependArrayElement("/*cats*/1"),
            new BodyMutation("leading comma (,)", inner -> "[," + inner + "]"),
            new BodyMutation("trailing comma (,)", inner -> "[" + inner + ",]"));

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final SimpleExecutor simpleExecutor;

    /**
     * Creates a new InsertRandomValuesInBodyFuzzer instance.
     *
     * @param ce the executor
     */
    @Inject
    InsertRandomValuesInBodyFuzzer(SimpleExecutor ce) {
        this.simpleExecutor = ce;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (JsonUtils.isEmptyPayload(data.getPayload())) {
            return;
        }
        String trimmed = data.getPayload().trim();
        List<BodyMutation> mutations = selectMutations(trimmed);
        if (mutations.isEmpty()) {
            return;
        }
        String inner = trimmed.substring(1, trimmed.length() - 1).trim();
        if (inner.isEmpty()) {
            return;
        }
        mutations.forEach(mutation -> executeMutation(data, mutation, mutation.mutator().apply(inner)));
    }

    private static List<BodyMutation> selectMutations(String trimmed) {
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return OBJECT_MUTATIONS;
        }
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            return ARRAY_MUTATIONS;
        }
        return List.of();
    }

    private void executeMutation(FuzzingData data, BodyMutation mutation, String finalPayload) {
        simpleExecutor.execute(
                SimpleExecutorContext.builder()
                        .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX)
                        .fuzzingData(data)
                        .logger(logger)
                        .replaceRefData(false)
                        .validJson(false)
                        .scenario("Insert invalid data %s within a valid json request body".formatted(mutation.label()))
                        .fuzzer(this)
                        .payload(finalPayload)
                        .mutationTarget(RequestTarget.requestBody())
                        .build());
    }

    private static BodyMutation prependObjectMember(String fragment) {
        return new BodyMutation(fragment, inner -> "{" + fragment + "," + inner + "}");
    }

    private static BodyMutation prependArrayElement(String fragment) {
        return new BodyMutation(fragment, inner -> "[" + fragment + "," + inner + "]");
    }

    private record BodyMutation(String label, UnaryOperator<String> mutator) {
    }

    @Override
    public boolean isApplicableTo(FuzzingData data) {
        return data.getPayloadFormat() == PayloadFormat.JSON;
    }

    @Override
    public String description() {
        return "insert invalid data within a valid request body";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.GET, HttpMethod.DELETE);
    }
}
