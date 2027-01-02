package com.endava.cats.fuzzer.fields;

import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonParser;
import com.google.gson.JsonElement;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class OnlyRequiredFieldsFuzzerTest {
    private SimpleExecutor simpleExecutor;
    private OnlyRequiredFieldsFuzzer fuzzer;

    @BeforeEach
    void setup() {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        fuzzer = new OnlyRequiredFieldsFuzzer(simpleExecutor);
    }

    @Test
    void shouldSendOnlyRequiredFieldsAndExpectSuccess() {
        ObjectSchema detailsSchema = objectSchema(
                Map.of("name", new StringSchema(), "nickname", new StringSchema()),
                List.of("name"));
        ObjectSchema optionalContainerSchema = objectSchema(
                Map.of("requiredWhenContainerIsPresent", new StringSchema()),
                List.of("requiredWhenContainerIsPresent"));
        ObjectSchema itemSchema = objectSchema(
                Map.of("code", new StringSchema(), "label", new StringSchema()),
                List.of("code"));
        ArraySchema itemsSchema = new ArraySchema().items(itemSchema);
        ObjectSchema rootSchema = objectSchema(Map.of(
                "id", new StringSchema(),
                "description", new StringSchema(),
                "details", detailsSchema,
                "optionalContainer", optionalContainerSchema,
                "items", itemsSchema), List.of("id", "details", "items"));
        FuzzingData data = fuzzingData("""
                {
                  "id": "123",
                  "description": "optional",
                  "details": {"name": "required", "nickname": "optional"},
                  "optionalContainer": {"requiredWhenContainerIsPresent": "value"},
                  "items": [
                    {"code": "A", "label": "optional"},
                    {"code": "B", "label": "optional"}
                  ]
                }
                """, rootSchema, Map.of(), List.of("id", "details", "details#name", "items", "items#code"));

        fuzzer.fuzz(data);

        SimpleExecutorContext context = capturedContext();
        Assertions.assertThat(JsonUtils.equalAsJson(context.getPayload(), """
                {
                  "id": "123",
                  "details": {"name": "required"},
                  "items": [{"code": "A"}, {"code": "B"}]
                }
                """)).isTrue();
        Assertions.assertThat(context.getExpectedResponseCode()).isEqualTo(ResponseCodeFamilyPredefined.TWOXX);
        Assertions.assertThat(context.getScenario()).contains("only required fields");
        Assertions.assertThat(context.getFuzzingData()).isSameAs(data);
        Assertions.assertThat(context.getMutationTargets()).containsExactly(RequestTarget.requestBody());
    }

    @Test
    void shouldReportOptionalQueryParametersAsTheTargetForMethodsWithoutBodies() {
        ObjectSchema schema = objectSchema(
                Map.of("required", new StringSchema(), "optional", new StringSchema()),
                List.of("required"));
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/path")
                .payload("{\"required\":\"yes\",\"optional\":\"no\"}")
                .reqSchema(schema)
                .schemaMap(Map.of())
                .allRequiredFields(List.of("required"))
                .requestPropertyTypes(Map.of())
                .requestContentTypes(List.of("application/json"))
                .build();

        fuzzer.fuzz(data);

        Assertions.assertThat(capturedContext().getMutationTargets())
                .containsExactly(RequestTarget.query("Optional parameters"));
    }

    @Test
    void shouldApplyItemSchemaToEveryElementOfARootArray() {
        ObjectSchema itemSchema = objectSchema(
                Map.of("id", new StringSchema(), "optional", new StringSchema()),
                List.of("id"));
        FuzzingData data = fuzzingData("""
                [{"id":"one","optional":"x"},{"id":"two","optional":"y"}]
                """, itemSchema, Map.of(), List.of("id"));

        fuzzer.fuzz(data);

        Assertions.assertThat(JsonUtils.equalAsJson(capturedContext().getPayload(),
                "[{\"id\":\"one\"},{\"id\":\"two\"}]")).isTrue();
    }

    @Test
    void shouldResolveReferencesAndMergeAllOfSchemas() {
        ObjectSchema baseSchema = objectSchema(
                Map.of("baseId", new StringSchema(), "baseOptional", new StringSchema()),
                List.of("baseId"));
        Schema<?> baseReference = new Schema<>().$ref("#/components/schemas/Base");
        ObjectSchema extensionSchema = objectSchema(
                Map.of("name", new StringSchema(), "extensionOptional", new StringSchema()),
                List.of("name"));
        ComposedSchema composedSchema = new ComposedSchema();
        composedSchema.setAllOf(List.of(baseReference, extensionSchema));
        FuzzingData data = fuzzingData("""
                {"baseId":"1","baseOptional":"x","name":"cats","extensionOptional":"y"}
                """, composedSchema, Map.of("Base", baseSchema), List.of("baseId", "name"));

        fuzzer.fuzz(data);

        Assertions.assertThat(JsonUtils.equalAsJson(capturedContext().getPayload(),
                "{\"baseId\":\"1\",\"name\":\"cats\"}")).isTrue();
    }

    @Test
    void shouldUseRequiredFieldsAssociatedWithThePayloadVariant() {
        ObjectSchema catSchema = objectSchema(
                Map.of("catName", new StringSchema(), "catOptional", new StringSchema()),
                List.of("catName"));
        ObjectSchema dogSchema = objectSchema(
                Map.of("dogName", new StringSchema(), "dogOptional", new StringSchema()),
                List.of("dogName"));
        ComposedSchema composedSchema = new ComposedSchema();
        composedSchema.setOneOf(List.of(catSchema, dogSchema));
        FuzzingData data = fuzzingData("{\"dogName\":\"Rex\",\"dogOptional\":\"value\"}", composedSchema, Map.of(),
                List.of("dogName"));

        fuzzer.fuzz(data);

        Assertions.assertThat(JsonUtils.equalAsJson(capturedContext().getPayload(), "{\"dogName\":\"Rex\"}"))
                .isTrue();
    }

    @Test
    void shouldRemoveAFieldThatIsOptionalInTheGeneratedVariant() {
        ObjectSchema schema = objectSchema(
                Map.of("shared", new StringSchema(), "variantRequired", new StringSchema()),
                List.of("shared", "variantRequired"));
        FuzzingData data = fuzzingData("{\"shared\":\"optional here\",\"variantRequired\":\"required\"}", schema,
                Map.of(), List.of("variantRequired"));

        fuzzer.fuzz(data);

        Assertions.assertThat(JsonUtils.equalAsJson(capturedContext().getPayload(),
                "{\"variantRequired\":\"required\"}")).isTrue();
    }

    @Test
    void shouldIgnoreMinPropertiesAndRetainOnlyExplicitlyRequiredProperties() {
        ObjectSchema schema = objectSchema(
                Map.of("required", new StringSchema(), "optional", new StringSchema()),
                List.of("required"));
        schema.setMinProperties(2);
        FuzzingData data = fuzzingData("{\"required\":\"yes\",\"optional\":\"needed by minProperties\"}", schema, Map.of(),
                List.of("required"));

        fuzzer.fuzz(data);

        Assertions.assertThat(JsonUtils.equalAsJson(capturedContext().getPayload(), "{\"required\":\"yes\"}"))
                .isTrue();
    }

    @Test
    void shouldFallBackToOriginalPayloadWhenPayloadIsInvalid() {
        FuzzingData data = fuzzingData("{invalid", new StringSchema(), Map.of(), List.of());

        fuzzer.fuzz(data);

        Assertions.assertThat(capturedContext().getPayload()).isEqualTo("{invalid");
    }

    @Test
    void shouldExposeNameAndDescription() {
        Assertions.assertThat(fuzzer).hasToString("OnlyRequiredFieldsFuzzer");
        Assertions.assertThat(fuzzer.description()).contains("only required fields", "2XX");
    }

    @Test
    void shouldStripRootServerGeneratedMetadataWhenNoRequiredFieldsDeclaredOnBodyMethod() {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/news")
                .payload("""
                        {
                          "id": "10",
                          "newsId": "10",
                          "creationTime": "2026-01-01T00:00:00Z",
                          "updatedAt": "2026-01-01T00:00:00Z",
                          "_links": [{"href": "/news/10"}],
                          "authorId": "author-1",
                          "country": "Norway",
                          "text": "Breaking"
                        }
                        """)
                .reqSchema(new ObjectSchema())
                .schemaMap(Map.of())
                .allRequiredFields(List.of())
                .requestPropertyTypes(Map.of())
                .requestContentTypes(List.of("application/json"))
                .build();

        fuzzer.fuzz(data);

        Assertions.assertThat(JsonUtils.equalAsJson(capturedContext().getPayload(), """
                {
                  "authorId": "author-1",
                  "country": "Norway",
                  "text": "Breaking"
                }
                """)).isTrue();

        Mockito.reset(simpleExecutor);
        FuzzingData nestedResourceData = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/v1/users/{userId}/orders")
                .payload("""
                        {
                          "orderId": "ord-1",
                          "userId": "usr-1",
                          "v1Id": "keep-v1",
                          "amount": 42
                        }
                        """)
                .reqSchema(new ObjectSchema())
                .schemaMap(Map.of())
                .allRequiredFields(List.of())
                .requestPropertyTypes(Map.of())
                .requestContentTypes(List.of("application/json"))
                .build();
        fuzzer.fuzz(nestedResourceData);
        Assertions.assertThat(JsonUtils.equalAsJson(capturedContext().getPayload(), """
                {
                  "userId": "usr-1",
                  "v1Id": "keep-v1",
                  "amount": 42
                }
                """)).isTrue();
    }

    @Test
    void shouldTryEnumVariantAndRequiredHeaderFallbacksWhenInitialRequiredOnlyCallFails() {
        StringSchema keyTypeSchema = new StringSchema();
        keyTypeSchema.setEnum(List.of("GUID", "TELETAN"));
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/version/v1/registrationToken")
                .headers(Set.of(
                        CatsHeader.builder().name("cwa-fake").value("random").required(false).build(),
                        CatsHeader.builder().name("Authorization").value("Bearer x").required(true).build()))
                .payload("{\"key\":\"KTXQ7YH6F5\",\"keyDob\":\"x3712\",\"keyType\":\"GUID\"}")
                .reqSchema(new ObjectSchema())
                .schemaMap(Map.of())
                .allRequiredFields(List.of())
                .requestPropertyTypes(Map.of("keyType", keyTypeSchema, "key", new StringSchema()))
                .requestContentTypes(List.of("application/json"))
                .build();

        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            int code = ctx.getPayload().contains("\"TELETAN\"") && !ctx.getPayload().contains("keyDob") ? 201 : 400;
            ctx.getResponseProcessor().accept(CatsResponse.builder().responseCode(code).build(), data);
            return null;
        }).when(simpleExecutor).execute(Mockito.any());

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.atLeast(2)).execute(captor.capture());
        SimpleExecutorContext winningContext = captor.getAllValues().getLast();
        Assertions.assertThat(winningContext.getPayload()).contains("\"keyType\":\"TELETAN\"", "\"key\":\"KTXQ7YH6F5\"");
        Assertions.assertThat(winningContext.getHeaders()).extracting(CatsHeader::getName)
                .containsExactly("Authorization");

        // Also cover defaulted field fallback and edge cases on RequiredOnlyPayloadGenerator
        StringSchema defaultedProp = new StringSchema();
        defaultedProp.setDefault("DEF");
        List<String> fallbacks = RequiredOnlyPayloadGenerator.generateFallbackMinimalPayloads(
                "{\"req\":\"1\",\"defField\":\"DEF\",\"optField\":\"OPT\"}",
                List.of("req"),
                "{\"req\":\"1\"}",
                Map.of("defField", defaultedProp),
                5);
        Assertions.assertThat(fallbacks).isNotEmpty();
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generateFallbackMinimalPayloads("", List.of(), "{}", Map.of(), 5)).isEmpty();
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generateFallbackMinimalPayloads("[1,2]", List.of(), "[]", Map.of(), 5)).isEmpty();

        // Exercise JsonPayloadTarget branches
        JsonPayloadTarget rootTarget = JsonPayloadTarget.root(new ObjectSchema(), Map.of());
        Assertions.assertThat(rootTarget.valueFrom("invalid-json")).isEmpty();
        Assertions.assertThat(rootTarget.valueFrom((JsonElement) null)).isEmpty();
        Assertions.assertThat(rootTarget.displayName()).isEqualTo("root");
        JsonPayloadTarget fieldTarget = JsonPayloadTarget.field("items[*]#code", new StringSchema(), Map.of());
        Assertions.assertThat(fieldTarget.valueFrom("{\"items\":[]}")).isEmpty();
        Assertions.assertThat(fieldTarget.valueFrom("{\"items\":[123]}")).isEmpty();
        Assertions.assertThat(fieldTarget.valueFrom("{\"items\":[{\"code\":\"X\"}]}")).isPresent();

        Assertions.assertThat(RequiredOnlyPayloadGenerator.generate(null, List.of())).isNull();
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generate("   ", List.of())).isEqualTo("   ");
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generate("[{\"id\":\"1\",\"name\":\"n\"}]", List.of(), "/items", true))
                .isEqualTo("[{}]");
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generate("{\"id\":\"1\",\"name\":\"n\"}", List.of(), "/{id}", true))
                .isEqualTo("{\"name\":\"n\"}");
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generate("123", null, null, true)).isEqualTo("123");
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generate("{\"\":1,\"a\":[1,2]}", List.of("a"), "  ", true))
                .contains("\"a\":[1,2]");
        Assertions.assertThat(RequiredOnlyPayloadGenerator.generateFallbackMinimalPayloads(
                "{\"a\":1,\"b\":2,\"c\":3,\"d\":4,\"e\":5,\"f\":6}", null, "{}", null, 5))
                .isNotEmpty();
        List<String> arrayFallbacks = RequiredOnlyPayloadGenerator.generateFallbackMinimalPayloads(
                "[{\"req\":\"1\",\"optToken\":\"T1\",\"extra\":\"X\"},{\"req\":\"2\",\"optToken\":\"T2\",\"extra\":\"Y\"}]",
                List.of("req"),
                "[{\"req\":\"1\"},{\"req\":\"2\"}]",
                Map.of(),
                5);
        Assertions.assertThat(arrayFallbacks)
                .contains("[{\"req\":\"1\",\"optToken\":\"T1\"},{\"req\":\"2\",\"optToken\":\"T2\"}]");
    }

    @Test
    void shouldDropOptionalCookiesOnFallbackWhenInitialCallFails() {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/JWT/votings")
                .headers(Set.of())
                .cookies(Set.of(
                        CatsHeader.from("innlogget-part", "DELTAKER", true, null),
                        CatsHeader.from("access_token", "garbage", false, null)))
                .payload("{}")
                .reqSchema(new ObjectSchema())
                .schemaMap(Map.of())
                .allRequiredFields(List.of())
                .requestPropertyTypes(Map.of())
                .requestContentTypes(List.of("application/json"))
                .build();

        Mockito.doAnswer(inv -> {
            SimpleExecutorContext ctx = inv.getArgument(0);
            boolean hasOptionalCookie = ctx.getCookies().stream().anyMatch(c -> "access_token".equals(c.getName()));
            ctx.getResponseProcessor().accept(CatsResponse.builder().responseCode(hasOptionalCookie ? 400 : 200).build(), data);
            return null;
        }).when(simpleExecutor).execute(Mockito.any());

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(2)).execute(captor.capture());
        Assertions.assertThat(captor.getAllValues().getLast().getCookies())
                .extracting(CatsHeader::getName)
                .containsExactly("innlogget-part");
    }

    @Test
    void shouldPreserveMinPropertiesMapsAndRequiredFormOrMultipartBodies() {
        Schema<?> actionsSchema = new Schema<>().type("object").minProperties(1)
                .additionalProperties(new Schema<>().type("string"));
        ObjectSchema rootSchema = objectSchema(Map.of("Name", new StringSchema(), "Actions", actionsSchema), List.of("Name", "Actions"));
        FuzzingData mapData = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/extensions")
                .payload("{\"Name\":\"ext\",\"Actions\":{\"key\":\"val\"}}")
                .reqSchema(rootSchema)
                .schemaMap(Map.of())
                .allRequiredFields(List.of("Name", "Actions"))
                .requestPropertyTypes(Map.of("Name", new StringSchema(), "Actions", actionsSchema))
                .requestContentTypes(List.of("application/json"))
                .build();
        fuzzer.fuzz(mapData);
        Assertions.assertThat(capturedContext().getPayload()).contains("\"Actions\":{\"key\":\"val\"}");

        Mockito.reset(simpleExecutor);
        ObjectSchema formSchema = objectSchema(Map.of("client_id", new StringSchema(), "code", new StringSchema()), List.of());
        FuzzingData formData = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/oauth2/token")
                .payload("{\"client_id\":\"cid\",\"code\":\"abc\"}")
                .reqSchema(formSchema)
                .schemaMap(Map.of())
                .allRequiredFields(List.of())
                .requestPropertyTypes(Map.of("client_id", new StringSchema(), "code", new StringSchema()))
                .requestContentTypes(List.of("application/x-www-form-urlencoded"))
                .selectedRequestContentType("application/x-www-form-urlencoded")
                .isRequestBodyRequired(true)
                .build();
        fuzzer.fuzz(formData);
        Assertions.assertThat(JsonUtils.parseAsJsonElement(capturedContext().getPayload()).getAsJsonObject().size()).isGreaterThanOrEqualTo(1);

        Mockito.reset(simpleExecutor);
        ObjectSchema mpSchema = objectSchema(Map.of("file", new StringSchema()), List.of());
        FuzzingData mpData = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/rest/feed/import")
                .payload("{\"file\":\"opml\"}")
                .reqSchema(mpSchema)
                .schemaMap(Map.of())
                .allRequiredFields(List.of())
                .requestPropertyTypes(Map.of("file", new StringSchema()))
                .requestContentTypes(List.of("multipart/form-data"))
                .selectedRequestContentType("multipart/form-data")
                .isRequestBodyRequired(true)
                .build();
        fuzzer.fuzz(mpData);
        Assertions.assertThat(capturedContext().getPayload()).contains("\"file\":\"opml\"");
    }

    @Test
    void shouldPreserveMinPropertiesDeclaredInsideAllOfWhenNoRequiredFields() {
        Schema<?> minPropsBranch = new Schema<>().minProperties(2);
        Schema<?> rootSchema = new Schema<>().allOf(List.of(
                objectSchema(Map.of("a", new StringSchema(), "b", new StringSchema(), "c", new StringSchema()), List.of()),
                minPropsBranch));
        FuzzingData data = fuzzingData("{\"a\":\"1\",\"b\":\"2\",\"c\":\"3\"}", rootSchema, Map.of(), List.of());

        fuzzer.fuzz(data);

        var sent = JsonUtils.parseAsJsonElement(capturedContext().getPayload()).getAsJsonObject();
        Assertions.assertThat(sent.size()).isEqualTo(2);
    }

    @Test
    void shouldPopulateMinimalLeafInRequiredFormBodyWhenRequiredObjectHasOnlyOptionalChildren() {
        ObjectSchema history = objectSchema(Map.of("enabled", new Schema<>().type("boolean")), List.of());
        ObjectSchema features = objectSchema(Map.of("invoice_history", history), List.of());
        ObjectSchema root = objectSchema(Map.of("features", features, "default_return_url", new StringSchema()), List.of("features"));
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/v1/billing_portal/configurations")
                .payload("{\"features\":{\"invoice_history\":{\"enabled\":false}},\"default_return_url\":\"https://example.com\"}")
                .reqSchema(root)
                .schemaMap(Map.of())
                .allRequiredFields(List.of("features"))
                .requestPropertyTypes(Map.of("features", features, "default_return_url", new StringSchema()))
                .requestContentTypes(List.of("application/x-www-form-urlencoded"))
                .selectedRequestContentType("application/x-www-form-urlencoded")
                .isRequestBodyRequired(true)
                .build();

        fuzzer.fuzz(data);

        var sent = JsonUtils.parseAsJsonElement(capturedContext().getPayload()).getAsJsonObject();
        Assertions.assertThat(sent.keySet()).containsExactly("features");
        Assertions.assertThat(sent.getAsJsonObject("features").getAsJsonObject("invoice_history").get("enabled").getAsBoolean())
                .isFalse();
    }

    @Test
    void shouldPreserveNestedArrayMinPropertiesRequiredChoiceBranchesAndUniqueItems() {
        // 1. minProperties inside an array of objects (journy.io pattern)
        Schema<?> identification = new ObjectSchema().minProperties(1)
                .addProperty("email", new StringSchema()).addProperty("userId", new StringSchema());
        Schema<?> userItem = objectSchema(Map.of("identification", identification), List.of("identification"));
        Schema<?> usersArray = new ArraySchema().items(userItem);
        ObjectSchema journyRoot = objectSchema(Map.of("users", usersArray), List.of("users"));

        String journyResult = RequiredOnlyPayloadGenerator.generate(
                "{\"users\":[{\"identification\":{\"email\":\"a@b.io\",\"userId\":\"u1\"}}]}",
                List.of("users", "users#identification"),
                new RequiredOnlyPayloadGenerator.GenerationContext("/accounts/users/add", true, journyRoot,
                        Map.of(), Map.of(), true, PayloadFormat.JSON));
        var journyIdent = JsonUtils.parseAsJsonElement(journyResult).getAsJsonObject()
                .getAsJsonArray("users").get(0).getAsJsonObject().getAsJsonObject("identification");
        Assertions.assertThat(journyIdent.size()).isGreaterThanOrEqualTo(1);

        // 2. anyOf required-only branches (here.com/tracking pattern)
        Schema<?> trackingRoot = new ObjectSchema()
                .addProperty("location", new StringSchema())
                .addProperty("geofenceId", new StringSchema())
                .anyOf(List.of(new Schema<>().required(List.of("location")), new Schema<>().required(List.of("geofenceId"))));
        String trackingResult = RequiredOnlyPayloadGenerator.generate(
                "{\"location\":\"loc1\",\"geofenceId\":\"geo1\"}",
                List.of(),
                new RequiredOnlyPayloadGenerator.GenerationContext("/locations/v4", true, trackingRoot,
                        Map.of(), Map.of(), true, PayloadFormat.JSON));
        Assertions.assertThat(JsonUtils.parseAsJsonElement(trackingResult).getAsJsonObject().has("location")).isTrue();

        // 3. uniqueItems deduplication when stripping array items to {} (mist.com pattern)
        Schema<?> switchItem = new ObjectSchema().addProperty("mac", new StringSchema());
        Schema<?> switchesArray = new ArraySchema().items(switchItem).uniqueItems(true);
        ObjectSchema mistRoot = objectSchema(Map.of("switches", switchesArray), List.of("switches"));
        String mistResult = RequiredOnlyPayloadGenerator.generate(
                "{\"switches\":[{\"mac\":\"aa\"},{\"mac\":\"bb\"}]}",
                List.of("switches"),
                new RequiredOnlyPayloadGenerator.GenerationContext("/evpn_topologies", true, mistRoot,
                        Map.of(), Map.of(), true, PayloadFormat.JSON));
        var switches = JsonUtils.parseAsJsonElement(mistResult).getAsJsonObject().getAsJsonArray("switches");
        Assertions.assertThat(switches.size()).isEqualTo(1);
    }

    @Test
    void shouldPopulateEveryEmptyRequiredObjectInFormBodyAndRetainNonFirstOneOfArrayItemRequiredFields() {
        ObjectSchema history = objectSchema(Map.of("enabled", new Schema<>().type("boolean")), List.of());
        ObjectSchema features = objectSchema(Map.of("invoice_history", history), List.of("invoice_history"));
        ObjectSchema businessProfile = objectSchema(Map.of("headline", new StringSchema()), List.of());
        ObjectSchema formRoot = objectSchema(Map.of("features", features, "business_profile", businessProfile),
                List.of("features", "business_profile"));

        String formResult = RequiredOnlyPayloadGenerator.generate(
                "{\"features\":{\"invoice_history\":{\"enabled\":true}},\"business_profile\":{\"headline\":\"Acme\"}}",
                List.of("features", "features#invoice_history", "features#invoice_history#enabled", "business_profile"),
                new RequiredOnlyPayloadGenerator.GenerationContext("/v1/billing_portal/configurations", true, formRoot,
                        Map.of(), Map.of(), true, PayloadFormat.FORM));
        var formJson = JsonUtils.parseAsJsonElement(formResult).getAsJsonObject();
        Assertions.assertThat(formJson.getAsJsonObject("business_profile").get("headline").getAsString()).isEqualTo("Acme");
        Assertions.assertThat(formJson.getAsJsonObject("features").getAsJsonObject("invoice_history").get("enabled").getAsBoolean()).isTrue();

        Schema<?> returnsBranch = objectSchema(Map.of("assets", new ArraySchema().items(
                objectSchema(Map.of("assetReturns", new ArraySchema().items(new Schema<>().type("number"))), List.of("assetReturns")))),
                List.of("assets"));
        Schema<?> varianceBranch = objectSchema(Map.of("assets", new ArraySchema().items(
                objectSchema(Map.of("assetVariance", new Schema<>().type("number"), "note", new StringSchema()), List.of("assetVariance")))),
                List.of("assets"));
        Schema<?> oneOfRoot = new Schema<>().oneOf(List.of(returnsBranch, varianceBranch));

        String unionResult = RequiredOnlyPayloadGenerator.generate(
                "{\"assets\":[{\"assetVariance\":0.01,\"note\":\"a\"},{\"assetVariance\":0.0025,\"note\":\"b\"}]}",
                List.of("assets", "assets#assetReturns"),
                new RequiredOnlyPayloadGenerator.GenerationContext("/assets/volatility", true, oneOfRoot,
                        Map.of(), Map.of(), true, PayloadFormat.JSON));
        var assets = JsonUtils.parseAsJsonElement(unionResult).getAsJsonObject().getAsJsonArray("assets");
        Assertions.assertThat(assets).hasSize(2);
        Assertions.assertThat(assets.get(0).getAsJsonObject().keySet()).containsExactly("assetVariance");
        Assertions.assertThat(assets.get(1).getAsJsonObject().keySet()).containsExactly("assetVariance");
    }

    private FuzzingData fuzzingData(String payload, Schema<?> schema, Map<String, Schema> schemaMap,
                                    List<String> requiredFields) {
        return FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/path")
                .payload(payload)
                .reqSchema(schema)
                .schemaMap(schemaMap)
                .allRequiredFields(requiredFields)
                .requestPropertyTypes(Map.of())
                .requestContentTypes(List.of("application/json"))
                .build();
    }

    private ObjectSchema objectSchema(Map<String, Schema> properties, List<String> required) {
        ObjectSchema schema = new ObjectSchema();
        schema.setProperties(properties);
        schema.setRequired(required);
        return schema;
    }

    private SimpleExecutorContext capturedContext() {
        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor).execute(captor.capture());
        return captor.getValue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"outputs\":{\"brain\":{\"note\":\"n\",\"value\":\"v\",\"activated\":false}}}|{\"outputs\":{\"brain\":{\"value\":\"v\",\"activated\":false}}}",
            "{\"outputs\":{\"email\":{\"note\":\"n\",\"other\":\"o\"}}}|{\"outputs\":{\"email\":{\"note\":\"n\"}}}",
            "{\"outputs\":{\"wrap\":{\"brain\":{\"value\":\"v\",\"activated\":true}}}}|{\"outputs\":{\"wrap\":{\"brain\":{\"value\":\"v\",\"activated\":true}}}}",
            "{\"outputs\":{\"brain\":{\"empty\":{},\"value\":\"v\"}}}|{\"outputs\":{\"brain\":{\"value\":\"v\"}}}"})
    void shouldKeepTheRequiredFieldsOfTheOptionalObjectSentForAnEmptyFormObject(String payload, String expected) {
        List<String> required = List.of("outputs", "outputs#brain#value", "outputs#brain#activated", "outputs#wrap#brain#value", "outputs#wrap#brain#activated");

        for (PayloadFormat format : List.of(PayloadFormat.FORM, PayloadFormat.MULTIPART)) {
            String generated = RequiredOnlyPayloadGenerator.generate(payload, required, new RequiredOnlyPayloadGenerator.GenerationContext(
                    "/process", true, null, Map.of(), Map.of(), true, format));

            Assertions.assertThat(JsonParser.parseString(generated)).isEqualTo(JsonParser.parseString(expected));
        }
    }
}
