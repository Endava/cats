package com.endava.cats.command.triage;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RequestTarget;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

@QuarkusTest
class ReferencedFieldExtractorTest {

    @Test
    void shouldExtractKnownPatternsColonPrefixQuotedAndUnquotedSubjects() {
        var extractor = new ReferencedFieldExtractor(new RequestSchemaLookup(null));
        JsonObject payload = JsonParser.parseString(
                "{\"email\":\"a@b.com\",\"value\":\"\",\"children\":[],\"items\":[{\"quantity\":1}],\"taxNumber\":\"\"}")
                .getAsJsonObject();

        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "User with email 'a@b.com' already exists", FailureIntent.UNIQUE)))
                .contains("email");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "Operator EQ requires a non-null value", FailureIntent.REQUIRE)))
                .contains("value");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "Expression must have at least one child", FailureIntent.REQUIRE)))
                .contains("children");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "items[0].quantity: must not be negative", FailureIntent.REMOVE)))
                .contains("items[*].quantity");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "The field 'taxNumber' is required", FailureIntent.REQUIRE)))
                .contains("taxNumber");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "Invalid value for 'email'", FailureIntent.REMOVE)))
                .contains("email");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "The field tax number must be provided", FailureIntent.REQUIRE)))
                .contains("taxNumber");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), new JsonObject(), "The shipping code is required", FailureIntent.REQUIRE)))
                .contains("shippingCode");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), new JsonObject(), "123: must be set", FailureIntent.REQUIRE)))
                .isEmpty();
    }

    @Test
    void shouldUseOpenApiRequestSchemaAndMutationTargetsForDisambiguation() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("postalCode", new StringSchema());
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/orders", new PathItem()
                .post(new Operation().requestBody(new RequestBody().content(
                        new Content().addMediaType("application/json", new MediaType().schema(schema)))))));
        var extractor = new ReferencedFieldExtractor(new RequestSchemaLookup(api));
        JsonObject payload = JsonParser.parseString("{\"existing\":\"ok\"}").getAsJsonObject();

        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "The field postal code must be set", FailureIntent.REQUIRE)))
                .contains("postalCode");
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                testCase(List.of()), payload, "The field unknown field must be set", FailureIntent.REQUIRE)))
                .isEmpty();

        TriageTestCase mutated = testCase(List.of(
                new RequestTarget(RequestTarget.Location.BODY, "existing"),
                new RequestTarget(RequestTarget.Location.QUERY, "filter")));
        Assertions.assertThat(extractor.extract(new ReferencedFieldExtractor.Context(
                mutated, payload, "'existing' is required", FailureIntent.REQUIRE)))
                .contains("existing");
        Assertions.assertThat(ReferencedFieldExtractor.isMutationTarget(mutated, "filter")).isTrue();
    }

    private static TriageTestCase testCase(List<RequestTarget> targets) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setFuzzer("RemoveFields");
        tc.setContractPath("/orders");
        tc.setPath("/orders");
        tc.setResult("error");
        tc.setResultReason("Bad request");
        tc.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/orders").payload("{}").build());
        tc.setResponse(CatsResponse.builder().responseCode(400).body("err").build());
        tc.getRequestProvenance().addMutationTargets(targets);
        return new TriageTestCase(1, tc);
    }
}
