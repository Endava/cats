package com.endava.cats.fuzzer.special;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.FileNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class SecurityFuzzerTest {
    private FilesArguments filesArguments;
    private ServiceCaller serviceCaller;
    @InjectSpy
    private TestCaseListener testCaseListener;
    private SecurityFuzzer securityFuzzer;

    @BeforeEach
    void setup() {
        serviceCaller = Mockito.mock(ServiceCaller.class);
        filesArguments = new FilesArguments();
        FunctionalFlowFuzzer functionalFlowFuzzer = new FunctionalFlowFuzzer(filesArguments, serviceCaller, testCaseListener);
        securityFuzzer = new SecurityFuzzer(filesArguments, functionalFlowFuzzer, testCaseListener);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
    }

    @Test
    void shouldThrowExceptionWhenFileDoesNotExist() {
        ReflectionTestUtils.setField(filesArguments, "securityFuzzerFile", new File("mumu"));

        Assertions.assertThatThrownBy(() -> filesArguments.loadSecurityFuzzerFile()).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldRejectNonFlowSecurityFuzzerFile() {
        ReflectionTestUtils.setField(filesArguments, "securityFuzzerFile", new File("src/test/resources/functionalFuzzer.yml"));

        Assertions.assertThatThrownBy(() -> filesArguments.loadSecurityFuzzerFile())
                .hasMessageContaining("File format is wrong for SecurityFuzzer");
    }

    @Test
    void givenAnEmptySecurityFuzzerFile_whenTheFuzzerRuns_thenNothingHappens() {
        FuzzingData data = FuzzingData.builder().build();
        SecurityFuzzer spyCustomFuzzer = Mockito.spy(securityFuzzer);
        spyCustomFuzzer.fuzz(data);

        Mockito.verifyNoInteractions(testCaseListener);
    }

    @Test
    void shouldOverrideMethods() {
        Assertions.assertThat(securityFuzzer.description()).isNotNull();
        Assertions.assertThat(securityFuzzer).hasToString(securityFuzzer.getClass().getSimpleName());
    }

    @Test
    void givenASecurityFuzzerFileWithAPathThatIsNotInContract_whenTheFuzzerRuns_thenAnErrorIsReported() throws Exception {
        FuzzingData data = setContext("src/test/resources/securityFuzzer.yml", "{'name': {'first': 'Cats'}, 'id': '25'}");
        SecurityFuzzer spySecurityFuzzer = Mockito.spy(securityFuzzer);
        filesArguments.loadSecurityFuzzerFile();
        spySecurityFuzzer.fuzz(data);
        Mockito.verifyNoInteractions(testCaseListener);
    }

    @Test
    void givenASecurityFuzzerFileWithMissingReservedWords_whenTheFuzzerRuns_thenAnErrorIsReported() throws Exception {
        FuzzingData data = setContext("src/test/resources/securityFuzzer-missing.yml", "{'name': {'first': 'Cats'}, 'id': '25'}");
        SecurityFuzzer spySecurityFuzzer = Mockito.spy(securityFuzzer);
        filesArguments.loadSecurityFuzzerFile();
        spySecurityFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(1)).recordError("is missing the following mandatory entries: [method, fields or fieldTypes]");
    }

    @ParameterizedTest
    @CsvSource({"securityFuzzer-allPaths.yml", "securityFuzzer-all.yml"})
    void shouldRunSecurityTestsWhenAllPathIsUsed(String securityFuzzerFile) throws Exception {
        FuzzingData data = setContext("src/test/resources/" + securityFuzzerFile, "{'name': {'first': 'Cats'}, 'id': '25'}");
        SecurityFuzzer spySecurityFuzzer = Mockito.spy(securityFuzzer);
        filesArguments.loadSecurityFuzzerFile();
        spySecurityFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(22)).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.argThat(arg -> arg.asString().equalsIgnoreCase("200")));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"/plans/7?expand=items|/plans/{id}|1", "/plans/active|/plans/active|1", "/plans/active|/plans/{id}|0", "/plans/{id}|/plans/{id}|1", "/orders/7|/plans/{id}|0"})
    void shouldRunStepsWithConcretePathsForTheirOperationOnly(String target, String contractPath, int expectedCalls, @TempDir Path tempDir) throws Exception {
        Path flow = Files.writeString(tempDir.resolve("security.yml"), "steps:\n  - {name: step, GET: \"%s\", fuzz: {fields: [status], payloads: [PAY]}, expect: {status: 200}}\n".formatted(target));
        ReflectionTestUtils.setField(filesArguments, "securityFuzzerFile", flow.toFile());
        filesArguments.loadSecurityFuzzerFile();
        OpenAPI openAPI = new OpenAPI().paths(new Paths().addPathItem("/plans/{id}", new PathItem().get(new Operation())).addPathItem("/plans/active", new PathItem().get(new Operation())));
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(CatsResponse.builder().responseCode(200).body("{}").headers(List.of()).build());

        securityFuzzer.fuzz(FuzzingData.builder().openApi(openAPI).method(HttpMethod.GET).path(contractPath).contractPath(contractPath).hasRequestBody(false)
                .payload("{\"id\":\"generated\",\"status\":\"generated\"}").allRequiredFields(List.of("id")).reqSchema(new ObjectSchema()).schemaMap(Map.of())
                .headers(new HashSet<>()).responseCodes(Set.of("200")).requestContentTypes(List.of("application/json")).build());

        ArgumentCaptor<ServiceData> calls = ArgumentCaptor.forClass(ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.times(expectedCalls)).call(calls.capture());
        Assertions.assertThat(calls.getAllValues()).allSatisfy(call -> Assertions.assertThat(call.getPayload()).contains("\"status\":\"PAY\""));
        Assertions.assertThat(target.contains("?") ? calls.getValue().getPayload() : "").isEqualTo(target.contains("?") ? "{\"id\":\"7\",\"expand\":\"items\",\"status\":\"PAY\"}" : "");
    }

    @Test
    void givenAnInvalidSecurityFuzzerFile_whenTheFuzzerRuns_thenNoResultIsReport() throws Exception {
        FuzzingData data = setContext("src/test/resources/securityFuzzer-invalidStrings.yml", "{'name': {'first': 'Cats'}, 'id': '25'}");
        filesArguments.loadSecurityFuzzerFile();
        securityFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.never()).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.eq(ResponseCodeFamilyPredefined.TWOXX));
    }

    @ParameterizedTest
    @CsvSource({"src/test/resources/securityFuzzer-fieldTypes.yml,88", "src/test/resources/securityFuzzer-fieldTypes-http-body.yml,22", "src/test/resources/securityFuzzer-arrays.yml,22"})
    void shouldProperlyParseFieldTypesAndExecuteTests(String file, int expectedTestRuns) throws Exception {
        FuzzingData data = setContext(file, "{'name': {'first': 'Cats'}, 'id': '25'}");
        data.getHeaders().add(CatsHeader.builder().name("header").value("value").build());
        SecurityFuzzer spySecurityFuzzer = Mockito.spy(securityFuzzer);
        filesArguments.loadSecurityFuzzerFile();
        spySecurityFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(expectedTestRuns)).reportResult(Mockito.any(), Mockito.eq(data), Mockito.any(), Mockito.argThat(arg -> arg.asString().equalsIgnoreCase("200")));
    }

    @Test
    void shouldSupportInlinePayloadsAndCrossFieldMode() {
        String crossStepYaml = """
                steps:
                  - name: inline_cross_test
                    description: Inline SQLi cross-field check
                    POST: /pets/{id}/move
                    omit: [city]
                    save:
                      savedId: id
                    fuzz:
                      fields: [firstName, lastName]
                      payloads:
                        - "' OR '1'='1"
                        - "'; DROP TABLE pets;--"
                      mode: cross
                    expect:
                      status: 200
                      firstName: "Cats"
                """;
        ReflectionTestUtils.setField(filesArguments, "securityFlowDocument", FunctionalFlowParser.parseContent(crossStepYaml));
        FuzzingData data = setContext("src/test/resources/securityFuzzer-all.yml", "{'firstName': 'Cats', 'id': '25'}");
        securityFuzzer.fuzz(data);
        Mockito.verify(testCaseListener, Mockito.times(2)).reportResultInfo(
                Mockito.any(), Mockito.eq(data), Mockito.eq("Response matches all 'verify' parameters"), Mockito.any());
    }

    @Test
    void shouldFilterSecurityFlowStepsByStepTags() {
        String taggedSecYaml = """
                variables:
                  tenantHeader: "tenant-42"
                steps:
                  - name: sqli_step
                    tags: [sqli]
                    POST: /pets/{id}/move
                    headers:
                      X-Tenant: "${tenantHeader}"
                    fuzz:
                      fields: [firstName]
                      payloads: ["' OR '1'='1"]
                    expect:
                      status: 200
                  - name: xss_step
                    tags: [xss]
                    POST: /pets/{id}/move
                    fuzz:
                      fields: [firstName]
                      payloads: ["<script>alert(1)</script>"]
                    expect:
                      status: 200
                """;
        ReflectionTestUtils.setField(filesArguments, "securityFlowDocument", FunctionalFlowParser.parseContent(taggedSecYaml));
        filesArguments.setStepTags(List.of("sqli"));
        FuzzingData data = setContext("src/test/resources/securityFuzzer-all.yml", "{'firstName': 'Cats', 'id': '25'}");
        securityFuzzer.fuzz(data);
        org.mockito.ArgumentCaptor<com.endava.cats.io.ServiceData> captor = org.mockito.ArgumentCaptor.forClass(com.endava.cats.io.ServiceData.class);
        Mockito.verify(serviceCaller, Mockito.times(1)).call(captor.capture());
        Assertions.assertThat(captor.getValue().getHeaders())
                .anySatisfy(h -> Assertions.assertThat(h.getName()).isEqualTo("X-Tenant")
                        .satisfies(_ -> Assertions.assertThat(h.getValue()).isEqualTo("tenant-42")));
    }

    private FuzzingData setContext(String fuzzerFile, String responsePayload) {
        ReflectionTestUtils.setField(filesArguments, "securityFuzzerFile", new File(fuzzerFile));
        Map<String, List<String>> responses = new HashMap<>();
        responses.put("200", Collections.singletonList("response"));
        CatsResponse catsResponse = CatsResponse.builder()
                .responseCode(200).body(responsePayload).httpMethod("POST")
                .responseTimeInMs(2)
                .responseContentType("application/json")
                .build();
        Map<String, Schema> properties = new HashMap<>();
        properties.put("firstName", new StringSchema());
        properties.put("lastName", new StringSchema());
        properties.put("age", new IntegerSchema());
        properties.put("city", new StringSchema());
        StringSchema email = new StringSchema();
        email.setFormat("email");
        properties.put("email", email);
        ObjectSchema person = new ObjectSchema();
        person.setProperties(properties);
        FuzzingData data = FuzzingData.builder().path("/pets/{id}/move").contractPath("/pets/{id}/move").payload("{'name':'oldValue', 'firstName':'John','lastName':'Cats','email':'john@yahoo.com', 'arrayField':[5,4]}").
                responses(responses).responseCodes(Collections.singleton("200")).method(HttpMethod.POST).reqSchema(person).headers(new HashSet<>())
                .requestContentTypes(List.of("application/json")).responseContentTypes(Collections.singletonMap("200", Collections.singletonList("application/json"))).requestPropertyTypes(properties).build();
        Mockito.when(serviceCaller.call(Mockito.any())).thenReturn(catsResponse);

        return data;
    }

}
