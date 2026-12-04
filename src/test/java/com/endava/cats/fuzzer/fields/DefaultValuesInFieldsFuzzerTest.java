package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.fuzzer.executor.FieldsIteratorExecutor;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class DefaultValuesInFieldsFuzzerTest {
    ServiceCaller serviceCaller;
    @InjectSpy
    TestCaseListener testCaseListener;
    private FieldsIteratorExecutor catsExecutor;
    private DefaultValuesInFieldsFuzzer defaultValuesInFieldsFuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        catsExecutor = new FieldsIteratorExecutor(serviceCaller, testCaseListener, Mockito.mock(MatchArguments.class), Mockito.mock(FilesArguments.class));
        defaultValuesInFieldsFuzzer = new DefaultValuesInFieldsFuzzer(catsExecutor);
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(defaultValuesInFieldsFuzzer.description()).isNotBlank();
    }

    @Test
    void shouldHaveToString() {
        Assertions.assertThat(defaultValuesInFieldsFuzzer).hasToString("DefaultValuesInFieldsFuzzer");
    }

    @Test
    void shouldSkipForNonBodyMethods() {
        Assertions.assertThat(defaultValuesInFieldsFuzzer.skipForHttpMethods()).isEmpty();
    }

    @Test
    void shouldSkipIfEnum() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("myField"));
        Schema<String> myEnumSchema = new Schema<>();
        myEnumSchema.setEnum(List.of("one", "two"));
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", myEnumSchema));
        Mockito.when(data.getPayload()).thenReturn("""
                    {"myField": 3}
                """);
        defaultValuesInFieldsFuzzer.fuzz(data);
        Mockito.verifyNoInteractions(testCaseListener);
    }

    @Test
    void shouldSkipIfDiscriminator() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("myField"));
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("myField", new Schema<String>()));
        Mockito.when(testCaseListener.isFieldNotADiscriminator("myField")).thenReturn(false);
        Mockito.when(data.getPayload()).thenReturn("""
                    {"myField": 3}
                """);
        defaultValuesInFieldsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(0)).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.eq(ResponseCodeFamilyPredefined.FOURXX));
    }

    @Test
    void shouldExecuteWhenHavingDefaultAndNoDiscriminatorOrEnum() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(200).build());
        Schema<String> mySchema = new Schema<>();
        mySchema.setDefault("test");
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("objectField#myField", mySchema));
        Mockito.when(testCaseListener.isFieldNotADiscriminator("objectField#myField")).thenReturn(true);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("objectField#myField"));
        Mockito.when(data.getPayload()).thenReturn("""
                    {"objectField": {
                            "myField": "innerValue"
                        }
                    }
                """);
        defaultValuesInFieldsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(1)).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.eq(ResponseCodeFamilyPredefined.TWOXX));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "date, 2026-01-01, 2026-01-01",
            "date, 2024-02-29, 2024-02-29",
            "date-time, 2026-01-01T10:15:30Z, 2026-01-01T10:15:30Z"
    })
    void shouldFormatTemporalDefaultsAsIso8601(String format, String input, String expectedIso) {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(200).build());
        Schema<Object> temporalSchema = new Schema<>();
        temporalSchema.type("string").format(format);
        Object defaultVal = "date".equals(format)
                ? java.util.Date.from(java.time.LocalDate.parse(input).atStartOfDay(java.time.ZoneOffset.UTC).toInstant())
                : java.time.OffsetDateTime.parse(input);
        temporalSchema.setDefault(defaultVal);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("createdOn", temporalSchema));
        Mockito.when(testCaseListener.isFieldNotADiscriminator("createdOn")).thenReturn(true);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("createdOn"));
        Mockito.when(data.getPayload()).thenReturn("{\"createdOn\":\"2020-01-01\"}");

        defaultValuesInFieldsFuzzer.fuzz(data);

        org.mockito.ArgumentCaptor<com.endava.cats.io.ServiceData> captor = org.mockito.ArgumentCaptor.forClass(com.endava.cats.io.ServiceData.class);
        Mockito.verify(serviceCaller).call(captor.capture());
        Assertions.assertThat(captor.getValue().getPayload()).contains("\"createdOn\":\"" + expectedIso + "\"");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"{\"a\":1}", "[1,2,3]", "{}"})
    void shouldKeepJsonLookingStringDefaultsAsJsonStrings(String jsonLikeDefault) {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(200).build());
        Schema<String> stringSchema = new Schema<>();
        stringSchema.type("string")._default(jsonLikeDefault);
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("template", stringSchema));
        Mockito.when(testCaseListener.isFieldNotADiscriminator("template")).thenReturn(true);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("template"));
        Mockito.when(data.getPayload()).thenReturn("{\"template\":\"plain\"}");

        defaultValuesInFieldsFuzzer.fuzz(data);

        org.mockito.ArgumentCaptor<com.endava.cats.io.ServiceData> captor = org.mockito.ArgumentCaptor.forClass(com.endava.cats.io.ServiceData.class);
        Mockito.verify(serviceCaller).call(captor.capture());
        com.google.gson.JsonElement parsed = com.google.gson.JsonParser.parseString(captor.getValue().getPayload());
        com.google.gson.JsonElement templateEl = parsed.getAsJsonObject().get("template");
        Assertions.assertThat(templateEl.isJsonPrimitive() && templateEl.getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThat(templateEl.getAsString()).isEqualTo(jsonLikeDefault);
    }

    @Test
    void shouldNotWrapPlainStringDefaultInExtraQuotesInScenario() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(200).build());
        Schema<String> stringSchema = new Schema<>();
        stringSchema.type("string")._default("plain-default");
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(Map.of("label", stringSchema));
        Mockito.when(testCaseListener.isFieldNotADiscriminator("label")).thenReturn(true);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("label"));
        Mockito.when(data.getPayload()).thenReturn("{\"label\":\"old\"}");

        defaultValuesInFieldsFuzzer.fuzz(data);

        org.mockito.ArgumentCaptor<Object[]> argsCaptor = org.mockito.ArgumentCaptor.forClass(Object[].class);
        Mockito.verify(testCaseListener).addScenario(Mockito.any(), Mockito.anyString(), argsCaptor.capture());
        String strategyText = String.valueOf(argsCaptor.getValue()[1]);
        Assertions.assertThat(strategyText).contains("REPLACE with plain-default").doesNotContain("\"plain-default\"");
    }
}
