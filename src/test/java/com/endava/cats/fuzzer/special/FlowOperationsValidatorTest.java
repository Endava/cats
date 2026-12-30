package com.endava.cats.fuzzer.special;

import com.endava.cats.exception.CatsUsageException;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

@QuarkusTest
class FlowOperationsValidatorTest {
    private static final OpenAPI OPEN_API = new OpenAPI().paths(new Paths()
            .addPathItem("/pets", new PathItem().get(new Operation()).post(new Operation()))
            .addPathItem("/pets/{petId}", new PathItem().get(new Operation()))
            .addPathItem("/orders/{orderId}:cancel", new PathItem().post(new Operation()))
            .addPathItem("/sessions?key={key}&active={active}", new PathItem().get(new Operation()))
            .addPathItem("/files/{path}?op=LIST", new PathItem().get(new Operation()))
            .addPathItem("/plans", new PathItem().post(new Operation()))
            .addPathItem("/queues/{sid}.json", new PathItem().get(new Operation()))
            .addPathItem("/shared", new PathItem().$ref("other.yml#/shared")));

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET: /pets", "GET: /pets/", "GET: /PETS/7?expand=items", "GET: /pets/{id}", "GET: /pets/${saved}", "GET: /${kind}/7", "GET: /${kind}s/7", "GET: /${steps.1.link}",
            "GET: /${resource}/7", "GET: /${stage}/7", "POST: /orders/7:cancel", "ALL: all", "ALL: /pets/{petId}", "DELETE: /shared", "GET: '/#(regex \"pets\")/7'",
            "GET: /sessions?key={key}&active={active}", "GET: /sessions", "GET: /sessions?key=1", "GET: /files/a?op=LIST&x=1", "GET: /files/a?op=${op}", "GET: /pets/${id?}", "GET: /pets/${file}", "GET: '${slash}/7'", "GET: /pets/a(b", "GET: /pets/a(b?x=1", "GET: '/pets/${bracket}'",
            "POST: '${empty}/plans'", "POST: '${nothing}/plans'", "POST: '/plans/${empty}'", "POST: '${saved}/plans'", "POST: '/plans/${saved}'", "POST: '${any?}/plans'", "POST: '${any?}/${empty}/plans'", "POST: '${any?}/${other?}/plans'", "POST: '/plans/${any?}/${other?}'", "GET: '/files/a?op=LIST&$top=5'",
            "GET: '/queues/${saved}.json'", "GET: '/files/a?${qs}'", "GET: '/files/a?${saved}'", "GET: '/files/a?${name}=LIST'", "GET: /pets/#(replace('a/7','a/',''))"})
    void shouldAcceptStepsWithADeclaredOperation(String target) {
        FunctionalFlowDocument document = flow(target);

        Assertions.assertThatCode(() -> FlowOperationsValidator.validate(document, document.steps(), Map.of("stage", "pets"), OPEN_API)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET: /petz", "GET: /petz/${saved}", "GET: /pets/7/toys", "DELETE: /pets/7", "POST: /orders/7:cnacel", "ALL: /petz", "GET: /${typo}/7", "GET: /${env}/7", "GET: /files/a?op=LSIT", "GET: /files/a", "GET: '/files/a?${name}=LSIT'",
            "GET: '/pets/${saved}/toys'", "POST: '/plans/${saved}/x'", "POST: '/plans/x-${saved}'", "POST: '/api${saved}/plans'", "GET: '/files/a?op=LSIT&$top=5'"})
    void shouldRejectStepsWithAnUnknownOperation(String target) {
        FunctionalFlowDocument document = flow(target);
        var steps = document.steps();
        Map<String, String> variables = Map.of("env", "petz");

        Assertions.assertThatThrownBy(() -> FlowOperationsValidator.validate(document, steps, variables, OPEN_API))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("my step").hasMessageContaining(target.replace("'", "").substring(target.replace("'", "").indexOf('/')));
    }

    @Test
    void shouldReportEveryUnknownPathOfAFuzzStep() {
        FunctionalFlowDocument document = FunctionalFlowParser.parseContent("""
                steps:
                  - name: sql injection
                    method: GET
                    paths: [/pets, /petz, "/ordres/{orderId}"]
                    status: 4XX
                    fuzz:
                      fields: [petId]
                      payloads: ["'"]
                """);

        Assertions.assertThatThrownBy(() -> FlowOperationsValidator.validate(document, document.steps(), null, OPEN_API))
                .hasMessageContaining("[GET /petz]").hasMessageContaining("[GET /ordres/{orderId}]").hasMessageNotContaining("[GET /pets]");
    }

    @ParameterizedTest
    @CsvSource({"LIST,true", "LSIT,false"})
    void shouldReadFixedQueryValuesFromTheQueryMap(String operation, boolean declared) {
        FunctionalFlowDocument document = FunctionalFlowParser.parseContent("steps: [{GET: /files/a, query: {op: %s}, status: 200}]".formatted(operation));

        Assertions.assertThat(new FlowOperationsValidator(OPEN_API, Map.of()).isDeclared(document.steps().getFirst(), "/files/a")).isEqualTo(declared);
    }

    @Test
    void shouldReportStepsWithoutAMethod() {
        FunctionalFlowDocument document = FunctionalFlowParser.parseContent("steps: [{name: a, path: /oders, status: 200, fuzz: {fields: [id], payloads: [x]}}]");

        Assertions.assertThatThrownBy(() -> FlowOperationsValidator.validate(document, document.steps(), null, OPEN_API)).hasMessageContaining("a [ALL /oders]");
    }

    @Test
    void shouldAcceptValuesWhichChangeForEveryRow() {
        FunctionalFlowDocument document = FunctionalFlowParser.parseContent("""
                variables: {resource: petz}
                steps:
                  - GET: /${resource}/7
                    status: 200
                    forEach:
                      - resource: pets
                """);

        Assertions.assertThatCode(() -> FlowOperationsValidator.validate(document, document.steps(), Map.of(), OPEN_API)).doesNotThrowAnyException();
    }

    private static FunctionalFlowDocument flow(String target) {
        return FunctionalFlowParser.parseContent("""
                variables:
                  resource: pets
                  typo: petz
                  file: docs/readme.md
                  slash: /pets
                  empty: ""
                  nothing: null
                  qs: "op=LIST&x=1"
                  name: op
                  bracket: a(b?c
                steps:
                  - name: my step
                    %s
                    status: 200
                    save: {saved: id, kind: type}
                """.formatted(target));
    }
}
