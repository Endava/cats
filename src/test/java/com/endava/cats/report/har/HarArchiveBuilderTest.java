package com.endava.cats.report.har;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.report.har.HarModels.HarArchive;
import com.endava.cats.report.har.HarModels.HarCatsMetadata;
import com.endava.cats.report.har.HarModels.HarEntry;
import com.endava.cats.util.KeyValuePair;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import picocli.CommandLine;

import java.io.StringWriter;
import java.util.List;
import java.util.stream.Stream;

@QuarkusTest
class HarArchiveBuilderTest {

    @Test
    void shouldLeaveIdentityUnsetForLegacyHarMetadata() {
        var metadata = new HarCatsMetadata("Test 1", "HappyPath", "success", "Expected response");

        Assertions.assertThat(metadata)
                .isEqualTo(new HarCatsMetadata("Test 1", "HappyPath", "success", "Expected response", null));
    }

    @Test
    void shouldBuildHar12WithMaskedRequestDetails() {
        CatsTestCase postTest = createSamplePostTest();
        HarArchive archive = HarArchiveBuilder.build(List.of(postTest), "15.1.0", new ReportingArguments());

        Assertions.assertThat(archive.log().version()).isEqualTo("1.2");
        Assertions.assertThat(archive.log().creator().name()).isEqualTo("CATS");
        Assertions.assertThat(archive.log().creator().version()).isEqualTo("15.1.0");
        Assertions.assertThat(archive.log().entries()).hasSize(1);

        HarEntry first = archive.log().entries().getFirst();
        Assertions.assertThat(first.request().method()).isEqualTo("POST");
        Assertions.assertThat(first.request().url()).doesNotContain("secret123").contains("apiKey=$$APIKEY");
        Assertions.assertThat(first.request().headers())
                .anySatisfy(h -> Assertions.assertThat(h).extracting("name", "value").containsExactly("Authorization", "$$Authorization"))
                .anySatisfy(h -> Assertions.assertThat(h).extracting("name", "value").containsExactly("X-Trace", "trace-1"));
        Assertions.assertThat(first.request().queryString())
                .anySatisfy(q -> Assertions.assertThat(q).extracting("name", "value").containsExactly("tag", "big dog"));
        Assertions.assertThat(first.request().postData()).isNotNull();
        Assertions.assertThat(first.request().postData().mimeType()).isEqualTo("application/json; charset=utf-8");
        Assertions.assertThat(first.request().postData().text()).isEqualTo("{\"name\":\"Rex\"}");
        Assertions.assertThat(first.request().bodySize()).isEqualTo("{\"name\":\"Rex\"}".length());
        Assertions.assertThat(first.request().headersSize()).isEqualTo(-1);
    }

    @Test
    void shouldBuildHarEntryWithMaskedResponseDetailsAndTimings() {
        HarArchive archive = HarArchiveBuilder.build(List.of(createSamplePostTest()), "15.1.0", new ReportingArguments());
        HarEntry first = archive.log().entries().getFirst();

        Assertions.assertThat(first.startedDateTime()).isEqualTo("2025-01-01T12:00:00Z");
        Assertions.assertThat(first.time()).isEqualTo(42L);
        Assertions.assertThat(first.response().status()).isEqualTo(302);
        Assertions.assertThat(first.response().statusText()).isEqualTo("Found");
        Assertions.assertThat(first.response().redirectURL()).isEqualTo("https://api.example.com/pets/1");
        Assertions.assertThat(first.response().headers())
                .anySatisfy(h -> Assertions.assertThat(h).extracting("name", "value").containsExactly("Set-Cookie", "[REDACTED]"));
        Assertions.assertThat(first.response().content().text()).isEqualTo("{\"id\":1}");
        Assertions.assertThat(first.timings().waitTime()).isEqualTo(42L);
        Assertions.assertThat(first.cats().testId()).isEqualTo("Test 1");
    }

    @Test
    void shouldNormalizeBothIso8601AndLegacyRfc1123TimestampsToIsoUtc() {
        Assertions.assertThat(HarArchiveBuilder.toIso8601Utc("2026-12-17T14:22:01+02:00"))
                .isEqualTo("2026-12-17T12:22:01Z");
        Assertions.assertThat(HarArchiveBuilder.toIso8601Utc("Thu, 17 Dec 2026 12:22:01 GMT"))
                .isEqualTo("2026-12-17T12:22:01Z");
        Assertions.assertThat(HarArchiveBuilder.toIso8601Utc(CatsRequest.empty().getTimestamp()))
                .endsWith("Z");
    }

    @Test
    void shouldSkipOfflineLintersMapTransportErrorsAndSerializeCatsExtension() {
        CatsTestCase postTest = createSamplePostTest();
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

        Assertions.assertThat(archive.log().entries()).hasSize(2);
        HarEntry second = archive.log().entries().get(1);
        Assertions.assertThat(second.request().postData()).isNull();
        Assertions.assertThat(second.request().bodySize()).isZero();
        Assertions.assertThat(second.response().status()).isZero();
        Assertions.assertThat(second.response().statusText()).isEqualTo("Connection/Transport Error");

        String json = HarArchiveBuilder.toJson(archive);
        Assertions.assertThat(json).doesNotContain("raw-jwt-token", "secret123", "sid=abc");
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonObject secondJson = root.getAsJsonObject("log").getAsJsonArray("entries").get(1).getAsJsonObject();
        Assertions.assertThat(secondJson.has("_cats")).isTrue();
        Assertions.assertThat(secondJson.getAsJsonObject("request").has("postData")).isFalse();
    }

    private static CatsTestCase createSamplePostTest() {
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
        return postTest;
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
    void shouldEmitIntermediateRedirectHopsAndResolvedFinalUrlInHar() {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 9");
        tc.setFuzzer("HappyPath");
        tc.setResult("success");
        tc.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("https://api.example.com/items")
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .payload("{\"name\":\"book\"}")
                .sendBody(true)
                .build());
        tc.setResponse(CatsResponse.builder()
                .responseCode(200)
                .responseTimeInMs(25)
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .body("{\"ok\":true}")
                .redirectChain(List.of(
                        new RedirectHop(302, "POST", "https://api.example.com/items", "/items/"),
                        new RedirectHop(301, "GET", "https://api.example.com/items/", "/v2/items/")))
                .build());

        HarArchive archive = HarArchiveBuilder.build(List.of(tc), "15.6.0", new ReportingArguments());

        Assertions.assertThat(archive.log().entries()).hasSize(3);
        Assertions.assertThat(archive.log().entries().get(0).request().url()).isEqualTo("https://api.example.com/items");
        Assertions.assertThat(archive.log().entries().get(0).request().method()).isEqualTo("POST");
        Assertions.assertThat(archive.log().entries().get(0).response().status()).isEqualTo(302);
        Assertions.assertThat(archive.log().entries().get(0).response().redirectURL()).isEqualTo("/items/");

        Assertions.assertThat(archive.log().entries().get(1).request().url()).isEqualTo("https://api.example.com/items/");
        Assertions.assertThat(archive.log().entries().get(1).request().method()).isEqualTo("GET");
        Assertions.assertThat(archive.log().entries().get(1).response().status()).isEqualTo(301);

        Assertions.assertThat(archive.log().entries().get(2).request().url()).isEqualTo("https://api.example.com/v2/items/");
        Assertions.assertThat(archive.log().entries().get(2).request().method()).isEqualTo("GET");
        Assertions.assertThat(archive.log().entries().get(2).response().status()).isEqualTo(200);
    }

    @Test
    void shouldResolveQueryOnlyRedirectsWithRfc3986SemanticsAndHonorMaskHeadersLocationInHar() {
        ReportingArguments maskedArgs = new ReportingArguments();
        new CommandLine(maskedArgs).parseArgs("--maskHeaders=Location");
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 10");
        tc.setFuzzer("HappyPath");
        tc.setResult("success");
        tc.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://api.example.com/collection/item")
                .headers(List.of())
                .build());
        tc.setResponse(CatsResponse.builder()
                .responseCode(200)
                .responseTimeInMs(10)
                .headers(List.of())
                .body("{}")
                .redirectChain(List.of(new RedirectHop(302, "GET", "https://api.example.com/collection/item", "?page=2")))
                .build());

        HarArchive unmasked = HarArchiveBuilder.build(List.of(tc), "15.6.0", new ReportingArguments());
        Assertions.assertThat(unmasked.log().entries()).hasSize(2);
        Assertions.assertThat(unmasked.log().entries().get(1).request().url())
                .isEqualTo("https://api.example.com/collection/item?page=2");

        HarArchive masked = HarArchiveBuilder.build(List.of(tc), "15.6.0", maskedArgs);
        Assertions.assertThat(masked.log().entries().get(0).response().redirectURL()).isEqualTo("[REDACTED]");
    }

    @Test
    void shouldNotReattachDiscardedPostBodyAfter303FollowedBy307InHar() {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 11");
        tc.setFuzzer("HappyPath");
        tc.setResult("success");
        tc.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("https://api.example.com/submit")
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .payload("{\"order\":1}")
                .sendBody(true)
                .build());
        tc.setResponse(CatsResponse.builder()
                .responseCode(200)
                .responseTimeInMs(20)
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .body("{\"done\":true}")
                .redirectChain(List.of(
                        new RedirectHop(303, "POST", "https://api.example.com/submit", "/status"),
                        new RedirectHop(307, "GET", "https://api.example.com/status", "/status/final")))
                .build());

        HarArchive archive = HarArchiveBuilder.build(List.of(tc), "15.6.0", new ReportingArguments());

        Assertions.assertThat(archive.log().entries()).hasSize(3);
        Assertions.assertThat(archive.log().entries().get(0).request().method()).isEqualTo("POST");
        Assertions.assertThat(archive.log().entries().get(0).request().postData()).isNotNull();

        Assertions.assertThat(archive.log().entries().get(1).request().method()).isEqualTo("GET");
        Assertions.assertThat(archive.log().entries().get(1).request().postData()).isNull();

        Assertions.assertThat(archive.log().entries().get(2).request().method()).isEqualTo("GET");
        Assertions.assertThat(archive.log().entries().get(2).request().url()).isEqualTo("https://api.example.com/status/final");
        Assertions.assertThat(archive.log().entries().get(2).request().postData()).isNull();
        Assertions.assertThat(archive.log().entries().get(2).request().headers())
                .noneMatch(h -> "Content-Type".equalsIgnoreCase(h.name()));
    }

    @Test
    void shouldPreserveGetBodyAcross302AndAttributeLaterHopTimeoutToDestinationInHar() {
        CatsTestCase getWithBody = new CatsTestCase();
        getWithBody.setTestId("Test 12");
        getWithBody.setFuzzer("HappyPath");
        getWithBody.setResult("success");
        getWithBody.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://api.example.com/search")
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .payload("{\"q\":\"cats\"}")
                .sendBody(true)
                .build());
        getWithBody.setResponse(CatsResponse.builder()
                .responseCode(200)
                .responseTimeInMs(12)
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .body("{\"hits\":1}")
                .redirectChain(List.of(new RedirectHop(302, "GET", "https://api.example.com/search", "/search/v2")))
                .build());

        HarArchive getArchive = HarArchiveBuilder.build(List.of(getWithBody), "15.6.0", new ReportingArguments());
        Assertions.assertThat(getArchive.log().entries()).hasSize(2);
        Assertions.assertThat(getArchive.log().entries().get(1).request().url()).isEqualTo("https://api.example.com/search/v2");
        Assertions.assertThat(getArchive.log().entries().get(1).request().postData()).isNotNull();
        Assertions.assertThat(getArchive.log().entries().get(1).request().postData().text()).isEqualTo("{\"q\":\"cats\"}");

        CatsTestCase timedOutHop = new CatsTestCase();
        timedOutHop.setTestId("Test 13");
        timedOutHop.setFuzzer("HappyPath");
        timedOutHop.setResult("error");
        timedOutHop.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://api.example.com/start")
                .headers(List.of())
                .build());
        timedOutHop.setResponse(CatsResponse.builder()
                .responseCode(954)
                .responseTimeInMs(1000)
                .headers(List.of())
                .body("{\"notAJson\":\"read timeout\"}")
                .redirectChain(List.of(new RedirectHop(302, "GET", "https://api.example.com/start", "/slow-dest")))
                .build());

        HarArchive timeoutArchive = HarArchiveBuilder.build(List.of(timedOutHop), "15.6.0", new ReportingArguments());
        Assertions.assertThat(timeoutArchive.log().entries()).hasSize(2);
        Assertions.assertThat(timeoutArchive.log().entries().get(0).request().url()).isEqualTo("https://api.example.com/start");
        Assertions.assertThat(timeoutArchive.log().entries().get(0).response().status()).isEqualTo(302);
        Assertions.assertThat(timeoutArchive.log().entries().get(1).request().url()).isEqualTo("https://api.example.com/slow-dest");
        Assertions.assertThat(timeoutArchive.log().entries().get(1).response().status()).isZero();
    }

    @Test
    void shouldPreserveBooleanAndNumericFieldsWhileMaskingStringSecretsAndExplicitMaskFields() {
        ReportingArguments reportingArguments = new ReportingArguments();
        new CommandLine(reportingArguments).parseArgs("--maskFields", "customTag,nested.pin");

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

    @Test
    void shouldExportRawRequestTargetInHarWhileMaskingSensitiveQueryParams() {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 99");
        tc.setFuzzer("PathNormalizationAclBypass");
        tc.setResult("error");
        tc.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://api.example.com/v1/admin/users?api_key=SECRET&role=admin")
                .rawRequestTarget("/v1/cats-pub/..;/admin/users?api_key=SECRET&role=admin")
                .build());
        tc.setResponse(CatsResponse.builder().responseCode(200).responseTimeInMs(5).body("{}").build());

        HarArchive archive = HarArchiveBuilder.build(List.of(tc), "15.6.1", new ReportingArguments());
        HarEntry entry = archive.log().entries().getFirst();

        Assertions.assertThat(entry.request().url())
                .isEqualTo("https://api.example.com/v1/cats-pub/..;/admin/users?role=admin&api_key=$$API_KEY");
    }

    @Test
    void shouldHandleFormBodiesArraysMalformedJsonNullResponseAndShowSecrets() {
        CatsTestCase formCase = new CatsTestCase();
        formCase.setTestId("Test 10");
        formCase.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("https://api.example.com/oauth/token")
                .timestamp("2025-05-01T10:15:30+02:00")
                .headers(List.of(
                        new KeyValuePair<>("Authorization", "$$ALREADY_MASKED"),
                        new KeyValuePair<>("X-Null", null),
                        new KeyValuePair<>(" ", "ignored")))
                .payload("grant_type=client_credentials&client_secret=my-form-secret&token=$$EXISTING&bareflag")
                .sendBody(true)
                .build());
        formCase.setResponse(CatsResponse.builder()
                .responseCode(200)
                .responseTimeInMs(5)
                .responseContentType("text/plain")
                .headers(List.of(
                        new KeyValuePair<>("Set-Cookie", "[REDACTED]"),
                        new KeyValuePair<>("X-Ok", "yes")))
                .body("[{\"password\":\"arr-secret\",\"count\":1}]")
                .build());

        HarEntry formEntry = HarArchiveBuilder.toEntry(formCase, null).orElseThrow();
        Assertions.assertThat(formEntry.startedDateTime()).isEqualTo("2025-05-01T08:15:30Z");
        Assertions.assertThat(formEntry.request().postData().text())
                .doesNotContain("my-form-secret")
                .contains("client_secret=$$client_secret", "token=$$EXISTING", "bareflag");
        Assertions.assertThat(formEntry.response().content().mimeType()).isEqualTo("text/plain");
        Assertions.assertThat(formEntry.response().content().text()).doesNotContain("arr-secret").contains("[REDACTED]");

        CatsTestCase malformedAndNullResp = new CatsTestCase();
        malformedAndNullResp.setRequest(CatsRequest.builder()
                .httpMethod("GET")
                .url("https://api.example.com/raw")
                .timestamp("not-a-date")
                .payload("{broken-json")
                .sendBody(true)
                .build());
        malformedAndNullResp.setResponse(null);
        HarEntry nullRespEntry = HarArchiveBuilder.toEntry(malformedAndNullResp, new ReportingArguments()).orElseThrow();
        Assertions.assertThat(nullRespEntry.request().postData().text()).isEqualTo("{broken-json");
        Assertions.assertThat(nullRespEntry.response().status()).isZero();

        ReportingArguments showSecretsArgs = new ReportingArguments();
        new CommandLine(showSecretsArgs).parseArgs("--showSecrets");
        HarEntry unmasked = HarArchiveBuilder.toEntry(formCase, showSecretsArgs).orElseThrow();
        Assertions.assertThat(unmasked.request().postData().text()).contains("my-form-secret");
    }

    @Test
    void shouldHandleQueryStringAndHttpExchangeEdgeCases() {
        Assertions.assertThat(HarArchiveBuilder.hasHttpExchange(null)).isFalse();
        CatsTestCase noRequest = new CatsTestCase();
        noRequest.setRequest(null);
        Assertions.assertThat(HarArchiveBuilder.hasHttpExchange(noRequest)).isFalse();
        CatsTestCase naMethod = new CatsTestCase();
        naMethod.setRequest(CatsRequest.builder().httpMethod("N/A").url("https://api.example.com/x").build());
        Assertions.assertThat(HarArchiveBuilder.hasHttpExchange(naMethod)).isFalse();
        CatsTestCase emptyQuery = new CatsTestCase();
        emptyQuery.setRequest(CatsRequest.builder().httpMethod("GET").url("https://empty?a=1").build());
        Assertions.assertThat(HarArchiveBuilder.hasHttpExchange(emptyQuery)).isFalse();

        Assertions.assertThat(HarArchiveBuilder.parseQueryString(null)).isEmpty();
        Assertions.assertThat(HarArchiveBuilder.parseQueryString("https://api.example.com/x")).isEmpty();
        Assertions.assertThat(HarArchiveBuilder.parseQueryString("https://api.example.com/x?")).isEmpty();
        Assertions.assertThat(HarArchiveBuilder.parseQueryString("https://api.example.com/x?#frag")).isEmpty();
        Assertions.assertThat(HarArchiveBuilder.parseQueryString("https://api.example.com/x?a=1&&b=2")).hasSize(2);
    }

    @ParameterizedTest
    @CsvSource({"200,OK", "404,Not Found", "422,Unprocessable Content", "500,Internal Server Error", "999,''"})
    void shouldResolveStandardAndUnknownHttpReasonPhrases(int status, String expected) {
        Assertions.assertThat(HarArchiveBuilder.reasonPhrase(status)).isEqualTo(expected);
    }
}
