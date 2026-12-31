package com.endava.cats.model;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

@QuarkusTest
class TimeExecutionTest {

    @Test
    void shouldFormatExecutionTimeStringAndToString() {
        TimeExecution timeExecution = TimeExecution.builder()
                .testId("Test 7")
                .executionInMs(125L)
                .build();

        Assertions.assertThat(timeExecution.getTestId()).isEqualTo("Test 7");
        Assertions.assertThat(timeExecution.getExecutionInMs()).isEqualTo(125L);
        Assertions.assertThat(timeExecution.executionTimeString()).isEqualTo("Test 7 - 125ms");
        Assertions.assertThat(timeExecution.toString()).isEqualTo("Test 7 - 125ms");
    }
}
