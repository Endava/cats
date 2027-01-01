package com.endava.cats.openapi.stats;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.links.Link;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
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

        Assertions.assertThat(Map.<String, Object>copyOf(result.section().summary()))
                .containsEntry("polling", 1)
                .containsEntry("markedInternal", 1)
                .containsEntry("retryAfter429Or503", 1);
        Assertions.assertThat(result.monitoringPaths()).contains("/v1/healthz");
    }

    @Test
    void shouldDetectProtocolHeadersSseStatusLinksAndMonitoringProbes() {
        Operation createOrder = new Operation()
                .operationId("dupId")
                .parameters(List.of(
                        new Parameter().in("header").name("Idempotency-Key"),
                        new Parameter().in("header").name("If-Match"),
                        new Parameter().in("header").name("If-None-Match"),
                        new Parameter().in("header").name("traceparent")))
                .responses(new ApiResponses()
                        .addApiResponse("202", new ApiResponse()
                                .description("Accepted")
                                .headers(Map.of(
                                        "Operation-Location", new Header(),
                                        "X-Rate-Limit-Remaining", new Header(),
                                        "ETag", new Header(),
                                        "Deprecation", new Header(),
                                        "X-Request-Id", new Header()))
                                .links(Map.of("pollStatus", new Link().operationId("checkOrderStatus"))))
                        .addApiResponse("200", new ApiResponse()
                                .description("Stream")
                                .content(new Content().addMediaType("text/event-stream; charset=utf-8", new MediaType())))
                        .addApiResponse("503", new ApiResponse()
                                .description("Unavailable")
                                .headers(Map.of("Retry-After", new Header()))));

        Operation checkStatus = new Operation()
                .operationId("checkOrderStatus")
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        Operation dupOp = new Operation()
                .operationId("dupId")
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        Operation probeHead = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        Operation nonProbePrefix = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));

        OpenAPI api = new OpenAPI()
                .components(new Components())
                .paths(new Paths()
                        .addPathItem("/orders", new PathItem().post(createOrder))
                        .addPathItem("/orders/status", new PathItem().get(checkStatus))
                        .addPathItem("/custom/health", new PathItem().get(nonProbePrefix))
                        .addPathItem("/actuator/health", new PathItem().head(probeHead).post(dupOp)));

        StatsInventory inventory = new StatsInventory(new StatsSource(api, Optional.empty(), "3.0.3", 0));
        StatsOperational.Result result = StatsOperational.analyze(api, inventory);

        Assertions.assertThat(Map.<String, Object>copyOf(result.section().summary()))
                .containsEntry("idempotency", 1)
                .containsEntry("rateLimit", 1)
                .containsEntry("etag", 1)
                .containsEntry("ifMatch", 1)
                .containsEntry("ifNoneMatch", 1)
                .containsEntry("deprecationHeaders", 1)
                .containsEntry("traceContext", 1)
                .containsEntry("correlation", 1)
                .containsEntry("serverSentEvents", 1)
                .containsEntry("accepted202", 1)
                .containsEntry("retryAfter429Or503", 1)
                .containsEntry("polling", 1);
        Assertions.assertThat(result.headers().idempotency()).containsExactly("idempotency-key");
        Assertions.assertThat(result.headers().rateLimit()).containsExactly("x-rate-limit-remaining");
        Assertions.assertThat(result.headers().tracing()).containsExactlyInAnyOrder("traceparent", "x-request-id");
        Assertions.assertThat(result.monitoringPaths()).containsExactly("/actuator/health");
    }
}
