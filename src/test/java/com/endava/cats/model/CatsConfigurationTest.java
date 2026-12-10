package com.endava.cats.model;

import com.endava.cats.http.HttpMethod;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

@QuarkusTest
class CatsConfigurationTest {
    @Test
    void shouldPreserveExplicitRateLimitsWhenRedirectSettingsAreOmitted() {
        var configuration = new CatsConfiguration("1", "api.yml", "/v1", List.of(HttpMethod.GET),
                2, 8, 1, 4, "quick", 40, 2, 15);

        Assertions.assertThat(configuration).isEqualTo(new CatsConfiguration("1", "api.yml", "/v1",
                List.of(HttpMethod.GET), 2, 8, 1, 4, "quick", 40, 2, 15, 0));
    }
}
