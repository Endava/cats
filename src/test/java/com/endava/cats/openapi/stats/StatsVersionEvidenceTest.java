package com.endava.cats.openapi.stats;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.servers.Server;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@QuarkusTest
class StatsVersionEvidenceTest {

    @Test
    void shouldCollectAndExtractAllVersionEvidenceSources() {
        OpenAPI api = new OpenAPI().components(new Components());
        api.setServers(List.of(
                new Server().url("https://api.example.com/v2/base"),
                new Server().url("https://api.example.com"),
                new Server().url("/version3.1/internal")));

        Operation op = new Operation()
                .parameters(List.of(
                        new Parameter().in("header").name("X-API-Version"),
                        new Parameter().in("header").name("X-Other"),
                        new Parameter().in("query").name("api_version")))
                .requestBody(new RequestBody().content(new Content()
                        .addMediaType("application/vnd.acme.v4+json", new MediaType())
                        .addMediaType("application/json; version=5.0", new MediaType())
                        .addMediaType("application/vnd.bad.v1.+json", new MediaType())
                        .addMediaType("application/vnd.bad.v1..2+json", new MediaType())))
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().content(new Content()
                        .addMediaType("application/vnd.acme.v6+json; v=v6", new MediaType())
                        .addMediaType("application/json", new MediaType()))));

        api.setPaths(new Paths().addPathItem("/v1/orders", new PathItem().post(op)));

        StatsInventory inventory = new StatsInventory(new StatsSource(api, Optional.empty(), "3.0.3", 0));
        Map<String, Set<String>> evidence = StatsVersionEvidence.collect(inventory);

        Assertions.assertThat(evidence.get("pathSegments")).containsExactly("v1");
        Assertions.assertThat(evidence.get("serverSegments")).containsExactly("v2", "version3.1");
        Assertions.assertThat(evidence.get("headerNames")).containsExactly("x-api-version");
        Assertions.assertThat(evidence.get("queryNames")).containsExactly("api_version");
        Assertions.assertThat(evidence.get("mediaTypes"))
                .contains("application/vnd.acme.v4+json", "application/json; version=5.0", "application/vnd.acme.v6+json; v=v6")
                .doesNotContain("application/vnd.bad.v1.+json", "application/vnd.bad.v1..2+json", "application/json");

        Set<String> labels = StatsVersionEvidence.labels(inventory);
        Assertions.assertThat(labels).contains("v1", "v2", "version3.1", "v4", "5.0", "v6", "x-api-version", "api_version");
        Assertions.assertThat(StatsVersionEvidence.isVersionSegment("v1.2.3")).isTrue();
        Assertions.assertThat(StatsVersionEvidence.isVersionSegment("orders")).isFalse();
    }
}
