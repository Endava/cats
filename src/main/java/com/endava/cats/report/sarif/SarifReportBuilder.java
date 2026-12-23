package com.endava.cats.report.sarif;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FindingEvidence;
import com.endava.cats.model.Problem;
import com.endava.cats.model.SecurityFindingType;
import com.endava.cats.openapi.handler.index.SpecPosition;
import com.endava.cats.openapi.handler.index.SpecPositionIndex;
import com.endava.cats.report.problem.OccurrenceKey;
import com.endava.cats.report.sarif.SarifModels.SarifArtifactLocation;
import com.endava.cats.report.sarif.SarifModels.SarifDriver;
import com.endava.cats.report.sarif.SarifModels.SarifLocation;
import com.endava.cats.report.sarif.SarifModels.SarifLog;
import com.endava.cats.report.sarif.SarifModels.SarifLogicalLocation;
import com.endava.cats.report.sarif.SarifModels.SarifMessage;
import com.endava.cats.report.sarif.SarifModels.SarifPhysicalLocation;
import com.endava.cats.report.sarif.SarifModels.SarifRegion;
import com.endava.cats.report.sarif.SarifModels.SarifResult;
import com.endava.cats.report.sarif.SarifModels.SarifRule;
import com.endava.cats.report.sarif.SarifModels.SarifRun;
import com.endava.cats.report.sarif.SarifModels.SarifTool;
import com.endava.cats.report.security.SecurityFindingClassifier;
import com.endava.cats.report.wfc.WfcFaultClassifier;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.webfuzzing.commons.report.FaultCategoryId;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Builds an OASIS SARIF 2.1.0 {@link SarifLog} from CATS test case summaries.
 */
public final class SarifReportBuilder {
    private static final String TOOL_NAME = "CATS";
    private static final String TOOL_INFO_URI = "https://endava.github.io/cats/";
    private static final String DEFAULT_ARTIFACT_URI = "openapi.yaml";
    private static final double SEVERITY_CRITICAL = 9.0;
    private static final double SEVERITY_HIGH = 7.0;
    private static final double SEVERITY_MEDIUM = 5.0;
    private static final double SEVERITY_LOW = 3.0;
    private static final Pattern AUTH_SCHEME_PATTERN =
            Pattern.compile("(?i)(Bearer|Basic)\\s+[A-Z0-9._~+/=-]{6,}");
    private static final Pattern URL_PATTERN =
            Pattern.compile("https?://[^\\s\"'<>]+");

    private SarifReportBuilder() {
    }

    /**
     * Context required to render a SARIF 2.1.0 document.
     *
     * @param toolVersion        CATS version string
     * @param contractLocation   OpenAPI contract path or URL (may be {@code null})
     * @param specPositionIndex  optional pre-parsed OpenAPI position index
     * @param reportingArguments optional reporting arguments for secret masking
     */
    public record SarifBuildContext(String toolVersion,
                                    String contractLocation,
                                    SpecPositionIndex specPositionIndex,
                                    ReportingArguments reportingArguments) {
    }

    /**
     * Builds a SARIF 2.1.0 log containing only error and warning findings.
     *
     * @param summaries executed test case summaries
     * @param context   metadata and masking context
     * @return immutable {@link SarifLog}
     */
    public static SarifLog build(List<CatsTestCaseSummary> summaries, SarifBuildContext context) {
        return build(summaries, List.of(), context);
    }

    /**
     * Builds a SARIF 2.1.0 log containing only error and warning findings, resolving problem IDs
     * from {@code problems} when summaries have not been mutated in-place (e.g. standalone SARIF runs).
     *
     * @param summaries executed test case summaries
     * @param problems  precomputed problems for this execution
     * @param context   metadata and masking context
     * @return immutable {@link SarifLog}
     */
    public static SarifLog build(List<CatsTestCaseSummary> summaries, List<Problem> problems, SarifBuildContext context) {
        return build(summaries, new SarifFindings(problems, Map.of()), context);
    }

    /**
     * The problems of a run and the stable comparison key of each failing test, which identifies an alert across runs
     * while the learned problem ids may change with the set of messages a run saw.
     *
     * @param problems        precomputed problems for this execution
     * @param unitKeyByTestId the comparison unit key per test id
     */
    public record SarifFindings(List<Problem> problems, Map<String, OccurrenceKey> unitKeyByTestId) {
    }

    /**
     * Builds a SARIF 2.1.0 log whose result fingerprints use the stable comparison unit keys.
     *
     * @param summaries executed test case summaries
     * @param known     the problems and the comparison unit key per test id
     * @param context   metadata and masking context
     * @return immutable {@link SarifLog}
     */
    public static SarifLog build(List<CatsTestCaseSummary> summaries, SarifFindings known, SarifBuildContext context) {
        List<CatsTestCaseSummary> findings = Optional.ofNullable(summaries).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .filter(summary -> summary.getError() || summary.getWarning())
                .sorted()
                .toList();

        String artifactUri = normalizeArtifactUri(context.contractLocation());
        SpecPositionIndex positionIndex = resolvePositionIndex(context.specPositionIndex(), context.contractLocation());
        BuildState state = new BuildState(artifactUri, positionIndex, TextSanitizer.from(context.reportingArguments()), FindingIndex.of(known));
        List<SarifResult> results = findings.stream()
                .map(summary -> toSarifResult(summary, state))
                .toList();

        List<SarifRule> rules = state.ruleAccumulators.values().stream()
                .map(RuleAccumulator::toSarifRule)
                .toList();
        SarifDriver driver = new SarifDriver(
                TOOL_NAME,
                StringUtils.defaultIfBlank(context.toolVersion(), "1.0.0"),
                TOOL_INFO_URI,
                rules);
        SarifRun run = new SarifRun(new SarifTool(driver), results);
        return new SarifLog(SarifModels.SARIF_SCHEMA_URI, SarifModels.SARIF_VERSION, List.of(run));
    }

    private static SarifResult toSarifResult(CatsTestCaseSummary summary, BuildState state) {
        String ruleId = normalizeRuleId(summary.getFuzzer());
        String sanitizedReason = state.sanitizer.sanitize(summary.getResultReason());
        String sanitizedDetails = state.sanitizer.sanitize(summary.getResultDetails());
        Set<FaultCategoryId> wfcFaults = WfcFaultClassifier.classify(summary, null);

        RuleAccumulator acc = state.ruleAccumulators.computeIfAbsent(ruleId, RuleAccumulator::new);
        acc.accumulate(summary, sanitizedReason, wfcFaults);

        String method = normalizeMethod(summary.getHttpMethod());
        String path = StringUtils.defaultIfBlank(summary.getPath(), "/");
        String problemId = resolveProblemId(summary, state.findings.problemIdByTestId());
        SarifLocation location = buildLocation(state.artifactUri, state.positionIndex, path, method);

        String level = summary.getError() ? "error" : "warning";
        String messageText = buildMessageText(ruleId, sanitizedReason, sanitizedDetails, summary.getScenario(), state.sanitizer);
        Optional<OccurrenceKey> unitKey = resolveUnitKey(summary, state.findings);
        Map<String, String> fingerprints = Map.of("primaryLocationLineHash",
                computeFingerprint(unitKey, summary, ruleId, method + "|" + path));
        Map<String, Object> properties = buildResultProperties(summary, method, path, sanitizedReason, wfcFaults, problemId, unitKey);

        return new SarifResult(ruleId, level, new SarifMessage(messageText), List.of(location), fingerprints, properties);
    }

    private static SarifLocation buildLocation(String artifactUri, SpecPositionIndex positionIndex, String path, String method) {
        SarifRegion region = resolveRegion(positionIndex, path, method);
        String operationName = "N/A".equals(method) ? path : method + " " + path;
        return new SarifLocation(
                new SarifPhysicalLocation(new SarifArtifactLocation(artifactUri), region),
                List.of(new SarifLogicalLocation(operationName, operationName, "operation")));
    }

    private static String resolveProblemId(CatsTestCaseSummary summary, Map<String, String> problemIdByTestId) {
        if (StringUtils.isNotBlank(summary.getProblemId())) {
            return summary.getProblemId();
        }
        String byId = summary.getId() != null ? problemIdByTestId.get(summary.getId()) : null;
        if (StringUtils.isNotBlank(byId)) {
            return byId;
        }
        return summary.getId() != null ? problemIdByTestId.get(summary.getKey()) : null;
    }

    private static Map<String, Object> buildResultProperties(CatsTestCaseSummary summary, String method, String path,
                                                             String sanitizedReason, Set<FaultCategoryId> wfcFaults,
                                                             String problemId, Optional<OccurrenceKey> unitKey) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(summary.getId())) {
            props.put("testId", summary.getId());
        }
        props.put("httpMethod", method);
        props.put("path", path);
        props.put("httpStatusCode", summary.effectiveWireHttpResponseCode());
        if (summary.isStatusRemapped()) {
            props.put("effectiveStatusCode", summary.getHttpResponseCode());
            if (StringUtils.isNotBlank(summary.getStatusMappedFrom())) {
                props.put("statusMappedFrom", summary.getStatusMappedFrom());
            }
        }
        if (StringUtils.isNotBlank(sanitizedReason)) {
            props.put("resultReason", sanitizedReason);
        }
        wfcFaults.stream().findFirst().ifPresent(fault -> props.put("wfcFaultCode", fault.getCode()));
        if (StringUtils.isNotBlank(problemId)) {
            props.put("problemId", problemId);
        }
        unitKey.map(OccurrenceKey::problemId).filter(StringUtils::isNotBlank)
                .ifPresent(key -> props.put("comparisonKey", key));
        if (StringUtils.isNotBlank(summary.getIdentity())) {
            props.put("identity", summary.getIdentity());
        }
        return Collections.unmodifiableMap(props);
    }

    private static String buildMessageText(String ruleId, String reason, String details,
                                           String scenario, TextSanitizer sanitizer) {
        if (StringUtils.isNotBlank(reason) && StringUtils.isNotBlank(details)) {
            return reason + ": " + details;
        }
        if (StringUtils.isNotBlank(reason)) {
            return reason;
        }
        if (StringUtils.isNotBlank(details)) {
            return details;
        }
        String sanitizedScenario = sanitizer.sanitize(scenario);
        return StringUtils.isNotBlank(sanitizedScenario) ? sanitizedScenario : ruleId;
    }

    static String computeFingerprint(Optional<OccurrenceKey> unitKey, CatsTestCaseSummary summary, String ruleId, String operation) {
        return unitKey.map(key -> sha256Hex("unit:" + key.stableIdentity()))
                .orElseGet(() -> sha256Hex("reason:%s|%s|%s".formatted(
                        StringUtils.defaultString(summary.getResultReason()), ruleId, operation)));
    }

    // The learned problem id depends on which messages a run saw, so it never identifies an alert across runs.
    private static Optional<OccurrenceKey> resolveUnitKey(CatsTestCaseSummary summary, FindingIndex findings) {
        if (summary.getId() == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(findings.unitKeyByTestId().get(summary.getId()))
                .or(() -> Optional.ofNullable(findings.unitKeyByTestId().get(summary.getKey())));
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String normalizeRuleId(String fuzzer) {
        if (StringUtils.isBlank(fuzzer)) {
            return "UnknownFuzzer";
        }
        String normalized = ConsoleUtils.removeFuzzerSuffix(fuzzer.trim());
        return StringUtils.isBlank(normalized) ? fuzzer.trim() : normalized;
    }

    private static String normalizeMethod(String httpMethod) {
        if (StringUtils.isBlank(httpMethod) || "####".equals(httpMethod.trim()) || "n/a".equalsIgnoreCase(httpMethod.trim())) {
            return "N/A";
        }
        return httpMethod.trim().toUpperCase(Locale.ROOT);
    }

    static String normalizeArtifactUri(String contractLocation) {
        if (StringUtils.isBlank(contractLocation)) {
            return DEFAULT_ARTIFACT_URI;
        }
        String trimmed = contractLocation.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("file://")) {
            return trimmed.replace(" ", "%20");
        }
        try {
            Path raw = Path.of(trimmed);
            Path cwd = Path.of("").toAbsolutePath().normalize();
            Path abs = raw.toAbsolutePath().normalize();
            if (abs.startsWith(cwd)) {
                return toRelativeUriReference(cwd.relativize(abs));
            }
            return abs.toUri().toString();
        } catch (InvalidPathException _) {
            return Arrays.stream(trimmed.replace('\\', '/').split("/", -1))
                    .map(SarifReportBuilder::encodeUriSegment)
                    .collect(Collectors.joining("/"));
        }
    }

    private static String toRelativeUriReference(Path relativePath) {
        String encoded = StreamSupport.stream(relativePath.spliterator(), false)
                .map(Path::toString)
                .filter(StringUtils::isNotEmpty)
                .map(SarifReportBuilder::encodeUriSegment)
                .collect(Collectors.joining("/"));
        return encoded.isEmpty() ? DEFAULT_ARTIFACT_URI : encoded;
    }

    private static String encodeUriSegment(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static SpecPositionIndex resolvePositionIndex(SpecPositionIndex provided, String contractLocation) {
        if (provided != null && provided.locate("").isPresent()) {
            return provided;
        }
        if (StringUtils.isBlank(contractLocation)
                || contractLocation.startsWith("http://")
                || contractLocation.startsWith("https://")) {
            return provided;
        }
        try {
            Path path = Path.of(contractLocation);
            if (Files.isRegularFile(path)) {
                SpecPositionIndex localIndex = new SpecPositionIndex();
                localIndex.parseSpecs(path);
                return localIndex;
            }
        } catch (IOException | RuntimeException _) {
            // Fall back to default line 1 when spec cannot be indexed.
        }
        return provided;
    }

    private static SarifRegion resolveRegion(SpecPositionIndex index, String path, String method) {
        if (index == null) {
            return new SarifRegion(1, null);
        }
        Optional<SpecPosition> position = locateOperation(index, path, method)
                .or(() -> locatePath(index, path));
        return position
                .map(pos -> new SarifRegion(Math.max(1, pos.line()), pos.column() > 0 ? pos.column() : null))
                .orElseGet(() -> new SarifRegion(1, null));
    }

    private static Optional<SpecPosition> locateOperation(SpecPositionIndex index, String path, String method) {
        if ("N/A".equals(method)) {
            return Optional.empty();
        }
        Deque<String> segments = new ArrayDeque<>(List.of("paths", path, method.toLowerCase(Locale.ROOT)));
        return index.locate(JsonUtils.toPointer(segments));
    }

    private static Optional<SpecPosition> locatePath(SpecPositionIndex index, String path) {
        Deque<String> segments = new ArrayDeque<>(List.of("paths", path));
        return index.locate(JsonUtils.toPointer(segments));
    }

    private record TextSanitizer(ReportingArguments reportingArguments,
                                 List<String> runtimeSecrets,
                                 List<Pattern> namedSecretPatterns) {
        private static TextSanitizer from(ReportingArguments reportingArguments) {
            if (reportingArguments == null || reportingArguments.isShowSecrets()) {
                return new TextSanitizer(reportingArguments, List.of(), List.of());
            }
            List<String> secrets = collectRuntimeSecrets(reportingArguments);
            List<Pattern> patterns = collectSensitiveNames(reportingArguments).stream()
                    .map(name -> Pattern.compile("(?i)(\\b" + Pattern.quote(name) + "\\s*[:=]\\s*)([^\\s,;\"'&]+)"))
                    .toList();
            return new TextSanitizer(reportingArguments, secrets, patterns);
        }

        private String sanitize(String raw) {
            if (StringUtils.isBlank(raw)) {
                return "";
            }
            if (reportingArguments != null && reportingArguments.isShowSecrets()) {
                return raw;
            }
            String sanitized = redactRuntimeSecrets(raw);
            sanitized = maskEmbeddedUrls(sanitized);
            sanitized = redactNamedSecrets(sanitized);
            sanitized = AUTH_SCHEME_PATTERN.matcher(sanitized).replaceAll("$1 " + SensitiveDataPolicy.REDACTED);
            if (reportingArguments != null && JsonUtils.isValidJson(sanitized)) {
                sanitized = SensitiveDataPolicy.maskResponseBodyForDisplay(sanitized, reportingArguments);
            }
            return sanitized;
        }

        private String redactRuntimeSecrets(String text) {
            String result = text;
            for (String secret : runtimeSecrets) {
                if (result.contains(secret)) {
                    result = result.replace(secret, SensitiveDataPolicy.REDACTED);
                }
            }
            return result;
        }

        private String redactNamedSecrets(String text) {
            String result = text;
            for (Pattern pattern : namedSecretPatterns) {
                result = pattern.matcher(result).replaceAll(match -> {
                    String value = match.group(2);
                    if (SensitiveDataPolicy.REDACTED.equals(value)
                            || SensitiveDataPolicy.ENV_VAR_PATTERN.matcher(value).find()) {
                        return Matcher.quoteReplacement(match.group(0));
                    }
                    return Matcher.quoteReplacement(match.group(1) + SensitiveDataPolicy.REDACTED);
                });
            }
            return result;
        }

        private String maskEmbeddedUrls(String text) {
            if (reportingArguments == null || !text.contains("://")) {
                return text;
            }
            return URL_PATTERN.matcher(text).replaceAll(match -> {
                String masked = SensitiveDataPolicy.maskUrlForDisplay(match.group(), reportingArguments);
                return Matcher.quoteReplacement(masked);
            });
        }

        private static List<String> collectRuntimeSecrets(ReportingArguments reportingArguments) {
            Set<String> secrets = new LinkedHashSet<>();
            for (ReportingArguments.RuntimeSensitiveField field : reportingArguments.getRuntimeSensitiveFields()) {
                if (field.secretValue() != null && field.secretValue().length() >= 4) {
                    secrets.add(field.secretValue());
                }
            }
            secrets.addAll(reportingArguments.getRuntimeSensitiveValues());
            return List.copyOf(secrets);
        }

        private static Set<String> collectSensitiveNames(ReportingArguments reportingArguments) {
            Set<String> names = new LinkedHashSet<>();
            names.addAll(reportingArguments.getMaskedHeaders());
            names.addAll(reportingArguments.getRuntimeSensitiveHeaders());
            names.addAll(reportingArguments.getRuntimeSensitiveQueryParams());
            names.addAll(reportingArguments.getExplicitQueryMasks());
            names.removeIf(StringUtils::isBlank);
            return names;
        }
    }

    private static final class BuildState {
        final String artifactUri;
        final SpecPositionIndex positionIndex;
        final TextSanitizer sanitizer;
        final FindingIndex findings;
        final Map<String, RuleAccumulator> ruleAccumulators = new TreeMap<>();

        private BuildState(String artifactUri, SpecPositionIndex positionIndex,
                           TextSanitizer sanitizer, FindingIndex findings) {
            this.artifactUri = artifactUri;
            this.positionIndex = positionIndex;
            this.sanitizer = sanitizer;
            this.findings = findings;
        }
    }

    /** The display problem id and the stable comparison unit key of each failing test. */
    private record FindingIndex(Map<String, String> problemIdByTestId, Map<String, OccurrenceKey> unitKeyByTestId) {
        static FindingIndex of(SarifFindings known) {
            return Optional.ofNullable(known).map(findings -> new FindingIndex(indexProblemIds(findings.problems()),
                    indexUnitKeys(findings.unitKeyByTestId()))).orElse(new FindingIndex(Map.of(), Map.of()));
        }

        private static Map<String, String> indexProblemIds(List<Problem> problems) {
            Map<String, String> byTestId = new HashMap<>();
            Optional.ofNullable(problems).orElse(List.of()).stream()
                    .filter(problem -> problem != null && StringUtils.isNotBlank(problem.id()))
                    .forEach(problem -> indexProblem(problem, byTestId));
            return Map.copyOf(byTestId);
        }

        private static void indexProblem(Problem problem, Map<String, String> byTestId) {
            Optional.ofNullable(problem.occurrences()).orElse(List.of()).stream()
                    .flatMap(occurrence -> Optional.ofNullable(occurrence.testIds()).orElse(List.of()).stream())
                    .filter(StringUtils::isNotBlank)
                    .forEach(testId -> {
                        byTestId.putIfAbsent(testId, problem.id());
                        byTestId.putIfAbsent(testId.replace(" ", ""), problem.id());
                    });
        }

        private static Map<String, OccurrenceKey> indexUnitKeys(Map<String, OccurrenceKey> keys) {
            if (keys == null || keys.isEmpty()) {
                return Map.of();
            }
            Map<String, OccurrenceKey> indexed = HashMap.newHashMap(keys.size() * 2);
            keys.forEach((testId, key) -> {
                if (StringUtils.isNotBlank(testId) && key != null) {
                    indexed.putIfAbsent(testId, key);
                    indexed.putIfAbsent(testId.replace(" ", ""), key);
                }
            });
            return Map.copyOf(indexed);
        }
    }

    private static final class RuleAccumulator {
        private final String ruleId;
        private final Set<String> tags = new LinkedHashSet<>();
        private String representativeReason = "";
        private double maxSeverity = SEVERITY_LOW;

        private RuleAccumulator(String ruleId) {
            this.ruleId = ruleId;
            this.tags.add("api-testing");
        }

        private void accumulate(CatsTestCaseSummary summary, String sanitizedReason, Set<FaultCategoryId> wfcFaults) {
            if (representativeReason.isEmpty() && StringUtils.isNotBlank(sanitizedReason)) {
                representativeReason = sanitizedReason;
            }
            if (summary.getFuzzer() != null && summary.getFuzzer().endsWith("Linter")) {
                tags.add("contract-lint");
            }
            FindingEvidence evidence = FindingEvidence.from(summary);
            SecurityFindingType.fromReason(evidence.reason())
                    .or(() -> SecurityFindingClassifier.fromFuzzer(evidence))
                    .ifPresent(_ -> {
                        tags.add("security");
                        tags.add("owasp");
                    });
            for (FaultCategoryId fault : wfcFaults) {
                if (StringUtils.isNotBlank(fault.getId())) {
                    tags.add(fault.getId());
                }
                if (fault.getCode() >= 300 && fault.getCode() < 400) {
                    tags.add("security");
                }
            }
            maxSeverity = Math.max(maxSeverity, computeSeverity(summary, wfcFaults));
        }

        private static double computeSeverity(CatsTestCaseSummary summary, Set<FaultCategoryId> wfcFaults) {
            FindingEvidence evidence = FindingEvidence.from(summary);
            return SecurityFindingType.fromReason(evidence.reason())
                    .or(() -> SecurityFindingClassifier.fromFuzzer(evidence))
                    .map(type -> severityForSecurityFinding(type, summary))
                    .orElseGet(() -> severityForNonSecurityFinding(summary, wfcFaults));
        }

        private static double severityForSecurityFinding(SecurityFindingType securityType, CatsTestCaseSummary summary) {
            boolean confirmedHigh = securityType.isHighSeverity()
                    && summary.getError()
                    && summary.getConfidence() != FindingConfidence.TENTATIVE;
            return confirmedHigh ? SEVERITY_CRITICAL : SEVERITY_HIGH;
        }

        private static double severityForNonSecurityFinding(CatsTestCaseSummary summary, Set<FaultCategoryId> wfcFaults) {
            if (summary.is5xxResponse() || hasSecurityWfcCode(wfcFaults)) {
                return SEVERITY_HIGH;
            }
            return summary.getError() ? SEVERITY_MEDIUM : SEVERITY_LOW;
        }

        private static boolean hasSecurityWfcCode(Set<FaultCategoryId> wfcFaults) {
            return wfcFaults.stream().anyMatch(fault -> fault.getCode() >= 300 && fault.getCode() < 400);
        }

        private SarifRule toSarifRule() {
            String description = StringUtils.isBlank(representativeReason)
                    ? ruleId
                    : ruleId + " - " + representativeReason;
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("tags", List.copyOf(tags));
            properties.put("security-severity", String.format(Locale.ROOT, "%.1f", maxSeverity));
            return new SarifRule(ruleId, new SarifMessage(description), Collections.unmodifiableMap(properties));
        }
    }
}
