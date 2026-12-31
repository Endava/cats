package com.endava.cats.config;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

@QuarkusTest
class CatsProjectConfigTest {

    @Test
    void shouldSupportConvenienceConstructorsNullDefaultsAndDefensiveCopies() {
        Properties props = new Properties();
        props.setProperty("k", "v");

        CatsProjectConfig c14 = new CatsProjectConfig(
                Path.of("cats.yml"), true,
                Map.of("a", "b"), Map.of("run", Map.of("c", "d")),
                Map.of("all", Map.of("H", "1")), Map.of(), Map.of(), Map.of("u", "1"),
                List.of(), Map.of(), props, Set.of("secret"), List.of("/a"),
                FingerprintingConfig.EMPTY);
        Assertions.assertThat(c14.responseStatusMapping()).isEqualTo(ResponseStatusMappingConfig.EMPTY);
        Assertions.assertThat(c14.fuzzersConfig().getProperty("k")).isEqualTo("v");
        props.setProperty("k", "mutated");
        Assertions.assertThat(c14.fuzzersConfig().getProperty("k")).isEqualTo("v");

        CatsProjectConfig c13 = new CatsProjectConfig(
                null, false, null, null, null, null, null, null, null, null, null, null, null);
        Assertions.assertThat(c13.rootOptionDefaults()).isEmpty();
        Assertions.assertThat(c13.subcommandOptionDefaults()).isEmpty();
        Assertions.assertThat(c13.headers()).isEmpty();
        Assertions.assertThat(c13.urlParams()).isEmpty();
        Assertions.assertThat(c13.correlations()).isEmpty();
        Assertions.assertThat(c13.customProfiles()).isEmpty();
        Assertions.assertThat(c13.fuzzersConfig()).isEmpty();
        Assertions.assertThat(c13.errorLeaksKeywords()).isEmpty();
        Assertions.assertThat(c13.pathsRunOrder()).isEmpty();
        Assertions.assertThat(c13.fingerprinting()).isEqualTo(FingerprintingConfig.EMPTY);
    }
}
