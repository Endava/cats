package com.endava.cats.report;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

@QuarkusTest
class RequestShapeTest {

    @Test
    void shouldComputeTheSameShapeFromPreparedDiscriminatorPaths() {
        CatsRequest card = request("POST", """
                {"payload":{"type":"CARD","details":{"kind":"VISA"}}}""", "application/json");
        List<String> keys = Arrays.asList("payload#TYPE", "kind", " ", null);
        RequestShape.DiscriminatorPaths prepared = RequestShape.DiscriminatorPaths.of(keys);
        CatsTestCase testCase = new CatsTestCase();
        testCase.setRequest(card);

        Assertions.assertThat(prepared.paths()).containsExactlyInAnyOrder("payload.type", "kind");
        Assertions.assertThat(prepared.nestedSuffixes()).containsExactly(".payload.type");
        Assertions.assertThat(RequestShape.of(testCase, prepared)).isEqualTo(RequestShape.of(card, keys))
                .isNotEqualTo(RequestShape.of(card));
        Assertions.assertThat(RequestShape.DiscriminatorPaths.of(null).paths()).isEmpty();
        Assertions.assertThat(RequestShape.of((CatsTestCase) null, prepared)).isNull();
    }

    @Test
    void shouldIgnoreRandomScalarValuesAndArrayLengthForSameVariant() {
        CatsRequest first = request("POST", """
                [{"channel":"WEB","format":{"type":"NUMERIC","length":17},"payload":{"type":"CARD","number":"4111","expiryMonth":8}}]""",
                "application/json; charset=UTF-8");
        CatsRequest second = request("POST", """
                [{"channel":"MOBILE","format":{"type":"UUID","length":18},"payload":{"type":"CARD","number":"5500","expiryMonth":4}},
                 {"channel":"APP","format":{"type":"ALPHANUMERIC","length":12},"payload":{"type":"CARD","number":"3700","expiryMonth":11}}]""",
                "application/json");

        Assertions.assertThat(RequestShape.of(first, Set.of("payload#type")))
                .hasSize(16)
                .isEqualTo(RequestShape.of(second, Set.of("payload#type")));
    }

    @Test
    void shouldDistinguishOneOfVariantsAndOptionalFieldSubsets() {
        CatsRequest card = request("POST", """
                [{"format":{"type":"NUMERIC"},"payload":{"type":"CARD","number":"4111","cvv":"123"}}]""", "application/json");
        CatsRequest address = request("POST", """
                [{"format":{"type":"NUMERIC"},"payload":{"type":"ADDRESS","street":"Main","city":"NYC"}}]""", "application/json");
        CatsRequest cardWithSuppliedToken = request("POST", """
                [{"format":{"type":"NUMERIC"},"suppliedToken":"TKN1","payload":{"type":"CARD","number":"4111","cvv":"123"}}]""", "application/json");

        String cardShape = RequestShape.of(card);
        String addressShape = RequestShape.of(address);
        String suppliedShape = RequestShape.of(cardWithSuppliedToken);

        Assertions.assertThat(cardShape).hasSize(16)
                .isNotEqualTo(addressShape)
                .isNotEqualTo(suppliedShape);
        Assertions.assertThat(addressShape).isNotEqualTo(suppliedShape);
    }

    @Test
    void shouldDistinguishIdenticalFieldVariantsUsingDeclaredDiscriminatorOnly() {
        CatsRequest debit = request("POST", """
                [{"format":{"type":"NUMERIC"},"payload":{"type":"DEBIT","number":"4111"}}]""", "application/json");
        CatsRequest debitDifferentFormat = request("POST", """
                [{"format":{"type":"UUID"},"payload":{"type":"DEBIT","number":"5500"}}]""", "application/json");
        CatsRequest credit = request("POST", """
                [{"format":{"type":"NUMERIC"},"payload":{"type":"CREDIT","number":"4111"}}]""", "application/json");

        Set<String> discriminators = Set.of("payload#type");
        Assertions.assertThat(RequestShape.of(debit, discriminators))
                .isEqualTo(RequestShape.of(debitDifferentFormat, discriminators))
                .isNotEqualTo(RequestShape.of(credit, discriminators));
    }

    @Test
    void shouldMatchRootDiscriminatorWithoutMatchingNestedHomonym() {
        CatsRequest first = request("POST", """
                {"type":"A","format":{"type":"NUMERIC"}}""", "application/json");
        CatsRequest second = request("POST", """
                {"type":"A","format":{"type":"UUID"}}""", "application/json");
        CatsRequest third = request("POST", """
                {"type":"B","format":{"type":"NUMERIC"}}""", "application/json");

        Set<String> discriminators = Set.of("type");
        Assertions.assertThat(RequestShape.of(first, discriminators))
                .isEqualTo(RequestShape.of(second, discriminators))
                .isNotEqualTo(RequestShape.of(third, discriminators));
    }

    @Test
    void shouldDistinguishHttpMethodAndContentType() {
        CatsRequest postJson = request("POST", "{\"id\":1}", "application/json");
        CatsRequest putJson = request("PUT", "{\"id\":1}", "application/json");
        CatsRequest postPatch = request("POST", "{\"id\":1}", "application/merge-patch+json");

        Assertions.assertThat(RequestShape.of(postJson))
                .isNotEqualTo(RequestShape.of(putJson))
                .isNotEqualTo(RequestShape.of(postPatch));
    }

    @Test
    void shouldReturnNullForMissingNonStructuredMalformedOrExtremePayloads() {
        Assertions.assertThat(RequestShape.of((CatsRequest) null)).isNull();
        Assertions.assertThat(RequestShape.of((CatsTestCase) null)).isNull();
        Assertions.assertThat(RequestShape.of(request("GET", "", "application/json"))).isNull();
        Assertions.assertThat(RequestShape.of(request("POST", "plain text", "text/plain"))).isNull();
        Assertions.assertThat(RequestShape.of(request("POST", "12345", "application/json"))).isNull();
        Assertions.assertThat(RequestShape.of(request("POST", "{\"broken\":", "application/json"))).isNull();
        Assertions.assertThat(RequestShape.of(request("POST", "{\"a\":1} trailing", "application/json"))).isNull();
        Assertions.assertThat(RequestShape.of(request("POST", "/*cats*/{\"a\":1}", "application/json"))).isNull();
        Assertions.assertThat(RequestShape.of(request("POST", "{\"nan\": NaN}", "application/json"))).isNull();
        Assertions.assertThat(RequestShape.of(request("POST",
                "{\"a\":\"" + "x".repeat(RequestShape.MAX_PAYLOAD_LENGTH) + "\"}", "application/json"))).isNull();

        String deeplyNested = "{\"a\":".repeat(40) + "1" + "}".repeat(40);
        Assertions.assertThat(RequestShape.of(request("POST", deeplyNested, "application/json"))).isNull();
        String extremeNesting = "[".repeat(1024) + "0" + "]".repeat(1024);
        Assertions.assertThat(RequestShape.of(request("POST", extremeNesting, "application/json"))).isNull();

        // Escaped quotes and braces inside JSON strings should not trip nesting detection
        String escapedBraces = "{\"msg\":\"{\\\"nested\\\":[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]}\"}";
        CatsTestCase tc = new CatsTestCase();
        tc.setRequest(request("POST", escapedBraces, "application/json"));
        Assertions.assertThat(RequestShape.of(tc)).hasSize(16);
        Assertions.assertThat(RequestShape.of(tc, Set.of("msg"))).hasSize(16);

        // Exceeding MAX_FEATURES (256) returns null
        StringBuilder manyFields = new StringBuilder("{");
        for (int i = 0; i < 260; i++) {
            if (i > 0) {
                manyFields.append(',');
            }
            manyFields.append("\"f").append(i).append("\":1");
        }
        manyFields.append('}');
        Assertions.assertThat(RequestShape.of(request("POST", manyFields.toString(), "application/json"))).isNull();
    }

    private static CatsRequest request(String method, String payload, String contentType) {
        return CatsRequest.builder()
                .httpMethod(method)
                .payload(payload)
                .headers(List.of(new KeyValuePair<>("Content-Type", contentType)))
                .build();
    }
}
