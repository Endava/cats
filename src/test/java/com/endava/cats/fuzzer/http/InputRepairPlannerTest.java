package com.endava.cats.fuzzer.http;

import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.RepairHint;
import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.ValueDomain;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

@QuarkusTest
class InputRepairPlannerTest {

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(0);
    }

    @Test
    void shouldBuildSimultaneousProjectionsOnlyForUnconstrainedStringFields() {
        Schema<?> plainStr = new Schema<>().type("string");
        Schema<?> enumStr = new Schema<>().type("string")._enum(List.of("OPEN", "CLOSED"));
        Schema<?> uuidStr = new Schema<>().type("string").format("uuid");
        FuzzingData data = FuzzingData.builder()
                .path("/tasks/{id}")
                .method(HttpMethod.POST)
                .requestPropertyTypes(Map.of("QTY", plainStr, "Total", plainStr, "status", enumStr, "ref", uuidStr))
                .build();

        String payload = "{\"id\":\"p1\",\"QTY\":\"ABC\",\"Total\":\"XYZ\",\"status\":\"OPEN\",\"ref\":\"11111111-1111-1111-1111-111111111111\"}";
        List<String> projections = InputRepairPlanner.buildSimultaneousStringProjections(payload, data);

        Assertions.assertThat(projections).hasSize(2);
        Assertions.assertThat(projections.getFirst())
                .contains("\"QTY\":\"1\"")
                .contains("\"Total\":\"1\"")
                .contains("\"status\":\"OPEN\"")
                .contains("\"id\":\"p1\"");
        Assertions.assertThat(projections.getLast())
                .contains("\"QTY\":\"0\"")
                .contains("\"Total\":\"0\"");
    }

    @Test
    void shouldBuildDdminHalvesAndPairSubsetsWhilePreservingRequiredFields() {
        FuzzingData data = FuzzingData.builder()
                .path("/permissions")
                .method(HttpMethod.POST)
                .allRequiredFields(List.of())
                .build();
        String payload = "{\"a\":1,\"b\":2,\"c\":3,\"d\":4}";

        List<String> subsets = InputRepairPlanner.buildOptionalFieldDdminSubsets(payload, data);

        Assertions.assertThat(subsets)
                .contains("{\"a\":1,\"b\":2}", "{\"c\":3,\"d\":4}", "{\"a\":1,\"c\":3}");
    }

    @Test
    void shouldApplyFutureDateAndLiteralRepairsAndRespectMinLength() {
        Schema<?> minLenStr = new Schema<>().type("string").minLength(3);
        FuzzingData data = FuzzingData.builder()
                .path("/search")
                .method(HttpMethod.POST)
                .requestPropertyTypes(Map.of("code", minLenStr))
                .build();

        String repairedNum = InputRepairPlanner.applyDomainRepair("{\"code\":\"ABC\"}", data, "code",
                new RepairHint(List.of("code"), ValueDomain.INTEGER, List.of()), 0).orElseThrow();
        Assertions.assertThat(repairedNum).isEqualTo("{\"code\":\"001\"}");

        String repairedDate = InputRepairPlanner.applyDomainRepair("{\"when\":\"BAD\"}", data, "when",
                new RepairHint(List.of("when"), ValueDomain.DATE, List.of()), 0).orElseThrow();
        String expectedDate = LocalDate.now(ZoneOffset.UTC).plusDays(2).toString();
        Assertions.assertThat(repairedDate).isEqualTo("{\"when\":\"%s\"}".formatted(expectedDate));

        String repairedLit = InputRepairPlanner.applyDomainRepair("{\"dir\":\"BAD\"}", data, "dir",
                new RepairHint(List.of("dir"), ValueDomain.ALLOWED_LITERAL, List.of("asc", "desc")), 1).orElseThrow();
        Assertions.assertThat(repairedLit).isEqualTo("{\"dir\":\"desc\"}");
    }
}
