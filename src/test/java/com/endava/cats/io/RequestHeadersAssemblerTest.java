package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ContentTypeUtils;
import com.endava.cats.util.HttpHeaders;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class RequestHeadersAssemblerTest {
    private ApiArguments apiArguments;
    private AuthArguments authArguments;
    private FilesArguments filesArguments;
    private ProcessingArguments processingArguments;
    private RuntimeResourcePool pool;
    private RequestHeadersAssembler assembler;

    @BeforeEach
    void setup() {
        apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080");
        authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "filterArguments", new FilterArguments());
        filesArguments = new FilesArguments();
        processingArguments = new ProcessingArguments();
        pool = new RuntimeResourcePool(processingArguments, filesArguments);
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        assembler = new RequestHeadersAssembler(
                new RequestHeadersAssembler.Arguments(apiArguments, authArguments, filesArguments, processingArguments),
                new RequestHeadersAssembler.Observers(new ReportingArguments(), listener, pool),
                () -> null,
                () -> null);
    }

    @ParameterizedTest
    @CsvSource({"content-length", "Content-Length"})
    void shouldNotSendTheGeneratedValueOfADeclaredContentLengthHeader(String headerName) {
        ServiceData data = withDeclaredHeader(headerName).build();

        Assertions.assertThat(assembler.buildHeaders(data, "application/json"))
                .noneMatch(header -> HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(header.getKey()));
    }

    @Test
    void shouldKeepContentLengthWhenFuzzedProtectedOrSuppliedByTheUser() {
        ServiceData fuzzed = withDeclaredHeader("Content-Length").mutationTargets(Set.of(RequestTarget.header("content-length"))).build();
        ServiceData setInFlowStep = withDeclaredHeader("Content-Length").protectedHeaders(Set.of("content-length")).build();
        Assertions.assertThat(contentLengths(fuzzed)).containsExactly("83");
        Assertions.assertThat(contentLengths(setInFlowStep)).containsExactly("83");

        ReflectionTestUtils.setField(filesArguments, "headers", Map.of("/items", Map.of("Content-Length", "7")));
        Assertions.assertThat(contentLengths(withDeclaredHeader("content-length").build())).containsExactly("7");
        Assertions.assertThat(contentLengths(withDeclaredHeader("X-Other").build())).containsExactly("7");
    }

    private List<String> contentLengths(ServiceData data) {
        return assembler.buildHeaders(data, "application/json").stream()
                .filter(header -> HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(header.getKey()))
                .map(header -> String.valueOf(header.getValue())).toList();
    }

    private static ServiceData.ServiceDataBuilder withDeclaredHeader(String headerName) {
        return ServiceData.builder().relativePath("/items").contractPath("/items").httpMethod(HttpMethod.POST)
                .headers(Set.of(CatsHeader.from(headerName, "83", true, null))).contentType("application/json");
    }

    @Test
    void shouldApplyWildcardAcceptFallbackProtectedSkippedBasicAuthAndRfc7396PatchContentType() {
        ReflectionTestUtils.setField(authArguments, "basicAuth", "alice:secret");
        ReflectionTestUtils.setField(processingArguments, "rfc7396", true);
        ReflectionTestUtils.setField(filesArguments, "headers", Map.of("/items", Map.of("X-Protected", "override", "X-User", "val")));

        ServiceData data = ServiceData.builder()
                .relativePath("/items")
                .contractPath("/items")
                .httpMethod(HttpMethod.PATCH)
                .headers(Set.of(CatsHeader.from("X-Protected", "kept", false, null)))
                .protectedHeaders(Set.of("X-Protected"))
                .skippedHeaders(Set.of("X-User"))
                .acceptHeader("text/plain")
                .contentType("application/json")
                .build();

        pool.recordWildcardAcceptFallback("http://localhost:8080", data);
        List<KeyValuePair<String, Object>> headers = assembler.buildHeaders(data, "application/json");

        Assertions.assertThat(headers).filteredOn(h -> HttpHeaders.ACCEPT.equalsIgnoreCase(h.getKey()))
                .extracting(KeyValuePair::getValue).containsExactly(ContentTypeUtils.WILDCARD_MEDIA_TYPE);
        Assertions.assertThat(headers).filteredOn(h -> HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(h.getKey()))
                .extracting(KeyValuePair::getValue).containsExactly(JsonUtils.JSON_PATCH);
        Assertions.assertThat(headers).filteredOn(h -> "X-Protected".equalsIgnoreCase(h.getKey()))
                .extracting(KeyValuePair::getValue).containsExactly("kept");
        Assertions.assertThat(headers)
                .noneMatch(h -> "X-User".equalsIgnoreCase(h.getKey()))
                .anyMatch(h -> "Authorization".equalsIgnoreCase(h.getKey()));
    }

    @Test
    void shouldRespectControlledAcceptHeadersAndReplaceNonWildcardAccept() {
        ServiceData fuzzedAccept = ServiceData.builder()
                .relativePath("/items").contractPath("/items").httpMethod(HttpMethod.GET)
                .headers(Set.of()).mutationTarget(RequestTarget.header(HttpHeaders.ACCEPT)).build();
        Assertions.assertThat(assembler.isAcceptHeaderControlled(fuzzedAccept)).isTrue();

        CatsRequest request = CatsRequest.builder()
                .headers(List.of(
                        new KeyValuePair<>("accept", "text/plain"),
                        new KeyValuePair<>("X-Keep", "1")))
                .build();
        Assertions.assertThat(assembler.hasNonWildcardAcceptHeader(request)).isTrue();

        List<KeyValuePair<String, Object>> replaced = assembler.replaceAcceptWithWildcard(request.getHeaders());
        Assertions.assertThat(replaced)
                .extracting(KeyValuePair::getKey, KeyValuePair::getValue)
                .containsExactly(
                        Assertions.tuple("X-Keep", "1"),
                        Assertions.tuple(HttpHeaders.ACCEPT, ContentTypeUtils.WILDCARD_MEDIA_TYPE));
    }

    @Test
    void shouldHandleNullHeadersAndNullSkippedHeadersWithoutNpe() {
        ServiceData data = ServiceData.builder()
                .relativePath("/null-safe")
                .contractPath("/null-safe")
                .httpMethod(HttpMethod.GET)
                .headers(null)
                .skippedHeaders(null)
                .contentType("application/json")
                .build();

        List<KeyValuePair<String, Object>> headers = assembler.buildHeaders(data, "application/json");
        Assertions.assertThat(headers).anyMatch(h -> HttpHeaders.ACCEPT.equalsIgnoreCase(h.getKey()));
        Assertions.assertThat(assembler.hasConfiguredAuthentication(data)).isFalse();
    }

    @Test
    void shouldEmitAndMergeDeclaredCookiesWithUserAndWfcAuthPrecedence() {
        ServiceData onlyDeclared = ServiceData.builder()
                .relativePath("/avtaler").contractPath("/avtaler").httpMethod(HttpMethod.GET)
                .cookies(List.of(
                        CatsHeader.from("innlogget-part", "DELTAKER", true, null),
                        CatsHeader.from("prefs", "a;b\r\nc", false, null)))
                .contentType("application/json")
                .build();

        List<KeyValuePair<String, Object>> declaredHeaders = assembler.buildHeaders(onlyDeclared, "application/json");
        Assertions.assertThat(declaredHeaders)
                .filteredOn(h -> HttpHeaders.COOKIE.equalsIgnoreCase(h.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly("innlogget-part=DELTAKER; prefs=abc");
        Assertions.assertThat(assembler.hasConfiguredAuthentication(onlyDeclared)).isFalse();

        ReflectionTestUtils.setField(filesArguments, "headers",
                Map.of("/avtaler", Map.of("Cookie", "JSESSIONID=sess123; innlogget-part=VEILEDER")));
        List<KeyValuePair<String, Object>> mergedHeaders = assembler.buildHeaders(onlyDeclared, "application/json");
        Assertions.assertThat(mergedHeaders)
                .filteredOn(h -> HttpHeaders.COOKIE.equalsIgnoreCase(h.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly("JSESSIONID=sess123; innlogget-part=VEILEDER; prefs=abc");
        Assertions.assertThat(assembler.hasConfiguredCookieHeader(onlyDeclared)).isTrue();

        ServiceData duplicateCookies = ServiceData.builder()
                .relativePath("/dup").contractPath("/dup").httpMethod(HttpMethod.GET)
                .headers(List.of(
                        CatsHeader.from("Cookie", "a=1", false, null),
                        CatsHeader.from("cookie", "b=2", false, null)))
                .cookies(List.of(CatsHeader.from("c", " 3\0 ", true, null)))
                .contentType("application/json")
                .build();
        Assertions.assertThat(assembler.buildHeaders(duplicateCookies, "application/json"))
                .filteredOn(h -> HttpHeaders.COOKIE.equalsIgnoreCase(h.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly("a=1; b=2; c=3");
    }

    @Test
    void shouldNotInjectDeclaredCookiesWhenCookieHeaderIsSkippedProtectedOrFuzzed() {
        List<CatsHeader> declared = List.of(CatsHeader.from("innlogget-part", "DELTAKER", true, null));

        ServiceData skipped = ServiceData.builder()
                .relativePath("/avtaler").contractPath("/avtaler").httpMethod(HttpMethod.GET)
                .cookies(declared).skippedHeaders(Set.of("cookie")).contentType("application/json").build();
        Assertions.assertThat(assembler.buildHeaders(skipped, "application/json"))
                .noneMatch(h -> HttpHeaders.COOKIE.equalsIgnoreCase(h.getKey()));

        ServiceData protectedCookie = ServiceData.builder()
                .relativePath("/avtaler").contractPath("/avtaler").httpMethod(HttpMethod.GET)
                .headers(Set.of(CatsHeader.from("Cookie", "custom=1", false, null)))
                .cookies(declared).protectedHeaders(Set.of("Cookie")).contentType("application/json").build();
        Assertions.assertThat(assembler.buildHeaders(protectedCookie, "application/json"))
                .filteredOn(h -> HttpHeaders.COOKIE.equalsIgnoreCase(h.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly("custom=1");

        ServiceData fuzzedCookie = ServiceData.builder()
                .relativePath("/avtaler").contractPath("/avtaler").httpMethod(HttpMethod.GET)
                .headers(Set.of(CatsHeader.from("Cookie", "fuzzed=bad", false, null)))
                .cookies(declared).mutationTarget(RequestTarget.header("Cookie")).contentType("application/json").build();
        Assertions.assertThat(assembler.buildHeaders(fuzzedCookie, "application/json"))
                .filteredOn(h -> HttpHeaders.COOKIE.equalsIgnoreCase(h.getKey()))
                .extracting(KeyValuePair::getValue)
                .containsExactly("fuzzed=bad");
    }
}
