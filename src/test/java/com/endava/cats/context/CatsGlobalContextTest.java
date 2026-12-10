package com.endava.cats.context;

import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

@QuarkusTest
class CatsGlobalContextTest {

    @Test
    void shouldReturnFuzzersConfigurationProperty() {
        CatsGlobalContext context = new CatsGlobalContext();
        context.getFuzzersConfiguration().setProperty("MultipartOversizedFile.sizeBytes", "2048");

        Assertions.assertThat(context.getFuzzersConfigurationProperty("MultipartOversizedFile.sizeBytes")).isEqualTo("2048");
        Assertions.assertThat(context.getFuzzersConfigurationProperty("Missing")).isNull();
    }

    @Test
    void shouldAddExample() {
        CatsGlobalContext context = new CatsGlobalContext();
        context.addGeneratedExample("/test", List.of("example"));

        Assertions.assertThat(context.getGeneratedExamplesCache().get("/test")).containsExactly("example");
    }

    @Test
    void shouldResolveParametersReferences() {
        CatsGlobalContext context = new CatsGlobalContext();
        OpenAPI openAPI = Mockito.mock(OpenAPI.class);
        Components components = Mockito.mock(Components.class);
        Mockito.when(openAPI.getComponents()).thenReturn(components);
        Map<String, Parameter> parameterMap = Map.of("Example", new Parameter());
        Mockito.when(components.getParameters()).thenReturn(parameterMap);
        context.init(openAPI, List.of(), new Properties(), new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        String reference = "#/components/parameters/Example";
        Object resolvedObject = context.getObjectFromPathsReference(reference);

        Assertions.assertThat(resolvedObject).isNotNull();

        String otherReference = "#/components/parameters/OtherExample";
        Object otherResolvedObject = context.getObjectFromPathsReference(otherReference);
        Assertions.assertThat(otherResolvedObject).isNull();
    }

    @Test
    void shouldResolveHeadersReferences() {
        CatsGlobalContext context = new CatsGlobalContext();
        OpenAPI openAPI = Mockito.mock(OpenAPI.class);
        Components components = Mockito.mock(Components.class);
        Mockito.when(openAPI.getComponents()).thenReturn(components);
        Map<String, Header> headerMap = Map.of("Example", new Header());
        Mockito.when(components.getHeaders()).thenReturn(headerMap);
        context.init(openAPI, List.of(), new Properties(), new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        String reference = "#/components/headers/Example";
        Object resolvedObject = context.getObjectFromPathsReference(reference);

        Assertions.assertThat(resolvedObject).isNotNull();

        String otherReference = "#/components/headers/OtherExample";
        Object otherResolvedObject = context.getObjectFromPathsReference(otherReference);
        Assertions.assertThat(otherResolvedObject).isNull();
    }

    @Test
    void shouldResolveResponsesReferences() {
        CatsGlobalContext context = new CatsGlobalContext();
        OpenAPI openAPI = Mockito.mock(OpenAPI.class);
        Components components = Mockito.mock(Components.class);
        Mockito.when(openAPI.getComponents()).thenReturn(components);
        ApiResponse notFound = new ApiResponse();
        Mockito.when(components.getResponses()).thenReturn(Map.of("NotFound", notFound));
        context.init(openAPI, List.of(), new Properties(), new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        Object resolvedObject = context.getApiResponseFromReference("#/components/responses/NotFound");
        Assertions.assertThat(resolvedObject).isSameAs(notFound);

        Object otherResolvedObject = context.getApiResponseFromReference("#/components/responses/Missing");
        Assertions.assertThat(otherResolvedObject).isNull();
    }

    @Test
    void shouldReturnNullWhenAllOfReferenceResolvesToMissingOriginalSchema() {
        CatsGlobalContext context = new CatsGlobalContext();
        OpenAPI openAPI = new OpenAPI();
        Schema<?> plainSchema = new Schema<>().type("object");
        openAPI.components(new Components().schemas(Map.of("Plain", plainSchema)));
        context.init(openAPI, List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "2", "3", List.of(), 4, 4, 5, 6), Set.of(), Set.of());

        Object resolved = context.getObjectFromPathsReference("#/components/schemas/Plain/allOf/0");
        Assertions.assertThat(resolved).isNull();

        openAPI.getComponents().responses(Map.of("ErrResp", new io.swagger.v3.oas.models.responses.ApiResponse().description("err")));
        Assertions.assertThat(context.getSchemaFromReference("#/components/responses/ErrResp")).isNull();
    }

    @Test
    void shouldLazyLoadAndCacheRawOpenApiDocument(@TempDir Path tempDir) throws IOException {
        Path spec = tempDir.resolve("spec.yaml");
        Files.writeString(spec, "openapi: 3.0.1\npaths: {}\n", StandardCharsets.UTF_8);

        CatsGlobalContext context = new CatsGlobalContext();
        context.init(new OpenAPI(), List.of("application/json"), new Properties(),
                new CatsConfiguration("1", spec.toString(), "http://localhost", List.of(), 1, 1, 0, 0), Set.of(), Set.of());

        RawOpenApiDocument first = context.getRawOpenApiDocument().orElseThrow();
        RawOpenApiDocument second = context.getRawOpenApiDocument().orElseThrow();

        Assertions.assertThat(first).isSameAs(second);
        Assertions.assertThat(first.isOpenApi30()).isTrue();

        RawOpenApiDocument injected = RawOpenApiLoader.loadFromContent("openapi: 3.1.0\npaths: {}\n").orElseThrow();
        context.setRawOpenApiDocument(injected);
        Assertions.assertThat(context.getRawOpenApiDocument()).containsSame(injected);

        context.init(new OpenAPI(), List.of("application/json"), new Properties(),
                new CatsConfiguration("1", "https://example.com/api.yaml", "http://localhost", List.of(), 1, 1, 0, 0), Set.of(), Set.of());
        Assertions.assertThat(context.getRawOpenApiDocument()).isEmpty();
    }
}
