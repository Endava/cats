package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.HttpHeaders;
import com.endava.cats.util.JsonUtils;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Exercises declared non-primary request media types (such as XML, YAML, and form-urlencoded alongside JSON)
 * with both valid encoded payloads and parser-stress malformed payloads, plus declared alternate 2XX response
 * {@code Accept} media types.
 */
@Singleton
@HttpFuzzer
public class AlternateMediaTypesFuzzer implements Fuzzer {
    private static final Set<PayloadFormat> ALTERNATE_REQUEST_FORMATS = EnumSet.of(
            PayloadFormat.XML, PayloadFormat.YAML, PayloadFormat.FORM,
            PayloadFormat.JSON, PayloadFormat.TEXT, PayloadFormat.NDJSON);
    private static final Set<PayloadFormat> ALTERNATE_RESPONSE_FORMATS = EnumSet.of(
            PayloadFormat.XML, PayloadFormat.YAML, PayloadFormat.JSON, PayloadFormat.TEXT);

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final SimpleExecutor simpleExecutor;

    @Inject
    public AlternateMediaTypesFuzzer(SimpleExecutor simpleExecutor) {
        this.simpleExecutor = simpleExecutor;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (!isApplicableTo(data)) {
            return;
        }
        Set<PayloadFormat> exercisedAcceptFormats = new LinkedHashSet<>();
        for (String altRequestCt : selectAlternateRequestContentTypes(data)) {
            exerciseAlternateRequestMediaType(data, altRequestCt, exercisedAcceptFormats);
        }
        for (String altAcceptCt : selectAlternateResponseContentTypes(data, exercisedAcceptFormats)) {
            exerciseAlternateAcceptHeader(data, altAcceptCt);
        }
    }

    @Override
    public boolean isApplicableTo(FuzzingData data) {
        if (data == null || data.getMethod() == null) {
            return false;
        }
        return !selectAlternateRequestContentTypes(data).isEmpty()
                || !selectAlternateResponseContentTypes(data, Set.of()).isEmpty();
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of();
    }

    private void exerciseAlternateRequestMediaType(FuzzingData data, String altContentType,
                                                   Set<PayloadFormat> exercisedAcceptFormats) {
        PayloadFormat format = PayloadFormat.from(altContentType);
        Collection<CatsHeader> validHeaders = replaceHeader(
                withMatchingAcceptIfDeclared(data, altContentType, exercisedAcceptFormats),
                HttpHeaders.CONTENT_TYPE, altContentType);
        if (canSendValidEncodedPayload(data, format)) {
            simpleExecutor.execute(SimpleExecutorContext.builder()
                    .fuzzer(this)
                    .fuzzingData(data)
                    .logger(logger)
                    .contentType(altContentType)
                    .headers(validHeaders)
                    .payload(data.getPayload())
                    .validJson(true)
                    .replaceRefData(true)
                    .mutationTarget(RequestTarget.header(HttpHeaders.CONTENT_TYPE))
                    .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_TWOXX)
                    .scenario("Send valid request encoded as declared alternate media type [%s]".formatted(altContentType))
                    .build());
        }
        Collection<CatsHeader> malformedHeaders = replaceHeader(data.getHeaders(), HttpHeaders.CONTENT_TYPE, altContentType);
        for (MalformedProbe probe : malformedProbesFor(format)) {
            simpleExecutor.execute(SimpleExecutorContext.builder()
                    .fuzzer(this)
                    .fuzzingData(data)
                    .logger(logger)
                    .contentType(altContentType)
                    .headers(malformedHeaders)
                    .payload(probe.body())
                    .validJson(false)
                    .replaceRefData(false)
                    .mutationTarget(RequestTarget.requestBody())
                    .mutationTarget(RequestTarget.header(HttpHeaders.CONTENT_TYPE))
                    .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX)
                    .scenario("Send %s with declared media type [%s]".formatted(probe.label(), altContentType))
                    .build());
        }
    }

    private void exerciseAlternateAcceptHeader(FuzzingData data, String altAcceptContentType) {
        Collection<CatsHeader> headers = replaceHeader(data.getHeaders(), HttpHeaders.ACCEPT, altAcceptContentType);
        simpleExecutor.execute(SimpleExecutorContext.builder()
                .fuzzer(this)
                .fuzzingData(data)
                .logger(logger)
                .headers(headers)
                .payload(data.getPayload())
                .mutationTarget(RequestTarget.header(HttpHeaders.ACCEPT))
                .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_TWOXX)
                .scenario("Send valid request with declared alternate Accept media type [%s]".formatted(altAcceptContentType))
                .build());
    }

    private static List<String> selectAlternateRequestContentTypes(FuzzingData data) {
        if (!HttpMethod.requiresBody(data.getMethod()) || data.getRequestContentTypes() == null) {
            return List.of();
        }
        PayloadFormat primary = data.getPayloadFormat();
        Map<PayloadFormat, String> byFormat = new LinkedHashMap<>();
        for (String contentType : data.getRequestContentTypes()) {
            PayloadFormat format = PayloadFormat.from(contentType);
            if (format != primary && ALTERNATE_REQUEST_FORMATS.contains(format)) {
                byFormat.putIfAbsent(format, contentType);
            }
        }
        return List.copyOf(byFormat.values());
    }

    private static List<String> selectAlternateResponseContentTypes(FuzzingData data,
                                                                    Set<PayloadFormat> alreadyExercised) {
        if (data.getResponseContentTypes() == null || data.getResponseContentTypes().isEmpty()) {
            return List.of();
        }
        PayloadFormat currentAccept = currentAcceptFormat(data);
        Map<PayloadFormat, String> byFormat = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : data.getResponseContentTypes().entrySet()) {
            if (!isSuccessCodeKey(entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            for (String contentType : entry.getValue()) {
                PayloadFormat format = PayloadFormat.from(contentType);
                if (format != currentAccept && !alreadyExercised.contains(format)
                        && ALTERNATE_RESPONSE_FORMATS.contains(format)) {
                    byFormat.putIfAbsent(format, contentType);
                }
            }
        }
        return List.copyOf(byFormat.values());
    }

    private static boolean canSendValidEncodedPayload(FuzzingData data, PayloadFormat format) {
        if (JsonUtils.isEmptyPayload(data.getPayload())) {
            return false;
        }
        return format != PayloadFormat.FORM || JsonUtils.isValidJson(data.getPayload())
                && JsonUtils.parseAsJsonElement(data.getPayload()).isJsonObject();
    }

    private static List<MalformedProbe> malformedProbesFor(PayloadFormat format) {
        return switch (format) {
            case XML -> List.of(
                    new MalformedProbe("malformed XML body", "<root><unclosed>"),
                    new MalformedProbe("XML DOCTYPE entity probe", "<!DOCTYPE cats [<!ENTITY x \"1\">]><root>&x;</root>"));
            case YAML -> List.of(
                    new MalformedProbe("malformed YAML body", "cats: [unclosed\n\t:bad"),
                    new MalformedProbe("YAML type tag probe", "!!java.lang.Object {}"));
            case FORM -> List.of(new MalformedProbe("malformed form-urlencoded body", "=1&cats=%ZZ&%2=bad"));
            case JSON -> List.of(new MalformedProbe("malformed JSON body", "{malformed"));
            default -> List.of();
        };
    }

    private static Collection<CatsHeader> withMatchingAcceptIfDeclared(FuzzingData data, String altContentType,
                                                                       Set<PayloadFormat> exercisedAcceptFormats) {
        PayloadFormat format = PayloadFormat.from(altContentType);
        if (declaresSuccessResponseFormat(data, format)) {
            exercisedAcceptFormats.add(format);
            return replaceHeader(data.getHeaders(), HttpHeaders.ACCEPT, altContentType);
        }
        return data.getHeaders();
    }

    private static boolean declaresSuccessResponseFormat(FuzzingData data, PayloadFormat format) {
        if (data.getResponseContentTypes() == null) {
            return false;
        }
        return data.getResponseContentTypes().entrySet().stream()
                .filter(entry -> isSuccessCodeKey(entry.getKey()) && entry.getValue() != null)
                .flatMap(entry -> entry.getValue().stream())
                .anyMatch(ct -> PayloadFormat.from(ct) == format);
    }

    private static PayloadFormat currentAcceptFormat(FuzzingData data) {
        if (data.getHeaders() != null) {
            for (CatsHeader header : data.getHeaders()) {
                if (HttpHeaders.ACCEPT.equalsIgnoreCase(header.getName())) {
                    return PayloadFormat.from(header.getValue());
                }
            }
        }
        return PayloadFormat.JSON;
    }

    private static boolean isSuccessCodeKey(String codeKey) {
        return codeKey != null && codeKey.startsWith("2");
    }

    private static Collection<CatsHeader> replaceHeader(Collection<CatsHeader> existing, String name, String value) {
        Set<CatsHeader> updated = new LinkedHashSet<>();
        if (existing != null) {
            existing.stream()
                    .filter(header -> header != null && !name.equalsIgnoreCase(header.getName()))
                    .forEach(updated::add);
        }
        updated.add(CatsHeader.builder().name(name).value(value).required(false).build());
        return updated;
    }

    @Override
    public String description() {
        return "exercise declared alternate request and response media types (XML, YAML, form, JSON) with valid and parser-stress payloads";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    private record MalformedProbe(String label, String body) {
    }
}
