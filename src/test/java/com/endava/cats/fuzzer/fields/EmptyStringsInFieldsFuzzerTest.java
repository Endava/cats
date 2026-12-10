package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.strategy.FuzzingStrategy;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class EmptyStringsInFieldsFuzzerTest {
    private ServiceCaller serviceCaller;
    @InjectSpy
    private TestCaseListener testCaseListener;
    private FilterArguments filterArguments;
    private FilesArguments filesArguments;
    private ProcessingArguments processingArguments;

    private EmptyStringsInFieldsFuzzer emptyStringsInFieldsFuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        filesArguments = Mockito.mock(FilesArguments.class);
        filterArguments = Mockito.mock(FilterArguments.class);
        processingArguments = Mockito.mock(ProcessingArguments.class);
        Mockito.when(processingArguments.isStrictTypes()).thenReturn(true);

        emptyStringsInFieldsFuzzer = new EmptyStringsInFieldsFuzzer(serviceCaller, testCaseListener, filesArguments, filterArguments, processingArguments);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
    }

    @Test
    void shouldNotRunForSkippedFields() {
        Mockito.when(filterArguments.getSkipFields()).thenReturn(Collections.singletonList("id"));
        Assertions.assertThat(emptyStringsInFieldsFuzzer.skipForFields()).containsOnly("id");
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("id"));
        Mockito.when(data.getPayload()).thenReturn("{}");
        emptyStringsInFieldsFuzzer.fuzz(data);

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.any());
    }

    @Test
    void shouldFuzzTheRootPlainTextBody() {
        Mockito.when(filesArguments.getRefData("/text")).thenReturn(Map.of());
        Mockito.when(filterArguments.getSkipFields()).thenReturn(List.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(400).body("{}").build());
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/text")
                .headers(Set.of())
                .payload("\"hello\"")
                .reqSchema(new StringSchema())
                .requestPropertyTypes(Map.of("$", new StringSchema()))
                .requestContentTypes(List.of("text/plain"))
                .selectedRequestContentType("text/plain")
                .queryParams(Set.of())
                .responseCodes(Set.of("400"))
                .build();

        emptyStringsInFieldsFuzzer.fuzz(data);

        Mockito.verify(serviceCaller).call(Mockito.argThat(request ->
                request.getMutationTargets().contains(RequestTarget.requestBody()) && request.getResponseValidationFields().isEmpty()));
    }

    @Test
    void shouldReturnExpectedResultCode4xx() {
        Assertions.assertThat(emptyStringsInFieldsFuzzer.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern()).isEqualTo(ResponseCodeFamilyPredefined.FOURXX);
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(emptyStringsInFieldsFuzzer.description()).isNotBlank();
    }

    @Test
    void shouldHaveTypeOfData() {
        Assertions.assertThat(emptyStringsInFieldsFuzzer.typeOfDataSentToTheService()).isNotBlank();
    }

    @Test
    void shouldReturnSkipStrategy() {
        FuzzingStrategy fuzzingStrategy = emptyStringsInFieldsFuzzer.getFieldFuzzingStrategy(null, null).getFirst();
        Assertions.assertThat(fuzzingStrategy.name()).isEqualTo(FuzzingStrategy.replace().name());
        Assertions.assertThat(fuzzingStrategy.getData()).isEqualTo("");
    }

    @Test
    void shouldNotRunFuzzerWhenGetButNoQueryParam() {
        FuzzingData data = FuzzingData.builder().method(HttpMethod.GET).queryParams(Set.of("query1")).build();
        Assertions.assertThat(emptyStringsInFieldsFuzzer.isFuzzerWillingToFuzz(data, "notQuery")).isFalse();
    }

    @Test
    void shouldRunFuzzerWhenGetAndQueryParam() {
        FuzzingData data = FuzzingData.builder().method(HttpMethod.GET).queryParams(Set.of("query1")).build();
        Assertions.assertThat(emptyStringsInFieldsFuzzer.isFuzzerWillingToFuzz(data, "query1")).isTrue();
    }

    @Test
    void shouldRunFuzzerWhenPost() {
        FuzzingData data = FuzzingData.builder().method(HttpMethod.POST).build();
        Assertions.assertThat(emptyStringsInFieldsFuzzer.isFuzzerWillingToFuzz(data, "notQuery")).isTrue();
    }

    @Test
    void shouldExpect4xxOr2xxForOptionalQueryParameter() {
        StringSchema sortSchema = new StringSchema();
        sortSchema.setEnum(List.of("asc", "desc"));
        Mockito.when(filesArguments.getRefData("/evals")).thenReturn(Map.of());
        Mockito.when(filterArguments.getSkipFields()).thenReturn(List.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(200).body("{}").build());

        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/evals")
                .headers(Set.of())
                .payload("{\"sort_direction\":\"desc\"}")
                .allFields(Set.of("sort_direction"))
                .allRequiredFields(List.of())
                .reqSchema(new StringSchema())
                .requestPropertyTypes(Map.of("sort_direction", sortSchema))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of("sort_direction"))
                .responseCodes(Set.of("200", "400"))
                .build();

        emptyStringsInFieldsFuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(data), Mockito.any(),
                Mockito.eq(ResponseCodeFamilyPredefined.FOURXX_TWOXX), Mockito.anyBoolean(), Mockito.anyBoolean());
    }

    @ParameterizedTest
    @CsvSource({
            "false,false,true,0,FOURXX",
            "false,false,false,0,FOURXX_TWOXX",
            "false,true,true,0,FOURXX_TWOXX",
            "false,true,false,0,FOURXX_TWOXX",
            "true,true,true,0,FOURXX",
            "true,true,false,0,FOURXX",
            "false,true,true,1,FOURXX",
            "false,true,false,1,FOURXX"
    })
    void shouldResolveExpectedResponseCodeForBodyEnumFields(
            boolean required, boolean hasDefault, boolean strictTypes, int minLength, ResponseCodeFamilyPredefined expectedCode) {
        Mockito.when(processingArguments.isStrictTypes()).thenReturn(strictTypes);
        Schema<?> modeSchema = new Schema<>().type("string")._enum(List.of("STANDARD", "EXPRESS"));
        if (hasDefault) {
            modeSchema.setDefault("STANDARD");
        }
        if (minLength > 0) {
            modeSchema.setMinLength(minLength);
        }
        Mockito.when(filesArguments.getRefData("/orders")).thenReturn(Map.of());
        Mockito.when(filterArguments.getSkipFields()).thenReturn(List.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(422).body("{}").build());

        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/orders")
                .headers(Set.of())
                .payload("{\"mode\":\"STANDARD\"}")
                .allFields(Set.of("mode"))
                .allRequiredFields(required ? List.of("mode") : List.of())
                .reqSchema(new Schema<>().type("object"))
                .requestPropertyTypes(Map.of("mode", modeSchema))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("201", "422"))
                .build();

        emptyStringsInFieldsFuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(data), Mockito.any(),
                Mockito.eq(expectedCode), Mockito.anyBoolean(), Mockito.anyBoolean());
        Assertions.assertThat(expectedCode.matchesAllowedResponseCodes("422")).isTrue();
        Assertions.assertThat(expectedCode.matchesAllowedResponseCodes("500")).isFalse();
    }

    @Test
    void shouldExpect2xxWhenOptionalBodyEnumExplicitlyAllowsEmptyString() {
        Schema<?> modeSchema = new Schema<>().type("string")._enum(List.of("", "STANDARD", "EXPRESS"));
        Mockito.when(filesArguments.getRefData("/orders")).thenReturn(Map.of());
        Mockito.when(filterArguments.getSkipFields()).thenReturn(List.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(201).body("{}").build());

        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/orders")
                .headers(Set.of())
                .payload("{\"mode\":\"STANDARD\"}")
                .allFields(Set.of("mode"))
                .allRequiredFields(List.of())
                .reqSchema(new Schema<>().type("object"))
                .requestPropertyTypes(Map.of("mode", modeSchema))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("201", "422"))
                .build();

        emptyStringsInFieldsFuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(data), Mockito.any(),
                Mockito.eq(ResponseCodeFamilyPredefined.TWOXX), Mockito.anyBoolean(), Mockito.anyBoolean());
    }

    @ParameterizedTest
    @CsvSource({"true,FOURXX", "false,FOURXX_TWOXX"})
    void shouldConsiderStrictTypesForRequiredBooleanField(boolean strictTypes, ResponseCodeFamilyPredefined expectedCode) {
        Mockito.when(processingArguments.isStrictTypes()).thenReturn(strictTypes);
        Mockito.when(filesArguments.getRefData("/risk-rules")).thenReturn(Map.of());
        Mockito.when(filterArguments.getSkipFields()).thenReturn(List.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(201).body("{}").build());

        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/risk-rules")
                .headers(Set.of())
                .payload("{\"active\":true}")
                .allFields(Set.of("active"))
                .allRequiredFields(List.of("active"))
                .reqSchema(new BooleanSchema())
                .requestPropertyTypes(Map.of("active", new BooleanSchema()))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("201", "422"))
                .build();

        emptyStringsInFieldsFuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(data), Mockito.any(),
                Mockito.eq(expectedCode), Mockito.anyBoolean(), Mockito.anyBoolean());
    }

    @ParameterizedTest
    @CsvSource({
            "string,uuid,false,true,FOURXX",
            "string,uuid,false,false,FOURXX_TWOXX",
            "string,uuid,true,false,FOURXX",
            "string,date,false,true,FOURXX",
            "string,date,false,false,FOURXX_TWOXX",
            "string,date-time,false,false,FOURXX_TWOXX",
            "string,uri,false,false,FOURXX_TWOXX",
            "string,url,false,false,FOURXX_TWOXX",
            "integer,,false,false,FOURXX_TWOXX",
            "integer,,true,false,FOURXX",
            "number,,false,false,FOURXX_TWOXX",
            "string,,false,false,FOURXX"
    })
    void shouldConsiderStrictTypesForEmptyStringCoercibleFields(
            String type, String format, boolean required, boolean strictTypes, ResponseCodeFamilyPredefined expectedCode) {
        Mockito.when(processingArguments.isStrictTypes()).thenReturn(strictTypes);
        Mockito.when(filesArguments.getRefData("/authorizations")).thenReturn(Map.of());
        Mockito.when(filterArguments.getSkipFields()).thenReturn(List.of());
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(201).body("{}").build());

        Schema<?> fieldSchema = new Schema<>().type(type);
        if (format != null && !format.isEmpty()) {
            fieldSchema.setFormat(format);
        }
        if ("string".equals(type)) {
            fieldSchema.setMinLength(36);
            fieldSchema.setMaxLength(36);
        }

        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/authorizations")
                .headers(Set.of())
                .payload("{\"field\":\"d4f3d59b-91c6-43dc-8f85-6fd0f3d45b67\"}")
                .allFields(Set.of("field"))
                .allRequiredFields(required ? List.of("field") : List.of())
                .reqSchema(new StringSchema())
                .requestPropertyTypes(Map.of("field", fieldSchema))
                .requestContentTypes(List.of("application/json"))
                .queryParams(Set.of())
                .responseCodes(Set.of("201", "400"))
                .build();

        emptyStringsInFieldsFuzzer.fuzz(data);

        Mockito.verify(testCaseListener).reportResult(
                Mockito.any(), Mockito.eq(data), Mockito.any(),
                Mockito.eq(expectedCode), Mockito.anyBoolean(), Mockito.anyBoolean());
    }
}
