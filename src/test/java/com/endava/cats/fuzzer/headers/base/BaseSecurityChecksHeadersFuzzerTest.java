package com.endava.cats.fuzzer.headers.base;

import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Set;

@QuarkusTest
class BaseSecurityChecksHeadersFuzzerTest {

    @Test
    void shouldDelegateResponseCodeOverloadsAndFilterMatchingContractContentTypes() {
        SimpleExecutor executor = Mockito.mock(SimpleExecutor.class);
        BaseSecurityChecksHeadersFuzzer fuzzer = new BaseSecurityChecksHeadersFuzzer(executor) {
            @Override
            public ResponseCodeFamily getResponseCodeFamily() {
                return ResponseCodeFamilyPredefined.FOURXX;
            }

            @Override
            public String getExpectedResponseCode() {
                return "415";
            }

            @Override
            public String typeOfHeader() {
                return "unsupported";
            }

            @Override
            public String targetHeaderName() {
                return "Content-Type";
            }

            @Override
            public List<Set<CatsHeader>> getHeaders(FuzzingData data) {
                return filterHeaders(data, "Content-Type", List.of("application/json", "application/cats"));
            }
        };

        FuzzingData data = FuzzingData.builder().headers(Set.of()).build();
        Assertions.assertThat(fuzzer.getResponseCodeFamily(data, "text/xml")).isEqualTo(ResponseCodeFamilyPredefined.FOURXX);
        Assertions.assertThat(fuzzer.getExpectedResponseCode(data, "text/xml")).isEqualTo("415");
        Assertions.assertThat(fuzzer.getHeaders(data)).isNotEmpty();
        Assertions.assertThat(fuzzer.description()).contains("415");
    }
}
