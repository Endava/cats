package com.endava.cats.io;

import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FieldCorrelationRule;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.OpenAPIV3Parser;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

@QuarkusTest
class RefDataPayloadRewriterTest {
    private static final SchemaRegistry PAYLOAD_SCHEMAS = SchemaRegistry.withDialect(Dialects.getDraft202012(),
            builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources(false)));

    @Inject
    FuzzingDataFactory fuzzingDataFactory;

    @Inject
    CatsGlobalContext globalContext;

    private FilesArguments filesArguments;
    private ReportingArguments reportingArguments;
    private RefDataPayloadRewriter rewriter;

    @BeforeEach
    void setup() {
        filesArguments = new FilesArguments();
        AuthArguments authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "filterArguments", new FilterArguments());
        reportingArguments = new ReportingArguments();
        RuntimeResourcePool pool = new RuntimeResourcePool(new ProcessingArguments(), filesArguments);
        rewriter = new RefDataPayloadRewriter(filesArguments, authArguments, reportingArguments, pool);
    }

    @Test
    void shouldReplaceUnrelatedRefDataPreserveAncestorOfFuzzedFieldAndRemoveMarkedFields() {
        Map<String, Object> pathRef = new LinkedHashMap<>();
        pathRef.put("status", "ACTIVE");
        pathRef.put("nested", Map.of("child", "overwrite"));
        pathRef.put("dropMe", ServiceCaller.CATS_REMOVE_FIELD);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/orders", pathRef));

        ServiceData data = ServiceData.builder()
                .relativePath("/orders")
                .contractPath("/orders")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .mutationTarget(RequestTarget.body("nested#child"))
                .build();

        String result = rewriter.replacePayloadWithRefData(data,
                "{\"status\":\"OLD\",\"nested\":{\"child\":\"FUZZED\"},\"dropMe\":\"bye\"}");

        Assertions.assertThat(result)
                .contains("\"status\":\"ACTIVE\"")
                .contains("\"child\":\"FUZZED\"")
                .doesNotContain("dropMe")
                .doesNotContain("overwrite");
    }

    @Test
    void shouldBypassReplacementWhenDisabledOrPayloadIsNullString() {
        ServiceData disabled = ServiceData.builder()
                .relativePath("/orders")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .replaceRefData(false)
                .build();

        Assertions.assertThat(rewriter.replacePayloadWithRefData(disabled, "{\"a\":1}")).isEqualTo("{\"a\":1}");
        Assertions.assertThat(rewriter.replacePayloadWithRefData(ServiceData.builder()
                .relativePath("/orders").httpMethod(HttpMethod.POST).contentType("application/json").build(), "null"))
                .isEqualTo("null");
    }

    @Test
    void shouldRegisterSensitiveEnvVarAndIgnoreSpecialMarkers() {
        rewriter.registerSensitiveFieldIfPresent("apiKey", "$$API_KEY", "secret-val");
        rewriter.registerSensitiveFieldIfPresent("removed", "$$API_KEY", ServiceCaller.CATS_REMOVE_FIELD);

        Assertions.assertThat(reportingArguments.getRuntimeSensitiveFields())
                .extracting(ReportingArguments.RuntimeSensitiveField::secretValue)
                .containsExactly("secret-val");
    }

    @Test
    void shouldNotDeleteExactFuzzedFieldOrOverwriteDescendantOfFuzzedParent() {
        Map<String, Object> pathRef = new LinkedHashMap<>();
        pathRef.put("fuzzedDrop", ServiceCaller.CATS_REMOVE_FIELD);
        pathRef.put("amount.currencyCode", "USD");
        pathRef.put("unrelated", "KEEP_REF");
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/payments", pathRef));

        ServiceData data = ServiceData.builder()
                .relativePath("/payments")
                .contractPath("/payments")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .mutationTarget(RequestTarget.body("fuzzedDrop"))
                .mutationTarget(RequestTarget.body("amount"))
                .build();

        String result = rewriter.replacePayloadWithRefData(data,
                "{\"fuzzedDrop\":\"FUZZ\",\"amount\":{\"currencyCode\":\"ZZZ\"},\"unrelated\":\"OLD\"}");

        Assertions.assertThat(result)
                .contains("\"fuzzedDrop\":\"FUZZ\"")
                .contains("\"currencyCode\":\"ZZZ\"")
                .contains("\"unrelated\":\"KEEP_REF\"")
                .doesNotContain("\"USD\"");
    }

    @Test
    void shouldApplyConfiguredFieldCorrelationsRespectProtectedFieldsAndIgnoreMissingPath() {
        var rule = new FieldCorrelationRule(
                List.of("/orders"), "type == 'EXPRESS'",
                Map.of("priority", "HIGH", "fuzzedField", "OVERWRITTEN"), List.of());
        File corrFile = new File("correlations.yml");
        ReflectionTestUtils.setField(filesArguments, "correlationsFile", corrFile);
        ReflectionTestUtils.setField(filesArguments, "cachedCorrelationsFile", corrFile);
        ReflectionTestUtils.setField(filesArguments, "cachedFileCorrelationRules", List.of(rule));

        ServiceData disabled = ServiceData.builder().relativePath("/orders").httpMethod(HttpMethod.POST)
                .contentType("application/json").replaceRefData(false).build();
        Assertions.assertThat(rewriter.applyConfiguredFieldCorrelations(disabled, "{\"type\":\"EXPRESS\",\"priority\":\"LOW\"}"))
                .contains("\"priority\":\"LOW\"");

        ServiceData enabled = ServiceData.builder().relativePath("/orders").contractPath("/orders")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .mutationTarget(RequestTarget.body("fuzzedField"))
                .dynamicVariables(Map.of("k", "v")).build();
        String correlated = rewriter.applyConfiguredFieldCorrelations(enabled,
                "{\"type\":\"EXPRESS\",\"priority\":\"LOW\",\"fuzzedField\":\"FUZZ\"}");
        Assertions.assertThat(correlated)
                .contains("\"priority\":\"HIGH\"")
                .contains("\"fuzzedField\":\"FUZZ\"");

        Map<String, Object> missingKeyRef = new LinkedHashMap<>();
        missingKeyRef.put("does.not.exist", "val");
        missingKeyRef.put("nullableField", null);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/missing-key", missingKeyRef));
        ServiceData missingData = ServiceData.builder().relativePath("/missing-key").httpMethod(HttpMethod.POST)
                .contentType("application/json").build();
        String afterMissing = rewriter.replacePayloadWithRefData(missingData, "{\"nullableField\":\"old\"}");
        Assertions.assertThat(afterMissing).contains("\"nullableField\":null");
    }

    @Test
    void shouldAddCliRefDataKeysToAdditionalPropertiesMapsEndToEnd() throws Exception {
        String openApiYaml = """
                openapi: 3.0.3
                info:
                  title: Auth API
                  version: 1.0.0
                paths:
                  /auth:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/AuthRequest'
                      responses:
                        '200':
                          description: ok
                components:
                  schemas:
                    AuthRequest:
                      type: object
                      required: [provider, authParams]
                      properties:
                        provider:
                          type: string
                        authParams:
                          type: object
                          additionalProperties:
                            type: string
                        entries:
                          type: array
                          items:
                            type: object
                            properties:
                              meta:
                                type: object
                                additionalProperties:
                                  type: string
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(openApiYaml, null, null).getOpenAPI();
        globalContext.init(openAPI, List.of("application/json"), new Properties(), null, Set.of(), Set.of());
        FuzzingData fuzzingData = fuzzingDataFactory.fromPathItem("/auth", openAPI.getPaths().get("/auth"), openAPI).getFirst();
        new CommandLine(filesArguments).parseArgs(
                "-R", "authParams.key1=value1", "-R", "authParams.pin=1234", "-R", "entries[0].meta.env=prod", "-R", "entries[*].meta.tier=gold");
        filesArguments.loadRefData();

        JsonObject root = JsonParser.parseString(rewriter.replacePayloadWithRefData(
                ServiceData.from(fuzzingData).build(), fuzzingData.getPayload())).getAsJsonObject();

        JsonObject authParams = root.getAsJsonObject("authParams");
        Assertions.assertThat(authParams.get("key1").getAsString()).isEqualTo("value1");
        Assertions.assertThat(authParams.get("pin").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(root.getAsJsonArray("entries").get(0).getAsJsonObject()
                .getAsJsonObject("meta").get("env").getAsString()).isEqualTo("prod");
        Assertions.assertThat(root.getAsJsonArray("entries").asList())
                .allSatisfy(entry -> Assertions.assertThat(entry.getAsJsonObject().getAsJsonObject("meta").get("tier").getAsString())
                        .isEqualTo("gold"));
    }

    @Test
    void shouldUseTheRootArraySchemaFromTheSelectedRequestMediaType() {
        OpenAPI contract = new OpenAPIV3Parser().readContents("""
                openapi: 3.0.3
                info: {title: Maps, version: 1.0.0}
                paths:
                  /accounts:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema:
                              type: array
                              items:
                                type: object
                                properties:
                                  labels: {type: object, additionalProperties: {type: string}}
                      responses:
                        '200': {description: OK}
                """, null, null).getOpenAPI();
        globalContext.init(contract, List.of("application/json"), new Properties(), null, Set.of(), Set.of());
        FuzzingData data = fuzzingDataFactory.fromPathItem("/accounts", contract.getPaths().get("/accounts"), contract).getFirst();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("[0].labels.region", "EU")));

        String result = rewriter.replacePayloadWithRefData(ServiceData.from(data).build(), "[{\"labels\":{}},{\"labels\":{}}]");

        Assertions.assertThat(JsonParser.parseString(result)).isEqualTo(JsonParser.parseString(
                "[{\"labels\":{\"region\":\"EU\"}},{\"labels\":{}}]"));
    }

    private static Stream<Arguments> refDataValuesOfAnotherType() {
        return Stream.of(Arguments.of("string", 1, "\"1\""), Arguments.of("string", true, "\"true\""),
                Arguments.of("integer", "4", "4"), Arguments.of("boolean", "true", "true"), Arguments.of("integer", 7, "7"),
                Arguments.of("string", Map.of("a", 1), "\"{\\\"a\\\":1}\""), Arguments.of("string", List.of(1, 2), "\"[1,2]\""),
                Arguments.of("object", "{\"a\":1}", "{\"a\":1}"), Arguments.of("object", Map.of("a", 1), "{\"a\":1}"));
    }

    @ParameterizedTest
    @MethodSource("refDataValuesOfAnotherType")
    void shouldKeepTheMapValueTypeWhenTheKeyIsAlreadyInTheReusedPayload(String type, Object refValue, String expected) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/typed", Map.of("values.key", refValue)));
        ServiceData data = bodyData("/typed", Map.of("values", mapOf(schemaOfType(type))));

        JsonObject added = rewrite(data, "{\"values\":{}}");
        JsonObject replaced = rewrite(data, added.toString());

        Assertions.assertThat(added.getAsJsonObject("values").get("key")).hasToString(expected);
        Assertions.assertThat(replaced).isEqualTo(added);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "items[*].labels.priority|{\"items\":[{\"labels\":{}},{\"labels\":{}}]}",
            "items[0].labels.priority|{\"items\":[{\"labels\":{}},{\"labels\":{}}]}"
    })
    void shouldNotChangeEntriesOfArrayItemsWhenThePayloadIsReused(String field, String payload) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/items", Map.of(field, "42")));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("integer"))));
        ServiceData data = ServiceData.builder().relativePath("/items").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("items", schemaOfType("array").items(item)))).build();

        JsonObject added = rewrite(data, payload);

        Assertions.assertThat(added.toString()).contains("\"priority\":42");
        Assertions.assertThat(rewrite(data, added.toString())).isEqualTo(added);
    }

    @Test
    void shouldKeepTheRefDataTypeForDeclaredFieldsAndMapsWithoutValueType() {
        Map<String, Object> pathRef = Map.of("name", 1, "open.key", 1);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/typed", pathRef));
        ServiceData data = bodyData("/typed", Map.of("name", schemaOfType("string"),
                "open", new Schema<>().type("object").additionalProperties(true)));

        JsonObject root = rewrite(data, "{\"name\":\"old\",\"open\":{\"key\":\"old\"}}");

        Assertions.assertThat(root.getAsJsonPrimitive("name").isNumber()).isTrue();
        Assertions.assertThat(root.getAsJsonObject("open").getAsJsonPrimitive("key").isNumber()).isTrue();
    }

    @Test
    void shouldCoerceAddedValuesToTheMapValueSchema() {
        Map<String, Object> pathRef = new LinkedHashMap<>();
        pathRef.put("strings.pin", "1234");
        pathRef.put("strings.object", Map.of("a", 1));
        pathRef.put("strings.list", List.of("x", "y"));
        pathRef.put("ints.port", "8080");
        pathRef.put("nums.ratio", "1.5");
        pathRef.put("bools.enabled", "true");
        pathRef.put("objs.meta", "{\"nested\":42}");
        pathRef.put("open.k1", "v1");
        pathRef.put("free.k2", Map.of("deep", true));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/typed", pathRef));
        ServiceData data = bodyData("/typed", Map.of(
                "strings", mapOf(schemaOfType("string")), "ints", mapOf(schemaOfType("integer")),
                "nums", mapOf(schemaOfType("number")), "bools", mapOf(schemaOfType("boolean")),
                "objs", mapOf(schemaOfType("object")), "open", new Schema<>().type("object").additionalProperties(true),
                "free", schemaOfType("object")));

        JsonObject root = rewrite(data,
                "{\"strings\":{},\"ints\":{},\"nums\":{},\"bools\":{},\"objs\":{},\"open\":{},\"free\":{}}");

        JsonObject strings = root.getAsJsonObject("strings");
        Assertions.assertThat(strings.get("pin").getAsString()).isEqualTo("1234");
        Assertions.assertThat(strings.get("object").getAsString()).isEqualTo("{\"a\":1}");
        Assertions.assertThat(strings.get("list").getAsString()).isEqualTo("[\"x\",\"y\"]");
        Assertions.assertThat(root.getAsJsonObject("ints").get("port").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(root.getAsJsonObject("nums").get("ratio").getAsDouble()).isEqualTo(1.5);
        Assertions.assertThat(root.getAsJsonObject("bools").get("enabled").getAsJsonPrimitive().isBoolean()).isTrue();
        Assertions.assertThat(root.getAsJsonObject("objs").getAsJsonObject("meta").get("nested").getAsInt()).isEqualTo(42);
        Assertions.assertThat(root.getAsJsonObject("open").get("k1").getAsString()).isEqualTo("v1");
        Assertions.assertThat(root.getAsJsonObject("free").getAsJsonObject("k2").get("deep").getAsBoolean()).isTrue();
    }

    @Test
    void shouldAddKeysOnlyWhereTheSchemaAllowsUndeclaredKeys() {
        Schema<?> stringMap = mapOf(schemaOfType("string"));
        Schema<?> namedKeys = mapOf(schemaOfType("string"));
        namedKeys.setPropertyNames(schemaOfType("string").pattern("^x-").maxLength(10));
        Schema<?> noKeysAllowed = mapOf(schemaOfType("string"));
        Schema<?> falseSchema = new Schema<>();
        falseSchema.setBooleanSchemaValue(false);
        noKeysAllowed.setPropertyNames(falseSchema);
        Map<String, Schema> propTypes = new LinkedHashMap<>();
        propTypes.put("closed", schemaOfType("object").properties(Map.of("id", schemaOfType("string"))).additionalProperties(false));
        propTypes.put("regular", schemaOfType("object").properties(Map.of("id", schemaOfType("string"))));
        propTypes.put("hybrid", schemaOfType("object").properties(Map.of("mode", schemaOfType("string"))).additionalProperties(schemaOfType("string")));
        propTypes.put("patterned", schemaOfType("object").additionalProperties(false).patternProperties(Map.of("^x-", schemaOfType("string"))));
        propTypes.put("named", namedKeys);
        propTypes.put("noKeys", noKeysAllowed);
        propTypes.put("nullable", new Schema<>().anyOf(List.of(stringMap, schemaOfType("null"))));
        propTypes.put("composed", new Schema<>().allOf(List.of(schemaOfType("object").properties(Map.of("id", schemaOfType("string"))), stringMap)));
        propTypes.put("union", new Schema<>().oneOf(List.of(objectWithKind("x"), objectWithKind("y"))));
        propTypes.put("nested", mapOf(stringMap));
        propTypes.put("scalarMap", stringMap);
        propTypes.put("omitted", stringMap);
        Map<String, Object> pathRef = new LinkedHashMap<>();
        List.of("closed.extra", "regular.extra", "hybrid.extra", "patterned.x-custom", "patterned.other", "named.x-ok",
                        "named.invalid", "named.x-way-too-long", "noKeys.disallowed", "nullable.k1", "composed.k1", "union.y-invalid",
                        "nested.sec1.k1", "scalarMap.deep.nested", "omitted.k1")
                .forEach(key -> pathRef.put(key, "v"));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/allowed", pathRef));

        JsonObject root = rewrite(bodyData("/allowed", propTypes), """
                {"closed":{"id":"1"},"regular":{"id":"2"},"hybrid":{"mode":"m"},"patterned":{},"named":{},"noKeys":{},
                 "nullable":{},"composed":{"id":"3"},"union":{"kind":"x"},"nested":{},"scalarMap":{}}
                """);

        Assertions.assertThat(root.getAsJsonObject("closed").keySet()).containsExactly("id");
        Assertions.assertThat(root.getAsJsonObject("regular").keySet()).containsExactly("id");
        Assertions.assertThat(root.getAsJsonObject("hybrid").keySet()).containsExactly("mode", "extra");
        Assertions.assertThat(root.getAsJsonObject("patterned").keySet()).containsExactly("x-custom");
        Assertions.assertThat(root.getAsJsonObject("named").keySet()).containsExactly("x-ok");
        Assertions.assertThat(root.getAsJsonObject("noKeys").keySet()).isEmpty();
        Assertions.assertThat(root.getAsJsonObject("nullable").keySet()).containsExactly("k1");
        Assertions.assertThat(root.getAsJsonObject("composed").keySet()).containsExactly("id", "k1");
        Assertions.assertThat(root.getAsJsonObject("union").keySet()).containsExactly("kind");
        Assertions.assertThat(root.getAsJsonObject("nested").getAsJsonObject("sec1").get("k1").getAsString()).isEqualTo("v");
        Assertions.assertThat(root.getAsJsonObject("scalarMap").keySet()).isEmpty();
        Assertions.assertThat(root.has("omitted")).isFalse();
    }

    @Test
    void shouldKeepGlobalRefDataOutOfEmptyParameterSetsButAllowFreeFormBodies() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("privateValue", "TEST_ONLY")));
        Schema<?> empty = schemaOfType("object").properties(Map.of());
        ServiceData query = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.GET)
                .contentType("application/json").reqSchema(empty).build();
        ServiceData body = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST)
                .contentType("application/json").requestBodySchema(empty).build();

        Assertions.assertThat(rewrite(query, "{}").keySet()).isEmpty();
        Assertions.assertThat(rewrite(body, "{}").get("privateValue").getAsString()).isEqualTo("TEST_ONLY");
    }

    @ParameterizedTest
    @CsvSource({"items[*].labels.region,EU", "items[*].labels.region,cats_remove_field", "items[0].labels.region,EU"})
    void shouldProtectMutatedArraysFromRefDataReplacementAndRemoval(String selector, String value) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of(selector, value, "name", "updated")));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("string"))));
        Map<String, Schema> properties = Map.of("items", schemaOfType("array").items(item));
        ServiceData data = bodyData("/accounts", properties, RequestTarget.body("items"));
        String payload = """
                {"items":[{"labels":{"region":"FUZZ"}},{"labels":{}}],"name":"old"}
                """;

        JsonObject rewritten = rewrite(data, payload);

        Assertions.assertThat(rewritten.get("items")).isEqualTo(JsonParser.parseString(payload).getAsJsonObject().get("items"));
        Assertions.assertThat(rewritten.get("name").getAsString()).isEqualTo("updated");
    }

    @Test
    void shouldStillReplaceExistingValuesAtADifferentExplicitArrayIndex() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("items[1].region", "EU")));
        ServiceData data = bodyData("/accounts", Map.of(), RequestTarget.body("items[0]#region"));
        String payload = """
                {"items":[{"region":"FUZZ"},{"region":"old"}]}
                """;

        JsonArray items = rewrite(data, payload).getAsJsonArray("items");

        Assertions.assertThat(items.get(0).getAsJsonObject().get("region").getAsString()).isEqualTo("FUZZ");
        Assertions.assertThat(items.get(1).getAsJsonObject().get("region").getAsString()).isEqualTo("EU");
    }

    @Test
    void shouldAddKeysToRootMapsButNeverPooledPathParameters() {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.resolvePathParameters(Mockito.any())).thenReturn(Map.of("orderId", "pooled-order-99"));
        AuthArguments authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "filterArguments", new FilterArguments());
        RefDataPayloadRewriter poolRewriter = new RefDataPayloadRewriter(filesArguments, authArguments, reportingArguments, pool);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/orders/{orderId}", Map.of("region", "eu")));
        ServiceData data = ServiceData.builder()
                .relativePath("/orders/{orderId}")
                .httpMethod(HttpMethod.DELETE)
                .contentType("application/json")
                .reqSchema(mapOf(schemaOfType("string")))
                .build();

        String rewritten = poolRewriter.replacePayloadWithRefData(data, "{\"key\":\"generated\"}");

        Assertions.assertThat(JsonParser.parseString(rewritten).getAsJsonObject().keySet()).containsExactly("key", "region");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "42|{\"orderId\":7}|{\"orderId\":42}", "42.5|{\"orderId\":7}|{\"orderId\":42.5}", "42|{\"orderId\":\"7\"}|{\"orderId\":\"42\"}",
            "ord_1|{\"orderId\":7}|{\"orderId\":7}", "ord_1|{\"orderId\":\"a\"}|{\"orderId\":\"ord_1\"}"})
    void shouldKeepTheTypeOfBodyFieldsNamedLikePooledPathParameters(String pooled, String payload, String expected) {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.resolvePathParameters(Mockito.any())).thenReturn(Map.of("orderId", pooled));
        AuthArguments authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "filterArguments", new FilterArguments());
        RefDataPayloadRewriter poolRewriter = new RefDataPayloadRewriter(filesArguments, authArguments, reportingArguments, pool);
        ServiceData data = ServiceData.builder().relativePath("/orders/{orderId}").httpMethod(HttpMethod.DELETE)
                .sendsRequestBody(true).contentType("application/json").build();

        Assertions.assertThat(JsonParser.parseString(poolRewriter.replacePayloadWithRefData(data, payload))).isEqualTo(JsonParser.parseString(expected));
    }

    @Test
    void shouldNotAddKeysThatWouldAlterADeliberateMutation() {
        Map<String, Object> pathRef = new LinkedHashMap<>();
        pathRef.put("labels.region", "eu");
        pathRef.put("fuzzedMap.k1", "v");
        pathRef.put("siblingMap.k1", "v");
        pathRef.put("items[1].labels.region", "eu");
        pathRef.put("dropMissing.k1", ServiceCaller.CATS_REMOVE_FIELD);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/mutations", pathRef));
        Schema<?> stringMap = mapOf(schemaOfType("string"));
        Map<String, Schema> propTypes = Map.of("labels", stringMap, "fuzzedMap", stringMap, "siblingMap", stringMap,
                "dropMissing", stringMap, "items", schemaOfType("array").items(schemaOfType("object").properties(Map.of("labels", stringMap))));
        String payload = """
                {"labels":{"key":"MUTATED"},"fuzzedMap":"FUZZ","siblingMap":{"key":"FUZZ"},"dropMissing":{},
                 "items":[{"labels":{"region":"FUZZ"}},{"labels":{}}]}
                """;

        JsonObject wholeBody = rewrite(bodyData("/mutations", propTypes, RequestTarget.requestBody()), payload);
        JsonObject fieldMutations = rewrite(bodyData("/mutations", propTypes, RequestTarget.body("fuzzedMap"),
                RequestTarget.body("siblingMap#key"), RequestTarget.body("items[0]#labels#region")), payload);

        Assertions.assertThat(wholeBody.getAsJsonObject("labels").keySet()).containsExactly("key");
        Assertions.assertThat(wholeBody.getAsJsonObject("siblingMap").keySet()).containsExactly("key");
        Assertions.assertThat(fieldMutations.get("fuzzedMap").getAsString()).isEqualTo("FUZZ");
        Assertions.assertThat(fieldMutations.getAsJsonObject("siblingMap").keySet()).containsExactly("key", "k1");
        Assertions.assertThat(fieldMutations.getAsJsonArray("items").get(1).getAsJsonObject().getAsJsonObject("labels").keySet()).isEmpty();
        Assertions.assertThat(fieldMutations.getAsJsonObject("labels").keySet()).containsExactly("key", "region");
        Assertions.assertThat(fieldMutations.getAsJsonObject("dropMissing").keySet()).isEmpty();
    }

    @Test
    void shouldCoerceWildcardMapKeysForBothExistingAndMissingItems() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/items", Map.of("items[*].labels.priority", "42")));
        Schema<?> itemSchema = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("integer"))));
        ServiceData data = ServiceData.builder().relativePath("/items").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("items", schemaOfType("array").items(itemSchema)))).build();
        String allPresent = "{\"items\":[{\"labels\":{\"priority\":1}},{\"labels\":{\"priority\":2}}]}";

        Assertions.assertThat(rewrite(data, allPresent)).isEqualTo(JsonParser.parseString(
                "{\"items\":[{\"labels\":{\"priority\":42}},{\"labels\":{\"priority\":42}}]}"));
        JsonObject oneMissing = rewrite(data, "{\"items\":[{\"labels\":{\"priority\":1}},{\"labels\":{}}]}");
        Assertions.assertThat(oneMissing).isEqualTo(JsonParser.parseString(
                "{\"items\":[{\"labels\":{\"priority\":42}},{\"labels\":{\"priority\":42}}]}"));
    }

    @Test
    void shouldCreateMissingDynamicParentsForWildcardPaths() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("items[*].labels.account.region", "EU")));
        Schema<?> itemSchema = schemaOfType("object").properties(Map.of("labels", mapOf(mapOf(schemaOfType("string")))));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("items", schemaOfType("array").items(itemSchema)))).build();

        JsonObject root = rewrite(data, "{\"items\":[{\"labels\":{}},{\"labels\":{\"account\":{\"tier\":\"gold\"}}}]}");

        Assertions.assertThat(root.getAsJsonArray("items").asList())
                .extracting(item -> item.getAsJsonObject().getAsJsonObject("labels").getAsJsonObject("account").get("region").getAsString())
                .containsExactly("EU", "EU");
        Assertions.assertThat(root.getAsJsonArray("items").get(1).getAsJsonObject().getAsJsonObject("labels")
                .getAsJsonObject("account").get("tier").getAsString()).isEqualTo("gold");
    }

    @Test
    void shouldKeepMethodScopedParentOmittedWhenGlobalRefDataAddsAChild() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("labels.account.region", "EU"),
                "POST /accounts", Map.of("omit", List.of("labels.account"))));
        ServiceData data = bodyData("/accounts", Map.of("labels", mapOf(mapOf(schemaOfType("string")))));

        JsonObject rewritten = rewrite(data, "{\"labels\":{\"account\":{\"owner\":\"old\"},\"other\":{\"owner\":\"keep\"}}}");

        Assertions.assertThat(rewritten.getAsJsonObject("labels").keySet()).containsExactly("other");
    }

    @ParameterizedTest
    @CsvSource({"items[0].labels.account", "items[0].labels.account.region"})
    void shouldKeepIndexedOmissionWithoutBlockingInsertionInSiblingItems(String omitted) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("items[*].labels.account.region", "EU"),
                "POST /accounts", Map.of("omit", List.of(omitted))));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(mapOf(schemaOfType("string")))));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("items", schemaOfType("array").items(item)))).build();

        JsonObject rewritten = rewrite(data, "{\"items\":[{\"labels\":{}},{\"labels\":{}}]}");

        Assertions.assertThat(rewritten).isEqualTo(JsonParser.parseString(
                "{\"items\":[{\"labels\":{}},{\"labels\":{\"account\":{\"region\":\"EU\"}}}]}"));
    }

    @Test
    void shouldKeepIndexedOmissionsInsideNewObjectsLocalToTheSelectedItem() {
        Map<String, String> account = new LinkedHashMap<>(Map.of("owner", "keep", "region", "EU"));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("items[*].labels.account", account),
                "POST /accounts", Map.of("omit", List.of("items[0].labels.account.region"))));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(mapOf(schemaOfType("string")))));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("items", schemaOfType("array").items(item)))).build();

        JsonObject rewritten = rewrite(data, "{\"items\":[{\"labels\":{}},{\"labels\":{}}]}");

        Assertions.assertThat(rewritten).isEqualTo(JsonParser.parseString("""
                {"items":[{"labels":{"account":{"owner":"keep"}}},{"labels":{"account":{"owner":"keep","region":"EU"}}}]}
                """));
        Assertions.assertThat(account).containsEntry("region", "EU");
    }

    @ParameterizedTest
    @CsvSource(value = {"O'Reilly", "a\\b", "double\"quote", "first last", "O'Reilly Jr", "a\\b Jr"}, quoteCharacter = '|')
    void shouldApplyScopedOmissionInsideNewMapEntryWithLiteralKey(String key) {
        Map<String, String> account = Map.of("owner", "keep", "region", "EU");
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("labels." + key, account),
                "POST /accounts", Map.of("omit", List.of("labels." + key + ".region"))));
        ServiceData data = bodyData("/accounts", Map.of("labels", mapOf(mapOf(schemaOfType("string")))));

        JsonObject rewritten = rewrite(data, "{\"labels\":{}}");

        JsonObject label = rewritten.getAsJsonObject("labels").getAsJsonObject(key);
        Assertions.assertThat(label).isEqualTo(JsonParser.parseString("{\"owner\":\"keep\"}"));
    }

    @ParameterizedTest
    @CsvSource(value = {"O'Reilly", "first last", "O'Reilly Jr", "a\\b Jr"}, quoteCharacter = '|')
    void shouldAddEntryUnderALiteralParentWhileKeepingSiblingOmitted(String key) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("labels." + key + ".owner", "keep"),
                "POST /accounts", Map.of("omit", List.of("labels." + key + ".region"))));
        ServiceData data = bodyData("/accounts", Map.of("labels", mapOf(mapOf(schemaOfType("string")))));
        JsonObject account = new JsonObject();
        account.addProperty("region", "EU");
        JsonObject labels = new JsonObject();
        labels.add(key, account);
        JsonObject body = new JsonObject();
        body.add("labels", labels);

        Assertions.assertThat(rewrite(data, body.toString()).getAsJsonObject("labels").getAsJsonObject(key))
                .isEqualTo(JsonParser.parseString("{\"owner\":\"keep\"}"));
    }

    @Test
    void shouldKeepArraySelectorsOnThePropertyWithSpaces() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("labels.sales team[1].region", "EU")));
        ServiceData data = bodyData("/accounts", Map.of("labels", mapOf(schemaOfType("array").items(mapOf(schemaOfType("string"))))));

        Assertions.assertThat(rewrite(data, "{\"labels\":{\"sales team\":[{},{}]}}"))
                .isEqualTo(JsonParser.parseString("{\"labels\":{\"sales team\":[{}, {\"region\":\"EU\"}]}}"));
    }

    @Test
    void shouldReplaceExistingValueUnderAKeyWithSpaces() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("labels.O'Reilly Jr.owner", "new")));
        ServiceData data = bodyData("/accounts", Map.of("labels", mapOf(mapOf(schemaOfType("string")))));

        Assertions.assertThat(rewrite(data, "{\"labels\":{\"O'Reilly Jr\":{\"owner\":\"old\"}}}"))
                .isEqualTo(JsonParser.parseString("{\"labels\":{\"O'Reilly Jr\":{\"owner\":\"new\"}}}"));
    }

    @ParameterizedTest
    @CsvSource({"false", "true"})
    void shouldApplyWildcardInsertionsToAllSurvivingArrayItems(boolean rootArray) {
        String prefix = rootArray ? "$" : "items";
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of(prefix + "[*].labels.extra", "keep"),
                "POST /accounts", Map.of("omit", List.of(prefix + "[0]"))));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("string"))));
        Schema<?> items = schemaOfType("array").items(item);
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(rootArray ? items : schemaOfType("object").properties(Map.of("items", items))).build();
        String array = "[{\"tag\":\"A\",\"labels\":{}},{\"tag\":\"B\",\"labels\":{}},{\"tag\":\"C\",\"labels\":{}}]";
        String result = rewriter.replacePayloadWithRefData(data, rootArray ? array : "{\"items\":" + array + "}");
        JsonArray remaining = rootArray ? JsonParser.parseString(result).getAsJsonArray() : JsonParser.parseString(result).getAsJsonObject().getAsJsonArray("items");

        Assertions.assertThat(remaining).isEqualTo(JsonParser.parseString("""
                [{"tag":"B","labels":{"extra":"keep"}},{"tag":"C","labels":{"extra":"keep"}}]
                """));
    }

    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true", "true, true"})
    void shouldKeepAnOmissionWithTheSameItemAcrossArrayDeletes(boolean rootArray, boolean deleteFirst) {
        String path = rootArray ? "$" : "items";
        List<String> omissions = deleteFirst ? List.of(path + "[0]", path + "[0].labels.extra")
                : List.of(path + "[1].labels.extra", path + "[0]");
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of(path + "[*].labels.extra", "insert"),
                "POST /accounts", Map.of("omit", omissions)));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("string"))));
        Schema<?> items = schemaOfType("array").items(item);
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(rootArray ? items : schemaOfType("object").properties(Map.of("items", items))).build();
        String array = "[{\"tag\":\"A\",\"labels\":{}},{\"tag\":\"B\",\"labels\":{\"extra\":\"omit\"}},{\"tag\":\"C\",\"labels\":{}}]";
        String expected = "[{\"tag\":\"B\",\"labels\":{}},{\"tag\":\"C\",\"labels\":{\"extra\":\"insert\"}}]";

        Assertions.assertThat(JsonParser.parseString(rewriter.replacePayloadWithRefData(data, wrapItems(rootArray, array))))
                .isEqualTo(JsonParser.parseString(wrapItems(rootArray, expected)));
    }

    @Test
    void shouldKeepWildcardOmissionsAfterDeletingAnItemFromOnlyOneNestedArray() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("groups[*].items[*].labels.extra", "insert"),
                "POST /accounts", Map.of("omit", List.of("groups[*].items[1].labels.extra", "groups[0].items[0]"))));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("string"))));
        Schema<?> group = schemaOfType("object").properties(Map.of("items", schemaOfType("array").items(item)));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("groups", schemaOfType("array").items(group)))).build();
        String groupValue = "{\"items\":[{\"labels\":{}},{\"labels\":{\"extra\":\"omit\"}},{\"labels\":{}}]}";

        Assertions.assertThat(rewrite(data, "{\"groups\":[" + groupValue + "," + groupValue + "]}"))
                .isEqualTo(JsonParser.parseString("""
                        {"groups":[
                          {"items":[{"labels":{}},{"labels":{"extra":"insert"}}]},
                          {"items":[{"labels":{"extra":"insert"}},{"labels":{}},{"labels":{"extra":"insert"}}]}
                        ]}
                        """));
    }

    private static String wrapItems(boolean rootArray, String array) {
        return rootArray ? array : "{\"items\":" + array + "}";
    }

    @Test
    void shouldKeepValidInsertionsWhenAnOmissionIndexIsTooLarge() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("other.new", "keep"),
                "POST /accounts", Map.of("omit", List.of("labels[2147483648]"))));
        ServiceData data = bodyData("/accounts", Map.of("labels", mapOf(schemaOfType("string")), "other", mapOf(schemaOfType("string"))));

        Assertions.assertThat(rewrite(data, "{\"labels\":{},\"other\":{}}"))
                .isEqualTo(JsonParser.parseString("{\"labels\":{},\"other\":{\"new\":\"keep\"}}"));
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void shouldSkipOversizedLookupIndexForRootTupleOrNestedArray(boolean rootArray) {
        String selector = rootArray ? "$[2147483648]" : "items[2147483648]";
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("all", Map.of(selector + ".labels.extra", "skip")));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("string"))));
        Schema<?> tuple = schemaOfType("array").items(item).prefixItems(List.of(item));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(rootArray ? tuple : schemaOfType("object").properties(Map.of("items", tuple))).build();
        String array = "[{\"labels\":{}}]";
        String original = rootArray ? array : "{\"items\":" + array + "}";

        Assertions.assertThat(rewriter.replacePayloadWithRefData(data, original)).isEqualTo(original);
    }

    @Test
    void shouldApplyArrayOmissionsToTheOriginalIndicesOfANewValue() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "all", Map.of("labels.regions", List.of("drop-first", "drop-second", "keep")),
                "POST /accounts", Map.of("omit", List.of("labels.regions[0]", "labels.regions[1]"))));
        ServiceData data = bodyData("/accounts", Map.of("labels", mapOf(schemaOfType("array").items(schemaOfType("string")))));

        Assertions.assertThat(rewrite(data, "{\"labels\":{}}"))
                .isEqualTo(JsonParser.parseString("{\"labels\":{\"regions\":[\"keep\"]}}"));
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void shouldApplyAllMatchingParentPatternsWhenAddingNestedKeys(boolean openFirst) {
        Schema<?> open = mapOf(schemaOfType("string"));
        Schema<?> restricted = mapOf(schemaOfType("string"));
        restricted.setPropertyNames(new Schema<>().not(new Schema<String>().type("string")._enum(List.of("region"))));
        Map<String, Schema> patterns = new LinkedHashMap<>();
        patterns.put(openFirst ? "^a" : "t$", openFirst ? open : restricted);
        patterns.put(openFirst ? "t$" : "^a", openFirst ? restricted : open);
        Schema<?> labels = schemaOfType("object").additionalProperties(false).patternProperties(patterns);
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("labels", labels))).build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts",
                Map.of("labels.account.region", "EU", "labels.account.owner", "keep")));

        Assertions.assertThat(rewrite(data, "{\"labels\":{}}")).isEqualTo(JsonParser.parseString(
                "{\"labels\":{\"account\":{\"owner\":\"keep\"}}}"));
    }

    @Test
    void shouldPreserveOuterNameConstraintsOnNullableMaps() {
        Schema<?> labels = new Schema<>().anyOf(List.of(mapOf(schemaOfType("string")), schemaOfType("null")));
        labels.setPropertyNames(schemaOfType("string").pattern("^x-"));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("labels", labels))).build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts",
                Map.of("labels.invalid", "no", "labels.x-region", "EU")));

        Assertions.assertThat(rewrite(data, "{\"labels\":{}}")).isEqualTo(JsonParser.parseString("{\"labels\":{\"x-region\":\"EU\"}}"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {"patternProperties":{"^x-":{"minimum":0},"-id$":{"type":"integer"}}}|{"x-id":42}
            {"patternProperties":{"-id$":{"type":"integer"},"^x-":{"minimum":0}}}|{"x-id":42}
            {"additionalProperties":{"allOf":[{"minimum":0},{"type":"integer"}]}}|{"x-id":42}
            {"type":"object","unevaluatedProperties":false}|{}
            {"type":"object","unevaluatedProperties":false,"additionalProperties":true}|{"x-id":"42"}
            {"unevaluatedProperties":false,"allOf":[{"patternProperties":{"^x-":{"type":"integer"}}}]}|{"x-id":42}
            {"allOf":[{"unevaluatedProperties":false},{"patternProperties":{"^x-":{"type":"integer"}}}]}|{}
            {"unevaluatedProperties":{"type":"integer"}}|{"x-id":42}
            {"type":"object","additionalProperties":true,"maxProperties":0}|{}
            {"$ref":"#/components/schemas/FreeMap","propertyNames":{"pattern":"^a-"}}|{}
            {"$ref":"#/components/schemas/FreeMap","propertyNames":{"pattern":"^x-"}}|{"x-id":"42"}
            """)
    void shouldApplyAllKeyRulesAndCoerceFromTheCombinedType(String labelSchema, String expected) throws Exception {
        Schema<?> labels = Json31.mapper().readValue(labelSchema, Schema.class);
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("labels", labels)))
                .schemaMap(Map.of("FreeMap", mapOf(schemaOfType("string")))).build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("labels.x-id", "42")));

        Assertions.assertThat(rewrite(data, "{\"labels\":{}}").getAsJsonObject("labels")).isEqualTo(JsonParser.parseString(expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {"Entry":false} | #/$defs/Entry | {}
            {"Entry":{"type":"integer"}} | #/$defs/Entry | {"region":42}
            {"Entry":{"$ref":"#/$defs/Type"},"Type":{"type":"integer"}} | #/$defs/Entry | {"region":42}
            {"Entry":{"$ref":"#/$defs/Entry"}} | #/$defs/Entry | {}
            {"Map/Entry":false} | #/$defs/Map~1Entry | {}
            {} | #/$defs/Missing | {}
            {"FreeMap":{"type":"integer"}} | other.yml#/components/schemas/FreeMap | {}
            """)
    void shouldResolveLocalDefinitionsOrDeclineNewEntries(String definitions, String ref, String expected) throws Exception {
        Schema<?> root = Json31.mapper().readValue("""
                {"type":"object","$defs":%s,"properties":{"labels":{"type":"object","additionalProperties":{"$ref":"%s"}}}}
                """.formatted(definitions, ref), Schema.class);
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST)
                .contentType("application/json").requestBodySchema(new Schema<>().$ref("#/components/schemas/Body"))
                .schemaMap(Map.of("Body", root, "FreeMap", schemaOfType("integer"))).build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("labels.region", "42")));

        Assertions.assertThat(rewrite(data, "{\"labels\":{}}").getAsJsonObject("labels"))
                .isEqualTo(JsonParser.parseString(expected));
    }

    @Test
    void shouldDeclineInsertionAcrossASeparateSchemaIdentifier() throws Exception {
        Schema<?> body = Json31.mapper().readValue("""
                {"type":"object","$defs":{"Entry":true},"properties":{
                  "labels":{"$id":"urn:example:labels","type":"object","$defs":{"Entry":false},
                            "additionalProperties":{"$ref":"#/$defs/Entry"}}
                }}
                """, Schema.class);
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST)
                .contentType("application/json").requestBodySchema(body).build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("labels.region", "EU")));

        Assertions.assertThat(rewrite(data, "{\"labels\":{}}"))
                .isEqualTo(JsonParser.parseString("{\"labels\":{}}"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {"required":["owner"]} | {} | {}
            {"required":["owner"]} | {"account":{"owner":"keep"}} | {"account":{"owner":"keep","region":"EU"}}
            {"required":["region"]} | {} | {"account":{"region":"EU"}}
            {"minProperties":2} | {} | {}
            {"minProperties":1} | {} | {"account":{"region":"EU"}}
            {"allOf":[{"required":["owner"]},{"minProperties":1}]} | {} | {}
            """)
    void shouldCreateOnlyParentsWhoseShapeTheNewPathCanSatisfy(String constraints, String input, String expected) throws Exception {
        Schema<?> account = Json31.mapper().readValue(constraints, Schema.class);
        account.setType("object");
        account.setAdditionalProperties(schemaOfType("string"));
        Schema<?> body = schemaOfType("object").properties(Map.of("labels", mapOf(account)));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST)
                .contentType("application/json").requestBodySchema(body).build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("labels.account.region", "EU")));

        JsonObject rewritten = rewrite(data, "{\"labels\":%s}".formatted(input));
        Assertions.assertThat(rewritten.getAsJsonObject("labels")).isEqualTo(JsonParser.parseString(expected));
        Assertions.assertThat(PAYLOAD_SCHEMAS.getSchema(Json31.mapper().writeValueAsString(body))
                .validate(rewritten.toString(), InputFormat.JSON)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            labels.group.region|{}|{}
            labels.group[0].region|{}|{}
            labels.group.region|{"group":[{}]}|{"group":[{}]}
            labels.group[0].region|{"group":[{}]}|{"group":[{"region":"EU"}]}
            labels.group[*].region|{"group":[{},{}]}|{"group":[{"region":"EU"},{"region":"EU"}]}
            """)
    void shouldFollowArraySelectorsWithoutSynthesizingArrays(String target, String input, String expected) {
        Schema<?> labels = mapOf(schemaOfType("array").items(mapOf(schemaOfType("string"))));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("labels", labels))).build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of(target, "EU")));

        Assertions.assertThat(rewrite(data, "{\"labels\":" + input + "}").getAsJsonObject("labels"))
                .isEqualTo(JsonParser.parseString(expected));
    }

    @Test
    void shouldRejectNamesWithFalseMatchingPatternsOrProhibitedPropertyNames() {
        Schema<?> disallowed = new Schema<>();
        disallowed.setBooleanSchemaValue(false);
        Schema<?> forbiddenPattern = mapOf(schemaOfType("string")).patternProperties(Map.of("^x-", disallowed));
        Schema<?> overlapping = mapOf(schemaOfType("string"))
                .patternProperties(Map.of("^x-", schemaOfType("string"), "-id$", disallowed));
        Schema<?> forbiddenName = mapOf(schemaOfType("string"));
        forbiddenName.setPropertyNames(new Schema<>().not(new Schema<String>().type("string")._enum(List.of("x-id"))));
        ServiceData data = bodyData("/maps", Map.of("pattern", forbiddenPattern, "overlap", overlapping, "named", forbiddenName));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/maps", Map.of(
                "pattern.x-id", "no", "overlap.x-id", "no", "overlap.x-code", "yes", "named.x-id", "no", "named.other", "yes")));

        Assertions.assertThat(rewrite(data, "{\"pattern\":{},\"overlap\":{},\"named\":{}}")).isEqualTo(JsonParser.parseString("""
                {"pattern":{},"overlap":{"x-code":"yes"},"named":{"other":"yes"}}
                """));
    }

    @Test
    void shouldValidateReferencedPropertyNamesWithoutChangingKeyValueCoercion() {
        Schema<?> named = mapOf(schemaOfType("string"));
        named.setPropertyNames(new Schema<>().$ref("#/components/schemas/AllowedName"));
        ServiceData data = ServiceData.builder().relativePath("/maps").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("object").properties(Map.of("named", named)))
                .schemaMap(Map.of("AllowedName", schemaOfType("string").pattern("^x-"))).build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/maps", Map.of("named.x-port", "42", "named.port", "99")));

        Assertions.assertThat(rewrite(data, "{\"named\":{}}")).isEqualTo(JsonParser.parseString("{\"named\":{\"x-port\":\"42\"}}"));
    }

    @ParameterizedTest
    @CsvSource({"[0].labels.region, false", "$[0].labels.region, false", "[*].labels.region, true", "$[*].labels.region, true"})
    void shouldInsertMissingKeysAtSelectedRootArrayItems(String field, boolean bothItems) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of(field, "EU")));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("string"))));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST).contentType("application/json")
                .reqSchema(schemaOfType("array").items(item)).build();

        JsonArray rewritten = JsonParser.parseString(rewriter.replacePayloadWithRefData(
                data, "[{\"labels\":{}},{\"labels\":{\"owner\":\"keep\"}}]")).getAsJsonArray();

        Assertions.assertThat(rewritten.get(0).getAsJsonObject().getAsJsonObject("labels").get("region").getAsString()).isEqualTo("EU");
        Assertions.assertThat(rewritten.get(1).getAsJsonObject().getAsJsonObject("labels").has("region")).isEqualTo(bothItems);
    }

    @ParameterizedTest
    @CsvSource({"[0],old", "$[0],old", "[*],EU", "$[*],EU"})
    void shouldReplaceExistingRootArrayValuesAndInsertOnlyWhereSelected(String selector, String second) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of(selector + ".labels.region", "EU")));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("string"))));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST)
                .contentType("application/json").reqSchema(schemaOfType("array").items(item)).build();
        String source = """
                [{"labels":{"region":"stale"}},{"labels":{"region":"old"}},{"labels":{}}]
                """;

        JsonArray result = JsonParser.parseString(rewriter.replacePayloadWithRefData(data, source)).getAsJsonArray();

        Assertions.assertThat(result.get(0)).isEqualTo(JsonParser.parseString("{\"labels\":{\"region\":\"EU\"}}"));
        Assertions.assertThat(result.get(1)).isEqualTo(JsonParser.parseString("{\"labels\":{\"region\":\"%s\"}}".formatted(second)));
        Assertions.assertThat(result.get(2).getAsJsonObject().getAsJsonObject("labels").has("region")).isEqualTo(selector.contains("*"));
    }

    @ParameterizedTest
    @CsvSource({"[0],EU", "[0],cats_remove_field", "$[0],EU", "$[0],cats_remove_field"})
    void shouldPreserveWholeRootItemMutationsWhenRewritingAChild(String selector, String value) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of(selector + ".labels.region", value)));
        Schema<?> item = schemaOfType("object").properties(Map.of("labels", mapOf(schemaOfType("string"))));
        ServiceData data = ServiceData.builder().relativePath("/accounts").httpMethod(HttpMethod.POST)
                .contentType("application/json").reqSchema(schemaOfType("array").items(item))
                .mutationTargets(Set.of(RequestTarget.body("[0]"))).build();
        String source = "[{\"labels\":{\"region\":\"FUZZ\"}}]";

        Assertions.assertThat(JsonParser.parseString(rewriter.replacePayloadWithRefData(data, source)))
                .isEqualTo(JsonParser.parseString(source));
    }

    @ParameterizedTest
    @CsvSource({"[0].region", "$[0].region"})
    void shouldHonorBothRootArrayOmissionSpellings(String selector) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of(selector, "cats_remove_field")));
        ServiceData data = bodyData("/accounts", Map.of());

        String result = rewriter.replacePayloadWithRefData(data, "[{\"region\":\"remove\"},{\"region\":\"keep\"}]");

        Assertions.assertThat(JsonParser.parseString(result)).isEqualTo(JsonParser.parseString("[{},{\"region\":\"keep\"}]"));
    }

    @Test
    void shouldNeverDeleteTheRootItemContainingAMutatedField() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/accounts", Map.of("$[0]", "cats_remove_field")));
        ServiceData data = bodyData("/accounts", Map.of(), RequestTarget.body("[0]#region"));
        String payload = "[{\"region\":\"FUZZ\"},{\"region\":\"keep\"}]";

        Assertions.assertThat(JsonParser.parseString(rewriter.replacePayloadWithRefData(data, payload)))
                .isEqualTo(JsonParser.parseString(payload));
    }

    @Test
    void shouldReplaceEveryRootArrayElementForLegacyWildcardKey() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/tags", Map.of("$[*]", "new")));
        ServiceData data = ServiceData.builder()
                .relativePath("/tags")
                .httpMethod(HttpMethod.HEAD)
                .contentType("application/json")
                .reqSchema(schemaOfType("array").items(schemaOfType("string")))
                .build();

        Assertions.assertThat(rewriter.replacePayloadWithRefData(data, "[\"old\",\"old2\"]")).isEqualTo("[\"new\",\"new\"]");
    }

    @Test
    void shouldCoerceExistingMapEntriesToDeclaredMapValueType() {
        Map<String, Object> refData = new LinkedHashMap<>();
        refData.put("limits.key", "4");
        refData.put("rates.score", "3.5");
        refData.put("flags.enabled", "true");
        refData.put("labels.code", 1);
        refData.put("labels.objAsText", Map.of("a", 1));
        refData.put("labels.listAsText", List.of("x", "y"));
        refData.put("labels.jsonText", "{\"nested\":true}");
        refData.put("labels.arrayText", "[1,2]");
        refData.put("labels.nullable", null);
        refData.put("labels.removeMe", "cats_remove_field");
        refData.put("declaredInt", "4");
        refData.put("untyped.key", "4");
        refData.put("untyped.num", 1);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/coerce", refData));

        Schema<?> untypedMap = schemaOfType("object").additionalProperties(true);
        Schema<?> rootSchema = schemaOfType("object").properties(Map.of(
                "limits", mapOf(schemaOfType("integer")),
                "rates", mapOf(schemaOfType("number")),
                "flags", mapOf(schemaOfType("boolean")),
                "labels", mapOf(schemaOfType("string")),
                "declaredInt", schemaOfType("integer"),
                "untyped", untypedMap));
        ServiceData data = ServiceData.builder().relativePath("/coerce").httpMethod(HttpMethod.POST)
                .contentType("application/json").reqSchema(rootSchema).build();

        String payload = """
                {"limits":{"key":9},"rates":{"score":1.0},"flags":{"enabled":false},
                 "labels":{"code":"old","objAsText":"old","listAsText":"old","jsonText":"old",
                           "arrayText":"old","nullable":"old","removeMe":"bye"},
                 "declaredInt":9,"untyped":{"key":9,"num":"old"}}
                """;

        JsonObject result = rewrite(data, payload);

        Assertions.assertThat(result.getAsJsonObject("limits").get("key").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(result.getAsJsonObject("limits").get("key").getAsInt()).isEqualTo(4);
        Assertions.assertThat(result.getAsJsonObject("rates").get("score").getAsDouble()).isEqualTo(3.5);
        Assertions.assertThat(result.getAsJsonObject("flags").get("enabled").getAsBoolean()).isTrue();
        JsonObject labels = result.getAsJsonObject("labels");
        Assertions.assertThat(labels.get("code").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(labels.get("code").getAsString()).isEqualTo("1");
        Assertions.assertThat(labels.get("objAsText").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(labels.get("objAsText").getAsString()).isEqualTo("{\"a\":1}");
        Assertions.assertThat(labels.get("listAsText").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(labels.get("listAsText").getAsString()).isEqualTo("[\"x\",\"y\"]");
        Assertions.assertThat(labels.get("jsonText").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(labels.get("jsonText").getAsString()).isEqualTo("{\"nested\":true}");
        Assertions.assertThat(labels.get("arrayText").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(labels.get("arrayText").getAsString()).isEqualTo("[1,2]");
        Assertions.assertThat(labels.get("nullable").isJsonNull()).isTrue();
        Assertions.assertThat(labels.has("removeMe")).isFalse();
        Assertions.assertThat(result.get("declaredInt").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(result.get("declaredInt").getAsString()).isEqualTo("4");
        Assertions.assertThat(result.getAsJsonObject("untyped").get("key").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(result.getAsJsonObject("untyped").get("key").getAsString()).isEqualTo("4");
        Assertions.assertThat(result.getAsJsonObject("untyped").get("num").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(result.getAsJsonObject("untyped").get("num").getAsInt()).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({"[0], 9", "$[0], 9", "[*], 4", "$[*], 4"})
    void shouldCoerceExistingMapEntriesInRootArrayAndPreserveStringifiedObjects(String selector, int secondLimit) {
        Map<String, Object> refData = new LinkedHashMap<>();
        refData.put(selector + ".limits.key", "4");
        refData.put(selector + ".labels.meta", "{\"a\":1}");
        refData.put(selector + ".labels.count", 7);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/batch", refData));
        Schema<?> itemSchema = schemaOfType("object").properties(Map.of(
                "limits", mapOf(schemaOfType("integer")),
                "labels", mapOf(schemaOfType("string"))));
        ServiceData data = ServiceData.builder().relativePath("/batch").httpMethod(HttpMethod.POST)
                .contentType("application/json").reqSchema(schemaOfType("array").items(itemSchema)).build();
        String source = """
                [{"limits":{"key":1},"labels":{"meta":"old","count":"old"}},
                 {"limits":{"key":9},"labels":{"meta":"keep","count":"keep"}}]
                """;

        JsonArray result = JsonParser.parseString(rewriter.replacePayloadWithRefData(data, source)).getAsJsonArray();

        JsonObject first = result.get(0).getAsJsonObject();
        Assertions.assertThat(first.getAsJsonObject("limits").get("key").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(first.getAsJsonObject("limits").get("key").getAsInt()).isEqualTo(4);
        Assertions.assertThat(first.getAsJsonObject("labels").get("meta").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(first.getAsJsonObject("labels").get("meta").getAsString()).isEqualTo("{\"a\":1}");
        Assertions.assertThat(first.getAsJsonObject("labels").get("count").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(first.getAsJsonObject("labels").get("count").getAsString()).isEqualTo("7");
        Assertions.assertThat(result.get(1).getAsJsonObject().getAsJsonObject("limits").get("key").getAsInt()).isEqualTo(secondLimit);
    }

    @Test
    void shouldCoerceDynamicMapValuesAcrossReusedPayloadsAndIndexedSelectors() {
        Map<String, Object> refData = new LinkedHashMap<>();
        refData.put("limits.fromDsl", "#(randomint(10, 999))");
        refData.put("limits.fromAuth", "${limitVar}");
        refData.put("limits.fromReq", "$request.sourceLimit");
        refData.put("labels.fromReq", "$request.sourceCode");
        refData.put("labels.fromTypedDsl", "#(int(77))");
        refData.put("items[0].limits.key", "8");
        refData.put("items[99].limits.key", "99");
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/dynamic", refData));
        AtomicReference<String> authLimit = new AtomicReference<>("10");
        AuthArguments dynamicAuth = Mockito.mock(AuthArguments.class);
        Mockito.when(dynamicAuth.getDynamicVariablesContext())
                .thenAnswer(_ -> Map.of("limitVar", authLimit.get()));
        RefDataPayloadRewriter dynamicRewriter = new RefDataPayloadRewriter(
                filesArguments, dynamicAuth, reportingArguments, new RuntimeResourcePool(new ProcessingArguments(), filesArguments));

        Schema<?> itemSchema = schemaOfType("object").properties(Map.of("limits", mapOf(schemaOfType("integer"))));
        Schema<?> rootSchema = schemaOfType("object").properties(Map.of(
                "sourceLimit", schemaOfType("string"),
                "sourceCode", schemaOfType("integer"),
                "limits", mapOf(schemaOfType("integer")),
                "labels", mapOf(schemaOfType("string")),
                "items", schemaOfType("array").items(itemSchema)));
        ServiceData data = ServiceData.builder().relativePath("/dynamic").httpMethod(HttpMethod.POST)
                .contentType("application/json").reqSchema(rootSchema).build();

        String firstRun = dynamicRewriter.replacePayloadWithRefData(data, """
                {"sourceLimit":"5","sourceCode":77,"limits":{"fromDsl":1,"fromAuth":2,"fromReq":3},
                 "labels":{"fromReq":"old","fromTypedDsl":"old"},"items":[{"limits":{"key":1}}]}
                """);
        JsonObject firstJson = JsonParser.parseString(firstRun).getAsJsonObject();
        Assertions.assertThat(firstJson.getAsJsonObject("limits").get("fromDsl").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(firstJson.getAsJsonObject("limits").get("fromDsl").getAsInt()).isBetween(10, 999);
        Assertions.assertThat(firstJson.getAsJsonObject("limits").get("fromAuth").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(firstJson.getAsJsonObject("limits").get("fromAuth").getAsInt()).isEqualTo(10);
        Assertions.assertThat(firstJson.getAsJsonObject("limits").get("fromReq").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(firstJson.getAsJsonObject("limits").get("fromReq").getAsInt()).isEqualTo(5);
        Assertions.assertThat(firstJson.getAsJsonObject("labels").get("fromReq").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(firstJson.getAsJsonObject("labels").get("fromReq").getAsString()).isEqualTo("77");
        Assertions.assertThat(firstJson.getAsJsonObject("labels").get("fromTypedDsl").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(firstJson.getAsJsonObject("labels").get("fromTypedDsl").getAsString()).isEqualTo("77");
        Assertions.assertThat(firstJson.getAsJsonArray("items").get(0).getAsJsonObject()
                .getAsJsonObject("limits").get("key").getAsInt()).isEqualTo(8);

        authLimit.set("25");
        String secondRun = dynamicRewriter.replacePayloadWithRefData(data, firstRun);
        JsonObject secondJson = JsonParser.parseString(secondRun).getAsJsonObject();
        Assertions.assertThat(secondJson.getAsJsonObject("limits").get("fromDsl").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(secondJson.getAsJsonObject("limits").get("fromDsl").getAsInt()).isBetween(10, 999);
        Assertions.assertThat(secondJson.getAsJsonObject("limits").get("fromAuth").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(secondJson.getAsJsonObject("limits").get("fromAuth").getAsInt()).isEqualTo(25);
    }

    @Test
    void shouldNotOverwriteFuzzedExistingMapEntryWhenCoercing() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/fuzzed", Map.of(
                "limits.fuzzed", "4", "limits.other", "7")));
        ServiceData data = bodyData("/fuzzed", Map.of("limits", mapOf(schemaOfType("integer"))),
                RequestTarget.body("limits#fuzzed"));

        JsonObject result = rewrite(data, "{\"limits\":{\"fuzzed\":\"FUZZ\",\"other\":1}}");

        Assertions.assertThat(result.getAsJsonObject("limits").get("fuzzed").getAsString()).isEqualTo("FUZZ");
        Assertions.assertThat(result.getAsJsonObject("limits").get("other").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(result.getAsJsonObject("limits").get("other").getAsInt()).isEqualTo(7);
    }

    @Test
    void shouldTargetCollidingPathAndQueryParamsIndependentlyAndPreserveIncompatibleQuery() {
        Schema<?> pathEnum = new Schema<>().type("string")._enum(List.of("xlsx", "mail"));
        Schema<?> queryArray = new Schema<>().type("array").items(new Schema<>().type("string"));
        Schema<?> rootSchema = schemaOfType("object").properties(Map.of(
                "type", pathEnum, "__cats_query_type", queryArray));
        ServiceData incompatible = ServiceData.builder()
                .relativePath("/reports/events/{type}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .queryParams(Set.of("type"))
                .queryParamAliases(Map.of("__cats_query_type", "type"))
                .reqSchema(rootSchema)
                .requestPropertyTypes(Map.of("type", pathEnum, "__cats_query_type", queryArray))
                .build();

        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/reports/events/{type}",
                Map.of("path.type", "mail", "query.type", List.of("a", "b"))));
        JsonObject explicit = rewrite(incompatible, "{\"type\":\"xlsx\",\"__cats_query_type\":[\"old\"]}");
        Assertions.assertThat(explicit.get("type").getAsString()).isEqualTo("mail");
        Assertions.assertThat(explicit.getAsJsonArray("__cats_query_type").asList())
                .extracting(e -> e.getAsString()).containsExactly("a", "b");

        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/reports/events/{type}",
                Map.of("type", "mail")));
        JsonObject plainIncompatible = rewrite(incompatible, "{\"type\":\"xlsx\",\"__cats_query_type\":[\"keep\"]}");
        Assertions.assertThat(plainIncompatible.get("type").getAsString()).isEqualTo("mail");
        Assertions.assertThat(plainIncompatible.getAsJsonArray("__cats_query_type").asList())
                .extracting(e -> e.getAsString()).containsExactly("keep");

        Schema<?> stringSchema = schemaOfType("string");
        ServiceData compatible = ServiceData.builder()
                .relativePath("/tokens/{token}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .queryParams(Set.of("token"))
                .queryParamAliases(Map.of("__cats_query_token", "token"))
                .reqSchema(schemaOfType("object").properties(Map.of("token", stringSchema, "__cats_query_token", stringSchema)))
                .requestPropertyTypes(Map.of("token", stringSchema, "__cats_query_token", stringSchema))
                .build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/tokens/{token}", Map.of("token", "shared-tok")));
        JsonObject plainCompatible = rewrite(compatible, "{\"token\":\"old-p\",\"__cats_query_token\":\"old-q\"}");
        Assertions.assertThat(plainCompatible.get("token").getAsString()).isEqualTo("shared-tok");
        Assertions.assertThat(plainCompatible.get("__cats_query_token").getAsString()).isEqualTo("shared-tok");

        ServiceData queryFuzzed = ServiceData.builder()
                .relativePath("/tokens/{token}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .queryParams(Set.of("token"))
                .queryParamAliases(Map.of("__cats_query_token", "token"))
                .reqSchema(schemaOfType("object").properties(Map.of("token", stringSchema, "__cats_query_token", stringSchema)))
                .requestPropertyTypes(Map.of("token", stringSchema, "__cats_query_token", stringSchema))
                .mutationTargets(Set.of(RequestTarget.query("token")))
                .build();
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/tokens/{token}",
                Map.of("path.token", "p-ref", "query.token", "q-ref")));
        JsonObject queryProtected = rewrite(queryFuzzed, "{\"token\":\"old-p\",\"__cats_query_token\":\"FUZZED_Q\"}");
        Assertions.assertThat(queryProtected.get("token").getAsString()).isEqualTo("p-ref");
        Assertions.assertThat(queryProtected.get("__cats_query_token").getAsString()).isEqualTo("FUZZED_Q");
    }

    @ParameterizedTest
    @CsvSource({
            "configId,true", "path.configId,true", "path#configId,true", "mode,true", "query.mode,true", "query#mode,true", "filter.id,true",
            "region,false", "path.other,false", "labels.configId,false"})
    void shouldNotAddUrlParametersToOpenBodies(String selector, boolean urlParameter) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/configs/{configId}", Map.of(selector, "pinned")));
        Schema<?> labels = mapOf(schemaOfType("string"));
        ServiceData data = ServiceData.builder()
                .relativePath("/configs/{configId}")
                .httpMethod(HttpMethod.PUT)
                .contentType("application/json")
                .queryParams(Set.of("mode", "filter"))
                .requestBodySchema(new Schema<>().type("object").properties(Map.of("labels", labels))
                        .additionalProperties(new Schema<>().additionalProperties(true)))
                .requestPropertyTypes(Map.of("labels", labels))
                .build();

        String rewritten = rewrite(data, "{\"labels\":{}}").toString();

        Assertions.assertThat(rewritten.contains("pinned")).isEqualTo(!urlParameter);
    }

    @Test
    void shouldReplaceBodyFieldsNamedLikeUrlParameters() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/configs/{configId}", Map.of("configId", "pinned", "mode.level", "high")));
        Schema<?> mode = mapOf(schemaOfType("string"));
        ServiceData data = ServiceData.builder()
                .relativePath("/configs/{configId}")
                .httpMethod(HttpMethod.PUT)
                .contentType("application/json")
                .queryParams(Set.of("mode"))
                .requestBodySchema(schemaOfType("object").properties(Map.of("configId", schemaOfType("string"), "mode", mode)))
                .requestPropertyTypes(Map.of("configId", schemaOfType("string"), "mode", mode))
                .build();

        JsonObject rewritten = rewrite(data, "{\"configId\":\"old\",\"mode\":{}}");

        Assertions.assertThat(rewritten).hasToString("{\"configId\":\"pinned\",\"mode\":{\"level\":\"high\"}}");
    }

    @Test
    void shouldHandleCollidingQueryEdgeCasesPrefixItemsAndOneOfMapSchemas() {
        Schema<?> objSchema = schemaOfType("object").additionalProperties(true);
        ServiceData objCollision = ServiceData.builder()
                .relativePath("/search/{filter}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .queryParams(Set.of("filter", "untyped"))
                .queryParamAliases(Map.of("__cats_query_filter", "filter", "__cats_query_untyped", "untyped"))
                .reqSchema(schemaOfType("object").properties(Map.of("filter", schemaOfType("string"), "__cats_query_filter", objSchema)))
                .requestPropertyTypes(Map.of("filter", schemaOfType("string"), "__cats_query_filter", objSchema))
                .build();

        Map<String, Object> refMap = new LinkedHashMap<>();
        refMap.put("filter", "cats_remove_field");
        refMap.put("untyped", "hello");
        refMap.put("query#filter#nested.leaf", "x");
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/search/{filter}", refMap));
        String nonJson = rewriter.replacePayloadWithRefData(objCollision, "not-json");
        Assertions.assertThat(nonJson).isEqualTo("not-json");

        JsonObject collisionJson = rewrite(objCollision, "{\"filter\":\"a\",\"__cats_query_filter\":{\"k\":\"v\"},\"__cats_query_untyped\":\"old\"}");
        Assertions.assertThat(collisionJson.get("__cats_query_untyped").getAsString()).isEqualTo("hello");

        Schema<?> tupleElem0 = schemaOfType("object").additionalProperties(schemaOfType("string"));
        Schema<?> tupleArray = schemaOfType("array").prefixItems(List.of(tupleElem0));
        tupleArray.setUnevaluatedItems(new Schema<>().booleanSchemaValue(false));
        Schema<?> oneOfMap = new Schema<>().oneOf(List.of(
                schemaOfType("string"),
                schemaOfType("object").additionalProperties(schemaOfType("integer"))));
        Schema<?> parentComponent = schemaOfType("object").properties(Map.of("child", mapOf(schemaOfType("string"))));
        Schema<?> nestedRefProp = new Schema<>().$ref("#/components/schemas/Parent/properties/child");
        Schema<?> unresolvedRefProp = new Schema<>().$ref("#/components/schemas/DoesNotExist");
        Schema<?> rootSchema = schemaOfType("object").properties(Map.of(
                "tuple", tupleArray,
                "choice", oneOfMap,
                "nestedRef", nestedRefProp,
                "brokenRef", unresolvedRefProp));

        Map<String, Object> schemaRefs = new LinkedHashMap<>();
        schemaRefs.put("tuple[0].added", "ok");
        schemaRefs.put("tuple[*].skip", "no");
        schemaRefs.put("tuple[1].skip", "no");
        schemaRefs.put("choice.count", "42");
        schemaRefs.put("nestedRef.tag", "v1");
        schemaRefs.put("brokenRef.x", "no");
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/complex", schemaRefs));

        ServiceData complexData = ServiceData.builder()
                .relativePath("/complex")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .reqSchema(rootSchema)
                .schemaMap(Map.of("Parent", parentComponent))
                .build();

        JsonObject complexOut = rewrite(complexData,
                "{\"tuple\":[{},{}],\"choice\":{},\"nestedRef\":{},\"brokenRef\":{}}");
        Assertions.assertThat(complexOut.getAsJsonArray("tuple").get(0).getAsJsonObject().get("added").getAsString()).isEqualTo("ok");
        Assertions.assertThat(complexOut.getAsJsonObject("choice").get("count").getAsInt()).isEqualTo(42);
        Assertions.assertThat(complexOut.getAsJsonObject("nestedRef").get("tag").getAsString()).isEqualTo("v1");
        Assertions.assertThat(complexOut.getAsJsonObject("brokenRef").has("x")).isFalse();
    }

    private JsonObject rewrite(ServiceData data, String payload) {
        return JsonParser.parseString(rewriter.replacePayloadWithRefData(data, payload)).getAsJsonObject();
    }

    private static ServiceData bodyData(String path, Map<String, Schema> propertyTypes, RequestTarget... mutations) {
        return ServiceData.builder()
                .relativePath(path)
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .requestPropertyTypes(propertyTypes)
                .mutationTargets(Set.of(mutations))
                .build();
    }

    private static Schema<?> objectWithKind(String kind) {
        return schemaOfType("object")
                .properties(Map.of("kind", new Schema<>().type("string")._enum(List.of(kind))))
                .patternProperties(Map.of("^" + kind + "-", schemaOfType("string")));
    }

    private static Schema<?> schemaOfType(String type) {
        return new Schema<>().type(type);
    }

    private static Schema<?> mapOf(Schema<?> valueSchema) {
        return new Schema<>().type("object").additionalProperties(valueSchema);
    }
}
