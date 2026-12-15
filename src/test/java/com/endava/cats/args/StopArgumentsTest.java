package com.endava.cats.args;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import picocli.CommandLine;
import org.springframework.test.util.ReflectionTestUtils;

@QuarkusTest
class StopArgumentsTest {
    private StopArguments stopArguments;

    @BeforeEach
    void setup() {
        stopArguments = new StopArguments();
    }

    @ParameterizedTest
    @CsvSource({"2,-1,false", "2,0,false", "2,1,true", "2,3,false"})
    void shouldTestStopOnErrors(int errorNo, int threshold, boolean expected) {
        ReflectionTestUtils.setField(stopArguments, "stopAfterErrors", threshold);

        boolean result = stopArguments.shouldStop(errorNo, 0, 0);
        Assertions.assertThat(result).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"2,-1,false", "2,0,false", "2,1,true", "2,3,false"})
    void shouldTestStopOnTests(int testsNo, int threshold, boolean expected) {
        ReflectionTestUtils.setField(stopArguments, "stopAfterMutations", threshold);

        boolean result = stopArguments.shouldStop(0, testsNo, 0);
        Assertions.assertThat(result).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"2000,-1,false", "2000,0,false", "2000,1,true", "2000,3,false"})
    void shouldTestStopOnTime(int millisToSubtract, int thresholdInSeconds, boolean expected) {
        ReflectionTestUtils.setField(stopArguments, "stopAfterTimeInSec", thresholdInSeconds);
        long startTime = System.currentTimeMillis() - millisToSubtract;
        boolean result = stopArguments.shouldStop(0, 0, startTime);
        Assertions.assertThat(result).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"stopAfterTimeInSec,0,false", "stopAfterMutations,0,false", "stopAfterErrors,0,false",
            "stopAfterTimeInSec,1,true", "stopAfterMutations,1,true", "stopAfterErrors,1,true"})
    void shouldTestStopConditionProvided(String field, int value, boolean expected) {
        ReflectionTestUtils.setField(stopArguments, field, value);

        boolean result = stopArguments.isAnyStopConditionProvided();
        Assertions.assertThat(result).isEqualTo(expected);
    }

    @Test
    void shouldAcceptStopAfterTestsAsAliasForStopAfterMutations() {
        new CommandLine(stopArguments).parseArgs("--stopAfterTests", "12");

        Assertions.assertThat(stopArguments.getStopAfterMutations()).isEqualTo(12);
        Assertions.assertThat(stopArguments.triggeredCondition(0, 12, System.currentTimeMillis()))
                .contains(StopArguments.StopCondition.TESTS);
    }

    @ParameterizedTest
    @CsvSource({
            "ERRORS,stopAfterErrors,1,Execution stopped after reaching --stopAfterErrors (1 error)",
            "TESTS,stopAfterMutations,2,Execution stopped after reaching --stopAfterTests (2 tests)",
            "TIME,stopAfterTimeInSec,3,Execution stopped after reaching --stopAfterTimeInSec (3 seconds)"
    })
    void shouldDescribeReachedConditionsConsistently(StopArguments.StopCondition condition, String field,
                                                       long value, String expected) {
        ReflectionTestUtils.setField(stopArguments, field, value);

        Assertions.assertThat(stopArguments.describe(condition)).isEqualTo(expected);
    }

    @Test
    void shouldDefaultConsecutiveUnavailableToFiftyWithoutCountingAsExplicitBudget() {
        Assertions.assertThat(stopArguments.getStopAfterConsecutiveUnavailable())
                .isEqualTo(StopArguments.DEFAULT_STOP_AFTER_CONSECUTIVE_UNAVAILABLE);
        Assertions.assertThat(stopArguments.isStopAfterConsecutiveUnavailableEnabled()).isTrue();
        Assertions.assertThat(stopArguments.isStopAfterConsecutiveUnavailableCustomized()).isFalse();
        Assertions.assertThat(stopArguments.isAnyStopConditionProvided()).isFalse();
    }

    @Test
    void shouldAllowDisablingAndCustomizingConsecutiveUnavailable() {
        new CommandLine(stopArguments).parseArgs("--stopAfterConsecutiveUnavailable=0");
        Assertions.assertThat(stopArguments.isStopAfterConsecutiveUnavailableEnabled()).isFalse();
        Assertions.assertThat(stopArguments.isStopAfterConsecutiveUnavailableCustomized()).isTrue();

        new CommandLine(stopArguments).parseArgs("--stopAfterConsecutiveUnavailable=15");
        Assertions.assertThat(stopArguments.getStopAfterConsecutiveUnavailable()).isEqualTo(15);
        Assertions.assertThat(stopArguments.isStopAfterConsecutiveUnavailableEnabled()).isTrue();
        Assertions.assertThat(stopArguments.isStopAfterConsecutiveUnavailableCustomized()).isTrue();
    }
}
