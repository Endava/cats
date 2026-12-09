package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.pool.VolatileFieldRegistry;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@QuarkusTest
class PutIdempotencyFuzzerTest {
    private static HttpServer server;
    private static String baseUrl;
    private static final Map<String, JsonObject> ITEMS = new ConcurrentHashMap<>();
    private static final Map<String, JsonObject> TRUNCATING_ITEMS = new ConcurrentHashMap<>();
    private static final AtomicInteger LARGE_PUT_COUNT = new AtomicInteger();
    private static final AtomicInteger SEQ = new AtomicInteger();

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/items", PutIdempotencyFuzzerTest::handleVolatileItems);
        server.createContext("/notes", PutIdempotencyFuzzerTest::handleTruncatingNotes);
        server.createContext("/large-items", PutIdempotencyFuzzerTest::handleLargeNonIdempotentItems);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void handleVolatileItems(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if ("POST".equals(method) && "/items".equals(path)) {
            JsonObject stored = JsonUtils.parseAsJsonElement(reqBody).getAsJsonObject().deepCopy();
            ITEMS.put("1", stored);
            exchange.getResponseHeaders().add("Location", baseUrl + "/items/1");
            writeJson(exchange, 201, enrichVolatile(stored));
            return;
        }
        if ("PUT".equals(method) && "/items/1".equals(path)) {
            JsonObject stored = JsonUtils.parseAsJsonElement(reqBody).getAsJsonObject().deepCopy();
            ITEMS.put("1", stored);
            writeJson(exchange, 200, enrichVolatile(stored));
            return;
        }
        if ("GET".equals(method) && "/items/1".equals(path)) {
            JsonObject stored = ITEMS.getOrDefault("1", new JsonObject());
            writeJson(exchange, 200, enrichVolatile(stored));
            return;
        }
        writeJson(exchange, 404, "{}");
    }

    private static void handleTruncatingNotes(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if ("POST".equals(method) && "/notes".equals(path)) {
            JsonObject stored = truncateDescription(JsonUtils.parseAsJsonElement(reqBody).getAsJsonObject());
            TRUNCATING_ITEMS.put("1", stored);
            exchange.getResponseHeaders().add("Location", baseUrl + "/notes/1");
            writeJson(exchange, 201, enrichVolatile(stored));
            return;
        }
        if ("PUT".equals(method) && "/notes/1".equals(path)) {
            JsonObject stored = truncateDescription(JsonUtils.parseAsJsonElement(reqBody).getAsJsonObject());
            TRUNCATING_ITEMS.put("1", stored);
            writeJson(exchange, 200, enrichVolatile(stored));
            return;
        }
        if ("GET".equals(method) && "/notes/1".equals(path)) {
            JsonObject stored = TRUNCATING_ITEMS.getOrDefault("1", new JsonObject());
            writeJson(exchange, 200, enrichVolatile(stored));
            return;
        }
        writeJson(exchange, 404, "{}");
    }

    private static void handleLargeNonIdempotentItems(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        if ("POST".equals(method) && "/large-items".equals(path)) {
            LARGE_PUT_COUNT.set(0);
            exchange.getResponseHeaders().add("Location", baseUrl + "/large-items/1");
            writeJson(exchange, 201, "{\"id\":1}");
            return;
        }
        if ("PUT".equals(method) && "/large-items/1".equals(path)) {
            LARGE_PUT_COUNT.incrementAndGet();
            writeJson(exchange, 200, "{\"id\":1}");
            return;
        }
        if ("GET".equals(method) && "/large-items/1".equals(path)) {
            writeJson(exchange, 200, largeItemBody(LARGE_PUT_COUNT.get()));
            return;
        }
        writeJson(exchange, 404, "{}");
    }

    private static String largeItemBody(int total) {
        JsonObject response = new JsonObject();
        response.addProperty("id", 1);
        response.addProperty("total", total);
        response.addProperty("blob", "x".repeat(35_000));
        return response.toString();
    }

    private static JsonObject truncateDescription(JsonObject input) {
        JsonObject copy = input.deepCopy();
        if (copy.has("description") && copy.get("description").isJsonPrimitive()) {
            String desc = copy.get("description").getAsString();
            copy.addProperty("description", desc.length() > 10 ? desc.substring(0, 10) : desc);
        }
        return copy;
    }

    private static String enrichVolatile(JsonObject stored) {
        JsonObject response = stored.deepCopy();
        int count = SEQ.incrementAndGet();
        response.addProperty("lastSeen", Instant.now().plusSeconds(count).toString());
        response.addProperty("seq", count);
        return response.toString();
    }

    private static void writeJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Test
    void shouldSuppressVolatileNoiseOnPutIdempotencyAndCatchStringTruncationOnPartialUpdatePut() {
        VolatileFieldRegistry registry = new VolatileFieldRegistry();
        ProcessingArguments processingArguments = new ProcessingArguments();
        FilesArguments filesArguments = new FilesArguments();
        RuntimeResourcePool pool = new RuntimeResourcePool(processingArguments, filesArguments, registry);
        ApiArguments apiArguments = new ApiArguments();
        apiArguments.setServer(baseUrl);
        ReportingArguments reportingArguments = new ReportingArguments();
        AuthArguments authArguments = new AuthArguments();
        FilterArguments filters = Mockito.mock(FilterArguments.class);
        Mockito.when(filters.isHttpMethodSupplied(HttpMethod.GET)).thenReturn(true);
        ReflectionTestUtils.setField(authArguments, "filterArguments", filters);
        WfcAuthProvider wfcAuthProvider = new WfcAuthProvider(authArguments, apiArguments);
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        Mockito.when(listener.shouldContinueExecution(Mockito.any(), Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            inv.<Runnable>getArgument(2).run();
            return null;
        }).when(listener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.when(listener.callPreservingCurrentExchange(Mockito.any()))
                .thenAnswer(inv -> inv.<java.util.function.Supplier<?>>getArgument(0).get());

        ServiceCaller serviceCaller = new ServiceCaller(
                listener, filesArguments, authArguments, apiArguments, processingArguments,
                reportingArguments, wfcAuthProvider, pool, filters, new SessionHealthMonitor(wfcAuthProvider), new AccessOutcomeLedger());
        serviceCaller.initHttpClient();
        SimpleExecutor executor = new SimpleExecutor(listener, serviceCaller);

        // Seed owned resource on /items and /notes via real HTTP POST + PUT
        serviceCaller.call(ServiceData.builder().relativePath("/items").contractPath("/items")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .payload("{\"name\":\"Widget\"}").headers(Set.of()).build());
        serviceCaller.call(ServiceData.builder().relativePath("/items/{id}").contractPath("/items/{id}")
                .pathParamsPayload("{\"id\":\"1\"}").httpMethod(HttpMethod.PUT).contentType("application/json")
                .payload("{\"name\":\"Widget\"}").headers(Set.of()).build());

        FuzzingData itemPutData = FuzzingData.builder()
                .path("/items/{id}").contractPath("/items/{id}").method(HttpMethod.PUT)
                .requestContentTypes(List.of("application/json")).reqSchemaName("Item")
                .pathItem(new PathItem().get(new Operation()).put(new Operation()))
                .headers(Set.of()).payload("{\"name\":\"Widget\"}").build();

        PutIdempotencyFuzzer putIdempotency = new PutIdempotencyFuzzer(pool, apiArguments, filters, executor, listener, registry);
        putIdempotency.fuzz(itemPutData);

        Mockito.verify(listener, Mockito.never()).reportResultWarn(
                Mockito.any(), Mockito.eq(itemPutData), Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()), Mockito.anyString());
        Assertions.assertThat(registry.volatilePaths("/items/{id}"))
                .contains("$.lastSeen", "$.seq");
        Assertions.assertThat(registry.stablePaths("/items/{id}"))
                .contains("$.name");

        // Second endpoint: truncates description to 10 chars while also returning volatile lastSeen/seq
        String longNotePayload = "{\"name\":\"Note1\",\"description\":\"LongDescriptionThatGetsTruncated\"}";
        serviceCaller.call(ServiceData.builder().relativePath("/notes").contractPath("/notes")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .payload(longNotePayload).headers(Set.of()).build());
        serviceCaller.call(ServiceData.builder().relativePath("/notes/{id}").contractPath("/notes/{id}")
                .pathParamsPayload("{\"id\":\"1\"}").httpMethod(HttpMethod.PUT).contentType("application/json")
                .payload(longNotePayload).headers(Set.of()).build());

        ObjectSchema noteSchema = new ObjectSchema();
        noteSchema.addProperty("name", new StringSchema());
        noteSchema.addProperty("description", new StringSchema());
        noteSchema.setRequired(List.of("name", "description"));
        Operation getNoteOp = new Operation().responses(new ApiResponses().addApiResponse("200",
                new ApiResponse().content(new Content().addMediaType("application/json",
                        new MediaType().schema(noteSchema)))));
        FuzzingData notePutData = FuzzingData.builder()
                .path("/notes/{id}").contractPath("/notes/{id}").method(HttpMethod.PUT)
                .requestContentTypes(List.of("application/json")).reqSchemaName("Note")
                .pathItem(new PathItem().get(getNoteOp).put(new Operation()))
                .reqSchema(noteSchema).requestPropertyTypes(noteSchema.getProperties())
                .allRequiredFields(List.of("name", "description"))
                .headers(Set.of()).payload(longNotePayload).build();

        PartialUpdatePutFuzzer partialUpdatePut = new PartialUpdatePutFuzzer(pool, apiArguments, filters, executor, listener, registry);
        partialUpdatePut.fuzz(notePutData);

        Mockito.verify(listener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(notePutData),
                Mockito.eq(Reason.PARTIAL_UPDATE_PUT.value()),
                Mockito.anyString(),
                Mockito.eq("/notes/1"),
                Mockito.eq(List.of("sent field [description] differs")));
    }

    @Test
    void shouldDetectChangedBusinessFieldInLargeResponseAbove32Kb() {
        VolatileFieldRegistry registry = new VolatileFieldRegistry();
        ProcessingArguments processingArguments = new ProcessingArguments();
        FilesArguments filesArguments = new FilesArguments();
        RuntimeResourcePool pool = new RuntimeResourcePool(processingArguments, filesArguments, registry);
        ApiArguments apiArguments = new ApiArguments();
        apiArguments.setServer(baseUrl);
        ReportingArguments reportingArguments = new ReportingArguments();
        AuthArguments authArguments = new AuthArguments();
        FilterArguments filters = Mockito.mock(FilterArguments.class);
        Mockito.when(filters.isHttpMethodSupplied(HttpMethod.GET)).thenReturn(true);
        ReflectionTestUtils.setField(authArguments, "filterArguments", filters);
        WfcAuthProvider wfcAuthProvider = new WfcAuthProvider(authArguments, apiArguments);
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        Mockito.when(listener.shouldContinueExecution(Mockito.any(), Mockito.any())).thenReturn(true);
        Mockito.doAnswer(inv -> {
            inv.<Runnable>getArgument(2).run();
            return null;
        }).when(listener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.when(listener.callPreservingCurrentExchange(Mockito.any()))
                .thenAnswer(inv -> inv.<java.util.function.Supplier<?>>getArgument(0).get());

        ServiceCaller serviceCaller = new ServiceCaller(
                listener, filesArguments, authArguments, apiArguments, processingArguments,
                reportingArguments, wfcAuthProvider, pool, filters, new SessionHealthMonitor(wfcAuthProvider), new AccessOutcomeLedger());
        serviceCaller.initHttpClient();
        SimpleExecutor executor = new SimpleExecutor(listener, serviceCaller);

        serviceCaller.call(ServiceData.builder().relativePath("/large-items").contractPath("/large-items")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .payload("{\"name\":\"Large\"}").headers(Set.of()).build());
        serviceCaller.call(ServiceData.builder().relativePath("/large-items/{id}").contractPath("/large-items/{id}")
                .pathParamsPayload("{\"id\":\"1\"}").httpMethod(HttpMethod.PUT).contentType("application/json")
                .payload("{\"name\":\"Large\"}").headers(Set.of()).build());

        FuzzingData putData = FuzzingData.builder()
                .path("/large-items/{id}").contractPath("/large-items/{id}").method(HttpMethod.PUT)
                .requestContentTypes(List.of("application/json")).reqSchemaName("LargeItem")
                .pathItem(new PathItem().get(new Operation()).put(new Operation()))
                .headers(Set.of()).payload("{\"name\":\"Large\"}").build();

        PutIdempotencyFuzzer putIdempotency = new PutIdempotencyFuzzer(pool, apiArguments, filters, executor, listener, registry);
        putIdempotency.fuzz(putData);

        Mockito.verify(listener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.total"));
    }

    @Test
    void shouldReportInconclusiveRatherThanUnchangedWhenDiffIsDeclined() {
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                Mockito.mock(SimpleExecutor.class), listener, new VolatileFieldRegistry());
        FuzzingData putData = FuzzingData.builder().path("/items/{id}").method(HttpMethod.PUT).build();

        ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/items/1", "not-json", "{\"a\":1}");

        Mockito.verify(listener).reportResultInfo(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.contains("Cannot compare PUT state"));
        Mockito.verify(listener, Mockito.never()).reportResultInfo(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.contains("did not change"));
    }

    @Test
    void shouldReportPutNotIdempotentWhenRepeatedPutAppendsArrayItemContainingOnlyVolatileTimestamp() {
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
        String before = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"}]}";
        String after = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"},{\"timestamp\":\"2026-12-07T10:00:05Z\"}]}";
        Mockito.when(executor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(after).build());

        PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                executor, listener, new VolatileFieldRegistry());
        FuzzingData putData = FuzzingData.builder().path("/orders/{id}").method(HttpMethod.PUT).build();

        ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/orders/1", before, after);

        Mockito.verify(listener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.events#length"));
    }

    @Test
    void shouldDetectAddedArrayItemOnResourceBEvenAfterPassiveLengthChangeAndCachedProbeOnResourceA() {
        VolatileFieldRegistry registry = new VolatileFieldRegistry();
        String oneEvent = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"}]}";
        String twoEvents = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"},{\"timestamp\":\"2026-12-07T10:00:05Z\"}]}";

        // Resource A observed an array length change passively and via an earlier route probe
        registry.observeRead(baseUrl + "/orders/1", "/orders/{id}", oneEvent, 0L);
        registry.observeRead(baseUrl + "/orders/1", "/orders/{id}", twoEvents, 0L);
        registry.probe("/orders/{id}", oneEvent, () ->
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(twoEvents).build());

        // Resource B has stable array length across GETs, but repeated PUT appends an item
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(executor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(twoEvents).build());

        PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                executor, listener, registry);
        FuzzingData putData = FuzzingData.builder().path("/orders/{id}").method(HttpMethod.PUT).build();

        ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/orders/2", oneEvent, twoEvents);

        Mockito.verify(listener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.events#length"));
        Assertions.assertThat(registry.volatilePaths("/orders/{id}")).doesNotContain("$.events#length");
    }

    @Test
    void shouldIgnoreArrayLengthDiffOnlyWhenTargetResourceItselfChangesLengthAcrossBackToBackGets() {
        VolatileFieldRegistry registry = new VolatileFieldRegistry();
        String oneEvent = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"}]}";
        String twoEvents = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"},{\"timestamp\":\"2026-12-07T10:00:05Z\"}]}";
        String threeEvents = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"},{\"timestamp\":\"2026-12-07T10:00:05Z\"},{\"timestamp\":\"2026-12-07T10:00:10Z\"}]}";

        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(executor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(threeEvents).build());

        PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                executor, listener, registry);
        FuzzingData putData = FuzzingData.builder().path("/feeds/{id}").method(HttpMethod.PUT).build();

        ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/feeds/1", oneEvent, twoEvents);

        Mockito.verify(listener, Mockito.never()).reportResultWarn(
                Mockito.any(), Mockito.eq(putData), Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()), Mockito.anyString());
        Assertions.assertThat(registry.volatilePaths("/feeds/{id}")).doesNotContain("$.events#length");
    }

    @Test
    void shouldReportPutNotIdempotentWhenPutAddsEventToGroupAAndConfirmationGetAddsUnrelatedEventToGroupB() {
        String before = """
                {"groups":[
                  {"id":"A","events":[{"timestamp":"2026-12-07T10:00:00Z"}]},
                  {"id":"B","events":[{"timestamp":"2026-12-07T10:00:00Z"}]}
                ]}
                """;
        String after = """
                {"groups":[
                  {"id":"A","events":[{"timestamp":"2026-12-07T10:00:00Z"},{"timestamp":"2026-12-07T10:00:01Z"}]},
                  {"id":"B","events":[{"timestamp":"2026-12-07T10:00:00Z"}]}
                ]}
                """;
        String probeWithGroupBGrowth = """
                {"groups":[
                  {"id":"A","events":[{"timestamp":"2026-12-07T10:00:00Z"},{"timestamp":"2026-12-07T10:00:01Z"}]},
                  {"id":"B","events":[{"timestamp":"2026-12-07T10:00:00Z"},{"timestamp":"2026-12-07T10:00:02Z"}]}
                ]}
                """;

        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(executor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(probeWithGroupBGrowth).build());

        PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                executor, listener, new VolatileFieldRegistry());
        FuzzingData putData = FuzzingData.builder().path("/boards/{id}").method(HttpMethod.PUT).build();

        ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/boards/1", before, after);

        Mockito.verify(listener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.groups[].events#length"));
    }

    @Test
    void shouldReportPutNotIdempotentWhenRepeatedPutCreatesOrRemovesTimestampOnlyArray() {
        String withoutEvents = "{\"id\":1}";
        String withEvents = "{\"id\":1,\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"}]}";

        TestCaseListener createListener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor createExecutor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(createExecutor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(withEvents).build());
        PutIdempotencyFuzzer createFuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                createExecutor, createListener, new VolatileFieldRegistry());
        FuzzingData putData = FuzzingData.builder().path("/records/{id}").method(HttpMethod.PUT).build();

        ReflectionTestUtils.invokeMethod(createFuzzer, "judgeStateDifference", putData, "/records/1", withoutEvents, withEvents);

        Mockito.verify(createListener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.events#length"));

        TestCaseListener removeListener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor removeExecutor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(removeExecutor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(withoutEvents).build());
        PutIdempotencyFuzzer removeFuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                removeExecutor, removeListener, new VolatileFieldRegistry());

        ReflectionTestUtils.invokeMethod(removeFuzzer, "judgeStateDifference", putData, "/records/1", withEvents, withoutEvents);

        Mockito.verify(removeListener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.events#length"));
    }

    @Test
    void shouldHandle101ReorderedObjectsWithChangingTimestampsWithoutFalsePositivesOrMissedQuantityChanges() {
        String before = buildOrderLines(101, false, "10:00", -1);
        String reorderedUnchanged = buildOrderLines(101, true, "11:00", -1);
        String reorderedQtyChanged = buildOrderLines(101, true, "11:00", 50);
        FuzzingData putData = FuzzingData.builder().path("/bulk/{id}").method(HttpMethod.PUT).build();

        TestCaseListener unchangedListener = Mockito.mock(TestCaseListener.class);
        PutIdempotencyFuzzer unchangedFuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                Mockito.mock(SimpleExecutor.class), unchangedListener, new VolatileFieldRegistry());
        ReflectionTestUtils.invokeMethod(unchangedFuzzer, "judgeStateDifference", putData, "/bulk/1", before, reorderedUnchanged);

        Mockito.verify(unchangedListener, Mockito.never()).reportResultWarn(
                Mockito.any(), Mockito.eq(putData), Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()), Mockito.anyString());

        TestCaseListener changedListener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor changedExecutor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(changedExecutor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(reorderedQtyChanged).build());
        PutIdempotencyFuzzer changedFuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                changedExecutor, changedListener, new VolatileFieldRegistry());
        ReflectionTestUtils.invokeMethod(changedFuzzer, "judgeStateDifference", putData, "/bulk/1", before, reorderedQtyChanged);

        Mockito.verify(changedListener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.items[].qty"));
    }

    @Test
    void shouldDetectPersistentQuantityChangeOn101ItemsEvenWhenConfirmationGetReordersAndReplacesAnUnrelatedItem() {
        String before = buildOrderLinesWithSharedAccount(101, false, "10:00", -1, -1);
        String after = buildOrderLinesWithSharedAccount(101, false, "11:00", 50, -1);
        String probeReorderedReplaced = buildOrderLinesWithSharedAccount(101, true, "12:00", 50, 100);
        FuzzingData putData = FuzzingData.builder().path("/bulk-shared/{id}").method(HttpMethod.PUT).build();

        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(executor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(probeReorderedReplaced).build());
        PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                executor, listener, new VolatileFieldRegistry());

        ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/bulk-shared/1", before, after);

        Mockito.verify(listener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.items[].qty"));
    }

    @Test
    void shouldNotSuppressQuantityChangeWhenConfirmationGetAddsOrRemovesAnUnrelatedItem() {
        for (int size : List.of(10, 101)) {
            int mutateId = size / 2;
            String before = buildOrderLinesWithSharedAccount(size, false, "10:00", -1, -1);
            String after = buildOrderLinesWithSharedAccount(size, false, "11:00", mutateId, -1);
            String probeWithAddition = buildOrderLinesWithSharedAccount(size + 1, true, "12:00", mutateId, -1);
            String probeWithRemoval = buildOrderLinesWithSharedAccount(size - 1, true, "12:00", mutateId, -1);
            FuzzingData putData = FuzzingData.builder().path("/bulk-churn-" + size + "/{id}").method(HttpMethod.PUT).build();

            for (String probeBody : List.of(probeWithAddition, probeWithRemoval)) {
                TestCaseListener listener = Mockito.mock(TestCaseListener.class);
                SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
                Mockito.when(executor.replay(Mockito.any())).thenReturn(
                        com.endava.cats.model.CatsResponse.builder().responseCode(200).body(probeBody).build());
                VolatileFieldRegistry registry = new VolatileFieldRegistry();
                PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                        Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                        executor, listener, registry);

                ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/bulk-churn-" + size + "/1", before, after);

                Mockito.verify(listener).reportResultWarn(
                        Mockito.any(),
                        Mockito.eq(putData),
                        Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                        Mockito.contains("$.items[].qty"));
                Assertions.assertThat(registry.volatilePaths(putData.getPath())).doesNotContain("$.items[].qty");
            }
        }
    }

    @Test
    void shouldWarnWhenRepeatedPutChangesScalarArrayValueAndConfirmationGetAddsRemovesOrReplacesUnrelatedScalar() {
        List<List<String>> cases = List.of(
                List.of("{\"states\":[\"draft\"]}", "{\"states\":[\"approved\"]}", "{\"states\":[\"approved\",\"queued\"]}"),
                List.of("{\"states\":[\"draft\",\"queued\"]}", "{\"states\":[\"approved\",\"queued\"]}", "{\"states\":[\"approved\"]}"),
                List.of("{\"states\":[\"draft\",\"n0\"]}", "{\"states\":[\"approved\",\"n1\"]}", "{\"states\":[\"approved\",\"n2\"]}")
        );
        for (int i = 0; i < cases.size(); i++) {
            List<String> triple = cases.get(i);
            TestCaseListener listener = Mockito.mock(TestCaseListener.class);
            SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
            Mockito.when(executor.replay(Mockito.any())).thenReturn(
                    com.endava.cats.model.CatsResponse.builder().responseCode(200).body(triple.get(2)).build());
            PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                    Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                    executor, listener, new VolatileFieldRegistry());
            FuzzingData putData = FuzzingData.builder().path("/states-" + i + "/{id}").method(HttpMethod.PUT).build();

            ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/states-" + i + "/1",
                    triple.get(0), triple.get(1));

            Mockito.verify(listener).reportResultWarn(
                    Mockito.any(),
                    Mockito.eq(putData),
                    Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                    Mockito.contains("$.states[]"));
        }
    }

    @Test
    void shouldWarnWhenPutChangesGroupAStatusAndConfirmationGetChangesUnrelatedGroupBStatus() {
        String before = "{\"groups\":[{\"id\":\"A\",\"status\":\"draft\"},{\"id\":\"B\",\"status\":\"idle\"}]}";
        String after = "{\"groups\":[{\"id\":\"A\",\"status\":\"approved\"},{\"id\":\"B\",\"status\":\"idle\"}]}";
        String probe = "{\"groups\":[{\"id\":\"A\",\"status\":\"approved\"},{\"id\":\"B\",\"status\":\"busy\"}]}";

        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(executor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(probe).build());
        PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                executor, listener, new VolatileFieldRegistry());
        FuzzingData putData = FuzzingData.builder().path("/groups-status/{id}").method(HttpMethod.PUT).build();

        ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/groups-status/1", before, after);

        Mockito.verify(listener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(putData),
                Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                Mockito.contains("$.groups[].status"));
    }

    @Test
    void shouldWarnWhenRepeatedPutAddsOrRemovesPersistingObjectWhileConfirmationGetAddsOrRemovesDifferentObject() {
        List<List<String>> cases = List.of(
                List.of(
                        "{\"items\":[{\"id\":1,\"sku\":\"A\"}]}",
                        "{\"items\":[{\"id\":1,\"sku\":\"A\"},{\"id\":2,\"sku\":\"B\"}]}",
                        "{\"items\":[{\"id\":1,\"sku\":\"A\"},{\"id\":2,\"sku\":\"B\"},{\"id\":3,\"sku\":\"C\"}]}"),
                List.of(
                        "{\"items\":[{\"id\":1,\"sku\":\"A\"}]}",
                        "{\"items\":[{\"id\":1,\"sku\":\"A\"},{\"id\":2,\"sku\":\"B\"}]}",
                        "{\"items\":[{\"id\":2,\"sku\":\"B\"}]}"),
                List.of(
                        "{\"items\":[{\"id\":1,\"sku\":\"A\"},{\"id\":2,\"sku\":\"B\"}]}",
                        "{\"items\":[{\"id\":1,\"sku\":\"A\"}]}",
                        "{\"items\":[{\"id\":1,\"sku\":\"A\"},{\"id\":3,\"sku\":\"C\"}]}")
        );
        for (int i = 0; i < cases.size(); i++) {
            List<String> triple = cases.get(i);
            TestCaseListener listener = Mockito.mock(TestCaseListener.class);
            SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
            Mockito.when(executor.replay(Mockito.any())).thenReturn(
                    com.endava.cats.model.CatsResponse.builder().responseCode(200).body(triple.get(2)).build());
            PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                    Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                    executor, listener, new VolatileFieldRegistry());
            FuzzingData putData = FuzzingData.builder().path("/obj-churn-" + i + "/{id}").method(HttpMethod.PUT).build();

            ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/obj-churn-" + i + "/1",
                    triple.get(0), triple.get(1));

            Mockito.verify(listener).reportResultWarn(
                    Mockito.any(),
                    Mockito.eq(putData),
                    Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                    Mockito.contains("$.items[].sku"));
        }
    }

    @Test
    void shouldNotWarnWhenRemovedObjectReappearsOnConfirmationGetWithSameIdAndUpdatedQuantity() {
        String before = "{\"items\":[{\"id\":1,\"qty\":10},{\"id\":2,\"qty\":20}]}";
        String after = "{\"items\":[{\"id\":1,\"qty\":10}]}";
        String probe = "{\"items\":[{\"id\":1,\"qty\":10},{\"id\":2,\"qty\":25}]}";

        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
        Mockito.when(executor.replay(Mockito.any())).thenReturn(
                com.endava.cats.model.CatsResponse.builder().responseCode(200).body(probe).build());
        PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                executor, listener, new VolatileFieldRegistry());
        FuzzingData putData = FuzzingData.builder().path("/reappearing/{id}").method(HttpMethod.PUT).build();

        ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/reappearing/1", before, after);

        Mockito.verify(listener, Mockito.never()).reportResultWarn(
                Mockito.any(), Mockito.eq(putData), Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()), Mockito.anyString());
    }

    @Test
    void shouldNotTreatNullOrEmptyIdsAsSameReappearingEntity() {
        for (String idLiteral : List.of("null", "\"\"", "\"   \"")) {
            String before = "{\"items\":[{\"id\":1,\"name\":\"A\"},{\"id\":" + idLiteral + ",\"name\":\"B\"}]}";
            String after = "{\"items\":[{\"id\":1,\"name\":\"A\"}]}";
            String probe = "{\"items\":[{\"id\":1,\"name\":\"A\"},{\"id\":" + idLiteral + ",\"name\":\"C\"}]}";

            TestCaseListener listener = Mockito.mock(TestCaseListener.class);
            SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
            Mockito.when(executor.replay(Mockito.any())).thenReturn(
                    com.endava.cats.model.CatsResponse.builder().responseCode(200).body(probe).build());
            PutIdempotencyFuzzer fuzzer = new PutIdempotencyFuzzer(
                    Mockito.mock(RuntimeResourcePool.class), new ApiArguments(), Mockito.mock(FilterArguments.class),
                    executor, listener, new VolatileFieldRegistry());
            FuzzingData putData = FuzzingData.builder().path("/blank-id/{id}").method(HttpMethod.PUT).build();

            ReflectionTestUtils.invokeMethod(fuzzer, "judgeStateDifference", putData, "/blank-id/1", before, after);

            Mockito.verify(listener).reportResultWarn(
                    Mockito.any(),
                    Mockito.eq(putData),
                    Mockito.eq(Reason.PUT_NOT_IDEMPOTENT.value()),
                    Mockito.contains("$.items[].name"));
        }
    }

    private static String buildOrderLinesWithSharedAccount(int count, boolean reversed, String hhmm,
                                                           int mutateId, int replaceId) {
        StringBuilder sb = new StringBuilder("{\"items\":[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            int rawId = reversed ? count - 1 - i : i;
            int id = rawId == replaceId ? count + 99 : rawId;
            int qty = rawId == mutateId ? 999 : rawId + 1;
            sb.append("{\"accountId\":\"shared\",\"id\":").append(id).append(",\"qty\":").append(qty)
                    .append(",\"timestamp\":\"2026-12-07T").append(hhmm).append(':')
                    .append(String.format("%02d", i % 60)).append("Z\"}");
        }
        return sb.append("]}").toString();
    }

    private static String buildOrderLines(int count, boolean reversed, String hhmm, int mutateId) {
        StringBuilder sb = new StringBuilder("{\"items\":[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            int id = reversed ? count - 1 - i : i;
            int qty = id == mutateId ? 999 : id + 1;
            sb.append("{\"id\":").append(id).append(",\"qty\":").append(qty)
                    .append(",\"timestamp\":\"2026-12-07T").append(hhmm).append(':')
                    .append(String.format("%02d", i % 60)).append("Z\"}");
        }
        return sb.append("]}").toString();
    }
}
