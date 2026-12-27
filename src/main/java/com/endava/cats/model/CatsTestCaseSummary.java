package com.endava.cats.model;

import lombok.EqualsAndHashCode;
import lombok.Getter;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Represents a summary of a CATS test case.
 * This summary includes information such as test case status, path, and execution time.
 */
@EqualsAndHashCode
@Getter
public class CatsTestCaseSummary implements Comparable<CatsTestCaseSummary> {
    private String scenario;
    private String result;
    private String resultReason;
    private String id;
    private String fuzzer;
    private String path;
    private String resultDetails;
    private List<String> expectedResponseCodes;
    private ExpectedResponse.Outcome expectedOutcome = ExpectedResponse.Outcome.UNKNOWN;
    private String responseBody;
    private double timeToExecuteInSec;
    private long timeToExecuteInMs;
    private String httpMethod;
    private boolean switchedResult;
    private boolean diagnosticOnly;
    private int httpResponseCode;
    private Integer wireHttpResponseCode;
    private String statusMappedFrom;
    private FindingConfidence confidence;
    private String identity;
    private String errorTemplateId;
    private String problemId;
    private String sameErrorAsBaselineTest;
    private String sameErrorAsBaselineFuzzer;
    private String requestFingerprint;
    private String requestShape;
    // Gson must exclude this in-memory state from every serializer, including plain Gson.
    @SuppressWarnings("java:S2065")
    private transient RequestVocabulary requestVocabulary;
    // Gson must exclude this in-memory state from every serializer, including plain Gson.
    @SuppressWarnings("java:S2065")
    private transient ErrorSignature errorSignature;
    // The template text is persisted once per problem, not per test.
    @SuppressWarnings("java:S2065")
    private transient String errorTemplate;
    // The mutated fields are persisted per problem occurrence, not per test.
    @SuppressWarnings("java:S2065")
    private transient List<String> mutatedFields;
    // Only known in the run which saved the test, otherwise 0.
    @SuppressWarnings("java:S2065")
    private transient int savedLines;
    // Only affects the links of the current HTML report.
    @SuppressWarnings("java:S2065")
    private transient boolean htmlOmitted;
    // Only affects the links of the current HTML report.
    @SuppressWarnings("java:S2065")
    private transient boolean filesOmitted;

    /**
     * Creates a CatsTestCaseSummary object from a CatsTestCase.
     *
     * @param testCase The CatsTestCase to generate the summary from.
     * @return A CatsTestCaseSummary representing the summary of the provided CatsTestCase.
     */
    public static CatsTestCaseSummary fromCatsTestCase(CatsTestCase testCase) {
        CatsTestCaseSummary summary = new CatsTestCaseSummary();
        summary.id = testCase.getTestId();
        summary.scenario = testCase.getScenario();
        summary.result = testCase.getResult();
        summary.fuzzer = testCase.getFuzzer();
        summary.path = testCase.getContractPath();
        summary.resultReason = testCase.getResultReason();
        summary.resultDetails = testCase.getResultDetails();
        summary.captureExpectedResponse(testCase);
        summary.timeToExecuteInSec = testCase.getResponse().getResponseTimeInMs() / 1000d;
        summary.timeToExecuteInMs = testCase.getResponse().getResponseTimeInMs();
        summary.httpMethod = testCase.getRequest().getHttpMethod().toLowerCase(Locale.ROOT);
        summary.switchedResult = testCase.getResultIgnoreDetails() != null;
        summary.diagnosticOnly = "SEED_ONLY".equals(testCase.getResultIgnoreDetails());
        summary.httpResponseCode = testCase.getResponse().getResponseCode();
        summary.wireHttpResponseCode = testCase.getResponse().getWireResponseCode();
        summary.statusMappedFrom = testCase.getResponse().getStatusMappedFrom();
        summary.confidence = testCase.getConfidence();
        summary.identity = testCase.getIdentity();
        summary.sameErrorAsBaselineTest = testCase.getSameErrorAsBaselineTest();
        summary.sameErrorAsBaselineFuzzer = testCase.getSameErrorAsBaselineFuzzer();
        String response = Optional.ofNullable(testCase.getResponse().getBody()).orElse("[Empty response body]");
        if (summary.getError() || summary.getWarning() || isNoBodyStatus(summary.effectiveWireHttpResponseCode()) || "head".equals(summary.httpMethod)) {
            summary.responseBody = response.substring(0, Math.min(response.length(), 1000));
        }
        summary.savedLines = testCase.getSavedLines();
        summary.mutatedFields = testCase.mutationTargetLabels();
        summary.captureRequestVocabulary(testCase);

        return summary;
    }

    private static boolean isNoBodyStatus(int statusCode) {
        return statusCode == 204 || statusCode == 205 || statusCode == 304;
    }

    /**
     * Returns the wire HTTP status code received over the network, falling back to {@link #httpResponseCode}
     * when no response status mapping was applied.
     */
    public int effectiveWireHttpResponseCode() {
        return wireHttpResponseCode != null ? wireHttpResponseCode : httpResponseCode;
    }

    /**
     * Returns {@code true} when {@link #httpResponseCode} was remapped from a different wire HTTP status.
     */
    public boolean isStatusRemapped() {
        return wireHttpResponseCode != null && wireHttpResponseCode != httpResponseCode;
    }

    private void captureRequestVocabulary(CatsTestCase testCase) {
        if (!getError() && !getWarning()) {
            requestVocabulary = RequestVocabulary.EMPTY;
            return;
        }
        CatsRequest request = testCase.getRequest();
        requestVocabulary = RequestVocabulary.fromRequest(request, testCase.getContractPath(), mutatedFields);
    }

    private void captureExpectedResponse(CatsTestCase testCase) {
        expectedResponseCodes = testCase.hasRecordedExpectedResponse() ? testCase.getExpectedResponseCodes() : null;
        expectedOutcome = testCase.getExpectedOutcome();
    }

    /**
     * Records the error template mined for this (failing or warning) test case. Pass {@code null}s to drop a template
     * read from an older report for a response that carries no error message.
     *
     * @param templateId the stable template identifier
     * @param template   the human-readable template text
     */
    public void assignErrorTemplate(String templateId, String template) {
        this.errorTemplateId = templateId;
        this.errorTemplate = template;
    }

    /**
     * Records the problem this (failing or warning) test case belongs to.
     *
     * @param problemId the id of the problem
     */
    public void assignProblem(String problemId) {
        this.problemId = problemId;
    }

    /**
     * Records the mutated request fields of summaries read back from a report, whose per-test files carry them.
     *
     * @param fields the mutated fields, e.g. {@code body.description}
     */
    public void attachMutatedFields(List<String> fields) {
        this.mutatedFields = List.copyOf(fields);
    }

    /**
     * Returns the mutated request fields, or an empty list for summaries read from a report file.
     *
     * @return the mutated fields, e.g. {@code body.description}
     */
    public List<String> getMutatedFields() {
        return Optional.ofNullable(mutatedFields).orElse(List.of());
    }

    /**
     * Returns the mined error template text, or {@code null} for summaries read from a report file, which keep only
     * the template id; the text is persisted once in the problem.
     *
     * @return the error template text
     */
    public String getErrorTemplate() {
        return errorTemplate;
    }

    /**
     * Records which request this test sent, so a baseline comparison can require the same request in both runs.
     *
     * @param fingerprint the request fingerprint
     */
    public void attachRequestFingerprint(String fingerprint) {
        this.requestFingerprint = fingerprint;
    }

    /**
     * Records the structural shape of the request body (JSON key paths and OpenAPI discriminator values) so baseline
     * comparison distinguishes {@code oneOf}/{@code anyOf} variants and optional-field subsets sharing a scenario.
     *
     * @param shape the structural request shape, or {@code null} when the request has no structured JSON body
     */
    public void attachRequestShape(String shape) {
        this.requestShape = shape;
    }

    /**
     * Records the error signature computed from the full response body, which {@code getResponseBody()} only keeps
     * the first 1000 characters of.
     *
     * @param signature the error signature of the full response
     */
    public void attachErrorSignature(ErrorSignature signature) {
        this.errorSignature = signature;
    }

    /**
     * Returns the error signature of the full response body, or empty for summaries read from a report file.
     *
     * @return the error signature
     */
    public Optional<ErrorSignature> getErrorSignature() {
        return Optional.ofNullable(errorSignature);
    }

    /**
     * Returns the vocabulary of the request sent by this test case, or an empty one for summaries read from a report file.
     *
     * @return the request vocabulary
     */
    public RequestVocabulary getRequestVocabulary() {
        return Optional.ofNullable(requestVocabulary).orElse(RequestVocabulary.EMPTY);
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

    @Override
    public int compareTo(CatsTestCaseSummary o) {
        String o1StringPart = this.id.replaceAll("\\d", "");
        String o2StringPart = o.id.replaceAll("\\d", "");

        if (o1StringPart.equalsIgnoreCase(o2StringPart)) {
            return Integer.compare(extractInt(this.id), extractInt(o.id));
        }
        return this.id.compareTo(o.id);
    }

    private int extractInt(String s) {
        String num = s.replaceAll("\\D", "");
        return num.isEmpty() ? 0 : Integer.parseInt(num);
    }

    /**
     * Records that this test has no HTML page, so that reports link to its JSON file.
     */
    public void omitHtml() {
        this.htmlOmitted = true;
    }

    /**
     * Records that this test has neither an HTML page nor a JSON file, so that reports show it without a link.
     */
    public void omitFiles() {
        this.filesOmitted = true;
    }

    /**
     * Returns the report file opened when following a link to this test.
     *
     * @return the HTML page, the JSON file when the page was omitted, or null when no file was written for this test
     */
    public String getPage() {
        if (filesOmitted) {
            return null;
        }
        return getKey() + (htmlOmitted ? ".json" : ".html");
    }

    public boolean hasPage() {
        return getPage() != null;
    }

    /**
     * Gets a key derived from the test ID with spaces removed.
     *
     * @return The key for the test.
     */
    public String getKey() {
        return id.replace(" ", "");
    }

    /**
     * Checks if the test result is an error.
     *
     * @return True if the result is an error, false otherwise.
     */
    public boolean getError() {
        return this.result != null && this.result.equalsIgnoreCase("error");
    }

    /**
     * Checks if the test result is a warning.
     *
     * @return True if the result is a warning, false otherwise.
     */
    public boolean getWarning() {
        return this.result != null
                && (this.result.equalsIgnoreCase(CatsResultFactory.WARN) || this.result.equalsIgnoreCase("warning"));
    }

    /**
     * Checks whether the response code is in the 5xx server-error range.
     *
     * @return {@code true} if the response code is between 500 and 599
     */
    public boolean is5xxResponse() {
        return this.httpResponseCode >= 500 && this.httpResponseCode < 600;
    }

    /**
     * Checks of the current response is a 9xx response.
     * 9xx responses are used to signal that the test case was not executed due to technical issues.
     *
     * @return True if the response code is between 900 and 999, false otherwise.
     */
    public boolean is9xxResponse() {
        return this.httpResponseCode >= 900 && this.httpResponseCode < 1000;
    }

    /**
     * Checks whether this summary represents an offline contract-linter test with no live HTTP exchange.
     *
     * @return {@code true} when no HTTP request was executed
     */
    public boolean isOfflineLinterTest() {
        boolean placeholderMethod = this.httpMethod == null || this.httpMethod.isBlank()
                || "####".equals(this.httpMethod) || "n/a".equalsIgnoreCase(this.httpMethod);
        boolean linterName = this.fuzzer != null && this.fuzzer.endsWith("Linter");
        return this.httpResponseCode == 999 && (placeholderMethod || linterName);
    }

    /**
     * Classifies an error test case as a JUnit {@code <error>} (5XX server crash or transport/I/O error).
     * Mutually exclusive with {@link #isJunitFailure()}.
     *
     * @return {@code true} when this test should be emitted as a JUnit {@code <error>}
     */
    public boolean isJunitError() {
        if (!getError() || isOfflineLinterTest()) {
            return false;
        }
        return is5xxResponse() || is9xxResponse() || this.httpResponseCode <= 0;
    }

    /**
     * Classifies an error test case as a JUnit {@code <failure>} (contract/validation/assertion/linter failure).
     * Mutually exclusive with {@link #isJunitError()}.
     *
     * @return {@code true} when this test should be emitted as a JUnit {@code <failure>}
     */
    public boolean isJunitFailure() {
        return getError() && !isJunitError();
    }
}
