package com.endava.cats.fuzzer.http;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

@QuarkusTest
class InsecureDirectObjectReferencesFuzzerTest {
    private ServiceCaller serviceCaller;
    @InjectSpy
    private TestCaseListener testCaseListener;
    private SimpleExecutor simpleExecutor;
    private InsecureDirectObjectReferencesFuzzer idorFuzzer;

    public static Stream<Arguments> getArgumentsForShouldReportErrorWhen() {
        return Stream.of(Arguments.of(302, "{}", "Unexpected"),
                Arguments.of(500, "{}", "Server error"));
    }

    public static Stream<Arguments> getInconclusiveSuccessfulResponses() {
        return Stream.of(Arguments.of(200, ""),
                Arguments.of(200, " "),
                Arguments.of(200, "null"),
                Arguments.of(200, "{}"),
                Arguments.of(200, "[]"),
                Arguments.of(204, "{\"userId\": \"124\"}"));
    }

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(42);
        serviceCaller = Mockito.mock(ServiceCaller.class);
        simpleExecutor = new SimpleExecutor(testCaseListener, serviceCaller);
        idorFuzzer = new InsecureDirectObjectReferencesFuzzer(simpleExecutor, testCaseListener, null);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"not JSON", "{\"name\":\"sample\"}"})
    void shouldSkipWhenTheDocumentedParameterHasNoUsableValue(String pathParamsPayload) {
        FuzzingData operation = FuzzingData.builder()
                .path("/items/{id}")
                .method(HttpMethod.PUT)
                .pathParamsPayload(pathParamsPayload)
                .queryParams(Set.of())
                .build();

        idorFuzzer.fuzz(operation);

        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldSkipWhenNoIdFieldsFound() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("name", new StringSchema());
        reqTypes.put("description", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"name\": \"test\", \"description\": \"desc\"}");

        idorFuzzer.fuzz(data);

        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldFuzzWhenIdFieldFound() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());
        reqTypes.put("name", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200", "403"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"123\", \"name\": \"test\"}");

        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(403).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        idorFuzzer.fuzz(data);

        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(Mockito.any());
    }

    @Test
    void shouldUseRuntimeEnrichedIdWithoutUsingSameUserAlternativePoolIdWhenGeneratingIdorPayloads() {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.previewEnrichedPayload(Mockito.any(), Mockito.anyString()))
                .thenReturn("{\"orderId\":\"100\"}");
        Mockito.when(pool.isKnownPoolValue("101")).thenReturn(true);
        InsecureDirectObjectReferencesFuzzer poolAwareFuzzer =
                new InsecureDirectObjectReferencesFuzzer(simpleExecutor, testCaseListener, null, pool);

        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("orderId", new StringSchema());
        FuzzingData data = FuzzingData.builder()
                .path("/orders/{orderId}")
                .contractPath("/orders/{orderId}")
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200", "403"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"orderId\":\"randomSchemaString\"}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(403).build());

        poolAwareFuzzer.fuzz(data);

        Mockito.verify(pool, Mockito.never()).alternativePathParameterValue(Mockito.anyString(), Mockito.anyString(), Mockito.anyString());
        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(captor.capture());
        List<String> payloads = captor.getAllValues().stream().map(ServiceData::getPayload).toList();
        Assertions.assertThat(payloads)
                .noneMatch(payload -> payload.contains("101"))
                .anyMatch(payload -> payload.contains("99"));
    }

    @Test
    void shouldHandleNumericIdExceedingLongMaxValueWithoutNumberFormatException() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());
        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200", "403"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\":\"99999999999999999999999999\"}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(403).build());

        idorFuzzer.fuzz(data);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(captor.capture());
        List<String> payloads = captor.getAllValues().stream().map(ServiceData::getPayload).toList();
        Assertions.assertThat(payloads)
                .anyMatch(payload -> payload.contains("\"100000000000000000000000000\""))
                .anyMatch(payload -> payload.contains("\"99999999999999999999999998\""));
    }

    @Test
    void shouldPreserveStringAndNumericJsonTypesForNumericAlternativeIds() {
        Map<String, Schema> stringReqTypes = Map.of("pspId", new StringSchema());
        FuzzingData stringData = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(stringReqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200", "403"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(stringData, "processedPayload", "{\"pspId\":\"9223372036854775807\"}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(403).build());

        idorFuzzer.fuzz(stringData);

        ArgumentCaptor<ServiceData> stringCaptor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(stringCaptor.capture());
        List<String> stringPayloads = stringCaptor.getAllValues().stream().map(ServiceData::getPayload).toList();
        Assertions.assertThat(stringPayloads)
                .allMatch(payload -> payload.matches("\\{\"pspId\":\"\\d+\"}"));

        Mockito.reset(serviceCaller);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(403).build());
        Map<String, Schema> integerReqTypes = Map.of("orderId", new IntegerSchema());
        FuzzingData integerData = FuzzingData.builder()
                .reqSchema(new IntegerSchema())
                .requestPropertyTypes(integerReqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200", "403"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(integerData, "processedPayload", "{\"orderId\":42}");

        idorFuzzer.fuzz(integerData);

        ArgumentCaptor<ServiceData> integerCaptor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(integerCaptor.capture());
        List<String> integerPayloads = integerCaptor.getAllValues().stream().map(ServiceData::getPayload).toList();
        Assertions.assertThat(integerPayloads)
                .allMatch(payload -> payload.matches("\\{\"orderId\":\\d+}"));
    }

    @Test
    void shouldNotFlagBodyIdFieldsOnPostOrPutWithoutUnpinnedUrlIdParameters() {
        Map<String, Schema> reqTypes = Map.of("pspId", new StringSchema(), "name", new StringSchema());
        FuzzingData postData = FuzzingData.builder()
                .path("/routing-rules")
                .contractPath("/routing-rules")
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("201"))
                .method(HttpMethod.POST)
                .build();
        ReflectionTestUtils.setField(postData, "processedPayload", "{\"pspId\":\"psp-123\",\"name\":\"rule\"}");

        idorFuzzer.fuzz(postData);

        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldFuzzIdsWhichShareAPathSegmentWithOtherParameters() {
        FuzzingData data = FuzzingData.builder().path("/files/{fileId}.{format}").contractPath("/files/{fileId}.{format}").method(HttpMethod.PUT).hasRequestBody(true)
                .pathParamsPayload("{\"fileId\":\"100\",\"format\":\"json\"}").reqSchema(new StringSchema()).requestPropertyTypes(Map.of())
                .requestContentTypes(List.of("application/json")).responseCodes(Set.of("200", "404")).build();
        ReflectionTestUtils.setField(data, "processedPayload", "{}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(404).build());

        idorFuzzer.fuzz(data);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(captor.capture());
        Assertions.assertThat(captor.getAllValues()).extracting(ServiceData::getAllMutationTargets).containsOnly(List.of(RequestTarget.path("fileId")));
    }

    @Test
    void shouldFuzzUrlAndBodyIdsOfDeleteOperationsWhichDeclareABody() {
        FuzzingData data = FuzzingData.builder().path("/pets/{petId}").contractPath("/pets/{petId}").method(HttpMethod.DELETE).hasRequestBody(true)
                .pathParamsPayload("{\"petId\":\"pet-100\"}").reqSchema(new StringSchema()).requestPropertyTypes(Map.of("ownerId", new StringSchema()))
                .requestContentTypes(List.of("application/json")).responseCodes(Set.of("200", "404")).build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"ownerId\":\"owner-1\"}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(404).build());

        idorFuzzer.fuzz(data);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(captor.capture());
        Assertions.assertThat(captor.getAllValues()).extracting(ServiceData::getAllMutationTargets)
                .contains(List.of(RequestTarget.path("petId")), List.of(RequestTarget.body("ownerId")));
        Assertions.assertThat(captor.getAllValues()).filteredOn(call -> call.getAllMutationTargets().contains(RequestTarget.path("petId")))
                .allSatisfy(call -> Assertions.assertThat(call.getPathParamsPayload()).isNotEqualTo("{\"petId\":\"pet-100\"}"));
    }

    @Test
    void shouldFuzzPathIdParameterOnPutAndPreserveRequestBody() {
        FilesArguments filesArguments = Mockito.mock(FilesArguments.class);
        Mockito.when(filesArguments.getRefData("/route-owners/{routeOwnerId}/routing-rules/{ruleId}"))
                .thenReturn(Map.of("routeOwnerId", "owner-1"));
        InsecureDirectObjectReferencesFuzzer refDataAwareFuzzer =
                new InsecureDirectObjectReferencesFuzzer(simpleExecutor, testCaseListener, filesArguments);

        Map<String, Schema> reqTypes = Map.of("pspId", new StringSchema());
        FuzzingData putData = FuzzingData.builder()
                .path("/route-owners/{routeOwnerId}/routing-rules/{ruleId}")
                .contractPath("/route-owners/{routeOwnerId}/routing-rules/{ruleId}")
                .pathParamsPayload("{\"routeOwnerId\":\"owner-1\",\"ruleId\":\"rule-100\"}")
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200", "404"))
                .method(HttpMethod.PUT)
                .build();
        ReflectionTestUtils.setField(putData, "processedPayload", "{\"pspId\":\"psp-123\"}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(404).build());

        refDataAwareFuzzer.fuzz(putData);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(captor.capture());
        Assertions.assertThat(captor.getAllValues())
                .allSatisfy(serviceData -> {
                    Assertions.assertThat(serviceData.getPayload()).isEqualTo("{\"pspId\":\"psp-123\"}");
                    Assertions.assertThat(serviceData.getPathParamsPayload()).contains("\"routeOwnerId\":\"owner-1\"");
                    Assertions.assertThat(serviceData.getPathParamsPayload()).doesNotContain("\"ruleId\":\"rule-100\"");
                    Assertions.assertThat(serviceData.getAllMutationTargets()).containsExactly(RequestTarget.path("ruleId"));
                });
    }

    @Test
    void shouldFuzzUuidField() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("resourceId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200", "403"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"resourceId\": \"550e8400-e29b-41d4-a716-446655440000\"}");

        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(404).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        idorFuzzer.fuzz(data);

        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(Mockito.any());
    }

    @ParameterizedTest
    @MethodSource("getArgumentsForShouldReportErrorWhen")
    void shouldReportErrorWhen(int responseCode, String body, String expectedMessage) {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"123\"}");

        CatsResponse catsResponse = CatsResponse.builder().body(body).responseCode(responseCode).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        idorFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.contains(expectedMessage), Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldReportHeuristicErrorWhenAlternativeIdIsReturned() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"123\"}");

        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(invocation -> {
            ServiceData serviceData = invocation.getArgument(0);
            return CatsResponse.builder().body(serviceData.getPayload()).responseCode(200).build();
        });

        idorFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.contains("Heuristic IDOR"), Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldNotReportIdorErrorWhenSuccessfulResponseDoesNotContainAlternativeId() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"123\"}");

        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder()
                .body("{\"data\": \"sensitive\"}").responseCode(200).build());

        idorFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.never()).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.contains("IDOR"), Mockito.anyString(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultInfo(
                Mockito.any(), Mockito.eq(data), Mockito.contains("inconclusive"), Mockito.any());
    }

    @ParameterizedTest
    @MethodSource("getInconclusiveSuccessfulResponses")
    void shouldNotReportIdorErrorForEmptySuccessfulResponse(int responseCode, String body) {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"123\"}");

        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder()
                .body(body).responseCode(responseCode).build());

        idorFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.never()).reportResultError(
                Mockito.any(), Mockito.eq(data), Mockito.contains("IDOR"), Mockito.anyString(), Mockito.any());
        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultInfo(
                Mockito.any(), Mockito.eq(data), Mockito.contains("inconclusive"), Mockito.any());
    }

    @ParameterizedTest
    @CsvSource({
            "userId, true",
            "user_id, true",
            "accountId, true",
            "account_id, true",
            "id, true",
            "uuid, true",
            "guid, true",
            "orderId, true",
            "order-id, true",
            "customerId, true",
            "name, false",
            "description, false",
            "email, false",
            "identifier, false"
    })
    void shouldIdentifyIdFields(String fieldName, boolean shouldBeId) {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put(fieldName, new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"" + fieldName + "\": \"123\"}");

        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(403).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        idorFuzzer.fuzz(data);

        if (shouldBeId) {
            Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(Mockito.any());
        } else {
            Mockito.verifyNoInteractions(serviceCaller);
        }
    }

    @Test
    void shouldSkipOnlyHeadAndTrace() {
        Assertions.assertThat(idorFuzzer.skipForHttpMethods())
                .containsExactly(HttpMethod.HEAD, HttpMethod.TRACE);
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(idorFuzzer.description()).isNotBlank();
        Assertions.assertThat(idorFuzzer.description()).containsIgnoringCase("IDOR");
    }

    @Test
    void shouldHaveToString() {
        Assertions.assertThat(idorFuzzer).hasToString(idorFuzzer.getClass().getSimpleName());
    }

    @Test
    void shouldFuzzNestedIdField() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("user#accountId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"user\": {\"accountId\": \"456\"}}");

        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(403).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        idorFuzzer.fuzz(data);

        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(Mockito.any());
    }

    @Test
    void shouldSkipFieldWithNoValueSet() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        // Field exists in schema but not in payload - getVariableFromJson returns NOT_SET
        ReflectionTestUtils.setField(data, "processedPayload", "{\"name\": \"test\"}");

        idorFuzzer.fuzz(data);

        Mockito.verifyNoInteractions(serviceCaller);
    }

    @Test
    void shouldReportInfoFor4xxResponse() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"123\"}");

        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(403).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        idorFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultInfo(
                Mockito.any(), Mockito.eq(data), Mockito.anyString(), Mockito.any());
    }

    @Test
    void shouldGenerateAlternativesForStringBasedIds() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"john_doe\"}");

        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(403).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        idorFuzzer.fuzz(data);

        // String-based IDs generate 4 alternatives
        Mockito.verify(serviceCaller, Mockito.times(4)).call(Mockito.any());
    }

    @Test
    void shouldGenerateAlternativesForNumericIds() {
        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());

        FuzzingData data = FuzzingData.builder()
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"12345\"}");

        CatsResponse catsResponse = CatsResponse.builder().body("{}").responseCode(403).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        idorFuzzer.fuzz(data);

        // Numeric IDs generate 5 alternatives
        Mockito.verify(serviceCaller, Mockito.times(5)).call(Mockito.any());
    }

    @Test
    void shouldSkipRefDataFieldsAndHandleOriginalIdEchoedAndArrayIdMatching() {
        FilesArguments filesArgs = Mockito.mock(FilesArguments.class);
        Mockito.when(filesArgs.getRefData("/orders")).thenReturn(Map.of("userId", "pinned"));
        InsecureDirectObjectReferencesFuzzer refAwareFuzzer =
                new InsecureDirectObjectReferencesFuzzer(simpleExecutor, testCaseListener, filesArgs, null);

        Map<String, Schema> reqTypes = new HashMap<>();
        reqTypes.put("userId", new StringSchema());
        FuzzingData data = FuzzingData.builder()
                .path("/orders")
                .reqSchema(new StringSchema())
                .requestPropertyTypes(reqTypes)
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"userId\": \"123\"}");
        refAwareFuzzer.fuzz(data);
        Mockito.verifyNoInteractions(serviceCaller);

        // Response echoes original ID inside a JSON array
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(
                CatsResponse.builder().responseCode(200).body("[{\"userId\":\"123\"}]").build());
        idorFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.atLeastOnce()).reportResultInfo(
                Mockito.any(), Mockito.eq(data), Mockito.eq("Heuristic IDOR check inconclusive"),
                Mockito.any(Object[].class));
    }

    @Test
    void shouldNotReusePostCreatedAlternativeIdsOnSubsequentGet() {
        FuzzingData postData = FuzzingData.builder()
                .path("/route-owners/{routeOwnerId}/routing-rules")
                .contractPath("/route-owners/{routeOwnerId}/routing-rules")
                .pathParamsPayload("{\"routeOwnerId\":\"owner_abc\"}")
                .reqSchema(new StringSchema())
                .requestPropertyTypes(Map.of("name", new StringSchema()))
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("201"))
                .method(HttpMethod.POST)
                .build();
        ReflectionTestUtils.setField(postData, "processedPayload", "{\"name\":\"rule\"}");
        Mockito.when(serviceCaller.call(Mockito.any())).thenAnswer(invocation -> {
            ServiceData sd = invocation.getArgument(0);
            return CatsResponse.builder().body(sd.getPathParamsPayload()).responseCode(201).build();
        });

        idorFuzzer.fuzz(postData);

        Mockito.reset(serviceCaller);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("[]").responseCode(200).build());
        FuzzingData getData = FuzzingData.builder()
                .path("/route-owners/{routeOwnerId}/routing-rules")
                .contractPath("/route-owners/{routeOwnerId}/routing-rules")
                .reqSchema(new StringSchema())
                .requestPropertyTypes(Map.of("routeOwnerId", new StringSchema()))
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.GET)
                .build();
        ReflectionTestUtils.setField(getData, "processedPayload", "{\"routeOwnerId\":\"owner_abc\"}");

        idorFuzzer.fuzz(getData);

        ArgumentCaptor<ServiceData> getCaptor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(getCaptor.capture());
        List<String> getPayloads = getCaptor.getAllValues().stream().map(ServiceData::getPayload).toList();
        Assertions.assertThat(getPayloads)
                .noneMatch(p -> p.contains("owner_abc_other"))
                .noneMatch(p -> p.contains("other_owner_abc"))
                .noneMatch(p -> p.contains("test_user_id"));
    }

    @Test
    void shouldResolveRefPathParamSchemaAndHandlePoolPreviewAndExceptionFallback() {
        RuntimeResourcePool pool = Mockito.mock(RuntimeResourcePool.class);
        Mockito.when(pool.previewEnrichedPathParamsPayload(Mockito.any()))
                .thenReturn("{\"orderId\":\"999\"}");

        Parameter refParam = new Parameter().$ref("#/components/parameters/OrderIdParam");
        Parameter resolvedParam = new Parameter().name("orderId").in("path")
                .schema(new Schema<>().$ref("#/components/schemas/OrderId"));
        OpenAPI api = new OpenAPI().components(new Components()
                .addParameters("OrderIdParam", resolvedParam)
                .addSchemas("OrderId", new Schema<>().type("integer").format("int64")));
        PathItem pathItem = new PathItem().put(new Operation().parameters(List.of(refParam)));

        InsecureDirectObjectReferencesFuzzer poolFuzzer =
                new InsecureDirectObjectReferencesFuzzer(simpleExecutor, testCaseListener, null, pool);

        FuzzingData data = FuzzingData.builder()
                .path("/orders/{orderId}")
                .contractPath("/orders/{orderId}")
                .pathParamsPayload("{\"orderId\":\"100\"}")
                .pathItem(pathItem)
                .openApi(api)
                .reqSchema(new StringSchema())
                .requestPropertyTypes(Map.of("name", new StringSchema()))
                .requestContentTypes(List.of("application/json"))
                .responseCodes(Set.of("200"))
                .method(HttpMethod.PUT)
                .build();
        ReflectionTestUtils.setField(data, "processedPayload", "{\"name\":\"order\"}");
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(403).body("{}").build());

        poolFuzzer.fuzz(data);

        ArgumentCaptor<ServiceData> captor = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(captor.capture());
        Assertions.assertThat(captor.getAllValues())
                .anyMatch(sd -> sd.getPathParamsPayload().contains("\"orderId\":1000"));

        // Pool throws exception -> gracefully falls back to original pathParamsPayload
        Mockito.reset(serviceCaller);
        Mockito.when(pool.previewEnrichedPathParamsPayload(Mockito.any()))
                .thenThrow(new IllegalStateException("pool failure"));
        Mockito.when(serviceCaller.call(Mockito.any()))
                .thenReturn(CatsResponse.builder().responseCode(403).body("{}").build());
        poolFuzzer.fuzz(data);
        Mockito.verify(serviceCaller, Mockito.atLeastOnce()).call(Mockito.any());
    }
}
