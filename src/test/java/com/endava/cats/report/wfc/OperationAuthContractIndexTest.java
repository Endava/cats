package com.endava.cats.report.wfc;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class OperationAuthContractIndexTest {

    @Test
    void shouldHandleNullOpenApiNullPathsAndIndexAuthContracts() {
        Assertions.assertThat(OperationAuthContractIndex.from(null)).isEmpty();
        Assertions.assertThat(OperationAuthContractIndex.from(new OpenAPI())).isEmpty();

        Operation protectedWith401 = new Operation()
                .responses(new ApiResponses().addApiResponse("401", new ApiResponse().description("Unauthorized")));
        Operation publicNoResponses = new Operation()
                .security(List.of(new SecurityRequirement()));

        Paths paths = new Paths();
        paths.put("/null-item", null);
        paths.addPathItem("/secure", new PathItem().get(protectedWith401).post(publicNoResponses));

        OpenAPI api = new OpenAPI()
                .components(new Components().addSecuritySchemes("bearer", new SecurityScheme().type(SecurityScheme.Type.HTTP)))
                .paths(paths);

        Map<String, OperationAuthContract> index = OperationAuthContractIndex.from(api);
        Assertions.assertThat(index).containsOnlyKeys("GET:/secure", "POST:/secure");
        Assertions.assertThat(index.get("GET:/secure").specHasSecuritySchemes()).isTrue();
        Assertions.assertThat(index.get("GET:/secure").declares401()).isTrue();
        Assertions.assertThat(index.get("GET:/secure").explicitlyPublic()).isFalse();
        Assertions.assertThat(index.get("POST:/secure").explicitlyPublic()).isTrue();
        Assertions.assertThat(index.get("POST:/secure").declares401()).isFalse();
    }
}
