package com.endava.cats.openapi.stats;

import com.endava.cats.util.OpenApiParseResult.OpenApiVersion;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@QuarkusTest
class StatsSourceTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldCountGenuineDiagnosticsWhileIgnoringSwaggerConversionFields() {
        var warnings = List.of(
                "attribute info.extensions is unexpected",
                "attribute components.schemas.Item.types is unexpected",
                "attribute components.schemas.Item.jsonSchema is unexpected",
                "attribute paths.'/items'(get).responses.200.content.'application/json'.exampleSetFlag is unexpected",
                "attribute paths.'/items'(get).[offset].type is missing",
                "attribute paths.'/items'(get).responses.200.content is unexpected");

        assertThat(StatsSource.countWarnings(OpenApiVersion.V20, warnings)).isEqualTo(2);
        assertThat(StatsSource.countWarnings(OpenApiVersion.V30, warnings)).isEqualTo(warnings.size());
        assertThat(StatsSource.countWarnings(OpenApiVersion.V31, null)).isZero();
    }

    @Test
    void shouldMaskHttpLocationsAndPreserveLocalLocations() {
        assertThat(StatsSource.displayLocation(null)).isNull();
        assertThat(StatsSource.displayLocation("/local/openapi.yaml")).isEqualTo("/local/openapi.yaml");
        assertThat(StatsSource.displayLocation("http-local-file.yaml")).isEqualTo("http-local-file.yaml");
        assertThat(StatsSource.displayLocation("https://user:secret@api.example.com/v1/spec.yaml?token=abc#frag"))
                .doesNotContain("secret", "token=abc", "#frag")
                .contains("/v1/spec.yaml");
    }

    @Test
    void shouldReadValidSpecsAndFailOnUnparseableContract() throws Exception {
        Path badSpec = tempDir.resolve("bad.yaml");
        Files.writeString(badSpec, "not: [valid: openapi");
        assertThatThrownBy(() -> StatsSource.read(badSpec.toString()))
                .isInstanceOf(IOException.class);

        Path v2Spec = tempDir.resolve("swagger2.yaml");
        Files.writeString(v2Spec, """
                swagger: '2.0'
                info:
                  title: Minimal V2
                  version: '1.0'
                paths: {}
                """);
        StatsSource source = StatsSource.read(v2Spec.toString());
        assertThat(source.version()).isEqualTo("2.0");
        assertThat(source.api().getPaths()).isNotNull();
        assertThat(source.api().getComponents()).isNotNull();
    }
}
