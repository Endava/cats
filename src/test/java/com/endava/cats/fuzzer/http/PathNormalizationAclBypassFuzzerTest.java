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
class PathNormalizationAclBypassFuzzerTest {
    private ServiceCaller serviceCaller;
    private FilesArguments filesArguments;
    @InjectSpy
    TestCaseListener testCaseListener;
    private PathNormalizationAclBypassFuzzer fuzzer;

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
        fuzzer = new PathNormalizationAclBypassFuzzer(simpleExecutor, testCaseListener, filesArguments, serviceCaller);
    }

    @Test
    void shouldHaveMetadataAndGenerateDistinctNormalizationVariants() {
        Assertions.assertThat(fuzzer.description()).containsIgnoringCase("path-normalization");
        Assertions.assertThat(fuzzer).hasToString("PathNormalizationAclBypassFuzzer");
        Assertions.assertThat(fuzzer.skipForHttpMethods()).containsExactly(HttpMethod.TRACE);

        List<String> multiSegment = PathNormalizationAclBypassFuzzer.buildNormalizationVariants("/v1/admin/users")
                .stream().map(PathNormalizationAclBypassFuzzer.PathVariant::rawTarget).toList();
        Assertions.assertThat(multiSegment).containsExactly(
                "/v1/cats-pub/../admin/users",
                "/v1/cats-pub/%2e%2e/admin/users",
                "/v1/cats-pub/..;/admin/users",
                "//v1/admin/users",
                "/v1/admin/users/",
                "/v1/admin%2fusers");

        List<String> singleSegment = PathNormalizationAclBypassFuzzer.buildNormalizationVariants("/admin")
                .stream().map(PathNormalizationAclBypassFuzzer.PathVariant::rawTarget).toList();
        Assertions.assertThat(singleSegment).containsExactly(
                "/cats-pub/../admin",
                "/cats-pub/%2e%2e/admin",
                "/cats-pub/..;/admin",
                "//admin",
                "/admin/");
    }

    @Test
    void shouldSkipRootOrBlankPathsAndPublicEndpoints() {
        fuzzer.fuzz(FuzzingData.builder().path("/").method(HttpMethod.GET).build());
        Mockito.verifyNoInteractions(serviceCaller);

        FuzzingData publicData = buildData("/v1/public/health", Set.of());
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(200).body("{}").build());

        fuzzer.fuzz(publicData);
        fuzzer.fuzz(publicData);

        Mockito.verify(serviceCaller, Mockito.times(1)).call(Mockito.any());
    }

    @Test
    void shouldReportConfirmedBypassWhenMatrixVariantReturns200WhileCanonicalReturns403() {
        FuzzingData data = buildData("/v1/admin/users", Set.of(CatsHeader.from("Authorization", "Bearer tok", true, null)));
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            ServiceData sd = inv.getArgument(0);
            String raw = sd.getRawRequestTarget();
            if (raw == null) {
                return CatsResponse.builder().responseCode(403).body("{}").responseContentType("application/json").build();
            }
            if ("/v1/cats-pub/..;/admin/users".equals(raw)) {
                return CatsResponse.builder().responseCode(200).body("{\"users\":[]}").responseContentType("application/json").build();
            }
            return CatsResponse.builder().responseCode(404).body("{}").responseContentType("application/json").build();
        });

        fuzzer.fuzz(data);

        ArgumentCaptor<SecurityFinding> findingCaptor = ArgumentCaptor.forClass(SecurityFinding.class);
        Mockito.verify(testCaseListener).reportSecurityFinding(
                Mockito.any(), Mockito.eq(data), Mockito.any(), findingCaptor.capture());
        Assertions.assertThat(findingCaptor.getValue().reason()).isEqualTo(Reason.PATH_NORMALIZATION_ACL_BYPASS.value());
        Assertions.assertThat(findingCaptor.getValue().confidence()).isEqualTo(FindingConfidence.CONFIRMED);
    }

    @Test
    void shouldSuppressFalsePositiveWhenNonExistentSiblingAlsoReturns200CatchAll() {
        FuzzingData data = buildData("/v1/admin/users", Set.of(CatsHeader.from("Authorization", "Bearer tok", true, null)));
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            ServiceData sd = inv.getArgument(0);
            if (sd.getRawRequestTarget() == null) {
                return CatsResponse.builder().responseCode(401).body("{}").responseContentType("application/json").build();
            }
            return CatsResponse.builder().responseCode(200).body("<html>SPA</html>").responseContentType("text/html").build();
        });

        fuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.never()).reportSecurityFinding(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldSuppressHtmlLoginFallbackEvenWithoutConfiguredAuthWhenCanonicalWasJson() {
        FuzzingData data = buildData("/v1/admin/users", Set.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            ServiceData sd = inv.getArgument(0);
            String raw = sd.getRawRequestTarget();
            if (raw == null) {
                return CatsResponse.builder().responseCode(401).body("{\"error\":\"unauthorized\"}").responseContentType("application/json").build();
            }
            if ("/v1/cats-pub/..;/admin/users".equals(raw)) {
                return CatsResponse.builder().responseCode(200).body("<html>Login</html>").responseContentType("text/html").build();
            }
            return CatsResponse.builder().responseCode(404).body("{}").responseContentType("application/json").build();
        });

        fuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.never()).reportSecurityFinding(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void shouldReportServerErrorWhenVariantCauses500() {
        FuzzingData data = buildData("/v1/admin/users", Set.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            ServiceData sd = inv.getArgument(0);
            if (sd.getRawRequestTarget() == null) {
                return CatsResponse.builder().responseCode(401).body("{}").build();
            }
            int code = sd.getRawRequestTarget().contains("..;") ? 500 : 403;
            return CatsResponse.builder().responseCode(code).body("{}").build();
        });

        fuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.eq(Reason.SERVER_ERROR.value()),
                Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldReportServerErrorAndStopWhenCanonicalBaselineReturns500() {
        FuzzingData data = buildData("/v1/admin/users", Set.of());
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(500).body("{}").build());

        fuzzer.fuzz(data);

        Mockito.verify(serviceCaller, Mockito.times(1)).call(Mockito.any());
        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.eq(Reason.SERVER_ERROR.value()),
                Mockito.anyString(), Mockito.any());
    }

    private static FuzzingData buildData(String path, Set<CatsHeader> headers) {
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
