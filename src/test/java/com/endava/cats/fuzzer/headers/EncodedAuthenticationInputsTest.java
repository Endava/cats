package com.endava.cats.fuzzer.headers;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

@QuarkusTest
class EncodedAuthenticationInputsTest {
    @Test
    void shouldIgnoreUndefinedSchemesApiKeysAndBearerDeclarationsWithoutAJwtFormat() {
        var api = new OpenAPI().components(new Components()
                        .addSecuritySchemes("opaque", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer"))
                        .addSecuritySchemes("apiKey", new SecurityScheme().type(SecurityScheme.Type.APIKEY).name("X-Key")))
                .security(List.of(new SecurityRequirement().addList("undefined").addList("apiKey").addList("opaque")));
        var data = FuzzingData.builder().openApi(api).method(HttpMethod.GET)
                .pathItem(new PathItem().get(new Operation())).build();

        Assertions.assertThat(EncodedAuthenticationInputs.schemes(data, null, false)).isEmpty();
    }

    @Test
    void shouldRecognizeBasicAuthenticationFromTheOperationAndExplicitConfiguration() {
        var api = new OpenAPI().components(new Components()
                .addSecuritySchemes("basicAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic")));
        var operation = new Operation().security(List.of(new SecurityRequirement().addList("basicAuth")));
        var data = FuzzingData.builder().openApi(api).method(HttpMethod.GET).pathItem(new PathItem().get(operation)).build();

        Assertions.assertThat(EncodedAuthenticationInputs.schemes(data, "Basic dXNlcjpwYXNz", true))
                .containsExactly(EncodedAuthenticationInputs.Scheme.BASIC);
    }
}
