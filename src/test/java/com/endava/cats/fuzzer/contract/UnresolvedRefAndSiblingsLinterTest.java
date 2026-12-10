package com.endava.cats.fuzzer.contract;

import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

@QuarkusTest
class UnresolvedRefAndSiblingsLinterTest {
    private TestCaseListener testCaseListener;
    private CatsGlobalContext globalContext;
    private UnresolvedRefAndSiblingsLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        globalContext = new CatsGlobalContext();
        linter = new UnresolvedRefAndSiblingsLinter(testCaseListener, globalContext);
    }

    @Test
    void shouldSkipWhenRawDocumentIsUnavailable() {
        FuzzingData data = FuzzingData.builder().build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("Raw OpenAPI document is not available"));
    }

    @Test
    void shouldReportInfoWhenAllRefsResolveAndNoOas30Siblings() {
        String yaml = """
                openapi: 3.0.3
                components:
                  schemas:
                    User:
                      type: object
                      properties:
                        name:
                          type: string
                    Wrapper:
                      allOf:
                        - $ref: '#/components/schemas/User'
                      description: Valid OAS 3.0 workaround
                    SampleHolder:
                      type: object
                      example:
                        $ref: '#/not/a/real/ref'
                        extra: ignored
                      default:
                        $ref: '#/also/ignored'
                    ExampleRefHolder:
                      type: object
                      properties:
                        $ref:
                          type: string
                paths:
                  /users:
                    get:
                      responses:
                        '200':
                          content:
                            application/json:
                              schema:
                                $ref: '#/components/schemas/User'
                              examples:
                                sample:
                                  value:
                                    $ref: '#/ignored/example/value'
                """;
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(yaml).orElseThrow());
        FuzzingData data = FuzzingData.builder().build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All $ref targets resolve cleanly and have no illegal sibling keywords"));
    }

    @Test
    void shouldAllowRefSiblingsInOpenApi31() {
        String yaml = """
                openapi: 3.1.0
                components:
                  schemas:
                    Target:
                      type: string
                    Alias:
                      $ref: '#/components/schemas/Target'
                      description: Legal sibling in OAS 3.1
                """;
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(yaml).orElseThrow());
        FuzzingData data = FuzzingData.builder().build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All $ref targets resolve cleanly and have no illegal sibling keywords"));
    }

    @Test
    void shouldReportErrorsForBrokenLocalExternalRefsAndOas30Siblings(@TempDir Path tempDir) throws IOException {
        Path root = tempDir.resolve("api.yaml");
        Path common = tempDir.resolve("common.yaml");
        Files.writeString(common, "ValidSchema:\n  type: string\n", StandardCharsets.UTF_8);
        Files.writeString(root, """
                openapi: 3.0.1
                components:
                  schemas:
                    WithSibling:
                      $ref: './common.yaml#/ValidSchema'
                      description: Ignored in OAS 3.0
                      nullable: true
                    MissingLocal:
                      $ref: '#/components/schemas/Ghost'
                    PropertyNamedDefault:
                      type: object
                      properties:
                        default:
                          $ref: '#/components/schemas/MissingFromDefaultProp'
                    MissingFile:
                      $ref: './does-not-exist.yaml#/Missing'
                    MissingExternalPointer:
                      $ref: './common.yaml#/NoSuchSchema'
                    RemoteRef:
                      $ref: 'https://example.com/schemas/external.json'
                """, StandardCharsets.UTF_8);

        RawOpenApiDocument rawDoc = RawOpenApiLoader.load(root.toString()).orElseThrow();
        globalContext.setRawOpenApiDocument(rawDoc);
        FuzzingData data = FuzzingData.builder().build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Broken $ref pointers or illegal OAS 3.0 $ref siblings found"),
                Mockito.argThat((String msg) -> msg.contains("ignored sibling keywords [description, nullable]")
                        && msg.contains("Unresolved $ref '#/components/schemas/Ghost'")
                        && msg.contains("Unresolved $ref '#/components/schemas/MissingFromDefaultProp'")
                        && msg.contains("target file not found")
                        && msg.contains("Unresolved $ref './common.yaml#/NoSuchSchema'")
                        && !msg.contains("https://example.com"))
        );
    }

    @Test
    void shouldHandleNullOrEmptyPointerInSampleCheckAndExposeMetadata() {
        Assertions.assertThat(RawOpenApiDocument.isInsideSampleValue(null)).isFalse();
        Assertions.assertThat(RawOpenApiDocument.isInsideSampleValue("")).isFalse();
        Assertions.assertThat(RawOpenApiDocument.isInsideSampleValue("/components/examples/Foo")).isFalse();
        Assertions.assertThat(RawOpenApiDocument.isInsideSampleValue("/components/schemas/A/properties/default")).isFalse();
        Assertions.assertThat(RawOpenApiDocument.isInsideSampleValue("/components/schemas/A/properties/example")).isFalse();
        Assertions.assertThat(RawOpenApiDocument.isInsideSampleValue("/components/schemas/A/example")).isTrue();
        Assertions.assertThat(RawOpenApiDocument.isInsideSampleValue("/components/schemas/A/default")).isTrue();
        Assertions.assertThat(RawOpenApiDocument.isInsideSampleValue("/components/examples/Foo/value")).isTrue();
        Assertions.assertThat(linter).hasToString("UnresolvedRefAndSiblingsLinter");
        Assertions.assertThat(linter.description()).contains("unresolved").contains("$ref");
    }
}
