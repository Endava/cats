package com.endava.cats.util;

import com.endava.cats.model.CatsTestReport;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
class LongTypeSerializerTest {

    @ParameterizedTest
    @ValueSource(longs = {0L, 10L, 9007199254740993L, Long.MAX_VALUE, Long.MIN_VALUE})
    void shouldSerializeLongAsString(long value) {
        LongTypeSerializer serializer = new LongTypeSerializer();
        JsonElement element = serializer.serialize(value, Long.class, null);
        Assertions.assertThat(element.isJsonPrimitive()).isTrue();
        Assertions.assertThat(element.getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(element.getAsString()).isEqualTo(String.valueOf(value));
        Assertions.assertThat(element.getAsLong()).isEqualTo(value);
    }

    @Test
    void shouldSerializeNullAsJsonNull() {
        LongTypeSerializer serializer = new LongTypeSerializer();
        Assertions.assertThat(serializer.serialize(null, Long.class, null).isJsonNull()).isTrue();
    }

    @Test
    void shouldSerializeOnlyRandomSeedAsStringAndCountersAsNumbers() {
        CatsTestReport report = CatsTestReport.builder()
                .reportedResults(5L)
                .requestsAttempted(7L)
                .errors(2L)
                .warnings(1L)
                .success(2L)
                .executionTime(123L)
                .randomSeed(Long.MAX_VALUE)
                .build();

        String serialized = JsonUtils.GSON.toJson(report);
        JsonObject json = JsonParser.parseString(serialized).getAsJsonObject();

        Assertions.assertThat(json.get("reportedResults").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(json.get("requestsAttempted").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(json.get("errors").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(json.get("executionTime").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(json.get("randomSeed").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(json.get("randomSeed").getAsString()).isEqualTo(String.valueOf(Long.MAX_VALUE));

        CatsTestReport fromStringSeed = JsonUtils.GSON.fromJson(serialized, CatsTestReport.class);
        Assertions.assertThat(fromStringSeed.getRandomSeed()).isEqualTo(Long.MAX_VALUE);
        Assertions.assertThat(fromStringSeed.getErrors()).isEqualTo(2L);

        CatsTestReport fromNumericSeed = JsonUtils.GSON.fromJson(
                "{\"randomSeed\":" + Long.MIN_VALUE + ",\"errors\":4}", CatsTestReport.class);
        Assertions.assertThat(fromNumericSeed.getRandomSeed()).isEqualTo(Long.MIN_VALUE);
        Assertions.assertThat(fromNumericSeed.getErrors()).isEqualTo(4L);
    }
}
