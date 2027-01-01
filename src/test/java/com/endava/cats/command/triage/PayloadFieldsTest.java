package com.endava.cats.command.triage;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

@QuarkusTest
class PayloadFieldsTest {

    @Test
    void shouldNavigateDottedAndWildcardPathsAndEvaluateBlankElements() {
        JsonObject root = JsonParser.parseString("""
                {
                  "user": {"name": "alice", "blank": "   ", "nil": null, "emptyObj": {}},
                  "items": [{"qty": 3, "tags": []}],
                  "emptyArr": [],
                  "scalar": 42,
                  "deep": {"l1": {"l2": {"l3": {"l4": "too-deep"}}}}
                }
                """).getAsJsonObject();

        Assertions.assertThat(PayloadFields.valueAt(root, "user.name"))
                .isPresent().get().extracting(JsonElement::getAsString).isEqualTo("alice");
        Assertions.assertThat(PayloadFields.valueAt(root, "items[*].qty"))
                .isPresent().get().extracting(JsonElement::getAsInt).isEqualTo(3);
        Assertions.assertThat(PayloadFields.valueAt(root, "emptyArr[*].qty")).isEmpty();
        Assertions.assertThat(PayloadFields.valueAt(root, "scalar.nested")).isEmpty();
        Assertions.assertThat(PayloadFields.valueAt(root, "scalar[*]")).isEmpty();

        Assertions.assertThat(PayloadFields.isBlank(Optional.empty())).isTrue();
        Assertions.assertThat(PayloadFields.isBlank(PayloadFields.valueAt(root, "user.nil"))).isTrue();
        Assertions.assertThat(PayloadFields.isBlank(PayloadFields.valueAt(root, "user.blank"))).isTrue();
        Assertions.assertThat(PayloadFields.isBlank(PayloadFields.valueAt(root, "user.emptyObj"))).isTrue();
        Assertions.assertThat(PayloadFields.isBlank(PayloadFields.valueAt(root, "emptyArr"))).isTrue();
        Assertions.assertThat(PayloadFields.isBlank(PayloadFields.valueAt(root, "user.name"))).isFalse();
        Assertions.assertThat(PayloadFields.isBlank(PayloadFields.valueAt(root, "items"))).isFalse();
        Assertions.assertThat(PayloadFields.isBlank(PayloadFields.valueAt(root, "user"))).isFalse();

        Assertions.assertThat(PayloadFields.findFieldPath(root, "qty")).contains("items[*].qty");
        Assertions.assertThat(PayloadFields.findFieldPath(root, "l4")).isEmpty();

        List<PayloadFields.PrimitiveField> primitives = PayloadFields.primitiveFields(root);
        Assertions.assertThat(primitives).extracting(PayloadFields.PrimitiveField::path)
                .contains("user.name", "user.blank", "items[*].qty", "scalar")
                .doesNotContain("deep.l1.l2.l3.l4");
    }
}
