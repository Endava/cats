package com.endava.cats.openapi.stats;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.links.Link;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

@QuarkusTest
class StatsOperationalTest {

    @Test
    void shouldDetectLongRunningExtensionsOperationRefPollingLinksAndRetryAfter() {
        Operation startJob = new Operation()
                .operationId("startJob")
                .responses(new ApiResponses()
                        .addApiResponse("202", new ApiResponse()
                                .description("Accepted")
                                .links(Map.of(
                                        "byPointer", new Link().operationRef("#/paths/~1jobs~1{id}/get"),
                                        "external", new Link().operationRef("https://example.com/jobs"),
                                        "invalidUri", new Link().operationRef("#/bad uri"),
                                        "nonGet", new Link().operationId("deleteJob"))))
                        .addApiResponse("429", new ApiResponse()
                                .description("Too Many")
                                .headers(Map.of("Retry-After", new Header()))));
        startJob.addExtension("x-ms-long-running-operation", true);
        startJob.addExtension("x-internal", true);

        Operation getJob = new Operation().operationId("getJob")
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        Operation deleteJob = new Operation().operationId("deleteJob")
                .responses(new ApiResponses().addApiResponse("204", new ApiResponse().description("No Content")));
        Operation health = new Operation().operationId("health")
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));

        OpenAPI api = new OpenAPI()
                .components(new Components())
                .paths(new Paths()
                        .addPathItem("/jobs", new PathItem().post(startJob))
                        .addPathItem("/jobs/{id}", new PathItem().get(getJob).delete(deleteJob))
                        .addPathItem("/v1/healthz", new PathItem().get(health)));

        StatsInventory inventory = new StatsInventory(new StatsSource(api, Optional.empty(), "3.0.3", 0));
        StatsOperational.Result result = StatsOperational.analyze(api, inventory);

        Assertions.assertThat(result.section().summary().get("polling")).isEqualTo(1);
        Assertions.assertThat(result.section().summary().get("markedInternal")).isEqualTo(1);
        Assertions.assertThat(result.section().summary().get("retryAfter429Or503")).isEqualTo(1);
        Assertions.assertThat(result.monitoringPaths()).contains("/v1/healthz");
    }
}
