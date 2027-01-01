package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.SecurityFuzzerArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.fields.base.InjectionEvidenceVerifier;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.media.StringSchema;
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
class XssInjectionInStringFieldsFuzzerTest {
    private ServiceCaller serviceCaller;
    @InjectSpy
    TestCaseListener testCaseListener;
    private XssInjectionInStringFieldsFuzzer fuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.successfulExchanges(Mockito.any(), Mockito.any())).thenReturn(List.of(
                new RuntimeResourcePool.SuccessfulExchange("/comments", HttpMethod.POST, "http://localhost/comments", "{}",
                        200, "{\"status\":\"ok\"}", null, null)));
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        SimpleExecutor simpleExecutor = Mockito.spy(new SimpleExecutor(testCaseListener, serviceCaller));
        Mockito.doReturn(CatsResponse.builder().responseCode(200).body("{\"status\":\"ok\"}").build())
                .when(simpleExecutor).replayOriginal(Mockito.any());
        fuzzer = new XssInjectionInStringFieldsFuzzer(
                simpleExecutor, testCaseListener, new SecurityFuzzerArguments(), new InjectionEvidenceVerifier(pool));
    }

    @Test
    void shouldExposeMetadataAndPayloadSets() {
        Assertions.assertThat(fuzzer.getInjectionType()).isEqualTo("XSS");
        Assertions.assertThat(fuzzer.getTopInjectionPayloads()).hasSize(10);
        Assertions.assertThat(fuzzer.getAllInjectionPayloads()).hasSizeGreaterThan(10);
        Assertions.assertThat(fuzzer.isReflectionTheEvidence()).isTrue();
        Assertions.assertThat(fuzzer.description()).contains("XSS");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
            "200, text/html, '<html><script>alert(1)</script></html>', true",
            "200, text/html, '<img src=x onerror=alert(1)>', true",
            "200, text/html, '<svg onload=alert(1)>', true",
            "200, text/html, '<iframe src=\"javascript:alert(1)\">', true",
            "200, text/html, '<div onmouseover=\"alert(1)\">', true",
            "200, text/html, '<input onfocus=alert(1)>', true",
            "400, text/html, '<p><script>alert(1)</script></p>', true",
            "400, application/problem+json, '{\"error\":\"<script>alert(1)</script>\"}', false",
            "422, text/plain, '{\"msg\":\"<script>alert(1)</script>\"}', false",
            "200, text/html, '<img src=x><svg><iframe src=ok>', false",
            "200, text/html, NULL, false"
    })
    void shouldReportOrSuppressReflectedXssResponses(int status, String contentType, String body, boolean expectWarning) {
        FuzzingData data = FuzzingData.builder()
                .path("/comments")
                .method(HttpMethod.POST)
                .payload("{\"text\":\"hello\"}")
                .requestPropertyTypes(Map.of("text", new StringSchema()))
                .allFieldsByHttpMethod(Set.of("text"))
                .headers(Set.of())
                .requestContentTypes(List.of("application/json"))
                .build();

        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(status).responseContentType(contentType).body(body).build());

        fuzzer.fuzz(data);

        if (expectWarning) {
            Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultWarn(
                    Mockito.any(), Mockito.eq(data), Mockito.eq("XSS payload reflected in response"), Mockito.anyString(), Mockito.any());
        } else {
            Mockito.verify(testCaseListener, Mockito.never()).reportResultWarn(
                    Mockito.any(), Mockito.eq(data), Mockito.eq("XSS payload reflected in response"), Mockito.anyString(), Mockito.any());
        }
    }
}
