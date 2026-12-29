package com.endava.cats.fuzzer.special;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.fuzzer.special.mutators.api.BodyMutator;
import com.endava.cats.fuzzer.special.mutators.api.CrossLayerMutator;
import com.endava.cats.fuzzer.special.mutators.api.HeadersMutator;
import com.endava.cats.fuzzer.special.mutators.api.Mutator;
import com.endava.cats.fuzzer.special.mutators.impl.DuplicateJsonFieldKeyMutator;
import com.endava.cats.fuzzer.special.mutators.impl.LocaleAndCaseExpansionCrossMutator;
import com.endava.cats.fuzzer.special.mutators.impl.RandomBoundaryNumbersMutator;
import com.endava.cats.fuzzer.special.mutators.impl.RandomContainerWrappingAndGadgetMutator;
import com.endava.cats.fuzzer.special.mutators.impl.RandomInjectionAndFormatCrashMutator;
import com.endava.cats.fuzzer.special.mutators.impl.RandomMinValuesMutator;
import com.endava.cats.fuzzer.special.mutators.impl.RandomProtocolAndOverrideHeadersMutator;
import com.endava.cats.fuzzer.special.mutators.impl.RandomRawNumericAndLexemeMutator;
import com.endava.cats.fuzzer.special.mutators.impl.RandomTypeConfusionMutator;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

@QuarkusTest
class RandomFuzzerTest {
    private SimpleExecutor simpleExecutor;
    private TestCaseListener testCaseListener;
    private ExecutionStatisticsListener executionStatisticsListener;
    private MatchArguments matchArguments;
    private StopArguments stopArguments;
    private RandomFuzzer randomFuzzer;
    private FilesArguments filesArguments;
    @Inject
    Instance<Mutator> mutators;

    @BeforeEach
    void setup() {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        stopArguments = Mockito.mock(StopArguments.class);
        executionStatisticsListener = Mockito.mock(ExecutionStatisticsListener.class);
        matchArguments = Mockito.mock(MatchArguments.class);
        testCaseListener = Mockito.mock(TestCaseListener.class);
        filesArguments = Mockito.mock(FilesArguments.class);
        CatsRandom.initRandom(0);

        randomFuzzer = new RandomFuzzer(simpleExecutor, testCaseListener,
                executionStatisticsListener,
                matchArguments, mutators,
                stopArguments, filesArguments);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
    }

    @Test
    void shouldNotRunWhenEmptyPayload() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        randomFuzzer.fuzz(data);
        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRunWhenPayloadNotEmpty() {
        Instance<Mutator> bodyMutators = Mockito.mock(Instance.class);
        Mockito.when(bodyMutators.stream()).thenReturn(Stream.of(new BodyMutator() {
            @Override
            public String mutate(String inputJson, String selectedField) {
                return inputJson.replace("value", "mutated");
            }

            @Override
            public String description() {
                return "test body mutation";
            }
        }));
        randomFuzzer = new RandomFuzzer(simpleExecutor, testCaseListener, executionStatisticsListener,
                matchArguments, bodyMutators, stopArguments, filesArguments);
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getPayload()).thenReturn("{\"id\":\"value\"}");
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.GET);
        Mockito.when(data.getPath()).thenReturn("/resources?id=value");
        Mockito.when(data.getQueryParams()).thenReturn(Set.of("id"));
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("id"));
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong())).thenReturn(true);

        randomFuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> context = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(context.capture());
        Assertions.assertThat(context.getValue().getMutationTargets()).containsExactly(RequestTarget.query("id"));
    }

    @Test
    void shouldRunForMultipleTimes() {
        FuzzingData data = mockData();
        randomFuzzer.fuzz(data);
        Mockito.verify(simpleExecutor, Mockito.times(3)).execute(Mockito.any());
    }

    @Test
    void shouldReportError() {
        CatsResponse response = CatsResponse.empty();
        FuzzingData data = FuzzingData.builder().build();
        Mockito.when(matchArguments.isMatchResponse(response)).thenReturn(true);
        Mockito.when(matchArguments.getMatchString()).thenReturn(" test");

        randomFuzzer.processResponse(response, data);

        Mockito.verify(testCaseListener, Mockito.times(1))
                .reportResultError(Mockito.any(), Mockito.eq(data),
                        Mockito.eq("Response matches arguments"), Mockito.eq("Response matches test"));
    }

    @Test
    void shouldReportSkip() {
        CatsResponse response = CatsResponse.empty();
        FuzzingData data = FuzzingData.builder().build();

        randomFuzzer.processResponse(response, data);

        Mockito.verify(testCaseListener, Mockito.times(1))
                .skipTest(Mockito.any(), Mockito.eq("Skipping test as response does not match given matchers!"));
    }

    @Test
    void shouldOverrideMethods() {
        Assertions.assertThat(randomFuzzer.description()).isNotBlank();
        Assertions.assertThat(randomFuzzer).hasToString("RandomFuzzer");
    }

    @Test
    void shouldNotRunAnyTestWhenEmptyMutators() {
        Mockito.when(filesArguments.getMutatorsFolder()).thenReturn(new File("src/tests"));
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getPayload()).thenReturn("{\"id\":\"value\"}");
        randomFuzzer.fuzz(data);
        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldOrderMutatorsTheSameWayRegardlessOfRegistrationOrder() {
        List<Mutator> registered = List.of(new RandomMinValuesMutator(), new DuplicateJsonFieldKeyMutator(), new RandomBoundaryNumbersMutator());
        Instance<Mutator> forward = Mockito.mock(Instance.class);
        Mockito.when(forward.stream()).thenAnswer(_ -> registered.stream());
        Instance<Mutator> backward = Mockito.mock(Instance.class);
        Mockito.when(backward.stream()).thenAnswer(_ -> registered.reversed().stream());

        List<Mutator> fromForward = ReflectionTestUtils.invokeMethod(new RandomFuzzer(simpleExecutor, testCaseListener,
                executionStatisticsListener, matchArguments, forward, stopArguments, filesArguments), "getMutators");
        List<Mutator> fromBackward = ReflectionTestUtils.invokeMethod(new RandomFuzzer(simpleExecutor, testCaseListener,
                executionStatisticsListener, matchArguments, backward, stopArguments, filesArguments), "getMutators");

        Assertions.assertThat(fromForward).containsExactlyElementsOf(fromBackward)
                .extracting(mutator -> mutator.getClass().getSimpleName())
                .containsExactly("DuplicateJsonFieldKeyMutator", "RandomBoundaryNumbersMutator", "RandomMinValuesMutator");
    }

    @Test
    void shouldLoadCustomMutatorsInFileNameOrder() {
        Mockito.when(filesArguments.getMutatorsFolder()).thenReturn(new File("src/test/resources/mutators"));

        List<Mutator> customMutators = ReflectionTestUtils.invokeMethod(randomFuzzer, "getMutators");

        Assertions.assertThat(customMutators).extracting(Mutator::description)
                .containsExactly("xss mutator", "unicode mutator", "xss from file");
    }

    @Test
    void shouldRunCustomMutatorsFromValidFolder() throws Exception {
        Mockito.when(filesArguments.getMutatorsFolder()).thenReturn(new File("src/test/resources/mutators"));
        FuzzingData data = mockData();
        RandomFuzzer randomFuzzerSpy = Mockito.spy(randomFuzzer);
        randomFuzzerSpy.fuzz(data);
        Mockito.verify(simpleExecutor, Mockito.times(3)).execute(Mockito.any());
        Mockito.verify(randomFuzzerSpy, Mockito.times(3)).createConfig(Mockito.any());
        Mockito.verify(randomFuzzerSpy, Mockito.times(1)).readValueFromFile(Mockito.endsWith("dict.txt"));
    }

    @Test
    void shouldApplyNewHighImpactMutatorsAndMultiFieldMutations() {
        RandomBoundaryNumbersMutator boundaryMutator =
                new RandomBoundaryNumbersMutator();
        RandomTypeConfusionMutator typeConfusionMutator =
                new RandomTypeConfusionMutator();
        RandomInjectionAndFormatCrashMutator injectionMutator =
                new RandomInjectionAndFormatCrashMutator();

        String baseJson = "{\"a\":\"one\",\"b\":2,\"c\":\"three\"}";
        for (int i = 0; i < 30; i++) {
            String mutatedB = boundaryMutator.mutate(baseJson, "b");
            Assertions.assertThat(mutatedB)
                    .isNotEqualTo(baseJson)
                    .doesNotContain("\"2147483648\"")
                    .doesNotContain("\"-2147483649\"");
        }
        Assertions.assertThat(boundaryMutator.description()).isNotBlank();
        Assertions.assertThat(typeConfusionMutator.mutate(baseJson, "a")).isNotEqualTo(baseJson);
        Assertions.assertThat(typeConfusionMutator.description()).isNotBlank();
        Assertions.assertThat(injectionMutator.mutate(baseJson, "c")).isNotEqualTo(baseJson);
        Assertions.assertThat(injectionMutator.description()).isNotBlank();

        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getPayload()).thenReturn(baseJson);
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.POST);
        Mockito.when(data.getPath()).thenReturn("/path");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("a", "b", "c"));
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong()))
                .thenReturn(false).thenReturn(true);

        randomFuzzer.fuzz(data);
        Mockito.verify(simpleExecutor, Mockito.times(2)).execute(Mockito.any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldHandleCapPerOperationMissingFieldsTruncatedResponseAndMutatorHeaders() throws Exception {
        CatsResponse truncated = CatsResponse.empty();
        FuzzingData emptyData = FuzzingData.builder().build();
        Mockito.when(testCaseListener.reportTruncatedResponse(Mockito.any(), Mockito.eq(emptyData), Mockito.eq(truncated)))
                .thenReturn(true);
        randomFuzzer.processResponse(truncated, emptyData);
        Mockito.verify(testCaseListener, Mockito.never()).skipTest(Mockito.any(), Mockito.anyString());

        Instance<Mutator> headerAndBodyMutator = Mockito.mock(Instance.class);
        Mockito.when(headerAndBodyMutator.stream()).thenAnswer(_ -> Stream.of(new Mutator() {
            @Override
            public String mutate(String inputJson, String selectedField) {
                return inputJson;
            }

            @Override
            public Collection<CatsHeader> mutate(Collection<CatsHeader> headers) {
                return List.of(
                        CatsHeader.from("X-Same", "1", false, null),
                        CatsHeader.from("X-Mutated", "2", false, null));
            }

            @Override
            public String description() {
                return "header mutator";
            }
        }));
        Mockito.when(stopArguments.getStopAfterTimeInSec()).thenReturn(60L);
        Mockito.when(stopArguments.getStopAfterMutations()).thenReturn(0L);
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong())).thenReturn(false);

        RandomFuzzer cappedFuzzer = new RandomFuzzer(simpleExecutor, testCaseListener, executionStatisticsListener,
                matchArguments, headerAndBodyMutator, stopArguments, filesArguments);
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getPayload()).thenReturn("{\"id\":\"value\"}");
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.POST);
        Mockito.when(data.getPath()).thenReturn("/path");
        Mockito.when(data.getHeaders()).thenReturn(Set.of(CatsHeader.from("X-Same", "1", false, null)));
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("missingField", "id"));

        cappedFuzzer.fuzzContinuous(data);
        Mockito.verify(simpleExecutor, Mockito.times(25)).execute(Mockito.any());

        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            ctx.getResponseProcessor().accept(CatsResponse.builder().responseCode(500).build(), data);
            return null;
        }).when(simpleExecutor).execute(Mockito.any());
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong()))
                .thenReturn(false).thenReturn(true);
        cappedFuzzer.fuzzContinuous(data);
        Mockito.verify(testCaseListener, Mockito.times(2)).reportResultError(Mockito.any(), Mockito.eq(data),
                Mockito.anyString(), Mockito.contains("500"));

        Path tempDir = Files.createTempDirectory("bad-mutators");
        Path badFile = tempDir.resolve("bad.yml");
        Files.writeString(badFile, "name: test\ntype: INVALID_TYPE\nvalues: [1]\n");
        Mockito.when(filesArguments.getMutatorsFolder()).thenReturn(tempDir.toFile());
        cappedFuzzer.fuzz(data);
        Files.deleteIfExists(badFile);
        Files.deleteIfExists(tempDir);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldPairBodyHeaderCrossLayerAndComposableMutatorsAcrossIterations() {
        CatsRandom.initRandom(0);
        BodyMutator bodyMutator = new RandomBoundaryNumbersMutator();
        HeadersMutator headersMutator = new RandomProtocolAndOverrideHeadersMutator();
        CrossLayerMutator crossLayerMutator = new LocaleAndCaseExpansionCrossMutator();
        BodyMutator containerMutator = new RandomContainerWrappingAndGadgetMutator();
        BodyMutator duplicateKeyMutator = new DuplicateJsonFieldKeyMutator();
        Instance<Mutator> combinedMutators = Mockito.mock(Instance.class);
        Mockito.when(combinedMutators.stream()).thenAnswer(_ -> Stream.of(
                bodyMutator, headersMutator, crossLayerMutator, containerMutator, duplicateKeyMutator));
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong()))
                .thenReturn(false, false, false, false, false, false, false, true);

        RandomFuzzer pairedFuzzer = new RandomFuzzer(simpleExecutor, testCaseListener, executionStatisticsListener,
                matchArguments, combinedMutators, stopArguments, filesArguments);
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getPayload()).thenReturn("{\"a\":1,\"b\":\"two\"}");
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.POST);
        Mockito.when(data.getPath()).thenReturn("/items");
        Mockito.when(data.getHeaders()).thenReturn(Set.of(CatsHeader.from("X-Orig", "1", false, null)));
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(new java.util.LinkedHashSet<>(List.of("b", "a")));

        pairedFuzzer.fuzz(data);

        Mockito.verify(simpleExecutor, Mockito.times(8)).execute(Mockito.any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSurviveChainedMutatorThrowingExponentOverflowOnRawLexeme() {
        CatsRandom.initRandom(4683631215150142082L);
        BodyMutator rawLexemeMutator = new BodyMutator() {
            @Override
            public String mutate(String inputJson, String selectedField) {
                return "{\"id\":1e-2147483648,\"name\":\"alpha\"}";
            }

            @Override
            public String description() {
                return "raw extreme exponent lexeme";
            }
        };
        BodyMutator minValuesMutator = new RandomMinValuesMutator();
        BodyMutator realRawLexemeMutator = new RandomRawNumericAndLexemeMutator();
        Instance<Mutator> mutatorsInstance = Mockito.mock(Instance.class);
        Mockito.when(mutatorsInstance.stream()).thenAnswer(_ -> Stream.of(
                rawLexemeMutator, minValuesMutator, realRawLexemeMutator));
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong()))
                .thenReturn(false, false, false, false, false, false, false, false, false, true);

        RandomFuzzer resilientFuzzer = new RandomFuzzer(simpleExecutor, testCaseListener, executionStatisticsListener,
                matchArguments, mutatorsInstance, stopArguments, filesArguments);
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getPayload()).thenReturn("{\"id\":\"123\",\"name\":\"alpha\"}");
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.POST);
        Mockito.when(data.getPath()).thenReturn("/sessions");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(new java.util.LinkedHashSet<>(List.of("id", "name")));

        Assertions.assertThatCode(() -> resilientFuzzer.fuzz(data)).doesNotThrowAnyException();
        Mockito.verify(simpleExecutor, Mockito.times(10)).execute(Mockito.any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldFuzzEmptyPayloadOperationsContinuouslyWithHeadersAndRawTargets() {
        CatsRandom.initRandom(7);
        HeadersMutator headersMutator = new RandomProtocolAndOverrideHeadersMutator();
        Instance<Mutator> mutatorsInstance = Mockito.mock(Instance.class);
        Mockito.when(mutatorsInstance.stream()).thenAnswer(_ -> Stream.of(headersMutator));
        Mockito.when(stopArguments.getStopAfterTimeInSec()).thenReturn(60L);
        Mockito.when(stopArguments.getStopAfterMutations()).thenReturn(0L);
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong()))
                .thenReturn(false, false, false, false, false, true);

        ContinuousFuzzingScheduler scheduler = new ContinuousFuzzingScheduler(executionStatisticsListener);
        RandomFuzzer continuousFuzzer = new RandomFuzzer(simpleExecutor, testCaseListener, executionStatisticsListener,
                matchArguments, mutatorsInstance, stopArguments, filesArguments, scheduler);
        FuzzingData emptyBodyGet = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/clusters")
                .contractPath("/clusters")
                .payload("{}")
                .headers(Set.of(CatsHeader.from("Accept", "application/json", false, null)))
                .queryParams(Set.of("limit"))
                .build();

        continuousFuzzer.fuzzContinuous(emptyBodyGet);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(6)).execute(captor.capture());
        Assertions.assertThat(captor.getAllValues())
                .anyMatch(ctx -> ctx.getRawRequestTarget() != null && !ctx.getRawRequestTarget().isBlank());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldEvolveFromNoveltyCorpusSeedsAndRecordResponsesInContinuousMode() {
        CatsRandom.initRandom(11);
        BodyMutator tagMutator = new BodyMutator() {
            @Override
            public String mutate(String inputJson, String selectedField) {
                return inputJson.contains("\"seed\"") ? "{\"id\":\"evolved\"}" : "{\"id\":\"seed\"}";
            }

            @Override
            public String description() {
                return "toggle seed marker";
            }
        };
        Instance<Mutator> mutatorsInstance = Mockito.mock(Instance.class);
        Mockito.when(mutatorsInstance.stream()).thenAnswer(_ -> Stream.of(tagMutator));
        Mockito.when(stopArguments.getStopAfterTimeInSec()).thenReturn(60L);
        Mockito.when(stopArguments.getStopAfterMutations()).thenReturn(0L);
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong()))
                .thenReturn(false, false, false, false, false, false, false, false, false, true);

        ContinuousFuzzingScheduler scheduler = new ContinuousFuzzingScheduler(executionStatisticsListener);
        RandomFuzzer continuousFuzzer = new RandomFuzzer(simpleExecutor, testCaseListener, executionStatisticsListener,
                matchArguments, mutatorsInstance, stopArguments, filesArguments, scheduler);
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/items")
                .contractPath("/items")
                .payload("{\"id\":\"base\"}")
                .build();
        FuzzingData spyData = Mockito.spy(data);
        Mockito.when(spyData.getAllFieldsByHttpMethod()).thenReturn(Set.of("id"));

        List<String> sentPayloads = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            sentPayloads.add(ctx.getPayload());
            ctx.getResponseProcessor().accept(CatsResponse.from(200, "ok-" + sentPayloads.size(), "", 0), spyData);
            return null;
        }).when(simpleExecutor).execute(Mockito.any());

        continuousFuzzer.fuzzContinuous(spyData);

        Assertions.assertThat(sentPayloads).contains("{\"id\":\"seed\"}", "{\"id\":\"evolved\"}");
        Assertions.assertThat(scheduler.corpusSize(spyData)).isGreaterThan(0);
    }

    @NotNull
    private FuzzingData mockData() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getPayload()).thenReturn("{\"id\":\"value\"}");
        Mockito.when(data.getMethod()).thenReturn(HttpMethod.POST);
        Mockito.when(data.getPath()).thenReturn("/path");
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("id"));
        Mockito.when(stopArguments.shouldStop(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong()))
                .thenReturn(false).thenReturn(false).thenReturn(true);
        return data;
    }
}
