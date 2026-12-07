package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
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
    private static final AtomicInteger SEQ = new AtomicInteger();

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/items", PutIdempotencyFuzzerTest::handleVolatileItems);
        server.createContext("/notes", PutIdempotencyFuzzerTest::handleTruncatingNotes);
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
                reportingArguments, wfcAuthProvider, pool, filters, new SessionHealthMonitor(wfcAuthProvider));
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
}
