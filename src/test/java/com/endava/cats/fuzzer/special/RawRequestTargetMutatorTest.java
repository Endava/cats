package com.endava.cats.fuzzer.special;

import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

@QuarkusTest
class RawRequestTargetMutatorTest {

    @Test
    void shouldGenerateAllProbeVariantsAndHandleNullBlankOrQueryPaths() {
        CatsRandom.initRandom(1L);
        FuzzingData withQueryParams = FuzzingData.builder()
                .path("/pets?existing=1")
                .queryParams(Set.of("filter", " "))
                .build();

        Set<String> targets = new HashSet<>();
        for (int i = 0; i < 60; i++) {
            targets.add(RawRequestTargetMutator.mutate(withQueryParams));
        }

        Assertions.assertThat(targets)
                .hasSize(7)
                .allSatisfy(t -> Assertions.assertThat(t).startsWith("/pets").doesNotContain("existing=1"))
                .anyMatch(t -> t.contains("filter="))
                .anyMatch(t -> t.contains("%"));

        FuzzingData blankPathNoParams = FuzzingData.builder().path("   ").queryParams(Set.of()).build();
        Assertions.assertThat(RawRequestTargetMutator.mutate(blankPathNoParams)).startsWith("/");

        FuzzingData nullPathNullParams = FuzzingData.builder().path(null).queryParams(null).build();
        Assertions.assertThat(RawRequestTargetMutator.mutate(nullPathNullParams)).startsWith("/");

        FuzzingData blankQueryKeys = FuzzingData.builder().path("/items").queryParams(Set.of("   ")).build();
        Assertions.assertThat(RawRequestTargetMutator.mutate(blankQueryKeys)).startsWith("/items");
    }
}
