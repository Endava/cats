package com.endava.cats.command;

import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.http.HappyPathFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@QuarkusTest
class FuzzerWaveExecutorTest {

    @SecondPhaseFuzzer(triggers = SecondPhaseFuzzer.Trigger.RUN_COMPLETED)
    static class RecordingRunCompletedFuzzer implements Fuzzer {
        private final List<String> events;

        RecordingRunCompletedFuzzer(List<String> events) {
            this.events = events;
        }

        @Override
        public void fuzz(FuzzingData data) {
            events.add("RUN_COMPLETED:" + data.getMethod() + " " + data.getPath());
        }

        @Override
        public String description() {
            return "test run completed fuzzer";
        }
    }

    @Test
    void shouldDispatchRunCompletedOnceAfterAllPathsAndBeforeDeferredDeletes() {
        List<String> events = new ArrayList<>();
        HappyPathFuzzer happyPath = Mockito.mock(HappyPathFuzzer.class);
        Mockito.when(happyPath.skipForHttpMethods()).thenReturn(List.of());
        Mockito.when(happyPath.isApplicableTo(Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            FuzzingData d = inv.getArgument(0);
            events.add("HAPPY:" + d.getMethod() + " " + d.getPath());
            return null;
        }).when(happyPath).fuzz(Mockito.any());

        Fuzzer runCompletedFuzzer = new RecordingRunCompletedFuzzer(events);

        CatsCommand cmd = new CatsCommand();
        FilterArguments filterArguments = Mockito.mock(FilterArguments.class);
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        FuzzingDataFactory fuzzingDataFactory = Mockito.mock(FuzzingDataFactory.class);
        TestCaseListener testCaseListener = Mockito.mock(TestCaseListener.class);
        CatsExecutionEventPublisher eventPublisher = Mockito.mock(CatsExecutionEventPublisher.class);
        ReflectionTestUtils.setField(cmd, "filterArguments", filterArguments);
        ReflectionTestUtils.setField(cmd, "processingArguments", processingArguments);
        ReflectionTestUtils.setField(cmd, "filesArguments", filesArguments);
        ReflectionTestUtils.setField(cmd, "reportingArguments", reportingArguments);
        ReflectionTestUtils.setField(cmd, "stopArguments", stopArguments);
        ReflectionTestUtils.setField(cmd, "fuzzingDataFactory", fuzzingDataFactory);
        ReflectionTestUtils.setField(cmd, "testCaseListener", testCaseListener);
        ReflectionTestUtils.setField(cmd, "executionEventPublisher", eventPublisher);

        Mockito.when(filterArguments.getPathsToRun(Mockito.any())).thenReturn(List.of("/orders", "/orders/{id}"));
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.isDryRun()).thenReturn(false);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.anySet(), Mockito.anyString()))
                .thenReturn(List.of(happyPath));
        Mockito.when(filterArguments.getSecondPhaseFuzzers()).thenReturn(List.of(runCompletedFuzzer));
        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(true);
        Mockito.when(processingArguments.isPreseedCollectionGets()).thenReturn(false);
        Mockito.when(processingArguments.matchesXxxSelection(Mockito.any())).thenReturn(true);
        Mockito.when(filesArguments.getPathsOrder()).thenReturn(List.of("/orders", "/orders/{id}"));

        FuzzingData postOrders = FuzzingData.builder().path("/orders").contractPath("/orders").method(HttpMethod.POST).payload("{}").build();
        FuzzingData getOrder = FuzzingData.builder().path("/orders/{id}").contractPath("/orders/{id}").method(HttpMethod.GET).payload("").build();
        FuzzingData deleteOrder = FuzzingData.builder().path("/orders/{id}").contractPath("/orders/{id}").method(HttpMethod.DELETE).payload("").build();

        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/orders", new PathItem().post(new Operation()))
                .addPathItem("/orders/{id}", new PathItem().get(new Operation()).delete(new Operation())));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/orders"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(postOrders));
        Mockito.when(fuzzingDataFactory.fromPathItem(Mockito.eq("/orders/{id}"), Mockito.any(), Mockito.any()))
                .thenReturn(List.of(getOrder, deleteOrder));

        FuzzerWaveExecutor executor = new FuzzerWaveExecutor(cmd, PrettyLoggerFactory.getLogger(FuzzerWaveExecutorTest.class));
        executor.startFuzzing(openAPI);

        int lastSeedIdx = Math.max(events.indexOf("HAPPY:POST /orders"), events.indexOf("HAPPY:GET /orders/{id}"));
        int firstRunCompletedIdx = events.indexOf("RUN_COMPLETED:POST /orders");
        int deleteIdx = events.indexOf("HAPPY:DELETE /orders/{id}");

        Assertions.assertThat(lastSeedIdx).isGreaterThanOrEqualTo(0);
        Assertions.assertThat(firstRunCompletedIdx).isGreaterThan(lastSeedIdx);
        Assertions.assertThat(deleteIdx).isGreaterThan(firstRunCompletedIdx);
        Assertions.assertThat(events.stream().filter(e -> e.startsWith("RUN_COMPLETED:")).toList())
                .containsExactly("RUN_COMPLETED:POST /orders", "RUN_COMPLETED:GET /orders/{id}", "RUN_COMPLETED:DELETE /orders/{id}");
    }
}
