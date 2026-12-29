package com.endava.cats.fuzzer.special;

import com.endava.cats.annotations.SpecialFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.CatsExecutionLimitReachedException;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.fuzzer.special.mutators.api.BodyMutator;
import com.endava.cats.fuzzer.special.mutators.api.CustomMutator;
import com.endava.cats.fuzzer.special.mutators.api.CustomMutatorConfig;
import com.endava.cats.fuzzer.special.mutators.api.CustomMutatorKeywords;
import com.endava.cats.fuzzer.special.mutators.api.HeadersMutator;
import com.endava.cats.fuzzer.special.mutators.api.Mutator;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.RequestTargetResolver;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Fuzzer intended for continuous fuzzing. It will randomly choose fields to fuzz and mutators to apply.
 * The Fuzzer will stop after one of the supplied stopXXX conditions is met: time elapsed, errors occurred or tests executed.
 */
@Singleton
@SpecialFuzzer
public class RandomFuzzer implements Fuzzer {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(RandomFuzzer.class);
    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;
    private final ExecutionStatisticsListener executionStatisticsListener;
    private final MatchArguments matchArguments;
    private final StopArguments stopArguments;
    private final FilesArguments filesArguments;
    private final Instance<Mutator> mutators;
    private final ContinuousFuzzingScheduler continuousFuzzingScheduler;
    private boolean reportServerErrorsWhenUnmatched;
    private boolean capPerOperationSlice;
    private boolean continuousMode;

    public RandomFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener,
                        ExecutionStatisticsListener executionStatisticsListener,
                        MatchArguments matchArguments, Instance<Mutator> mutators,
                        StopArguments stopArguments, FilesArguments filesArguments) {
        this(simpleExecutor, testCaseListener, executionStatisticsListener, matchArguments, mutators,
                stopArguments, filesArguments, new ContinuousFuzzingScheduler(executionStatisticsListener));
    }

    @Inject
    public RandomFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener,
                        ExecutionStatisticsListener executionStatisticsListener,
                        MatchArguments matchArguments, Instance<Mutator> mutators,
                        StopArguments stopArguments, FilesArguments filesArguments,
                        ContinuousFuzzingScheduler continuousFuzzingScheduler) {
        this.simpleExecutor = simpleExecutor;
        this.testCaseListener = testCaseListener;
        this.executionStatisticsListener = executionStatisticsListener;
        this.matchArguments = matchArguments;
        this.mutators = mutators;
        this.stopArguments = stopArguments;
        this.filesArguments = filesArguments;
        this.continuousFuzzingScheduler = continuousFuzzingScheduler;
    }

    /**
     * Configures whether multiple operations are in scope for the current run, enabling the per-operation
     * iteration slice during time-bounded execution so a single operation does not consume the entire budget.
     *
     * @param multipleOperationsInScope true when more than one operation is being fuzzed
     */
    public void setMultipleOperationsInScope(boolean multipleOperationsInScope) {
        this.capPerOperationSlice = multipleOperationsInScope;
    }

    /**
     * Runs {@link #fuzz(FuzzingData)} while treating HTTP 5XX responses as errors when no explicit
     * {@code --matchXXX} criteria were configured on the CLI.
     *
     * @param data the fuzzing context
     */
    public void fuzzContinuous(FuzzingData data) {
        boolean previousReport = this.reportServerErrorsWhenUnmatched;
        boolean previousCap = this.capPerOperationSlice;
        boolean previousContinuous = this.continuousMode;
        this.reportServerErrorsWhenUnmatched = true;
        this.capPerOperationSlice = true;
        this.continuousMode = true;
        continuousFuzzingScheduler.beginRound(data);
        try {
            fuzz(data);
        } finally {
            continuousFuzzingScheduler.endRound(data);
            this.reportServerErrorsWhenUnmatched = previousReport;
            this.capPerOperationSlice = previousCap;
            this.continuousMode = previousContinuous;
        }
    }

    @Override
    public void fuzz(FuzzingData data) {
        List<Mutator> mutatorsToRun = this.getMutators();
        if (mutatorsToRun.isEmpty()) {
            logger.error("No Mutators to run! Enable debug for more details.");
            return;
        }
        long startTime = System.currentTimeMillis();
        boolean capPerOperation = this.capPerOperationSlice &&
                stopArguments.getStopAfterTimeInSec() > 0 && stopArguments.getStopAfterMutations() <= 0;
        int sliceLimit = continuousMode ? continuousFuzzingScheduler.sliceSizeFor(data) : ContinuousFuzzingScheduler.DEFAULT_SLICE_SIZE;

        if (JsonUtils.isEmptyPayload(data.getPayload()) || !hasMutableFields(data)) {
            handleEmptyOrFieldlessOperation(data, mutatorsToRun, startTime, capPerOperation, sliceLimit);
            return;
        }
        fuzzPayloadLoop(data, data.getAllFieldsByHttpMethod(), mutatorsToRun, startTime, capPerOperation, sliceLimit);
    }

    private static boolean hasMutableFields(FuzzingData data) {
        Set<String> allCatsFields = data.getAllFieldsByHttpMethod();
        return allCatsFields != null && allCatsFields.stream().anyMatch(field -> JsonUtils.isFieldInJson(data.getPayload(), field));
    }

    private void handleEmptyOrFieldlessOperation(FuzzingData data, List<Mutator> mutatorsToRun,
                                                 long startTime, boolean capPerOperation, int sliceLimit) {
        if (continuousMode) {
            fuzzEmptyPayloadContinuously(data, mutatorsToRun, startTime, capPerOperation, sliceLimit);
            return;
        }
        if (JsonUtils.isEmptyPayload(data.getPayload())) {
            logger.error("Skipping fuzzer as payload is empty");
        } else {
            logger.debug("No mutable fields found in the request payload");
        }
    }

    private void fuzzPayloadLoop(FuzzingData data, Set<String> allCatsFields, List<Mutator> mutatorsToRun,
                                 long startTime, boolean capPerOperation, int sliceLimit) {
        boolean shouldStop = false;
        int iterationsForOperation = 0;
        testCaseListener.updateUnknownProgress(data);

        while (!shouldStop) {
            String basePayload = continuousMode ? continuousFuzzingScheduler.selectSeed(data) : data.getPayload();
            String targetField = selectPresentField(basePayload, allCatsFields, data.getPayload());
            if (targetField == null) {
                return;
            }
            Mutator selectedRandomMutator = CatsUtil.selectRandom(mutatorsToRun);
            logger.debug("Selected mutator [{}]", selectedRandomMutator.getClass().getSimpleName());

            Set<String> mutatedFields = new LinkedHashSet<>();
            mutatedFields.add(targetField);
            String effectiveBase = JsonUtils.isFieldInJson(basePayload, targetField) ? basePayload : data.getPayload();
            String mutatedPayload = applyMutations(effectiveBase, data, targetField, selectedRandomMutator,
                    mutatorsToRun, mutatedFields);
            Collection<CatsHeader> mutatedHeaders = applyHeaderMutations(
                    data.getHeaders(), selectedRandomMutator, mutatorsToRun);

            executeIteration(data, mutatedPayload, mutatedHeaders, null,
                    getMutationTargets(data, mutatedFields, mutatedPayload, mutatedHeaders, null),
                    "Send a random payload mutating field [%s] with [%s] mutator".formatted(targetField, selectedRandomMutator.description()));

            testCaseListener.updateUnknownProgress(data);
            iterationsForOperation++;
            shouldStop = shouldStopExecution(startTime, capPerOperation, iterationsForOperation, sliceLimit);
        }
    }

    private void fuzzEmptyPayloadContinuously(FuzzingData data, List<Mutator> mutatorsToRun,
                                              long startTime, boolean capPerOperation, int sliceLimit) {
        List<Mutator> headerMutators = mutatorsToRun.stream().filter(HeadersMutator.class::isInstance).toList();
        boolean shouldStop = false;
        int iterations = 0;
        testCaseListener.updateUnknownProgress(data);

        while (!shouldStop) {
            Mutator headerMutator = headerMutators.isEmpty() ? null : CatsUtil.selectRandom(headerMutators);
            Collection<CatsHeader> safeHeaders = data.getHeaders() == null ? Set.of() : data.getHeaders();
            Collection<CatsHeader> mutatedHeaders = headerMutator == null ? safeHeaders : headerMutator.mutate(safeHeaders);
            String rawTarget = CatsRandom.instance().nextBoolean() || headerMutator == null
                    ? RawRequestTargetMutator.mutate(data)
                    : null;
            String scenario = rawTarget != null
                    ? "Send a continuous raw request-target and header mutation"
                    : "Send a continuous header mutation with [%s] mutator".formatted(headerMutator.description());

            executeIteration(data, data.getPayload(), mutatedHeaders, rawTarget,
                    getMutationTargets(data, Set.of(), data.getPayload(), mutatedHeaders, rawTarget), scenario);

            testCaseListener.updateUnknownProgress(data);
            iterations++;
            shouldStop = shouldStopExecution(startTime, capPerOperation, iterations, sliceLimit);
        }
    }

    private void executeIteration(FuzzingData data, String payload, Collection<CatsHeader> headers,
                                  String rawRequestTarget, List<RequestTarget> targets, String scenario) {
        simpleExecutor.execute(
                SimpleExecutorContext.builder()
                        .fuzzer(this)
                        .fuzzingData(data)
                        .logger(logger)
                        .payload(payload)
                        .headers(headers)
                        .rawRequestTarget(rawRequestTarget)
                        .mutationTargets(targets)
                        .scenario(scenario)
                        .expectedSpecificResponseCode("a response that doesn't match given --matchXXX arguments")
                        .responseProcessor((response, fuzzingData) -> processContinuousResponse(response, fuzzingData, payload))
                        .build());
    }

    private void processContinuousResponse(CatsResponse response, FuzzingData fuzzingData, String sentPayload) {
        if (continuousMode) {
            continuousFuzzingScheduler.observe(fuzzingData, sentPayload, response);
        }
        processResponse(response, fuzzingData);
    }

    private String selectPresentField(String seedPayload, Set<String> allCatsFields, String fallbackPayload) {
        for (int attempt = 0; attempt < 16; attempt++) {
            String candidate = CatsUtil.selectRandom(allCatsFields);
            logger.debug("Selected field to be mutated: [{}]", candidate);
            if (JsonUtils.isFieldInJson(seedPayload, candidate) || JsonUtils.isFieldInJson(fallbackPayload, candidate)) {
                return candidate;
            }
            logger.debug("Field not in this payload, selecting another one...");
        }
        return allCatsFields.stream()
                .sorted()
                .filter(field -> JsonUtils.isFieldInJson(seedPayload, field) || JsonUtils.isFieldInJson(fallbackPayload, field))
                .findFirst()
                .orElse(null);
    }

    private String applyMutations(String basePayload, FuzzingData data, String targetField, Mutator primaryMutator,
                                  List<Mutator> mutatorsToRun, Set<String> mutatedFields) {
        String mutatedPayload = safeMutate(primaryMutator, basePayload, targetField, data);
        if (Objects.equals(basePayload, mutatedPayload) && primaryMutator instanceof HeadersMutator) {
            mutatedPayload = applyPairedBodyMutation(basePayload, targetField, data, mutatorsToRun);
        }
        mutatedPayload = applyChainedSameFieldMutation(mutatedPayload, targetField, data, mutatorsToRun);
        Set<String> allCatsFields = data.getAllFieldsByHttpMethod();
        if (allCatsFields == null || allCatsFields.size() <= 1 || !CatsRandom.instance().nextBoolean()) {
            return mutatedPayload;
        }
        return applyMultiFieldMutations(mutatedPayload, data, mutatorsToRun, mutatedFields);
    }

    private static String applyMultiFieldMutations(String startingPayload, FuzzingData data,
                                                   List<Mutator> mutatorsToRun, Set<String> mutatedFields) {
        Set<String> allCatsFields = data.getAllFieldsByHttpMethod();
        String mutatedPayload = startingPayload;
        int extraMutations = 1 + CatsRandom.instance().nextInt(Math.min(3, allCatsFields.size() - 1));
        for (int i = 0; i < extraMutations && JsonUtils.isValidJson(mutatedPayload); i++) {
            String extraField = CatsUtil.selectRandom(allCatsFields);
            if (JsonUtils.isFieldInJson(mutatedPayload, extraField)) {
                Mutator extraMutator = CatsUtil.selectRandom(mutatorsToRun);
                String nextPayload = safeMutate(extraMutator, mutatedPayload, extraField, data);
                if (!Objects.equals(mutatedPayload, nextPayload)) {
                    mutatedFields.add(extraField);
                }
                mutatedPayload = nextPayload;
            }
        }
        return mutatedPayload;
    }

    private static String applyChainedSameFieldMutation(String currentPayload, String targetField,
                                                        FuzzingData data, List<Mutator> mutatorsToRun) {
        if (!JsonUtils.isValidJson(currentPayload)
                || !JsonUtils.isFieldInJson(currentPayload, targetField)
                || !CatsRandom.instance().nextBoolean()) {
            return currentPayload;
        }
        List<Mutator> composable = mutatorsToRun.stream()
                .filter(Mutator::isComposable)
                .toList();
        if (composable.isEmpty()) {
            return currentPayload;
        }
        Mutator chainMutator = composable.get(CatsRandom.instance().nextInt(composable.size()));
        return safeMutate(chainMutator, currentPayload, targetField, data);
    }

    private static String applyPairedBodyMutation(String basePayload, String targetField,
                                                  FuzzingData data, List<Mutator> mutatorsToRun) {
        List<Mutator> bodyMutators = mutatorsToRun.stream()
                .filter(BodyMutator.class::isInstance)
                .toList();
        if (bodyMutators.isEmpty() || !CatsRandom.instance().nextBoolean()) {
            return basePayload;
        }
        return safeMutate(bodyMutators.get(CatsRandom.instance().nextInt(bodyMutators.size())),
                basePayload, targetField, data);
    }

    private static String safeMutate(Mutator mutator, String payload, String field, FuzzingData data) {
        try {
            return mutator.mutate(payload, field, data);
        } catch (CatsExecutionCancelledException | CatsExecutionLimitReachedException e) {
            throw e;
        } catch (RuntimeException _) {
            return payload;
        }
    }

    private static Collection<CatsHeader> applyHeaderMutations(Collection<CatsHeader> baseHeaders,
                                                               Mutator primaryMutator,
                                                               List<Mutator> mutatorsToRun) {
        Collection<CatsHeader> safeHeaders = baseHeaders == null ? Set.of() : baseHeaders;
        Collection<CatsHeader> mutated = primaryMutator.mutate(safeHeaders);
        if (!(primaryMutator instanceof BodyMutator) || !CatsRandom.instance().nextBoolean()) {
            return mutated;
        }
        List<Mutator> headerMutators = mutatorsToRun.stream()
                .filter(HeadersMutator.class::isInstance)
                .toList();
        if (headerMutators.isEmpty()) {
            return mutated;
        }
        return headerMutators.get(CatsRandom.instance().nextInt(headerMutators.size())).mutate(mutated);
    }

    private boolean shouldStopExecution(long startTime, boolean capPerOperation, int iterationsForOperation, int sliceLimit) {
        return stopArguments.shouldStop(executionStatisticsListener.getErrors(), testCaseListener.getCurrentTestCaseNumber(), startTime)
                || (capPerOperation && iterationsForOperation >= sliceLimit);
    }

    private List<RequestTarget> getMutationTargets(FuzzingData data, Set<String> mutatedFields, String mutatedPayload,
                                                     Collection<CatsHeader> mutatedHeaders, String rawRequestTarget) {
        List<RequestTarget> targets = new ArrayList<>();
        Collection<CatsHeader> originalHeaders = data.getHeaders() == null ? List.of() : data.getHeaders();
        if (!Objects.equals(data.getPayload(), mutatedPayload)) {
            for (String mutatedField : mutatedFields) {
                targets.addAll(RequestTargetResolver.resolvePayloadField(data, mutatedField));
            }
        }
        Collection<CatsHeader> finalMutatedHeaders = mutatedHeaders == null ? List.of() : mutatedHeaders;
        finalMutatedHeaders.stream()
                .filter(mutated -> originalHeaders.stream().noneMatch(original ->
                        original.getName().equalsIgnoreCase(mutated.getName()) &&
                                Objects.equals(original.getValue(), mutated.getValue())))
                .map(header -> RequestTarget.header(header.getName()))
                .forEach(targets::add);
        if (rawRequestTarget != null) {
            targets.add(rawRequestTarget.contains("?") ? RequestTarget.query("rawRequestTarget") : RequestTarget.path("rawRequestTarget"));
        }
        return List.copyOf(targets);
    }

    void processResponse(CatsResponse catsResponse, FuzzingData fuzzingData) {
        if (testCaseListener.reportRateLimitedResponse(logger, fuzzingData, catsResponse)
                || testCaseListener.reportTruncatedResponse(logger, fuzzingData, catsResponse)) {
            return;
        }
        if (matchArguments.isMatchResponse(catsResponse)) {
            testCaseListener.reportResultError(logger, fuzzingData, CatsResultFactory.Reason.RESPONSE_MATCHES_ARGUMENTS.value(), "Response matches" + matchArguments.getMatchString());
        } else if (reportServerErrorsWhenUnmatched && !matchArguments.isAnyMatchArgumentSupplied() &&
                ResponseCodeFamily.is5xxCode(catsResponse.getResponseCode())) {
            testCaseListener.reportResultError(logger, fuzzingData, CatsResultFactory.Reason.UNEXPECTED_RESPONSE_CODE.value(),
                    "Response status code %s indicates a server error".formatted(catsResponse.responseCodeAsString()));
        } else {
            testCaseListener.skipTest(logger, "Skipping test as response does not match given matchers!");
        }
    }

    private List<Mutator> getMutators() {
        if (filesArguments.getMutatorsFolder() == null) {
            return mutators.stream().sorted().toList();
        }

        return this.parseMutators();
    }

    private List<Mutator> parseMutators() {
        List<Mutator> customMutators = new ArrayList<>();

        File mutatorsFolder = filesArguments.getMutatorsFolder();
        File[] customMutatorsFiles = mutatorsFolder.listFiles();

        if (customMutatorsFiles == null) {
            logger.error("Invalid custom Mutators folder {}", filesArguments.getMutatorsFolder().getAbsolutePath());
            return Collections.emptyList();
        }
        Arrays.sort(customMutatorsFiles, Comparator.comparing(File::getName));

        for (File customMutatorFile : Objects.requireNonNull(customMutatorsFiles)) {
            try {
                Map<String, Object> customMutator = parseYamlAsSimpleMap(customMutatorFile.getCanonicalPath());

                CustomMutatorConfig config = this.createConfig(customMutator);
                customMutators.add(new CustomMutator(config));
            } catch (Exception e) {
                logger.warn("There was a problem parsing {}: {}", customMutatorFile.getAbsolutePath(), e.toString());
            }
        }

        return List.copyOf(customMutators);
    }

    CustomMutatorConfig createConfig(Map<String, Object> customMutator) throws IOException {
        String name = String.valueOf(
                customMutator.get(
                        CustomMutatorKeywords.NAME.name().toLowerCase(Locale.ROOT)
                )
        );

        CustomMutatorConfig.Type type = CustomMutatorConfig.Type.valueOf(
                String.valueOf(
                        customMutator.get(
                                CustomMutatorKeywords.TYPE.name().toLowerCase(Locale.ROOT)
                        )
                ).toUpperCase(Locale.ROOT)
        );
        Object customMutatorValues = customMutator.get(CustomMutatorKeywords.VALUES.name().toLowerCase(Locale.ROOT));
        List<?> values;

        if (customMutatorValues instanceof List<?> valuesList) {
            logger.debug("Custom fuzzer values from mutator file");
            values = valuesList;
        } else {
            String fileLocation = String.valueOf(customMutatorValues);
            logger.debug("Loading custom fuzzer values from external file {}", fileLocation);
            values = readValueFromFile(fileLocation);
        }

        return new CustomMutatorConfig(name, type, values);
    }

    List<String> readValueFromFile(String fileLocation) throws IOException {
        return Files.readAllLines(Path.of(fileLocation))
                .stream()
                .filter(Predicate.not(String::isBlank))
                .filter(Predicate.not(line -> line.startsWith("#")))
                .toList();
    }

    static Map<String, Object> parseYamlAsSimpleMap(String yaml) throws IOException {
        ObjectMapper mapper = new ObjectMapper(new YAMLFactory());
        try (Reader reader = new InputStreamReader(new FileInputStream(yaml), StandardCharsets.UTF_8)) {
            JsonNode node = mapper.reader().readTree(reader);
            return mapper.convertValue(node, new TypeReference<>() {
            });
        }
    }

    @Override
    public String description() {
        return "continuously fuzz random fields with random values based on registered mutators";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }
}
