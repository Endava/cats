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
            .addPathItem("/shared", new PathItem().$ref("other.yml#/shared")));

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET: /pets", "GET: /pets/", "GET: /PETS/7?expand=items", "GET: /pets/{id}", "GET: /pets/${saved}", "GET: /${kind}/7", "GET: /${kind}s/7", "GET: /${steps.1.link}",
            "GET: /${resource}/7", "GET: /${stage}/7", "POST: /orders/7:cancel", "ALL: all", "ALL: /pets/{petId}", "DELETE: /shared", "GET: '/#(regex \"pets\")/7'"})
    void shouldAcceptStepsWithADeclaredOperation(String target) {
        FunctionalFlowDocument document = flow(target);

        Assertions.assertThatCode(() -> FlowOperationsValidator.validate(document, document.steps(), Map.of("stage", "pets"), OPEN_API)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET: /petz", "GET: /petz/${saved}", "GET: /pets/7/toys", "DELETE: /pets/7", "POST: /orders/7:cnacel", "ALL: /petz", "GET: /${typo}/7", "GET: /${env}/7", "GET: /pets/${saved}/toys/${steps.1.id}/x/y/z/w"})
    void shouldRejectStepsWithAnUnknownOperation(String target) {
        FunctionalFlowDocument document = flow(target);

        Assertions.assertThatThrownBy(() -> FlowOperationsValidator.validate(document, document.steps(), Map.of("env", "petz"), OPEN_API))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("my step").hasMessageContaining(target.substring(target.indexOf('/')));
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
                steps:
                  - name: my step
                    %s
                    status: 200
                    save: {saved: id, kind: type}
                """.formatted(target));
    }
}
