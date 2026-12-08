package com.endava.cats.fuzzer.headers;

import com.endava.cats.annotations.HeaderFuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.headers.base.BaseSecurityChecksHeadersFuzzer;
import com.endava.cats.generator.Cloner;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyDynamic;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.util.HttpHeaders;
import jakarta.inject.Singleton;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Sends dummy Content-Type headers.
 */
@Singleton
@HeaderFuzzer
public class DummyContentTypeHeadersFuzzer extends BaseSecurityChecksHeadersFuzzer {
    private static final String MULTIPART_WITHOUT_BOUNDARY = "multipart/form-data";
    private static final ResponseCodeFamily MULTIPART_WITHOUT_BOUNDARY_ON_NON_MULTIPART = new ResponseCodeFamilyDynamic(List.of("400", "406", "415"));

    /**
     * Creates a new instance.
     *
     * @param simpleExecutor executor used to run the fuzz logic
     */
    public DummyContentTypeHeadersFuzzer(SimpleExecutor simpleExecutor) {
        super(simpleExecutor);
    }

    @Override
    public String getExpectedResponseCode() {
        return "415";
    }

    @Override
    public String typeOfHeader() {
        return "dummy";
    }

    @Override
    public String targetHeaderName() {
        return HttpHeaders.CONTENT_TYPE;
    }

    @Override
    public ResponseCodeFamily getResponseCodeFamily() {
        return ResponseCodeFamilyPredefined.FOURXX_MT;
    }

    @Override
    public ResponseCodeFamily getResponseCodeFamily(FuzzingData data) {
        if (data != null && data.getMethod() != null && !FuzzingData.sendsRequestBody(data)) {
            return ResponseCodeFamilyPredefined.FOURXX_TWOXX;
        }
        return this.getResponseCodeFamily();
    }

    @Override
    public String getExpectedResponseCode(FuzzingData data) {
        if (data != null && data.getMethod() != null && !FuzzingData.sendsRequestBody(data)) {
            return "2XX or 4XX";
        }
        return this.getExpectedResponseCode();
    }

    @Override
    public ResponseCodeFamily getResponseCodeFamily(FuzzingData data, String headerValue) {
        if (isMultipartWithoutBoundaryOnBodyOperation(data, headerValue)) {
            return data.getPayloadFormat() == PayloadFormat.MULTIPART
                    ? ResponseCodeFamilyPredefined.FOURXX_GENERIC : MULTIPART_WITHOUT_BOUNDARY_ON_NON_MULTIPART;
        }
        return this.getResponseCodeFamily(data);
    }

    @Override
    public String getExpectedResponseCode(FuzzingData data, String headerValue) {
        if (isMultipartWithoutBoundaryOnBodyOperation(data, headerValue)) {
            return data.getPayloadFormat() == PayloadFormat.MULTIPART ? "4XX" : "400, 406 or 415";
        }
        return this.getExpectedResponseCode(data);
    }

    private static boolean isMultipartWithoutBoundaryOnBodyOperation(FuzzingData data, String headerValue) {
        return data != null && data.getMethod() != null && FuzzingData.sendsRequestBody(data)
                && isMultipartWithoutBoundary(headerValue);
    }

    /**
     * A {@code multipart/form-data} value without a usable {@code boundary} parameter cannot be parsed, whatever
     * other parameters it carries (for example the unsupported-charset variant {@code multipart/form-data; charset=UTF-7}),
     * so the service may reject it as malformed rather than as an unsupported media type.
     */
    private static boolean isMultipartWithoutBoundary(String headerValue) {
        if (headerValue == null) {
            return false;
        }
        String[] parts = headerValue.split(";");
        if (!MULTIPART_WITHOUT_BOUNDARY.equalsIgnoreCase(parts[0].trim())) {
            return false;
        }
        return Arrays.stream(parts).skip(1).noneMatch(DummyContentTypeHeadersFuzzer::isNonEmptyBoundary);
    }

    private static boolean isNonEmptyBoundary(String parameter) {
        int equals = parameter.indexOf('=');
        if (equals < 0 || !"boundary".equalsIgnoreCase(parameter.substring(0, equals).trim())) {
            return false;
        }
        String value = parameter.substring(equals + 1).trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        return !value.isEmpty();
    }

    @Override
    public List<Set<CatsHeader>> getHeaders(FuzzingData data) {
        if (data.getPayload() == null) {
            return Collections.emptyList();
        }
        Set<CatsHeader> dummyHeader = Cloner.cloneMe(data.getHeaders());
        dummyHeader.add(CatsHeader.builder().name(HttpHeaders.CONTENT_TYPE).value(CATS_ACCEPT).build());

        Set<CatsHeader> malformedMultipartHeader = Cloner.cloneMe(data.getHeaders());
        malformedMultipartHeader.add(CatsHeader.builder().name(HttpHeaders.CONTENT_TYPE).value(MULTIPART_WITHOUT_BOUNDARY).build());

        if (data.getMethod() != null && !FuzzingData.sendsRequestBody(data)) {
            return List.of(dummyHeader, malformedMultipartHeader);
        }

        Set<CatsHeader> unsupportedCharsetHeader = Cloner.cloneMe(data.getHeaders());
        unsupportedCharsetHeader.add(CatsHeader.builder()
                .name(HttpHeaders.CONTENT_TYPE)
                .value(baseMediaType(data) + "; charset=UTF-7")
                .build());

        return List.of(dummyHeader, malformedMultipartHeader, unsupportedCharsetHeader);
    }

    private static String baseMediaType(FuzzingData data) {
        String contentType = data.getSelectedRequestContentType();
        if ((contentType == null || contentType.isBlank())
                && data.getRequestContentTypes() != null && !data.getRequestContentTypes().isEmpty()) {
            contentType = data.getRequestContentTypes().getFirst();
        }
        if (contentType == null || contentType.isBlank()) {
            return "application/json";
        }
        int semicolon = contentType.indexOf(';');
        String base = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType).trim();
        return base.isEmpty() ? "application/json" : base;
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return Arrays.asList(HttpMethod.HEAD, HttpMethod.TRACE);
    }
}
