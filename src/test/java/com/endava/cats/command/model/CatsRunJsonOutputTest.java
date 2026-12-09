package com.endava.cats.command.model;

import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.openapi.diff.SpecDiffModels.BreakingChange;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffSummary;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class CatsRunJsonOutputTest {

    @Test
    void shouldBuildFromNullSummaryWithFallbackStatusAndEmptyProblems() {
        CatsRunJsonOutput passed = CatsRunJsonOutput.from(0, null, "cats-report", null);
        CatsRunJsonOutput failed = CatsRunJsonOutput.from(3, null, "cats-report", List.of());

        Assertions.assertThat(passed.status()).isEqualTo("COMPLETED");
        Assertions.assertThat(passed.qualityGatePassed()).isFalse();
        Assertions.assertThat(passed.qualityGateDescription()).isEmpty();
        Assertions.assertThat(passed.problems()).isEmpty();
        Assertions.assertThat(failed.status()).isEqualTo("FAILED");
    }

    @Test
    void shouldBuildFromExecutionSummaryAndSerializeNumericCounters() {
        ExecutionSummary summary = new ExecutionSummary(
                10L, 9L, 6L, 2L, 1L, 1L, 0, 0, Map.of(), Map.of(), true, "failOn=error", RunOutcome.completed());
        Problem problem = Problem.builder()
                .id("p1")
                .kind(ProblemKind.SERVER_ERROR)
                .title("Server error")
                .level("error")
                .reasons(List.of("Unexpected response code: 500"))
                .testCount(1)
                .occurrences(List.of())
                .build();

        CatsRunJsonOutput passed = CatsRunJsonOutput.from(0, summary, "cats-report", List.of(problem));
        CatsRunJsonOutput gateFailedByExitCode = CatsRunJsonOutput.from(1, summary, "cats-report", List.of(problem));
        ExecutionSummary nullOutcomeSummary = new ExecutionSummary(
                1L, 1L, 1L, 0L, 0L, 0L, 0, 0, Map.of(), Map.of(), false, "failOn=warn", null);
        CatsRunJsonOutput nullOutcome = CatsRunJsonOutput.from(0, nullOutcomeSummary, "cats-report", null);
        CatsRunJsonOutput nullOutcomeFailed = CatsRunJsonOutput.from(2, nullOutcomeSummary, "cats-report", null);

        Assertions.assertThat(passed.status()).isEqualTo("COMPLETED");
        Assertions.assertThat(passed.qualityGatePassed()).isTrue();
        Assertions.assertThat(gateFailedByExitCode.qualityGatePassed()).isFalse();
        Assertions.assertThat(nullOutcome.status()).isEqualTo("COMPLETED");
        Assertions.assertThat(nullOutcomeFailed.status()).isEqualTo("FAILED");

        JsonObject json = JsonParser.parseString(passed.toJson()).getAsJsonObject();
        Assertions.assertThat(json.get("requestsAttempted").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(json.get("errors").getAsLong()).isEqualTo(1L);
        Assertions.assertThat(json.get("warnings").getAsLong()).isEqualTo(2L);
        Assertions.assertThat(json.get("success").getAsLong()).isEqualTo(6L);
        Assertions.assertThat(json.get("specDiff").isJsonNull()).isTrue();

        SpecDiffSummary diff = new SpecDiffSummary("git:main:openapi.yml",
                List.of("POST /orders"), List.of("PUT /orders/{id}"), List.of(),
                List.of("/users"), List.of(new BreakingChange("DELETE", "/legacy", "OPERATION_REMOVED", "removed")), 2);
        CatsRunJsonOutput withDiff = CatsRunJsonOutput.from(0, summary, "cats-report", List.of(), diff);
        JsonObject diffJson = JsonParser.parseString(withDiff.toJson()).getAsJsonObject().getAsJsonObject("specDiff");
        Assertions.assertThat(diffJson.get("base").getAsString()).isEqualTo("git:main:openapi.yml");
        Assertions.assertThat(diffJson.get("changedOperations").getAsInt()).isEqualTo(2);
        Assertions.assertThat(diffJson.getAsJsonArray("seedOnlyProducers").get(0).getAsString()).isEqualTo("/users");
    }
}
