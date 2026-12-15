package com.endava.cats.fuzzer.rules;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleTarget;
import com.endava.cats.fuzzer.rules.OpenApiNodeProjector.ProjectedNode;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.servers.ServerVariable;
import io.swagger.v3.oas.models.servers.ServerVariables;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class OpenApiNodeProjectorTest {

    @Test
    void shouldProjectAllSevenOpenApiTargetsWithExtensionsAndContractContext() {
        Info info = new Info().title("Orders API").version("1.0.0")
                .contact(new Contact().email("team@acme.com"));
        info.setExtensions(Map.of("x-audience", "public", "x-api-id", "orders-v1"));

        Schema<?> orderSchema = new Schema<>().type("object")
                .required(List.of("orderId"))
                .additionalProperties(false)
                .addProperty("orderId", new Schema<>().type("string").format("uuid").maxLength(36))
                .addProperty("note", new Schema<>().type("string"));

        Operation deleteOp = new Operation()
                .operationId("deleteOrder")
                .addParametersItem(new Parameter().name("X-Tenant-Id").in("header").required(true)
                        .schema(new Schema<>().type("string")))
                .responses(new ApiResponses().addApiResponse("204", new ApiResponse().description("deleted")
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/Order"))))));

        OpenAPI api = new OpenAPI()
                .info(info)
                .addServersItem(new Server().url("https://api.acme.com/orders/v1"))
                .addSecurityItem(new SecurityRequirement().addList("oauth", List.of("orders:write")))
                .components(new Components()
                        .addSecuritySchemes("oauth", new SecurityScheme().type(SecurityScheme.Type.OAUTH2))
                        .addSchemas("Order", orderSchema))
                .paths(new Paths().addPathItem("/orders/{id}", new PathItem().delete(deleteOp)));

        LoadedContract contract = new LoadedContract("orders", Path.of("orders.yaml"), api, "3.0.3");

        List<ProjectedNode> contractNodes = OpenApiNodeProjector.project(contract, RuleTarget.CONTRACT);
        Assertions.assertThat(contractNodes).hasSize(1);
        Assertions.assertThat(contractNodes.getFirst().data().get("x-audience").getAsString()).isEqualTo("public");
        Assertions.assertThat(contractNodes.getFirst().data().getAsJsonObject("contact").get("email").getAsString())
                .isEqualTo("team@acme.com");

        List<ProjectedNode> servers = OpenApiNodeProjector.project(contract, RuleTarget.SERVER);
        Assertions.assertThat(servers).hasSize(1);
        Assertions.assertThat(servers.getFirst().data().get("host").getAsString()).isEqualTo("api.acme.com");
        Assertions.assertThat(servers.getFirst().data().get("basePath").getAsString()).isEqualTo("/orders/v1");

        List<ProjectedNode> ops = OpenApiNodeProjector.project(contract, RuleTarget.OPERATION);
        Assertions.assertThat(ops).hasSize(1);
        Assertions.assertThat(ops.getFirst().data().get("method").getAsString()).isEqualTo("DELETE");
        Assertions.assertThat(ops.getFirst().data().getAsJsonArray("security")).hasSize(1);
        Assertions.assertThat(ops.getFirst().data().getAsJsonArray("responseCodes").get(0).getAsString()).isEqualTo("204");

        List<ProjectedNode> params = OpenApiNodeProjector.project(contract, RuleTarget.PARAMETER);
        Assertions.assertThat(params).hasSize(1);
        Assertions.assertThat(params.getFirst().data().get("name").getAsString()).isEqualTo("X-Tenant-Id");
        Assertions.assertThat(params.getFirst().data().get("in").getAsString()).isEqualTo("header");

        List<ProjectedNode> responses = OpenApiNodeProjector.project(contract, RuleTarget.RESPONSE);
        Assertions.assertThat(responses).hasSize(1);
        Assertions.assertThat(responses.getFirst().data().get("schemaName").getAsString()).isEqualTo("Order");

        List<ProjectedNode> schemas = OpenApiNodeProjector.project(contract, RuleTarget.SCHEMA);
        Assertions.assertThat(schemas).hasSize(1);
        Assertions.assertThat(schemas.getFirst().data().get("additionalProperties").getAsString()).isEqualTo("false");

        List<ProjectedNode> properties = OpenApiNodeProjector.project(contract, RuleTarget.PROPERTY);
        Assertions.assertThat(properties)
                .hasSize(2)
                .anyMatch(p -> "orderId".equals(p.data().get("name").getAsString()) && p.data().get("hasMaxLength").getAsBoolean());
    }

    @Test
    void shouldHandleNullEmptyRelativeUnparseableServersAllOfRequestBodyAndOas31Types() {
        Assertions.assertThat(OpenApiNodeProjector.project(null, RuleTarget.CONTRACT)).isEmpty();
        LoadedContract emptyContract = new LoadedContract("empty", Path.of("empty.yaml"), new OpenAPI(), "3.1.0");
        Assertions.assertThat(OpenApiNodeProjector.project(emptyContract, RuleTarget.SERVER)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(emptyContract, RuleTarget.OPERATION)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(emptyContract, RuleTarget.PARAMETER)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(emptyContract, RuleTarget.RESPONSE)).isEmpty();

        Schema<?> oas31Prop = new Schema<>().types(Set.of("string", "null"))
                .minLength(1).pattern("^[a-z]+$")._enum(List.of("active", "inactive"));
        Schema<?> boundedNum = new Schema<>().type("integer").minimum(BigDecimal.ONE).maximum(BigDecimal.TEN);
        Schema<?> itemSchema = new Schema<>().type("object")
                .addProperty("state", oas31Prop)
                .addProperty("qty", boundedNum);

        Operation postOp = new Operation()
                .security(List.of(new SecurityRequirement()))
                .requestBody(new RequestBody().content(new Content()
                        .addMediaType("application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/Item")))))
                .responses(new ApiResponses().addApiResponse("201", new ApiResponse().description("created")));

        OpenAPI api = new OpenAPI()
                .info(new Info().title("Demo").version("1.0").license(new License().name("Apache-2.0").url("https://apache.org")))
                .addServersItem(new Server().url("/api/v1"))
                .addServersItem(new Server().url("http://[invalid-host"))
                .components(new Components().addSchemas("Item", itemSchema))
                .paths(new Paths().addPathItem("/items", new PathItem().post(postOp)));

        LoadedContract c = new LoadedContract("demo", Path.of("demo.yaml"), api, "3.1.0");

        List<ProjectedNode> contractNodes = OpenApiNodeProjector.project(c, RuleTarget.CONTRACT);
        Assertions.assertThat(contractNodes.getFirst().data().getAsJsonObject("license").get("name").getAsString())
                .isEqualTo("Apache-2.0");

        List<ProjectedNode> servers = OpenApiNodeProjector.project(c, RuleTarget.SERVER);
        Assertions.assertThat(servers).hasSize(2);
        Assertions.assertThat(servers.get(0).data().get("scheme").getAsString()).isEqualTo("relative");
        Assertions.assertThat(servers.get(1).data().get("scheme").getAsString()).isEqualTo("unparseable");

        List<ProjectedNode> ops = OpenApiNodeProjector.project(c, RuleTarget.OPERATION);
        Assertions.assertThat(ops.getFirst().data().getAsJsonArray("security")).isEmpty();
        Assertions.assertThat(ops.getFirst().data().getAsJsonArray("requestMediaTypes").get(0).getAsString())
                .isEqualTo("application/json");

        List<ProjectedNode> props = OpenApiNodeProjector.project(c, RuleTarget.PROPERTY);
        Assertions.assertThat(props).anyMatch(p -> "state".equals(p.data().get("name").getAsString())
                && p.data().get("nullable").getAsBoolean()
                && p.data().get("hasBounds").getAsBoolean());
    }

    @Test
    void shouldHandleNullInputsAndSparseOpenApiStructures() {
        Assertions.assertThat(OpenApiNodeProjector.project(null, RuleTarget.CONTRACT)).isEmpty();
        LoadedContract nullApi = new LoadedContract("empty", Path.of("empty.yaml"), null, "3.0.3");
        Assertions.assertThat(OpenApiNodeProjector.project(nullApi, RuleTarget.CONTRACT)).isEmpty();
        LoadedContract bare = new LoadedContract("bare", Path.of("bare.yaml"), new OpenAPI(), "3.0.3");
        Assertions.assertThat(OpenApiNodeProjector.project(bare, null)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(bare, RuleTarget.SERVER)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(bare, RuleTarget.OPERATION)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(bare, RuleTarget.PARAMETER)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(bare, RuleTarget.RESPONSE)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(bare, RuleTarget.SCHEMA)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(bare, RuleTarget.PROPERTY)).isEmpty();
        Assertions.assertThat(OpenApiNodeProjector.project(bare, RuleTarget.CONTRACT)).hasSize(1);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void shouldProjectRichParameterExamplesResponseHeadersServerVariablesAndSchemaEdgeCases() {
        Server varServer = new Server().url("https://{env}.acme.com/v1")
                .variables(new ServerVariables().addServerVariable("env", new ServerVariable()._default("prod")));
        Map<String, Object> serverExt = new HashMap<>();
        serverExt.put("x-tier", "edge");
        serverExt.put("x-null", null);
        varServer.setExtensions(serverExt);
        List<Server> servers = new ArrayList<>();
        servers.add(null);
        servers.add(new Server().url("   "));
        servers.add(varServer);

        Parameter paramWithExamples = new Parameter().name("q").in("query")
                .examples(Map.of("ex1", new Example().value("abc")));
        Parameter paramWithSchemaExample = new Parameter().name("limit").in("query")
                .schema(new Schema<>().type("integer").example(10));
        Schema<String> oas31SchemaExamples = new Schema<>();
        oas31SchemaExamples.setType("string");
        oas31SchemaExamples.setExamples(List.of("USD"));
        Parameter paramWithSchemaExamplesList = new Parameter().name("currency").in("query")
                .schema(oas31SchemaExamples);
        Parameter paramWithNoSchema = new Parameter().name("raw");

        Schema<?> inlineRespSchema = new Schema<>().type("object").addProperty("id", new Schema<>().type("string"));
        ApiResponse resp200 = new ApiResponse().description("ok")
                .headers(Map.of("X-Rate-Limit", new Header()))
                .content(new Content().addMediaType("application/json", new MediaType().schema(inlineRespSchema))
                        .addMediaType("text/plain", null));
        Operation op = new Operation().operationId("search")
                .parameters(List.of(paramWithExamples, paramWithSchemaExample, paramWithSchemaExamplesList, paramWithNoSchema))
                .requestBody(new RequestBody())
                .responses(new ApiResponses().addApiResponse("200", resp200).addApiResponse("204", null));

        Schema<?> oas30Prop = new Schema<>().type("number").format("double").nullable(true)
                .exclusiveMinimumValue(BigDecimal.ONE).exclusiveMaximumValue(BigDecimal.TEN);
        List<Object> enumWithNull = new ArrayList<>();
        enumWithNull.add("A");
        enumWithNull.add(null);
        Schema<?> enumProp = new Schema<>().type("string")._enum(enumWithNull).pattern("^[A-Z]+$");
        Schema<?> composite = new Schema<>().type("object")
                .allOf(List.of(new Schema<>().$ref("#/components/schemas/Missing")))
                .oneOf(List.of(new Schema<>().type("string")))
                .anyOf(List.of(new Schema<>().type("integer")))
                .additionalProperties(true);
        Map<String, Schema> props = new HashMap<>();
        props.put("score", oas30Prop);
        props.put("code", enumProp);
        props.put("nullProp", null);
        composite.setProperties(props);

        OpenAPI api = new OpenAPI()
                .info(new Info().title("Rich").version("2.0"))
                .servers(servers)
                .components(new Components()
                        .addSchemas("Composite", composite)
                        .addSchemas("body_1", new Schema<>().type("object"))
                        .addSchemas("NullSchema", null))
                .paths(new Paths()
                        .addPathItem("/search", new PathItem().get(op))
                        .addPathItem("/nullItem", null));

        LoadedContract c = new LoadedContract("rich", Path.of("rich.yaml"), api, "3.0.3");

        Assertions.assertThat(OpenApiNodeProjector.project(c, RuleTarget.SERVER))
                .hasSize(2)
                .anyMatch(n -> n.data().get("hasVariables").getAsBoolean()
                        && n.data().has("x-tier")
                        && "edge".equals(n.data().get("x-tier").getAsString()));
        Assertions.assertThat(OpenApiNodeProjector.project(c, RuleTarget.PARAMETER))
                .hasSize(4)
                .filteredOn(n -> n.data().get("hasExample").getAsBoolean())
                .hasSize(3);
        Assertions.assertThat(OpenApiNodeProjector.project(c, RuleTarget.RESPONSE))
                .hasSize(1)
                .first()
                .satisfies(n -> {
                    Assertions.assertThat(n.data().get("hasBody").getAsBoolean()).isTrue();
                    Assertions.assertThat(n.data().getAsJsonArray("headers")).hasSize(1);
                });
        Assertions.assertThat(OpenApiNodeProjector.project(c, RuleTarget.SCHEMA))
                .hasSize(1)
                .anyMatch(n -> "Composite".equals(n.data().get("name").getAsString())
                        && n.data().get("hasOneOf").getAsBoolean()
                        && n.data().get("hasAnyOf").getAsBoolean()
                        && n.data().get("hasAllOf").getAsBoolean());
        Assertions.assertThat(OpenApiNodeProjector.project(c, RuleTarget.PROPERTY))
                .hasSize(3)
                .anyMatch(n -> "score".equals(n.data().get("name").getAsString())
                        && n.data().get("nullable").getAsBoolean()
                        && n.data().get("hasBounds").getAsBoolean());
    }
}
