package com.endava.cats.command.triage;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

@QuarkusTest
class ContractDriftDetectorTest {
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());

    @Test
    void shouldRenderValidOpenApiOverlay100ForObservedUndocumentedCodes() throws Exception {
        OpenAPI spec = new OpenAPI().paths(new Paths().addPathItem("/pets",
                new PathItem().get(new Operation().responses(
                        new ApiResponses().addApiResponse("200", new ApiResponse().description("OK"))))));

        ContractDriftDetector detector = new ContractDriftDetector(spec);
        detector.observe(testCase("/pets", "GET", 404, "Undocumented response code"));
        detector.observe(testCase("/pets", "GET", 422, "Undocumented response code"));
        detector.observe(testCase("/pets", "GET", 200, "All good"));
        detector.observe(testCase("/pets", "GET", 500, "Server crash"));

        String rendered = detector.renderPatch();
        Assertions.assertThat(rendered).contains("overlay: \"1.0.0\"", "version: \"1.0.0\"");
        JsonNode root = YAML_MAPPER.readTree(rendered);

        Assertions.assertThat(root.get("overlay").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("info").get("title").asText()).isEqualTo("CATS contract drift overlay");
        Assertions.assertThat(root.get("info").get("version").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("actions")).hasSize(1);

        JsonNode action = root.get("actions").get(0);
        Assertions.assertThat(action.get("target").asText()).isEqualTo("$.paths['/pets'].get.responses");
        Assertions.assertThat(action.get("description").asText()).isEqualTo("Document observed status codes for GET /pets");
        Assertions.assertThat(action.get("update").get("404").get("description").asText()).isEqualTo("Not Found");
        Assertions.assertThat(action.get("update").get("422").get("description").asText()).isEqualTo("Unprocessable Entity");
        Assertions.assertThat(action.get("update").has("200")).isFalse();
        Assertions.assertThat(action.get("update").has("500")).isFalse();
    }

    @Test
    void shouldRenderValidEmptyOpenApiOverlay100WhenNoDriftDetected() throws Exception {
        ContractDriftDetector detector = new ContractDriftDetector(null);

        String rendered = detector.renderPatch();
        Assertions.assertThat(rendered).contains("# No undocumented status codes detected");

        JsonNode root = YAML_MAPPER.readTree(rendered);
        Assertions.assertThat(root.get("overlay").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("info").get("title").asText()).isEqualTo("CATS contract drift overlay");
        Assertions.assertThat(root.get("info").get("version").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("actions").isArray()).isTrue();
        Assertions.assertThat(root.get("actions")).isEmpty();
    }

    @Test
    void shouldEscapeSingleQuotesBackslashesAndNewlinesInJsonPathTarget() throws Exception {
        ContractDriftDetector detector = new ContractDriftDetector(null);
        detector.observe(testCase("/o'hara\\v1/\"items\"\r\n/{id}", "POST", 409, "Undocumented response code"));

        String rendered = detector.renderPatch();
        JsonNode root = YAML_MAPPER.readTree(rendered);

        Assertions.assertThat(root.get("overlay").asText()).isEqualTo("1.0.0");
        Assertions.assertThat(root.get("actions")).hasSize(1);
        JsonNode action = root.get("actions").get(0);
        Assertions.assertThat(action.get("target").asText())
                .isEqualTo("$.paths['/o\\'hara\\\\v1/\"items\"\\r\\n/{id}'].post.responses");
        Assertions.assertThat(action.get("update").get("409").get("description").asText()).isEqualTo("Conflict");
    }

    private static TriageTestCase testCase(String path, String method, int status, String reason) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 1");
        tc.setContractPath(path);
        tc.setPath(path);
        tc.setResult("warn");
        tc.setResultReason(reason);
        tc.setRequest(CatsRequest.builder().httpMethod(method).url("http://localhost:8080" + path).build());
        tc.setResponse(CatsResponse.builder().responseCode(status).body("{}").build());
        return new TriageTestCase(1, tc);
    }
}
