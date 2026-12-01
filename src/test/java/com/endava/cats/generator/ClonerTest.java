package com.endava.cats.generator;

import com.endava.cats.model.CatsHeader;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

@QuarkusTest
class ClonerTest {

    @Test
    void shouldReturnEmptySetWhenInputIsNull() {
        Assertions.assertThat(Cloner.cloneMe(null)).isEmpty();
    }

    @Test
    void shouldCloneAllHeadersIntoIndependentCopies() {
        CatsHeader original = CatsHeader.builder().name("X-Trace").value("abc-123").required(true).build();

        Set<CatsHeader> cloned = Cloner.cloneMe(List.of(original));

        Assertions.assertThat(cloned).hasSize(1);
        CatsHeader copy = cloned.iterator().next();
        Assertions.assertThat(copy).isNotSameAs(original);
        Assertions.assertThat(copy.getName()).isEqualTo("X-Trace");
        Assertions.assertThat(copy.getValue()).isEqualTo("abc-123");
        Assertions.assertThat(copy.isRequired()).isTrue();
    }
}
