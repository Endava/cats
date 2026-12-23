package com.endava.cats.command.triage;

import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.report.BaselineComparisonEngine;
import com.endava.cats.report.BaselineFailureRegistry;
import com.endava.cats.report.ComparisonUnits;
import io.swagger.v3.oas.models.OpenAPI;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds a {@link TriageReport} from a {@code cats-report} folder: it reads the problems persisted in
 * {@code cats-summary-report.json} and classifies each occurrence (one problem on one operation) from its
 * {@code TestN.json} files, after a report-wide observation pass (successful producers, deletes, refData mining,
 * contract drift) and rule synthesis, so results do not depend on the order in which failures are visited.
 */
public final class TriageEngine {
    static final String SUMMARY_FILE = "cats-summary-report.json";

    private final TriageOptions options;

    public TriageEngine(TriageOptions options) {
        this.options = options;
    }

    public TriageReport triage(Path reportFolder, OpenAPI openAPI) throws IOException {
        return triage(reportFolder, openAPI, true);
    }

    TriageReport triage(Path reportFolder, OpenAPI openAPI, boolean allowSelective) throws IOException {
        CatsTestReport summary = readProblems(reportFolder);
        LoadedReport loaded = loadReportEvidence(reportFolder, summary, openAPI, allowSelective);
        annotateBaselineMatches(loaded.tests(), openAPI);
        ReportScan scan = ReportScan.of(loaded, openAPI, options.includeResponseFields(),
                options.componentResponseRefs(), options.declaredComponentSchemas());
        RequestSchemaLookup schemaLookup = new RequestSchemaLookup(openAPI);
        List<ClusterClassifier.Candidate> candidates = analyze(loaded.tests().stream().filter(this::isTriaged).toList(), schemaLookup);
        SynthesizedRules rules = SynthesizedRules.of(candidates, new CorrelationRuleSynthesizer(schemaLookup));
        OccurrenceTriage occurrenceTriage = new OccurrenceTriage(new ClusterClassifier(scan.context(rules, openAPI)), verifier(),
                ComparisonUnits.keysByTestId(summary.getProblems()));
        List<TriageProblem> problems = triageProblems(summary.getProblems(), byTestId(candidates), occurrenceTriage);
        int occurrences = problems.stream().mapToInt(problem -> problem.occurrences().size()).sum();
        return new TriageReport(reportFolder.toString(), summary.getProblemKeyVersion(), loaded.totalTestsScanned(), scan.errorCount(), scan.warningCount(),
                problems.size(), occurrences, noiseReduction(candidates.size(), problems.size()), problems, rules.distinct(),
                CorrelationsYamlRenderer.render(rules.distinct()), scan.refDataMiner().renderYaml(), scan.drift().renderPatch());
    }

    /**
     * Returns {@code true} when {@code --verify} found an occurrence of a server error that is not {@code FIXED}.
     */
    public static boolean hasUnfixedServerCrash(TriageReport report) {
        return report.problems().stream()
                .filter(problem -> problem.kind() == ProblemKind.SERVER_ERROR)
                .flatMap(problem -> problem.occurrences().stream())
                .anyMatch(occurrence -> !LiveClusterVerifier.FIXED.equals(occurrence.verificationStatus()));
    }

    static CatsTestReport readProblems(Path reportFolder) throws IOException {
        if (!Files.isRegularFile(reportFolder.resolve(SUMMARY_FILE))) {
            throw new UnsupportedReportException("%s has no %s; run CATS first".formatted(reportFolder, SUMMARY_FILE));
        }
        return BaselineComparisonEngine.loadReport(reportFolder);
    }

    static List<TriageTestCase> loadTestCases(Path folder) throws IOException {
        return TestEvidenceLoader.loadAll(folder);
    }

    private static LoadedReport loadReportEvidence(Path reportFolder, CatsTestReport summary, OpenAPI openAPI, boolean allowSelective) throws IOException {
        Map<Integer, Path> diskFiles = TestEvidenceLoader.indexTestFiles(reportFolder);
        List<CatsTestCaseSummary> summaries = Optional.ofNullable(summary.getTestCases()).orElse(List.of());
        if (!allowSelective || openAPI != null || summaries.isEmpty()) {
            return loadAllEvidence(summary, diskFiles);
        }
        return indexSummariesByNumber(summaries)
                .map(byNumber -> loadSelectiveEvidence(summary, diskFiles, byNumber))
                .orElseGet(() -> loadAllEvidence(summary, diskFiles));
    }

    private static LoadedReport loadAllEvidence(CatsTestReport summary, Map<Integer, Path> diskFiles) {
        List<TriageTestCase> tests = TestEvidenceLoader.loadFiles(diskFiles.values());
        ReportCompleteness.validate(summary, tests);
        return new LoadedReport(tests, Map.of(), diskFiles);
    }

    private static LoadedReport loadSelectiveEvidence(CatsTestReport summary, Map<Integer, Path> diskFiles,
                                                       Map<Integer, CatsTestCaseSummary> byNumber) {
        Set<String> problemTestIds = problemReferencedIds(summary);
        List<Path> toLoad = new ArrayList<>();
        Map<Integer, CatsTestCaseSummary> skippedPassing = new TreeMap<>();
        Set<String> verifiedPassingIds = new LinkedHashSet<>();

        diskFiles.forEach((number, path) -> {
            CatsTestCaseSummary entry = byNumber.get(number);
            if (entry == null || mustLoadUpfront(entry, problemTestIds)) {
                toLoad.add(path);
            } else if (TestEvidenceLoader.isNonEmptyRegularFile(path)) {
                skippedPassing.put(number, entry);
                verifiedPassingIds.add(entry.getId());
            } else {
                toLoad.add(path);
            }
        });

        List<TriageTestCase> loaded = TestEvidenceLoader.loadFiles(toLoad);
        ReportCompleteness.validate(summary, loaded, verifiedPassingIds);
        return new LoadedReport(loaded, skippedPassing, diskFiles);
    }

    private static Optional<Map<Integer, CatsTestCaseSummary>> indexSummariesByNumber(List<CatsTestCaseSummary> summaries) {
        Map<Integer, CatsTestCaseSummary> byNumber = new LinkedHashMap<>();
        for (CatsTestCaseSummary entry : summaries) {
            if (entry == null) {
                return Optional.empty();
            }
            Optional<Integer> number = TestEvidenceLoader.parseTestIdNumber(entry.getId());
            if (number.isEmpty() || byNumber.putIfAbsent(number.get(), entry) != null) {
                return Optional.empty();
            }
        }
        return Optional.of(byNumber);
    }

    private static Set<String> problemReferencedIds(CatsTestReport summary) {
        return summary.getProblems().stream()
                .flatMap(problem -> problem.occurrences().stream())
                .flatMap(occurrence -> occurrence.testIds().stream())
                .collect(Collectors.toSet());
    }

    private static boolean successfulForReuse(CatsTestCaseSummary summary) {
        return ResponseCodeFamily.is2xxCode(summary.effectiveWireHttpResponseCode())
                && ResponseCodeFamily.is2xxCode(summary.getHttpResponseCode());
    }

    private static boolean mustLoadUpfront(CatsTestCaseSummary entry, Set<String> problemTestIds) {
        if (entry.getHttpResponseCode() <= 0 || StringUtils.isAnyBlank(entry.getPath(), entry.getHttpMethod(), entry.getResult())) {
            return true;
        }
        if (entry.getError() || entry.getWarning() || problemTestIds.contains(entry.getId())) {
            return true;
        }
        if (BaselineFailureRegistry.isSeedFuzzer(entry.getFuzzer())) {
            return true;
        }
        if (successfulForReuse(entry) && "delete".equalsIgnoreCase(entry.getHttpMethod())) {
            return true;
        }
        return Strings.CI.contains(entry.getResultReason(), "undocumented")
                || Strings.CI.contains(entry.getResultDetails(), "undocumented");
    }

    // One pass in execution order, like the run: a fuzzed test that ran before a seed failure is not attributed to it.
    private static void annotateBaselineMatches(List<TriageTestCase> tests, OpenAPI openAPI) {
        BaselineFailureRegistry registry = new BaselineFailureRegistry();
        tests.stream()
                .map(TriageTestCase::testCase)
                .filter(testCase -> BaselineFailureRegistry.isSeedTestCase(testCase) || !testCase.hasSameErrorAsBaseline())
                .forEach(testCase -> registry.recordOrAnnotate(testCase, openAPI));
    }

    private boolean isTriaged(TriageTestCase testCase) {
        return testCase.isError() || (options.includeWarnings() && testCase.isWarning());
    }

    private static List<ClusterClassifier.Candidate> analyze(List<TriageTestCase> failing, RequestSchemaLookup schemaLookup) {
        FailureAnalyzer analyzer = new FailureAnalyzer(schemaLookup);
        return failing.stream()
                .map(test -> new ClusterClassifier.Candidate(test, ErrorMessage.of(test), analyzer.analyze(test)))
                .toList();
    }

    private static Map<String, ClusterClassifier.Candidate> byTestId(List<ClusterClassifier.Candidate> candidates) {
        return candidates.stream().filter(candidate -> candidate.testCase().testCase().getTestId() != null)
                .collect(Collectors.toMap(candidate -> candidate.testCase().testCase().getTestId(), Function.identity(), (left, _) -> left));
    }

    private static List<TriageProblem> triageProblems(List<Problem> problems, Map<String, ClusterClassifier.Candidate> candidates,
                                                      OccurrenceTriage occurrenceTriage) {
        return problems.stream()
                .map(problem -> triageProblem(problem, candidates, occurrenceTriage))
                .flatMap(Optional::stream)
                .toList();
    }

    private static Optional<TriageProblem> triageProblem(Problem problem, Map<String, ClusterClassifier.Candidate> candidates,
                                                         OccurrenceTriage occurrenceTriage) {
        List<TriageOccurrence> occurrences = problem.occurrences().stream()
                .map(occurrence -> occurrenceTriage.triage(occurrence, triaged(occurrence, candidates)))
                .flatMap(Optional::stream)
                .toList();
        if (occurrences.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new TriageProblem(problem.id(), problem.kind(), problem.title(), problem.level(), triagedReasons(problem, candidates),
                occurrences.stream().mapToInt(TriageOccurrence::testCount).sum(), problem.errorTemplateId(), problem.errorTemplate(), occurrences));
    }

    private static List<ClusterClassifier.Candidate> triaged(Problem.Occurrence occurrence, Map<String, ClusterClassifier.Candidate> candidates) {
        return occurrence.testIds().stream().map(candidates::get).filter(Objects::nonNull).toList();
    }

    // Warning tests left out by --includeWarnings must not contribute their reasons; the problem's order is kept.
    private static List<String> triagedReasons(Problem problem, Map<String, ClusterClassifier.Candidate> candidates) {
        Set<String> reasons = problem.occurrences().stream().flatMap(occurrence -> triaged(occurrence, candidates).stream())
                .map(candidate -> StringUtils.defaultString(candidate.testCase().testCase().getResultReason())).collect(Collectors.toSet());
        return Optional.ofNullable(problem.reasons()).orElse(List.of()).stream().filter(reasons::contains).toList();
    }

    private Optional<LiveClusterVerifier> verifier() {
        return options.verify()
                ? Optional.of(new LiveClusterVerifier(options.serverUrl(), options.headers(), options.environment(),
                        options.responseStatusMapping()))
                : Optional.empty();
    }

    private static double noiseReduction(int triagedCount, int problemCount) {
        if (triagedCount == 0 || problemCount == 0) {
            return 0.0;
        }
        double percent = Math.max(0.0, 100.0 * (triagedCount - problemCount) / triagedCount);
        return Math.round(percent * 10.0) / 10.0;
    }

    /** Evidence loaded upfront paired with verified passing summaries that can be materialized lazily if needed. */
    private record LoadedReport(List<TriageTestCase> tests, Map<Integer, CatsTestCaseSummary> skippedPassing,
                                Map<Integer, Path> diskFiles) {
        int totalTestsScanned() {
            return tests.size() + skippedPassing.size();
        }
    }

    /**
     * Deduplicated synthesized rules plus the rule (if any) associated with each failing test.
     */
    private record SynthesizedRules(List<SynthesizedCorrelationRule> distinct, Map<Integer, SynthesizedCorrelationRule> byTestNumber) {
        static SynthesizedRules of(List<ClusterClassifier.Candidate> candidates, CorrelationRuleSynthesizer synthesizer) {
            Map<String, SynthesizedCorrelationRule> distinctRules = new LinkedHashMap<>();
            Map<Integer, SynthesizedCorrelationRule> byTest = new LinkedHashMap<>();
            candidates.forEach(candidate -> candidate.analysis()
                    .flatMap(analysis -> synthesizer.synthesize(candidate.testCase(), analysis))
                    .map(rule -> distinctRules.computeIfAbsent(ruleKey(rule), _ -> rule))
                    .ifPresent(rule -> byTest.put(candidate.testCase().number(), rule)));
            return new SynthesizedRules(List.copyOf(distinctRules.values()), Map.copyOf(byTest));
        }

        Set<String> paths() {
            return distinct.stream().map(SynthesizedCorrelationRule::path).collect(Collectors.toCollection(LinkedHashSet::new));
        }

        private static String ruleKey(SynthesizedCorrelationRule rule) {
            return String.join("|", rule.path(), Objects.requireNonNullElse(rule.when(), ""), rule.action(), rule.targetField());
        }
    }

    /**
     * Report-wide observations collected over all tests (successes included).
     */
    private record ReportScan(Set<String> pathsWithSuccessfulPost, Map<String, Integer> firstDeleteTestByPath,
                              RefDataMiner refDataMiner, ContractDriftDetector drift, int errorCount, int warningCount) {

        static ReportScan of(LoadedReport loaded, OpenAPI openAPI, boolean includeResponseFields,
                             Map<String, String> componentResponseRefs, Set<String> declaredComponentSchemas) {
            Set<String> successfulPosts = new LinkedHashSet<>();
            Map<String, Integer> firstDeletes = new LinkedHashMap<>();
            RefDataMiner miner = new RefDataMiner(knownPaths(loaded, openAPI));
            ContractDriftDetector drift = new ContractDriftDetector(
                    openAPI, includeResponseFields, componentResponseRefs, declaredComponentSchemas);
            loaded.tests().forEach(test -> recordProducerAndDelete(test, successfulPosts, firstDeletes));
            loaded.skippedPassing().values().forEach(summary -> recordSkippedProducer(summary, successfulPosts));
            observeRefData(loaded, miner);
            loaded.tests().forEach(drift::observe);
            int errors = (int) loaded.tests().stream().filter(TriageTestCase::isError).count();
            int warnings = (int) loaded.tests().stream().filter(TriageTestCase::isWarning).count();
            return new ReportScan(successfulPosts, firstDeletes, miner, drift, errors, warnings);
        }

        private static void observeRefData(LoadedReport loaded, RefDataMiner miner) {
            if (loaded.skippedPassing().isEmpty()) {
                loaded.tests().forEach(miner::observe);
                return;
            }
            Map<Integer, TriageTestCase> loadedByNumber = loaded.tests().stream()
                    .collect(Collectors.toMap(TriageTestCase::number, Function.identity(), (left, _) -> left, TreeMap::new));
            TreeMap<Integer, Object> ordered = new TreeMap<>(loadedByNumber);
            ordered.putAll(loaded.skippedPassing());
            ordered.forEach((number, item) -> observeOrderedRefData(number, item, loaded.diskFiles(), miner));
        }

        private static void observeOrderedRefData(int number, Object item, Map<Integer, Path> diskFiles, RefDataMiner miner) {
            if (item instanceof TriageTestCase test) {
                miner.observe(test);
                return;
            }
            CatsTestCaseSummary summary = (CatsTestCaseSummary) item;
            if (!needsRefDataSample(summary, miner)) {
                return;
            }
            TriageTestCase materialized = TestEvidenceLoader.readNumbered(diskFiles.get(number))
                    .orElseThrow(() -> ReportCompleteness.incompleteReport(List.of(summary.getId())));
            miner.observe(materialized);
        }

        private static boolean needsRefDataSample(CatsTestCaseSummary summary, RefDataMiner miner) {
            if (!successfulForReuse(summary) || expectsOnly4xx(summary)) {
                return false;
            }
            String path = summary.getPath();
            return miner.needsPath(path) || ("post".equalsIgnoreCase(summary.getHttpMethod()) && miner.needsCollectionPost(path));
        }

        private static boolean expectsOnly4xx(CatsTestCaseSummary summary) {
            List<String> expected = summary.getExpectedResponseCodes();
            return expected != null && !expected.isEmpty() && new ExpectedCodes(expected).expectsOnly4xx();
        }

        ClassificationContext context(SynthesizedRules rules, OpenAPI openAPI) {
            return new ClassificationContext(pathsWithSuccessfulPost, firstDeleteTestByPath, refDataMiner.mined(),
                    rules.byTestNumber(), rules.paths(), drift, openAPI);
        }

        private static void recordProducerAndDelete(TriageTestCase test, Set<String> successfulPosts, Map<String, Integer> firstDeletes) {
            if (!test.successfulForReuse()) {
                return;
            }
            if ("POST".equals(test.method())) {
                successfulPosts.add(test.path());
            } else if ("DELETE".equals(test.method())) {
                firstDeletes.putIfAbsent(test.path(), test.number());
            }
        }

        private static void recordSkippedProducer(CatsTestCaseSummary summary, Set<String> successfulPosts) {
            if (successfulForReuse(summary) && "post".equalsIgnoreCase(summary.getHttpMethod())) {
                successfulPosts.add(summary.getPath());
            }
        }

        private static Set<String> knownPaths(LoadedReport loaded, OpenAPI openAPI) {
            Set<String> paths = loaded.tests().stream().map(TriageTestCase::path).collect(Collectors.toCollection(LinkedHashSet::new));
            loaded.skippedPassing().values().stream().map(CatsTestCaseSummary::getPath).filter(StringUtils::isNotBlank).forEach(paths::add);
            Optional.ofNullable(openAPI).map(OpenAPI::getPaths).ifPresent(contractPaths -> paths.addAll(contractPaths.keySet()));
            return paths;
        }
    }
}
