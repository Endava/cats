package com.endava.cats.fuzzer.http;

import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.RepairHint;
import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.ValueDomain;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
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

    @Test
    void shouldHandleAllRepairDomainsAttemptLimitsAndImmutableFields() {
        Schema<?> intSchema = new Schema<>().type("integer");
        Schema<?> boolSchema = new Schema<>().type("boolean");
        Schema<?> constSchema = new Schema<>().type("string")._const("FIXED");
        Schema<?> singleEnum = new Schema<>().type("string")._enum(List.of("ONLY"));
        Schema<?> tinyStr = new Schema<>().type("string").maxLength(0);
        Schema<?> contradictoryLen = new Schema<>().type("string").minLength(5).maxLength(2);
        Schema<?> root = new Schema<>().type("object").discriminator(new Discriminator().propertyName("kind"));
        FuzzingData data = FuzzingData.builder()
                .path("/orders")
                .method(HttpMethod.POST)
                .reqSchema(root)
                .requestPropertyTypes(Map.of(
                        "count", intSchema, "active", boolSchema, "fixed", constSchema,
                        "single", singleEnum, "tiny", tinyStr, "badLen", contradictoryLen,
                        "kind", new Schema<>().type("string")))
                .parameterPropertyTypes(Map.of("flag", new Schema<>().type("string")))
                .build();

        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"fixed\":\"X\"}", data, "fixed",
                new RepairHint(List.of("fixed"), ValueDomain.INTEGER, List.of()), 0)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"single\":\"X\"}", data, "single",
                new RepairHint(List.of("single"), ValueDomain.INTEGER, List.of()), 0)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"kind\":\"A\"}", data, "kind",
                new RepairHint(List.of("kind"), ValueDomain.INTEGER, List.of()), 0)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"tiny\":\"X\"}", data, "tiny",
                new RepairHint(List.of("tiny"), ValueDomain.INTEGER, List.of()), 0)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"badLen\":\"X\"}", data, "badLen",
                new RepairHint(List.of("badLen"), ValueDomain.INTEGER, List.of()), 0)).isEmpty();

        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"count\":\"BAD\"}", data, "count",
                new RepairHint(List.of("count"), ValueDomain.INTEGER, List.of()), 0)).contains("{\"count\":1}");
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"count\":\"BAD\"}", data, "count",
                new RepairHint(List.of("count"), ValueDomain.INTEGER, List.of()), 1)).contains("{\"count\":0}");
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"count\":\"BAD\"}", data, "count",
                new RepairHint(List.of("count"), ValueDomain.INTEGER, List.of()), 2)).isEmpty();

        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"active\":\"BAD\"}", data, "active",
                new RepairHint(List.of("active"), ValueDomain.BOOLEAN, List.of()), 0)).contains("{\"active\":true}");
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"active\":\"BAD\"}", data, "active",
                new RepairHint(List.of("active"), ValueDomain.BOOLEAN, List.of()), 1)).contains("{\"active\":false}");
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"active\":\"BAD\"}", data, "active",
                new RepairHint(List.of("active"), ValueDomain.BOOLEAN, List.of()), 2)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"flag\":\"BAD\"}", data, "flag",
                new RepairHint(List.of("flag"), ValueDomain.BOOLEAN, List.of()), 0)).contains("{\"flag\":\"true\"}");

        String expectedDateTime = LocalDate.now(ZoneOffset.UTC).plusDays(2) + "T10:15:30Z";
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"ts\":\"BAD\"}", data, "ts",
                new RepairHint(List.of("ts"), ValueDomain.DATE_TIME, List.of()), 0))
                .contains("{\"ts\":\"%s\"}".formatted(expectedDateTime));
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"ts\":\"BAD\"}", data, "ts",
                new RepairHint(List.of("ts"), ValueDomain.DATE_TIME, List.of()), 1)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"d\":\"BAD\"}", data, "d",
                new RepairHint(List.of("d"), ValueDomain.DATE, List.of()), 1)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"uid\":\"BAD\"}", data, "uid",
                new RepairHint(List.of("uid"), ValueDomain.UUID, List.of()), 0)).isPresent();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"uid\":\"BAD\"}", data, "uid",
                new RepairHint(List.of("uid"), ValueDomain.UUID, List.of()), 1)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"x\":\"a\"}", data, "x",
                new RepairHint(List.of("x"), ValueDomain.ALLOWED_LITERAL, List.of("a")), 0)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"x\":\"a\"}", data, "x",
                new RepairHint(List.of("x"), ValueDomain.ALLOWED_LITERAL, List.of("b")), 5)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"x\":\"a\"}", data, "x",
                new RepairHint(List.of("x"), ValueDomain.UNKNOWN, List.of()), 0)).isEmpty();
    }

    @Test
    void shouldExtractNestedPrimitiveFieldsWithDepthAndCountCapsAndHandleEdgeSubsets() {
        String nested = "{\"a\":{\"b\":{\"c\":{\"d\":{\"tooDeep\":\"x\"},\"ok\":\"v\"}}},\"top\":\"1\"}";
        Map<String, String> extracted = InputRepairPlanner.extractSentPrimitiveFields(nested);
        Assertions.assertThat(extracted).containsEntry("top", "1").containsEntry("a#b#c#ok", "v")
                .doesNotContainKey("a#b#c#d#tooDeep");
        Assertions.assertThat(InputRepairPlanner.extractSentPrimitiveFields("[1,2,3]")).isEmpty();

        StringBuilder manyFields = new StringBuilder("{");
        for (int i = 0; i < 45; i++) {
            if (i > 0) {
                manyFields.append(",");
            }
            manyFields.append("\"f").append(i).append("\":\"").append(i).append("\"");
        }
        manyFields.append("}");
        Assertions.assertThat(InputRepairPlanner.extractSentPrimitiveFields(manyFields.toString())).hasSize(40);

        FuzzingData schemaless = FuzzingData.builder().path("").method(HttpMethod.POST).build();
        Assertions.assertThat(InputRepairPlanner.buildSimultaneousStringProjections("{\"a\":\"x\",\"b\":\"y\",\"n\":5}", schemaless))
                .hasSize(2);
        Assertions.assertThat(InputRepairPlanner.buildSimultaneousStringProjections("{\"a\":\"x\"}", schemaless)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.buildOptionalFieldDdminSubsets("[1,2]", schemaless)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.buildOptionalFieldDdminSubsets("{\"only\":1}", schemaless)).isEmpty();

        FuzzingData withRequired = FuzzingData.builder()
                .path("/items/{id}")
                .method(HttpMethod.POST)
                .allRequiredFields(List.of("req"))
                .build();
        List<String> subsets = InputRepairPlanner.buildOptionalFieldDdminSubsets(
                "{\"id\":\"1\",\"req\":\"must\",\"opt1\":1,\"opt2\":2,\"opt3\":3,\"opt4\":4}", withRequired);
        Assertions.assertThat(subsets)
                .hasSize(2)
                .allSatisfy(s -> Assertions.assertThat(s).contains("\"req\":\"must\"").contains("\"id\":\"1\""));
    }

    @Test
    void shouldHandleSpecialCharactersInFieldNamesWithoutJsonPathFailures() {
        Schema<?> plainStr = new Schema<>().type("string");
        FuzzingData data = FuzzingData.builder()
                .path("/special")
                .method(HttpMethod.POST)
                .requestPropertyTypes(Map.of(
                        "push.recipient", plainStr,
                        "1_property", plainStr,
                        "1_property.value", plainStr,
                        "employee[email]", plainStr,
                        "Get access token#client_id", plainStr))
                .build();

        String payload = "{\"push.recipient\":\"abc\",\"1_property\":\"x\",\"1_property.value\":\"y\","
                + "\"employee[email]\":\"a@b.com\",\"Get access token\":{\"client_id\":\"cid\"}}";

        List<String> projections = InputRepairPlanner.buildSimultaneousStringProjections(payload, data);
        Assertions.assertThat(projections).hasSize(2);
        Assertions.assertThat(projections.getFirst())
                .contains("\"push.recipient\":\"1\"")
                .contains("\"1_property\":\"1\"")
                .contains("\"1_property.value\":\"1\"")
                .contains("\"employee[email]\":\"1\"")
                .contains("\"Get access token\":{\"client_id\":\"1\"}");

        Assertions.assertThat(InputRepairPlanner.applyDomainRepair(payload, data, "employee[email]",
                        new RepairHint(List.of("employee[email]"), ValueDomain.INTEGER, List.of()), 0))
                .isPresent()
                .get()
                .asString()
                .contains("\"employee[email]\":\"1\"");
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair(payload, data, "Get access token#client_id",
                        new RepairHint(List.of("Get access token#client_id"), ValueDomain.INTEGER, List.of()), 0))
                .isPresent()
                .get()
                .asString()
                .contains("\"Get access token\":{\"client_id\":\"1\"}");
    }

    @Test
    void shouldHandleNullRequiredEntriesNonPrimitiveTargetsAndNoOpPrettyPrintedProjections() {
        List<String> requiredWithNull = new ArrayList<>();
        requiredWithNull.add(null);
        requiredWithNull.add("req");
        FuzzingData withNullRequired = FuzzingData.builder()
                .path("/items")
                .method(HttpMethod.POST)
                .allRequiredFields(requiredWithNull)
                .build();
        Assertions.assertThat(InputRepairPlanner.buildOptionalFieldDdminSubsets(
                        "{\"req\":\"keep\",\"opt1\":1,\"opt2\":2}", withNullRequired))
                .hasSize(2)
                .allSatisfy(s -> Assertions.assertThat(s).contains("\"req\":\"keep\""));

        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"obj\":{\"nested\":1}}", withNullRequired, "obj",
                new RepairHint(List.of("obj"), ValueDomain.INTEGER, List.of()), 0)).isEmpty();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"a\":\"x\"}", withNullRequired, null,
                new RepairHint(List.of("a"), ValueDomain.INTEGER, List.of()), 0)).isEmpty();

        FuzzingData schemaless = FuzzingData.builder().path("/items").method(HttpMethod.POST).build();
        Assertions.assertThat(InputRepairPlanner.buildSimultaneousStringProjections("{\n  \"a\": \"1\",\n  \"b\": \"1\"\n}", schemaless))
                .containsExactly("{\"a\":\"0\",\"b\":\"0\"}");
    }
}
