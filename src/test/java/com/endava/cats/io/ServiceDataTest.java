package com.endava.cats.io;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.QueryParameterSerialization;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Stream;

@QuarkusTest
class ServiceDataTest {

    @ParameterizedTest
    @CsvSource({"POST,,true", "GET,true,true", "POST,false,false", "GET,,false", ",,false"})
    void shouldUseAnExplicitBodySettingBeforeTheMethodDefault(HttpMethod method, Boolean override, boolean expected) {
        ServiceData data = ServiceData.builder().httpMethod(method).sendsRequestBody(override).build();

        Assertions.assertThat(data.hasRequestBody()).isEqualTo(expected);
        Assertions.assertThat(data.isSendsRequestBody()).isEqualTo(Boolean.TRUE.equals(override));
    }

    @Test
    void shouldTreatMissingServiceDataAsHavingNoBody() {
        Assertions.assertThat(ServiceData.hasRequestBody(null)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "email,reader@example.test,true", "email,reader@@example.test,false", "email,reader@localhost,false",
            "email,reader @example.test,false", "email,reader@example.,false", "email,reader@x.io,true", "Email,reader@localhost,false", "URI,/relative,false",
            "uri,https://example.test/items,true", "uri,/relative,false", "uri,http://[broken,false",
            "url,'https://example.test/with space',false", "byte,Y2F0cw==,true", "byte,?invalid,false",
            "byte,'Y2F0 cw==',false", "custom-format,example,true", ",example,true", "email,,true",
            "int32,2147483647,true", "int32,2147483648,false", "int32,1.5,false",
            "int64,9223372036854775807,true", "int64,9430304503045030450304503045030450304503,false",
            "float,3.14,true", "float,1e500,false", "double,1e200,true", "double,NaN,false",
            "time,12:34:56Z,true", "time,23:59:60Z,true", "url,/relative,false", "idn-email,reader@localhost,false", "time,23:59:59+02:00,true", "time,25:00:00Z,false", "time,not-a-time,false",
            "duration,PT30M,true", "duration,P1Y2M3DT4H5M6.5S,true", "duration,DKME,false", "duration,P,false", "duration,P1DT,false"
    })
    void shouldValidateRuntimeFormats(String format, String value, boolean expected) {
        Assertions.assertThat(ServiceData.isValidRuntimeFormat(format, value)).isEqualTo(expected);
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldFallbackToRequestBodySchemaWhenRequestPropertyTypesIsMissingField() {
        Schema<?> itemSchema = new Schema<>().type("object")
                .addProperty("custom_entity_id", new Schema<>().type("string").format("uuid"));
        Schema<?> rootArraySchema = new Schema<>().type("array")
                .items(new Schema<>().$ref("#/components/schemas/Item"));
        ServiceData arrayBody = ServiceData.builder()
                .httpMethod(HttpMethod.POST)
                .requestBodySchema(rootArraySchema)
                .schemaMap(Map.of("Item", itemSchema))
                .build();

        Assertions.assertThat(arrayBody.isAllowedFieldValue("custom_entity_id", "https://example.test/cats")).isFalse();
        Assertions.assertThat(arrayBody.isAllowedFieldValue("custom_entity_id", "7734f757-8eb8-4d22-b7f0-779a72f32986")).isTrue();

        Schema<?> exampleObjectSchema = new Schema<>().type("object")
                .addProperty("template_id", new Schema<>().type("string").format("uuid"));
        ServiceData exampleBody = ServiceData.builder()
                .httpMethod(HttpMethod.POST)
                .requestBodySchema(exampleObjectSchema)
                .build();

        Assertions.assertThat(exampleBody.isAllowedFieldValue("template_id", "XE")).isFalse();
        Assertions.assertThat(exampleBody.isAllowedFieldValue("template_id", "f8f77db8-b9fa-4b3c-9ee8-de3d582016b8")).isTrue();
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldConstrainMapEntriesWithTheMapValueSchemaButKeepDeclaredPropertySchemas() {
        Map<String, Schema> components = Map.of(
                "BatchJobParametersMap", new Schema<>().type("object")
                        .additionalProperties(new Schema<>().$ref("#/components/schemas/BatchParamValue")),
                "BatchParamValue", new Schema<>().type("string").maxLength(44));
        Schema<?> awsStyleMap = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/BatchJobParametersMap"),
                new Schema<>().description("job parameters")));
        Schema<?> mapWithDeclaredKey = new Schema<>().type("object")
                .addProperty("mode", new Schema<>().type("string"))
                .addProperty("code", new Schema<>().type("string"))
                .additionalProperties(new Schema<>().type("string").maxLength(2));
        ServiceData data = ServiceData.builder()
                .requestPropertyTypes(Map.of(
                        "jobParams", awsStyleMap,
                        "settings", mapWithDeclaredKey,
                        "settings#code", new Schema<>().type("string").maxLength(5)))
                .schemaMap(components)
                .build();

        Assertions.assertThat(data.isAllowedFieldValue("jobParams#key", "K".repeat(44))).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("jobParams#key", "K".repeat(45))).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("jobParams#anyOtherKey", "K".repeat(89))).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("settings#extra", "abc")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("settings#mode", "declared, not map-constrained")).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("settings#code", "abcde")).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("settings#code", "abcdef")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("unknown#key", "K".repeat(89))).isTrue();
    }

    @Test
    void shouldLookUpTheFieldSchemaOnceWhenCheckingSeveralValues() {
        AtomicInteger lookups = new AtomicInteger();
        Map<String, Schema> propertyTypes = new HashMap<>(Map.of("code", new Schema<>().type("string").maxLength(4))) {
            @Override
            public Schema get(Object key) {
                lookups.incrementAndGet();
                return super.get(key);
            }
        };
        ServiceData data = ServiceData.builder().requestPropertyTypes(propertyTypes)
                .enumValuesByField(Map.of("undeclared", Set.of("A"))).build();

        Predicate<Object> allowed = data.allowedFieldValues("code", RequestTarget.Location.BODY);

        Assertions.assertThat(Stream.of("ABCD", "ABCDE", "", 12345).map(allowed::test)).containsExactly(true, false, true, false);
        Assertions.assertThat(allowed.test(null)).isTrue();
        Assertions.assertThat(lookups).hasValue(1);
        Predicate<Object> allowedByEnum = data.allowedFieldValues("undeclared", RequestTarget.Location.BODY);
        Assertions.assertThat(allowedByEnum.test("A")).isTrue();
        Assertions.assertThat(allowedByEnum.test("B")).isFalse();
        Assertions.assertThat(allowedByEnum.test(null)).isTrue();
        Assertions.assertThat(data.allowedFieldValues(null, RequestTarget.Location.BODY).test("anything")).isTrue();
    }

    @Test
    void shouldPreferTheParameterSchemaForPathAndQueryValues() {
        ServiceData data = ServiceData.builder()
                .requestPropertyTypes(Map.of("code", new Schema<>().type("string").maxLength(4)))
                .parameterPropertyTypes(Map.of("code", new Schema<>().type("string").minLength(5)))
                .build();

        Assertions.assertThat(data.isAllowedFieldValue("code", "ABCDE")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("code", RequestTarget.Location.PATH, "ABCDE")).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("code", RequestTarget.Location.QUERY, "ABCD")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue(null, "ABCDE")).isTrue();
    }

    @Test
    void shouldRejectScalarPoolReuseWhenArrayParameterDeclaresArrayLevelEnum() {
        Schema<Object> actionSchema = new Schema<>();
        actionSchema.setType("array");
        actionSchema.setItems(new Schema<>().type("string"));
        actionSchema.setEnum(List.of(List.of("abuse"), List.of("bounce")));
        ServiceData data = ServiceData.builder()
                .parameterPropertyTypes(Map.of("action", actionSchema))
                .build();

        Predicate<Object> allowed = data.allowedFieldValues("action", RequestTarget.Location.QUERY);
        Assertions.assertThat(allowed.test("signup")).isFalse();
        Assertions.assertThat(allowed.test(null)).isTrue();
    }

    @Test
    void shouldKeepMutationAndResponseValidationMetadataSeparate() {
        ServiceData data = ServiceData.builder()
                .relativePath("/orders/{orderId}")
                .queryParams(Set.of("filter"))
                .responseValidationField("customer#name")
                .mutationTarget(RequestTarget.body("customer#name"))
                .mutationTarget(RequestTarget.path("orderId"))
                .mutationTarget(RequestTarget.query("filter"))
                .mutationTarget(RequestTarget.header("X-Test"))
                .mutationTarget(RequestTarget.requestBody())
                .build();

        Assertions.assertThat(data.getAllMutationTargets()).containsExactly(
                RequestTarget.body("customer#name"),
                RequestTarget.header("X-Test"),
                RequestTarget.path("orderId"),
                RequestTarget.query("filter"),
                RequestTarget.requestBody());
        Assertions.assertThat(data.getResponseValidationFields()).containsExactly("customer#name");
    }

    @Test
    void shouldDeduplicateExplicitTargets() {
        ServiceData data = ServiceData.builder()
                .relativePath("/orders")
                .mutationTarget(RequestTarget.body("name"))
                .mutationTarget(RequestTarget.body("name"))
                .build();

        Assertions.assertThat(data.getAllMutationTargets()).containsExactly(RequestTarget.body("name"));
    }

    @Test
    void shouldReportWhetherRequestHasDeclaredMutations() {
        Assertions.assertThat(ServiceData.builder().build().hasDeclaredMutation()).isFalse();
        Assertions.assertThat(ServiceData.builder().mutationTarget(RequestTarget.requestBody()).build()
                .hasDeclaredMutation()).isTrue();
    }

    @Test
    void shouldCreateServiceDataFromCommonFuzzingDataMetadata() {
        CatsHeader header = CatsHeader.builder().name("X-Test").value("value").build();
        QueryParameterSerialization serialization = new QueryParameterSerialization("form", false);
        FuzzingData fuzzingData = FuzzingData.builder()
                .path("/orders/{orderId}")
                .contractPath("/orders/{orderId}")
                .headers(Set.of(header))
                .payload("{\"orderId\":\"42\"}")
                .processedPayload("{\"orderId\":\"42\"}")
                .queryParams(Set.of("state"))
                .queryParameterSerializations(Map.of("state", serialization))
                .method(HttpMethod.POST)
                .requestContentTypes(List.of("application/json"))
                .pathParamsPayload("{\"orderId\":\"42\"}")
                .build();

        ServiceData data = ServiceData.from(fuzzingData).build();

        Assertions.assertThat(data.getRelativePath()).isEqualTo(fuzzingData.getPath());
        Assertions.assertThat(data.getContractPath()).isEqualTo(fuzzingData.getContractPath());
        Assertions.assertThat(data.getHeaders()).containsExactly(header);
        Assertions.assertThat(data.getPayload()).isEqualTo(fuzzingData.getPayload());
        Assertions.assertThat(data.getOriginalPayload()).isEqualTo(fuzzingData.getPayload());
        Assertions.assertThat(data.getQueryParams()).containsExactly("state");
        Assertions.assertThat(data.getQueryParameterSerializations()).containsEntry("state", serialization);
        Assertions.assertThat(data.getHttpMethod()).isEqualTo(HttpMethod.POST);
        Assertions.assertThat(data.getContentType()).isEqualTo("application/json");
        Assertions.assertThat(data.getPathParamsPayload()).isEqualTo("{\"orderId\":\"42\"}");
    }

    @Test
    void shouldExtractEnumsDiscriminatorsAndCheckFuzzedTargets() {
        Schema<String> statusSchema = new Schema<>();
        statusSchema.setEnum(List.of("ACTIVE", "PENDING"));
        Schema<String> constEnumSchema = new Schema<>();
        constEnumSchema.setEnum(List.of("FIXED"));
        Schema<Object> discSchema = new Schema<>();
        discSchema.setDiscriminator(new Discriminator().propertyName("petType"));

        FuzzingData fuzzingData = FuzzingData.builder()
                .path("/pets")
                .contractPath("/pets")
                .method(HttpMethod.POST)
                .requestContentTypes(List.of("application/xml"))
                .reqSchema(discSchema)
                .requestPropertyTypes(Map.of("status", statusSchema, "kind", constEnumSchema))
                .schemaMap(Map.of("Pet", discSchema))
                .build();

        ServiceData data = ServiceData.from(fuzzingData)
                .mutationTarget(RequestTarget.body("status"))
                .mutationTarget(RequestTarget.header("X-Api-Key"))
                .build();

        Assertions.assertThat(data.isAllowedEnumValue("status", "ACTIVE")).isTrue();
        Assertions.assertThat(data.isAllowedEnumValue("status", "UNKNOWN")).isFalse();
        Assertions.assertThat(data.isAllowedEnumValue("other", "ANY")).isTrue();
        Assertions.assertThat(data.isAllowedEnumValue("status", null)).isTrue();
        Assertions.assertThat(data.isDiscriminatorOrConstantField("kind", "kind")).isTrue();
        Assertions.assertThat(data.isDiscriminatorOrConstantField("nested#petType", "petType")).isTrue();
        Assertions.assertThat(data.isDiscriminatorOrConstantField("petType", null)).isTrue();
        Assertions.assertThat(data.isDiscriminatorOrConstantField("status", "status")).isFalse();
        Assertions.assertThat(data.getPayloadFormat()).isEqualTo(PayloadFormat.XML);
        Assertions.assertThat(data.isFuzzedField("status", RequestTarget.Location.BODY)).isTrue();
        Assertions.assertThat(data.isFuzzedField("status", RequestTarget.Location.QUERY)).isFalse();
        Assertions.assertThat(data.isFuzzedHeader("x-api-key")).isTrue();
        Assertions.assertThat(data.isFuzzedHeader("Authorization")).isFalse();
    }

    @Test
    void shouldEnforcePrimitiveSchemaTypesInIsAllowedFieldValue() {
        Schema<Object> intSchema = new Schema<>().type("integer").format("int64");
        Schema<Object> numSchema = new Schema<>().type("number");
        Schema<Object> boolSchema = new Schema<>().type("boolean");
        Schema<Object> strSchema = new Schema<>().type("string");
        Schema<Object> unionIntBool = new Schema<>();
        unionIntBool.setTypes(Set.of("integer", "boolean"));

        ServiceData data = ServiceData.builder()
                .relativePath("/permissions/{id}")
                .contractPath("/permissions/{id}")
                .httpMethod(HttpMethod.DELETE)
                .requestPropertyTypes(Map.of(
                        "notificationId", intSchema,
                        "rate", numSchema,
                        "active", boolSchema,
                        "label", strSchema,
                        "flagOrCode", unionIntBool))
                .parameterPropertyTypes(Map.of("id", intSchema))
                .build();

        Assertions.assertThat(data.isAllowedFieldValue("notificationId", RequestTarget.Location.BODY, 42L)).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("notificationId", RequestTarget.Location.BODY, "42")).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("notificationId", RequestTarget.Location.BODY, "media")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("notificationId", RequestTarget.Location.BODY, 12.5)).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("notificationId", RequestTarget.Location.BODY, "12.5")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("notificationId", RequestTarget.Location.BODY, true)).isFalse();

        Assertions.assertThat(data.isAllowedFieldValue("rate", RequestTarget.Location.BODY, 12.5)).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("rate", RequestTarget.Location.BODY, "12.5")).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("rate", RequestTarget.Location.BODY, "media")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("rate", RequestTarget.Location.BODY, Double.NaN)).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("rate", RequestTarget.Location.BODY, Double.POSITIVE_INFINITY)).isFalse();

        Assertions.assertThat(data.isAllowedFieldValue("active", RequestTarget.Location.BODY, true)).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("active", RequestTarget.Location.BODY, "false")).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("active", RequestTarget.Location.BODY, "media")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("active", RequestTarget.Location.BODY, 1)).isFalse();

        Assertions.assertThat(data.isAllowedFieldValue("label", RequestTarget.Location.BODY, "media")).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("label", RequestTarget.Location.BODY, 42)).isTrue();

        Assertions.assertThat(data.isAllowedFieldValue("flagOrCode", RequestTarget.Location.BODY, true)).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("flagOrCode", RequestTarget.Location.BODY, 7)).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("flagOrCode", RequestTarget.Location.BODY, "media")).isFalse();

        Assertions.assertThat(data.isAllowedFieldValue("id", RequestTarget.Location.PATH, "media")).isFalse();
        Assertions.assertThat(data.isAllowedFieldValue("id", RequestTarget.Location.PATH, "99")).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "bounded, 25, true", "bounded, 500, true", "bounded, 100.0, true", "bounded, 24, false", "bounded, 501, false", "bounded, ' 20 ', false",
            "exclusive30, 1, false", "exclusive30, 1.01, true", "exclusive30, 9.99, true", "exclusive30, 10, false",
            "exclusive31, 1, false", "exclusive31, 2, true", "exclusive31, 10, false",
            "text, 5, true",
            "step, 15, true", "step, 15.0, true", "step, 7, false", "step, 1e10000000, false", "step, 1e3, true", "decimalStep, 0.3, true", "decimalStep, 0.35, false"
    })
    void shouldOnlyAllowReusedNumbersWithinTheDeclaredBounds(String field, String candidate, boolean expected) {
        Schema<Object> bounded = new Schema<>().type("integer").minimum(BigDecimal.valueOf(25)).maximum(BigDecimal.valueOf(500));
        Schema<Object> exclusive30 = new Schema<>().type("number").minimum(BigDecimal.ONE).exclusiveMinimum(true).maximum(BigDecimal.TEN).exclusiveMaximum(true);
        Schema<Object> exclusive31 = new Schema<>().type("number");
        exclusive31.setExclusiveMinimumValue(BigDecimal.ONE);
        exclusive31.setExclusiveMaximumValue(BigDecimal.TEN);
        ServiceData data = ServiceData.builder().relativePath("/items").contractPath("/items").httpMethod(HttpMethod.GET)
                .requestPropertyTypes(Map.of("bounded", bounded, "exclusive30", exclusive30, "exclusive31", exclusive31,
                        "step", new Schema<>().type("integer").multipleOf(BigDecimal.valueOf(5)),
                        "decimalStep", new Schema<>().type("number").multipleOf(new BigDecimal("0.1")),
                        "text", new Schema<>().type("string").minimum(BigDecimal.TEN)))
                .build();

        Assertions.assertThat(data.isAllowedFieldValue(field, candidate)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "'^cus_', cus_123, true", "'^cus_', acct_123, false", "'^(sub_)', sub_1, true", "'_eu$', shop_eu, true", "'_eu$', shop_us, false",
            "'^cus_[0-9]+$', cus_123, true", "'^cus_[0-9]+$', cus_123x, false", "'[A-Z]{3}', ABC, true", "'[A-Z]{3}', ABCD, false",
            "'/^ord_[0-9]+$/i', ORD_1, true", "'/^ord_[0-9]+$/', ORD_1, false", "'/^ord_/g', ord_1, true",
            "'\\^a', ^ab, false", "'a\\$', ba$, false", "'^[a-z', anything, true"
    })
    void shouldMatchReusedValuesLikeTheAnchorsOfThePatternRequire(String pattern, String candidate, boolean expected) {
        ServiceData data = ServiceData.builder().relativePath("/items").contractPath("/items").httpMethod(HttpMethod.GET)
                .requestPropertyTypes(Map.of("id", new Schema<>().type("string").pattern(pattern))).build();

        Assertions.assertThat(data.isAllowedFieldValue("id", candidate)).isEqualTo(expected);
    }

    @Test
    void shouldCountCharactersOfReusedValuesAsCodePoints() {
        ServiceData data = ServiceData.builder().relativePath("/items").contractPath("/items").httpMethod(HttpMethod.GET)
                .requestPropertyTypes(Map.of("name", new Schema<>().type("string").minLength(2).maxLength(2))).build();

        Assertions.assertThat(data.isAllowedFieldValue("name", "\uD83D\uDE00\uD83D\uDE00")).isTrue();
        Assertions.assertThat(data.isAllowedFieldValue("name", "\uD83D\uDE00")).isFalse();
    }
}
