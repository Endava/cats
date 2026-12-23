package com.endava.cats.report;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.ann.ExcludeTestCaseStrategy;
import com.endava.cats.util.HeaderPresentation;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.KeyValueSerializer;
import com.endava.cats.util.SyntheticAuthHeaderPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSerializer;
import com.google.gson.Strictness;

import java.util.Locale;
import java.util.Optional;

/** Cached report serializers; the public-probe adapter applies only inside an eligible request. */
public final class TestCaseReportRenderer {
    private static final int KILOBYTE = 1024;
    private static final int MEGABYTE = KILOBYTE * KILOBYTE;
    private static final int MAX_INLINE_BODY_BYTES = 64 * KILOBYTE;

    private final Gson maskingSerializer;
    private final Gson probeRequestSerializer;
    private final Gson probeTestSerializer;
    private final HeaderPresentation headers;

    public TestCaseReportRenderer(ReportingArguments arguments) {
        headers = new HeaderPresentation(arguments);
        maskingSerializer = maskingSerializer(arguments);
        probeRequestSerializer = maskingSerializer.newBuilder()
                .registerTypeAdapter(KeyValuePair.class, new KeyValueSerializer(arguments, SyntheticAuthHeaderPolicy::isPublicHeader)).create();
        JsonSerializer<CatsRequest> requestAdapter = (request, _, _) -> probeRequestSerializer.toJsonTree(request);
        probeTestSerializer = maskingSerializer.newBuilder().registerTypeAdapter(CatsRequest.class, requestAdapter).create();
    }

    public Gson maskingSerializer() {
        return maskingSerializer;
    }

    public String json(CatsTestCase testCase) {
        return (SyntheticAuthHeaderPolicy.isProbe(testCase) ? probeTestSerializer : maskingSerializer).toJson(testCase);
    }

    public String headersJson(CatsTestCase testCase) {
        return (SyntheticAuthHeaderPolicy.isProbe(testCase) ? probeRequestSerializer : maskingSerializer)
                .toJson(testCase.getRequest().getHeaders());
    }

    public String curl(CatsTestCase testCase) {
        return headers.curl(testCase);
    }

    /**
     * Describes the size of a binary body which is too large to be embedded in the HTML report.
     *
     * @param testCase the test case being rendered
     * @return the human-readable body size, or empty when the complete curl command can be shown
     */
    public Optional<String> omittedBodySize(CatsTestCase testCase) {
        return Optional.ofNullable(testCase.getRequest())
                .filter(TestCaseReportRenderer::exceedsInlineLimit)
                .map(_ -> headers.presentedRequest(testCase))
                .filter(TestCaseReportRenderer::exceedsInlineLimit)
                .map(request -> readableSize(request.binaryBodySize()));
    }

    private static boolean exceedsInlineLimit(CatsRequest request) {
        return request.binaryBodySize() > MAX_INLINE_BODY_BYTES;
    }

    private static String readableSize(long bytes) {
        return bytes < MEGABYTE ? "%d KB".formatted(bytes / KILOBYTE) : String.format(Locale.ROOT, "%.1f MB", (double) bytes / MEGABYTE);
    }

    private static Gson maskingSerializer(ReportingArguments arguments) {
        return new GsonBuilder().setStrictness(Strictness.LENIENT).setPrettyPrinting().disableHtmlEscaping()
                .setExclusionStrategies(new ExcludeTestCaseStrategy())
                .registerTypeAdapter(KeyValuePair.class, new KeyValueSerializer(arguments)).serializeNulls().create();
    }
}
