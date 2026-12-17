package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class StringFieldsRightBoundaryFuzzerTest {
    private ServiceCaller serviceCaller;
    @InjectSpy
    private TestCaseListener testCaseListener;
    private FilesArguments filesArguments;
    private ProcessingArguments processingArguments;
    private StringFieldsRightBoundaryFuzzer stringFieldsRightBoundaryFuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        filesArguments = Mockito.mock(FilesArguments.class);
        processingArguments = new ProcessingArguments();
        Mockito.when(filesArguments.getRefData(Mockito.anyString())).thenReturn(Map.of());
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        stringFieldsRightBoundaryFuzzer = new StringFieldsRightBoundaryFuzzer(serviceCaller, testCaseListener, filesArguments, processingArguments);
    }

    @Test
    void givenANewStringFieldsRightBoundaryFuzzer_whenCreatingANewInstance_thenTheMethodsBeingOverriddenAreMatchingTheStringFieldsRightBoundaryFuzzer() {
        StringSchema nrSchema = new StringSchema();
        FuzzingData data = FuzzingData.builder().requestPropertyTypes(Collections.singletonMap("test", nrSchema)).build();
        Assertions.assertThat(stringFieldsRightBoundaryFuzzer.getSchemaTypesTheFuzzerWillApplyTo().stream().anyMatch(schema -> schema.equalsIgnoreCase("string"))).isTrue();
        Assertions.assertThat(stringFieldsRightBoundaryFuzzer.getBoundaryValue(nrSchema)).isNotNull();
        Assertions.assertThat(stringFieldsRightBoundaryFuzzer.hasBoundaryDefined("test", data)).isTrue();
        Assertions.assertThat(stringFieldsRightBoundaryFuzzer.description()).isNotNull();

        nrSchema.setMaxLength(2);
        Assertions.assertThat(stringFieldsRightBoundaryFuzzer.hasBoundaryDefined("test", data)).isTrue();
    }

    @Test
    void shouldHaveBoundaryDefined() {
        StringSchema nrSchema = new StringSchema();
        FuzzingData data = FuzzingData.builder().requestPropertyTypes(Collections.singletonMap("test", nrSchema)).build();
        Assertions.assertThat(stringFieldsRightBoundaryFuzzer.hasBoundaryDefined("test", data)).isTrue();
    }

    @Test
    void shouldRelaxContentTypeOnlyForTransportRejectedOversizedUrlParam() {
        CatsResponse html400 = CatsResponse.builder().responseCode(400).body("<html>Bad Request</html>")
                .responseContentType("text/html;charset=utf-8").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(html400);

        FuzzingData unconstrainedPath = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/accounts/{accountId}/items")
                .headers(Set.of())
                .payload("{\"accountId\":\"123\"}")
                .allFields(Set.of("accountId"))
                .allRequiredFields(List.of("accountId"))
                .reqSchema(new Schema<>().type("object"))
                .requestPropertyTypes(Map.of("accountId", new Schema<>().type("string")))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("200", "400"))
                .responseContentTypes(Map.of("400", List.of("application/json")))
                .build();

        stringFieldsRightBoundaryFuzzer.fuzz(unconstrainedPath);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(unconstrainedPath), Mockito.eq(html400),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX), Mockito.eq(true), Mockito.eq(true));

        Mockito.reset(testCaseListener);
        processingArguments.setExtremePayloads(true);

        stringFieldsRightBoundaryFuzzer.fuzz(unconstrainedPath);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(unconstrainedPath), Mockito.eq(html400),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX), Mockito.eq(false), Mockito.eq(false));
    }

    @Test
    void shouldKeepStrictContentTypeForBoundedUrlParamEnumDateAndBodyField() {
        CatsResponse json422 = CatsResponse.builder().responseCode(422).body("{}")
                .responseContentType("application/json").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(json422);

        FuzzingData boundedParams = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/accounts/{accountId}/events")
                .headers(Set.of())
                .payload("{\"accountId\":\"123\",\"since\":\"2026-01-01\",\"kind\":\"CREATED\"}")
                .allFields(Set.of("accountId", "since", "kind"))
                .allRequiredFields(List.of("accountId", "since"))
                .reqSchema(new Schema<>().type("object"))
                .requestPropertyTypes(Map.of(
                        "accountId", new Schema<>().type("string").maxLength(36),
                        "since", new Schema<>().type("string").format("date"),
                        "kind", new Schema<>().type("string")._enum(List.of("CREATED", "UPDATED"))))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of("since", "kind"))
                .responseCodes(Set.of("200", "422"))
                .responseContentTypes(Map.of("422", List.of("application/json")))
                .build();

        stringFieldsRightBoundaryFuzzer.fuzz(boundedParams);

        Mockito.verify(testCaseListener, Mockito.times(3)).reportResult(
                Mockito.any(), Mockito.eq(boundedParams), Mockito.eq(json422),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX), Mockito.eq(true), Mockito.eq(true));

        Mockito.reset(testCaseListener);
        CatsResponse html400 = CatsResponse.builder().responseCode(400).body("<html>Bad Request</html>")
                .responseContentType("text/html;charset=utf-8").build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(html400);

        FuzzingData bodyData = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/items")
                .headers(Set.of())
                .payload("{\"note\":\"hello\"}")
                .allFields(Set.of("note"))
                .allRequiredFields(List.of())
                .reqSchema(new Schema<>().type("object"))
                .requestPropertyTypes(Map.of("note", new Schema<>().type("string")))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("201", "400"))
                .responseContentTypes(Map.of("400", List.of("application/json")))
                .build();

        stringFieldsRightBoundaryFuzzer.fuzz(bodyData);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(bodyData), Mockito.eq(html400),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX), Mockito.eq(true), Mockito.eq(true));
    }
}
