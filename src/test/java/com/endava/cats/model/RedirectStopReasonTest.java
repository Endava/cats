package com.endava.cats.model;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class RedirectStopReasonTest {
    @ParameterizedTest
    @CsvSource({
            "NONE, false, false",
            "CROSS_ORIGIN_BLOCKED, true, false",
            "PROTOCOL_DOWNGRADE_BLOCKED, true, false",
            "MAX_REDIRECTS_EXCEEDED, false, true",
            "REDIRECT_LOOP, false, true"
    })
    void shouldSeparatePolicyStopsFromLoopAndLimitStops(RedirectStopReason reason, boolean blocked, boolean limitOrLoop) {
        Assertions.assertThat(reason.isBlocked()).isEqualTo(blocked);
        Assertions.assertThat(reason.isLimitOrLoop()).isEqualTo(limitOrLoop);
    }
}
