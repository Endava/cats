package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.models.Operation;
import io.swagger.models.Path;
import io.swagger.models.RefModel;
import io.swagger.models.Swagger;
import io.swagger.models.parameters.BodyParameter;
import io.swagger.models.parameters.Parameter;
import io.swagger.models.parameters.QueryParameter;
import io.swagger.models.parameters.RefParameter;
import io.swagger.models.properties.StringProperty;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@QuarkusTest
class Yaml12Swagger2ResolverTest {

    @TempDir
    File tempDir;

    @Test
    void shouldReturnNullForNullSwaggerAndHandleEmptyParametersAndPaths() {
        Assertions.assertThat(Yaml12Swagger2Resolver.resolve(null, List.of(), null)).isNull();

        Swagger empty = new Swagger();
        Assertions.assertThat(Yaml12Swagger2Resolver.resolve(empty, List.of(), null)).isSameAs(empty);
    }

    @Test
    void shouldResolveExternalRelativeParametersAndWholeFileModelsWithCaching() throws Exception {
        Files.writeString(tempDir.toPath().resolve("params.yaml"), """
                flagParam:
                  name: flag
                  in: query
                  type: string
                  enum:
                    - yes
                    - no
                """);
        Files.writeString(tempDir.toPath().resolve("item.yaml"), """
                type: object
                properties:
                  status:
                    type: string
                    enum:
                      - on
                      - off
                """);
        File rootSpec = new File(tempDir, "swagger.yaml");
        Files.writeString(rootSpec.toPath(), "swagger: '2.0'\n");

        Swagger swagger = new Swagger();
        Map<String, Parameter> globalParams = new HashMap<>();
        globalParams.put("flag", new RefParameter("./params.yaml#/flagParam"));
        globalParams.put("internal", new RefParameter("#/parameters/missing"));
        swagger.setParameters(globalParams);

        BodyParameter bodyA = new BodyParameter().name("bodyA").schema(new RefModel("./item.yaml"));
        BodyParameter bodyB = new BodyParameter().name("bodyB").schema(new RefModel("./item.yaml"));
        BodyParameter bodyMissing = new BodyParameter().name("missing").schema(new RefModel("./does-not-exist.yaml"));
        Path pathItem = new Path()
                .post(new Operation().parameter(bodyA).parameter(bodyB).parameter(bodyMissing));
        Map<String, Path> paths = new HashMap<>();
        paths.put("/items", pathItem);
        swagger.setPaths(paths);

        Swagger resolved = Yaml12Swagger2Resolver.resolve(swagger, List.of(), rootSpec.getAbsolutePath());

        Assertions.assertThat(resolved).isSameAs(swagger);
        Assertions.assertThat(resolved.getParameters().get("flag"))
                .isInstanceOfSatisfying(QueryParameter.class, qp -> {
                    Assertions.assertThat(qp.getName()).isEqualTo("flag");
                    Assertions.assertThat(qp.getEnum()).containsExactly("yes", "no");
                });
        Assertions.assertThat(resolved.getDefinitions()).hasSize(1);
        String resolvedRef = ((RefModel) bodyA.getSchema()).getSimpleRef();
        Assertions.assertThat(((RefModel) bodyB.getSchema()).getSimpleRef()).isEqualTo(resolvedRef);
        Assertions.assertThat(resolved.getDefinitions().get(resolvedRef).getProperties().get("status"))
                .isInstanceOfSatisfying(StringProperty.class, sp ->
                        Assertions.assertThat(sp.getEnum()).containsExactly("on", "off"));
    }

    @Test
    void shouldHandleRemoteLocationMissingExternalFileGracefully() {
        Swagger swagger = new Swagger();
        BodyParameter body = new BodyParameter().name("body").schema(new RefModel("missing.yaml"));
        swagger.setPaths(Map.of("/remote", new Path().post(new Operation().parameter(body))));

        Swagger resolved = Yaml12Swagger2Resolver.resolve(swagger, List.of(), "http://127.0.0.1:1/swagger.yaml");

        Assertions.assertThat(resolved).isSameAs(swagger);
    }
}
