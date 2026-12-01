package com.endava.cats.fuzzer.special;

import com.endava.cats.fuzzer.special.FunctionalFlowDocument.BasePayloadMode;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FuzzMode;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FunctionalFlowStep;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.StepFuzzConfig;
import com.endava.cats.http.HttpMethod;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

@QuarkusTest
class FunctionalFlowDocumentTest {

    @ParameterizedTest
    @CsvSource(value = {
            "null, MERGE",
            "'', MERGE",
            "only_required, ONLY_REQUIRED",
            "required-only, ONLY_REQUIRED",
            "required, ONLY_REQUIRED",
            "empty, EMPTY",
            "none, EMPTY",
            "raw, EMPTY",
            "merge, MERGE",
            "other, MERGE"
    }, nullValues = "null")
    void shouldParseBasePayloadMode(String raw, BasePayloadMode expected) {
        Assertions.assertThat(BasePayloadMode.fromString(raw)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(value = {
            "null, SINGLE",
            "'', SINGLE",
            "cross, CROSS",
            "all, CROSS",
            "simultaneous, CROSS",
            "combined, CROSS",
            "multi, CROSS",
            "single, SINGLE",
            "other, SINGLE"
    }, nullValues = "null")
    void shouldParseFuzzMode(String raw, FuzzMode expected) {
        Assertions.assertThat(FuzzMode.fromString(raw)).isEqualTo(expected);
    }

    @Test
    void shouldEvaluateStepFuzzConfigFlags() {
        StepFuzzConfig empty = new StepFuzzConfig(List.of(), List.of(), List.of(), List.of(), FuzzMode.SINGLE);
        StepFuzzConfig byType = new StepFuzzConfig(List.of(), List.of("string"), List.of(), List.of("p.txt"), FuzzMode.CROSS);
        StepFuzzConfig byField = new StepFuzzConfig(List.of("name"), List.of(), List.of("x"), List.of(), FuzzMode.SINGLE);

        Assertions.assertThat(empty.isConfigured()).isFalse();
        Assertions.assertThat(empty.hasPayloadSource()).isFalse();
        Assertions.assertThat(empty.hasTargets()).isFalse();

        Assertions.assertThat(byType.isConfigured()).isTrue();
        Assertions.assertThat(byType.hasPayloadSource()).isTrue();
        Assertions.assertThat(byType.hasTargets()).isTrue();

        Assertions.assertThat(byField.isConfigured()).isTrue();
        Assertions.assertThat(byField.hasPayloadSource()).isTrue();
        Assertions.assertThat(byField.hasTargets()).isTrue();
    }

    @Test
    void shouldConstructDocumentsAndStepsAndMatchTagsAndScenarioText() {
        FunctionalFlowDocument minimal = new FunctionalFlowDocument(Map.of(), List.of(), List.of());
        FunctionalFlowDocument withHeaders = new FunctionalFlowDocument(Map.of(), Map.of("X-A", "1"), List.of(), List.of());
        FunctionalFlowDocument withNullTags = new FunctionalFlowDocument(Map.of(), Map.of(), null, List.of(), List.of(), null, null);

        Assertions.assertThat(minimal.stepTags()).isEmpty();
        Assertions.assertThat(withHeaders.headers()).containsEntry("X-A", "1");
        Assertions.assertThat(withNullTags.skipStepTags()).isEmpty();

        FunctionalFlowStep shortCtor = new FunctionalFlowStep(
                "createPet", "Create a pet", HttpMethod.POST, false, "/pets", List.of("/pets"),
                Map.of(), Map.of(), Map.of(), null, BasePayloadMode.MERGE, List.of(), null, Map.of(),
                List.of(), Map.of(), null, null);
        FunctionalFlowStep forEachCtor = new FunctionalFlowStep(
                "listPets", "", HttpMethod.GET, false, "/pets", List.of("/pets"),
                Map.of(), Map.of(), Map.of(), null, BasePayloadMode.MERGE, List.of(), null, Map.of(),
                List.of(), Map.of(), null, null, 0L, 1, null, List.of());
        FunctionalFlowStep taggedStep = new FunctionalFlowStep(
                "deletePet", "  ", HttpMethod.DELETE, false, "/pets/{id}", List.of("/pets/{id}"),
                Map.of(), Map.of(), Map.of(), null, BasePayloadMode.MERGE, List.of(), null, Map.of(),
                List.of(), Map.of(), null, null, 0L, 1, null, List.of(), List.of("Smoke", "  ", "Admin"));
        FunctionalFlowStep nullTaggedStep = new FunctionalFlowStep(
                "nullTags", null, HttpMethod.GET, false, "/pets", List.of("/pets"),
                Map.of(), Map.of(), Map.of(), null, BasePayloadMode.MERGE, List.of(), null, Map.of(),
                List.of(), Map.of(), null, null, 0L, 1, null, List.of(), null, null);

        Assertions.assertThat(shortCtor.scenarioText()).isEqualTo("Create a pet");
        Assertions.assertThat(forEachCtor.scenarioText()).isEqualTo("listPets");
        Assertions.assertThat(taggedStep.scenarioText()).isEqualTo("deletePet");
        Assertions.assertThat(nullTaggedStep.tags()).isEmpty();

        Assertions.assertThat(taggedStep.matchesTags(null, null)).isTrue();
        Assertions.assertThat(taggedStep.matchesTags(List.of("smoke"), List.of())).isTrue();
        Assertions.assertThat(taggedStep.matchesTags(List.of("billing"), List.of())).isFalse();
        Assertions.assertThat(taggedStep.matchesTags(List.of("smoke"), List.of("admin"))).isFalse();
        Assertions.assertThat(taggedStep.matchesTags(Arrays.asList(" ", null), List.of("other"))).isTrue();
    }
}
