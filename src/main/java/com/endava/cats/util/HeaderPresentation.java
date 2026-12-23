package com.endava.cats.util;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** Shared request/response header presentation, without changing the recorded request. */
public final class HeaderPresentation {
    private static final int KILOBYTE = 1024;
    private static final int MEGABYTE = KILOBYTE * KILOBYTE;
    private static final int MAX_INLINE_BODY_BYTES = 64 * KILOBYTE;

    private final ReportingArguments arguments;

    public HeaderPresentation(ReportingArguments arguments) {
        this.arguments = arguments;
    }

    public boolean shouldMaskRequest(CatsTestCase testCase, KeyValuePair<String, ?> header) {
        return shouldMask(header, SyntheticAuthHeaderPolicy.allows(testCase, header));
    }

    public Object requestValue(CatsTestCase testCase, KeyValuePair<String, ?> header) {
        return value(header, SyntheticAuthHeaderPolicy.allows(testCase, header));
    }

    public Object responseValue(KeyValuePair<String, ?> header) {
        return value(header, false);
    }

    Object value(KeyValuePair<String, ?> header, boolean publicProbe) {
        if (SensitiveDataPolicy.REDACTED.equals(header.getValue())) {
            return SensitiveDataPolicy.REDACTED;
        }
        return shouldMask(header, publicProbe)
                ? SensitiveDataPolicy.placeholder(SensitiveDataPolicy.headerEnvironmentVariable(header.getKey())) : header.getValue();
    }

    private boolean shouldMask(KeyValuePair<String, ?> header, boolean publicProbe) {
        return SensitiveDataPolicy.isSensitiveHeader(header.getKey(), arguments.getExplicitHeaderMasks(), true)
                || (arguments.shouldMaskHeader(header.getKey()) && !publicProbe);
    }

    public List<KeyValuePair<String, Object>> requestHeaders(CatsTestCase testCase) {
        return Optional.ofNullable(request(testCase).getHeaders()).orElse(List.of()).stream()
                .map(header -> new KeyValuePair<>(header.getKey(), requestValue(testCase, header))).toList();
    }

    public List<KeyValuePair<String, Object>> responseHeaders(CatsResponse response) {
        return Optional.ofNullable(response).map(CatsResponse::getHeaders).orElse(List.of()).stream()
                .map(header -> new KeyValuePair<>(header.getKey(), responseValue(header))).toList();
    }

    public String requestPayload(CatsTestCase testCase) {
        return SensitiveDataPolicy.maskRequestPayload(testCase, arguments);
    }

    public String responseBody(CatsResponse response) {
        return SensitiveDataPolicy.maskResponsePayload(response, arguments);
    }

    /** Uses the same shell quoting as replay and triage, with the report's effective URL. */
    public String curl(CatsTestCase testCase) {
        return presentedRequest(testCase).toCurlCommand();
    }

    /**
     * Describes the size of a binary body which is too large to be shown as part of the curl command.
     *
     * @param testCase the test case being presented
     * @return the human-readable body size, or empty when the complete curl command can be shown
     */
    public Optional<String> omittedBodySize(CatsTestCase testCase) {
        return Optional.of(request(testCase))
                .filter(HeaderPresentation::exceedsInlineLimit)
                .map(_ -> presentedRequest(testCase))
                .filter(HeaderPresentation::exceedsInlineLimit)
                .map(request -> readableSize(request.binaryBodySize()));
    }

    private static boolean exceedsInlineLimit(CatsRequest request) {
        return request.binaryBodySize() > MAX_INLINE_BODY_BYTES;
    }

    private static String readableSize(long bytes) {
        return bytes < MEGABYTE ? "%d KB".formatted(bytes / KILOBYTE) : String.format(Locale.ROOT, "%.1f MB", (double) bytes / MEGABYTE);
    }

    private CatsRequest presentedRequest(CatsTestCase testCase) {
        CatsRequest source = request(testCase);
        String maskedPayload = requestPayload(testCase);
        boolean payloadMasked = !Objects.equals(source.getPayload(), maskedPayload);
        return source.toBuilder()
                .headers(requestHeaders(testCase))
                .payload(maskedPayload)
                .encodedBody(payloadMasked ? null : source.getEncodedBody())
                .rawRequestTarget(SensitiveDataPolicy.maskUrlPreservingPathForDisplay(source.getRawRequestTarget(), arguments))
                .url(Optional.ofNullable(testCase.getFullRequestPath()).orElse(source.getUrl()))
                .build();
    }

    private static CatsRequest request(CatsTestCase testCase) {
        return Optional.ofNullable(testCase.getRequest()).orElseGet(CatsRequest::empty);
    }
}
