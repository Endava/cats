package com.endava.cats.command;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.command.triage.ReportCompleteness;
import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.config.ResponseStatusMappingConfig;
import com.endava.cats.dsl.DynamicValueResolver;
import com.endava.cats.dsl.impl.EnvVariableParser;
import com.endava.cats.exception.CatsException;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.fuzzer.special.FunctionalFlowFuzzer;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.HttpRedirectHandler;
import com.endava.cats.io.ResponseStatusMapper;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.har.HarArchiveBuilder;
import com.endava.cats.report.har.HarModels.HarArchive;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.SensitiveDataPolicy;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.util.WordUtils;
import com.endava.cats.logging.PrettyLevel;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.inject.Inject;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * This will replay a given list of tests solely based on the information received in the test case file(s).
 */
@CommandLine.Command(
        name = "replay",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Replay previously executed CATS tests",
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful program execution",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: test file or replay execution failed"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Replay Test 1 from the default reporting folder:",
                "    cats replay Test1",
                "", "  Replay Test 42 statefully (re-running upstream 2XX producer steps first to mint fresh IDs):",
                "    cats replay Test42 --stateful",
                "", "  Export Test 42 and its upstream producer chain as a reusable flow YAML file:",
                "    cats replay Test42 --exportFlow reproducer-flow.yml",
                "", "  Export Test 1 and Test 2 to a standard HAR 1.2 archive without executing HTTP calls:",
                "    cats replay Test1,Test2 --exportHar reproducer.har",
                "", "  Retry all failed (error) tests from the default cats-report folder:",
                "    cats replay --errors"},
        versionProvider = VersionProvider.class)
@Unremovable
public class ReplayCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private static final Pattern ENV_PLACEHOLDER = SensitiveDataPolicy.ENV_VAR_PATTERN;
    private static final int MIN_DISTINCTIVE_VALUE_LENGTH = 6;
    private static final Set<String> RESPONSE_WRAPPERS = Set.of("$", "body", "data", "result", "response", "payload", "item", "record", "content");
    private static final Pattern TEST_FILE_PATTERN = Pattern.compile("^Test(\\d+)\\.json$");
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(ReplayCommand.class);
    private final ServiceCaller serviceCaller;
    private final TestCaseListener testCaseListener;
    private int exitCode = CatsExitCode.OK;

    @CommandLine.Parameters(
            description = "The list of CATS tests. When providing a .json extension it will be considered a path, " +
                    "otherwise it will look for that test in the cats-report folder. Not required when using --errors or --warnings", split = ",", arity = "0..")
    String[] tests;

    @Inject
    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Inject
    ApiArguments apiArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Authentication Options:|@%n", exclusive = false)
    AuthArguments authArguments;

    @Inject
    ReportingArguments reportingArguments;

    @CommandLine.Option(names = {"-v", "--verbose"},
            description = "Increase console output verbosity. Repeat for more detail: @|bold -v|@ response bodies and loaded test content, @|bold -vv|@ / @|bold -vvv|@ full debug trace (all internal logs and stacktraces)")
    private boolean[] verbose = new boolean[0];

    @CommandLine.Option(names = {"-H", "--header"},
            description = "Specifies the headers to be passed with all the re-played tests. It will override values from the replay files for the same header name")
    Map<String, Object> headersMap = new HashMap<>();

    @CommandLine.Option(names = {"-R", "--refDataParam"},
            description = "Specifies request body fields (@|bold name=value|@) to override when replaying tests")
    Map<String, Object> refDataMap = new HashMap<>();

    @CommandLine.Option(names = {"-s", "--server"},
            description = "Base URL of the service. It can be used to overwrite the base URL from the initial test in order to replay it against other service instances")
    private String server;

    @CommandLine.Option(names = {"--callTimeout"},
            description = "Maximum total time in seconds for an HTTP call. Use 0 to disable. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "20")
    private int callTimeout = 20;

    @CommandLine.Option(names = {"--maxResponseBytes"},
            description = "Maximum number of decompressed response-body bytes to capture. Use 0 to disable. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "10485760")
    private long maxResponseBytes = 10485760;

    @CommandLine.Option(names = {"--followRedirects"}, negatable = true, fallbackValue = "true",
            description = "Follow same-origin HTTP redirects (301, 302, 303, 307, 308) up to --maxRedirects hops. Default: @|bold,underline false|@")
    private Boolean followRedirects;

    @CommandLine.Option(names = {"--maxRedirects"},
            description = "Maximum number of same-origin HTTP redirects to follow per request. Default: @|bold,underline 0|@ (or @|bold,underline 10|@ when --followRedirects is set)")
    private Integer maxRedirects;

    @CommandLine.Option(names = {"-o", "--output"},
            description = "If supplied, it will create TestXXX.json files within the given folder with the updated responses received when replaying the tests")
    private String outputReportFolder;

    @CommandLine.Option(names = {"--errors"},
            description = "Retry all tests with error results from the cats-summary-report.json in the report folder")
    private boolean errors;

    @CommandLine.Option(names = {"--warnings"},
            description = "Retry all tests with warning results from the cats-summary-report.json in the report folder. Use together with --errors")
    private boolean warnings;

    @CommandLine.Option(names = {"-r", "--report"},
            description = "The folder containing the cats-summary-report.json file when using --errors/--warnings. Default: @|bold,underline cats-report|@")
    private String reportFolder = "cats-report";

    @CommandLine.Option(names = {"--curl"},
            description = "Print equivalent curl command(s) for the selected test case(s) without executing HTTP calls")
    private boolean curl;

    @CommandLine.Option(names = {"--stateful"},
            description = "Automatically replay upstream 2XX producer test(s) from the report folder first, extract fresh resource IDs from the live responses, and substitute them into the replayed request")
    boolean stateful;

    @CommandLine.Option(names = {"--exportFlow"},
            description = "Export the selected tests and their upstream producer chain as a YAML file for cats run without executing HTTP calls")
    File exportFlowFile;

    @CommandLine.Option(names = {"--exportHar"},
            description = "Export the selected test case(s) to a standard HAR 1.2 file without executing HTTP calls")
    File exportHarFile;

    @CommandLine.Option(names = {"--responseStatusField"},
            description = "Dot-separated JSON response field (e.g. @|bold result.providerCode|@) containing the effective HTTP status code (100-599) when replaying envelope APIs")
    String responseStatusField;

    @ConfigProperty(name = "quarkus.application.version", defaultValue = "1.0.0")
    String appVersion = "1.0.0";

    record ProducerLink(CatsTestCase producerTest, String sourceSelector, ReplaySubstitution substitution) {
        String variableName() {
            return sanitizeVarName(substitution.target().name());
        }
    }

    /**
     * Constructs a new instance of the {@code ReplayCommand} class.
     *
     * @param serviceCaller    the service caller used for invoking services during replay
     * @param testCaseListener the test case listener used for handling test case events during replay
     */
    @Inject
    public ReplayCommand(ServiceCaller serviceCaller, TestCaseListener testCaseListener) {
        this.serviceCaller = serviceCaller;
        this.testCaseListener = testCaseListener;
    }

    private List<String> parseTestCases(ReplayStats stats) {
        List<String> testCaseFiles = new ArrayList<>();
        if (stats != null) {
            testCaseFiles.addAll(loadTestIdsAndInitialStats(stats));
        }
        if (tests != null && tests.length > 0) {
            testCaseFiles.addAll(Arrays.stream(tests)
                    .map(testCase -> testCase.trim().strip())
                    .map(testCase -> testCase.endsWith(".json") ? testCase : reportFolder + "/" + testCase + ".json")
                    .toList());
        }
        return testCaseFiles;
    }

    private List<String> loadTestIdsAndInitialStats(ReplayStats stats) {
        Path summaryPath = Paths.get(reportFolder, "cats-summary-report.json");
        if (!Files.exists(summaryPath)) {
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.error("Summary report not found at: {}", summaryPath);
            return Collections.emptyList();
        }

        try {
            String content = Files.readString(summaryPath);
            SummaryReport report = JsonUtils.GSON.fromJson(content, SummaryReport.class);
            if (report == null || report.testCases == null) {
                exitCode = CatsExitCode.RUNTIME_ERROR;
                logger.error("Invalid summary report format");
                return Collections.emptyList();
            }

            List<String> selectedTests = new ArrayList<>();
            for (TestCaseSummaryEntry entry : report.testCases) {
                countInitialResult(entry.result, stats);
                if (entry.id != null && shouldRetryTest(entry.result)) {
                    selectedTests.add(reportFolder + "/" + entry.id.replace(" ", "") + ".json");
                }
            }
            if (selectedTests.isEmpty()) {
                logger.info("No failed tests found to retry");
            } else {
                logger.info("Found {} failed test(s) to retry", selectedTests.size());
            }
            return Collections.unmodifiableList(selectedTests);
        } catch (IOException | RuntimeException e) {
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.error("Failed to read or parse summary report: {}", e.getMessage());
            logger.debug("Stacktrace:", e);
            return Collections.emptyList();
        }
    }

    private void countInitialResult(String result, ReplayStats stats) {
        if (CatsResultFactory.isError(result)) {
            stats.initialErrors++;
        } else if (CatsResultFactory.isWarn(result)) {
            stats.initialWarnings++;
        }
    }

    private boolean shouldRetryTest(String result) {
        return (errors && CatsResultFactory.isError(result)) ||
                (warnings && CatsResultFactory.isWarn(result));
    }

    @RegisterForReflection
    static class SummaryReport {
        List<TestCaseSummaryEntry> testCases;
    }

    @RegisterForReflection
    static class TestCaseSummaryEntry {
        String id;
        String result;
    }

    static class ReplayStats {
        int initialErrors;
        int initialWarnings;
        int unchanged;
        int improved;
        int regressed;
    }

    private void executeTestCase(String testCaseFileName, ReplayStats stats) throws IOException {
        CatsTestCase testCase = this.loadTestCaseFile(testCaseFileName);
        if (curl) {
            this.applyCurlOverrides(testCase);
            PrettyLoggerFactory.getConsoleLogger().noFormat(buildCurlCommand(testCase.getRequest()));
            return;
        }
        this.loadHeadersIfSupplied(testCase);
        this.loadRefDataOverridesIfSupplied(testCase);
        testCase.getRequest().setUrl(resolveReplayUrl(testCase.getRequest().getUrl()));
        if (StringUtils.isNotBlank(testCase.getRequest().getRawRequestTarget())) {
            testCase.getRequest().setRawRequestTarget(resolveReplayUrl(testCase.getRequest().getRawRequestTarget()));
        }
        this.resolveRequestPayload(testCase.getRequest());
        if (stateful) {
            Path reportDir = resolveReportDirForTest(testCaseFileName);
            refreshReusedValues(testCase, loadSuccessfulPostTests(reportDir), new HashMap<>());
        }
        logger.start("{}  {} {}", AnsiUtils.bold(testCaseFileName),
                ConsoleStyleUtils.httpMethod(StringUtils.defaultIfBlank(testCase.getRequest().getHttpMethod(), "")),
                testCase.getRequest().effectiveUrl());

        CatsResponse rawResponse = invokeWithRecordedRedirectPolicy(testCase);
        ResponseStatusMapper.ReplayResolution resolution = ResponseStatusMapper.resolveForReplay(
                rawResponse, testCase.getResponse(), effectiveResponseStatusMapping());
        CatsResponse response = resolution.response();
        if (isVerbose()) {
            logger.noFormat("  {}  {}", AnsiUtils.dim("Response"), response.getBody());
        }
        this.showResponseCodesDifferences(testCase, response);
        this.updateStats(testCase, resolution, stats);
        if (resolution.inconclusive()) {
            logger.warning("  Live response returned wire HTTP {} ({}); pass cats.yml responseStatusMapping to classify improvement. "
                    + "Not written to the output folder; verify again from the original report.",
                    response.getResponseCode(), resolution.inconclusiveReason());
            return;
        }
        this.writeTestJsonsIfSupplied(testCase, response);
    }

    private ResponseStatusMappingConfig effectiveResponseStatusMapping() {
        CatsProjectConfig projectConfig = configOptions != null ? configOptions.getProjectConfig() : null;
        ResponseStatusMappingConfig base = projectConfig != null
                ? projectConfig.responseStatusMapping() : ResponseStatusMappingConfig.EMPTY;
        return base.withFieldOverride(responseStatusField);
    }

    private CatsResponse invokeWithRecordedRedirectPolicy(CatsTestCase testCase) {
        boolean inheritRecorded = followRedirects == null && maxRedirects == null
                && testCase.getRequest() != null && !testCase.getRequest().isRedirectOnlyOperation()
                && testCase.getRequest().getMaxRedirects() > 0;
        if (!inheritRecorded) {
            return invokeServiceSafely(testCase.getRequest());
        }
        apiArguments.setFollowRedirects(true);
        apiArguments.setMaxRedirects(testCase.getRequest().getMaxRedirects());
        try {
            return invokeServiceSafely(testCase.getRequest());
        } finally {
            apiArguments.setFollowRedirects(null);
            apiArguments.setMaxRedirects(null);
        }
    }

    private CatsResponse invokeServiceSafely(CatsRequest request) {
        try {
            return serviceCaller.callService(request, Collections.emptySet());
        } catch (IOException e) {
            List<RedirectHop> partialRedirectChain = List.of();
            IOException rootCause = e;
            if (e instanceof HttpRedirectHandler.RedirectHopException hopException) {
                partialRedirectChain = hopException.getRedirectChain();
                rootCause = hopException.getCause();
            }
            CatsResponse.ExceptionalResponse exceptionalResponse = CatsResponse.getResponseByException(rootCause);
            return CatsResponse.builder()
                    .jsonBody(JsonUtils.parseAsJsonElement(exceptionalResponse.responseBody()))
                    .body(exceptionalResponse.responseBody())
                    .responseCode(exceptionalResponse.responseCode())
                    .redirectChain(partialRedirectChain.isEmpty() ? null : partialRedirectChain)
                    .build();
        }
    }

    private Path resolveReportDirForTest(String testCaseFileName) {
        Path p = Paths.get(testCaseFileName).toAbsolutePath().getParent();
        return p != null && Files.isDirectory(p) ? p : Paths.get(reportFolder);
    }

    private List<ProducerLink> findUpstreamProducerLinks(CatsTestCase targetTest, List<CatsTestCase> allPosts) {
        List<CatsTestCase> successfulPosts = allPosts.stream().filter(post -> !Objects.equals(post.getTestId(), targetTest.getTestId())).toList();
        if (successfulPosts.isEmpty()) {
            return List.of();
        }
        List<ResourceCorrelation> correlations = targetTest.getRequestProvenance() != null
                ? targetTest.getRequestProvenance().getRuntimeCorrelations()
                : List.of();
        List<ProducerLink> links = new ArrayList<>();
        for (ResourceCorrelation correlation : correlations) {
            producerFor(correlation, successfulPosts, targetTest.getContractPath())
                    .ifPresentOrElse(link -> addMissing(links, link), () -> warnAboutMissingProducer(targetTest, correlation));
        }
        if (correlations.isEmpty()) {
            inferFallbackProducerLink(targetTest, successfulPosts).ifPresent(links::add);
        }
        return links;
    }

    private static void addMissing(List<ProducerLink> links, ProducerLink link) {
        if (!links.contains(link)) {
            links.add(link);
        }
    }

    private void warnAboutMissingProducer(CatsTestCase targetTest, ResourceCorrelation correlation) {
        if (correlation.getTarget() != null) {
            logger.warning("{} reuses a value for [{}], but the report has no successful request which created it. The recorded value is used.",
                    targetTest.getTestId(), correlation.getTarget().name());
        }
    }

    private static Optional<ProducerLink> producerFor(ResourceCorrelation correlation, List<CatsTestCase> posts, String path) {
        Object recorded = correlation.getValue();
        String value = recorded instanceof Double number && Double.isFinite(number)
                ? BigDecimal.valueOf(number).stripTrailingZeros().toPlainString() : Objects.toString(recorded, "");
        if (value.isBlank() || correlation.getTarget() == null) {
            return Optional.empty();
        }
        ReplaySubstitution substitution = new ReplaySubstitution(correlation.getTarget(), value, path);
        boolean created = StringUtils.isBlank(correlation.getSourceMethod()) || "POST".equalsIgnoreCase(correlation.getSourceMethod());
        if (!created || Strings.CS.startsWith(correlation.getSourceLocation(), "request.")) {
            return creatorOf(value, correlation, posts).map(creator -> new ProducerLink(creator.test(), creator.selector(), substitution));
        }
        String selector = toFlowSelector(correlation.getSourceLocation());
        Optional<CatsTestCase> producer = findMatchingProducer(correlation.getSourcePath(), value, selector, posts);
        return producer.filter(_ -> !isOwnIdentifier(selector) && !isLocationSelector(selector))
                .filter(post -> !namesResource(selector, post) && sendsValue(post, value)).flatMap(_ -> creatorOf(value, correlation, posts))
                .filter(creator -> !sendsValue(creator.test(), value))
                .map(creator -> new ProducerLink(creator.test(), creator.selector(), substitution))
                .or(() -> producer.map(post -> new ProducerLink(post, selector, substitution)));
    }

    /** Responses often return the values sent by the request, which were created by another one. */
    private static boolean sendsValue(CatsTestCase post, String value) {
        String request = extractPathFromUrl(post.getRequest().getUrl()) + "\n" + Objects.toString(post.getRequest().getPayload(), "");
        return Pattern.compile("(?<![\\w-])" + Pattern.quote(value) + "(?![\\w-])").matcher(request).find();
    }

    private record SavedValue(CatsTestCase test, String selector) {
    }

    /**
     * Values can be recorded from a request which already reused them, so the request which created them has to be found.
     * Short values, such as {@code 1}, can belong to several resources and are only accepted from the one named by the field or holding it.
     */
    private static Optional<SavedValue> creatorOf(String value, ResourceCorrelation correlation, List<CatsTestCase> posts) {
        return posts.stream()
                .filter(post -> value.length() >= MIN_DISTINCTIVE_VALUE_LENGTH || createsShortIdOf(post, correlation))
                .sorted(creatorsFirst(value, correlation))
                .flatMap(post -> createdSelector(post, value, correlation).map(selector -> new SavedValue(post, selector)).stream())
                .findFirst();
    }

    private static boolean createsShortIdOf(CatsTestCase post, ResourceCorrelation correlation) {
        return holdsSource(post, correlation) || namesResource(correlation.getSourceLocation(), post)
                || (createsResourceOf(post, correlation) && resourceNames(post).anyMatch(referencedName(correlation.getTarget().name())::endsWith));
    }

    private static boolean createsResourceOf(CatsTestCase post, ResourceCorrelation correlation) {
        return namesResource(correlation.getSourceLocation(), post)
                || Strings.CI.startsWith(correlation.getSourcePath(), StringUtils.stripEnd(collectionOf(post), "/") + "/");
    }

    /** Resources are usually nested, so the longest path leading to the source is the closest one. */
    private static Comparator<CatsTestCase> creatorsFirst(String value, ResourceCorrelation correlation) {
        Comparator<CatsTestCase> closest = Comparator.comparing((CatsTestCase post) -> !createsResourceOf(post, correlation))
                .thenComparing(post -> collectionOf(post).length(), Comparator.reverseOrder());
        Comparator<CatsTestCase> original = Comparator.comparing(post -> sendsValue(post, value));
        String field = StringUtils.defaultString(correlation.getSourceLocation());
        return Comparator.comparing((CatsTestCase post) -> !namesExactly(field, post)).thenComparing(post -> !namesResource(field, post))
                .thenComparing(isOwnIdentifier(field) ? closest.thenComparing(original) : original.thenComparing(closest));
    }

    /** Checks if a field is the ID of the returned resource itself, which can be inside a wrapper such as {@code data}. */
    private static boolean isOwnIdentifier(String field) {
        String[] parts = field.split("[.#]");
        return "id".equalsIgnoreCase(parts[parts.length - 1])
                && (parts.length == 1 || RESPONSE_WRAPPERS.contains(parts[parts.length - 2].toLowerCase(Locale.ROOT)));
    }

    /** Checks if a field, such as {@code accountId} or {@code account.id}, names the resources created by a request to {@code /accounts}. */
    private static boolean namesResource(String field, CatsTestCase post) {
        return resourceNames(post).anyMatch(resource -> referencedName(field).contains(resource));
    }

    private static boolean namesExactly(String field, CatsTestCase post) {
        return resourceNames(post).anyMatch(resource -> referencedName(field).equals(resource));
    }

    private static Stream<String> resourceNames(CatsTestCase post) {
        return WordUtils.nounForms(extractTrailingSegment(collectionOf(post)).toLowerCase(Locale.ROOT)).stream()
                .map(ReplayCommand::withoutSeparators).filter(resource -> resource.length() > 2);
    }

    private static String referencedName(String field) {
        String[] parts = StringUtils.defaultString(field).replace("[]", "").split("[.#]");
        String leaf = parts[parts.length - 1];
        String name = "id".equalsIgnoreCase(leaf) && parts.length > 1 ? parts[parts.length - 2] : leaf;
        return withoutSeparators(name).replaceFirst("(?<=.)ids?$", "");
    }

    private static String withoutSeparators(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /** Checks if a value was recorded from the resources of a collection, such as {@code /coupons/{code}} for {@code /coupons}. */
    private static boolean holdsSource(CatsTestCase post, ResourceCorrelation correlation) {
        String collection = StringUtils.stripEnd(collectionOf(post), "/");
        String source = StringUtils.stripEnd(StringUtils.defaultString(correlation.getSourcePath()), "/");
        return source.equalsIgnoreCase(collection) || (Strings.CI.startsWith(source, collection + "/{") && source.indexOf('/', collection.length() + 1) < 0);
    }

    private static String collectionOf(CatsTestCase post) {
        return StringUtils.defaultIfBlank(post.getContractPath(), Objects.toString(post.getPath(), ""));
    }

    /**
     * Finds the field in which a response returned a new value. Responses can also return values sent by the request or, for short
     * values, unrelated ones which happen to be the same. Values sent by the request are new only when they are the key of its resource.
     */
    private static Optional<String> createdSelector(CatsTestCase post, String value, ResourceCorrelation correlation) {
        CatsResponse response = post.getResponse();
        if (!response.rawBody().contains(value) || !JsonUtils.isValidJson(response.rawBody())) {
            return Optional.empty();
        }
        List<String> reusedNames = List.of(referencedName(correlation.getSourceLocation()), referencedName(correlation.getTarget().name()));
        boolean sent = sendsValue(post, value);
        return JsonUtils.getAllFieldsOf(response.rawBody()).stream()
                .filter(field -> isOwnIdentifier(field) || namesResource(field, post)
                        || (holdsSource(post, correlation) && reusedNames.contains(referencedName(field)))
                        || (!sent && (value.length() >= MIN_DISTINCTIVE_VALUE_LENGTH || reusedNames.contains(referencedName(field)))))
                .filter(field -> matchesSavedValue(response, field, value))
                .min(Comparator.<String, Boolean>comparing(field -> !isOwnIdentifier(field) && !namesResource(field, post))
                        .thenComparing(field -> !Strings.CI.endsWith(field, "id")));
    }

    private static Optional<ProducerLink> inferFallbackProducerLink(CatsTestCase target, List<CatsTestCase> posts) {
        String path = target.getContractPath();
        if (StringUtils.isBlank(path) || !path.endsWith("}")) {
            return Optional.empty();
        }
        int parameter = path.lastIndexOf("/{");
        if (parameter < 0 || path.indexOf('{') != parameter + 1) {
            return Optional.empty();
        }
        String name = path.substring(parameter + 2, path.length() - 1);
        String collection = parameter == 0 ? "/" : path.substring(0, parameter);
        String urlPath = extractPathFromUrl(target.getRequest().getUrl());
        String value = extractTrailingSegment(StringUtils.substringBefore(urlPath, "?"));
        ReplaySubstitution substitution = new ReplaySubstitution(RequestTarget.path(name), value, path);
        return findMatchingProducer(collection, value, "id", posts)
                .map(producer -> new ProducerLink(producer, "id", substitution));
    }

    private static Optional<CatsTestCase> findMatchingProducer(String sourcePath, String value, String selector,
                                                               List<CatsTestCase> successfulPosts) {
        if (sourcePath == null || StringUtils.isBlank(value)) {
            return Optional.empty();
        }
        return successfulPosts.stream()
                .filter(post -> sourcePath.equalsIgnoreCase(StringUtils.defaultIfBlank(post.getContractPath(), post.getPath())))
                .filter(post -> matchesSavedValue(post.getResponse(), selector, value))
                .findFirst();
    }

    private static boolean matchesSavedValue(CatsResponse saved, String selector, String value) {
        CatsResponse response = saved.toBuilder().body(saved.rawBody()).build();
        String actual = producerValue(response, selector);
        if (JsonUtils.isNotSet(actual) && isLocationSelector(selector)) {
            // Older reports can retain the ID in the body while omitting the Location header.
            actual = producerValue(response, "id");
        }
        return !JsonUtils.isNotSet(actual) && value.equals(actual);
    }

    private static String producerValue(CatsResponse response, String selector) {
        String value = FunctionalFlowFuzzer.extractResponseValue(response, selector);
        if (isLocationSelector(selector)) {
            return extractTrailingSegment(StringUtils.substringBefore(StringUtils.substringBefore(value, "?"), "#"));
        }
        return value;
    }

    private static boolean isLocationSelector(String selector) {
        return "header#Location".equalsIgnoreCase(selector) || "header#Content-Location".equalsIgnoreCase(selector);
    }

    private static List<CatsTestCase> loadSuccessfulPostTests(Path reportDir) {
        if (reportDir == null || !Files.isDirectory(reportDir)) {
            return List.of();
        }
        List<CatsTestCase> posts = new ArrayList<>();
        try (Stream<Path> stream = Files.list(reportDir)) {
            List<Path> files = stream
                    .filter(p -> TEST_FILE_PATTERN.matcher(p.getFileName().toString()).matches())
                    .sorted(Comparator.comparingInt(ReplayCommand::extractTestNumber))
                    .toList();
            for (Path file : files) {
                CatsTestCase tc = readTestCaseQuietly(file);
                if (isSuccessfulPost(tc)) {
                    posts.add(tc);
                }
            }
        } catch (IOException _) {
            return List.of();
        }
        return posts;
    }

    private static int extractTestNumber(Path file) {
        Matcher m = TEST_FILE_PATTERN.matcher(file.getFileName().toString());
        return m.matches() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
    }

    private static CatsTestCase readTestCaseQuietly(Path file) {
        try {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            CatsTestCase test = JsonUtils.GSON.fromJson(content, CatsTestCase.class);
            if (isSuccessfulPost(test) && test.getResponse().getJsonBody() == null) {
                // Older reports may contain only the raw body, excluded by the current report serializer.
                Object body = JsonUtils.getVariableFromJson(content, "response.body");
                if (body instanceof String text && !JsonUtils.isNotSet(text)) {
                    test.setResponse(test.getResponse().toBuilder().body(text).build());
                }
            }
            return test;
        } catch (IOException | RuntimeException _) {
            return null;
        }
    }

    private static boolean isSuccessfulPost(CatsTestCase tc) {
        return tc != null && tc.getRequest() != null
                && "POST".equalsIgnoreCase(tc.getRequest().getHttpMethod())
                && ResponseCodeFamily.is2xxCode(CatsResponse.resourceReuseCode(tc.getResponse()));
    }

    /**
     * Requests which create resources can also reuse values from others, so these are created again first.
     *
     * @param replayed the responses of the requests already sent, by test ID
     */
    private void refreshReusedValues(CatsTestCase targetTest, List<CatsTestCase> posts, Map<String, Optional<CatsResponse>> replayed) {
        for (ProducerLink link : findUpstreamProducerLinks(targetTest, posts)) {
            CatsTestCase producer = link.producerTest();
            if (!replayed.containsKey(producer.getTestId())) {
                // also stops requests which reuse values from each other
                replayed.put(producer.getTestId(), Optional.empty());
                CatsTestCase copy = copyTestCaseRequest(producer);
                refreshReusedValues(copy, posts, replayed);
                replayed.put(producer.getTestId(), replayProducer(copy, targetTest));
            }
            replayed.get(producer.getTestId())
                    .map(response -> producerValue(response, link.sourceSelector()))
                    .filter(value -> StringUtils.isNotBlank(value) && !JsonUtils.isNotSet(value))
                    .ifPresent(value -> link.substitution().apply(targetTest.getRequest(), value));
        }
    }

    private Optional<CatsResponse> replayProducer(CatsTestCase copy, CatsTestCase target) {
        copy.updateServer(server);
        loadHeadersIfSupplied(copy);
        loadRefDataOverridesIfSupplied(copy);
        copy.getRequest().setUrl(resolveReplayUrl(copy.getRequest().getUrl()));
        resolveRequestPayload(copy.getRequest());
        logger.info("Replaying upstream producer [{}] {}", copy.getTestId(), copy.getRequest().getHttpMethod());
        CatsResponse rawLiveResp = invokeWithRecordedRedirectPolicy(copy);
        ResponseStatusMapper.ReplayResolution resolution = ResponseStatusMapper.resolveProducerForReplay(
                rawLiveResp, copy.getResponse(), target.getResponse(), effectiveResponseStatusMapping());
        return resolution.inconclusive() ? Optional.empty() : Optional.ofNullable(resolution.response())
                .filter(response -> ResponseCodeFamily.is2xxCode(CatsResponse.resourceReuseCode(response)))
                .filter(response -> !response.isBodyTruncated());
    }

    private static CatsTestCase copyTestCaseRequest(CatsTestCase source) {
        String serialized = JsonUtils.GSON.toJson(source);
        return JsonUtils.GSON.fromJson(serialized, CatsTestCase.class);
    }

    String buildFunctionalFlowYaml(List<String> testCaseFiles) throws IOException {
        FlowExport flow = new FlowExport();
        for (String fileName : testCaseFiles) {
            CatsTestCase target = loadTestCaseFile(fileName);
            Path reportDir = resolveReportDirForTest(fileName);
            List<CatsTestCase> posts = loadSuccessfulPostTests(reportDir);
            flow.add(target, reportDir.normalize(), test -> findUpstreamProducerLinks(test, posts));
        }
        return flow.yaml();
    }

    private record ProducerKey(Path report, String testId) {
    }

    /** Defer rendering each producer until all targets have contributed their save selectors. */
    private static final class FlowExport {
        private final List<Consumer<StringBuilder>> steps = new ArrayList<>();
        private final Map<ProducerKey, Map<String, String>> saves = new HashMap<>();
        private final Set<ProducerKey> unfinished = new HashSet<>();
        private final Set<String> names = new HashSet<>();

        void add(CatsTestCase target, Path report, Function<CatsTestCase, List<ProducerLink>> linksOf) {
            Map<ProducerLink, String> bindings = bind(target, report, linksOf);
            StringBuilder step = new StringBuilder();
            appendTargetFlowStep(step, target, bindings);
            steps.add(sb -> sb.append(step));
        }

        private Map<ProducerLink, String> bind(CatsTestCase test, Path report, Function<CatsTestCase, List<ProducerLink>> linksOf) {
            Map<ProducerLink, String> bindings = new LinkedHashMap<>();
            for (ProducerLink link : linksOf.apply(test)) {
                ProducerKey key = new ProducerKey(report, link.producerTest().getTestId());
                if (unfinished.contains(key)) {
                    // its values are not saved yet, so the recorded ones are kept
                    continue;
                }
                Map<String, String> producerSaves = new LinkedHashMap<>();
                Map<String, String> existing = saves.putIfAbsent(key, producerSaves);
                if (existing == null) {
                    unfinished.add(key);
                    addProducer(link.producerTest(), bind(link.producerTest(), report, linksOf), producerSaves);
                    unfinished.remove(key);
                } else {
                    producerSaves = existing;
                }
                bindings.put(link, producerSaves.computeIfAbsent(link.sourceSelector(), _ -> uniqueName(link.variableName())));
            }
            return bindings;
        }

        private void addProducer(CatsTestCase producer, Map<ProducerLink, String> bindings, Map<String, String> selectors) {
            StringBuilder step = new StringBuilder();
            appendProducerRequest(step, producer, bindings);
            steps.add(sb -> appendSavedFields(sb.append(step), selectors));
        }

        private String uniqueName(String base) {
            String name = base;
            int suffix = 2;
            while (!names.add(name)) {
                name = base + suffix++;
            }
            return name;
        }

        String yaml() {
            StringBuilder sb = new StringBuilder("# Auto-generated by `cats replay --exportFlow`\nsteps:\n");
            steps.forEach(step -> step.accept(sb));
            return sb.toString();
        }

        private static void appendProducerRequest(StringBuilder sb, CatsTestCase prod, Map<ProducerLink, String> bindings) {
            String method = StringUtils.defaultIfBlank(prod.getRequest().getHttpMethod(), "POST").toUpperCase(Locale.ROOT);
            FlowRequest request = FlowRequest.of(prod.getRequest(), extractPathFromUrl(prod.getRequest().getUrl()), bindings);
            String stepId = sanitizeVarName(StringUtils.defaultIfBlank(prod.getTestId(), "seedResource"));
            sb.append("  - name: \"").append(escapeYaml(stepId)).append("\"\n");
            sb.append("    description: \"Prerequisite producer from ").append(escapeYaml(StringUtils.defaultIfBlank(prod.getTestId(), "report"))).append("\"\n");
            sb.append("    ").append(method).append(": \"").append(escapeYaml(request.path())).append("\"\n");
            sb.append("    base: empty\n");
            appendCorrelatedHeaders(sb, bindings);
            appendStepBodyIfPresent(sb, prod.getRequest(), request.payload());
        }

        private static void appendSavedFields(StringBuilder sb, Map<String, String> selectors) {
            sb.append("    save:\n");
            selectors.forEach((selector, name) ->
                    sb.append("      ").append(name).append(": \"").append(escapeYaml(selector)).append("\"\n"));
            sb.append("    expect:\n");
            sb.append("      status: 2XX\n\n");
        }

        private static void appendTargetFlowStep(StringBuilder sb, CatsTestCase target, Map<ProducerLink, String> bindings) {
            String method = StringUtils.defaultIfBlank(target.getRequest().getHttpMethod(), "GET").toUpperCase(Locale.ROOT);
            String urlPath = StringUtils.isNotBlank(target.getRequest().getRawRequestTarget())
                    ? target.getRequest().getRawRequestTarget()
                    : extractPathFromUrl(target.getRequest().getUrl());
            FlowRequest request = FlowRequest.of(target.getRequest(), urlPath, bindings);
            String testId = StringUtils.defaultIfBlank(target.getTestId(), "reproducer");
            String desc = StringUtils.defaultIfBlank(target.getScenario(), "Reproduce " + testId);
            sb.append("  - name: \"").append(escapeYaml(sanitizeVarName(testId))).append("\"\n");
            sb.append("    description: \"").append(escapeYaml(desc)).append("\"\n");
            sb.append("    ").append(method).append(": \"").append(escapeYaml(request.path())).append("\"\n");
            sb.append("    base: empty\n");
            appendCorrelatedHeaders(sb, bindings);
            appendStepBodyIfPresent(sb, target.getRequest(), request.payload());
            sb.append("    expect:\n");
            appendTargetExpectation(sb, target);
        }

        private static void appendTargetExpectation(StringBuilder sb, CatsTestCase target) {
            int origCode = target.getResponse() != null ? target.getResponse().getResponseCode() : 200;
            if (ResponseCodeFamily.is5xxCode(origCode)) {
                sb.append("      status: [200, 201, 400, 422]\n");
                sb.append("      that:\n");
                sb.append("        - \"status < 500\"\n");
            } else {
                sb.append("      status: ").append(origCode > 0 ? origCode : "2XX").append("\n");
            }
        }

        private static void appendCorrelatedHeaders(StringBuilder sb, Map<ProducerLink, String> bindings) {
            String headers = bindings.entrySet().stream()
                    .filter(binding -> binding.getKey().substitution().target().location() == RequestTarget.Location.HEADER)
                    .map(binding -> "      \"%s\": \"${%s}\"".formatted(escapeYaml(binding.getKey().substitution().target().name()), binding.getValue()) + "\n")
                    .collect(Collectors.joining());
            if (!headers.isEmpty()) {
                sb.append("    headers:\n").append(headers);
            }
        }

        private static void appendStepBodyIfPresent(StringBuilder sb, CatsRequest request, String payload) {
            if (request.sendsBody() && StringUtils.isNotBlank(payload) && !"{}".equals(payload.trim())) {
                sb.append("    body: \"").append(escapeYaml(payload)).append("\"\n");
            }
        }

        /** The path and payload of a step, using the variables saved by previous steps. */
        private record FlowRequest(String path, String payload) {
            private static FlowRequest of(CatsRequest request, String path, Map<ProducerLink, String> bindings) {
                FlowRequest current = new FlowRequest(path, Optional.ofNullable(request.getPayload()).orElse(""));
                for (var binding : bindings.entrySet()) {
                    ReplaySubstitution substitution = binding.getKey().substitution();
                    String placeholder = "${" + binding.getValue() + "}";
                    current = new FlowRequest(substitution.url(current.path(), placeholder), substitution.payload(current.payload(), placeholder));
                }
                return current;
            }
        }

        private static String escapeYaml(String text) {
            return text == null ? "" : text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        }
    }

    private static String toFlowSelector(String sourceLocation) {
        if (StringUtils.isBlank(sourceLocation)) {
            return "id";
        }
        if (sourceLocation.startsWith("response.body.$.")) {
            return sourceLocation.substring("response.body.$.".length());
        }
        if (sourceLocation.startsWith("response.header.")) {
            return "header#" + sourceLocation.substring("response.header.".length());
        }
        return "id";
    }

    private static String sanitizeVarName(String raw) {
        String clean = StringUtils.defaultIfBlank(raw, "resourceId").replaceAll("\\W", "");
        return clean.isEmpty() ? "resourceId" : clean;
    }

    private static String extractPathFromUrl(String url) {
        if (StringUtils.isBlank(url)) {
            return "/";
        }
        try {
            URI uri = URI.create(url);
            String path = StringUtils.defaultIfBlank(uri.getRawPath(), "/");
            return uri.getRawQuery() != null ? path + "?" + uri.getRawQuery() : path;
        } catch (RuntimeException _) {
            return url;
        }
    }

    private static String extractTrailingSegment(String path) {
        if (StringUtils.isBlank(path)) {
            return "";
        }
        String clean = StringUtils.stripEnd(path, "/");
        int slash = clean.lastIndexOf('/');
        return slash >= 0 ? clean.substring(slash + 1) : clean;
    }

    private void updateStats(CatsTestCase testCase, ResponseStatusMapper.ReplayResolution resolution, ReplayStats stats) {
        if (stats == null || resolution.inconclusive()) {
            return;
        }
        CatsResponse response = resolution.response();
        int oldCode = testCase.getResponse().getResponseCode();
        int newCode = response.getResponseCode();

        boolean wasError = ResponseCodeFamily.is5xxCode(oldCode) || oldCode == 0;
        boolean isNowError = ResponseCodeFamily.is5xxCode(newCode) || newCode == 0;
        boolean isNowClientError = ResponseCodeFamily.is4xxCode(newCode);
        boolean isNowSuccess = ResponseCodeFamily.is2xxCode(newCode);

        if (oldCode == newCode) {
            stats.unchanged++;
        } else if (isNowSuccess || (wasError && isNowClientError)) {
            stats.improved++;
        } else if (isNowError) {
            stats.regressed++;
        }
    }

    void showResponseCodesDifferences(CatsTestCase catsTestCase, CatsResponse response) {
        logger.noFormat("  {} {} {}", formatReplayStatusCode(catsTestCase.getResponse()),
                AnsiUtils.dim("→"), formatReplayStatusCode(response));
        logRedirectSummary("Old", catsTestCase.getResponse());
        logRedirectSummary("New", response);

        if (isVerbose()) {
            logger.noFormat("  {}  {}", AnsiUtils.dim("Old body"),
                    catsTestCase.getResponse() != null ? catsTestCase.getResponse().getJsonBody() : "");
            logger.noFormat("  {}  {}", AnsiUtils.dim("New body"), response != null ? response.getJsonBody() : "");
        }
    }

    private static String formatReplayStatusCode(CatsResponse response) {
        if (response == null) {
            return ConsoleStyleUtils.statusCode(0);
        }
        String formatted = ConsoleStyleUtils.statusCode(response.getResponseCode());
        if (!response.isStatusRemapped()) {
            return formatted;
        }
        String origin = StringUtils.isNotBlank(response.getStatusMappedFrom())
                ? " (wire: %d via %s)".formatted(response.effectiveWireResponseCode(), response.getStatusMappedFrom())
                : " (wire: %d)".formatted(response.effectiveWireResponseCode());
        return formatted + AnsiUtils.dim(origin);
    }

    private void logRedirectSummary(String label, CatsResponse response) {
        if (response == null || (!response.hasRedirectChain() && !response.isHasRedirectStopReason())) {
            return;
        }
        String stop = response.isHasRedirectStopReason() ? response.getRedirectStopReasonDisplay() : "followed";
        logger.noFormat("  {}  {} {}", AnsiUtils.dim(label + " redirect"), stop,
                AnsiUtils.dim("(" + response.getRedirectChain().size() + " hop(s))"));
    }

    void writeTestJsonsIfSupplied(CatsTestCase catsTestCase, CatsResponse response) {
        if (StringUtils.isBlank(this.outputReportFolder)) {
            return;
        }
        if (catsTestCase.getRequest() != null && (followRedirects != null || maxRedirects != null)) {
            int effective = catsTestCase.getRequest().isRedirectOnlyOperation() ? 0 : apiArguments.getEffectiveMaxRedirects();
            catsTestCase.getRequest().setMaxRedirects(effective);
        }
        catsTestCase.setResponse(response);
        testCaseListener.writeIndividualTestCase(catsTestCase);
    }

    private void applyCurlOverrides(CatsTestCase testCase) {
        mergeHeadersIfSupplied(testCase, false);
        applyRefDataOverrides(testCase, false);
    }

    private void loadHeadersIfSupplied(CatsTestCase testCase) {
        mergeHeadersIfSupplied(testCase, true);
    }

    private void mergeHeadersIfSupplied(CatsTestCase testCase, boolean resolveEnvValues) {
        List<KeyValuePair<String, Object>> headersFromFile = new ArrayList<>(Optional.ofNullable(testCase.getRequest().getHeaders()).orElse(Collections.emptyList()));
        headersFromFile.removeIf(header -> headersMap.keySet().stream().anyMatch(name -> name.equalsIgnoreCase(header.getKey())));
        headersFromFile.addAll(headersMap.entrySet().stream().map(entry -> new KeyValuePair<>(entry.getKey(), entry.getValue())).toList());
        if (resolveEnvValues) {
            headersFromFile.forEach(header -> header.setValue(resolveReplayValue(header.getValue().toString(), "header " + header.getKey())));
        }
        testCase.getRequest().setHeaders(headersFromFile);
    }

    private void loadRefDataOverridesIfSupplied(CatsTestCase testCase) {
        applyRefDataOverrides(testCase, true);
    }

    private void applyRefDataOverrides(CatsTestCase testCase, boolean resolveEnvValues) {
        if (refDataMap == null || refDataMap.isEmpty() || testCase.getRequest() == null) {
            return;
        }
        String payload = testCase.getRequest().getPayload();
        if (StringUtils.isBlank(payload)) {
            return;
        }
        String updated = payload;
        for (Map.Entry<String, Object> entry : refDataMap.entrySet()) {
            String rawValue = String.valueOf(entry.getValue());
            String resolved = resolveEnvValues ? resolveReplayValue(rawValue, "field " + entry.getKey()) : rawValue;
            updated = applySingleRefDataOverride(updated, entry.getKey(), resolved);
        }
        if (!Objects.equals(payload, updated)) {
            testCase.getRequest().setPayload(updated);
            testCase.getRequest().setEncodedBody(null);
        }
    }

    private static String applySingleRefDataOverride(String payload, String fieldKey, String resolved) {
        String normalizedKey = FieldCorrelationEvaluator.normalizeFieldPath(fieldKey);
        if (JsonUtils.isValidJson(payload) && JsonUtils.isFieldInJson(payload, normalizedKey)) {
            return CatsUtil.justReplaceField(payload, normalizedKey, resolved).json();
        }
        return SensitiveDataPolicy.overrideMaskedPayloadField(payload, fieldKey, resolved);
    }

    private void resolveRequestPayload(CatsRequest request) {
        String original = request.getPayload();
        String resolved = resolveReplayPayload(original);
        if (!Objects.equals(original, resolved)) {
            request.setPayload(resolved);
            request.setEncodedBody(null);
        }
    }

    private String resolveReplayUrl(String url) {
        return resolveReplayPlaceholders(url, "request URL");
    }

    private String resolveReplayPayload(String payload) {
        return SensitiveDataPolicy.resolvePayloadPlaceholders(payload,
                varName -> resolveReplayValue(SensitiveDataPolicy.placeholder(varName), "request body"));
    }

    private String resolveReplayPlaceholders(String text, String source) {
        Matcher matcher = ENV_PLACEHOLDER.matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(result, Matcher.quoteReplacement(resolveReplayValue(matcher.group(), source)));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private String resolveReplayValue(String value, String source) {
        String resolved = DynamicValueResolver.resolve(value, authArguments.getDynamicVariablesContext());
        if (EnvVariableParser.isMissing(resolved)) {
            String variable = EnvVariableParser.variableName(value.substring(value.indexOf("$$")));
            throw new CatsException("Missing environment variable '" + variable + "' required by replay " + source
                    + ". Set it in the process environment, provide --envFile, or override it with -H / -R");
        }
        return resolved;
    }

    private CatsTestCase loadTestCaseFile(String testCaseFileName) throws IOException {
        String testCaseFile = Files.readString(Paths.get(testCaseFileName));
        if (isVerbose()) {
            logger.config("Loaded content: \n" + testCaseFile);
        }
        CatsTestCase testCase = JsonUtils.GSON.fromJson(testCaseFile, CatsTestCase.class);
        testCase.updateServer(server);
        return testCase;
    }

    private boolean initReportingPath() {
        if (StringUtils.isBlank(this.outputReportFolder)) {
            return true;
        }

        try {
            testCaseListener.initReportingPath(this.outputReportFolder);
            testCaseListener.writeHelperFiles();
            return true;
        } catch (Exception e) {
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.error("There was an issue creating the output folder: {}", e.getMessage());
            logger.debug("Stacktrace:", e);
            return false;
        }
    }

    @Override
    public void run() {
        exitCode = CatsExitCode.OK;
        configureRuntimeEnvironment();
        if (hasNoReplaySelection()) {
            logger.warning("No tests to replay. Provide test names as arguments or use --errors/--warnings");
            exitCode = CatsExitCode.USAGE;
            return;
        }
        ReplayStats stats = errors || warnings ? new ReplayStats() : null;
        List<String> testCases = parseTestCases(stats);
        if (testCases.isEmpty() || cannotBeReplayed(testCases) || exportSelectedTestsIfRequested(testCases) || !this.initReportingPath()) {
            return;
        }
        try {
            executeReplayTests(testCases, stats);
        } finally {
            if (StringUtils.isNotBlank(this.outputReportFolder)) {
                testCaseListener.awaitPendingReportCleanup();
            }
        }
    }

    private boolean cannotBeReplayed(List<String> testCases) {
        Map<Path, List<Path>> filesByFolder = testCases.stream().map(Path::of).filter(file -> file.getParent() != null)
                .collect(Collectors.groupingBy(Path::getParent, LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<Path, List<Path>> folder : filesByFolder.entrySet()) {
            Optional<String> reason = ReportCompleteness.replayObstacle(folder.getKey(), !folder.getValue().stream().allMatch(Files::exists));
            if (reason.isPresent()) {
                logger.error("Cannot replay tests from {}: {}", folder.getKey(), reason.get());
                exitCode = CatsExitCode.USAGE;
                return true;
            }
        }
        return false;
    }

    private void configureRuntimeEnvironment() {
        CatsUtil.setCatsLogLevel(isDebugVerbose() ? "ALL" : "INFO");
        if (isDebugVerbose()) {
            PrettyLogger.enableLevels(PrettyLevel.values());
            logger.debug("Setting CATS log level to ALL!");
        }
        apiArguments.setCallTimeout(callTimeout);
        apiArguments.setMaxResponseBytes(maxResponseBytes);
        apiArguments.setFollowRedirects(followRedirects);
        apiArguments.setMaxRedirects(maxRedirects);
        apiArguments.validateResponseLimits(spec);
        authArguments.getEnvironmentVariables();
        logger.debug("Environment file: {}", authArguments.getEnvironmentFileStatus());
    }

    private int verbosityLevel() {
        return verbose == null ? 0 : verbose.length;
    }

    private boolean isVerbose() {
        return verbosityLevel() >= 1;
    }

    private boolean isDebugVerbose() {
        return verbosityLevel() >= 2;
    }

    private boolean hasNoReplaySelection() {
        return (tests == null || tests.length == 0) && !errors && !warnings;
    }

    private boolean exportSelectedTestsIfRequested(List<String> testCases) {
        if (exportFlowFile == null && exportHarFile == null) {
            return false;
        }
        if (exportFlowFile != null) {
            exportSelectedTestsAsFlow(testCases);
        }
        if (exportHarFile != null) {
            exportSelectedTestsAsHar(testCases);
        }
        return true;
    }

    private void executeReplayTests(List<String> testCases, ReplayStats stats) {
        for (String testCaseFileName : testCases) {
            if (!executeSingleReplayTest(testCaseFileName, stats)) {
                return;
            }
        }
        if (stats != null && !curl) {
            printSummary(stats, testCases.size());
        }
    }

    private void exportSelectedTestsAsHar(List<String> testCaseFiles) {
        try {
            List<CatsTestCase> loaded = new ArrayList<>(testCaseFiles.size());
            for (String fileName : testCaseFiles) {
                CatsTestCase testCase = loadTestCaseFile(fileName);
                applyCurlOverrides(testCase);
                loaded.add(testCase);
            }
            ReportingArguments effectiveReporting = reportingArguments != null ? reportingArguments : new ReportingArguments();
            HarArchive archive = HarArchiveBuilder.build(loaded, appVersion, effectiveReporting);
            Path outPath = exportHarFile.toPath();
            if (outPath.getParent() != null) {
                Files.createDirectories(outPath.getParent());
            }
            Files.writeString(outPath, HarArchiveBuilder.toJson(archive), StandardCharsets.UTF_8);
            logger.complete("Exported {} test case(s) to HAR 1.2 archive {}", archive.log().entries().size(), outPath.toAbsolutePath());
        } catch (IOException e) {
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.error("Failed to export HAR file {}: {}", exportHarFile, e.getMessage());
        }
    }

    private void exportSelectedTestsAsFlow(List<String> testCases) {
        try {
            String flowYaml = buildFunctionalFlowYaml(testCases);
            Path outPath = exportFlowFile.toPath();
            if (outPath.getParent() != null) {
                Files.createDirectories(outPath.getParent());
            }
            Files.writeString(outPath, flowYaml, StandardCharsets.UTF_8);
            logger.complete("Exported stateful functional flow reproducer to {}", outPath.toAbsolutePath());
        } catch (IOException e) {
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.error("Failed to export functional flow file {}: {}", exportFlowFile, e.getMessage());
        }
    }

    private boolean executeSingleReplayTest(String testCaseFileName, ReplayStats stats) {
        try {
            this.executeTestCase(testCaseFileName, stats);
            return true;
        } catch (IOException e) {
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.debug("Exception while replaying test!", e);
            logger.error("Something went wrong while replaying {}. If the test name ends with .json it is searched as a full path. " +
                    "If it doesn't have an extension it will be searched in the {} folder. Error message: {}", testCaseFileName, reportFolder, e.toString());
            return true;
        } catch (CatsException e) {
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.error(e.getMessage());
            logger.debug("Replay environment resolution failed", e);
            return false;
        }
    }

    String buildCurlCommand(CatsRequest request) {
        return request.toCurlCommand();
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    private void printSummary(ReplayStats stats, int totalReplayed) {
        String sep = ConsoleUtils.dotSeparator();
        String improved = stats.improved > 0 ? AnsiUtils.green("✔ " + stats.improved + " improved") : AnsiUtils.dim("✔ 0 improved");
        String unchanged = stats.unchanged > 0 ? stats.unchanged + " unchanged" : AnsiUtils.dim("0 unchanged");
        String regressed = stats.regressed > 0 ? AnsiUtils.boldRed("✖ " + stats.regressed + " regressed") : AnsiUtils.dim("✖ 0 regressed");

        logger.noFormat("");
        logger.noFormat(ConsoleStyleUtils.sectionTitle("Replay summary", ConsoleUtils.pluralize(totalReplayed, "test")));
        logger.noFormat(AnsiUtils.dim("Initial report: %s · %s".formatted(
                ConsoleUtils.pluralize(stats.initialErrors, "error"),
                ConsoleUtils.pluralize(stats.initialWarnings, "warning"))));
        logger.noFormat(improved + sep + unchanged + sep + regressed);
    }
}
