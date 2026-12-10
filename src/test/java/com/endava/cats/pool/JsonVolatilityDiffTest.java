package com.endava.cats.pool;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class JsonVolatilityDiffTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"null", "true", "{", "[] trailing"})
    void shouldRequireTwoComparableContainers(String invalid) {
        assertThat(JsonVolatilityDiff.diffBodies(invalid, "{}")).isEmpty();
        assertThat(JsonVolatilityDiff.diffBodies("{}", invalid)).isEmpty();
    }

    @Test
    void shouldCompareNumericZerosButDistinguishBooleansAndEmptyCollections() {
        var result = JsonVolatilityDiff.diffBodies(
                """
                {"number":-0.00,"flag":false,"values":[]}
                """,
                """
                {"number":0e2,"flag":"false","values":{}}
                """).orElseThrow();

        assertThat(result.equalPaths()).containsExactly("$.number");
        assertThat(result.differingPaths()).containsExactlyInAnyOrder("$.flag", "$.values");
    }

    @Test
    void shouldBoundTraversalAndRejectOversizedBodies() {
        String deepField = "[".repeat(18) + "42" + "]".repeat(18);
        String body = "{\"shallow\":true,\"deep\":" + deepField + "}";
        String changedDeep = "{\"shallow\":true,\"deep\":" + "[".repeat(18) + "43" + "]".repeat(18) + "}";

        assertThat(JsonVolatilityDiff.snapshot(body)).isPresent();
        var diff = JsonVolatilityDiff.diffBodies(body, changedDeep).orElseThrow();
        assertThat(diff.equalPaths()).containsExactly("$.shallow");
        assertThat(diff.differingPaths()).containsExactly("$.deep" + "[]".repeat(15));
        assertThat(JsonVolatilityDiff.primitiveStringsByPath(body)).containsOnlyKeys("$.shallow");
        assertThat(JsonVolatilityDiff.snapshot("[\"" + "a".repeat(JsonVolatilityDiff.MAX_BODY_LENGTH) + "\"]")).isEmpty();
    }

    @Test
    void shouldRecognizeOnlyStrictPrefixesAsTruncations() {
        assertThat(JsonVolatilityDiff.isPrefixTruncation(" ab ", Set.of(" ABC "))).isTrue();
        assertThat(JsonVolatilityDiff.isPrefixTruncation("abc", Set.of("ABC"))).isFalse();
        assertThat(JsonVolatilityDiff.isPrefixTruncation("ab", null)).isFalse();
        assertThat(JsonVolatilityDiff.isPrefixTruncation("ab", Set.of())).isFalse();
        assertThat(JsonVolatilityDiff.isPrefixTruncation(" ", Set.of("ABC"))).isFalse();
    }

    @Test
    void shouldNormalizeEmptyPathsAndRepeatedArraySuffixes() {
        assertThat(JsonVolatilityDiff.normalizePath(" ")).isEmpty();
        assertThat(JsonVolatilityDiff.leafKey(JsonVolatilityDiff.normalizePath(" items[][] "))).isEqualTo("items");
        assertThat(JsonVolatilityDiff.leafKey("$[][]")).isEmpty();
        assertThat(JsonVolatilityDiff.leafKey("$.timestamp#length")).isEmpty();
    }

    @Test
    void shouldReportArrayLengthChangeEvenWhenAddedItemOnlyContainsVolatileTimestamp() {
        String before = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"}]}";
        String afterAdded = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"},{\"timestamp\":\"2026-12-07T10:00:05Z\"}]}";
        String afterSameLength = "{\"events\":[{\"timestamp\":\"2026-12-07T10:00:05Z\"}]}";

        var addedDiff = JsonVolatilityDiff.diffBodies(before, afterAdded).orElseThrow();
        assertThat(addedDiff.differingPaths()).containsExactlyInAnyOrder("$.events#length", "$.events[].timestamp");

        var sameLengthDiff = JsonVolatilityDiff.diffBodies(before, afterSameLength).orElseThrow();
        assertThat(sameLengthDiff.differingPaths()).containsExactly("$.events[].timestamp");
    }

    @Test
    void shouldDistinguishNestedArrayLengthChangesAcrossSiblingGroupInstances() {
        String before = """
                {"groups":[
                  {"id":"A","events":[{"timestamp":"t1"}]},
                  {"id":"B","events":[{"timestamp":"b1"}]}
                ]}
                """;
        String afterGroupAChanged = """
                {"groups":[
                  {"id":"A","events":[{"timestamp":"t1"},{"timestamp":"t2"}]},
                  {"id":"B","events":[{"timestamp":"b1"}]}
                ]}
                """;
        String probeGroupBChanged = """
                {"groups":[
                  {"id":"B","events":[{"timestamp":"b1"},{"timestamp":"b2"}]},
                  {"id":"A","events":[{"timestamp":"t1"},{"timestamp":"t2"}]}
                ]}
                """;
        String probeGroupAChangedAgain = """
                {"groups":[
                  {"id":"A","events":[{"timestamp":"t1"},{"timestamp":"t2"},{"timestamp":"t3"}]},
                  {"id":"B","events":[{"timestamp":"b1"}]}
                ]}
                """;

        assertThat(JsonVolatilityDiff.persistentDiffs(before, afterGroupAChanged, probeGroupBChanged,
                path -> path.endsWith(".timestamp")).orElseThrow())
                .containsExactly("$.groups[].events#length");
        assertThat(JsonVolatilityDiff.persistentDiffs(before, afterGroupAChanged, probeGroupAChangedAgain,
                path -> path.endsWith(".timestamp")).orElseThrow())
                .isEmpty();
    }

    @Test
    void shouldReportArrayLengthChangeWhenTimestampOnlyArrayIsCreatedOrRemoved() {
        String withoutEvents = "{\"id\":1}";
        String withEvents = "{\"id\":1,\"events\":[{\"timestamp\":\"2026-12-07T10:00:00Z\"}]}";

        var createdDiff = JsonVolatilityDiff.diffBodies(withoutEvents, withEvents).orElseThrow();
        assertThat(createdDiff.differingPaths()).containsExactlyInAnyOrder("$.events#length", "$.events[].timestamp");

        var removedDiff = JsonVolatilityDiff.diffBodies(withEvents, withoutEvents).orElseThrow();
        assertThat(removedDiff.differingPaths()).containsExactlyInAnyOrder("$.events#length", "$.events[].timestamp");

        assertThat(JsonVolatilityDiff.persistentDiffs(withoutEvents, withEvents, withEvents,
                path -> path.endsWith(".timestamp")).orElseThrow()).containsExactly("$.events#length");
        assertThat(JsonVolatilityDiff.persistentDiffs(withEvents, withoutEvents, withoutEvents,
                path -> path.endsWith(".timestamp")).orElseThrow()).containsExactly("$.events#length");
        assertThat(JsonVolatilityDiff.persistentDiffs(withoutEvents, withEvents, withoutEvents,
                path -> path.endsWith(".timestamp")).orElseThrow()).isEmpty();
        assertThat(JsonVolatilityDiff.persistentDiffs(withEvents, withoutEvents, withEvents,
                path -> path.endsWith(".timestamp")).orElseThrow()).isEmpty();
    }

    @Test
    void shouldHandleScalarArraysAcrossAddRemoveReplaceAndReadVolatileControls() {
        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"states\":[\"draft\"]}",
                "{\"states\":[\"approved\"]}",
                "{\"states\":[\"approved\",\"queued\"]}",
                _ -> false).orElseThrow()).containsExactly("$.states[]");

        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"states\":[\"draft\",\"queued\"]}",
                "{\"states\":[\"approved\",\"queued\"]}",
                "{\"states\":[\"approved\"]}",
                _ -> false).orElseThrow()).containsExactly("$.states[]");

        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"states\":[\"draft\",\"n0\"]}",
                "{\"states\":[\"approved\",\"n1\"]}",
                "{\"states\":[\"approved\",\"n2\"]}",
                _ -> false).orElseThrow()).containsExactly("$.states[]");

        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"nonces\":[\"n0\"]}",
                "{\"nonces\":[\"n1\"]}",
                "{\"nonces\":[\"n2\"]}",
                _ -> false).orElseThrow()).isEmpty();

        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"log\":[\"t1\"]}",
                "{\"log\":[\"t1\",\"t2\"]}",
                "{\"log\":[\"t1\",\"t2\",\"t3\"]}",
                _ -> false).orElseThrow()).isEmpty();

        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"queue\":[\"a\",\"b\",\"c\"]}",
                "{\"queue\":[\"a\",\"b\"]}",
                "{\"queue\":[\"a\"]}",
                _ -> false).orElseThrow()).isEmpty();

        var scalarAddDiff = JsonVolatilityDiff.diffBodies("{\"states\":[\"approved\"]}", "{\"states\":[\"approved\",\"queued\"]}").orElseThrow();
        assertThat(scalarAddDiff.volatileCandidatePaths()).containsExactly("$.states#length");
    }

    @Test
    void shouldPreservePersistentAddedOrRemovedObjectsWhenConfirmationReadAddsOrRemovesDifferentObject() {
        String one = "{\"items\":[{\"id\":1,\"sku\":\"A\"}]}";
        String twoAdded = "{\"items\":[{\"id\":1,\"sku\":\"A\"},{\"id\":2,\"sku\":\"B\"}]}";
        String probeAddedDifferent = "{\"items\":[{\"id\":1,\"sku\":\"A\"},{\"id\":2,\"sku\":\"B\"},{\"id\":3,\"sku\":\"C\"}]}";
        String probeRemovedDifferent = "{\"items\":[{\"id\":2,\"sku\":\"B\"}]}";

        assertThat(JsonVolatilityDiff.persistentDiffs(one, twoAdded, probeAddedDifferent, _ -> false).orElseThrow())
                .contains("$.items[].id", "$.items[].sku");
        assertThat(JsonVolatilityDiff.persistentDiffs(one, twoAdded, probeRemovedDifferent, _ -> false).orElseThrow())
                .contains("$.items[].id", "$.items[].sku");
        assertThat(JsonVolatilityDiff.persistentDiffs(twoAdded, one,
                "{\"items\":[{\"id\":1,\"sku\":\"A\"},{\"id\":3,\"sku\":\"C\"}]}", _ -> false).orElseThrow())
                .contains("$.items[].id", "$.items[].sku");

        assertThat(JsonVolatilityDiff.persistentDiffs(twoAdded, one, twoAdded, _ -> false).orElseThrow()).isEmpty();
        assertThat(JsonVolatilityDiff.persistentDiffs(one, twoAdded, one, _ -> false).orElseThrow()).isEmpty();
        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"items\":[{\"id\":1,\"qty\":10},{\"id\":2,\"qty\":20}]}",
                "{\"items\":[{\"id\":1,\"qty\":10}]}",
                "{\"items\":[{\"id\":1,\"qty\":10},{\"id\":2,\"qty\":25}]}",
                _ -> false).orElseThrow()).isEmpty();

        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"items\":[{\"id\":1,\"name\":\"A\"},{\"id\":null,\"name\":\"B\"}]}",
                "{\"items\":[{\"id\":1,\"name\":\"A\"}]}",
                "{\"items\":[{\"id\":1,\"name\":\"A\"},{\"id\":null,\"name\":\"C\"}]}",
                _ -> false).orElseThrow()).contains("$.items[].name");
        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"items\":[{\"id\":1,\"name\":\"A\"},{\"id\":\"\",\"name\":\"B\"}]}",
                "{\"items\":[{\"id\":1,\"name\":\"A\"}]}",
                "{\"items\":[{\"id\":1,\"name\":\"A\"},{\"id\":\"\",\"name\":\"C\"}]}",
                _ -> false).orElseThrow()).contains("$.items[].name");
        assertThat(JsonVolatilityDiff.persistentDiffs(
                "{\"items\":[{\"id\":1,\"name\":\"A\"},{\"id\":\"   \",\"name\":\"B\"}]}",
                "{\"items\":[{\"id\":1,\"name\":\"A\"}]}",
                "{\"items\":[{\"id\":1,\"name\":\"A\"},{\"id\":\"   \",\"name\":\"C\"}]}",
                _ -> false).orElseThrow()).contains("$.items[].name");
    }

    @Test
    void shouldMatchMoreThan100ReorderedObjectsWithChangingTimestampsByUniqueKeys() {
        StringBuilder firstJson = new StringBuilder("{\"items\":[");
        StringBuilder reorderedSameQty = new StringBuilder("{\"items\":[");
        StringBuilder reorderedChangedQty = new StringBuilder("{\"items\":[");
        StringBuilder reorderedSwappedQty = new StringBuilder("{\"items\":[");
        int count = 101;
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                firstJson.append(',');
                reorderedSameQty.append(',');
                reorderedChangedQty.append(',');
                reorderedSwappedQty.append(',');
            }
            int rev = count - 1 - i;
            firstJson.append("{\"accountId\":\"shared\",\"id\":").append(i)
                    .append(",\"qty\":").append(i + 1)
                    .append(",\"timestamp\":\"2026-12-07T10:00:").append(String.format("%02d", i % 60)).append("Z\"}");
            reorderedSameQty.append("{\"accountId\":\"shared\",\"id\":").append(rev)
                    .append(",\"qty\":").append(rev + 1)
                    .append(",\"timestamp\":\"2026-12-07T11:00:").append(String.format("%02d", i % 60)).append("Z\"}");
            int changedQty = rev == 42 ? 999 : rev + 1;
            reorderedChangedQty.append("{\"accountId\":\"shared\",\"id\":").append(rev)
                    .append(",\"qty\":").append(changedQty)
                    .append(",\"timestamp\":\"2026-12-07T11:00:").append(String.format("%02d", i % 60)).append("Z\"}");
            int swappedQty = rev == 1 ? 3 : (rev == 2 ? 2 : rev + 1);
            reorderedSwappedQty.append("{\"accountId\":\"shared\",\"id\":").append(rev)
                    .append(",\"qty\":").append(swappedQty)
                    .append(",\"timestamp\":\"2026-12-07T11:00:").append(String.format("%02d", i % 60)).append("Z\"}");
        }
        firstJson.append("]}");
        reorderedSameQty.append("]}");
        reorderedChangedQty.append("]}");
        reorderedSwappedQty.append("]}");

        var sameDiff = JsonVolatilityDiff.diffBodies(firstJson.toString(), reorderedSameQty.toString()).orElseThrow();
        assertThat(sameDiff.differingPaths()).containsExactly("$.items[].timestamp");

        var changedDiff = JsonVolatilityDiff.diffBodies(firstJson.toString(), reorderedChangedQty.toString()).orElseThrow();
        assertThat(changedDiff.differingPaths()).containsExactlyInAnyOrder("$.items[].timestamp", "$.items[].qty");

        var swappedDiff = JsonVolatilityDiff.diffBodies(firstJson.toString(), reorderedSwappedQty.toString()).orElseThrow();
        assertThat(swappedDiff.differingPaths()).containsExactlyInAnyOrder("$.items[].timestamp", "$.items[].qty");

        StringBuilder dupFirst = new StringBuilder("{\"items\":[");
        StringBuilder dupReversed = new StringBuilder("{\"items\":[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                dupFirst.append(',');
                dupReversed.append(',');
            }
            int q1 = i < 50 ? 1 : 2;
            int q2 = i < 51 ? 2 : 1;
            dupFirst.append("{\"sku\":\"X\",\"qty\":").append(q1).append(",\"timestamp\":\"t").append(i).append("\"}");
            dupReversed.append("{\"sku\":\"X\",\"qty\":").append(q2).append(",\"timestamp\":\"u").append(i).append("\"}");
        }
        dupFirst.append("]}");
        dupReversed.append("]}");

        var dupDiff = JsonVolatilityDiff.diffBodies(dupFirst.toString(), dupReversed.toString()).orElseThrow();
        assertThat(dupDiff.differingPaths()).containsExactly("$.items[].timestamp");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void shouldRequireAllThreeSnapshotsToBeValidContainers(int invalidIndex) {
        String[] bodies = {"{}", "{}", "{}"};
        bodies[invalidIndex] = "null";

        assertThat(JsonVolatilityDiff.persistentDiffs(bodies[0], bodies[1], bodies[2], null)).isEmpty();
    }

    @Test
    void shouldRecordNestedArrayChangesAlongsideReorderedUnchangedArrays() {
        var changed = JsonVolatilityDiff.persistentDiffs(
                "{\"groups\":[[\"keep\"],[1]]}",
                "{\"groups\":[[2,3],[\"keep\"]]}",
                "{\"groups\":[[\"keep\"],[2,3]]}", null);

        assertThat(changed.orElseThrow()).containsExactlyInAnyOrder("$.groups[]#length", "$.groups[][]");
    }

    @Test
    void shouldTrackAddedObjectShapeAndIgnoreTransientValues() {
        String before = "{\"items\":[]}";
        String after = """
                {"items":[{"id":"a","info":{},"tags":["original"],"nonce":1,"temporary":true}]}
                """;
        String confirmation = """
                {"items":[{"id":"a","info":{},"tags":["updated"],"nonce":2}]}
                """;

        assertThat(JsonVolatilityDiff.persistentDiffs(before, after, confirmation, "$.items[].nonce"::equals)
                .orElseThrow()).containsExactlyInAnyOrder("$.items#length", "$.items[].id",
                "$.items[].info", "$.items[].tags#length");
    }

    @Test
    void shouldTrackRemovedObjectLeavesIncludingNestedArraysAndExcludeIgnoredLeaves() {
        String before = """
                {"items":[{"id":"a","tags":["red","blue"],"nonce":1}],"metadata":{"status":"old"},"transient":1}
                """;
        String after = "{\"items\":[]}";
        Set<String> ignored = Set.of("$.items[].nonce", "$.transient");

        assertThat(JsonVolatilityDiff.persistentDiffs(before, after, after, ignored::contains).orElseThrow())
                .containsExactlyInAnyOrder("$.items#length", "$.items[].id", "$.items[].tags[]", "$.metadata");
    }

    @Test
    void shouldConfirmAnObjectReplacementButIgnoreVolatileScalarArrayItems() {
        String before = "{\"detail\":1,\"values\":[1]}";
        String after = "{\"detail\":{},\"values\":[2]}";

        assertThat(JsonVolatilityDiff.persistentDiffs(before, after, after, "$.values[]"::equals).orElseThrow())
                .containsExactly("$.detail");
    }

    @Test
    void shouldRetainDistinctPayloadDifferencesWhenLargeCollectionHasNoPairingKey() {
        String before = java.util.stream.IntStream.range(0, 101)
                .mapToObj(index -> "{\"value\":\"before-" + index + "\"}")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        String after = java.util.stream.IntStream.range(0, 101)
                .mapToObj(index -> "{\"value\":\"after-" + index + "\"}")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));

        assertThat(JsonVolatilityDiff.diffBodies(before, after).orElseThrow().volatileCandidatePaths())
                .containsExactly("$[].value");
    }
}
