package com.endava.cats.fuzzer.http;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.io.ServiceData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@QuarkusTest
class ErrorGuidedInputRepairFuzzerTest {
    private SimpleExecutor simpleExecutor;
    private TestCaseListener testCaseListener;
    private RuntimeResourcePool runtimeResourcePool;
    private ErrorGuidedInputRepairFuzzer fuzzer;

    @BeforeEach
    void setup() {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        testCaseListener = Mockito.mock(TestCaseListener.class);
        runtimeResourcePool = new RuntimeResourcePool(new ProcessingArguments(), new FilesArguments());
        fuzzer = new ErrorGuidedInputRepairFuzzer(simpleExecutor, testCaseListener, runtimeResourcePool);
    }

    @Test
    void shouldSkipWhenPayloadEmptyOrOperationAlreadySucceeded() {
        FuzzingData empty = FuzzingData.builder().path("/items").contractPath("/items").method(HttpMethod.POST).payload("{}").build();
        fuzzer.fuzz(empty);
        Mockito.verifyNoInteractions(simpleExecutor);

        ServiceData sd = ServiceData.builder().relativePath("/items").contractPath("/items")
                .httpMethod(HttpMethod.POST).payload("{\"name\":\"ok\"}").contentType("application/json").build();
        runtimeResourcePool.observe(sd, CatsRequest.builder().httpMethod("POST").url("http://localhost/items").payload("{\"name\":\"ok\"}").build(),
                CatsResponse.from(200, "{\"id\":1}", "", 0));

        FuzzingData alreadyOk = FuzzingData.builder().path("/items").contractPath("/items")
                .method(HttpMethod.POST).payload("{\"name\":\"ok\"}").build();
        fuzzer.fuzz(alreadyOk);
        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldHillClimbAcrossTwoCoupledNumericStringFieldsToRecover2xx() {
        List<String> sentPayloads = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            String payload = ctx.getPayload();
            sentPayloads.add(payload);
            CatsResponse response;
            if (payload.contains("\"QTY\":\"BADQTY\"")) {
                response = CatsResponse.builder().responseCode(500)
                        .body("java.lang.NumberFormatException: For input string: \"BADQTY\"").build();
            } else if (payload.contains("\"Total\":\"BADTOT\"")) {
                response = CatsResponse.builder().responseCode(500)
                        .body("java.lang.NumberFormatException: For input string: \"BADTOT\"").build();
            } else {
                response = CatsResponse.builder().responseCode(200).body("{\"lessonCompleted\":true}").build();
            }
            ctx.getResponseProcessor().accept(response, ctx.getFuzzingData());
            return null;
        }).when(simpleExecutor).execute(Mockito.any());

        Schema<?> str = new Schema<>().type("string");
        FuzzingData data = FuzzingData.builder()
                .path("/HtmlTampering/task")
                .contractPath("/HtmlTampering/task")
                .method(HttpMethod.POST)
                .payload("{\"QTY\":\"BADQTY\",\"Total\":\"BADTOT\"}")
                .requestPropertyTypes(Map.of("QTY", str, "Total", str))
                .build();

        fuzzer.fuzz(data);

        Assertions.assertThat(sentPayloads).containsExactly(
                "{\"QTY\":\"BADQTY\",\"Total\":\"BADTOT\"}",
                "{\"QTY\":\"1\",\"Total\":\"BADTOT\"}",
                "{\"QTY\":\"1\",\"Total\":\"1\"}");
        Mockito.verify(testCaseListener, Mockito.times(2)).reportResultError(
                Mockito.any(), Mockito.any(), Mockito.eq(CatsResultFactory.Reason.SERVER_ERROR.value()), Mockito.anyString(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultInfo(
                Mockito.any(), Mockito.any(), Mockito.contains("recovered"), Mockito.eq("200"));
    }

    @Test
    void shouldFallBackToSimultaneousProjectionAndDdminOnOpaque400ErrorsWithoutReportingFalseWarnings() {
        List<String> sentPayloads = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            String payload = ctx.getPayload();
            sentPayloads.add(payload);
            CatsResponse response = "{\"a\":1,\"b\":2}".equals(payload)
                    ? CatsResponse.builder().responseCode(204).body("").build()
                    : CatsResponse.builder().responseCode(400).body("Bad Request").build();
            ctx.getResponseProcessor().accept(response, ctx.getFuzzingData());
            return null;
        }).when(simpleExecutor).execute(Mockito.any());

        Schema<?> intSchema = new Schema<>().type("integer");
        FuzzingData data = FuzzingData.builder()
                .path("/permissions")
                .contractPath("/permissions")
                .method(HttpMethod.POST)
                .payload("{\"a\":1,\"b\":2,\"c\":3,\"d\":4}")
                .allRequiredFields(List.of())
                .requestPropertyTypes(Map.of("a", intSchema, "b", intSchema, "c", intSchema, "d", intSchema))
                .build();

        fuzzer.fuzz(data);

        Assertions.assertThat(sentPayloads).containsExactly(
                "{\"a\":1,\"b\":2,\"c\":3,\"d\":4}",
                "{\"a\":1,\"b\":2}");
        Mockito.verify(testCaseListener, Mockito.never()).reportResultError(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.never()).reportResultWarn(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultInfo(
                Mockito.any(), Mockito.any(), Mockito.contains("recovered"), Mockito.eq("204"));
        Assertions.assertThat(fuzzer.description()).isNotBlank();
        Assertions.assertThat(fuzzer).hasToString("ErrorGuidedInputRepairFuzzer");
        Assertions.assertThat(fuzzer.skipForHttpMethods())
                .containsExactly(HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.TRACE, HttpMethod.OPTIONS);
    }

    @Test
    void shouldSkipNonJsonObjectAndStopEarlyWhenInitialProbeReturnsNullOr2xx() {
        fuzzer.fuzz(FuzzingData.builder().path("/arr").contractPath("/arr").method(HttpMethod.POST).payload("[1,2]").build());
        fuzzer.fuzz(FuzzingData.builder().path("/bad").contractPath("/bad").method(HttpMethod.POST).payload("not-json").build());
        Mockito.verifyNoInteractions(simpleExecutor);

        ErrorGuidedInputRepairFuzzer noPoolFuzzer = new ErrorGuidedInputRepairFuzzer(simpleExecutor, testCaseListener, null);
        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            ctx.getResponseProcessor().accept(null, ctx.getFuzzingData());
            return null;
        }).when(simpleExecutor).execute(Mockito.any());
        noPoolFuzzer.fuzz(FuzzingData.builder().path("/null").contractPath("/null").method(HttpMethod.POST).payload("{\"a\":\"x\"}").build());
        Mockito.verify(simpleExecutor, Mockito.times(1)).execute(Mockito.any());

        Mockito.reset(simpleExecutor);
        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            ctx.getResponseProcessor().accept(CatsResponse.builder().responseCode(200).body("{}").build(), ctx.getFuzzingData());
            return null;
        }).when(simpleExecutor).execute(Mockito.any());
        noPoolFuzzer.fuzz(FuzzingData.builder().path("/ok").contractPath("/ok").method(HttpMethod.POST).payload("{\"a\":\"x\",\"b\":\"y\"}").build());
        Mockito.verify(simpleExecutor, Mockito.times(1)).execute(Mockito.any());
    }

    @Test
    void shouldRecoverViaSimultaneousStringProjectionAndHandleNonProgressingHillClimb() {
        List<String> sentPayloads = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            String payload = ctx.getPayload();
            sentPayloads.add(payload);
            CatsResponse response = payload.contains("\"a\":\"1\"") && payload.contains("\"b\":\"1\"")
                    ? CatsResponse.builder().responseCode(200).body("{\"ok\":true}").build()
                    : CatsResponse.builder().responseCode(400).body("NumberFormatException on field a").build();
            ctx.getResponseProcessor().accept(response, ctx.getFuzzingData());
            return null;
        }).when(simpleExecutor).execute(Mockito.any());

        Schema<?> str = new Schema<>().type("string");
        FuzzingData data = FuzzingData.builder()
                .path("/calc").contractPath("/calc").method(HttpMethod.POST)
                .payload("{\"a\":\"AAA\",\"b\":\"BBB\"}")
                .requestPropertyTypes(Map.of("a", str, "b", str))
                .build();

        fuzzer.fuzz(data);

        Assertions.assertThat(sentPayloads).anyMatch(p -> p.contains("\"a\":\"1\"") && p.contains("\"b\":\"1\""));
        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.any(), Mockito.contains("recovered"), Mockito.eq("200"));
    }

    @Test
    void shouldProgressWhenErrorSignatureMatchesButBlamedFieldChanges() {
        List<String> sentPayloads = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            String payload = ctx.getPayload();
            sentPayloads.add(payload);
            CatsResponse response;
            if (payload.contains("\"first\":\"BAD1\"")) {
                response = CatsResponse.builder().responseCode(400).body("Invalid integer for first").build();
            } else if (payload.contains("\"second\":\"BAD2\"")) {
                response = CatsResponse.builder().responseCode(400).body("Invalid integer for second").build();
            } else {
                response = CatsResponse.builder().responseCode(200).body("{}").build();
            }
            ctx.getResponseProcessor().accept(response, ctx.getFuzzingData());
            return null;
        }).when(simpleExecutor).execute(Mockito.any());

        Schema<?> str = new Schema<>().type("string");
        FuzzingData data = FuzzingData.builder()
                .path("/pair").contractPath("/pair").method(HttpMethod.POST)
                .payload("{\"first\":\"BAD1\",\"second\":\"BAD2\"}")
                .requestPropertyTypes(Map.of("first", str, "second", str))
                .build();

        fuzzer.fuzz(data);

        Assertions.assertThat(sentPayloads).contains("{\"first\":\"1\",\"second\":\"1\"}");
    }
}
