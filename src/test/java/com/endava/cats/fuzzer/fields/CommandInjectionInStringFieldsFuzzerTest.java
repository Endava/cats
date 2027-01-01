package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.SecurityFuzzerArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.fields.base.CommandCanary;
import com.endava.cats.fuzzer.fields.base.InjectionEvidenceVerifier;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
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
class CommandInjectionInStringFieldsFuzzerTest {
    private ServiceCaller serviceCaller;
    @InjectSpy
    TestCaseListener testCaseListener;
    private CommandInjectionInStringFieldsFuzzer fuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.successfulExchanges(Mockito.any(), Mockito.any())).thenReturn(List.of(
                new RuntimeResourcePool.SuccessfulExchange("/exec", HttpMethod.POST, "http://localhost/exec", "{}",
                        200, "{\"status\":\"ok\"}", null, null)));
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        SimpleExecutor simpleExecutor = Mockito.spy(new SimpleExecutor(testCaseListener, serviceCaller));
        Mockito.doReturn(CatsResponse.builder().responseCode(200).body("{\"status\":\"ok\"}").build())
                .when(simpleExecutor).replayOriginal(Mockito.any());
        fuzzer = new CommandInjectionInStringFieldsFuzzer(
                simpleExecutor, testCaseListener, new SecurityFuzzerArguments(), new InjectionEvidenceVerifier(pool));
    }

    @Test
    void shouldExposeMetadataAndPayloads() {
        Assertions.assertThat(fuzzer.getInjectionType()).isEqualTo("Command");
        Assertions.assertThat(fuzzer.getTopInjectionPayloads()).hasSize(10);
        Assertions.assertThat(fuzzer.getAllInjectionPayloads()).hasSizeGreaterThan(10);
        Assertions.assertThat(fuzzer.description()).contains("command injection");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
            "200, 'root:x:0:0:/bin/sh uid=0(root) gid=0(root)', ERROR",
            "200, 'uid=1000 groups=1000', WARN",
            "200, 'total 12 drwxr-xr-x 2 root', WARN",
            "200, 'total 8 -rw-r--r-- 1 root', WARN",
            "200, 'Darwin Kernel Version 24.0', WARN",
            "200, 'Linux 6.1 GNU/Linux', WARN",
            "200, 'Volume Serial Number is 1234 Directory of C:\\', WARN",
            "200, '{\"status\":\"ok\"}', INFO",
            "200, NULL, INFO"
    })
    void shouldClassifyCommandExecutionEvidence(int status, String body, String expectedLevel) {
        FuzzingData data = FuzzingData.builder()
                .path("/exec")
                .method(HttpMethod.POST)
                .payload("{\"host\":\"localhost\"}")
                .requestPropertyTypes(Map.of("host", new StringSchema()))
                .allFieldsByHttpMethod(Set.of("host"))
                .headers(Set.of())
                .requestContentTypes(List.of("application/json"))
                .build();

        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(status).body(body).build());

        fuzzer.fuzz(data);

        switch (expectedLevel) {
            case "ERROR" -> Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultError(
                    Mockito.any(), Mockito.eq(data), Mockito.contains("Command injection"), Mockito.anyString(), Mockito.any());
            case "WARN" -> Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultError(
                    Mockito.any(), Mockito.eq(data), Mockito.contains("command injection"), Mockito.anyString(), Mockito.any());
            default -> {
                Mockito.verify(testCaseListener, Mockito.never()).reportResultError(
                        Mockito.any(), Mockito.eq(data), Mockito.contains("Command injection"), Mockito.anyString(), Mockito.any());
                Mockito.verify(testCaseListener, Mockito.never()).reportResultError(
                        Mockito.any(), Mockito.eq(data), Mockito.contains("command injection"), Mockito.anyString(), Mockito.any());
            }
        }
    }

    @Test
    void shouldConfirmComputedCanaryOnReplay() {
        FuzzingData data = FuzzingData.builder()
                .path("/exec")
                .method(HttpMethod.POST)
                .payload("{\"host\":\"localhost\"}")
                .requestPropertyTypes(Map.of("host", new StringSchema()))
                .allFieldsByHttpMethod(Set.of("host"))
                .headers(Set.of())
                .requestContentTypes(List.of("application/json"))
                .build();

        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(inv -> {
            String payload = inv.getArgument(0, ServiceData.class).getPayload();
            if (payload != null && payload.contains(String.valueOf(CommandCanary.CONFIRM_LEFT))) {
                return CatsResponse.builder().responseCode(200).body("out=" + CommandCanary.CONFIRM_PRODUCT).build();
            }
            if (payload != null && payload.contains(String.valueOf(CommandCanary.PRIMARY_LEFT))) {
                return CatsResponse.builder().responseCode(200).body("out=" + CommandCanary.PRIMARY_PRODUCT).build();
            }
            return CatsResponse.builder().responseCode(200).body("{\"status\":\"ok\"}").build();
        });

        fuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.contains("Command injection"), Mockito.anyString(), Mockito.any());
    }
}
