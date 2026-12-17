package com.endava.cats.report;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

@QuarkusTest
class RequestFingerprintTest {

    @Test
    void shouldIgnoreTheServerAddressAndGeneratedReferences() {
        var first = request("POST", "http://localhost:8080/orders/9f1c2a4e-1b2c-4d5e-8f90-1234567890ab?x=1",
                "{\"name\":\"a\",\"at\":\"2026-12-16T10:00:00Z\"}");
        var second = request("post", "https://staging:9443/orders/0a1b2c3d-4e5f-4a6b-8c7d-0123456789ef?x=1",
                "{\"name\":\"a\",\"at\":\"2026-12-17T11:22:33Z\"}");
        Assertions.assertThat(RequestFingerprint.of(first)).hasSize(16).isEqualTo(RequestFingerprint.of(second));
    }

    @Test
    void shouldDistinguishNumbersMethodsQueriesAndPayloads() {
        String base = RequestFingerprint.of(request("GET", "http://h/owners/12?x=1", ""));
        Assertions.assertThat(base)
                .isNotEqualTo(RequestFingerprint.of(request("GET", "http://h/owners/13?x=1", "")))
                .isNotEqualTo(RequestFingerprint.of(request("DELETE", "http://h/owners/12?x=1", "")))
                .isNotEqualTo(RequestFingerprint.of(request("GET", "http://h/owners/12?x=2", "")))
                .isNotEqualTo(RequestFingerprint.of(request("GET", "http://h/owners/12?x=1", "{}")));
    }

    @Test
    void shouldReturnNullWithoutARequest() {
        Assertions.assertThat(RequestFingerprint.of((CatsRequest) null)).isNull();
        Assertions.assertThat(RequestFingerprint.of((CatsTestCase) null)).isNull();
        var withoutProvenance = JsonUtils.GSON.fromJson("{\"request\":{\"httpMethod\":\"GET\",\"url\":\"http://h/x\"},\"requestProvenance\":null}",
                CatsTestCase.class);
        Assertions.assertThat(RequestFingerprint.of(withoutProvenance)).isEqualTo(RequestFingerprint.of(withoutProvenance.getRequest()));
        Assertions.assertThat(RequestFingerprint.of(CatsRequest.builder().build())).hasSize(16);
    }

    @Test
    void shouldIncludeTargetedHeadersOnly() {
        var json = request("POST", "http://h/orders", "{}", "application/json", "Test 1");
        var utf7 = request("POST", "http://h/orders", "{}", "application/json; charset=UTF-7", "Test 1");
        var otherTest = request("POST", "http://h/orders", "{}", "application/json", "Test 2");
        var contentType = List.of(RequestTarget.header("content-type"));
        Assertions.assertThat(RequestFingerprint.of(json, contentType)).isNotEqualTo(RequestFingerprint.of(utf7, contentType))
                .isEqualTo(RequestFingerprint.of(otherTest, contentType));
        Assertions.assertThat(RequestFingerprint.of(json)).isEqualTo(RequestFingerprint.of(utf7));
        var removed = CatsRequest.builder().httpMethod("POST").url("http://h/orders").payload("{}").headers(List.of()).build();
        Assertions.assertThat(RequestFingerprint.of(removed, contentType)).isNotEqualTo(RequestFingerprint.of(json, contentType));
    }

    @Test
    void shouldUseTheTargetedHeadersOfATestCase() {
        var testCase = new CatsTestCase();
        testCase.setRequest(request("POST", "http://h/orders", "{}", "text/plain", "Test 1"));
        testCase.getRequestProvenance().addMutationTargets(List.of(RequestTarget.header("Content-Type")));
        Assertions.assertThat(RequestFingerprint.of(testCase))
                .isEqualTo(RequestFingerprint.of(testCase.getRequest(), List.of(RequestTarget.header("Content-Type"))))
                .isNotEqualTo(RequestFingerprint.of(testCase.getRequest()));
    }

    @Test
    void shouldDistinguishEncodedBodiesAndRawRequestTargets() {
        var form = CatsRequest.builder().httpMethod("POST").url("http://h/orders").encodedBody("a=1").build();
        var otherForm = CatsRequest.builder().httpMethod("POST").url("http://h/orders").encodedBody("a=2").build();
        Assertions.assertThat(RequestFingerprint.of(form)).isNotEqualTo(RequestFingerprint.of(otherForm));
        var raw = CatsRequest.builder().httpMethod("GET").url("http://h/files").rawRequestTarget("/files/..%2f..%2fetc").build();
        var plain = CatsRequest.builder().httpMethod("GET").url("http://h/files").build();
        var rawElsewhere = CatsRequest.builder().httpMethod("GET").url("http://other:9/files").rawRequestTarget("http://other:9/files/..%2f..%2fetc").build();
        Assertions.assertThat(RequestFingerprint.of(raw)).isNotEqualTo(RequestFingerprint.of(plain)).isEqualTo(RequestFingerprint.of(rawElsewhere));
    }

    private static CatsRequest request(String method, String url, String payload, String contentType, String testId) {
        return CatsRequest.builder().httpMethod(method).url(url).payload(payload).headers(List.of(new KeyValuePair<String, Object>("Content-Type", contentType),
                new KeyValuePair<String, Object>("User-Agent", "cats (%s)".formatted(testId)))).build();
    }

    private static CatsRequest request(String method, String url, String payload) {
        return CatsRequest.builder().httpMethod(method).url(url).payload(payload).build();
    }
}
