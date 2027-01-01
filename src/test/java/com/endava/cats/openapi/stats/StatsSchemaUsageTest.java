package com.endava.cats.openapi.stats;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@QuarkusTest
class StatsSchemaUsageTest {

    @Test
    void shouldHandleUnavailableAuthoredContractDynamicRefsDiscriminatorsAndCallbacks(@TempDir Path tempDir) throws Exception {
        StatsSource unavailable = new StatsSource(new OpenAPI(), Optional.empty(), "3.0.3", 0);
        StatsSchemaUsage.Result unavailResult = StatsSchemaUsage.analyze(unavailable, new StatsInventory(unavailable), Set.of());
        Assertions.assertThat(Map.<String, Object>copyOf(unavailResult.section().summary()))
                .containsEntry("status", "unavailable");

        Path oas31 = Files.writeString(tempDir.resolve("oas31.yaml"), """
                openapi: 3.1.0
                info: { title: Usage31, version: "1.0" }
                paths:
                  /pets:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/Pet'
                              properties:
                                extra:
                                  $ref: '#/components/schemas/Extra'
                      responses:
                        '200':
                          description: ok
                          content:
                            application/json:
                              schema:
                                $ref: '#/components/schemas/DynamicHolder'
                      callbacks:
                        onPet:
                          '{$request.body#/cb}':
                            post:
                              responses:
                                '200': { description: ok }
                components:
                  schemas:
                    Pet:
                      type: object
                      discriminator:
                        propertyName: kind
                        mapping:
                          dog: Dog
                          bad: '#/components/schemas/NotAnObject'
                    Dog:
                      type: object
                    Extra:
                      type: string
                    DynamicHolder:
                      $id: https://example.com/dyn
                      type: object
                    NotAnObject: "scalar"
                    Unused:
                      type: string
                """);

        StatsSource src = StatsSource.read(oas31.toString());
        StatsInventory inv = new StatsInventory(src);
        StatsSchemaUsage.Result result = StatsSchemaUsage.analyze(src, inv,
                Set.of("Pet", "Dog", "Extra", "DynamicHolder", "NotAnObject", "Unused"));

        Assertions.assertThat(Map.<String, Object>copyOf(result.section().summary()))
                .containsEntry("status", "partial");
        Assertions.assertThat(result.unusedSchemas()).isEmpty();
    }
}
