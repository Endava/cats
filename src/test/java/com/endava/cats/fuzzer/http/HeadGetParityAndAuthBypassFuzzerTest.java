package com.endava.cats.fuzzer.http;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.SecurityFinding;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

@QuarkusTest
class HeadGetParityAndAuthBypassFuzzerTest {
    private ServiceCaller serviceCaller;
    private FilesArguments filesArguments;
    @InjectSpy
    TestCaseListener testCaseListener;
    private HeadGetParityAndAuthBypassFuzzer fuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        filesArguments = Mockito.mock(FilesArguments.class);
        Mockito.when(serviceCaller.isAuthenticationHeader(Mockito.anyString())).thenAnswer(inv ->
                "Authorization".equalsIgnoreCase(inv.getArgument(0)));
        Mockito.when(serviceCaller.getAuthenticationHeaderNames()).thenReturn(Set.of());
        Mockito.when(serviceCaller.getAuthenticationQueryParamNames()).thenReturn(Set.of());
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        SimpleExecutor simpleExecutor = new SimpleExecutor(testCaseListener, serviceCaller);
        fuzzer = new HeadGetParityAndAuthBypassFuzzer(simpleExecutor, testCaseListener, filesArguments, serviceCaller);
    }

    @Test
    void shouldHaveMetadataAndSkipNonGetMethods() {
        Assertions.assertThat(fuzzer.description()).containsIgnoringCase("HEAD");
        Assertions.assertThat(fuzzer).hasToString("HeadGetParityAndAuthBypassFuzzer");
        Assertions.assertThat(fuzzer.skipForHttpMethods())
                .containsExactly(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.TRACE);
    }

    @Test
    void shouldSkipNonGetAndDeduplicatePaths() {
        fuzzer.fuzz(FuzzingData.builder().path("/orders").method(HttpMethod.POST).build());
        Mockito.verifyNoInteractions(serviceCaller);

        FuzzingData get = getData("/orders", Set.of());
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(405).body("").build());

        fuzzer.fuzz(get);
        fuzzer.fuzz(get);

        Mockito.verify(serviceCaller, Mockito.times(1)).call(Mockito.any());
    }

    @Test
    void shouldReportErrorWhenHeadReturnsNonEmptyBody() {
        FuzzingData data = getData("/orders", Set.of());
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{\"leaked\":true}").capturedBodyBytes(15).build());

        fuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.eq(Reason.HEAD_RESPONSE_WITH_BODY.value()),
                Mockito.contains("RFC 9110 section 9.3.2"), Mockito.any());
    }

    @Test
    void shouldReportErrorWhenHeadReturnsServerError() {
        FuzzingData data = getData("/orders", Set.of());
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(500).body("").build());

        fuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.eq(Reason.SERVER_ERROR.value()),
                Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldWarnWhenHeadAndGetReturnDifferentContentTypes() {
        FuzzingData data = getData("/orders", Set.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            ServiceData sd = inv.getArgument(0);
            if (sd.getHttpMethod() == HttpMethod.HEAD) {
                return CatsResponse.builder().responseCode(200).body("").responseContentType("text/html").build();
            }
            return CatsResponse.builder().responseCode(200).body("{}").responseContentType("application/json").build();
        });

        fuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data), Mockito.eq(Reason.HEAD_GET_CONTENT_TYPE_MISMATCH.value()),
                Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldReportConfirmedAuthBypassWhenUnauthHeadSucceedsAndUnauthGetReturns401() {
        FuzzingData data = getData("/admin/users", Set.of(CatsHeader.from("Authorization", "Bearer tok", true, null)));
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            ServiceData sd = inv.getArgument(0);
            boolean unauth = sd.getSkippedHeaders().contains("Authorization");
            if (sd.getHttpMethod() == HttpMethod.HEAD) {
                return CatsResponse.builder().responseCode(200).body("").responseContentType("application/json").build();
            }
            return CatsResponse.builder().responseCode(unauth ? 401 : 200).body("{}").responseContentType("application/json").build();
        });

        fuzzer.fuzz(data);

        ArgumentCaptor<SecurityFinding> findingCaptor = ArgumentCaptor.forClass(SecurityFinding.class);
        Mockito.verify(testCaseListener).reportSecurityFinding(
                Mockito.any(), Mockito.eq(data), Mockito.any(), findingCaptor.capture());
        Assertions.assertThat(findingCaptor.getValue().reason()).isEqualTo(Reason.HEAD_AUTH_BYPASS.value());
        Assertions.assertThat(findingCaptor.getValue().confidence()).isEqualTo(FindingConfidence.CONFIRMED);
    }

    @Test
    void shouldNotReportAuthBypassOnPublicEndpointWhereUnauthGetAlsoReturns200() {
        FuzzingData data = getData("/public/status", Set.of(CatsHeader.from("Authorization", "Bearer tok", true, null)));
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("").responseContentType("application/json").build());

        fuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.never()).reportSecurityFinding(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.times(2)).reportResultInfo(
                Mockito.any(), Mockito.eq(data), Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldHandleNon2xxGetBaselineUnknownContentTypeBodyFallbackAndUnauthHeadErrors() {
        FuzzingData data1 = getData("/fallback-baseline", Set.of(CatsHeader.from("Authorization", "Bearer tok", true, null)));
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            ServiceData sd = inv.getArgument(0);
            boolean unauth = sd.getSkippedHeaders().contains("Authorization");
            if (sd.getHttpMethod() == HttpMethod.HEAD && unauth) {
                return CatsResponse.builder().responseCode(500).body("").build();
            }
            if (sd.getHttpMethod() == HttpMethod.HEAD) {
                return CatsResponse.builder().responseCode(200).body("").responseContentType(CatsResponse.unknownContentType()).build();
            }
            return CatsResponse.builder().responseCode(404).body("").build();
        });
        fuzzer.fuzz(data1);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data1),
                Mockito.contains("with empty body"), Mockito.any());
        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.eq(data1),
                Mockito.eq(Reason.SERVER_ERROR.value()), Mockito.contains("Unauthenticated HEAD"), Mockito.any());

        FuzzingData data2 = getData("/unauth-rejected", Set.of(CatsHeader.from("Authorization", "Bearer tok", true, null)));
        Mockito.doAnswer(inv -> {
            ServiceData sd = inv.getArgument(0);
            boolean unauth = sd.getSkippedHeaders().contains("Authorization");
            if (sd.getHttpMethod() == HttpMethod.HEAD && unauth) {
                return CatsResponse.builder().responseCode(401).body("").build();
            }
            return CatsResponse.builder().responseCode(200).body("non-empty").capturedBodyBytes(0).build();
        }).when(serviceCaller).call(Mockito.any());
        fuzzer.fuzz(data2);
        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.eq(data2),
                Mockito.eq(Reason.HEAD_RESPONSE_WITH_BODY.value()), Mockito.anyString(), Mockito.any());
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(data2),
                Mockito.contains("properly rejected"), Mockito.any());
    }

    private static FuzzingData getData(String path, Set<CatsHeader> headers) {
        return FuzzingData.builder()
                .path(path)
                .contractPath(path)
                .method(HttpMethod.GET)
                .payload("{}")
                .headers(headers)
                .requestContentTypes(List.of("application/json"))
                .build();
    }
}
