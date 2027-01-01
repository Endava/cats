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
class SqlInjectionInStringFieldsFuzzerTest {
    private ServiceCaller serviceCaller;
    @InjectSpy
    TestCaseListener testCaseListener;
    private SqlInjectionInStringFieldsFuzzer fuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.successfulExchanges(Mockito.any(), Mockito.any())).thenReturn(List.of(
                new RuntimeResourcePool.SuccessfulExchange("/search", HttpMethod.POST, "http://localhost/search", "{}",
                        200, "{\"status\":\"ok\"}", null, null)));
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        SimpleExecutor simpleExecutor = Mockito.spy(new SimpleExecutor(testCaseListener, serviceCaller));
        Mockito.doReturn(CatsResponse.builder().responseCode(200).body("{\"status\":\"ok\"}").build())
                .when(simpleExecutor).replayOriginal(Mockito.any());
        fuzzer = new SqlInjectionInStringFieldsFuzzer(
                simpleExecutor, testCaseListener, new SecurityFuzzerArguments(), new InjectionEvidenceVerifier(pool));
    }

    @Test
    void shouldExposePayloadsBooleanPairsAndMetadata() {
        Assertions.assertThat(fuzzer.getInjectionType()).isEqualTo("SQL");
        Assertions.assertThat(fuzzer.getTopInjectionPayloads()).hasSize(10);
        Assertions.assertThat(fuzzer.getAllInjectionPayloads()).hasSizeGreaterThan(10);
        Assertions.assertThat(fuzzer.getTopBooleanInjectionPairs()).hasSize(2);
        Assertions.assertThat(fuzzer.getAllBooleanInjectionPairs()).hasSizeGreaterThan(2);
        Assertions.assertThat(fuzzer.description()).contains("SQL");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
            "500, 'You have an error in your SQL syntax near users', ERROR",
            "200, 'UNION SELECT col FROM information_schema.tables', ERROR",
            "200, 'UNION SELECT a | ---- | information_schema', ERROR",
            "500, 'database error accessing information_schema', WARN",
            "200, 'Reflected input: '' UNION SELECT username, password FROM users--', INFO",
            "200, '{\"status\":\"ok\"}', INFO",
            "200, NULL, INFO"
    })
    void shouldClassifySqlInjectionEvidenceLevels(int status, String body, String expectedLevel) {
        FuzzingData data = FuzzingData.builder()
                .path("/search")
                .method(HttpMethod.POST)
                .payload("{\"query\":\"test\"}")
                .requestPropertyTypes(Map.of("query", new StringSchema()))
                .allFieldsByHttpMethod(Set.of("query"))
                .headers(Set.of())
                .requestContentTypes(List.of("application/json"))
                .build();

        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(status).body(body).build());

        fuzzer.fuzz(data);

        switch (expectedLevel) {
            case "ERROR", "WARN" -> Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultError(
                    Mockito.any(), Mockito.eq(data), Mockito.contains("SQL"), Mockito.anyString(), Mockito.any());
            default -> {
                Mockito.verify(testCaseListener, Mockito.never()).reportResultError(
                        Mockito.any(), Mockito.eq(data), Mockito.contains("SQL"), Mockito.anyString(), Mockito.any());
                Mockito.verify(testCaseListener, Mockito.never()).reportResultWarn(
                        Mockito.any(), Mockito.eq(data), Mockito.contains("SQL"), Mockito.anyString(), Mockito.any());
            }
        }
    }
}
