package com.endava.cats.io;

import com.endava.cats.model.RedirectHop;
import com.endava.cats.model.RedirectStopReason;
import io.quarkus.test.junit.QuarkusTest;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import org.apache.commons.lang3.SerializationUtils;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@QuarkusTest
class HttpRedirectHandlerTest {

    @ParameterizedTest
    @CsvSource({
            "http://api.example.com/a, http://api.example.com/b, NONE",
            "https://api.example.com/a, https://api.example.com:443/b, NONE",
            "http://api.example.com/a, https://api.example.com/b, NONE",
            "https://api.example.com/a, http://api.example.com/b, PROTOCOL_DOWNGRADE_BLOCKED",
            "http://api.example.com:8080/a, https://api.example.com:8443/b, CROSS_ORIGIN_BLOCKED",
            "http://api.example.com:8080/a, http://api.example.com:9090/b, CROSS_ORIGIN_BLOCKED",
            "http://api.example.com/a, http://evil.example.com/b, CROSS_ORIGIN_BLOCKED",
            "http://api.example.com/a, http://user:pass@api.example.com/b, CROSS_ORIGIN_BLOCKED"
    })
    void shouldEvaluateOriginPolicy(String from, String to, RedirectStopReason expected) {
        RedirectStopReason result = HttpRedirectHandler.evaluateOriginPolicy(HttpUrl.get(from), HttpUrl.get(to));
        Assertions.assertThat(result).isEqualTo(expected);
    }

    @Test
    void shouldRewritePostToGetAndStripBodyHeadersOn301And302And303() {
        Request original = new Request.Builder()
                .url("http://api.example.com/items")
                .header("Content-Type", "application/json")
                .header("X-API-Key", "secret")
                .post(RequestBody.create("{\"name\":\"a\"}", MediaType.parse("application/json")))
                .build();

        for (int status : List.of(301, 302, 303)) {
            Request followUp = HttpRedirectHandler.buildFollowUpRequest(original, HttpUrl.get("http://api.example.com/items/"), status);
            Assertions.assertThat(followUp.method()).isEqualTo("GET");
            Assertions.assertThat(followUp.body()).isNull();
            Assertions.assertThat(followUp.header("Content-Type")).isNull();
            Assertions.assertThat(followUp.header("X-API-Key")).isEqualTo("secret");
        }
    }

    @Test
    void shouldPreserveMethodAndBodyOn307And308AndStripHostOnTlsUpgrade() {
        RequestBody body = RequestBody.create("{\"name\":\"a\"}", MediaType.parse("application/json"));
        Request original = new Request.Builder()
                .url("http://api.example.com/items")
                .header("Host", "api.example.com:80")
                .header("Content-Type", "application/json")
                .post(body)
                .build();

        for (int status : List.of(307, 308)) {
            Request followUp = HttpRedirectHandler.buildFollowUpRequest(original, HttpUrl.get("https://api.example.com/items/"), status);
            Assertions.assertThat(followUp.method()).isEqualTo("POST");
            Assertions.assertThat(followUp.body()).isSameAs(body);
            Assertions.assertThat(followUp.header("Content-Type")).isEqualTo("application/json");
            Assertions.assertThat(followUp.header("Host")).isNull();
        }
    }

    @Test
    void shouldPreserveHeadOn303() {
        Request original = new Request.Builder()
                .url("http://api.example.com/items")
                .head()
                .build();

        Request followUp = HttpRedirectHandler.buildFollowUpRequest(original, HttpUrl.get("http://api.example.com/items/"), 303);
        Assertions.assertThat(followUp.method()).isEqualTo("HEAD");
        Assertions.assertThat(followUp.body()).isNull();
    }

    @Test
    void shouldMatchOkHttpMethodPreservationForPropfindAndQuery() {
        RequestBody body = RequestBody.create("<d:propfind/>", MediaType.parse("application/xml"));
        Request propfind = new Request.Builder().url("http://api.example.com/dav").method("PROPFIND", body).build();
        Request query = new Request.Builder().url("http://api.example.com/search").method("QUERY", body).build();

        for (int status : List.of(301, 302, 303)) {
            Request nextPropfind = HttpRedirectHandler.buildFollowUpRequest(propfind, HttpUrl.get("http://api.example.com/dav/"), status);
            Assertions.assertThat(nextPropfind.method()).isEqualTo("PROPFIND");
            Assertions.assertThat(nextPropfind.body()).isSameAs(body);
        }
        for (int status : List.of(301, 302)) {
            Request nextQuery = HttpRedirectHandler.buildFollowUpRequest(query, HttpUrl.get("http://api.example.com/search/"), status);
            Assertions.assertThat(nextQuery.method()).isEqualTo("QUERY");
            Assertions.assertThat(nextQuery.body()).isSameAs(body);
        }
        Request queryOn303 = HttpRedirectHandler.buildFollowUpRequest(query, HttpUrl.get("http://api.example.com/search/"), 303);
        Assertions.assertThat(queryOn303.method()).isEqualTo("GET");
        Assertions.assertThat(queryOn303.body()).isNull();
    }

    @Test
    void shouldDetectSelfAndMultiHopRedirectLoops() throws IOException {
        Request initial = new Request.Builder().url("http://api.example.com/a").get().build();
        AtomicInteger calls = new AtomicInteger();

        HttpRedirectHandler.RedirectExecution execution = HttpRedirectHandler.execute(initial, 10, 0, (req, _) -> {
            calls.incrementAndGet();
            String location = req.url().encodedPath().equals("/a") ? "/b" : "/a";
            return redirectResponse(req, 302, location);
        });

        try (Response finalResp = execution.finalResponse()) {
            Assertions.assertThat(finalResp.code()).isEqualTo(302);
            Assertions.assertThat(finalResp.header("Location")).isEqualTo("/a");
            Assertions.assertThat(execution.stopReason()).isEqualTo(RedirectStopReason.REDIRECT_LOOP);
            Assertions.assertThat(execution.redirectChain()).hasSize(1);
            Assertions.assertThat(execution.redirectChain().getFirst().location()).isEqualTo("/b");
            Assertions.assertThat(calls.get()).isEqualTo(2);
        }
    }

    @Test
    void shouldStopWhenMaxRedirectsExceeded() throws IOException {
        Request initial = new Request.Builder().url("http://api.example.com/step0").get().build();
        AtomicInteger calls = new AtomicInteger();

        HttpRedirectHandler.RedirectExecution execution = HttpRedirectHandler.execute(initial, 2, 0, (req, _) -> {
            int n = calls.incrementAndGet();
            return redirectResponse(req, 302, "/step" + n);
        });

        try (Response finalResp = execution.finalResponse()) {
            Assertions.assertThat(finalResp.code()).isEqualTo(302);
            Assertions.assertThat(finalResp.header("Location")).isEqualTo("/step3");
            Assertions.assertThat(execution.stopReason()).isEqualTo(RedirectStopReason.MAX_REDIRECTS_EXCEEDED);
            Assertions.assertThat(execution.redirectChain()).hasSize(2);
            Assertions.assertThat(calls.get()).isEqualTo(3);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"file:///etc/passwd", "javascript:alert(1); // space", "gopher://127.0.0.1:6379/_INFO"})
    void shouldBlockNonHttpSchemeRedirects(String maliciousLocation) throws IOException {
        Request initial = new Request.Builder().url("http://api.example.com/start").get().build();
        List<String> executedUrls = new ArrayList<>();

        HttpRedirectHandler.RedirectExecution execution = HttpRedirectHandler.execute(initial, 5, 0, (req, _) -> {
            executedUrls.add(req.url().toString());
            return redirectResponse(req, 302, maliciousLocation);
        });

        try (Response finalResp = execution.finalResponse()) {
            Assertions.assertThat(finalResp.code()).isEqualTo(302);
            Assertions.assertThat(execution.stopReason()).isEqualTo(RedirectStopReason.CROSS_ORIGIN_BLOCKED);
            Assertions.assertThat(executedUrls).containsExactly("http://api.example.com/start");
        }
    }

    @Test
    void shouldTimeoutBeforeContactingNextHopWithoutRecordingUncontactedDestination() {
        Request initial = new Request.Builder().url("http://api.example.com/slow").get().build();
        AtomicLong elapsedMillis = new AtomicLong();
        List<String> contactedPaths = new ArrayList<>();
        HttpRedirectHandler.HopExecutor executeHop = (request, _) -> {
            contactedPaths.add(request.url().encodedPath());
            elapsedMillis.set(1_100L);
            return redirectResponse(request, 302, "/next");
        };

        Assertions.assertThatThrownBy(() ->
                        HttpRedirectHandler.execute(initial, 5, 1, elapsedMillis::get, _ -> {}, executeHop))
                .isExactlyInstanceOf(InterruptedIOException.class)
                .hasMessage("timeout");
        Assertions.assertThat(contactedPaths).containsExactly("/slow");
    }

    @Test
    void shouldPreservePreviousHopWhenSecondHopFailsAfterBeingContacted() {
        Request initial = new Request.Builder().url("http://api.example.com/start").get().build();

        Assertions.assertThatThrownBy(() -> HttpRedirectHandler.execute(initial, 5, 10, (req, _) -> {
            if (req.url().encodedPath().equals("/start")) {
                return redirectResponse(req, 302, "/dest");
            }
            throw new InterruptedIOException("timeout");
        })).isInstanceOf(HttpRedirectHandler.RedirectHopException.class)
                .hasCauseInstanceOf(InterruptedIOException.class)
                .satisfies(ex -> Assertions.assertThat(((HttpRedirectHandler.RedirectHopException) ex).getRedirectChain())
                        .singleElement()
                        .satisfies(hop -> {
                            Assertions.assertThat(hop.statusCode()).isEqualTo(302);
                            Assertions.assertThat(hop.location()).isEqualTo("/dest");
                        }));
    }

    @Test
    void shouldSerializeCompletedRedirectHopsWithTheException() {
        var hop = new RedirectHop(302, "GET", "http://api.example.com/start", "/dest");
        var failure = new HttpRedirectHandler.RedirectHopException(new InterruptedIOException("timeout"), List.of(hop));

        var restored = SerializationUtils.clone(failure);

        Assertions.assertThat(restored).hasMessage("timeout").hasCauseInstanceOf(InterruptedIOException.class);
        Assertions.assertThat(restored.getRedirectChain()).containsExactly(hop);
    }

    @Test
    void shouldAccountForIntermediateResponseCloseTimeInCallTimeoutBudget() {
        Request initial = new Request.Builder().url("http://api.example.com/slow-close").get().build();
        AtomicLong networkNanos = new AtomicLong();

        Assertions.assertThatThrownBy(() -> HttpRedirectHandler.execute(initial, 5, 1,
                () -> TimeUnit.NANOSECONDS.toMillis(networkNanos.get()),
                networkNanos::addAndGet,
                (req, _) -> new Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Redirect")
                        .header("Location", "/next")
                        .body(new ResponseBody() {
                            @Override
                            public MediaType contentType() {
                                return MediaType.parse("text/plain");
                            }

                            @Override
                            public long contentLength() {
                                return 0;
                            }

                            @Override
                            public BufferedSource source() {
                                return new Buffer();
                            }

                            @Override
                            public void close() {
                                try {
                                    Thread.sleep(1_100);
                                } catch (InterruptedException _) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        })
                        .build()))
                .isInstanceOf(InterruptedIOException.class)
                .hasMessage("timeout");
    }

    private static Response redirectResponse(Request request, int code, String location) {
        return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Redirect")
                .header("Location", location)
                .body(ResponseBody.create("", MediaType.parse("text/plain")))
                .build();
    }
}
