package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.PathItem;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Utility class executing common logic for fuzzers sending undocumented HTTP methods.
 */
@Singleton
public class HttpMethodFuzzerUtil {
    private static final Pattern SEGMENT_PLACEHOLDER = Pattern.compile("\\{[^/]+?}");
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(HttpMethodFuzzerUtil.class);
    private final TestCaseListener testCaseListener;

    private final SimpleExecutor simpleExecutor;

    private final ProcessingArguments processingArguments;

    /**
     * Creates a new HttpMethodFuzzerUtil instance.
     *
     * @param tcl the test case listener
     * @param se  the executor
     * @param processingArguments the processing arguments
     */
    @Inject
    public HttpMethodFuzzerUtil(TestCaseListener tcl, SimpleExecutor se, ProcessingArguments processingArguments) {
        this.testCaseListener = tcl;
        this.simpleExecutor = se;
        this.processingArguments = processingArguments;
    }

    /**
     * Processes fuzzing for a specific HTTP method using the provided fuzzer and FuzzingData.
     *
     * <p>This method utilizes a SimpleExecutor to execute fuzzing based on the given fuzzer, FuzzingData,
     * and HTTP method. It configures the execution context with the necessary parameters, including the logger,
     * expected response code, payload, scenario description, response processor, and additional fuzzing-related details.</p>
     *
     * @param fuzzer     The Fuzzer instance responsible for generating test cases and payloads during fuzzing.
     * @param data       The FuzzingData containing information about the path, method, payload, and headers.
     * @param httpMethod The HTTP method for which fuzzing is being performed.
     */
    public void process(Fuzzer fuzzer, FuzzingData data, HttpMethod httpMethod) {
        boolean allowNotImplemented = !HttpMethod.restMethods().contains(httpMethod);
        boolean shadowedBySibling = !allowNotImplemented && isMethodHandledBySiblingPathTemplate(data, httpMethod);
        String expectedCode = allowNotImplemented ? "405 or 501" : (shadowedBySibling ? "405 or 4XX" : "405");
        simpleExecutor.execute(
                SimpleExecutorContext.builder()
                        .logger(logger)
                        .fuzzer(fuzzer)
                        .expectedSpecificResponseCode(expectedCode)
                        .payload(HttpMethod.requiresBody(httpMethod) ? data.getPayload() : "")
                        .scenario("Send a happy flow request with undocumented HTTP method: %s".formatted(httpMethod))
                        .responseProcessor((response, fuzzingData) -> this.checkResponse(response, fuzzingData, allowNotImplemented, shadowedBySibling))
                        .fuzzingData(data)
                        .httpMethod(httpMethod)
                        .mutationTarget(RequestTarget.httpMethod())
                        .build()
        );
    }

    private void checkResponse(CatsResponse response, FuzzingData data, boolean allowNotImplemented, boolean shadowedBySibling) {
        if (response.getResponseCode() == 405) {
            this.handle405(response, data);
        } else if (allowNotImplemented && response.getResponseCode() == 501) {
            testCaseListener.reportResultInfo(logger, data, "Request failed as expected for http method [{}] with response code [{}]",
                    response.getHttpMethod(), response.getResponseCode());
        } else if (shadowedBySibling && ResponseCodeFamily.is4xxCode(response.getResponseCode())) {
            testCaseListener.reportResultInfo(logger, data,
                    "Request failed as expected for http method [{}] with response code [{}] (path is shadowed by a sibling path template handling this method)",
                    response.getHttpMethod(), response.getResponseCode());
        } else if (response.isEffectiveStatusUnknown()) {
            testCaseListener.reportResultInfo(logger, data, CatsResultFactory.UNKNOWN_EFFECTIVE_STATUS, response.getResponseCode());
        } else if (ResponseCodeFamily.is2xxCode(response.getResponseCode())) {
            testCaseListener.reportResultError(logger, data, "Unexpected response code: %s".formatted(response.getResponseCode()), "Request succeeded unexpectedly for http method [{}]: expected [{}], actual [{}]",
                    response.getHttpMethod(), 405, response.getResponseCode());
        } else {
            Object expectedLabel = shadowedBySibling ? "405 or 4XX" : 405;
            testCaseListener.reportResultWarn(logger, data, "Unexpected response code: %s".formatted(response.getResponseCode()), "Unexpected response code for http method [{}]: expected [{}], actual [{}]",
                    response.getHttpMethod(), expectedLabel, response.getResponseCode());
        }
    }

    boolean isMethodHandledBySiblingPathTemplate(FuzzingData data, HttpMethod httpMethod) {
        String currentPath = data == null ? null : (data.getContractPath() != null ? data.getContractPath() : data.getPath());
        if (currentPath == null || data.getOpenApi() == null || data.getOpenApi().getPaths() == null) {
            return false;
        }
        String[] currentSegments = splitPathSegments(currentPath);
        return data.getOpenApi().getPaths().entrySet().stream()
                .filter(entry -> !entry.getKey().equals(currentPath) && entry.getValue() != null)
                .filter(entry -> pathItemHandlesMethod(entry.getValue(), httpMethod))
                .anyMatch(entry -> templateMatchesPath(currentSegments, splitPathSegments(entry.getKey())));
    }

    private static boolean pathItemHandlesMethod(PathItem pathItem, HttpMethod httpMethod) {
        return switch (httpMethod) {
            case GET -> pathItem.getGet() != null;
            case POST -> pathItem.getPost() != null;
            case PUT -> pathItem.getPut() != null;
            case PATCH -> pathItem.getPatch() != null;
            case DELETE -> pathItem.getDelete() != null;
            case TRACE -> pathItem.getTrace() != null;
            case HEAD -> pathItem.getHead() != null || pathItem.getGet() != null;
            case OPTIONS -> pathItem.getOptions() != null;
            default -> false;
        };
    }

    private static boolean templateMatchesPath(String[] currentSegments, String[] candidateSegments) {
        if (currentSegments.length == 0 || currentSegments.length != candidateSegments.length) {
            return false;
        }
        boolean hasTemplateSegment = false;
        for (int i = 0; i < currentSegments.length; i++) {
            if (!segmentMatchesTemplate(currentSegments[i], candidateSegments[i])) {
                return false;
            }
            hasTemplateSegment |= isTemplateSegment(candidateSegments[i]);
        }
        return hasTemplateSegment;
    }

    private static boolean segmentMatchesTemplate(String currentSegment, String candidateSegment) {
        if (isPureTemplateSegment(candidateSegment)) {
            return true;
        }
        if (isTemplateSegment(candidateSegment)) {
            return !isTemplateSegment(currentSegment) && literalMatchesAffixedTemplate(currentSegment, candidateSegment);
        }
        return !isTemplateSegment(currentSegment) && candidateSegment.equals(currentSegment);
    }

    private static boolean literalMatchesAffixedTemplate(String literal, String template) {
        StringBuilder regex = new StringBuilder("^");
        Matcher matcher = SEGMENT_PLACEHOLDER.matcher(template);
        int lastEnd = 0;
        while (matcher.find()) {
            regex.append(Pattern.quote(template.substring(lastEnd, matcher.start())));
            regex.append("[^/]+");
            lastEnd = matcher.end();
        }
        regex.append(Pattern.quote(template.substring(lastEnd))).append('$');
        return Pattern.matches(regex.toString(), literal);
    }

    private static boolean isPureTemplateSegment(String segment) {
        return segment.startsWith("{") && segment.endsWith("}") && segment.indexOf('}') == segment.length() - 1;
    }

    private static boolean isTemplateSegment(String segment) {
        int open = segment.indexOf('{');
        int close = segment.lastIndexOf('}');
        return open >= 0 && close > open;
    }

    private static String[] splitPathSegments(String path) {
        String clean = path;
        int queryIdx = clean.indexOf('?');
        if (queryIdx >= 0) {
            clean = clean.substring(0, queryIdx);
        }
        int fragmentIdx = clean.indexOf('#');
        if (fragmentIdx >= 0) {
            clean = clean.substring(0, fragmentIdx);
        }
        return Arrays.stream(clean.split("/"))
                .filter(segment -> !segment.isEmpty())
                .toArray(String[]::new);
    }

    private void handle405(CatsResponse response, FuzzingData data) {
        if (!processingArguments.isCheckAllowHeader()) {
            testCaseListener.reportResultInfo(logger, data, "Request failed as expected for http method [{}] with response code [{}]",
                    response.getHttpMethod(), response.getResponseCode());
            return;
        }

        KeyValuePair<String, String> allowHeader = response.getHeader("Allow");
        if (allowHeader == null) {
            testCaseListener.reportResultWarn(logger, data, Reason.MISSING_ALLOW_HEADER.value(), "Request failed as expected for http method [{}] with response code [{}], but missing Allow header", response.getHttpMethod(), response.getResponseCode());
        } else if (allowHeader.getValue().contains(response.getHttpMethod())) {
            testCaseListener.reportResultWarn(logger, data, Reason.WRONG_ALLOW_HEADER.value(), "Request failed as expected for http method [{}] with response code [{}], but Allow header contains [{}]", response.getHttpMethod(), response.getResponseCode(), response.getHttpMethod());
        } else {
            testCaseListener.reportResultInfo(logger, data, "Request failed as expected for http method [{}] with response code [{}]",
                    response.getHttpMethod(), response.getResponseCode());
        }
    }
}
