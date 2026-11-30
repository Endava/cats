package com.endava.cats.report.har;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.report.har.HarModels.HarArchive;
import com.endava.cats.report.har.HarModels.HarEntry;
import com.endava.cats.util.KeyValuePair;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import java.util.List;
import java.util.stream.Stream;

@QuarkusTest
class HarArchiveBuilderTest {

    @Test
    void shouldBuildSpecCompliantHar12SkippingOfflineLintersAndMaskingSecrets() {
        CatsTestCase postTest = new CatsTestCase();
        postTest.setTestId("Test 1");
        postTest.setFuzzer("HappyPath");
        postTest.setResult("success");
        postTest.setResultReason("All good");
        postTest.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("https://api.example.com/pets?tag=big+dog&apiKey=secret123#frag")
                .timestamp("Wed, 01 Jan 2025 12:00:00 GMT")
                .headers(List.of(
                        new KeyValuePair<>("Content-Type", "application/json; charset=utf-8"),
                        new KeyValuePair<>("Authorization", "Bearer raw-jwt-token"),
                        new KeyValuePair<>("X-Trace", "trace-1")))
                .payload("{\"name\":\"Rex\"}")
                .sendBody(true)
                .build());
        postTest.setResponse(CatsResponse.builder()
                .responseCode(302)
                .responseTimeInMs(42)
                .headers(List.of(
                        new KeyValuePair<>("Location", "https://api.example.com/pets/1"),
                        new KeyValuePair<>("Set-Cookie", "sid=abc"),
                        new KeyValuePair<>("Content-Type", "application/json")))
                .body("{\"id\":1}")
                .build());

        CatsTestCase transportError = new CatsTestCase();
        transportError.setTestId("Test 2");
        transportError.setFuzzer("HappyPath");
        transportError.setResult("error");
        transportError.setResultReason("Connection refused");
        transportError.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://api.example.com/health")
                .payload("{}")
                .build());
        transportError.setResponse(CatsResponse.builder()
                .responseCode(953)
                .responseTimeInMs(5000)
                .body("")
                .build());

        CatsTestCase offlineLinter = new CatsTestCase();
        offlineLinter.setTestId("Test 3");
        offlineLinter.setFuzzer("PathCaseLinter");
        offlineLinter.setResult("error");
        offlineLinter.setRequest(CatsRequest.empty());
        offlineLinter.setResponse(CatsResponse.empty());

        CatsTestCase emptyUrlTest = new CatsTestCase();
        emptyUrlTest.setTestId("Test 4");
        emptyUrlTest.setRequest(CatsRequest.builder().httpMethod("GET").url("http://empty").build());
        emptyUrlTest.setResponse(CatsResponse.empty());

        CatsTestCase emptyPathLinter = new CatsTestCase();
        emptyPathLinter.setTestId("Test 5");
        emptyPathLinter.setFuzzer("PathCaseLinter");
        emptyPathLinter.setRequest(CatsRequest.builder().httpMethod("GET").url("http://empty/pets").build());
        emptyPathLinter.setResponse(CatsResponse.empty());

        CatsTestCase httpsEmptyPathLinter = new CatsTestCase();
        httpsEmptyPathLinter.setTestId("Test 6");
        httpsEmptyPathLinter.setRequest(CatsRequest.builder().httpMethod("POST").url("https://empty/api/orders").build());
        httpsEmptyPathLinter.setResponse(CatsResponse.empty());

        HarArchive archive = HarArchiveBuilder.build(
                List.of(postTest, transportError, offlineLinter, emptyUrlTest, emptyPathLinter, httpsEmptyPathLinter),
                "15.1.0", new ReportingArguments());

        Assertions.assertThat(archive.log().version()).isEqualTo("1.2");
        Assertions.assertThat(archive.log().creator().name()).isEqualTo("CATS");
        Assertions.assertThat(archive.log().creator().version()).isEqualTo("15.1.0");
        Assertions.assertThat(archive.log().entries()).hasSize(2);

        HarEntry first = archive.log().entries().getFirst();
        Assertions.assertThat(first.startedDateTime()).isEqualTo("2025-01-01T12:00:00Z");
        Assertions.assertThat(first.time()).isEqualTo(42L);
        Assertions.assertThat(first.request().method()).isEqualTo("POST");
        Assertions.assertThat(first.request().url()).doesNotContain("secret123").contains("apiKey=$$APIKEY");
        Assertions.assertThat(first.request().headers())
                .anySatisfy(h -> {
                    Assertions.assertThat(h.name()).isEqualTo("Authorization");
                    Assertions.assertThat(h.value()).isEqualTo("$$Authorization");
                })
                .anySatisfy(h -> {
                    Assertions.assertThat(h.name()).isEqualTo("X-Trace");
                    Assertions.assertThat(h.value()).isEqualTo("trace-1");
                });
        Assertions.assertThat(first.request().queryString())
                .anySatisfy(q -> {
                    Assertions.assertThat(q.name()).isEqualTo("tag");
                    Assertions.assertThat(q.value()).isEqualTo("big dog");
                });
        Assertions.assertThat(first.request().postData()).isNotNull();
        Assertions.assertThat(first.request().postData().mimeType()).isEqualTo("application/json; charset=utf-8");
        Assertions.assertThat(first.request().postData().text()).isEqualTo("{\"name\":\"Rex\"}");
        Assertions.assertThat(first.request().bodySize()).isEqualTo("{\"name\":\"Rex\"}".length());
        Assertions.assertThat(first.request().headersSize()).isEqualTo(-1);

        Assertions.assertThat(first.response().status()).isEqualTo(302);
        Assertions.assertThat(first.response().statusText()).isEqualTo("Found");
        Assertions.assertThat(first.response().redirectURL()).isEqualTo("https://api.example.com/pets/1");
        Assertions.assertThat(first.response().headers())
                .anySatisfy(h -> {
                    Assertions.assertThat(h.name()).isEqualTo("Set-Cookie");
                    Assertions.assertThat(h.value()).isEqualTo("[REDACTED]");
                });
        Assertions.assertThat(first.response().content().text()).isEqualTo("{\"id\":1}");
        Assertions.assertThat(first.timings().waitTime()).isEqualTo(42L);
        Assertions.assertThat(first.cats().testId()).isEqualTo("Test 1");

        // Synthetic 9xx maps to status 0 + Connection/Transport Error; GET with placeholder {} omits postData
        HarEntry second = archive.log().entries().get(1);
        Assertions.assertThat(second.request().postData()).isNull();
        Assertions.assertThat(second.request().bodySize()).isZero();
        Assertions.assertThat(second.response().status()).isZero();
        Assertions.assertThat(second.response().statusText()).isEqualTo("Connection/Transport Error");

        // Serialized JSON uses _cats extension name and omits null postData
        String json = HarArchiveBuilder.toJson(archive);
        Assertions.assertThat(json).doesNotContain("raw-jwt-token", "secret123", "sid=abc");
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonObject secondJson = root.getAsJsonObject("log").getAsJsonArray("entries").get(1).getAsJsonObject();
        Assertions.assertThat(secondJson.has("_cats")).isTrue();
        Assertions.assertThat(secondJson.getAsJsonObject("request").has("postData")).isFalse();
    }

    @Test
    void shouldMaskSensitiveRequestAndResponseBodyFieldsAndCookieHeadersInHar() {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setFuzzer("HappyPath");
        tc.setResult("success");
        tc.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("https://api.example.com/auth/login")
                .headers(List.of(
                        new KeyValuePair<>("Content-Type", "application/json"),
                        new KeyValuePair<>("Cookie", "session=raw-cookie-val")))
                .payload("{\"username\":\"alice\",\"password\":\"super-secret-pass\",\"auth\":{\"clientSecret\":[\"cs-1\",\"cs-2\"]}}")
                .sendBody(true)
                .build());
        tc.setResponse(CatsResponse.builder()
                .responseCode(200)
                .responseTimeInMs(15)
                .headers(List.of(new KeyValuePair<>("Set-Cookie", "sid=resp-cookie-val")))
                .body("{\"username\":\"alice\",\"password\":\"echoed-pass\",\"accessToken\":\"tok-xyz\",\"auth\":{\"clientSecret\":\"echoed-cs\"}}")
                .build());

        HarArchive archive = HarArchiveBuilder.build(List.of(tc), "15.1.0", new ReportingArguments());
        HarEntry entry = archive.log().entries().getFirst();
        String json = HarArchiveBuilder.toJson(archive);

        Assertions.assertThat(json)
                .doesNotContain("super-secret-pass", "cs-1", "cs-2", "echoed-pass", "tok-xyz", "echoed-cs",
                        "raw-cookie-val", "resp-cookie-val");
        Assertions.assertThat(entry.request().postData().text())
                .contains("\"username\":\"alice\"", "$$password", "$$auth_clientSecret");
        Assertions.assertThat(entry.response().content().text())
                .contains("\"username\":\"alice\"", "[REDACTED]");
    }

    @Test
    void shouldPreserveBooleanAndNumericFieldsWhileMaskingStringSecretsAndExplicitMaskFields() {
        ReportingArguments reportingArguments = new ReportingArguments();
        new picocli.CommandLine(reportingArguments).parseArgs("--maskFields", "customTag,nested.pin");

        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setFuzzer("HappyPath");
        tc.setResult("success");
        tc.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("https://api.example.com/users")
                .payload("{\"passwordExpired\":false,\"tokenCount\":5,\"password\":\"s3cr3t\",\"customTag\":\"sensitive-tag\",\"nested\":{\"pin\":\"9876\"}}")
                .sendBody(true)
                .build());
        tc.setResponse(CatsResponse.builder()
                .responseCode(200)
                .responseTimeInMs(10)
                .body("{\"passwordExpired\":false,\"tokenCount\":5,\"password\":\"resp-s3cr3t\",\"customTag\":\"resp-tag\",\"nested\":{\"pin\":\"4321\"}}")
                .build());

        HarArchive archive = HarArchiveBuilder.build(List.of(tc), "15.1.0", reportingArguments);
        HarEntry entry = archive.log().entries().getFirst();

        JsonObject reqBody = JsonParser.parseString(entry.request().postData().text()).getAsJsonObject();
        Assertions.assertThat(reqBody.get("passwordExpired").getAsJsonPrimitive().isBoolean()).isTrue();
        Assertions.assertThat(reqBody.get("passwordExpired").getAsBoolean()).isFalse();
        Assertions.assertThat(reqBody.get("tokenCount").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(reqBody.get("tokenCount").getAsInt()).isEqualTo(5);
        Assertions.assertThat(reqBody.get("password").getAsString()).isEqualTo("$$password");
        Assertions.assertThat(reqBody.get("customTag").getAsString()).isEqualTo("$$customTag");
        Assertions.assertThat(reqBody.getAsJsonObject("nested").get("pin").getAsString()).isEqualTo("$$nested_pin");

        JsonObject respBody = JsonParser.parseString(entry.response().content().text()).getAsJsonObject();
        Assertions.assertThat(respBody.get("passwordExpired").getAsJsonPrimitive().isBoolean()).isTrue();
        Assertions.assertThat(respBody.get("tokenCount").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(respBody.get("password").getAsString()).isEqualTo("[REDACTED]");
        Assertions.assertThat(respBody.get("customTag").getAsString()).isEqualTo("[REDACTED]");
        Assertions.assertThat(respBody.getAsJsonObject("nested").get("pin").getAsString()).isEqualTo("[REDACTED]");
    }

    @Test
    void shouldStreamIdenticalHarJsonToWriter() throws Exception {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setFuzzer("HappyPath");
        tc.setResult("success");
        tc.setRequest(CatsRequest.builder().httpMethod("GET").url("https://api.example.com/items?bad=%ZZ&onlyKey").build());
        tc.setResponse(CatsResponse.builder().responseCode(200).responseTimeInMs(7)
                .jsonBody(JsonParser.parseString("{\"ok\":true}")).build());

        StringWriter writer = new StringWriter();
        HarArchiveBuilder.writeStreaming(writer, Stream.of(tc), "15.1.0", new ReportingArguments());

        JsonObject root = JsonParser.parseString(writer.toString()).getAsJsonObject();
        Assertions.assertThat(root.getAsJsonObject("log").get("version").getAsString()).isEqualTo("1.2");
        JsonObject entry = root.getAsJsonObject("log").getAsJsonArray("entries").get(0).getAsJsonObject();
        Assertions.assertThat(entry.getAsJsonObject("response").getAsJsonObject("content").get("text").getAsString())
                .isEqualTo("{\"ok\":true}");
    }
}
