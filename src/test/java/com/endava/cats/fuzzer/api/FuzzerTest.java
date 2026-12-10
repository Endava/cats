package com.endava.cats.fuzzer.api;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

@QuarkusTest
class FuzzerTest {
    @Test
    void shouldSkipBodyOnlyFuzzersForBodylessPostButKeepUrlFuzzersEligible() {
        Fuzzer bodyOnly = Mockito.mock(Fuzzer.class);
        Mockito.when(bodyOnly.skipForHttpMethods()).thenReturn(List.of(HttpMethod.GET, HttpMethod.DELETE));
        Fuzzer urlFuzzer = Mockito.mock(Fuzzer.class);
        Mockito.when(urlFuzzer.skipForHttpMethods()).thenReturn(List.of(HttpMethod.GET));
        var bodyless = FuzzingData.builder().method(HttpMethod.POST).path("/items").hasRequestBody(false).build();

        Assertions.assertThat(Fuzzer.skipsData(bodyOnly, bodyless)).isTrue();
        Assertions.assertThat(Fuzzer.skipsData(urlFuzzer, bodyless)).isFalse();
        Assertions.assertThat(Fuzzer.skipsHttpMethod(bodyOnly, HttpMethod.OPTIONS)).isTrue();
        Assertions.assertThat(Fuzzer.skipsHttpMethod(urlFuzzer, HttpMethod.OPTIONS)).isFalse();
    }
}
