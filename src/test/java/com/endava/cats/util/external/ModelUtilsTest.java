package com.endava.cats.util.external;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.callbacks.Callback;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.MapSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
@SuppressWarnings({"rawtypes", "unchecked"})
class ModelUtilsTest {

    @Test
    void shouldResolveSimpleRefsAndHandleNullOrUnsupportedPrefixes() {
        Assertions.assertThat(ModelUtils.getSimpleRef(null)).isNull();
        Assertions.assertThat(ModelUtils.getSimpleRef("external.yaml#/foo")).isNull();
        Assertions.assertThat(ModelUtils.getSimpleRef("#/components/schemas/My~1Model~0Name")).isEqualTo("My/Model~Name");
        Assertions.assertThat(ModelUtils.getSimpleRef("#/definitions/Order%20Item")).isEqualTo("Order Item");
    }

    @Test
    void shouldClassifyObjectComposedAndCompositionPredicates() {
        Assertions.assertThat(ModelUtils.isObjectSchema(null)).isFalse();
        Assertions.assertThat(ModelUtils.isObjectSchema(new ObjectSchema())).isTrue();
        Assertions.assertThat(ModelUtils.isObjectSchema(new Schema<>().type("object"))).isTrue();
        Assertions.assertThat(ModelUtils.isObjectSchema(new Schema<>().addProperty("a", new StringSchema()))).isTrue();
        Assertions.assertThat(ModelUtils.isObjectSchema(new Schema<>().type("object").additionalProperties(true))).isFalse();

        Assertions.assertThat(ModelUtils.isComposedSchema(null)).isFalse();
        Assertions.assertThat(ModelUtils.isComposedSchema(new ComposedSchema())).isTrue();
        Assertions.assertThat(ModelUtils.isComposedSchema(new Schema<>().oneOf(List.of(new StringSchema())))).isTrue();
        Assertions.assertThat(ModelUtils.isComposedSchema(new Schema<>().anyOf(List.of(new StringSchema())))).isTrue();
        Assertions.assertThat(ModelUtils.isComposedSchema(new Schema<>().allOf(List.of(new StringSchema())))).isTrue();
        Assertions.assertThat(ModelUtils.isComposedSchema(new StringSchema())).isFalse();

        Schema<?> allOfOnly = new Schema<>().allOf(List.of(new StringSchema()));
        Schema<?> allOfWithProps = new Schema<>().allOf(List.of(new StringSchema())).addProperty("x", new StringSchema());
        Schema<?> oneOfOnly = new Schema<>().oneOf(List.of(new StringSchema()));
        Schema<?> anyOfOnly = new Schema<>().anyOf(List.of(new StringSchema()));
        Assertions.assertThat(ModelUtils.isAllOf(allOfOnly)).isTrue();
        Assertions.assertThat(ModelUtils.isAllOf(allOfWithProps)).isFalse();
        Assertions.assertThat(ModelUtils.isAllOfWithProperties(allOfWithProps)).isTrue();
        Assertions.assertThat(ModelUtils.isAllOfWithProperties(allOfOnly)).isFalse();
        Assertions.assertThat(ModelUtils.isOneOf(null)).isFalse();
        Assertions.assertThat(ModelUtils.isOneOf(oneOfOnly)).isTrue();
        Assertions.assertThat(ModelUtils.isOneOf(allOfOnly)).isFalse();
        Assertions.assertThat(ModelUtils.isAnyOf(null)).isFalse();
        Assertions.assertThat(ModelUtils.isAnyOf(anyOfOnly)).isTrue();
        Assertions.assertThat(ModelUtils.isAnyOf(oneOfOnly)).isFalse();
    }

    @Test
    void shouldClassifyMapAndAdditionalPropertiesSchemas() {
        Assertions.assertThat(ModelUtils.isMapSchema(null)).isFalse();
        Assertions.assertThat(ModelUtils.isMapSchema(new MapSchema())).isTrue();
        Assertions.assertThat(ModelUtils.isMapSchema(new Schema<>().additionalProperties(false))).isFalse();
        Schema<?> falseBoolSchema = new Schema<>();
        falseBoolSchema.setBooleanSchemaValue(false);
        Assertions.assertThat(ModelUtils.isMapSchema(new Schema<>().additionalProperties(falseBoolSchema))).isFalse();
        Assertions.assertThat(ModelUtils.isMapSchema(new Schema<>().additionalProperties(true))).isTrue();
        Assertions.assertThat(ModelUtils.isMapSchema(new Schema<>().additionalProperties(new StringSchema()))).isTrue();

        JsonSchema jsonMapBool = new JsonSchema();
        jsonMapBool.setAdditionalProperties(true);
        JsonSchema jsonMapSchema = new JsonSchema();
        jsonMapSchema.setAdditionalProperties(new StringSchema());
        JsonSchema jsonNonMap = new JsonSchema();
        Assertions.assertThat(ModelUtils.isMapSchema(jsonMapBool)).isTrue();
        Assertions.assertThat(ModelUtils.isMapSchema(jsonMapSchema)).isTrue();
        Assertions.assertThat(ModelUtils.isMapSchema(jsonNonMap)).isFalse();

        Assertions.assertThat(ModelUtils.getAdditionalProperties(new Schema<>().additionalProperties(new StringSchema())))
                .isInstanceOf(StringSchema.class);
        Assertions.assertThat(ModelUtils.getAdditionalProperties(new Schema<>())).isNull();
        Assertions.assertThat(ModelUtils.getAdditionalProperties(new Schema<>().additionalProperties(true))).isNotNull();
        Assertions.assertThat(ModelUtils.getAdditionalProperties(new Schema<>().additionalProperties(false))).isNull();
    }

    @Test
    void shouldClassifyArrayEnumAndSchemaTypePredicates() {
        Assertions.assertThat(ModelUtils.isArraySchema(null)).isFalse();
        Assertions.assertThat(ModelUtils.isArraySchema(new ArraySchema())).isTrue();
        Assertions.assertThat(ModelUtils.isArraySchema(new Schema<>().type("array"))).isTrue();
        Assertions.assertThat(ModelUtils.isArraySchema(new StringSchema())).isFalse();

        Assertions.assertThat(ModelUtils.getSchemaItems(new StringSchema())).isNull();
        ArraySchema missingItems30 = new ArraySchema();
        missingItems30.setName("tags");
        Assertions.assertThat(ModelUtils.getSchemaItems(missingItems30)).isInstanceOf(StringSchema.class);
        JsonSchema missingItems31 = new JsonSchema();
        missingItems31.setTypes(Set.of("array"));
        Assertions.assertThat(ModelUtils.getSchemaItems(missingItems31)).isNotNull();

        Schema<String> enumSchema = new StringSchema();
        enumSchema.setEnum(List.of("A", "B"));
        Assertions.assertThat(ModelUtils.isEnumSchema(enumSchema)).isTrue();
        Assertions.assertThat(ModelUtils.isEnumSchema(new StringSchema())).isFalse();
        Schema<String> emptyEnum = new StringSchema();
        emptyEnum.setEnum(List.of());
        Assertions.assertThat(ModelUtils.isEnumSchema(emptyEnum)).isFalse();

        Assertions.assertThat(ModelUtils.getType(null)).isNull();
        JsonSchema typed31 = new JsonSchema();
        typed31.setTypes(Set.of("string"));
        Assertions.assertThat(ModelUtils.getType(typed31)).isEqualTo("string");
        Assertions.assertThat(ModelUtils.getType(new JsonSchema())).isNull();
        Assertions.assertThat(ModelUtils.getType(new StringSchema())).isEqualTo("string");
    }

    @Test
    void shouldResolveReferencedComponentsAndFallbackWhenMissing() {
        RequestBody body = new RequestBody().description("real body");
        ApiResponse response = new ApiResponse().description("real resp");
        Parameter param = new Parameter().name("realParam");
        Callback callback = new Callback();
        Header header = new Header().description("real header");

        OpenAPI api = new OpenAPI().components(new Components()
                .requestBodies(Map.of("BodyRef", body))
                .responses(Map.of("RespRef", response))
                .parameters(Map.of("ParamRef", param))
                .callbacks(Map.of("CbRef", callback))
                .headers(Map.of("HdrRef", header)));

        Assertions.assertThat(ModelUtils.getReferencedRequestBody(api, new RequestBody().$ref("#/components/requestBodies/BodyRef")))
                .isSameAs(body);
        RequestBody unresolvedBody = new RequestBody().$ref("#/components/requestBodies/Missing");
        Assertions.assertThat(ModelUtils.getReferencedRequestBody(api, unresolvedBody)).isSameAs(unresolvedBody);
        Assertions.assertThat(ModelUtils.getRequestBody(api, null)).isNull();
        Assertions.assertThat(ModelUtils.getRequestBody(null, "BodyRef")).isNull();

        Assertions.assertThat(ModelUtils.getReferencedApiResponse(api, new ApiResponse().$ref("#/components/responses/RespRef")))
                .isSameAs(response);
        ApiResponse unresolvedResp = new ApiResponse().$ref("#/components/responses/Missing");
        Assertions.assertThat(ModelUtils.getReferencedApiResponse(api, unresolvedResp)).isSameAs(unresolvedResp);
        Assertions.assertThat(ModelUtils.getApiResponse(null, "RespRef")).isNull();

        Assertions.assertThat(ModelUtils.getReferencedParameter(api, new Parameter().$ref("#/components/parameters/ParamRef")))
                .isSameAs(param);
        Parameter unresolvedParam = new Parameter().$ref("#/components/parameters/Missing");
        Assertions.assertThat(ModelUtils.getReferencedParameter(api, unresolvedParam)).isSameAs(unresolvedParam);
        Assertions.assertThat(ModelUtils.getParameter(null, "ParamRef")).isNull();

        Assertions.assertThat(ModelUtils.getReferencedCallback(api, new Callback().$ref("#/components/callbacks/CbRef")))
                .isSameAs(callback);
        Callback unresolvedCb = new Callback().$ref("#/components/callbacks/Missing");
        Assertions.assertThat(ModelUtils.getReferencedCallback(api, unresolvedCb)).isSameAs(unresolvedCb);
        Assertions.assertThat(ModelUtils.getCallback(null, "CbRef")).isNull();

        Assertions.assertThat(ModelUtils.getReferencedHeader(api, new Header().$ref("#/components/headers/HdrRef")))
                .isSameAs(header);
        Header unresolvedHeader = new Header().$ref("#/components/headers/Missing");
        Assertions.assertThat(ModelUtils.getReferencedHeader(api, unresolvedHeader)).isSameAs(unresolvedHeader);
        Assertions.assertThat(ModelUtils.getHeader(null, "HdrRef")).isNull();
    }

    @Test
    void shouldDetectExtensionParentAndChildrenMapAndUnusedSchemasAcrossFullSpec() {
        Assertions.assertThat(ModelUtils.isExtensionParent(null)).isFalse();
        Assertions.assertThat(ModelUtils.isExtensionParent(new Schema<>())).isFalse();
        Schema<?> extBool = new Schema<>();
        extBool.addExtension("x-parent", true);
        Schema<?> extStr = new Schema<>();
        extStr.addExtension("x-parent", "yes");
        Schema<?> extEmptyStr = new Schema<>();
        extEmptyStr.addExtension("x-parent", "");
        Schema<?> extNum = new Schema<>();
        extNum.addExtension("x-parent", 123);
        Schema<?> extNull = new Schema<>();
        extNull.addExtension("x-parent", null);
        Assertions.assertThat(ModelUtils.isExtensionParent(extBool)).isTrue();
        Assertions.assertThat(ModelUtils.isExtensionParent(extStr)).isTrue();
        Assertions.assertThat(ModelUtils.isExtensionParent(extEmptyStr)).isFalse();
        Assertions.assertThat(ModelUtils.isExtensionParent(extNum)).isFalse();
        Assertions.assertThat(ModelUtils.isExtensionParent(extNull)).isFalse();

        Schema<?> animal = new Schema<>().type("object")
                .discriminator(new Discriminator().propertyName("kind"))
                .addProperty("kind", new StringSchema());
        Schema<?> petBase = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/Animal")));
        Schema<?> dog = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/PetBase"),
                new Schema<>().type("object").addProperty("breed", new StringSchema())));
        Schema<?> ambiguous = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/Animal"),
                new Schema<>().$ref("#/components/schemas/PetBase")));
        Schema<?> missingParent = new Schema<>().anyOf(List.of(new Schema<>().$ref("#/components/schemas/Ghost")));
        Schema<?> cyclicParent = new Schema<>();
        cyclicParent.setOneOf(List.of(new Schema<>().$ref("#/components/schemas/CyclicParent")));

        Schema<?> arrayHolder = new ArraySchema().items(new Schema<>().$ref("#/components/schemas/UsedInArray"));
        Schema<?> mapHolder = new MapSchema().additionalProperties(new Schema<>().$ref("#/components/schemas/UsedInMap"));
        Schema<?> notHolder = new Schema<>().not(new Schema<>().$ref("#/components/schemas/UsedInNot"));
        Schema<?> composedHolder = new Schema<>()
                .oneOf(List.of(new Schema<>().$ref("#/components/schemas/UsedInOneOf")))
                .anyOf(List.of(new Schema<>().$ref("#/components/schemas/UsedInAnyOf")))
                .allOf(List.of(new Schema<>().$ref("#/components/schemas/UsedInAllOf")));
        Schema<?> container = new Schema<>()
                .addProperty("arr", arrayHolder)
                .addProperty("map", mapHolder)
                .addProperty("neg", notHolder)
                .addProperty("comp", composedHolder)
                .addProperty("animal", new Schema<>().$ref("#/components/schemas/Animal"))
                .addProperty("self", new Schema<>().$ref("#/components/schemas/Container"));

        Map<String, Schema> schemas = new LinkedHashMap<>();
        schemas.put("Animal", animal);
        schemas.put("PetBase", petBase);
        schemas.put("Dog", dog);
        schemas.put("Ambiguous", ambiguous);
        schemas.put("MissingParent", missingParent);
        schemas.put("CyclicParent", cyclicParent);
        schemas.put("Container", container);
        schemas.put("UsedInArray", new StringSchema());
        schemas.put("UsedInMap", new StringSchema());
        schemas.put("UsedInNot", new StringSchema());
        schemas.put("UsedInOneOf", new StringSchema());
        schemas.put("UsedInAnyOf", new StringSchema());
        schemas.put("UsedInAllOf", new StringSchema());
        schemas.put("UsedInParam", new StringSchema());
        schemas.put("UsedInHeader", new StringSchema());
        schemas.put("UsedInCallback", new StringSchema());
        schemas.put("UnusedSchema", new StringSchema());

        Callback cb = new Callback();
        cb.addPathItem("{$request.body#/cb}", new PathItem().post(new Operation()
                .requestBody(new RequestBody().content(new Content()
                        .addMediaType("application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/UsedInCallback")))))));

        Operation postOp = new Operation()
                .parameters(List.of(
                        new Parameter().name("q").schema(new Schema<>().$ref("#/components/schemas/UsedInParam"))
                                .content(new Content().addMediaType("text/plain", new MediaType().schema(new StringSchema())))))
                .requestBody(new RequestBody().content(new Content()
                        .addMediaType("application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/Container")))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()
                        .headers(Map.of("X-Ref", new Header().schema(new Schema<>().$ref("#/components/schemas/UsedInHeader"))
                                .content(new Content().addMediaType("text/plain", new MediaType().schema(new StringSchema())))))))
                .callbacks(Map.of("onEvent", cb));

        OpenAPI api = new OpenAPI()
                .components(new Components().schemas(schemas))
                .paths(new Paths().addPathItem("/pets", new PathItem().post(postOp)));

        Map<String, List<String>> children = ModelUtils.getChildrenMap(api);
        Assertions.assertThat(children.get("Animal")).contains("PetBase");
        Assertions.assertThat(children.get("PetBase")).contains("Dog");
        Assertions.assertThat(ModelUtils.getParentName(ambiguous, schemas)).isNull();
        Assertions.assertThat(ModelUtils.getInterfaces(new StringSchema())).isEmpty();

        List<String> unused = ModelUtils.getUnusedSchemas(api);
        Assertions.assertThat(unused).contains("UnusedSchema")
                .doesNotContain("Container", "Animal", "PetBase", "UsedInArray", "UsedInMap", "UsedInNot",
                        "UsedInOneOf", "UsedInAnyOf", "UsedInAllOf", "UsedInParam", "UsedInHeader", "UsedInCallback");
        Assertions.assertThat(ModelUtils.getUnusedSchemas(null)).isEmpty();
        Assertions.assertThat(ModelUtils.getSchemas(null)).isEmpty();
    }
}
