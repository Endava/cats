package com.endava.cats.factory;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.fields.RequiredOnlyPayloadGenerator;
import com.endava.cats.generator.format.api.ValidDataFormat;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.CatsField;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.NoMediaType;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.model.QueryParameterSerialization;
import com.endava.cats.openapi.OpenAPIModelGeneratorV2;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.parser.OpenAPIParser;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.parser.core.models.ParseOptions;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Properties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

@QuarkusTest
class FuzzingDataFactoryTest {
    @Inject
    CatsGlobalContext catsGlobalContext;
    @Inject
    ValidDataFormat validDataFormat;
    private FilesArguments filesArguments;
    private ProcessingArguments processingArguments;
    private FilterArguments filterArguments;
    private FuzzingDataFactory fuzzingDataFactory;

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(0);
        filesArguments = Mockito.mock(FilesArguments.class);
        processingArguments = Mockito.mock(ProcessingArguments.class);
        filterArguments = Mockito.mock(FilterArguments.class);
        Mockito.when(processingArguments.getUseExamples()).thenReturn(true);
        Mockito.when(processingArguments.getLimitXxxOfCombinations()).thenReturn(10);
        Mockito.when(processingArguments.getContentType()).thenReturn(List.of(JsonUtils.JSON_WILDCARD, "application/x-www-form-urlencoded"));
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(true, true, false, true));
        fuzzingDataFactory = new FuzzingDataFactory(filesArguments, processingArguments, catsGlobalContext, validDataFormat, filterArguments);
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(4);
        catsGlobalContext.getRecordedErrors().clear();
    }


    private static void assertPropertiesExistInRequestPropertyTypes(FuzzingData firstData) {
        Set<CatsField> allFieldsAsCatsFields = firstData.getAllFieldsAsCatsFields();
        Assertions.assertThat(allFieldsAsCatsFields).hasSizeLessThanOrEqualTo(firstData.getRequestPropertyTypes().size());
        Assertions.assertThat(firstData.getRequestPropertyTypes().keySet()).containsAll(allFieldsAsCatsFields.stream().map(CatsField::getName).toList());
    }

    @Test
    void shouldHandleArraySchemasWithEmptyOrMissingItems() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/issue165", "src/test/resources/issue165.yml");

        Assertions.assertThat(dataList).hasSize(1);
        Assertions.assertThat(dataList.getFirst().getPayload()).contains("QueryRestarted", "MissingItems");
        Assertions.assertThat(dataList.getFirst().getResponses()).containsEntry("200", List.of(FuzzingData.UNDESCRIBED_BODY));
    }

    @Test
    void shouldNotMutateRootArraySchemaWithMissingItems() throws Exception {
        OpenAPIParser openAPIV3Parser = new OpenAPIParser();
        OpenAPI openAPI = openAPIV3Parser.readContents(Files.readString(Paths.get("src/test/resources/issue165.yml")), null, new ParseOptions()).getOpenAPI();
        PathItem pathItem = openAPI.getPaths().get("/issue165-root");
        Schema<?> rootSchema = pathItem.getPost().getRequestBody().getContent().get("application/json").getSchema();

        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().putAll(OpenApiUtils.getSchemas(openAPI, List.of("application\\/.*\\+?json")));
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.setOpenAPI(openAPI);
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);

        fuzzingDataFactory.fromPathItem("/issue165-root", pathItem, openAPI);

        Assertions.assertThat(rootSchema.getItems()).isNull();
    }

    @Test
    void shouldFilterOutXxxExamples() throws Exception {
        Mockito.when(processingArguments.getLimitXxxOfCombinations()).thenReturn(20);
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(false, false, false, false));

        List<FuzzingData> dataList = setupFuzzingData("/api/v2/meta/tables/{tableId}/columns", "src/test/resources/nocodb.yaml");

        Assertions.assertThat(dataList).hasSize(20);
        FuzzingData firstData = dataList.get(1);
        Assertions.assertThat(firstData.getPayload()).contains("cop", "created_at", "uidt", "dtxp", "column_name", "column_order");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldGenerateMultiplePayloadsWhenRootOneOfAndDiscriminatorAndAllOfAndMappings() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/variant", "src/test/resources/issue_69.yml");
        Assertions.assertThat(data).hasSize(3);

        FuzzingData firstData = data.get(2);
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldAddDefaultContentTypeForResponses() throws Exception {
        Mockito.doCallRealMethod().when(processingArguments).getDefaultContentType();
        List<FuzzingData> data = setupFuzzingData("/parents", "src/test/resources/issue127.json");

        Assertions.assertThat(data).hasSizeGreaterThanOrEqualTo(2);
        Optional<FuzzingData> getRequest = data.stream().filter(fuzzingData -> fuzzingData.getMethod() == HttpMethod.GET).findFirst();
        Assertions.assertThat(getRequest).isPresent();
        Assertions.assertThat(getRequest.get().getResponseContentTypes().values()).containsOnly(List.of("application/json"));

        FuzzingData firstData = data.getFirst();
        boolean childrenArray = JsonUtils.isArray(firstData.getPayload(), "$.children");
        boolean grandchildrenArray = JsonUtils.isArray(firstData.getPayload(), "$.children[0].grandchildren");
        boolean grandGrandChildrenArray = JsonUtils.isArray(firstData.getPayload(), "$.children[0].grandchildren[0].grandgrandchildren");

        Assertions.assertThat(childrenArray).isTrue();
        Assertions.assertThat(grandchildrenArray).isTrue();
        Assertions.assertThat(grandGrandChildrenArray).isTrue();

        assertPropertiesExistInRequestPropertyTypes(firstData);

    }

    @Test
    void shouldResolveResponseBodyWhenRefInRef() throws Exception {
        Mockito.doCallRealMethod().when(processingArguments).getDefaultContentType();
        List<FuzzingData> data = setupFuzzingData("/api/v1/auditevents", "src/test/resources/1password.yaml");

        Assertions.assertThat(data).hasSizeGreaterThanOrEqualTo(2);
        FuzzingData firstData = data.getFirst();
        Assertions.assertThat(firstData.getPayload()).contains("cursor");
        Assertions.assertThat(data.get(1).getPayload()).contains("end_time", "limit", "start_time");

        Assertions.assertThat(firstData.getResponseContentTypes().values()).containsOnly(List.of("application/json"));
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void givenAContract_whenParsingThePathItemDetailsForPost_thenCorrectFuzzingDataAreBeingReturned() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore.yml");

        Assertions.assertThat(data).hasSizeGreaterThanOrEqualTo(2);
        FuzzingData firstData = data.getFirst();
        Assertions.assertThat(firstData.getPayload()).contains("Husky");
        Assertions.assertThat(data.get(1).getPayload()).contains("Labrador");
        Assertions.assertThat(firstData.getAllFieldsAsCatsFields()).hasSizeLessThanOrEqualTo(data.getFirst().getRequestPropertyTypes().size());

        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldIgnoreOneOfAnyOfWhenAdditionalSchemaIsNull() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/path1", "src/test/resources/oneOf_with_null_additional.yml");
        Assertions.assertThat(data).hasSize(1);
        FuzzingData firstData = data.getFirst();
        Assertions.assertThat(firstData.getPayload()).contains("dateFrom", "age");
        Assertions.assertThat(firstData.getAllFieldsAsCatsFields()).hasSizeLessThanOrEqualTo(data.getFirst().getRequestPropertyTypes().size());

        assertPropertiesExistInRequestPropertyTypes(firstData);
    }


    @Test
    void shouldNotGenerateRequestBodyWhenPostButSchemaEmpty() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore_empty_body.json");
        Assertions.assertThat(data).hasSize(1);
        Assertions.assertThat(data.getFirst().getMethod()).isEqualTo(HttpMethod.GET);
        Assertions.assertThat(data.getFirst().getPayload()).contains("limit");
        Assertions.assertThat(data.getFirst().getAllFieldsAsCatsFields()).hasSizeLessThanOrEqualTo(data.getFirst().getRequestPropertyTypes().size());
    }

    @Test
    void shouldResolveCrossPathExamples() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/v2/apps/{app_id}/deployments/{deployment_id}", "src/test/resources/digitalocean.yaml");

        Object example = catsGlobalContext.getObjectFromPathsReference("#/paths/~1v2~1apps~1%7Bapp_id%7D~1deployments/post/responses/200/content/application~1json/examples/deployment");
        Assertions.assertThat(example).isInstanceOf(Example.class);
        Assertions.assertThat(data).hasSize(1);
        Assertions.assertThat(data.getFirst().getPayload()).contains("deployment_id", "app_id");
        Assertions.assertThat(example).asString().contains("deployment");

        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
    }

    @Test
    void shouldLoadExamples() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore.yml");
        Assertions.assertThat(data.getFirst().getExamples()).hasSize(2);
        Assertions.assertThat(data.getFirst().getExamples())
                .anyMatch(example -> Objects.toString(example).contains("dog-example"))
                .anyMatch(example -> Objects.toString(example).contains("dog-no-ref"));

        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
    }

    @Test
    void shouldResolveExampleCrossSchemas() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pet-types-rec", "src/test/resources/petstore-examples.yml");
        Assertions.assertThat(data).hasSize(2);

        FuzzingData firstData = data.getFirst();
        Assertions.assertThat(firstData.getPayload()).contains("9999CATS", "\"previousOwner\":{}").doesNotContain("prev owner");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldUseExamplesWhenResponseBodyFlagEnabled() throws Exception {
        Mockito.when(processingArguments.getUseExamples()).thenReturn(false);
        Mockito.when(processingArguments.isUseResponseBodyExamples()).thenReturn(true);
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(true, false, false, false));
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> data = setupFuzzingData("/pets-batch", "src/test/resources/petstore-examples.yml");
        Assertions.assertThat(data).hasSize(2);

        FuzzingData firstData = data.getFirst();
        Assertions.assertThat(firstData.getResponses().get("200")).hasSize(1);
        String firstResponse = firstData.getResponses().get("200").getFirst();
        Assertions.assertThat(firstResponse).contains("oneExampleField", "secondExampleField", "exampleValue", "anotherValue");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldKeepDocumentedResponseBodiesWithoutGeneratingSamples() {
        Mockito.when(processingArguments.isUseResponseBodyExamples()).thenReturn(true);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");
        Schema<?> withDiscriminator = new Schema<>().type("object").addProperty("kind", new Schema<>().type("string"));
        withDiscriminator.setDiscriminator(new Discriminator().propertyName("kind"));
        ApiResponses responses = new ApiResponses()
                .addApiResponse("200", jsonResponse(new MediaType().schema(withDiscriminator)))
                .addApiResponse("201", jsonResponse(new MediaType().example(Map.of("id", 1))))
                .addApiResponse("202", new ApiResponse().$ref("#/components/responses/Missing"))
                .addApiResponse("204", new ApiResponse());
        PathItem pathItem = new PathItem().get(new Operation().operationId("getThing").responses(responses));
        OpenAPI openAPI = new OpenAPI().path("/things", pathItem);
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.clearDiscriminators();
        catsGlobalContext.setOpenAPI(openAPI);

        List<FuzzingData> data = fuzzingDataFactory.fromPathItem("/things", pathItem, openAPI);

        Assertions.assertThat(data.getFirst().getResponses()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "200", List.of(FuzzingData.UNDESCRIBED_BODY), "201", List.of("{\"id\":1}"),
                "202", List.of(FuzzingData.UNDESCRIBED_BODY), "204", List.of()));
        Assertions.assertThat(catsGlobalContext.getDiscriminators()).isEmpty();
        Assertions.assertThat(catsGlobalContext.getSchemaMap()).doesNotContainKey("getThing200");
    }

    private static ApiResponse jsonResponse(MediaType mediaType) {
        return new ApiResponse().content(new Content().addMediaType("application/json", mediaType));
    }

    @Test
    void shouldStoreResponseSchemaIndependentlyFromPartialResponseExample() throws Exception {
        Mockito.when(processingArguments.isUseResponseBodyExamples()).thenReturn(true);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> data = setupFuzzingData("/probe", "src/test/resources/issue206.json");

        Assertions.assertThat(data).hasSize(1);
        FuzzingData fuzzingData = data.getFirst();
        Assertions.assertThat(fuzzingData.getResponses().get("200").getFirst()).contains("a").doesNotContain("b");
        Schema<?> responseSchema = fuzzingData.getResponseSchemaDefinitions().get("200").get("application/json");
        Schema<?> resolvedSchema = responseSchema.get$ref() == null ? responseSchema
                : catsGlobalContext.getSchemaFromReference(responseSchema.get$ref());
        Assertions.assertThat(resolvedSchema.getProperties()).containsKeys("a", "b");
    }

    @Test
    void shouldUseExamplesWhenSchemaFlagEnabled() throws Exception {
        Mockito.when(processingArguments.getUseExamples()).thenReturn(false);
        Mockito.when(processingArguments.isUseSchemaExamples()).thenReturn(true);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(false);
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(false, false, true, true));

        List<FuzzingData> data = setupFuzzingData("/pets-small", "src/test/resources/petstore-examples.yml");
        Assertions.assertThat(data).hasSize(1);

        FuzzingData firstData = data.getFirst();
        //just first example is taken into consideration
        Assertions.assertThat(firstData.getPayload()).contains("dog-example-1", "myId");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldNotUseExamplesWhenSchemaFlagDisabled() throws Exception {
        Mockito.when(processingArguments.getUseExamples()).thenReturn(false);
        Mockito.when(processingArguments.isUseSchemaExamples()).thenReturn(false);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(false);
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(false, false, false, true));

        List<FuzzingData> data = setupFuzzingData("/pets-small", "src/test/resources/petstore-examples.yml");
        Assertions.assertThat(data).hasSize(1);

        FuzzingData firstData = data.getFirst();
        Assertions.assertThat(firstData.getPayload()).doesNotContain("dog-example-1", "myId");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldUseExamplesWhenRequestBodiesFlagEnabled() throws Exception {
        Mockito.when(processingArguments.getUseExamples()).thenReturn(false);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(false, true, false, true));
        List<FuzzingData> data = setupFuzzingData("/pets-batch", "src/test/resources/petstore-examples.yml");
        Assertions.assertThat(data).hasSize(1);

        FuzzingData firstData = data.getFirst();
        Assertions.assertThat(firstData.getPayload()).contains("pet1", "pet2", "pet3");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldNotUseExamplesWhenRequestBodyFlagDisabled() throws Exception {
        Mockito.when(processingArguments.getUseExamples()).thenReturn(false);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(false);
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(false, false, false, false));

        List<FuzzingData> data = setupFuzzingData("/pets-batch", "src/test/resources/petstore-examples.yml");
        Assertions.assertThat(data).hasSize(2);

        FuzzingData firstData = data.getFirst();
        Assertions.assertThat(firstData.getPayload()).doesNotContain("pet1", "pet2", "pet3");
        assertPropertiesExistInRequestPropertyTypes(firstData);

        FuzzingData secondData = data.get(1);
        Assertions.assertThat(secondData.getPayload()).doesNotContain("pet1", "pet2", "pet3");
        assertPropertiesExistInRequestPropertyTypes(secondData);
    }


    @Test
    void shouldGenerateValidAnyOfCombinationWhenForLevel3Nesting() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/api/some-endpoint", "src/test/resources/issue66.yml");
        Assertions.assertThat(data).hasSize(2);
        Assertions.assertThat(data.getFirst().getPayload()).contains("someSubObjectKey3");
        Assertions.assertThat(data.get(1).getPayload()).doesNotContain("someSubObjectKey3");
        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
        assertPropertiesExistInRequestPropertyTypes(data.get(1));
    }

    @Test
    void shouldGenerateArraySchemaBasedOnMinItemsAndMaxItems() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/api/some-endpoint", "src/test/resources/issue66_2.yml");
        Assertions.assertThat(data).hasSize(2);
        String firstPayload = data.getFirst().getPayload();
        int firstArraySize = Integer.parseInt(JsonUtils.getVariableFromJson(firstPayload, "$.someRequestBodyKey1.someObjectKey1.someSubObjectKey1.length()").toString());
        int secondArraySize = Integer.parseInt(JsonUtils.getVariableFromJson(firstPayload, "$.someRequestBodyKey1.someObjectKey1.someSubObjectKey1[0].length()").toString());
        int thirdArraySize = Integer.parseInt(JsonUtils.getVariableFromJson(firstPayload, "$.someRequestBodyKey1.someObjectKey1.someSubObjectKey1[0][0].length()").toString());

        Assertions.assertThat(firstArraySize).isEqualTo(2);
        Assertions.assertThat(secondArraySize).isEqualTo(4);
        Assertions.assertThat(thirdArraySize).isEqualTo(2);
        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
    }


    @Test
    void shouldProperlyParseOneOfWithBaseClass() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/path1", "src/test/resources/oneOf_with_base_class.yml");
        Assertions.assertThat(data).hasSize(2);

        String firstPayload = data.get(1).getPayload();
        Object type = JsonUtils.getVariableFromJson(firstPayload, "$.payload.type");
        Object innerPayload = JsonUtils.getVariableFromJson(firstPayload, "$.payload.payload");

        Assertions.assertThat(type).asString().isEqualTo("Address");
        Assertions.assertThat(innerPayload).asString().isEqualTo("NOT_SET");

        Assertions.assertThat(data.getFirst().getPayload()).contains("Card");
        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
        assertPropertiesExistInRequestPropertyTypes(data.get(1));
    }

    @Test
    void shouldReturnRequiredFieldsWhenAllOfSchemaAndRequiredInRoot() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/allof-with-required-in-root.yml");

        Assertions.assertThat(data).hasSize(1);
        FuzzingData fuzzingData = data.getFirst();
        Assertions.assertThat(fuzzingData.getAllRequiredFields()).containsExactlyInAnyOrder("breed", "id").doesNotContain("color");
        assertPropertiesExistInRequestPropertyTypes(fuzzingData);
    }

    @Test
    void shouldReturnRequiredFieldsWhenAllOfSchemaAndRequiredPropertiesInBothSchemas() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/allof-with-required-for-both-schemas.yml");

        Assertions.assertThat(data).hasSize(1);
        FuzzingData fuzzingData = data.getFirst();
        Assertions.assertThat(fuzzingData.getAllRequiredFields()).containsExactlyInAnyOrder("legs", "breed", "id").doesNotContain("color");
        assertPropertiesExistInRequestPropertyTypes(fuzzingData);
    }

    @Test
    void shouldAssociateRequiredFieldsWithTheAnyOfVariantThatGeneratedEachPayload() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/required-fields", "src/test/resources/required-fields-anyof.yml");

        Assertions.assertThat(data).hasSize(2);
        Assertions.assertThat(data)
                .extracting(fuzzingData -> Set.copyOf(fuzzingData.getAllRequiredFields()))
                .containsExactlyInAnyOrder(
                        Set.of("id", "selection", "selection#alwaysRequired", "selection#shared", "selection#variantRequired"),
                        Set.of("id", "selection", "selection#alwaysRequired", "selection#variantRequired"));
        Assertions.assertThat(data)
                .allSatisfy(fuzzingData -> {
                    Assertions.assertThat(fuzzingData.getPayload()).contains("optionalRoot", "optionalNested", "alwaysRequired", "shared", "variantRequired");
                    assertPropertiesExistInRequestPropertyTypes(fuzzingData);
                });
    }

    @Test
    void shouldLoadExample() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pet-types-rec", "src/test/resources/petstore.yml");
        Assertions.assertThat(data.getFirst().getExamples()).hasSize(1);
        Assertions.assertThat(data.getFirst().getExamples()).anyMatch(example -> Objects.toString(example).contains("dog-simple-example"));
        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
    }

    @Test
    void shouldCreateFuzzingDataForEmptyPut() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets/{id}", "src/test/resources/petstore-empty.yml");
        Assertions.assertThat(data).hasSize(1);
        Assertions.assertThat(data.getFirst().getMethod()).isEqualByComparingTo(HttpMethod.PUT);
        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
            "null, first, second, first",
            "null, ref, second, shared",
            "null, too long for it, second, second",
            "null, null, second, second",
            "single, first, second, single",
            "null, too long for it, also too long, null"
    })
    void shouldUseNamedExamplesOfParameters(String example, String first, String second, String expected) throws Exception {
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(true, true, true, true));
        Map<String, Example> examples = new LinkedHashMap<>();
        examples.put("first", "ref".equals(first) ? new Example().$ref("#/components/examples/Shared") : new Example().value(first));
        examples.put("second", new Example().value(second));

        FuzzingData data = setupFuzzingData("/pets/{id}", "src/test/resources/petstore.yml", true, openAPI -> {
            openAPI.getComponents().addExamples("Shared", new Example().value("shared"));
            Stream.of("query", "header").forEach(in -> openAPI.getPaths().get("/pets/{id}").getGet().addParametersItem(new Parameter()
                    .name("X-Named").in(in).required(true).example(example).examples(examples).schema(new Schema<>().type("string").maxLength(9))));
        }).stream().filter(item -> item.getMethod() == HttpMethod.GET).findFirst().orElseThrow();

        String header = data.getHeaders().stream().filter(item -> "X-Named".equals(item.getName())).findFirst().orElseThrow().getValue();
        Object query = JsonUtils.getVariableFromJson(data.getPayload(), "X-Named");
        if (expected == null) {
            Assertions.assertThat(List.of(header, String.valueOf(query))).doesNotContain(first, second);
        } else {
            Assertions.assertThat(List.of(header, String.valueOf(query))).containsOnly(expected);
        }
    }

    @Test
    void shouldUseExamplesForPathParams() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets/{id}", "src/test/resources/petstore.yml");
        Assertions.assertThat(data).hasSize(1);
        Assertions.assertThat(data.getFirst().getPayload()).contains("78").contains("test");
        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
    }

    @Test
    void shouldNotIncludeReadOnlyFields() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore-readonly.yml");
        Assertions.assertThat(data).hasSize(2);
        FuzzingData postData = data.getFirst();
        Assertions.assertThat(postData.getPayload()).doesNotContain("id", "details").contains("age", "data", "name");
        assertPropertiesExistInRequestPropertyTypes(postData);

        Set<String> allFields = postData.getAllFieldsByHttpMethod();
        Assertions.assertThat(allFields).containsOnly("data#name", "data", "age");
    }

    @Test
    void shouldUseSelectedMediaTypeInsteadOfFirstDeclaredMediaType() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore.yml", true, openAPI -> {
            RequestBody requestBody = openAPI.getPaths().get("/pets").getPost().getRequestBody();
            MediaType json = requestBody.getContent().get("application/json");
            requestBody.setContent(new Content()
                    .addMediaType("application/xml", json)
                    .addMediaType("application/json", json));
        });

        FuzzingData post = data.stream().filter(entry -> entry.getMethod() == HttpMethod.POST).findFirst().orElseThrow();
        Assertions.assertThat(post.getRequestContentTypes()).containsExactly("application/xml", "application/json");
        Assertions.assertThat(post.getFirstRequestContentType()).isEqualTo("application/json");
    }

    @Test
    void shouldUseMediaTypesDeclaredWithSpacesAroundSlash() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore.yml", true, openAPI -> {
            Operation post = openAPI.getPaths().get("/pets").getPost();
            MediaType json = post.getRequestBody().getContent().get("application/json");
            post.getRequestBody().setContent(new Content().addMediaType("application / json", json));
            post.getResponses().values().forEach(response -> response.setContent(new Content().addMediaType("application / json", json)));
        });

        FuzzingData post = data.stream().filter(entry -> entry.getMethod() == HttpMethod.POST).findFirst().orElseThrow();
        Assertions.assertThat(post.getFirstRequestContentType()).isEqualTo("application/json");
        Assertions.assertThat(post.getRequestContentTypes()).containsExactly("application/json");
        Assertions.assertThat(post.getResponseContentTypes().values()).isNotEmpty().containsOnly(List.of("application/json"));
        Assertions.assertThat(post.getResponseSchemaDefinitions().values()).isNotEmpty().allSatisfy(schemas -> Assertions.assertThat(schemas).containsOnlyKeys("application/json"));
        Assertions.assertThat(JsonUtils.isEmptyPayload(post.getPayload())).isFalse();
    }

    @Test
    void shouldSkipExplicitlySelectedUnsupportedMediaType() throws Exception {
        Mockito.when(processingArguments.getContentType()).thenReturn(List.of("application/cbor"));

        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore.yml", true, openAPI -> {
            RequestBody requestBody = openAPI.getPaths().get("/pets").getPost().getRequestBody();
            MediaType json = requestBody.getContent().get("application/json");
            requestBody.setContent(new Content().addMediaType("application/cbor", json));
        });

        Assertions.assertThat(data).noneMatch(entry -> entry.getMethod() == HttpMethod.POST);
    }

    @Test
    void shouldSelectMultipartFormDataWhenExplicitlyRequested() throws Exception {
        Mockito.when(processingArguments.getContentType()).thenReturn(List.of("multipart/form-data"));

        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore.yml", true, openAPI -> {
            RequestBody requestBody = openAPI.getPaths().get("/pets").getPost().getRequestBody();
            MediaType json = requestBody.getContent().get("application/json");
            requestBody.setContent(new Content().addMediaType("multipart/form-data", json));
        });

        FuzzingData post = data.stream().filter(entry -> entry.getMethod() == HttpMethod.POST).findFirst().orElseThrow();
        Assertions.assertThat(post.getFirstRequestContentType()).isEqualTo("multipart/form-data");
    }

    @Test
    void shouldSelectMultipartFormDataWhenDefaultContentTypesConfigured() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore.yml", true, openAPI -> {
            RequestBody requestBody = openAPI.getPaths().get("/pets").getPost().getRequestBody();
            MediaType json = requestBody.getContent().get("application/json");
            requestBody.setContent(new Content().addMediaType("multipart/form-data", json));
        });

        FuzzingData post = data.stream().filter(entry -> entry.getMethod() == HttpMethod.POST).findFirst().orElseThrow();
        Assertions.assertThat(post.getFirstRequestContentType()).isEqualTo("multipart/form-data");
        Assertions.assertThat(post.getPayloadFormat()).isEqualTo(PayloadFormat.MULTIPART);
    }

    @Test
    void shouldPreferJsonWhenOperationDeclaresJsonAndMultipart() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/pets", "src/test/resources/petstore.yml", true, openAPI -> {
            RequestBody requestBody = openAPI.getPaths().get("/pets").getPost().getRequestBody();
            MediaType json = requestBody.getContent().get("application/json");
            requestBody.setContent(new Content()
                    .addMediaType("multipart/form-data", json)
                    .addMediaType("application/json", json));
        });

        FuzzingData post = data.stream().filter(entry -> entry.getMethod() == HttpMethod.POST).findFirst().orElseThrow();
        Assertions.assertThat(post.getFirstRequestContentType()).isEqualTo("application/json");
        Assertions.assertThat(post.getPayloadFormat()).isEqualTo(PayloadFormat.JSON);
    }

    @Test
    void shouldGenerateBinaryPropertyForMultipartOperation() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/cases/{caseId}/evidence/uploads", "src/test/resources/multipart-upload.yml");

        List<FuzzingData> posts = data.stream().filter(entry -> entry.getMethod() == HttpMethod.POST).toList();
        Assertions.assertThat(posts).hasSize(1);
        FuzzingData post = posts.getFirst();
        Assertions.assertThat(post.getPayloadFormat()).isEqualTo(PayloadFormat.MULTIPART);
        Assertions.assertThat(JsonUtils.GSON.fromJson(post.getPayload(), Map.class))
                .containsKey("file")
                .containsKey("evidenceType")
                .containsKey("checksum");
        Assertions.assertThat(CatsModelUtils.isBinarySchema(post.getRequestPropertyTypes().get("file"))).isTrue();
    }

    private List<FuzzingData> setupFuzzingData(String path, String contract) throws IOException {
        return this.setupFuzzingData(path, contract, true);
    }

    private List<FuzzingData> setupFuzzingData(String path, String contract, boolean resolve) throws IOException {
        return setupFuzzingData(path, contract, resolve, openAPI -> {
        });
    }

    private List<FuzzingData> setupFuzzingData(String path, String contract, boolean resolve,
                                                Consumer<OpenAPI> customizer) throws IOException {
        OpenAPIParser openAPIV3Parser = new OpenAPIParser();
        ParseOptions options = new ParseOptions();
        options.setResolve(resolve);
        options.setFlatten(resolve);

        OpenAPI openAPI = openAPIV3Parser.readContents(Files.readString(Paths.get(contract)), null, options).getOpenAPI();
        customizer.accept(openAPI);
        Map<String, Schema> schemas = OpenApiUtils.getSchemas(openAPI, List.of("application\\/.*\\+?json"));
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().putAll(schemas);
        catsGlobalContext.getExampleMap().putAll(OpenApiUtils.getExamples(openAPI));
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.getSchemaMap().remove("");
        PathItem pathItem = openAPI.getPaths().get(path);
        catsGlobalContext.setOpenAPI(openAPI);

        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        return fuzzingDataFactory.fromPathItem(path, pathItem, openAPI);
    }

    @Test
    void shouldCorrectlyParseRefOneOf() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pet-types", "src/test/resources/petstore.yml");
        Assertions.assertThat(dataList).hasSize(2);
        Assertions.assertThat(dataList.getFirst().getPayload()).contains("\"petType\":{\"breedType\":\"Husky");
        Assertions.assertThat(dataList.get(1).getPayload()).contains("\"petType\":{\"breedType\":\"Labrador");
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
        assertPropertiesExistInRequestPropertyTypes(dataList.get(1));
    }

    @Test
    void shouldCreateArraysOfPrimitivesWhenItemsUsingRef() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pets/pet-enum", "src/test/resources/petstore.yml");
        Assertions.assertThat(dataList).hasSize(1);
        boolean isEnumsArray = JsonUtils.isArray(dataList.getFirst().getPayload(), "$.colors");
        Object notSetColors = JsonUtils.getVariableFromJson(dataList.getFirst().getPayload(), "$.colors[0].colors");
        Assertions.assertThat(isEnumsArray).isTrue();
        Assertions.assertThat(notSetColors).asString().isEqualTo("NOT_SET");
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }

    @Test
    void shouldGenerateMultiplePayloadsWhenContractGeneratedFromNSwagAndMultipleOneOf() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/api/groopits/create", "src/test/resources/nswag_gen_oneof.json");

        Assertions.assertThat(dataList).hasSize(9);
        long sizeOfPictureData = dataList.stream().map(FuzzingData::getPayload)
                .filter(payload -> payload.contains("\"discriminator\":\"PictureData\"")).count();
        Assertions.assertThat(sizeOfPictureData).isEqualTo(1);
        Assertions.assertThat(JsonParser.parseString(dataList.getFirst().getPayload()).getAsJsonObject().get("Components").isJsonArray()).isTrue();
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }

    @Test
    void shouldGenerateWhenAllOfHaveOnlyASingleSubject() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/datasets/{datasetId}", "src/test/resources/keatext.yaml");

        Assertions.assertThat(dataList).hasSize(3);
        FuzzingData firstData = dataList.getFirst();
        String primaryDate = String.valueOf(JsonUtils.getVariableFromJson(firstData.getPayload(), "$.primaryDate"));

        Assertions.assertThat(primaryDate).isNotEqualTo("NOT_SET");
        Assertions.assertThat(firstData.getPayload()).contains("name", "customerId", "description", "primaryDate");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldProperlyParseKeysWithSquareBrackets() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/tags", "src/test/resources/getresp.yaml");

        Assertions.assertThat(dataList).hasSize(5);
        FuzzingData firstData = dataList.get(1);
        String keyWithSquares = String.valueOf(JsonUtils.getVariableFromJson(firstData.getPayload(), "$.query[createdAt][to]"));

        Assertions.assertThat(keyWithSquares).isNotEqualTo("NOT_SET");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldProperlyCreateAllXxxCombinations() throws Exception {
        Mockito.when(processingArguments.getLimitXxxOfCombinations()).thenReturn(100);
        List<FuzzingData> dataList = setupFuzzingData("/shipments", "src/test/resources/shippo.yaml");
        Assertions.assertThat(dataList).hasSize(65);
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }

    @Test
    void shouldProperlyGenerateFromArrayWithAnyOfElements() throws Exception {
        Mockito.when(processingArguments.getUseExamples()).thenReturn(false);
        Mockito.when(processingArguments.getLimitXxxOfCombinations()).thenReturn(50);
        List<FuzzingData> dataList = setupFuzzingData("/api/v1/studies", "src/test/resources/prolific.yaml");

        Assertions.assertThat(dataList).hasSize(26);

        FuzzingData firstData = dataList.getFirst();
        boolean isActionsArray = JsonUtils.isArray(firstData.getPayload(), "$.completion_codes[0].actions");
        Assertions.assertThat(isActionsArray).isTrue();
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldLimitXxxCombinationsWhenCombinationsExceedArgument() throws Exception {
        Mockito.when(processingArguments.getLimitXxxOfCombinations()).thenReturn(100);
        List<FuzzingData> dataList = setupFuzzingData("/v0/organizations/{organization-id}/onboarding/applications", "src/test/resources/griffin.yaml");

        Assertions.assertThat(dataList).hasSize(100);

        FuzzingData firstData = dataList.getFirst();
        boolean isActionsArray = JsonUtils.isArray(firstData.getPayload(), "$.subject-profile.claims");
        Assertions.assertThat(isActionsArray).isTrue();
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldGenerateCombinationWhenXxxArraysAndSimpleTypes() throws IOException {
        List<FuzzingData> dataList = setupFuzzingData("/api/database/tokens/{token_id}", "src/test/resources/baserow.yaml");

        Assertions.assertThat(dataList).hasSize(12);

        FuzzingData data = dataList.get(6);
        Object createPermission = JsonUtils.getVariableFromJson(data.getPayload(), "$.permissions.update[0][0]");
        Assertions.assertThat(createPermission).asString().isEqualTo("1");
        assertPropertiesExistInRequestPropertyTypes(data);

        FuzzingData createData = dataList.get(7);
        Object updatePermission = JsonUtils.getVariableFromJson(createData.getPayload(), "$.permissions.create");
        Assertions.assertThat(updatePermission).asString().isEqualTo("true");
        assertPropertiesExistInRequestPropertyTypes(createData);

        Object deletePermission = JsonUtils.getVariableFromJson(createData.getPayload(), "$.permissions.delete[0][0]");
        Assertions.assertThat(deletePermission).asString().isEqualTo("database");
    }

    @Test
    void shouldGenerateCombinationsWhenXxxAsInlineSchemas() throws IOException {
        Mockito.when(processingArguments.getUseExamples()).thenReturn(false);
        List<FuzzingData> dataList = setupFuzzingData("/v1/employee_benefits/{employee_benefit_id}", "src/test/resources/gusto.yaml");

        Assertions.assertThat(dataList).hasSize(4);

        FuzzingData firstData = dataList.get(1);
        boolean firstDataIsArray = JsonUtils.isArray(firstData.getPayload(), "$.contribution.value");
        assertPropertiesExistInRequestPropertyTypes(firstData);

        FuzzingData zeroData = dataList.getFirst();
        boolean zeroDataIsNotArray = JsonUtils.isArray(zeroData.getPayload(), "$.contribution.value");
        assertPropertiesExistInRequestPropertyTypes(zeroData);

        Assertions.assertThat(firstDataIsArray).isTrue();
        Assertions.assertThat(zeroDataIsNotArray).isFalse();
    }

    @Test
    void shouldNotInjectDefaultJsonContentTypeOrInherit3xxFallbackForExactBodyless302() {
        OpenAPI openAPI = new OpenAPIV3Parser().readContents("""
                openapi: 3.0.3
                info:
                  title: Redirect API
                  version: 1.0.0
                paths:
                  /short/{id}:
                    get:
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema:
                            type: string
                      responses:
                        '302':
                          description: Bodyless exact redirect
                          headers:
                            Location:
                              schema:
                                type: string
                        '3XX':
                          description: Fallback redirect with payload
                          content:
                            application/json:
                              schema:
                                type: object
                                required: [url]
                                properties:
                                  url:
                                    type: string
                """).getOpenAPI();
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(), null, Set.of(), Set.of());
        PathItem pathItem = openAPI.getPaths().get("/short/{id}");

        List<FuzzingData> dataList = fuzzingDataFactory.fromPathItem("/short/{id}", pathItem, openAPI);

        Assertions.assertThat(dataList).singleElement().satisfies(d -> {
            Assertions.assertThat(d.isRedirectOnlyOperation()).isTrue();
            Assertions.assertThat(d.hasDeclaredContentTypes("302", "3XX")).isFalse();
            Assertions.assertThat(d.getResponseSchema("302", "3XX", "text/html")).isEmpty();
            Assertions.assertThat(d.hasDeclaredContentTypes("307", "3XX")).isTrue();
            Assertions.assertThat(d.getContentTypesByResponseCode("307")).containsExactly("application/json");
        });
    }

    @Test
    void shouldProperlyParseRootAllOfAndOneOfElements() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/payouts", "src/test/resources/token.yml");

        Assertions.assertThat(dataList).hasSize(11);

        FuzzingData firstData = dataList.getFirst();
        Object creditorNotExistent = JsonUtils.getVariableFromJson(firstData.getPayload(), "$.initiation.creditor.creditor");
        String bicValue = String.valueOf(JsonUtils.getVariableFromJson(firstData.getPayload(), "$.initiation.creditor.bic"));

        Assertions.assertThat(creditorNotExistent).hasToString("NOT_SET");
        Assertions.assertThat(bicValue).isNotEqualTo("NOT_SET");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldProperlyGenerateOneOfAnyOfPayloads() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pets-batch", "src/test/resources/petstore.yml");

        Assertions.assertThat(dataList).hasSize(2);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(JsonParser.parseString(firstData.getPayload()).isJsonArray()).isTrue();

        long husky = dataList.stream().map(FuzzingData::getPayload).filter(payload -> payload.contains("Husky")).count();
        long labrador = dataList.stream().map(FuzzingData::getPayload).filter(payload -> payload.contains("Labrador")).count();

        Assertions.assertThat(husky).isEqualTo(1);
        Assertions.assertThat(labrador).isEqualTo(1);

        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldGenerateRequestWhenContentTypeFormUrlEncoded() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pet/url-encoded/{hook_id}", "src/test/resources/petstore.yml");

        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(firstData.getPayload()).contains("code", "message");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldReturnMediaTypeExample() throws Exception {
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        List<FuzzingData> dataList = setupFuzzingData("/sum", "src/test/resources/issue144.yml");

        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(JsonUtils.isValidJson(firstData.getPayload())).isTrue();
        Assertions.assertThat(firstData.getPayload()).contains("[23,27,2]");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldGenerateInlineArrayWithOpenApi31() throws Exception {
        Mockito.when(processingArguments.getUseExamples()).thenReturn(false);
        List<FuzzingData> dataList = setupFuzzingData("/sum", "src/test/resources/issue144.yml");

        Assertions.assertThat(dataList).hasSize(1);

        boolean isArray = JsonUtils.isJsonArray(dataList.getFirst().getPayload());
        Assertions.assertThat(isArray).isTrue();

        Object firstElement = JsonUtils.getVariableFromJson(dataList.getFirst().getPayload(), "$[0]");
        Assertions.assertThat(firstElement).isInstanceOfAny(Double.class, BigDecimal.class);
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }

    @Test
    void shouldGeneratePayloadsWithCrossPathsReferences() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);

        List<FuzzingData> dataList = setupFuzzingData("/v2/account/keys", "src/test/resources/digitalocean.yaml");

        Assertions.assertThat(dataList).hasSize(2);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(firstData.getPayload()).contains("public_key", "name").doesNotContain("fingerprint", "id");
        Assertions.assertThat(firstData.getReqSchemaName()).isEqualTo("#/paths/~1v2~1account~1keys/get/responses/200/content/application~1json/schema/allOf/0/properties/ssh_keys/items");
        Assertions.assertThat(firstData.getResponseContentTypes().values()).allMatch(contentTypes -> contentTypes.contains("application/json")).allMatch(contentTypes -> contentTypes.size() == 1);
        Assertions.assertThat(firstData.getResponseHeaders().values()).allMatch(headers -> headers.containsAll(List.of("ratelimit-limit", "ratelimit-remaining", "ratelimit-reset"))).allMatch(headers -> headers.size() == 3);
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldGenerateWhenCrossPathBodyReference() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);

        List<FuzzingData> dataList = setupFuzzingData("/v2/account/keys/{ssh_key_identifier}", "src/test/resources/digitalocean.yaml");

        Assertions.assertThat(dataList).hasSize(5);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(firstData.getPayload()).contains("name");
        Assertions.assertThat(firstData.getMethod()).isEqualByComparingTo(HttpMethod.PUT);
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldResolveElementsWithEmptyTitle() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);

        List<FuzzingData> dataList = setupFuzzingData("/pet-types", "src/test/resources/petstore.yml");

        Assertions.assertThat(dataList).hasSize(2);
        Schema<?> creatorSchema = catsGlobalContext.getOpenAPI().getComponents().getSchemas().get("generated_MegaPet_creator");
        Assertions.assertThat(creatorSchema).isNotNull();
        Assertions.assertThat(creatorSchema.getProperties()).hasSize(3);
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }


    @Test
    void shouldGenerateCrossPathReferenceParameters() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);

        List<FuzzingData> dataList = setupFuzzingData("/v2/actions", "src/test/resources/digitalocean.yaml");

        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(firstData.getResponses()).hasSize(5);
        Assertions.assertThat(firstData.getResponses()).containsEntry("200", List.of(FuzzingData.UNDESCRIBED_BODY));
        Assertions.assertThat(firstData.getMethod()).isEqualByComparingTo(HttpMethod.GET);
        assertPropertiesExistInRequestPropertyTypes(firstData);

        Object parameter = catsGlobalContext.getObjectFromPathsReference("#/paths/~1v2~1account~1keys~1%7Bssh_key_identifier%7D/get/parameters/0");
        Assertions.assertThat(parameter).isNotNull().isInstanceOf(Parameter.class);
    }

    @Test
    void shouldGenerateCrossPathReferenceHeaders() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);

        List<FuzzingData> dataList = setupFuzzingData("/v2/1-clicks", "src/test/resources/digitalocean.yaml", false);

        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(firstData.getResponses()).hasSize(5);
        Assertions.assertThat(firstData.getMethod()).isEqualByComparingTo(HttpMethod.GET);
        assertPropertiesExistInRequestPropertyTypes(firstData);

        Set<String> response200 = firstData.getResponseHeaders().get("200");
        Assertions.assertThat(response200).containsOnly("ratelimit-limit", "ratelimit-remaining", "ratelimit-reset");

        Set<String> response401 = firstData.getResponseHeaders().get("401");
        Assertions.assertThat(response401).containsOnly("ratelimit-limit", "ratelimit-remaining", "ratelimit-reset");

        Object header = catsGlobalContext.getObjectFromPathsReference("#/paths/~1v2~11-clicks/get/responses/200/headers/ratelimit-limit");
        Assertions.assertThat(header).isNotNull().isInstanceOf(Header.class);
    }

    @Test
    void shouldGenerateApiResponsesWithSimpleSchemas() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(10);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> dataList = setupFuzzingData("/comments", "src/test/resources/sellsy.yaml");

        Assertions.assertThat(dataList).hasSize(3);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(firstData.getResponses()).hasSize(2);
        Assertions.assertThat(firstData.getResponses()).containsEntry("201", List.of(FuzzingData.UNDESCRIBED_BODY)).containsEntry("204", List.of(FuzzingData.UNDESCRIBED_BODY));
        Assertions.assertThat(firstData.getMethod()).isEqualByComparingTo(HttpMethod.POST);
    }

    @Test
    void shouldGenerateRequestWhenArrayOfArrayOfString() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> dataList = setupFuzzingData("/mimic/agent/{agentNum}/value/mset", "src/test/resources/petstore.yml");

        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData firstData = dataList.getFirst();
        boolean isArray = JsonUtils.isJsonArray(firstData.getPayload());
        Assertions.assertThat(isArray).isTrue();
        int firstArraySize = Integer.parseInt(JsonUtils.getVariableFromJson(firstData.getPayload(), "$.length()").toString());
        int innerArraySize = Integer.parseInt(JsonUtils.getVariableFromJson(firstData.getPayload(), "$[0].length()").toString());
        Object thirdLevelArraySize = JsonUtils.getVariableFromJson(firstData.getPayload(), "$[0][0]");
        Object doesNotHaveLength = JsonUtils.getVariableFromJson(firstData.getPayload(), "$[0][0].length()");

        Assertions.assertThat(firstArraySize).isEqualTo(2);
        Assertions.assertThat(innerArraySize).isEqualTo(2);
        Assertions.assertThat(thirdLevelArraySize).isNotNull();
        Assertions.assertThat(doesNotHaveLength).isNull();
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldGenerateCrossPathParametersReferences() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> dataList = setupFuzzingData("/v2/account/keys/{ssh_key_identifier}", "src/test/resources/digitalocean.yaml");

        Assertions.assertThat(dataList).hasSize(5);

        List<FuzzingData> getData = dataList.stream().filter(data -> data.getMethod() == HttpMethod.GET).toList();
        Assertions.assertThat(getData.stream().map(FuzzingData::getPayload)).hasSize(2).allMatch(data -> data.contains("ssh_key_identifier"));

        List<FuzzingData> deleteData = dataList.stream().filter(data -> data.getMethod() == HttpMethod.DELETE).toList();
        Assertions.assertThat(deleteData.stream().map(FuzzingData::getPayload)).hasSize(2).allMatch(data -> data.contains("ssh_key_identifier"));
    }

    @Test
    void shouldGenerateQueryParametersThatAreReferringCrossPathInlineSchema() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> dataList = setupFuzzingData("/vehicles", "src/test/resources/enode.yaml");
        Assertions.assertThat(dataList).hasSize(1);

        FuzzingData getData = dataList.getFirst();
        Assertions.assertThat(getData.getMethod()).isEqualByComparingTo(HttpMethod.GET);
        Assertions.assertThat(getData.getPayload()).contains("field[]");
        assertPropertiesExistInRequestPropertyTypes(getData);

        boolean isArray = JsonUtils.isArray(getData.getPayload(), "$.field[]");
        Assertions.assertThat(isArray).isTrue();
    }

    @Test
    void shouldFilterDeprecatedOperations() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/petstore-deprecated-tags.yml");

        Assertions.assertThat(dataList).hasSize(4);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.POST);
        Assertions.assertThat(dataList.get(1).getMethod()).isEqualTo(HttpMethod.POST);
        Assertions.assertThat(dataList.get(2).getMethod()).isEqualTo(HttpMethod.GET);
        Assertions.assertThat(dataList.get(3).getMethod()).isEqualTo(HttpMethod.DELETE);

        Mockito.when(filterArguments.isSkipDeprecated()).thenReturn(true);
        List<FuzzingData> secondTimeFuzzDataList = setupFuzzingData("/pets", "src/test/resources/petstore-deprecated-tags.yml");
        Assertions.assertThat(secondTimeFuzzDataList).hasSize(1);
        Assertions.assertThat(secondTimeFuzzDataList.getFirst().getMethod()).isEqualTo(HttpMethod.GET);
    }

    @Test
    void shouldMergeMethodScopedAndExtensionSkippedFuzzersPerOperation() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");
        Mockito.when(filterArguments.getFuzzersToSkipForOperationExtensions(Mockito.any())).thenReturn(List.of("Jumbo"));
        Mockito.when(filterArguments.getFuzzersToSkipForOperation(HttpMethod.GET, "/pets"))
                .thenReturn(List.of("ControlChars", "Jumbo"));

        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/petstore-deprecated-tags.yml");

        FuzzingData get = dataList.stream().filter(data -> data.getMethod() == HttpMethod.GET).findFirst().orElseThrow();
        FuzzingData post = dataList.stream().filter(data -> data.getMethod() == HttpMethod.POST).findFirst().orElseThrow();
        Assertions.assertThat(get.getSkippedFuzzersForPath()).containsExactly("Jumbo", "ControlChars");
        Assertions.assertThat(get.shouldSkipFuzzerForPath("LeadingControlCharsInFieldsFuzzer")).isTrue();
        Assertions.assertThat(post.getSkippedFuzzersForPath()).containsExactly("Jumbo");
        Assertions.assertThat(post.shouldSkipFuzzerForPath("LeadingControlCharsInFieldsFuzzer")).isFalse();
    }

    @Test
    void shouldAvoidCyclicDependenciesOnAdditionalProperties() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> dataList = setupFuzzingData("/containers", "src/test/resources/petstore.yml");
        Assertions.assertThat(dataList).hasSize(1);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.POST);
        String payload = dataList.getFirst().getPayload();
        Object existing = JsonUtils.getVariableFromJson(payload, "$.containers#key#containers#key#containers#key#containers#key#containers");
        Object nonExisting = JsonUtils.getVariableFromJson(payload, "$.containers#key#containers#key#containers#key#containers#key#containers#key#containers#key");

        Assertions.assertThat(existing).hasToString("{}");
        Assertions.assertThat(nonExisting).hasToString("NOT_SET");
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }

    @Test
    void shouldParseParametersFromPathRoot() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(5);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> dataList = setupFuzzingData("/payments", "src/test/resources/sellsy.yaml");
        Assertions.assertThat(dataList).hasSize(2);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.GET);
        String payload = dataList.getFirst().getPayload();
        boolean isArray = JsonUtils.isArray(payload, "$.embed");
        Assertions.assertThat(isArray).isTrue();
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }

    @Test
    void shouldAvoidCyclicDependenciesOnAdditionalPropertiesSecondCase() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(3);
        Mockito.when(processingArguments.getDefaultContentType()).thenReturn("application/json");

        List<FuzzingData> dataList = setupFuzzingData("/apis/{api}/{version}/rest", "src/test/resources/discovery.yaml");
        Assertions.assertThat(dataList).hasSize(1);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.GET);
        String payload = dataList.getFirst().getPayload();

        Assertions.assertThat(payload).contains("oauth_token");
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }

    @Test
    void shouldGenerateArrayWithSingleEnumItem() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/test-array", "src/test/resources/openapi_array_single_enum.yml");
        Assertions.assertThat(data).hasSize(1);

        FuzzingData firstData = data.getFirst();
        String firstPayload = firstData.getPayload();

        // When maxFromEnum is 1, the array size should be clamped to 1 (max becomes 1)
        // even though minItems is 2, because maxFromEnum takes precedence
        int arraySize = Integer.parseInt(JsonUtils.getVariableFromJson(firstPayload, "$.statuses.length()").toString());
        Object firstElement = JsonUtils.getVariableFromJson(firstPayload, "$.statuses[0]");

        Assertions.assertThat(arraySize).isEqualTo(1);
        Assertions.assertThat(firstElement).isEqualTo("ACTIVE");
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }


    @Test
    void shouldOnlyIncludeProvidedTags() throws Exception {
        Mockito.when(filterArguments.getTags()).thenReturn(List.of("pets"));
        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/petstore-deprecated-tags.yml");

        Assertions.assertThat(dataList).hasSize(2);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.GET);
        Assertions.assertThat(dataList.get(1).getMethod()).isEqualTo(HttpMethod.DELETE);
    }

    @Test
    void shouldParseOpenApi311WithNullAndStringSchema() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/vacancies", "src/test/resources/issue_180.yml");

        Assertions.assertThat(dataList).hasSize(1);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.POST);
        String example = dataList.getFirst().getPayload();
        Assertions.assertThat(example).contains("title", "deadlineDate", "locationId", "messageTemplateId", "vacancyTemplateId");
    }

    @Test
    void shouldSkipProvidedTags() throws Exception {
        Mockito.when(filterArguments.getSkippedTags()).thenReturn(List.of("pets"));
        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/petstore-deprecated-tags.yml");

        Assertions.assertThat(dataList).hasSize(2);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.POST);
        Assertions.assertThat(dataList.get(1).getMethod()).isEqualTo(HttpMethod.POST);
    }

    @Test
    void shouldOnlyIncludeProvidedOperationIds() throws Exception {
        Mockito.when(filterArguments.getOperationIds()).thenReturn(List.of("listPets"));
        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/petstore-deprecated-tags.yml");

        Assertions.assertThat(dataList).hasSize(1);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.GET);
    }

    @Test
    void shouldSkipProvidedOperationIds() throws Exception {
        Mockito.when(filterArguments.getSkipOperationIds()).thenReturn(List.of("listPets", "deletePets"));
        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/petstore-deprecated-tags.yml");

        // Only addPet operation remains (2 FuzzingData entries for POST with different content types)
        Assertions.assertThat(dataList).hasSize(2);
        Assertions.assertThat(dataList.stream().map(FuzzingData::getMethod).toList())
                .containsOnly(HttpMethod.POST);
    }

    @Test
    void shouldHandleOperationIdCaseInsensitive() throws Exception {
        Mockito.when(filterArguments.getOperationIds()).thenReturn(List.of("LISTPETS"));
        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/petstore-deprecated-tags.yml");

        Assertions.assertThat(dataList).hasSize(1);
        Assertions.assertThat(dataList.getFirst().getMethod()).isEqualTo(HttpMethod.GET);
    }

    @Test
    void testAnyOfPrimitiveTypes() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/mfm/v1/services/", "src/test/resources/issue86.json");

        Assertions.assertThat(dataList).hasSize(5);
        FuzzingData firstData = dataList.getFirst();
        assertPropertiesExistInRequestPropertyTypes(firstData);
        Assertions.assertThat(firstData.getPayload()).contains("name", "net_price", "billing_interval_id", "price");
    }

    @Test
    void shouldLimitOneOfAnyOfCombinations() throws Exception {
        Mockito.when(processingArguments.getLimitXxxOfCombinations()).thenReturn(1);
        List<FuzzingData> dataList = setupFuzzingData("/mfm/v1/services/", "src/test/resources/issue86.json");
        Assertions.assertThat(dataList).hasSize(2);
    }

    @Test
    void shouldNotGenerateResponseSamplesForOneOfNestedCombinations() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/api/groops/{groopId}/StartGroopitPaging", "src/test/resources/nswag_gen_oneof.json");
        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData firstData = dataList.getFirst();
        assertPropertiesExistInRequestPropertyTypes(firstData);

        Assertions.assertThat(firstData.getResponses()).containsEntry("200", List.of(FuzzingData.UNDESCRIBED_BODY));
        Assertions.assertThat(firstData.getResponseSchemaDefinitions().get("200")).isNotEmpty();
    }

    @Test
    void shouldGenerateValidDataWhenPrimitiveArrays() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/issue94.json");
        Assertions.assertThat(dataList).hasSize(2);
        FuzzingData firstData = dataList.getFirst();
        Assertions.assertThat(firstData.getResponses()).hasSize(2).containsEntry("default", List.of(FuzzingData.UNDESCRIBED_BODY));
        assertPropertiesExistInRequestPropertyTypes(firstData);
    }

    @Test
    void shouldProperlyGenerateArraysWhenElementsUsingXXXOf() throws Exception {
        List<FuzzingData> data = setupFuzzingData("/path2", "src/test/resources/oneOf_with_base_class.yml");
        Assertions.assertThat(data).hasSize(2);
        String payload = data.get(1).getPayload();

        Object variable = JsonUtils.getVariableFromJson(payload, "$.payloads[0].payloads");
        Assertions.assertThat(variable).hasToString("NOT_SET");

        Object firstElementType = JsonUtils.getVariableFromJson(payload, "$.payloads[0].type");
        Assertions.assertThat(firstElementType).hasToString("Address");

        assertPropertiesExistInRequestPropertyTypes(data.getFirst());
        assertPropertiesExistInRequestPropertyTypes(data.get(1));
    }

    @Test
    void shouldGetPathItemFromReference() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/reference-pets", "src/test/resources/petstore.yml", false);
        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData data = dataList.getFirst();
        Assertions.assertThat(data.getMethod()).isEqualByComparingTo(HttpMethod.GET);
        Assertions.assertThat(data.getPayload()).contains("id", "page");
    }

    @Test
    void shouldRecordErrorAndFallbackWhenSchemeDoesNotExist() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pet-types", "src/test/resources/petstore-no-schema.yml");
        Assertions.assertThat(dataList).hasSize(2);
        Assertions.assertThat(catsGlobalContext.getRecordedErrors())
                .anySatisfy(err -> Assertions.assertThat(err.message()).contains("Schema is not declared: #/components/schemas/Pet"));
    }

    @Test
    void shouldFallbackToStringSchemaWhenParameterRefIsNotDeclared() {
        OpenAPI openAPI = new OpenAPI();
        PathItem pathItem = new PathItem();
        Operation getOp = new Operation();
        Parameter param = new Parameter()
                .name("principal").in("query").schema(new Schema<>().$ref("#/definitions/Principal"));
        getOp.setParameters(List.of(param));
        ApiResponses responses = new ApiResponses();
        responses.addApiResponse("200", new ApiResponse().description("ok"));
        getOp.setResponses(responses);
        pathItem.setGet(getOp);
        Mockito.when(filterArguments.isHttpMethodSupplied(HttpMethod.GET)).thenReturn(true);
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);

        List<FuzzingData> dataList = fuzzingDataFactory.fromPathItem("/items", pathItem, openAPI);

        Assertions.assertThat(dataList).hasSize(1);
        Assertions.assertThat(dataList.getFirst().getQueryParams()).contains("principal");
        Assertions.assertThat(catsGlobalContext.getRecordedErrors())
                .anySatisfy(err -> Assertions.assertThat(err.message()).contains("Parameter schema #/definitions/Principal is not declared"));
    }

    @Test
    void shouldGetAllFieldsWhenSchemaDoesNotExist() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/rest/1/pdf/", "src/test/resources/issue98.json");
        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData data = dataList.getFirst();
        Set<CatsField> fields = data.getAllFieldsAsCatsFields();
        Assertions.assertThat(fields).hasSize(4);
        assertPropertiesExistInRequestPropertyTypes(data);
    }

    @Test
    void shouldStopWhenComplexSelfReferencesOnResponseSchemas() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(2);
        List<FuzzingData> dataList = setupFuzzingData("/Charts/Details/{id}", "src/test/resources/presalytics.yml");
        Assertions.assertThat(dataList).hasSize(1);
        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
        FuzzingData data = dataList.getFirst();
        Assertions.assertThat(data.getResponses()).containsEntry("200", List.of(FuzzingData.UNDESCRIBED_BODY));
    }

    @Test
    void shouldProperlyFormatDateAndDatetimeExamples() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/dates", "src/test/resources/issue146.yml");
        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData data = dataList.getFirst();
        Assertions.assertThat(data.getPayload()).isEqualTo("{\"startDate\":\"2018-10-09\",\"startDateTime\":\"2018-10-09T08:16:29.234Z\"}");
    }

    @Test
    void shouldResolveWhenOpenApiHasMalformedAllOfSchemas() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/arns", "src/test/resources/petstore.yml");
        Assertions.assertThat(dataList).hasSize(1);
        String payload = dataList.getFirst().getPayload();
        int parametersArraySize = Integer.parseInt(JsonUtils.getVariableFromJson(payload, "$.Parameters.StringParameters.length()").toString());
        Object arn = JsonUtils.getVariableFromJson(payload, "$.SourceEntity.SourceTemplate.Arn");
        Object name = JsonUtils.getVariableFromJson(payload, "$.Name");

        Assertions.assertThat(parametersArraySize).isEqualTo(2);
        Assertions.assertThat(arn).isNotEqualTo("NOT_SET");
        Assertions.assertThat(name).isNotEqualTo("NOT_SET");

        assertPropertiesExistInRequestPropertyTypes(dataList.getFirst());
    }


    @Test
    void shouldDetectCyclicDependenciesWhenPropertiesNamesDontMatch() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(1);

        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/issue117.json");
        Assertions.assertThat(dataList).hasSize(2);
        FuzzingData data = dataList.getFirst();
        String var1 = String.valueOf(JsonUtils.getVariableFromJson(data.getPayload(), "$.credentialSource.updatedBy"));
        Object var2 = JsonUtils.getVariableFromJson(data.getPayload(), "$.credentialSource.updatedBy.credentialSource");
        Assertions.assertThat(var1).isNotEqualTo("NOT_SET");
        Assertions.assertThat(var2).hasToString("NOT_SET");

        assertPropertiesExistInRequestPropertyTypes(data);
    }

    @Test
    void shouldConsiderSelfReferenceDepthWhenDetectingCyclicDependencies() throws Exception {
        Mockito.when(processingArguments.getSelfReferenceDepth()).thenReturn(3);
        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/issue117.json");
        Assertions.assertThat(dataList).hasSize(2);
        FuzzingData data = dataList.getFirst();
        String updatedByExisting = String.valueOf(JsonUtils.getVariableFromJson(data.getPayload(), "$.credentialSource.updatedBy.credentialSource.updatedBy.credentialSource.updatedBy"));
        Object updatedByNonExisting = JsonUtils.getVariableFromJson(data.getPayload(), "$.credentialSource.updatedBy.credentialSource.updatedBy.credentialSource.updatedBy.credentialSource");
        Assertions.assertThat(updatedByExisting).isNotEqualTo("NOT_SET");
        Assertions.assertThat(updatedByNonExisting).hasToString("NOT_SET");

        String addedByExisting = String.valueOf(JsonUtils.getVariableFromJson(data.getPayload(), "$.credentialSource.addedBy.credentialSource.addedBy.credentialSource.addedBy"));
        Object addedByNonExisting = JsonUtils.getVariableFromJson(data.getPayload(), "$.credentialSource.addedBy.credentialSource.addedBy.credentialSource.addedBy.credentialSource");
        Assertions.assertThat(addedByExisting).isNotEqualTo("NOT_SET");
        Assertions.assertThat(addedByNonExisting).hasToString("NOT_SET");

        assertPropertiesExistInRequestPropertyTypes(data);
    }

    @Test
    void shouldGenerateOpenApi31Specs() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pet", "src/test/resources/petstore31.yaml");
        Assertions.assertThat(dataList).hasSize(2);
        FuzzingData data = dataList.getFirst();
        List<String> fields = data.getAllFieldsAsCatsFields().stream().map(CatsField::getName).toList();
        Assertions.assertThat(fields).containsExactly("status",
                "legs",
                "tags",
                "photoUrls",
                "name",
                "id",
                "category#name",
                "category",
                "age",
                "category#id",
                "residency");
    }

    @Test
    void shouldGenerateUniqueValuesWhenUniqueItemsTrue() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pet/findByStatus", "src/test/resources/petstore31.yaml");
        Assertions.assertThat(dataList).hasSize(1);
        FuzzingData data = dataList.getFirst();
        String payload = data.getPayload();
        ObjectMapper mapper = new ObjectMapper();
        JsonNode root = mapper.readTree(payload);

        JsonNode statusNode = root.get("status");
        Assertions.assertThat(statusNode).isNotNull();
        Assertions.assertThat(statusNode.isArray()).isTrue();

        Set<String> uniqueValues = new HashSet<>();
        for (JsonNode element : statusNode) {
            boolean added = uniqueValues.add(element.asText());
            Assertions.assertThat(added)
                    .as("Duplicate found: " + element.asText())
                    .isTrue();
        }

        Assertions.assertThat(uniqueValues)
                .as("Status array contains duplicate elements.")
                .hasSize(statusNode.size());
    }

    @Test
    void shouldRecordErrorWhenParamRefDoesNotExist() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pet-types", "src/test/resources/petstore.yml");
        Assertions.assertThat(dataList).hasSize(2);

        Parameter param1 = new Parameter();
        param1.set$ref("#/components/parameters/param1");
        Assertions.assertThat(catsGlobalContext.getRecordedErrors()).isEmpty();

        List<Parameter> resolvedParameters = fuzzingDataFactory.getResolvedParameters(List.of(param1));
        Assertions.assertThat(resolvedParameters).isEmpty();
        Assertions.assertThat(catsGlobalContext.getRecordedErrors()).hasSize(1);
    }

    @Test
    void shouldGenerateHeadersWhenParamsHaveContentType() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/pets", "src/test/resources/petstore.yml");
        Assertions.assertThat(dataList).hasSize(3);

        FuzzingData getData = dataList.stream().filter(data -> data.getMethod() == HttpMethod.GET).findFirst().orElseThrow();
        Assertions.assertThat(getData.getHeaders()).hasSize(2);

        List<CatsHeader> metadata = getData.getHeaders().stream().filter(header -> header.getName().equals("x-metadata")).toList();
        Assertions.assertThat(metadata).hasSize(1);
        Assertions.assertThat(metadata.getFirst().getName()).isEqualTo("x-metadata");
        Assertions.assertThat(metadata.getFirst().getValue()).contains("red", "green", "blue");

        List<CatsHeader> badConstraints = getData.getHeaders().stream().filter(header -> header.getName().equals("Bad-Constraints")).toList();
        Assertions.assertThat(badConstraints).hasSize(1);
        Assertions.assertThat(badConstraints.getFirst().getName()).isEqualTo("Bad-Constraints");
        Assertions.assertThat(badConstraints.getFirst().getValue()).isEqualTo(OpenAPIModelGeneratorV2.DEFAULT_STRING_WHEN_GENERATION_FAILS);
    }

    @Test
    void shouldGenerateValuesForPathParamsInJsonContract() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/customers/{customerId}/orders", "src/test/resources/openapi_31_params.json");
        Assertions.assertThat(dataList).isNotEmpty();
        FuzzingData getData = dataList.stream().filter(fd -> fd.getMethod() == HttpMethod.GET).findFirst().orElseThrow();
        String payload = getData.getPayload();
        Object customerId = JsonUtils.getVariableFromJson(payload, "$.customerId");
        Assertions.assertThat(customerId).isNotNull();
        Assertions.assertThat(customerId.toString()).isNotEqualTo("NOT_SET").isNotEmpty();
    }

    @Test
    void shouldExtractMultiLevelExamples() {
        ObjectMapper objectMapper = new ObjectMapper();
        ObjectNode exampleMapObject = objectMapper.createObjectNode();
        exampleMapObject.set("WORKER_COMPENSATION_PAYRATE_POST_PATCH", objectMapper.createObjectNode().put("value", "catsIsCool"));
        catsGlobalContext.getExampleMap().put("JSON_WORKER_EXAMPLES", new Example().value(exampleMapObject));
        MediaType mediaType = new MediaType();
        mediaType.setExamples(Map.of("example1", new Example().$ref("#/components/examples/JSON_WORKER_EXAMPLES/value/WORKER_COMPENSATION_PAYRATE_POST_PATCH"), "example2", new Example().value("example2")));

        Set<Object> examples = fuzzingDataFactory.extractExamples(mediaType);

        Assertions.assertThat(examples).hasSize(2).containsExactly("example2", "\"catsIsCool\"");
    }

    @Test
    void shouldGenerateNonBodyDataForDocumentedHeadAndTraceOperations() {
        ApiResponse headResponse = new ApiResponse();
        headResponse.setHeaders(Map.of("X-Rate-Limit", new Header()));
        ApiResponses headResponses = new ApiResponses();
        headResponses.addApiResponse("200", headResponse);
        Operation head = new Operation().operationId("headResource").responses(headResponses);

        ApiResponses traceResponses = new ApiResponses();
        traceResponses.addApiResponse("200", new ApiResponse());
        Operation trace = new Operation().operationId("traceResource").responses(traceResponses);

        ApiResponses optionsResponses = new ApiResponses();
        optionsResponses.addApiResponse("200", new ApiResponse());
        Operation options = new Operation().operationId("optionsResource").responses(optionsResponses);

        Parameter pathParameter = new Parameter().name("resourceId").in("path").required(true)
                .schema(new Schema<>().type("string").example("resource-1"));
        PathItem pathItem = new PathItem().head(head).trace(trace).options(options).parameters(List.of(pathParameter));
        OpenAPI openAPI = new OpenAPI();
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.setOpenAPI(openAPI);
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);

        List<FuzzingData> data = fuzzingDataFactory.fromPathItem("/resources/{resourceId}", pathItem, openAPI);

        Assertions.assertThat(data).extracting(FuzzingData::getMethod)
                .containsExactly(HttpMethod.HEAD, HttpMethod.TRACE, HttpMethod.OPTIONS);
        Assertions.assertThat(data).allMatch(item -> item.getPayload().contains("resourceId"));
        Assertions.assertThat(data.getFirst().getResponseHeaders().get("200")).containsExactly("X-Rate-Limit");
    }

    @Test
    void shouldNotGenerateHeadOrTraceWhenTheyAreNotDocumented() {
        ApiResponses responses = new ApiResponses();
        responses.addApiResponse("200", new ApiResponse());
        PathItem pathItem = new PathItem().get(new Operation().operationId("getResource").responses(responses));
        OpenAPI openAPI = new OpenAPI();
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.setOpenAPI(openAPI);
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);

        List<FuzzingData> data = fuzzingDataFactory.fromPathItem("/resources", pathItem, openAPI);

        Assertions.assertThat(data).extracting(FuzzingData::getMethod).containsExactly(HttpMethod.GET);
    }

    @Test
    void shouldGeneratePayloadsForTextAndNdjsonMediaTypes() {
        Map<String, String> contentTypes = Map.of(
                "text/plain", "text/plain",
                "text/plain; charset=utf-8", "text/plain",
                "TEXT/PLAIN; CHARSET=UTF-8", "text/plain",
                "application/x-ndjson", "application/x-ndjson",
                "application/x-ndjson; charset=utf-8", "application/x-ndjson");
        for (Map.Entry<String, String> entry : contentTypes.entrySet()) {
            String contentType = entry.getKey();
            PayloadFormat payloadFormat = PayloadFormat.from(contentType);
            Schema<?> schema = payloadFormat == PayloadFormat.TEXT
                    ? new Schema<>().type("string").example("hello")
                    : new Schema<>().type("array").items(new Schema<>().type("object").addProperty("id", new Schema<>().type("integer")));
            Content content = new Content();
            content.addMediaType(contentType, new MediaType().schema(schema));
            RequestBody requestBody = new RequestBody().content(content).required(true);
            ApiResponses responses = new ApiResponses();
            responses.addApiResponse("200", new ApiResponse());
            Operation operation = new Operation().operationId("sendPayload").requestBody(requestBody).responses(responses);
            PathItem pathItem = new PathItem().post(operation);
            OpenAPI openAPI = new OpenAPI();
            catsGlobalContext.getSchemaMap().clear();
            catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
            catsGlobalContext.setOpenAPI(openAPI);
            Mockito.when(processingArguments.getContentType()).thenReturn(List.of(entry.getValue()));
            Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);

            List<FuzzingData> data = fuzzingDataFactory.fromPathItem("/payload", pathItem, openAPI);

            Assertions.assertThat(data).isNotEmpty().allMatch(item -> contentType.equals(item.getSelectedRequestContentType()));
            if (payloadFormat == PayloadFormat.TEXT) {
                Assertions.assertThat(data.getFirst().isRootTextPayload()).isTrue();
                Assertions.assertThat(data.getFirst().getRequestPropertyTypes()).containsKey("$");
            }
        }
    }

    @Test
    void shouldGeneratePayloadsForBinaryAndJsonVariantMediaTypes() {
        List<String> contentTypes = List.of("application/octet-stream", "text/json", "application/json+merge-patch");
        for (String contentType : contentTypes) {
            PayloadFormat payloadFormat = PayloadFormat.from(contentType);
            Schema<?> schema = payloadFormat == PayloadFormat.BINARY
                    ? new Schema<>().type("string").format("binary").example("raw-bytes")
                    : new Schema<>().type("object").addProperty("name", new Schema<>().type("string"));
            Content content = new Content();
            content.addMediaType(contentType, new MediaType().schema(schema));
            RequestBody requestBody = new RequestBody().content(content).required(true);
            ApiResponses responses = new ApiResponses();
            responses.addApiResponse("200", new ApiResponse());
            Operation operation = new Operation().operationId("sendMedia").requestBody(requestBody).responses(responses);
            PathItem pathItem = new PathItem().post(operation);
            OpenAPI openAPI = new OpenAPI();
            catsGlobalContext.getSchemaMap().clear();
            catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
            catsGlobalContext.setOpenAPI(openAPI);
            Mockito.when(processingArguments.getContentType()).thenReturn(new ProcessingArguments().getContentType());
            Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);

            List<FuzzingData> data = fuzzingDataFactory.fromPathItem("/media", pathItem, openAPI);

            Assertions.assertThat(data).isNotEmpty();
            Assertions.assertThat(data.getFirst().getSelectedRequestContentType()).isEqualTo(contentType);
            Assertions.assertThat(data.getFirst().getPayloadFormat()).isEqualTo(payloadFormat);
            Assertions.assertThat(data.getFirst().getPayload()).isNotBlank();
        }
    }

    @Test
    void shouldHaveContentWhenContentNotNull() {
        Operation operation = new Operation();
        RequestBody requestBody = new RequestBody();
        requestBody.setContent(new Content());
        operation.setRequestBody(requestBody);

        Assertions.assertThat(FuzzingDataFactory.hasContent(operation)).isTrue();
    }

    @Test
    void shouldNotHaveContentWhenContentIsNull() {
        Operation operation = new Operation();
        RequestBody requestBody = new RequestBody();
        operation.setRequestBody(requestBody);

        Assertions.assertThat(FuzzingDataFactory.hasContent(operation)).isFalse();
    }

    @Test
    void shouldNotHaveContentWhenRequestBodyIsNull() {
        Operation operation = new Operation();

        Assertions.assertThat(FuzzingDataFactory.hasContent(operation)).isFalse();
    }

    @Test
    void shouldPickUpPathLevelParamsForGet() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/v1/tenants/{tenant_id}/resources/{id}",
                "src/test/resources/petstore-path-level-params.json");
        List<FuzzingData> getData = dataList.stream().filter(d -> d.getMethod() == HttpMethod.GET).toList();

        Assertions.assertThat(getData).isNotEmpty();
        FuzzingData first = getData.getFirst();
        Assertions.assertThat(first.getPayload()).contains("tenant_id").contains("id");
    }

    @Test
    void shouldPickUpPathLevelParamsForDelete() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/v1/tenants/{tenant_id}/resources/{id}",
                "src/test/resources/petstore-path-level-params.json");
        List<FuzzingData> deleteData = dataList.stream().filter(d -> d.getMethod() == HttpMethod.DELETE).toList();

        Assertions.assertThat(deleteData).isNotEmpty();
        FuzzingData first = deleteData.getFirst();
        Assertions.assertThat(first.getPayload()).contains("tenant_id").contains("id");
    }

    @Test
    void shouldPickUpPathLevelParamsForPut() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/v1/tenants/{tenant_id}/resources/{id}",
                "src/test/resources/petstore-path-level-params.json");
        List<FuzzingData> putData = dataList.stream().filter(d -> d.getMethod() == HttpMethod.PUT).toList();

        Assertions.assertThat(putData).isNotEmpty();
        FuzzingData first = putData.getFirst();
        Assertions.assertThat(first.getPathParamsPayload()).contains("tenant_id").contains("id");
    }

    @Test
    void shouldPickUpPathLevelHeaders() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/v1/tenants/{tenant_id}/resources/{id}",
                "src/test/resources/petstore-path-level-params.json");
        List<FuzzingData> getData = dataList.stream().filter(d -> d.getMethod() == HttpMethod.GET).toList();

        Assertions.assertThat(getData).isNotEmpty();
        Set<CatsHeader> headers = getData.getFirst().getHeaders();
        Assertions.assertThat(headers).anyMatch(h -> "X-Tenant-Header".equals(h.getName()));
    }

    @Test
    void shouldOverridePathLevelParamWithOperationLevelParam() throws Exception {
        List<FuzzingData> dataList = setupFuzzingData("/v1/tenants/{tenant_id}/resources/{id}/details",
                "src/test/resources/petstore-path-level-params.json");
        List<FuzzingData> getData = dataList.stream().filter(d -> d.getMethod() == HttpMethod.GET).toList();

        Assertions.assertThat(getData).isNotEmpty();
        FuzzingData first = getData.getFirst();
        // The operation overrides "id" (path param) with uuid format; tenant_id inherited from path level
        Assertions.assertThat(first.getPayload()).contains("tenant_id").contains("id");
        // Also has the operation-level query param "verbose"
        Assertions.assertThat(first.getPayload()).contains("verbose");
    }

    @Test
    void shouldMergeParametersWhenPathItemHasParamsAndOperationHasNone() {
        PathItem pathItem = new PathItem();
        Parameter pathParam = new Parameter().name("tenant_id").in("path");
        pathItem.setParameters(List.of(pathParam));

        Operation operation = new Operation();

        List<Parameter> merged = fuzzingDataFactory.mergeParameters(pathItem, operation);
        Assertions.assertThat(merged).hasSize(1);
        Assertions.assertThat(merged.getFirst().getName()).isEqualTo("tenant_id");
    }

    @Test
    void shouldMergeParametersWhenOperationHasParamsAndPathItemHasNone() {
        PathItem pathItem = new PathItem();

        Operation operation = new Operation();
        Parameter opParam = new Parameter().name("verbose").in("query");
        operation.setParameters(List.of(opParam));

        List<Parameter> merged = fuzzingDataFactory.mergeParameters(pathItem, operation);
        Assertions.assertThat(merged).hasSize(1);
        Assertions.assertThat(merged.getFirst().getName()).isEqualTo("verbose");
    }

    @Test
    void shouldMergeParametersOperationOverridesPathLevel() {
        PathItem pathItem = new PathItem();
        Parameter pathParam = new Parameter().name("id").in("path").required(true);
        pathParam.setSchema(new Schema<>().type("integer"));
        pathItem.setParameters(List.of(pathParam));

        Operation operation = new Operation();
        Parameter opParam = new Parameter().name("id").in("path").required(true);
        opParam.setSchema(new Schema<>().type("string").format("uuid"));
        operation.setParameters(List.of(opParam));

        List<Parameter> merged = fuzzingDataFactory.mergeParameters(pathItem, operation);
        Assertions.assertThat(merged).hasSize(1);
        Assertions.assertThat(merged.getFirst().getSchema().getFormat()).isEqualTo("uuid");
    }

    @Test
    void shouldMergeParametersCombineNonOverlapping() {
        PathItem pathItem = new PathItem();
        Parameter pathParam1 = new Parameter().name("tenant_id").in("path");
        Parameter pathParam2 = new Parameter().name("id").in("path");
        pathItem.setParameters(List.of(pathParam1, pathParam2));

        Operation operation = new Operation();
        Parameter opParam = new Parameter().name("verbose").in("query");
        operation.setParameters(List.of(opParam));

        List<Parameter> merged = fuzzingDataFactory.mergeParameters(pathItem, operation);
        Assertions.assertThat(merged).hasSize(3);
        Assertions.assertThat(merged).extracting(Parameter::getName)
                .containsExactlyInAnyOrder("verbose", "tenant_id", "id");
    }

    @Test
    void shouldMergeParametersSameNameDifferentIn() {
        PathItem pathItem = new PathItem();
        Parameter pathParam = new Parameter().name("id").in("path");
        pathItem.setParameters(List.of(pathParam));

        Operation operation = new Operation();
        Parameter opParam = new Parameter().name("id").in("query");
        operation.setParameters(List.of(opParam));

        List<Parameter> merged = fuzzingDataFactory.mergeParameters(pathItem, operation);
        Assertions.assertThat(merged).hasSize(2);
    }

    @Test
    void shouldExtractQueryParameterSerializationWithOpenApiDefaults() {
        Parameter defaultQueryParam = new Parameter().name("severity").in("query");
        Parameter commaSeparatedQueryParam = new Parameter().name("status").in("query")
                .style(Parameter.StyleEnum.FORM).explode(false);
        Parameter spaceDelimitedQueryParam = new Parameter().name("tags").in("query")
                .style(Parameter.StyleEnum.SPACEDELIMITED);
        Parameter pathParam = new Parameter().name("id").in("path");

        Map<String, QueryParameterSerialization> result = fuzzingDataFactory.extractQueryParameterSerializations(
                List.of(defaultQueryParam, commaSeparatedQueryParam, spaceDelimitedQueryParam, pathParam));

        Assertions.assertThat(result)
                .containsEntry("severity", new QueryParameterSerialization("form", true))
                .containsEntry("status", new QueryParameterSerialization("form", false))
                .containsEntry("tags", new QueryParameterSerialization("spaceDelimited", false))
                .doesNotContainKey("id");
    }

    @Test
    void shouldNotLeakPostExampleIntoGetQueryParams() throws Exception {
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(false, false, false, true));
        List<FuzzingData> dataList = setupFuzzingData("/api/products", "src/test/resources/cross-operation-example-leak.yml");

        List<FuzzingData> getDataList = dataList.stream().filter(d -> d.getMethod() == HttpMethod.GET).toList();
        Assertions.assertThat(getDataList).isNotEmpty();

        FuzzingData getData = getDataList.getFirst();
        String payload = getData.getPayload();

        String postLongExample = "images,variantParameters,allCategories,flags";

        Assertions.assertThat(JsonUtils.getVariableFromJson(payload, "$.include")).asString().isEqualTo("images");
        Assertions.assertThat(JsonUtils.getVariableFromJson(payload, "$.supplierGuid")).asString().isNotEqualTo(postLongExample);
        Assertions.assertThat(JsonUtils.getVariableFromJson(payload, "$.brandName")).asString().isNotEqualTo(postLongExample);
        Assertions.assertThat(JsonUtils.getVariableFromJson(payload, "$.changeTimeFrom")).asString().isNotEqualTo(postLongExample);
    }

    @Test
    void shouldGenerateQueryParamFuzzingDataForBodylessPostAndPutOperations() {
        Parameter bidTypeId = new Parameter().name("bidTypeId").in("query").required(false)
                .schema(new Schema<>().type("array").items(new Schema<>().type("string").example("OPEN")));
        Parameter year = new Parameter().name("year").in("query").required(false)
                .schema(new Schema<>().type("integer").example(2025));
        ApiResponses responses = new ApiResponses().addApiResponse("200", new ApiResponse());
        Operation postOp = new Operation().operationId("activeAwardsPost")
                .parameters(List.of(bidTypeId, year)).responses(responses);
        Operation putOp = new Operation().operationId("activeAwardsPut")
                .parameters(List.of(year)).responses(responses);
        PathItem pathItem = new PathItem().post(postOp).put(putOp);
        OpenAPI openAPI = new OpenAPI();
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.setOpenAPI(openAPI);
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);

        List<FuzzingData> dataList = fuzzingDataFactory.fromPathItem("/api/activeAwardsCount", pathItem, openAPI);

        Assertions.assertThat(dataList).hasSize(2);
        FuzzingData postData = dataList.stream().filter(d -> d.getMethod() == HttpMethod.POST).findFirst().orElseThrow();
        Assertions.assertThat(FuzzingData.sendsRequestBody(postData)).isFalse();
        Assertions.assertThat(postData.getQueryParams()).containsExactlyInAnyOrder("bidTypeId", "year");
        Assertions.assertThat(postData.getRequestPropertyTypes()).containsKeys("bidTypeId", "year");
        Assertions.assertThat(postData.getPayload()).contains("bidTypeId").contains("year");

        FuzzingData putData = dataList.stream().filter(d -> d.getMethod() == HttpMethod.PUT).findFirst().orElseThrow();
        Assertions.assertThat(FuzzingData.sendsRequestBody(putData)).isFalse();
        Assertions.assertThat(putData.getQueryParams()).containsExactly("year");
    }

    @Test
    void shouldGenerateFuzzingDataForMultipleVendorJsonMediaTypes() {
        Schema<?> recordSchema = new Schema<>().type("object").addProperty("records", new Schema<>().type("string").example("ok"));
        Content content = new Content();
        content.addMediaType("application/vnd.kafka.json.v2+json", new MediaType().schema(recordSchema));
        content.addMediaType("application/vnd.kafka.avro.v2+json", new MediaType().schema(recordSchema));
        content.addMediaType("application/vnd.kafka.binary.v2+json", new MediaType().schema(recordSchema));
        RequestBody requestBody = new RequestBody().content(content).required(true);
        Operation postOp = new Operation().operationId("produceRecords").requestBody(requestBody)
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        PathItem pathItem = new PathItem().post(postOp);
        OpenAPI openAPI = new OpenAPI();
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.setOpenAPI(openAPI);
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);

        List<FuzzingData> dataList = fuzzingDataFactory.fromPathItem("/topics/test", pathItem, openAPI);

        Assertions.assertThat(dataList)
                .extracting(FuzzingData::getSelectedRequestContentType)
                .containsExactly(
                        "application/vnd.kafka.json.v2+json",
                        "application/vnd.kafka.avro.v2+json",
                        "application/vnd.kafka.binary.v2+json");
    }

    @Test
    void shouldGenerateFlatStringArraysForOpenApi31ArrayQueryParameters() throws Exception {
        String openApiJson = """
                {
                  "openapi": "3.1.0",
                  "info": { "title": "Pet Shelter API", "version": "1.0.0" },
                  "paths": {
                    "/shelters/{shelterId}/pets": {
                      "get": {
                        "operationId": "listShelterPets",
                        "parameters": [
                          {
                            "name": "shelterId",
                            "in": "path",
                            "required": true,
                            "schema": { "type": "string" }
                          },
                          {
                            "name": "species",
                            "in": "query",
                            "required": false,
                            "schema": {
                              "type": "array",
                              "items": {
                                "type": "string",
                                "enum": ["CAT", "DOG", "LIZARD"]
                              }
                            }
                          },
                          {
                            "name": "status",
                            "in": "query",
                            "required": false,
                            "schema": {
                              "type": "array",
                              "items": {
                                "type": "string",
                                "enum": ["AVAILABLE", "PENDING", "ADOPTED"]
                              }
                            }
                          }
                        ],
                        "responses": {
                          "200": { "description": "OK" }
                        }
                      }
                    }
                  }
                }
                """;
        var tempContract = Files.createTempFile("openapi31-array-query", ".json");
        Files.writeString(tempContract, openApiJson);
        try {
            List<FuzzingData> dataList = setupFuzzingData("/shelters/{shelterId}/pets", tempContract.toString());
            Assertions.assertThat(dataList).hasSize(1);
            String payload = dataList.getFirst().getPayload();
            JsonNode root = new ObjectMapper().readTree(payload);
            Assertions.assertThat(root.get("species").isArray()).isTrue();
            Assertions.assertThat(root.get("species").get(0).isTextual()).isTrue();
            Assertions.assertThat(root.get("status").isArray()).isTrue();
            Assertions.assertThat(root.get("status").get(0).isTextual()).isTrue();
        } finally {
            Files.deleteIfExists(tempContract);
        }
    }

    @Test
    void shouldHandleUnresolvedPathItemRefWildcardMediaTypeAndParameterRefs() {
        OpenAPI openAPI = new OpenAPI();
        PathItem badRefItem = new PathItem().$ref("#/paths/nonExistent");
        catsGlobalContext.setOpenAPI(openAPI);
        Assertions.assertThat(fuzzingDataFactory.fromPathItem("/bad-ref", badRefItem, openAPI)).isEmpty();

        Parameter refParam = new Parameter().$ref("#/components/parameters/MissingParam");
        PathItem pathWithRefParam = new PathItem().parameters(List.of(refParam));
        Operation opWithWildcard = new Operation()
                .requestBody(new RequestBody().content(new Content().addMediaType("*/*", new MediaType().schema(
                        new Schema<>().anyOf(List.of(new Schema<>().type("string")))))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        PathItem wildcardItem = new PathItem().post(opWithWildcard);
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        Assertions.assertThat(fuzzingDataFactory.mergeParameters(pathWithRefParam, new Operation())).hasSize(1);
        Assertions.assertThat(fuzzingDataFactory.fromPathItem("/wildcard", wildcardItem, openAPI)).isNotEmpty();
    }

    @Test
    void shouldKeepSingleElementForUniqueItemsTopLevelArrayAndSeparateSameNamePathAndQueryParams() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();
        Schema<?> itemSchema = new Schema<>().type("object").addProperty("name", new Schema<>().type("string"));
        catsGlobalContext.getSchemaMap().put("Identity", itemSchema);
        Schema<?> uniqueArraySchema = new Schema<>().type("array").uniqueItems(true).items(new Schema<>().$ref("#/components/schemas/Identity"));

        Operation putOp = new Operation()
                .requestBody(new RequestBody().content(new Content().addMediaType("application/json", new MediaType().schema(uniqueArraySchema))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> putData = fuzzingDataFactory.fromPathItem("/identities", new PathItem().put(putOp), openAPI);
        Assertions.assertThat(putData).isNotEmpty();
        Assertions.assertThat(JsonUtils.parseAsJsonElement(putData.getFirst().getPayload()).getAsJsonArray()).hasSize(1);

        Parameter queryType = new Parameter().name("type").in("query")
                .schema(new Schema<>().type("array").items(new Schema<>().type("string")));
        Parameter pathType = new Parameter().name("type").in("path").required(true)
                .schema(new Schema<>().type("string")._enum(List.of("xlsx", "mail")));
        Operation getOp = new Operation()
                .parameters(List.of(queryType, pathType))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> getData = fuzzingDataFactory.fromPathItem("/reports/events/{type}", new PathItem().get(getOp), openAPI);
        Assertions.assertThat(getData).isNotEmpty();
        FuzzingData result = getData.getFirst();
        JsonObject payload = JsonUtils.parseAsJsonElement(result.getPayload()).getAsJsonObject();
        Assertions.assertThat(payload.get("type").getAsString()).isIn("xlsx", "mail");
        String querySlot = result.queryParamPayloadKey("type");
        Assertions.assertThat(querySlot).isNotEqualTo("type");
        Assertions.assertThat(payload.get(querySlot).isJsonArray()).isTrue();
        Assertions.assertThat(result.getQueryParams()).containsExactly("type");
        Assertions.assertThat(result.isQueryParam("type")).isFalse();
        Assertions.assertThat(result.isQueryParam(querySlot)).isTrue();
        Assertions.assertThat(result.getAllRequiredFields()).contains("type").doesNotContain(querySlot);
    }

    @Test
    void shouldSeparateIncompatibleRequiredSameNamePathAndQueryParamsForGetAndPost() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        String yaml = """
                openapi: 3.0.3
                info:
                  title: Same Name Path And Query
                  version: "1.0"
                paths:
                  /items/{id}:
                    get:
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema:
                            type: integer
                            minimum: 10
                            maximum: 20
                        - name: id
                          in: query
                          required: true
                          schema:
                            type: string
                            format: uuid
                      responses:
                        "200":
                          description: ok
                    post:
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema:
                            type: integer
                            minimum: 10
                            maximum: 20
                        - name: id
                          in: query
                          required: true
                          schema:
                            type: string
                            enum: [Q_ONLY]
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              type: object
                              required: [name]
                              properties:
                                name:
                                  type: string
                      responses:
                        "200":
                          description: ok
                """;
        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(yaml);
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/items/{id}", openAPI.getPaths().get("/items/{id}"), openAPI);
        FuzzingData getData = results.stream().filter(d -> d.getMethod() == HttpMethod.GET).findFirst().orElseThrow();
        JsonObject getPayload = JsonUtils.parseAsJsonElement(getData.getPayload()).getAsJsonObject();
        String getQuerySlot = getData.queryParamPayloadKey("id");
        Assertions.assertThat(getQuerySlot).isNotEqualTo("id");
        Assertions.assertThat(getPayload.get("id").getAsInt()).isBetween(10, 20);
        Assertions.assertThat(getPayload.get(getQuerySlot).getAsString())
                .matches("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
        Assertions.assertThat(getData.getAllRequiredFields()).contains("id", getQuerySlot);

        FuzzingData postData = results.stream().filter(d -> d.getMethod() == HttpMethod.POST).findFirst().orElseThrow();
        JsonObject postPathParams = JsonUtils.parseAsJsonElement(postData.getPathParamsPayload()).getAsJsonObject();
        String postQuerySlot = postData.queryParamPayloadKey("id");
        Assertions.assertThat(postQuerySlot).isNotEqualTo("id");
        Assertions.assertThat(postPathParams.get("id").getAsInt()).isBetween(10, 20);
        Assertions.assertThat(postPathParams.get(postQuerySlot).getAsString()).isEqualTo("Q_ONLY");
    }

    @Test
    void shouldGenerateRequestBodyPayloadsForDeleteAndGetOperationsWithDeclaredRequestBody() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();
        Schema<?> bodySchema = new Schema<>().type("object")
                .required(List.of("reason"))
                .addProperty("reason", new Schema<>().type("string"));
        RequestBody reqBody = new RequestBody().required(true)
                .content(new Content().addMediaType("application/json", new MediaType().schema(bodySchema)));
        Parameter idParam = new Parameter().name("id").in("path").required(true).schema(new Schema<>().type("integer"));

        Operation deleteOp = new Operation().parameters(List.of(idParam)).requestBody(reqBody)
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        Operation getOp = new Operation().parameters(List.of(idParam)).requestBody(reqBody)
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/items/{id}", new PathItem().delete(deleteOp).get(getOp), openAPI);
        Assertions.assertThat(results).hasSize(2);
        for (FuzzingData item : results) {
            Assertions.assertThat(item.sendsRequestBody()).isTrue();
            Assertions.assertThat(item.isRequestBodyRequired()).isTrue();
            Assertions.assertThat(item.getPayload()).contains("\"reason\"");
            Assertions.assertThat(item.getPathParamsPayload()).contains("\"id\"");
        }
    }

    @Test
    void shouldCoerceNormalizeValidateMediaTypeExamplesAndResolveRefHeaders() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();
        catsGlobalContext.getExampleMap().put("WebhookEx", new Example().value(Map.of("event", "order.created")));

        Schema<?> webhookSchema = new Schema<>().type("object")
                .required(List.of("event"))
                .addProperty("event", new Schema<>().type("string"));
        MediaType refExampleMedia = new MediaType().schema(webhookSchema)
                .example(Map.of("$ref", "#/components/examples/WebhookEx/value"));
        Operation refExampleOp = new Operation()
                .requestBody(new RequestBody().required(true).content(new Content().addMediaType("application/json", refExampleMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> refExData = fuzzingDataFactory.fromPathItem("/webhooks", new PathItem().post(refExampleOp), openAPI);
        Assertions.assertThat(refExData.getFirst().getPayload()).contains("\"event\":\"order.created\"");

        Schema<?> timesheetArray = new Schema<>().type("array")
                .items(new Schema<>().type("object").addProperty("id", new Schema<>().type("string")));
        MediaType stringifiedArrayMedia = new MediaType().schema(timesheetArray).example("[{\"id\":\"ts-1\"}]");
        Operation xeroOp = new Operation()
                .requestBody(new RequestBody().required(true).content(new Content().addMediaType("application/json", stringifiedArrayMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> xeroData = fuzzingDataFactory.fromPathItem("/timesheets", new PathItem().post(xeroOp), openAPI);
        Assertions.assertThat(JsonUtils.parseAsJsonElement(xeroData.getFirst().getPayload()).isJsonArray()).isTrue();

        Schema<?> payoutSchema = new Schema<>().type("object")
                .required(List.of("dateOfBirth"))
                .addProperty("dateOfBirth", new Schema<>().type("string").format("date"));
        MediaType dateExampleMedia = new MediaType().schema(payoutSchema)
                .example(Map.of("dateOfBirth", "1990-01-01T00:00:00.000+00:00"));
        Operation payoutOp = new Operation()
                .requestBody(new RequestBody().required(true).content(new Content().addMediaType("application/json", dateExampleMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> payoutData = fuzzingDataFactory.fromPathItem("/payout", new PathItem().post(payoutOp), openAPI);
        Assertions.assertThat(payoutData.getFirst().getPayload()).contains("\"dateOfBirth\":\"1990-01-01\"");

        Schema<?> patchObjSchema = new Schema<>().type("object")
                .required(List.of("op"))
                .addProperty("op", new Schema<>().type("string"));
        MediaType mismatchedArrayExample = new MediaType().schema(patchObjSchema)
                .example(List.of(Map.of("op", "replace")));
        Operation patchOp = new Operation()
                .requestBody(new RequestBody().required(true).content(new Content().addMediaType("application/json", mismatchedArrayExample)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> patchData = fuzzingDataFactory.fromPathItem("/patch", new PathItem().patch(patchOp), openAPI);
        Assertions.assertThat(JsonUtils.parseAsJsonElement(patchData.getFirst().getPayload()).isJsonObject()).isTrue();

        catsGlobalContext.getSchemaMap().put("EtagHeader", new Schema<>().type("string").pattern("^etag-[0-9]{4}$"));
        Parameter refHeader = new Parameter().name("If-None-Match").in("header")
                .schema(new Schema<>().$ref("#/components/schemas/EtagHeader"));
        Operation headerOp = new Operation().parameters(List.of(refHeader))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> headerData = fuzzingDataFactory.fromPathItem("/cfg", new PathItem().get(headerOp), openAPI);
        Assertions.assertThat(headerData.getFirst().getHeaders())
                .anySatisfy(h -> Assertions.assertThat(h.getValue()).matches("^etag-[0-9]{4}$"));

        Schema<?> readOnlyReqSchema = new Schema<>().type("object")
                .required(List.of("id", "name"))
                .addProperty("id", new Schema<>().type("string").readOnly(true))
                .addProperty("name", new Schema<>().type("string"));
        MediaType roExampleMedia = new MediaType().schema(readOnlyReqSchema).example(Map.of("name", "kept-example"));
        Operation roOp = new Operation()
                .requestBody(new RequestBody().required(true).content(new Content().addMediaType("application/json", roExampleMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> roData = fuzzingDataFactory.fromPathItem("/ro-example", new PathItem().post(roOp), openAPI);
        Assertions.assertThat(roData.getFirst().getPayload()).contains("\"name\":\"kept-example\"");

        Schema<?> emptyObj = new Schema<>().type("object");
        Operation optionsWithBody = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", new MediaType().schema(emptyObj))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> optData = fuzzingDataFactory.fromPathItem("/appClients", new PathItem().options(optionsWithBody), openAPI);
        Assertions.assertThat(optData).hasSize(1);
        Assertions.assertThat(optData.getFirst().sendsRequestBody()).isTrue();

        Schema<?> allOfObj = new Schema<>().allOf(List.of(new Schema<>().type("object")
                .addProperty("title", new Schema<>().type("string"))));
        MediaType pathStrExample = new MediaType().schema(allOfObj).example("/home-api/assets/example.json#requestBody");
        Operation xtrfOp = new Operation()
                .requestBody(new RequestBody().required(true).content(new Content().addMediaType("application/json", pathStrExample)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> xtrfData = fuzzingDataFactory.fromPathItem("/invoices", new PathItem().post(xtrfOp), openAPI);
        Assertions.assertThat(JsonUtils.parseAsJsonElement(xtrfData.getFirst().getPayload()).isJsonObject()).isTrue();
    }

    @Test
    void shouldResolveDiscriminatorSubtypeRequiredFieldsPerMediaTypeExample() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();

        Schema<?> vehicleBase = new Schema<>().type("object")
                .required(List.of("kind"))
                .addProperty("kind", new Schema<>().type("string")._enum(List.of("CAR", "BIKE", "TRUCK")))
                .discriminator(new io.swagger.v3.oas.models.media.Discriminator()
                        .propertyName("kind")
                        .mapping(Map.of(
                                "CAR", "#/components/schemas/CarDetails",
                                "BIKE", "#/components/schemas/BikeDetails",
                                "TRUCK", "#/components/schemas/TruckDetails")));

        Schema<?> engineSpec = new Schema<>().type("object")
                .required(List.of("displacement"))
                .addProperty("displacement", new Schema<>().type("integer"));
        Schema<?> carDetails = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/VehiclePayload"),
                new Schema<>().type("object")
                        .required(List.of("vin", "seats", "year"))
                        .addProperty("vin", new Schema<>().type("string"))
                        .addProperty("seats", new Schema<>().type("integer"))
                        .addProperty("year", new Schema<>().type("integer"))
                        .addProperty("engine", engineSpec)));

        Schema<?> bikeDetails = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/VehiclePayload"),
                new Schema<>().type("object")
                        .addProperty("frameMaterial", new Schema<>().type("string"))));

        Schema<?> trailerSpec = new Schema<>().type("object")
                .required(List.of("axles", "length"))
                .addProperty("axles", new Schema<>().type("integer"))
                .addProperty("length", new Schema<>().type("integer"));
        Schema<?> truckDetails = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/VehiclePayload"),
                new Schema<>().type("object")
                        .addProperty("fleetCode", new Schema<>().type("string"))
                        .addProperty("trailer", trailerSpec)));

        Schema<?> registrationReq = new Schema<>().type("object")
                .required(List.of("vehicle"))
                .addProperty("vehicle", new Schema<>().$ref("#/components/schemas/VehiclePayload"));

        catsGlobalContext.getSchemaMap().put("VehiclePayload", vehicleBase);
        catsGlobalContext.getSchemaMap().put("CarDetails", carDetails);
        catsGlobalContext.getSchemaMap().put("BikeDetails", bikeDetails);
        catsGlobalContext.getSchemaMap().put("TruckDetails", truckDetails);
        catsGlobalContext.getSchemaMap().put("RegistrationReq", registrationReq);

        MediaType mediaType = new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/RegistrationReq"))
                .examples(Map.of(
                        "car", new Example().value(Map.of("vehicle", Map.of(
                                "kind", "CAR", "vin", "1HGCM82633A004352", "seats", 5, "year", 2026,
                                "engine", Map.of("displacement", 2000)))),
                        "bike", new Example().value(Map.of("vehicle", Map.of(
                                "kind", "BIKE", "frameMaterial", "carbon"))),
                        "truck", new Example().value(Map.of("vehicle", Map.of(
                                "kind", "TRUCK", "fleetCode", "FL-42")))));

        Operation op = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", mediaType)))
                .responses(new ApiResponses().addApiResponse("201", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/registrations", new PathItem().post(op), openAPI);
        Assertions.assertThat(results).hasSize(3);

        FuzzingData carData = results.stream().filter(d -> d.getPayload().contains("\"CAR\"")).findFirst().orElseThrow();
        FuzzingData bikeData = results.stream().filter(d -> d.getPayload().contains("\"BIKE\"")).findFirst().orElseThrow();
        FuzzingData truckData = results.stream().filter(d -> d.getPayload().contains("\"TRUCK\"")).findFirst().orElseThrow();

        Assertions.assertThat(carData.getAllRequiredFields())
                .containsExactlyInAnyOrder("vehicle", "vehicle#kind", "vehicle#vin", "vehicle#seats",
                        "vehicle#year", "vehicle#engine#displacement");
        Assertions.assertThat(bikeData.getAllRequiredFields())
                .containsExactlyInAnyOrder("vehicle", "vehicle#kind");
        Assertions.assertThat(truckData.getAllRequiredFields())
                .containsExactlyInAnyOrder("vehicle", "vehicle#kind");
    }

    @Test
    void shouldResolveOneOfAndTopLevelArrayMediaTypeExampleRequiredFields() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();

        Schema<?> emailContact = new Schema<>().type("object")
                .required(List.of("kind", "email"))
                .addProperty("kind", new Schema<>().type("string")._enum(List.of("EMAIL")))
                .addProperty("email", new Schema<>().type("string"));
        Schema<?> smsContact = new Schema<>().type("object")
                .required(List.of("kind", "phone"))
                .addProperty("kind", new Schema<>().type("string")._enum(List.of("SMS")))
                .addProperty("phone", new Schema<>().type("string"));
        Schema<?> contactOneOf = new Schema<>().oneOf(List.of(
                new Schema<>().$ref("#/components/schemas/EmailContact"),
                new Schema<>().$ref("#/components/schemas/SmsContact")));
        Schema<?> notificationReq = new Schema<>().type("object")
                .required(List.of("contact"))
                .addProperty("contact", new Schema<>().$ref("#/components/schemas/ContactOneOf"));

        catsGlobalContext.getSchemaMap().put("EmailContact", emailContact);
        catsGlobalContext.getSchemaMap().put("SmsContact", smsContact);
        catsGlobalContext.getSchemaMap().put("ContactOneOf", contactOneOf);
        catsGlobalContext.getSchemaMap().put("NotificationReq", notificationReq);

        MediaType mediaType = new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/NotificationReq"))
                .examples(Map.of(
                        "email", new Example().value(Map.of("contact", Map.of("kind", "EMAIL", "email", "a@b.com"))),
                        "sms", new Example().value(Map.of("contact", Map.of("kind", "SMS", "phone", "+1234567890")))));
        Operation op = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", mediaType)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/notify", new PathItem().post(op), openAPI);
        FuzzingData emailData = results.stream().filter(d -> d.getPayload().contains("\"EMAIL\"")).findFirst().orElseThrow();
        FuzzingData smsData = results.stream().filter(d -> d.getPayload().contains("\"SMS\"")).findFirst().orElseThrow();

        Assertions.assertThat(emailData.getAllRequiredFields())
                .containsExactlyInAnyOrder("contact", "contact#kind", "contact#email");
        Assertions.assertThat(smsData.getAllRequiredFields())
                .containsExactlyInAnyOrder("contact", "contact#kind", "contact#phone");

        MediaType batchMedia = new MediaType()
                .schema(new Schema<>().type("array").items(new Schema<>().$ref("#/components/schemas/NotificationReq")))
                .example(List.of(Map.of("contact", Map.of("kind", "EMAIL", "email", "a@b.com"))));
        Operation batchOp = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", batchMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> batchResults = fuzzingDataFactory.fromPathItem("/notify/batch", new PathItem().post(batchOp), openAPI);
        Assertions.assertThat(batchResults).hasSize(1);
        Assertions.assertThat(batchResults.getFirst().getAllRequiredFields())
                .containsExactlyInAnyOrder("contact", "contact#kind", "contact#email");
    }

    @Test
    void shouldFallbackWhenMediaTypeExampleViolatesSchemaTypesFormatsOrOneOf() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();

        Schema<?> ticketSchema = new Schema<>().type("object")
                .required(List.of("ticket_type_id", "contacts"))
                .addProperty("ticket_type_id", new Schema<>().type("string"))
                .addProperty("contacts", new Schema<>().type("array").items(
                        new Schema<>().type("object")
                                .required(List.of("listid"))
                                .addProperty("listid", new Schema<>().type("string"))));
        catsGlobalContext.getSchemaMap().put("TicketReq", ticketSchema);

        MediaType badTypedMedia = new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/TicketReq"))
                .example(Map.of(
                        "ticket_type_id", 866,
                        "contacts", List.of(Map.of("listid", 1))));
        Operation ticketOp = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", badTypedMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> ticketResults = fuzzingDataFactory.fromPathItem("/tickets", new PathItem().post(ticketOp), openAPI);
        Assertions.assertThat(ticketResults).hasSize(1);
        String ticketPayload = ticketResults.getFirst().getPayload();
        Assertions.assertThat(JsonUtils.parseAsJsonElement(ticketPayload).getAsJsonObject()
                .get("ticket_type_id").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(JsonUtils.parseAsJsonElement(ticketPayload).getAsJsonObject()
                .getAsJsonArray("contacts").get(0).getAsJsonObject()
                .get("listid").getAsJsonPrimitive().isString()).isTrue();

        Schema<?> partRedact = new Schema<>().type("object")
                .required(List.of("type", "conversation_id"))
                .addProperty("type", new Schema<>().type("string")._enum(List.of("conversation_part")))
                .addProperty("conversation_id", new Schema<>().type("string"));
        Schema<?> sourceRedact = new Schema<>().type("object")
                .required(List.of("type", "source_id"))
                .addProperty("type", new Schema<>().type("string")._enum(List.of("source")))
                .addProperty("source_id", new Schema<>().type("string"));
        Schema<?> redactOneOf = new Schema<>().oneOf(List.of(
                new Schema<>().$ref("#/components/schemas/PartRedact"),
                new Schema<>().$ref("#/components/schemas/SourceRedact")));
        catsGlobalContext.getSchemaMap().put("PartRedact", partRedact);
        catsGlobalContext.getSchemaMap().put("SourceRedact", sourceRedact);
        catsGlobalContext.getSchemaMap().put("RedactReq", redactOneOf);

        MediaType badOneOfMedia = new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/RedactReq"))
                .example(Map.of("type", "conversation_part", "conversation_id", 4737));
        Operation redactOp = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", badOneOfMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> redactResults = fuzzingDataFactory.fromPathItem("/conversations/redact", new PathItem().post(redactOp), openAPI);
        Assertions.assertThat(redactResults)
                .isNotEmpty()
                .noneMatch(d -> d.getPayload().contains("4737"));

        MediaType validMedia = new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/TicketReq"))
                .example(Map.of(
                        "ticket_type_id", "866",
                        "contacts", List.of(Map.of("listid", "1"))));
        Operation validOp = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", validMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> validResults = fuzzingDataFactory.fromPathItem("/tickets/valid", new PathItem().post(validOp), openAPI);
        Assertions.assertThat(validResults).hasSize(1);
        Assertions.assertThat(JsonUtils.getVariableFromJson(validResults.getFirst().getPayload(), "$.ticket_type_id"))
                .hasToString("866");
    }

    @Test
    void shouldResolveCrossPathObjectQueryParameterSchemaAndOneOfQueryParam() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Schema<?> pageSchema = new Schema<>().type("object")
                .addProperty("limit", new Schema<>().type("integer")._default(100))
                .addProperty("offset", new Schema<>().type("integer")._default(0));
        Parameter cardsPage = new Parameter().name("page").in("query").schema(pageSchema);
        Parameter eventsPage = new Parameter().name("page").in("query")
                .schema(new Schema<>().$ref("#/paths/~1cards/get/parameters/0/schema"));
        PathItem cardsPath = new PathItem().get(new Operation()
                .addParametersItem(cardsPage)
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse())));
        PathItem eventsPath = new PathItem().get(new Operation()
                .addParametersItem(eventsPage)
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse())));
        OpenAPI openAPI = new OpenAPI()
                .path("/cards", cardsPath)
                .path("/events", eventsPath);
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        List<FuzzingData> eventsResults = fuzzingDataFactory.fromPathItem("/events", eventsPath, openAPI);
        Assertions.assertThat(eventsResults).hasSize(1);
        JsonObject eventsPayload = JsonUtils.parseAsJsonElement(eventsResults.getFirst().getPayload()).getAsJsonObject();
        Assertions.assertThat(eventsPayload.get("page").isJsonObject()).isTrue();
        Assertions.assertThat(eventsPayload.getAsJsonObject("page").has("limit")).isTrue();
        Assertions.assertThat(eventsPayload.getAsJsonObject("page").has("offset")).isTrue();
    }

    @Test
    void shouldRejectDegenerateEmptyMediaTypeExampleWhenSchemaDeclaresWritableProperties() {
        OpenAPI openAPI = new OpenAPI();
        Schema<?> floorPlan = new Schema<>().type("object")
                .addProperty("name", new Schema<>().type("string"))
                .addProperty("height", new Schema<>().type("number"));
        catsGlobalContext.getSchemaMap().put("FloorPlan", floorPlan);

        MediaType emptyExampleMedia = new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/FloorPlan"))
                .example("{}");
        Operation op = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", emptyExampleMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/floorPlans", new PathItem().post(op), openAPI);
        Assertions.assertThat(results).hasSize(1);
        Assertions.assertThat(results.getFirst().getPayload())
                .isNotEqualTo("{}")
                .contains("\"name\"");
    }

    @Test
    void shouldPreserveEmptyMediaTypeExampleWhenSchemaHasMaxPropertiesZero() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();
        Schema<?> emptyOnly = new Schema<>().type("object")
                .maxProperties(0)
                .addProperty("note", new Schema<>().type("string"));
        catsGlobalContext.getSchemaMap().put("EmptyOnly", emptyOnly);

        MediaType emptyExampleMedia = new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/EmptyOnly"))
                .example("{}");
        Operation op = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", emptyExampleMedia)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/emptyOnly", new PathItem().post(op), openAPI);
        Assertions.assertThat(results).hasSize(1);
        Assertions.assertThat(results.getFirst().getPayload()).isEqualTo("{}");
    }

    @Test
    void shouldFallbackWhenMediaTypeExampleContainsEmbeddedJsonStringForObjectField() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();
        Schema<?> schema = new Schema<>().type("object")
                .required(List.of("options"))
                .addProperty("options", new Schema<>().type("object")
                        .required(List.of("count"))
                        .addProperty("count", new Schema<>().type("integer")));
        catsGlobalContext.getSchemaMap().put("EmbeddedJsonReq", schema);

        MediaType media = new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/EmbeddedJsonReq"))
                .example(Map.of("options", "{\"count\":12}"));
        Operation op = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", media)))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/embedded", new PathItem().post(op), openAPI);
        Assertions.assertThat(results).hasSize(1);
        JsonObject payload = JsonUtils.parseAsJsonElement(results.getFirst().getPayload()).getAsJsonObject();
        Assertions.assertThat(payload.get("options").isJsonObject()).isTrue();
    }

    @Test
    void shouldEmitEmptyJsonObjectRatherThanJsonStringForInlineOpenApi31EmptyExample() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Mockito.when(processingArguments.examplesFlags()).thenReturn(new ProcessingArguments.ExamplesFlags(true, true, true, true));
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        String yaml = """
                openapi: 3.1.0
                info:
                  title: Empty 3.1
                  version: "1.0"
                paths:
                  /empty:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              type: object
                              maxProperties: 0
                              properties:
                                note:
                                  type: string
                              example: {}
                      responses:
                        "200":
                          description: ok
                """;
        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(yaml);
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/empty", openAPI.getPaths().get("/empty"), openAPI);
        Assertions.assertThat(results).hasSize(1);
        Assertions.assertThat(results.getFirst().getPayload()).isEqualTo("{}");
    }

    @Test
    void shouldRejectMediaTypeExampleViolatingNestedDefsConstraint() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Mockito.when(processingArguments.isUseRequestBodyExamples()).thenReturn(true);
        String yaml = """
                openapi: 3.1.0
                info:
                  title: Defs Strict Validation
                  version: "1.0"
                paths:
                  /boxes:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/Box'
                            example:
                              count: 1
                      responses:
                        "200":
                          description: ok
                components:
                  schemas:
                    Box:
                      type: object
                      required:
                        - count
                      $defs:
                        min12:
                          type: integer
                          minimum: 12
                      properties:
                        count:
                          $ref: '#/components/schemas/Box/$defs/min12'
                """;
        OpenAPI openAPI = new OpenAPIV3Parser().readContents(yaml, null, null).getOpenAPI();
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());
        catsGlobalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(yaml).orElseThrow());

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/boxes", openAPI.getPaths().get("/boxes"), openAPI);
        Assertions.assertThat(results).hasSize(1);
        int count = JsonUtils.parseAsJsonElement(results.getFirst().getPayload()).getAsJsonObject().get("count").getAsInt();
        Assertions.assertThat(count).isGreaterThanOrEqualTo(12);
    }

    @Test
    void shouldMergeSiblingRequiredFieldsFromMediaTypeRefSchema() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();
        Schema<?> account = new Schema<>().type("object")
                .addProperty("name", new Schema<>().type("string"))
                .addProperty("description", new Schema<>().type("string"));
        catsGlobalContext.getSchemaMap().put("AccountBodyRef", account);

        Schema<?> mediaSchema = new Schema<>().$ref("#/components/schemas/AccountBodyRef");
        mediaSchema.setRequired(List.of("name"));
        Operation op = new Operation()
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", new MediaType().schema(mediaSchema))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/accounts", new PathItem().post(op), openAPI);
        Assertions.assertThat(results).hasSize(1);
        Assertions.assertThat(results.getFirst().getAllRequiredFields()).contains("name");
    }

    @Test
    void shouldNotOverwriteContractSchemasWhenBodylessOperationRunsWithReservedSchemaNames() {
        String yaml = """
                openapi: 3.1.0
                info:
                  title: Reserved Schema Names
                  version: "1.0"
                paths:
                  /reserved:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/__cats_empty_body__'
                      responses:
                        "200":
                          description: ok
                  /bodyless:
                    post:
                      responses:
                        "200":
                          description: ok
                components:
                  schemas:
                    empty_body:
                      type: object
                      properties:
                        first:
                          type: string
                          example: ok
                    __cats_empty_body__:
                      type: object
                      required: [reserved]
                      properties:
                        reserved:
                          type: string
                          example: valid
                """;
        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(yaml);
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        List<FuzzingData> first = fuzzingDataFactory.fromPathItem("/reserved", openAPI.getPaths().get("/reserved"), openAPI);
        List<FuzzingData> bodyless = fuzzingDataFactory.fromPathItem("/bodyless", openAPI.getPaths().get("/bodyless"), openAPI);
        List<FuzzingData> second = fuzzingDataFactory.fromPathItem("/reserved", openAPI.getPaths().get("/reserved"), openAPI);

        Assertions.assertThat(first.getFirst().getPayload()).isEqualTo("{\"reserved\":\"valid\"}");
        Assertions.assertThat(bodyless.getFirst().getPayload()).isEqualTo("{}");
        Assertions.assertThat(second.getFirst().getPayload()).isEqualTo("{\"reserved\":\"valid\"}");
    }

    @Test
    void shouldEnforceOpenApi31RefSiblingConstraintsAndNullOnlySchemasInStrictValidation() {
        String yaml = """
                openapi: 3.1.0
                info:
                  title: Sibling And Null Only
                  version: "1.0"
                paths:
                  /sibling:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            example:
                              count: 2
                            schema:
                              type: object
                              required: [count]
                              properties:
                                count:
                                  $ref: '#/components/schemas/MinOne'
                                  minimum: 12
                      responses:
                        "200":
                          description: ok
                  /null-oneof:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            example:
                              status: 12
                            schema:
                              type: object
                              required: [status]
                              properties:
                                status:
                                  oneOf:
                                    - type: "null"
                      responses:
                        "200":
                          description: ok
                  /const-null:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            example:
                              status: "wrong"
                            schema:
                              $ref: '#/components/schemas/ConstNullPayload'
                      responses:
                        "200":
                          description: ok
                components:
                  schemas:
                    MinOne:
                      type: integer
                      minimum: 1
                    ConstNullPayload:
                      type: object
                      required: [status]
                      properties:
                        status:
                          const: null
                """;
        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(yaml);
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        List<FuzzingData> sibling = fuzzingDataFactory.fromPathItem("/sibling", openAPI.getPaths().get("/sibling"), openAPI);
        int count = JsonUtils.parseAsJsonElement(sibling.getFirst().getPayload()).getAsJsonObject().get("count").getAsInt();
        Assertions.assertThat(count).isGreaterThanOrEqualTo(12);

        List<FuzzingData> nullOneOf = fuzzingDataFactory.fromPathItem("/null-oneof", openAPI.getPaths().get("/null-oneof"), openAPI);
        JsonElement oneOfStatus = JsonUtils.parseAsJsonElement(nullOneOf.getFirst().getPayload()).getAsJsonObject().get("status");
        Assertions.assertThat(oneOfStatus).isNotNull();
        Assertions.assertThat(oneOfStatus.isJsonNull()).isTrue();

        List<FuzzingData> constNull = fuzzingDataFactory.fromPathItem("/const-null", openAPI.getPaths().get("/const-null"), openAPI);
        JsonElement constStatus = JsonUtils.parseAsJsonElement(constNull.getFirst().getPayload()).getAsJsonObject().get("status");
        Assertions.assertThat(constStatus).isNotNull();
        Assertions.assertThat(constStatus.isJsonNull()).isTrue();
    }

    @Test
    void shouldSendQueryParametersDeclaredTwiceOnlyOnce() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        String yaml = """
                openapi: 3.0.3
                info: {title: t, version: '1'}
                paths:
                  /tags/{tag}:
                    get:
                      parameters:
                        - {name: tag, in: path, required: true, schema: {type: string, enum: [PATH]}}
                        - {name: tag, in: query, required: true, schema: {type: string, enum: [FIRST]}}
                        - {name: tag, in: query, required: true, schema: {type: string, enum: [SECOND]}}
                        - {name: q, in: query, required: true, schema: {type: string, enum: [FIRST]}}
                        - {name: q, in: query, required: true, schema: {type: string, enum: [SECOND]}}
                      responses: {'200': {description: ok}}
                """;
        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(yaml);
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        FuzzingData data = fuzzingDataFactory.fromPathItem("/tags/{tag}", openAPI.getPaths().get("/tags/{tag}"), openAPI).getFirst();
        JsonObject payload = JsonUtils.parseAsJsonElement(data.getPayload()).getAsJsonObject();

        Assertions.assertThat(payload.keySet()).containsExactlyInAnyOrder("tag", "q", data.queryParamPayloadKey("tag"));
        Assertions.assertThat(payload.get("tag").getAsString()).isEqualTo("PATH");
        Assertions.assertThat(payload.get("q").getAsString()).isEqualTo("FIRST");
        Assertions.assertThat(payload.get(data.queryParamPayloadKey("tag")).getAsString()).isEqualTo("FIRST");
    }

    @Test
    void shouldPreserveCollidingQueryParamAndDefaultUntypedParameterSchemasToString() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        catsGlobalContext.setOpenAPI(openAPI);

        Parameter pathListId = new Parameter().name("list_id").in("path").required(true).schema(new Schema<>().type("string"));
        Parameter queryListId = new Parameter().name("list_id").in("query").required(true).schema(new Schema<>().type("integer"));
        Parameter untypedKey = new Parameter().name("public_key").in("query").required(true).schema(new Schema<>());
        Schema<?> bodySchema = new Schema<>().type("object").addProperty("name", new Schema<>().type("string"));
        Operation patchOp = new Operation()
                .parameters(List.of(pathListId, queryListId, untypedKey))
                .requestBody(new RequestBody().required(true)
                        .content(new Content().addMediaType("application/json", new MediaType().schema(bodySchema))))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/lists/{list_id}", new PathItem().patch(patchOp), openAPI);
        Assertions.assertThat(results).hasSize(1);
        FuzzingData data = results.getFirst();
        Assertions.assertThat(data.getQueryParams()).contains("list_id", "public_key");
        JsonObject pathParams = JsonUtils.parseAsJsonElement(data.getPathParamsPayload()).getAsJsonObject();
        Assertions.assertThat(pathParams.get("list_id").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(pathParams.get(data.queryParamPayloadKey("list_id")).getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(pathParams.get("public_key").getAsJsonPrimitive().isString()).isTrue();

        Parameter pathToken = new Parameter().name("token").in("path").required(true).schema(new Schema<>().type("string"));
        Parameter queryToken = new Parameter().name("token").in("query").required(true).schema(new Schema<>().type("string"));
        Operation getOp = new Operation()
                .parameters(List.of(pathToken, queryToken))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> getResults = fuzzingDataFactory.fromPathItem("/tokens/{token}", new PathItem().get(getOp), openAPI);
        Assertions.assertThat(getResults).hasSize(1);
        Assertions.assertThat(getResults.getFirst().getQueryParams()).contains("token");
        Assertions.assertThat(getResults.getFirst().getAllRequiredFields())
                .contains("token", getResults.getFirst().queryParamPayloadKey("token"));

        Parameter unconstrainedPath = new Parameter().name("tag").in("path").required(true).schema(new Schema<>().type("string"));
        Parameter optionalArrayQuery = new Parameter().name("tag").in("query").required(false)
                .schema(new Schema<>().type("array").items(new Schema<>().type("string")));
        Operation arrayCollisionOp = new Operation()
                .parameters(List.of(unconstrainedPath, optionalArrayQuery))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        List<FuzzingData> collisionResults = fuzzingDataFactory.fromPathItem("/tags/{tag}", new PathItem().get(arrayCollisionOp), openAPI);
        Assertions.assertThat(collisionResults).hasSize(1);
        FuzzingData tagData = collisionResults.getFirst();
        JsonObject tagPayload = JsonUtils.parseAsJsonElement(tagData.getPayload()).getAsJsonObject();
        Assertions.assertThat(tagPayload.get("tag").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(tagPayload.get(tagData.queryParamPayloadKey("tag")).isJsonArray()).isTrue();
        Assertions.assertThat(tagData.getQueryParams()).contains("tag");
    }

    @Test
    void shouldGenerateEnumValueForArrayHeaderWithReferencedItemSchema() {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        OpenAPI openAPI = new OpenAPI();
        catsGlobalContext.getSchemaMap().clear();
        catsGlobalContext.getSchemaMap().put(NoMediaType.EMPTY_BODY, NoMediaType.EMPTY_BODY_SCHEMA);
        Schema<?> attrEnum = new Schema<>().type("string")._enum(List.of("RestoreStatus"));
        catsGlobalContext.getSchemaMap().put("OptionalObjectAttributes", attrEnum);
        catsGlobalContext.setOpenAPI(openAPI);

        Parameter arrayHeader = new Parameter()
                .name("x-amz-optional-object-attributes")
                .in("header")
                .schema(new Schema<>().type("array").items(new Schema<>().$ref("#/components/schemas/OptionalObjectAttributes")));
        Operation getOp = new Operation()
                .parameters(List.of(arrayHeader))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/buckets", new PathItem().get(getOp), openAPI);
        Assertions.assertThat(results).hasSize(1);
        Assertions.assertThat(results.getFirst().getHeaders())
                .anySatisfy(h -> {
                    Assertions.assertThat(h.getName()).isEqualTo("x-amz-optional-object-attributes");
                    Assertions.assertThat(h.getValue()).isEqualTo("RestoreStatus");
                });
    }

    @Test
    void shouldEnforceRefSiblingClosureTypedAdditionalEnclosingClosureAndPatternProperties() {
        String yaml = """
                openapi: 3.1.0
                info:
                  title: Closure And Pattern Props
                  version: "1.0"
                paths:
                  /ref-sibling-closure:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            example:
                              extra: invalid-extra
                            schema:
                              $ref: '#/components/schemas/ExtraTarget'
                              properties:
                                count:
                                  type: integer
                              additionalProperties: false
                      responses:
                        "200":
                          description: ok
                  /ref-sibling-closure-nested:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            example:
                              item:
                                extra: invalid-extra
                            schema:
                              type: object
                              required: [item]
                              properties:
                                item:
                                  $ref: '#/components/schemas/ExtraTarget'
                                  properties:
                                    count:
                                      type: integer
                                  additionalProperties: false
                      responses:
                        "200":
                          description: ok
                  /ref-typed-additional:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            example:
                              b: wrong-string
                            schema:
                              $ref: '#/components/schemas/TypedAdditionalTarget'
                              properties:
                                b:
                                  type: string
                      responses:
                        "200":
                          description: ok
                  /enclosing-closed-allof:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            example:
                              code: OK
                              flag: true
                            schema:
                              type: object
                              required: [code]
                              properties:
                                code:
                                  type: string
                                  enum: [OK]
                              additionalProperties: false
                              allOf:
                                - type: object
                                  properties:
                                    flag:
                                      type: boolean
                      responses:
                        "200":
                          description: ok
                  /pattern-props:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            example:
                              options:
                                x-count: wrong
                            schema:
                              type: object
                              required: [options]
                              properties:
                                options:
                                  type: object
                                  patternProperties:
                                    '^x-':
                                      type: integer
                                  additionalProperties: false
                      responses:
                        "200":
                          description: ok
                components:
                  schemas:
                    ExtraTarget:
                      type: object
                      properties:
                        extra:
                          type: string
                    TypedAdditionalTarget:
                      type: object
                      properties:
                        a:
                          type: string
                      additionalProperties:
                        type: integer
                """;
        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(yaml);
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        JsonObject topClosure = JsonUtils.parseAsJsonElement(
                fuzzingDataFactory.fromPathItem("/ref-sibling-closure", openAPI.getPaths().get("/ref-sibling-closure"), openAPI)
                        .getFirst().getPayload()).getAsJsonObject();
        Assertions.assertThat(topClosure.has("extra")).isFalse();
        Assertions.assertThat(topClosure.has("count")).isTrue();

        JsonObject nestedClosure = JsonUtils.parseAsJsonElement(
                fuzzingDataFactory.fromPathItem("/ref-sibling-closure-nested", openAPI.getPaths().get("/ref-sibling-closure-nested"), openAPI)
                        .getFirst().getPayload()).getAsJsonObject().getAsJsonObject("item");
        Assertions.assertThat(nestedClosure.has("extra")).isFalse();
        Assertions.assertThat(nestedClosure.has("count")).isTrue();

        JsonObject typedAdd = JsonUtils.parseAsJsonElement(
                fuzzingDataFactory.fromPathItem("/ref-typed-additional", openAPI.getPaths().get("/ref-typed-additional"), openAPI)
                        .getFirst().getPayload()).getAsJsonObject();
        Assertions.assertThat(typedAdd.has("b")).isFalse();

        JsonObject enclosingClosed = JsonUtils.parseAsJsonElement(
                fuzzingDataFactory.fromPathItem("/enclosing-closed-allof", openAPI.getPaths().get("/enclosing-closed-allof"), openAPI)
                        .getFirst().getPayload()).getAsJsonObject();
        Assertions.assertThat(enclosingClosed.has("flag")).isFalse();
        Assertions.assertThat(enclosingClosed.get("code").getAsString()).isEqualTo("OK");

        JsonObject patternProps = JsonUtils.parseAsJsonElement(
                fuzzingDataFactory.fromPathItem("/pattern-props", openAPI.getPaths().get("/pattern-props"), openAPI)
                        .getFirst().getPayload()).getAsJsonObject();
        Assertions.assertThat(patternProps.has("options")).isTrue();
        Assertions.assertThat(patternProps.get("options").isJsonObject()).isTrue();
        Assertions.assertThat(patternProps.getAsJsonObject("options").has("x-count")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.0.3", "3.1.0"})
    void shouldPreserveOperationOverridesAcrossAllRefCombinationsAndOpenApiVersions(String version, @TempDir Path tempDir) throws Exception {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Files.writeString(tempDir.resolve("shared-params.yaml"), """
                components:
                  parameters:
                    ExtPathAction:
                      name: extAction
                      in: query
                      required: true
                      schema:
                        type: string
                        enum: [EXT_PATH]
                    ExtOpAction:
                      name: extAction
                      in: query
                      required: true
                      schema:
                        type: string
                        enum: [EXT_OP]
                    ExtInherited:
                      name: extInherited
                      in: query
                      required: true
                      schema:
                        type: string
                        enum: [EXT_KEEP]
                """);
        Path spec = Files.writeString(tempDir.resolve("override-" + version + ".yaml"), """
                openapi: %s
                info:
                  title: ParamOverrideMatrix
                  version: "1.0"
                paths:
                  /items/{id}:
                    parameters:
                      - name: id
                        in: path
                        required: true
                        schema:
                          type: string
                          enum: [PATH_ID]
                      - name: id
                        in: header
                        required: true
                        schema:
                          type: string
                          enum: [PATH_HEADER_ID]
                      - name: pInlineOpInline
                        in: query
                        required: true
                        schema:
                          type: string
                          enum: [P1]
                      - name: pInlineOpRef
                        in: query
                        required: true
                        schema:
                          type: string
                          enum: [P2]
                      - $ref: '#/components/parameters/PathRef3'
                      - $ref: '#/components/parameters/PathRef4'
                      - $ref: './shared-params.yaml#/components/parameters/ExtPathAction'
                      - $ref: './shared-params.yaml#/components/parameters/ExtInherited'
                      - $ref: '#/components/parameters/PathOnly'
                    get:
                      parameters:
                        - $ref: '#/components/parameters/OpHeaderId'
                        - name: pInlineOpInline
                          in: query
                          required: true
                          schema:
                            type: string
                            enum: [OP1]
                        - $ref: '#/components/parameters/OpRef2'
                        - name: pRefOpInline
                          in: query
                          required: true
                          schema:
                            type: string
                            enum: [OP3]
                        - $ref: '#/components/parameters/OpRef4'
                        - $ref: './shared-params.yaml#/components/parameters/ExtOpAction'
                      responses:
                        "200":
                          description: ok
                components:
                  parameters:
                    OpHeaderId:
                      name: id
                      in: header
                      required: true
                      schema:
                        type: string
                        enum: [OP_HEADER_ID]
                    OpRef2:
                      name: pInlineOpRef
                      in: query
                      required: true
                      schema:
                        type: string
                        enum: [OP2]
                    PathRef3:
                      name: pRefOpInline
                      in: query
                      required: true
                      schema:
                        type: string
                        enum: [P3]
                    PathRef4:
                      name: pRefOpRef
                      in: query
                      required: true
                      schema:
                        type: string
                        enum: [P4]
                    OpRef4:
                      name: pRefOpRef
                      in: query
                      required: true
                      schema:
                        type: string
                        enum: [OP4]
                    PathOnly:
                      name: pathOnly
                      in: query
                      required: true
                      schema:
                        type: string
                        enum: [INHERITED]
                """.formatted(version));

        OpenAPI openAPI = OpenApiUtils.readOpenApi(spec.toString());
        catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        List<FuzzingData> results = fuzzingDataFactory.fromPathItem("/items/{id}", openAPI.getPaths().get("/items/{id}"), openAPI);
        Assertions.assertThat(results).hasSize(1);
        FuzzingData data = results.getFirst();
        JsonObject payload = JsonUtils.parseAsJsonElement(data.getPayload()).getAsJsonObject();

        Assertions.assertThat(payload.get("id").getAsString()).isEqualTo("PATH_ID");
        Assertions.assertThat(payload.get("pInlineOpInline").getAsString()).isEqualTo("OP1");
        Assertions.assertThat(payload.get("pInlineOpRef").getAsString()).isEqualTo("OP2");
        Assertions.assertThat(payload.get("pRefOpInline").getAsString()).isEqualTo("OP3");
        Assertions.assertThat(payload.get("pRefOpRef").getAsString()).isEqualTo("OP4");
        Assertions.assertThat(payload.get("extAction").getAsString()).isEqualTo("EXT_OP");
        Assertions.assertThat(payload.get("extInherited").getAsString()).isEqualTo("EXT_KEEP");
        Assertions.assertThat(payload.get("pathOnly").getAsString()).isEqualTo("INHERITED");
        Assertions.assertThat(data.getHeaders())
                .filteredOn(h -> "id".equals(h.getName()))
                .singleElement()
                .satisfies(h -> Assertions.assertThat(h.getValue()).isEqualTo("OP_HEADER_ID"));
    }

    @Test
    void shouldDropOptionalCollidingQueryParamInOnlyRequiredFieldsWhileKeepingRequiredCollidingQuery() throws Exception {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Path spec = Files.createTempFile("cats-only-req-collide", ".yaml");
        Files.writeString(spec, """
                openapi: 3.0.3
                info:
                  title: Colliding Required Only
                  version: "1.0"
                paths:
                  /reports/{type}:
                    get:
                      parameters:
                        - name: type
                          in: path
                          required: true
                          schema:
                            type: string
                            enum: [xlsx, mail]
                        - name: type
                          in: query
                          required: false
                          schema:
                            type: array
                            items:
                              type: string
                      responses:
                        '200':
                          description: ok
                  /tokens/{token}:
                    get:
                      parameters:
                        - name: token
                          in: path
                          required: true
                          schema:
                            type: string
                        - name: token
                          in: query
                          required: true
                          schema:
                            type: integer
                      responses:
                        '200':
                          description: ok
                """);
        try {
            OpenAPI openAPI = OpenApiUtils.readOpenApi(spec.toString());
            catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                    new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

            FuzzingData optionalQueryData = fuzzingDataFactory
                    .fromPathItem("/reports/{type}", openAPI.getPaths().get("/reports/{type}"), openAPI).getFirst();
            String optionalOnlyReq = RequiredOnlyPayloadGenerator.generate(
                    optionalQueryData.getPayload(),
                    optionalQueryData.getAllRequiredFields(),
                    RequiredOnlyPayloadGenerator.GenerationContext.from(optionalQueryData));
            JsonObject optionalJson = JsonUtils.parseAsJsonElement(optionalOnlyReq).getAsJsonObject();
            Assertions.assertThat(optionalJson.get("type").getAsString()).isIn("xlsx", "mail");
            Assertions.assertThat(optionalJson.has(optionalQueryData.queryParamPayloadKey("type"))).isFalse();

            FuzzingData requiredQueryData = fuzzingDataFactory
                    .fromPathItem("/tokens/{token}", openAPI.getPaths().get("/tokens/{token}"), openAPI).getFirst();
            String requiredOnlyReq = RequiredOnlyPayloadGenerator.generate(
                    requiredQueryData.getPayload(),
                    requiredQueryData.getAllRequiredFields(),
                    RequiredOnlyPayloadGenerator.GenerationContext.from(requiredQueryData));
            JsonObject requiredJson = JsonUtils.parseAsJsonElement(requiredOnlyReq).getAsJsonObject();
            Assertions.assertThat(requiredJson.get("token").getAsJsonPrimitive().isString()).isTrue();
            Assertions.assertThat(requiredJson.get(requiredQueryData.queryParamPayloadKey("token"))
                    .getAsJsonPrimitive().isNumber()).isTrue();
        } finally {
            Files.deleteIfExists(spec);
        }
    }

    @Test
    void shouldRejectStringExampleOnDeepObjectQueryParamAndSerializeRefObjectHeader() throws Exception {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        String yaml = """
                openapi: 3.0.3
                info:
                  title: Defensive Examples And Object Header
                  version: 1.0.0
                paths:
                  /packages:
                    get:
                      parameters:
                        - name: filter
                          in: query
                          required: false
                          example: filter[name]=Example
                          style: deepObject
                          schema:
                            type: object
                        - name: requester
                          in: header
                          required: false
                          schema:
                            $ref: '#/components/schemas/Requester'
                      responses:
                        '200':
                          description: ok
                components:
                  schemas:
                    EmailAddr:
                      type: string
                      format: email
                    Requester:
                      type: object
                      required:
                        - email
                      properties:
                        email:
                          $ref: '#/components/schemas/EmailAddr'
                """;
        Path spec = Files.createTempFile("cats-defensive-examples-", ".yaml");
        try {
            Files.writeString(spec, yaml);
            OpenAPI openAPI = OpenApiUtils.readOpenApi(spec.toString());
            catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                    new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

            FuzzingData data = fuzzingDataFactory.fromPathItem("/packages", openAPI.getPaths().get("/packages"), openAPI).getFirst();
            JsonObject payload = JsonUtils.parseAsJsonElement(data.getPayload()).getAsJsonObject();
            Assertions.assertThat(payload.get("filter").isJsonObject()).isTrue();

            CatsHeader requesterHeader = data.getHeaders().stream()
                    .filter(h -> "requester".equals(h.getName()))
                    .findFirst()
                    .orElseThrow();
            JsonObject requesterJson = JsonUtils.parseAsJsonElement(requesterHeader.getValue()).getAsJsonObject();
            Assertions.assertThat(requesterJson.get("email").getAsString()).isEqualTo("cats@endava.com");
        } finally {
            Files.deleteIfExists(spec);
        }
    }

    @Test
    void shouldSelectDefaultContentTypeForDeleteWithBlankRequestBodyMediaTypeKey() throws IOException {
        String yaml = """
                openapi: 3.0.1
                info:
                  title: Blank Media Type Delete
                  version: '1.0'
                paths:
                  /items/{id}:
                    delete:
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema:
                            type: integer
                      requestBody:
                        required: true
                        content:
                          '':
                            schema:
                              type: object
                              required: [hash, username]
                              properties:
                                hash:
                                  type: string
                                username:
                                  type: string
                      responses:
                        '200':
                          description: OK
                """;
        Path spec = Files.createTempFile("blank-media-delete", ".yaml");
        try {
            Files.writeString(spec, yaml);
            OpenAPI openAPI = OpenApiUtils.readOpenApi(spec.toString());
            catsGlobalContext.init(openAPI, List.of("application/json"), new Properties(),
                    new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

            FuzzingData data = fuzzingDataFactory.fromPathItem("/items/{id}", openAPI.getPaths().get("/items/{id}"), openAPI).getFirst();
            Assertions.assertThat(data.getMethod()).isEqualTo(HttpMethod.DELETE);
            Assertions.assertThat(data.sendsRequestBody()).isTrue();
            JsonObject body = JsonUtils.parseAsJsonElement(data.getPayload()).getAsJsonObject();
            Assertions.assertThat(body.keySet()).contains("hash", "username");
        } finally {
            Files.deleteIfExists(spec);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET|{type: object, properties: {id: {type: integer}, type: {type: string}}}", "GET|{format: object, properties: {id: {type: integer}}}", "POST|{type: object, required: [id], properties: {id: {type: integer}}}",
            "POST|{properties: {id: {type: integer}}}", "GET|{$ref: '#/components/schemas/Contact'}"})
    void shouldGenerateQueryArraysOfObjects(String method, String items, @TempDir Path tempDir) throws Exception {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Path spec = Files.writeString(tempDir.resolve("spec.yml"), """
                openapi: 3.0.1
                info: {title: t, version: "1"}
                paths:
                  /merge:
                    %s:
                      parameters:
                        - {name: contacts, in: query, required: true, schema: {type: array, nullable: true, items: %s}}
                      responses: {'200': {description: ok}}
                components:
                  schemas:
                    Contact: {type: object, properties: {id: {type: integer}}}
                """.formatted(method.toLowerCase(Locale.ROOT), items));

        FuzzingData data = setupFuzzingData("/merge", spec.toString()).getFirst();

        JsonObject payload = JsonUtils.parseAsJsonElement(data.getPayload()).getAsJsonObject();
        Assertions.assertThat(payload.get("contacts")).as(payload.toString()).isInstanceOf(JsonArray.class);
        Assertions.assertThat(payload.getAsJsonArray("contacts")).isNotEmpty()
                .allSatisfy(contact -> Assertions.assertThat(contact.getAsJsonObject().get("id").getAsJsonPrimitive().isNumber()).isTrue());
    }

    @Test
    void shouldPreservePerVariantRequestPropertyTypesAcrossOneOfBranches(@TempDir Path tempDir) throws Exception {
        Path spec = Files.writeString(tempDir.resolve("oneof-variant-types.yml"), """
                openapi: 3.0.1
                info: {title: t, version: "1"}
                paths:
                  /thresholds:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              oneOf:
                                - $ref: '#/components/schemas/SmallTier'
                                - $ref: '#/components/schemas/LargeTier'
                      responses: {'200': {description: ok}}
                  /property-union:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              type: object
                              required: [value]
                              properties:
                                value:
                                  oneOf:
                                    - type: integer
                                      minimum: 1
                                      maximum: 5
                                    - type: string
                                      pattern: "^[A-Z]{3}$"
                      responses: {'200': {description: ok}}
                  /nested-union:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              type: object
                              required: [config]
                              properties:
                                config:
                                  oneOf:
                                    - $ref: '#/components/schemas/SmallTier'
                                    - $ref: '#/components/schemas/LargeTier'
                      responses: {'200': {description: ok}}
                components:
                  schemas:
                    SmallTier:
                      type: object
                      required: [tier, threshold, code]
                      properties:
                        tier: {type: string, enum: [SMALL]}
                        threshold: {type: integer, minimum: 1, maximum: 10}
                        code: {type: string, minLength: 2, maxLength: 3}
                    LargeTier:
                      type: object
                      required: [tier, threshold, code]
                      properties:
                        tier: {type: string, enum: [LARGE]}
                        threshold: {type: integer, minimum: 100, maximum: 200}
                        code: {type: string, minLength: 10, maxLength: 12}
                """);

        List<FuzzingData> topLevel = setupFuzzingData("/thresholds", spec.toString());
        Assertions.assertThat(topLevel).hasSize(2);
        FuzzingData small = topLevel.stream().filter(d -> d.getPayload().contains("SMALL")).findFirst().orElseThrow();
        FuzzingData large = topLevel.stream().filter(d -> d.getPayload().contains("LARGE")).findFirst().orElseThrow();

        Assertions.assertThat(small.getRequestPropertyTypes().get("threshold").getMaximum()).isEqualByComparingTo("10");
        Assertions.assertThat(small.getRequestPropertyTypes().get("code").getMaxLength()).isEqualTo(3);
        Assertions.assertThat(large.getRequestPropertyTypes().get("threshold").getMinimum()).isEqualByComparingTo("100");
        Assertions.assertThat(large.getRequestPropertyTypes().get("code").getMinLength()).isEqualTo(10);

        List<FuzzingData> propUnion = setupFuzzingData("/property-union", spec.toString());
        Assertions.assertThat(propUnion).hasSize(2);
        FuzzingData intVariant = propUnion.stream()
                .filter(d -> JsonUtils.parseAsJsonElement(d.getPayload()).getAsJsonObject().get("value").getAsJsonPrimitive().isNumber())
                .findFirst().orElseThrow();
        FuzzingData strVariant = propUnion.stream()
                .filter(d -> JsonUtils.parseAsJsonElement(d.getPayload()).getAsJsonObject().get("value").getAsJsonPrimitive().isString())
                .findFirst().orElseThrow();
        Assertions.assertThat(intVariant.getRequestPropertyTypes().get("value").getType()).isEqualTo("integer");
        Assertions.assertThat(strVariant.getRequestPropertyTypes().get("value").getType()).isEqualTo("string");

        List<FuzzingData> nested = setupFuzzingData("/nested-union", spec.toString());
        Assertions.assertThat(nested).hasSize(2);
        FuzzingData nestedSmall = nested.stream().filter(d -> d.getPayload().contains("SMALL")).findFirst().orElseThrow();
        FuzzingData nestedLarge = nested.stream().filter(d -> d.getPayload().contains("LARGE")).findFirst().orElseThrow();
        Assertions.assertThat(nestedSmall.getRequestPropertyTypes().get("config#threshold").getMaximum()).isEqualByComparingTo("10");
        Assertions.assertThat(nestedLarge.getRequestPropertyTypes().get("config#threshold").getMinimum()).isEqualByComparingTo("100");
    }

    @Test
    void shouldExtractOpenApiCookieParametersSeparatelyFromHeaders(@TempDir Path tempDir) throws Exception {
        Mockito.when(filesArguments.isNotUrlParam(Mockito.anyString())).thenReturn(true);
        Path spec = Files.writeString(tempDir.resolve("cookie-params.yml"), """
                openapi: 3.0.3
                info: {title: Cookie Params, version: "1"}
                paths:
                  /avtaler/{avtaleId}:
                    parameters:
                      - name: avtaleId
                        in: path
                        required: true
                        schema: {type: string}
                      - name: shared_cookie
                        in: cookie
                        required: false
                        schema: {type: string, enum: [PATH_VAL]}
                    get:
                      parameters:
                        - name: innlogget-part
                          in: cookie
                          required: true
                          schema:
                            type: string
                            enum: [DELTAKER, MENTOR, ARBEIDSGIVER]
                        - name: X-Custom
                          in: header
                          required: true
                          schema: {type: string, enum: [HDR_VAL]}
                      responses: {'200': {description: ok}}
                    post:
                      parameters:
                        - $ref: '#/components/parameters/PartCookie'
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              type: object
                              required: [title]
                              properties:
                                title: {type: string}
                      responses: {'200': {description: ok}}
                components:
                  parameters:
                    PartCookie:
                      name: innlogget-part
                      in: cookie
                      required: true
                      schema:
                        $ref: '#/components/schemas/PartEnum'
                  schemas:
                    PartEnum:
                      type: string
                      enum: [VEILEDER, BESLUTTER]
                """);

        List<FuzzingData> results = setupFuzzingData("/avtaler/{avtaleId}", spec.toString());
        FuzzingData getData = results.stream().filter(d -> d.getMethod() == HttpMethod.GET).findFirst().orElseThrow();
        FuzzingData postData = results.stream().filter(d -> d.getMethod() == HttpMethod.POST).findFirst().orElseThrow();

        Assertions.assertThat(getData.getHeaders()).extracting(CatsHeader::getName).containsExactly("X-Custom");
        Assertions.assertThat(getData.getCookies())
                .extracting(CatsHeader::getName, CatsHeader::isRequired)
                .containsExactlyInAnyOrder(
                        Assertions.tuple("shared_cookie", false),
                        Assertions.tuple("innlogget-part", true));
        Assertions.assertThat(getData.getCookies())
                .filteredOn(c -> "innlogget-part".equals(c.getName()))
                .singleElement()
                .satisfies(c -> Assertions.assertThat(c.getValue()).isIn("DELTAKER", "MENTOR", "ARBEIDSGIVER"));

        Assertions.assertThat(postData.getHeaders()).isEmpty();
        Assertions.assertThat(postData.getCookies())
                .filteredOn(c -> "innlogget-part".equals(c.getName()))
                .singleElement()
                .satisfies(c -> {
                    Assertions.assertThat(c.isRequired()).isTrue();
                    Assertions.assertThat(c.getValue()).isIn("VEILEDER", "BESLUTTER");
                });
    }
}
