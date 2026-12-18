package com.endava.cats.openapi.stats;

import com.endava.cats.util.OpenApiParseResult.OpenApiVersion;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class StatsSourceTest {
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
}
