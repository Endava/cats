package com.endava.cats.fuzzer.fields;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.fuzzer.executor.FieldsIteratorExecutor;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Set;

@QuarkusTest
class ReplacePrimitivesWithObjectsFieldsFuzzerTest {

    ServiceCaller serviceCaller;
    @InjectSpy
    TestCaseListener testCaseListener;
    FieldsIteratorExecutor catsExecutor;
    private ReplacePrimitivesWithObjectsFieldsFuzzer replacePrimitivesWithObjectsFieldsFuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        catsExecutor = new FieldsIteratorExecutor(serviceCaller, testCaseListener, Mockito.mock(MatchArguments.class), Mockito.mock(FilesArguments.class));
        replacePrimitivesWithObjectsFieldsFuzzer = new ReplacePrimitivesWithObjectsFieldsFuzzer(catsExecutor);
    }

    @Test
    void shouldHaveDescription() {
        Assertions.assertThat(replacePrimitivesWithObjectsFieldsFuzzer.description()).isNotBlank();
    }

    @Test
    void shouldHaveToString() {
        Assertions.assertThat(replacePrimitivesWithObjectsFieldsFuzzer).hasToString("ReplacePrimitivesWithObjectsFieldsFuzzer");
    }

    @Test
    void shouldSkipForNonBodyMethods() {
        Assertions.assertThat(replacePrimitivesWithObjectsFieldsFuzzer.skipForHttpMethods())
                .contains(HttpMethod.GET, HttpMethod.DELETE, HttpMethod.HEAD);
    }

    @Test
    void shouldSkipIfFieldObject() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("objectField"));
        Mockito.when(data.getPayload()).thenReturn("""
                    {"objectField": {"inner": "inner"}}
                """);
        replacePrimitivesWithObjectsFieldsFuzzer.fuzz(data);
        Mockito.verifyNoInteractions(testCaseListener);
    }

    @Test
    void shouldReplaceIfFieldPrimitive() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(200).build());

        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("objectField"));
        Mockito.when(data.getPayload()).thenReturn("""
                    {"objectField": 12}
                """);
        replacePrimitivesWithObjectsFieldsFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(1)).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.eq(ResponseCodeFamilyPredefined.FOURXX));
    }

    @Test
    void shouldReplaceStringSchemaFieldWithActualJsonObject() {
        FuzzingData data = Mockito.mock(FuzzingData.class);
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().body("{}").responseCode(400).build());
        Mockito.when(data.getAllFieldsByHttpMethod()).thenReturn(Set.of("description"));
        Mockito.when(data.getRequestPropertyTypes()).thenReturn(java.util.Map.of("description", new io.swagger.v3.oas.models.media.StringSchema()));
        Mockito.when(data.getPayload()).thenReturn("{\"description\":\"plain text\"}");

        replacePrimitivesWithObjectsFieldsFuzzer.fuzz(data);

        org.mockito.ArgumentCaptor<com.endava.cats.io.ServiceData> captor = org.mockito.ArgumentCaptor.forClass(com.endava.cats.io.ServiceData.class);
        Mockito.verify(serviceCaller).call(captor.capture());
        com.google.gson.JsonElement desc = com.google.gson.JsonParser.parseString(captor.getValue().getPayload())
                .getAsJsonObject().get("description");
        Assertions.assertThat(desc.isJsonObject()).isTrue();
    }
}
