package com.endava.cats.fuzzer.special.mutators.impl;

import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.stream.IntStream;

@QuarkusTest
class RandomContainerWrappingAndGadgetMutatorTest {
    private RandomContainerWrappingAndGadgetMutator mutator;

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(0);
        mutator = new RandomContainerWrappingAndGadgetMutator();
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(mutator.description()).isNotBlank();
    }

    @Test
    void shouldWrapFieldAndNestedFieldAcrossAllStrategies() {
        String inputJson = "{\"id\":\"123\",\"nested\":{\"code\":42}}";
        for (int i = 0; i < 20; i++) {
            Assertions.assertThat(mutator.mutate(inputJson, "id")).isNotEqualTo(inputJson);
            Assertions.assertThat(mutator.mutate(inputJson, "nested#code")).isNotEqualTo(inputJson);
        }
        Assertions.assertThat(IntStream.range(0, 200).mapToObj(_ -> mutator.mutate("{\"id\":\"123\"}", "id")).distinct()).containsExactlyInAnyOrder(
                "{\"id\":[\"123\"]}", "{\"id\":[[\"123\"]]}", "{\"id\":{\"id\":\"123\"}}", "{\"id\":{\"value\":\"123\",\"$ref\":\"#/\"}}",
                "{\"id\":{\"@type\":\"java.lang.AutoCloseable\",\"@class\":\"java.lang.AutoCloseable\"}}",
                "{\"id\":{\"__proto__\":{\"admin\":true},\"constructor\":{\"prototype\":{}}}}");
        Assertions.assertThat(RandomContainerWrappingAndGadgetMutator.extractLeafKey("")).isEqualTo("value");
        Assertions.assertThat(RandomContainerWrappingAndGadgetMutator.extractLeafKey(null)).isEqualTo("value");
        Assertions.assertThat(RandomContainerWrappingAndGadgetMutator.extractLeafKey("parent#")).isEqualTo("parent#");
        Assertions.assertThat(mutator.isComposable()).isTrue();
        Assertions.assertThat(mutator.mutate("{\"id\":null}", "id")).isNotEqualTo("{\"id\":null}");
    }
}
