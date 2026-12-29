package com.endava.cats.io;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

@QuarkusTest
class YamlPayloadEncoderTest {

    @Test
    void shouldEncodeJsonObjectToYamlWithoutDocStartMarker() {
        String yaml = YamlPayloadEncoder.encode("{\"name\":\"pet\",\"count\":3,\"tags\":[\"a\",\"b\"]}", true);

        Assertions.assertThat(yaml)
                .doesNotStartWith("---")
                .contains("name: pet")
                .contains("count: 3")
                .contains("tags:");
    }

    @Test
    void shouldPassThroughRawPayloadWhenInvalidJsonFlagSet() {
        String raw = "!!java.lang.Object {}";
        Assertions.assertThat(YamlPayloadEncoder.encode(raw, false)).isEqualTo(raw);
    }

    @Test
    void shouldPassThroughMalformedPayloadGracefully() {
        String malformed = "{not-json";
        Assertions.assertThat(YamlPayloadEncoder.encode(malformed, true)).isEqualTo(malformed);
    }

    @Test
    void shouldReturnEmptyStringForNullOrBlankPayload() {
        Assertions.assertThat(YamlPayloadEncoder.encode(null, true)).isEmpty();
        Assertions.assertThat(YamlPayloadEncoder.encode("   ", true)).isEmpty();
    }
}
