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
}
