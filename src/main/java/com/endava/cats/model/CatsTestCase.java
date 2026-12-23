package com.endava.cats.model;

import com.endava.cats.model.ann.Exclude;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.SimpleJsonFormatter;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import lombok.Getter;
import lombok.AccessLevel;
import lombok.Setter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Entity holding a CATS test case.
 */
@Getter
@Setter
@ToString(of = "scenario")
public class CatsTestCase {
    private static final String CATS_REPLAY = "cats replay %s";
    private static final String SKIPPED = "skipped";

    /**
     * Constant marking test case which are skipped from reporting.
     */
    public static final String SKIP_REPORTING = "skip_reporting";

    private String testId;
    private String traceId = UUID.randomUUID().toString();
    private String scenario;
    private String expectedResult;
    @Setter(AccessLevel.NONE)
    private List<String> expectedResponseCodes;
    @Setter(AccessLevel.NONE)
    private ExpectedResponse.Outcome expectedOutcome = ExpectedResponse.Outcome.UNKNOWN;
    private String result;
    private String resultReason;
    private String resultDetails;
    private String resultIgnoreDetails;
    private FindingConfidence confidence;
    private String sameErrorAsBaselineTest;
    private String sameErrorAsBaselineFuzzer;
    private CatsRequest request = CatsRequest.empty();
    private CatsResponse response = CatsResponse.empty();
    private String path = "####";
    private String fuzzer;
    private String fullRequestPath;
    private String contractPath;
    private String server;
    private String identity;
    private final RequestProvenance requestProvenance = new RequestProvenance();

    @Exclude
    private boolean validJson = true;

    @Exclude
    private boolean js;

    @Exclude
    private Gson maskingSerializer;

    @Exclude
    private List<String> errorLeaks = List.of();

    /** Number of lines of the saved JSON file, or 0 when it was not written in this run. */
    @Exclude
    private int savedLines;

    /** An unmodified request failed and later tests with the same failure link to this test. */
    @Exclude
    private boolean baselineFailure;

    /** Records the effective HTTP oracle independently of the human-readable expected-result description. */
    public void recordExpectedResponse(ExpectedResponse expectation) {
        this.expectedResponseCodes = expectation.codes();
        this.expectedOutcome = expectation.outcome();
    }

    public boolean hasRecordedExpectedResponse() {
        return expectedResponseCodes != null;
    }

    public List<String> getExpectedResponseCodes() {
        return Optional.ofNullable(expectedResponseCodes).orElse(List.of());
    }

    public ExpectedResponse.Outcome getExpectedOutcome() {
        return Optional.ofNullable(expectedOutcome).orElse(ExpectedResponse.Outcome.UNKNOWN);
    }

    public boolean hasExpectedResponseCodes() {
        return !getExpectedResponseCodes().isEmpty();
    }

    public String getExpectedResponseCodesText() {
        return String.join(" or ", getExpectedResponseCodes());
    }

    /**
     * Checks if the test result is not marked as skipped.
     *
     * @return True if the result is not skipped, false otherwise.
     */
    public boolean isNotSkipped() {
        return !SKIPPED.equalsIgnoreCase(result) && !SKIP_REPORTING.equalsIgnoreCase(result);
    }

    /**
     * Checks whether this test case executed (or was planned in dry-run) and should count towards {@code --stopAfterTests}.
     * Pre-execution skips where a fuzzer determined a field or case was not applicable do not count.
     *
     * @return {@code true} if the test case counts towards test-count stop limits
     */
    public boolean countsTowardsTestLimit() {
        return !SKIPPED.equalsIgnoreCase(result) || hasRequestDetails();
    }

    /**
     * Records a result ignore reason based on the {@code from} and {@code to} levels.
     *
     * @param from original reporting level
     */
    public void setResultIgnoreDetails(String from) {
        this.resultIgnoreDetails = "Result switched from %s to SUCCESS based on --ignoreXXX arguments".formatted(from);
    }

    /**
     * Marks test case as SKIPPED.
     */
    public void setResultSkipped() {
        this.result = SKIPPED;
    }

    /**
     * Checks if the current test case has a valid http response code.
     *
     * @return true if the test case has a valid http code, false otherwise
     */
    public boolean notIgnoredForExecutionStatistics() {
        return response.isValidErrorCode();
    }

    /**
     * Checks if the current test case has a valid http response code.
     *
     * @return true if the test case has a valid http code, false otherwise
     */
    public boolean hasRequestDetails() {
        return response.isValidErrorCode();
    }

    /**
     * Checks if the current test case has a result that was switched based on --ignoreXX arguments.
     *
     * @return true if the result was switched, false otherwise
     */
    public boolean hasResultSwitched() {
        return resultIgnoreDetails != null;
    }

    /**
     * Checks whether a confidence level was assigned to the finding reported by this test case.
     *
     * @return true when the test case carries a confidence level
     */
    public boolean hasConfidence() {
        return confidence != null;
    }

    public boolean hasIdentity() {
        return StringUtils.isNotBlank(identity);
    }

    /**
     * Checks whether this test case failed with the same error signature and HTTP status as an unmodified seed test
     * ({@code HappyPath} or {@code OnlyRequiredFields}) on the same operation.
     *
     * @return true when a matching baseline seed failure was recorded in the same run
     */
    public boolean hasSameErrorAsBaseline() {
        return StringUtils.isNotBlank(sameErrorAsBaselineTest);
    }

    /**
     * Returns the compact labels of what the fuzzer changed, in presentation order, e.g. {@code body.name} or {@code header.X-Id}.
     *
     * @return the mutation target labels, empty when none were recorded
     */
    public List<String> mutationTargetLabels() {
        return Optional.ofNullable(requestProvenance).map(RequestProvenance::getMutationTargets).orElse(List.of()).stream()
                .sorted(RequestTarget.ordering()).map(RequestTarget::label).toList();
    }

    /**
     * Returns the HTML report file name of the matching baseline test case (e.g. {@code Test3.html}).
     *
     * @return HTML file name of the baseline test case, or empty string when not set
     */
    public String getSameErrorAsBaselineTestPage() {
        return sameErrorAsBaselineTest == null ? "" : sameErrorAsBaselineTest.replace(" ", "") + ".html";
    }

    /**
     * Returns how the baseline annotation names the shared outcome: {@code error} when the response carries an error
     * message (a server error or a rejection), {@code result} otherwise, because a 2xx is not an error.
     *
     * @return {@code error} or {@code result}
     */
    public String getSameAsBaselineNoun() {
        return ProblemKind.of(response.getResponseCode(), resultReason).isIdentifiedByServerMessage() ? "error" : "result";
    }

    /**
     * Returns the compact test key without spaces (e.g. {@code Test12}).
     *
     * @return test key without spaces
     */
    public String getTestKey() {
        return testId == null ? "" : testId.replace(" ", "");
    }

    /**
     * Checks whether runtime resource values were used while building this request.
     *
     * @return true when at least one runtime correlation was applied
     */
    public boolean hasRuntimeCorrelations() {
        return requestProvenance.hasRuntimeCorrelations();
    }

    /**
     * Checks whether the fuzzer reported any request mutation targets.
     *
     * @return true when at least one mutation target is available for reporting
     */
    public boolean hasMutationTargets() {
        return requestProvenance.hasMutationTargets();
    }

    /**
     * Returns request mutations for report templates and compatibility with existing exporters.
     *
     * @return mutations applied to the request
     */
    public List<RequestTarget> getMutationTargets() {
        return requestProvenance.getMutationTargets();
    }

    /**
     * Returns runtime correlations for report templates and compatibility with existing exporters.
     *
     * @return correlations applied while resolving the request
     */
    public List<ResourceCorrelation> getRuntimeCorrelations() {
        return requestProvenance.getRuntimeCorrelations();
    }

    /**
     * Well formatted json if request is a valid json or just the payload string otherwise
     *
     * @return the request payload
     */
    public String getRequestJson() {
        if (!validJson || SimpleJsonFormatter.isNestedBeyondIndentLimit(request.getPayload()) || !JsonUtils.isValidJson(request.getPayload())) {
            return SimpleJsonFormatter.formatJson(request.getPayload());
        }

        JsonReader reader = new JsonReader(new StringReader(request.getPayload()));
        reader.setStrictness(Strictness.LENIENT);
        return maskingSerializer.toJson(JsonParser.parseReader(reader));
    }

    /**
     * Serializes the response object to JSON format using a masking serializer.
     *
     * @return The JSON representation of the response object with applied masking.
     */
    public String getResponseJson() {
        return maskingSerializer.toJson(response);
    }

    /**
     * Returns the response body formatted for display in a test-case report.
     *
     * @return formatted response body, or an explicit marker when it is empty
     */
    public String getResponseBody() {
        String body = response.getBody();
        if (StringUtils.isEmpty(body)) {
            return "[Empty response body]";
        }
        return SimpleJsonFormatter.formatJson(body);
    }

    /**
     * Returns response headers formatted with the configured header masking rules.
     *
     * @return masked response headers in JSON format
     */
    public String getResponseHeaders() {
        return maskingSerializer.toJson(Optional.ofNullable(response.getHeaders()).orElse(List.of()));
    }

    /**
     * Lowercase version of http method.
     *
     * @return lower case http method
     */
    public String getHttpMethod() {
        return String.valueOf(request.getHttpMethod()).toLowerCase(Locale.ROOT);
    }

    /**
     * Reads and deserializes a {@code Test*.json} report file into a {@link CatsTestCase}.
     *
     * @param file path to the JSON test case file
     * @return parsed test case if present and valid
     */
    public static Optional<CatsTestCase> readTestCaseFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return Optional.ofNullable(JsonUtils.GSON.fromJson(reader, CatsTestCase.class));
        } catch (IOException | RuntimeException _) {
            return Optional.empty();
        }
    }

    /**
     * Returns the cats replay command, preserving the recorded redirect policy when redirect following was active.
     *
     * @return cats replay command
     */
    public String getCatsReplay() {
        String base = CATS_REPLAY.formatted(testId.replace(" ", ""));
        if (request != null && !request.isRedirectOnlyOperation() && request.getMaxRedirects() > 0) {
            return base + " --followRedirects --maxRedirects " + request.getMaxRedirects();
        }
        if (response != null && (response.hasRedirectChain() || response.isRedirectLimitOrLoop() || response.isRedirectBlocked())) {
            return base + " --followRedirects";
        }
        return base;
    }

    /**
     * Updates the fullRequest path and request#url with the new server.
     *
     * @param targetServer the url where the service is deployed
     */
    public void updateServer(String targetServer) {
        if (StringUtils.isBlank(targetServer)) {
            return;
        }
        String normalizedNew = CatsRequest.stripTrailingSlashes(targetServer);
        String normalizedOld = resolvePreviousServer();
        updateRequestUrls(normalizedOld, normalizedNew);
        updateFullRequestPath(normalizedOld, normalizedNew);
        this.server = normalizedNew;
    }

    private String resolvePreviousServer() {
        if (StringUtils.isNotBlank(this.server)) {
            return CatsRequest.stripTrailingSlashes(this.server);
        }
        String candidate = request != null && StringUtils.isNotBlank(request.getUrl())
                ? request.getUrl() : this.fullRequestPath;
        return CatsRequest.extractOrigin(candidate);
    }

    private void updateRequestUrls(String normalizedOld, String normalizedNew) {
        if (request == null) {
            return;
        }
        if (StringUtils.isNotBlank(request.getUrl())) {
            request.setUrl(rewriteServerUrl(request.getUrl(), normalizedOld, normalizedNew));
        }
        if (StringUtils.isNotBlank(request.getRawRequestTarget())) {
            request.setRawRequestTarget(CatsRequest.rewriteRawRequestTarget(
                    request.getRawRequestTarget(), normalizedOld, normalizedNew));
        }
    }

    private void updateFullRequestPath(String normalizedOld, String normalizedNew) {
        if (request != null && StringUtils.isNotBlank(request.getRawRequestTarget())) {
            this.fullRequestPath = request.effectiveUrl();
        } else if (StringUtils.isNotBlank(this.fullRequestPath)) {
            this.fullRequestPath = rewriteServerUrl(this.fullRequestPath, normalizedOld, normalizedNew);
        }
    }

    private static String rewriteServerUrl(String url, String oldServer, String newServer) {
        if (!oldServer.isEmpty() && CatsRequest.matchesServerPrefix(url, oldServer)) {
            return CatsRequest.formatAbsoluteResult(
                    newServer, CatsRequest.extractBasePath(newServer), url.substring(oldServer.length()));
        }
        String urlOrigin = CatsRequest.extractOrigin(url);
        String newOrigin = CatsRequest.extractOrigin(newServer);
        if (urlOrigin.isEmpty() || newOrigin.isEmpty()) {
            return url;
        }
        String tail = url.substring(urlOrigin.length());
        return newOrigin + CatsRequest.rewriteTargetPath(tail,
                CatsRequest.extractBasePath(oldServer), CatsRequest.extractBasePath(newServer));
    }

    public String getResultDetailsForHtml() {
        return this.resultDetails == null ? "" : this.resultDetails.replace("\n", "<br>")
                .replace("\r", "<br>");
    }
}
