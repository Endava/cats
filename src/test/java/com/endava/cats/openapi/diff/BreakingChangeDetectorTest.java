package com.endava.cats.openapi.diff;

import com.endava.cats.openapi.diff.BreakingChangeDetector.OperationPair;
import com.endava.cats.openapi.diff.SpecDiffModels.BreakingChange;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class BreakingChangeDetectorTest {
    private static final OperationPair ORDERS = new OperationPair(null, null, "POST", "/orders");

    @Test
    void shouldDetectNewRequiredBodiesButAllowNewOptionalBodies() {
        List<BreakingChange> breaks = new ArrayList<>();
        BreakingChangeDetector.detectRequestBodyBreaks(ORDERS, null, new RequestBody().required(false), breaks);
        Assertions.assertThat(breaks).isEmpty();

        BreakingChangeDetector.detectRequestBodyBreaks(ORDERS, null, new RequestBody().required(true), breaks);
        Assertions.assertThat(breaks).extracting(BreakingChange::category)
                .containsExactly("NEW_REQUIRED_REQUEST_BODY");
    }

    @Test
    void shouldIdentifyNarrowingAtTheRequestPropertyAndArrayItemThatChanged() {
        Schema<?> before = new ObjectSchema()
                .addProperty("count", new IntegerSchema().minimum(BigDecimal.ZERO).maximum(BigDecimal.TEN))
                .addProperty("names", new ArraySchema().minItems(1).maxItems(8)
                        .items(new StringSchema().maxLength(30)))
                .addProperty("format", new StringSchema())
                .addProperty("removed", new StringSchema())
                .addProperty("state", new StringSchema()._enum(List.of("new", "ready")));
        Schema<?> after = new ObjectSchema().required(List.of("count"))
                .addProperty("count", new IntegerSchema().minimum(BigDecimal.ONE).maximum(BigDecimal.valueOf(9)))
                .addProperty("names", new ArraySchema().minItems(2).maxItems(6)
                        .items(new StringSchema().maxLength(20)))
                .addProperty("format", new StringSchema()._enum(List.of("small")))
                .addProperty("state", new StringSchema()._enum(List.of("ready")));
        RequestBody oldBody = new RequestBody().required(false).content(content("application/json", before)
                .addMediaType("text/plain", new MediaType()));
        RequestBody newBody = new RequestBody().required(true).content(content("application/json", after));

        List<BreakingChange> breaks = new ArrayList<>();
        BreakingChangeDetector.detectRequestBodyBreaks(ORDERS, oldBody, newBody, breaks);

        Assertions.assertThat(breaks).extracting(BreakingChange::description).containsExactlyInAnyOrder(
                "Request body changed from optional to required",
                "Removed request media type 'text/plain'",
                "Field 'count' became required in requestBody",
                "Tightened minimum on requestBody.count (0 -> 1)",
                "Tightened maximum on requestBody.count (10 -> 9)",
                "Tightened minItems on requestBody.names (1 -> 2)",
                "Tightened maxItems on requestBody.names (8 -> 6)",
                "Tightened maxLength on requestBody.names[] (30 -> 20)",
                "Added enum restriction on requestBody.format",
                "Removed enum value(s) [new] on requestBody.state");
    }

    @Test
    void shouldAllowWidenedBoundsAndExistingRequiredFields() {
        Schema<?> before = new ObjectSchema().required(List.of("names"))
                .addProperty("range", new IntegerSchema().minimum(BigDecimal.ONE).maximum(BigDecimal.TEN))
                .addProperty("names", new ArraySchema().minItems(2).maxItems(5)
                        .items(new StringSchema().minLength(2).maxLength(4)));
        Schema<?> after = new ObjectSchema().required(List.of("names"))
                .addProperty("range", new IntegerSchema().minimum(BigDecimal.ZERO).maximum(BigDecimal.valueOf(11)))
                .addProperty("names", new ArraySchema().minItems(1).maxItems(6)
                        .items(new StringSchema().minLength(1).maxLength(5)));

        List<BreakingChange> breaks = new ArrayList<>();
        BreakingChangeDetector.detectRequestBodyBreaks(ORDERS,
                new RequestBody().content(content("application/json", before)),
                new RequestBody().content(content("application/json", after)), breaks);
        Assertions.assertThat(breaks).isEmpty();
    }

    @Test
    void shouldDetectChangedResponseItemTypeAndMissingFieldWithoutFlaggingRemovedErrorStatus() {
        Schema<?> oldId = new Schema<>().types(Set.of("integer"));
        Schema<?> newId = new Schema<>().types(Set.of("string"));
        Schema<?> oldItems = new ObjectSchema().addProperty("id", oldId).addProperty("total", new IntegerSchema());
        Schema<?> newItems = new ObjectSchema().addProperty("id", newId);
        ApiResponses oldResponses = new ApiResponses()
                .addApiResponse("200", new ApiResponse().content(content("application/json", new ArraySchema().items(oldItems))
                        .addMediaType("text/plain", new MediaType())))
                .addApiResponse("201", new ApiResponse())
                .addApiResponse("404", new ApiResponse());
        ApiResponses newResponses = new ApiResponses()
                .addApiResponse("200", new ApiResponse().content(content("application/json", new ArraySchema().items(newItems))))
                .addApiResponse("201", new ApiResponse());

        List<BreakingChange> breaks = new ArrayList<>();
        BreakingChangeDetector.detectResponseBreaks(ORDERS, oldResponses, newResponses, breaks);

        Assertions.assertThat(breaks).extracting(BreakingChange::description).containsExactlyInAnyOrder(
                "Changed type of response 200[].id from 'integer' to 'string'",
                "Removed response field 'total' in response 200[]");
    }

    @Test
    void shouldHandleAbsentSchemaAndMalformedPatternWithoutFlaggingARegression() {
        var before = new RequestBody().content(content("application/json", null));
        var after = new RequestBody().content(content("application/json", new StringSchema()));
        List<BreakingChange> breaks = new ArrayList<>();

        BreakingChangeDetector.detectRequestBodyBreaks(ORDERS, before, after, breaks);
        BreakingChangeDetector.detectRequestBodyBreaks(ORDERS, after, before, breaks);
        BreakingChangeDetector.detectRequestBodyBreaks(ORDERS, after, new RequestBody(), breaks);

        Assertions.assertThat(breaks).isEmpty();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed("[", "[a-z]")).isFalse();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed("[a-z]", null)).isFalse();
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed("[ab]", "a")).isTrue();
    }

    @Test
    void shouldFlagNewRequiredQueryParametersWithoutDoubleCountingPathParameters() {
        var query = new Parameter().in("query").name("locale").required(true);
        var path = new Parameter().in("path").name("id").required(true);
        List<BreakingChange> breaks = new ArrayList<>();

        BreakingChangeDetector.detectParameterBreaks(ORDERS, Map.of(), Map.of("query:locale", query, "path:id", path), breaks);

        Assertions.assertThat(breaks).extracting(BreakingChange::description)
                .containsExactly("Added required query parameter 'locale'");
    }

    private static Content content(String name, Schema<?> schema) {
        return new Content().addMediaType(name, new MediaType().schema(schema));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldReportLimitsWhichBecomeExclusive(boolean openApi31) {
        Schema<?> before = new Schema<>().type("number").minimum(BigDecimal.ZERO).maximum(BigDecimal.TEN);
        Schema<?> after = openApi31 ? new Schema<>().type("number").exclusiveMinimumValue(BigDecimal.ZERO).exclusiveMaximumValue(BigDecimal.TEN)
                : new Schema<>().type("number").minimum(BigDecimal.ZERO).maximum(BigDecimal.TEN).exclusiveMinimum(true).exclusiveMaximum(true);

        Assertions.assertThat(numericChanges(before, after)).containsExactlyInAnyOrder(
                "Tightened minimum on requestBody.count (0 -> exclusive 0)", "Tightened maximum on requestBody.count (10 -> exclusive 10)");
        Assertions.assertThat(numericChanges(after, before)).isEmpty();
    }

    @Test
    void shouldCompareFieldsDeclaredThroughAllOf() {
        Schema<?> before = new Schema<>().allOf(List.of(new ObjectSchema().addProperty("z", new IntegerSchema()), new ObjectSchema().addProperty("y", new IntegerSchema())));
        Schema<?> after = new Schema<>().allOf(List.of(new ObjectSchema().addProperty("z", new IntegerSchema().maximum(BigDecimal.TEN)),
                new Schema<>().allOf(List.of(new ObjectSchema().addProperty("y", new Schema<>().allOf(List.of(new IntegerSchema(), new Schema<>().minimum(BigDecimal.ONE)))).required(List.of("y"))))));

        Assertions.assertThat(numericChanges(before, after)).containsExactlyInAnyOrder("Tightened maximum on requestBody.count.z (null -> 10)",
                "Tightened minimum on requestBody.count.y (null -> 1)", "Field 'y' became required in requestBody.count");
        Assertions.assertThat(numericChanges(after, before)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"^a\\nb$,^b$,true", "^x\\t?$,^x$,true", "/^[a-c]+$/i,^[a-c]+$,true", "^[a-c]+$,/^[a-c]+$/i,false", "/^[a-c]+$/,^[a-c]+$,false"})
    void shouldCompareLiteralsAndControlCharacters(String before, String after, boolean narrowed) {
        Assertions.assertThat(BreakingChangeDetector.isPatternNarrowed(before, after)).isEqualTo(narrowed);
    }

    @Test
    void shouldUseTheStricterLimitsOfAllParts() {
        Schema<?> code = new Schema<Object>().type("string").minLength(2).maxLength(9)._enum(List.of("A", "B", "C"));
        Schema<?> before = new Schema<>().allOf(List.of(code));
        Schema<?> after = new Schema<>().allOf(List.of(code, new Schema<Object>().minLength(5).maxLength(6)._enum(List.of("A"))));

        Assertions.assertThat(numericChanges(before, after)).containsExactlyInAnyOrder("Tightened minLength on requestBody.count (2 -> 5)",
                "Tightened maxLength on requestBody.count (9 -> 6)", "Removed enum value(s) [B, C] on requestBody.count");
        Assertions.assertThat(numericChanges(after, before)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrapper", "items", "parts"})
    void shouldCompareRecursiveSchemasComposedWithAllOf(String form) {
        OperationPair pair = new OperationPair(recursive(form, null), recursive(form, BigDecimal.TEN), "POST", "/orders");
        RequestBody body = new RequestBody().content(content("application/json", new Schema<>().$ref("#/components/schemas/Main")));
        ApiResponses responses = new ApiResponses().addApiResponse("200", new ApiResponse().content(body.getContent()));
        List<BreakingChange> breaks = new ArrayList<>();

        BreakingChangeDetector.detectRequestBodyBreaks(pair, body, body, breaks);
        BreakingChangeDetector.detectResponseBreaks(pair, responses, responses, breaks);

        Assertions.assertThat(breaks).extracting(BreakingChange::description).contains("Tightened maximum on requestBody.size (null -> 10)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"required", "enum", "maxLength"})
    void shouldCompareEveryUseOfASharedSchemaWithItsOwnConstraints(String keyword) {
        OpenAPI api = new OpenAPI().components(new Components().addSchemas("Shared", new Schema<>().addProperty("zip", new Schema<>().type("string"))));
        OperationPair pair = new OperationPair(api, api, "POST", "/orders");
        List<BreakingChange> breaks = new ArrayList<>();

        BreakingChangeDetector.detectRequestBodyBreaks(pair, new RequestBody().content(content("application/json", twoUses(null))),
                new RequestBody().content(content("application/json", twoUses(keyword))), breaks);

        Assertions.assertThat(breaks).singleElement().satisfies(change -> Assertions.assertThat(change.description()).contains("billing"));
    }

    private static Schema<?> twoUses(String keyword) {
        Schema<Object> billing = new Schema<>();
        billing.allOf(List.of(new Schema<>().$ref("#/components/schemas/Shared")));
        switch (keyword) {
            case "required" -> billing.required(List.of("zip"));
            case "enum" -> billing._enum(List.of("A"));
            case "maxLength" -> billing.maxLength(5);
            case null, default -> Assertions.assertThat(keyword).isNull();
        }
        return new ObjectSchema().addProperty("shipping", new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Shared")))).addProperty("billing", billing);
    }

    private static OpenAPI recursive(String form, BigDecimal maximum) {
        Schema<?> main = new Schema<>().$ref("#/components/schemas/Main");
        Schema<?> wrapper = new Schema<>().allOf(List.of(main, new Schema<>().description("The parent")));
        Schema<?> own = new ObjectSchema().addProperty("size", new IntegerSchema().maximum(maximum));
        Schema<?> schema = switch (form) {
            case "wrapper" -> own.addProperty("parent", wrapper);
            case "items" -> own.addProperty("children", new ArraySchema().items(wrapper));
            default -> new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Base"), own.addProperty("child", main)));
        };
        return new OpenAPI().components(new Components().addSchemas("Main", schema)
                .addSchemas("Base", new ObjectSchema().addProperty("child", new Schema<>().$ref("#/components/schemas/Base"))));
    }

    private static List<String> numericChanges(Schema<?> before, Schema<?> after) {
        List<BreakingChange> breaks = new ArrayList<>();
        BreakingChangeDetector.detectRequestBodyBreaks(ORDERS, new RequestBody().content(content("application/json", new ObjectSchema().addProperty("count", before))),
                new RequestBody().content(content("application/json", new ObjectSchema().addProperty("count", after))), breaks);
        return breaks.stream().map(BreakingChange::description).toList();
    }
}
