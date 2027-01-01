package com.endava.cats.report.wfc;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Map;

@QuarkusTest
class PathAllowContractIndexTest {

    @Test
    void shouldHandleNullEmptyPathsAndMergeOverlappingTemplateMethods() {
        Assertions.assertThat(PathAllowContractIndex.from(null)).isEmpty();
        Assertions.assertThat(PathAllowContractIndex.from(new OpenAPI())).isEmpty();
        Assertions.assertThat(PathAllowContractIndex.from(new OpenAPI().paths(new Paths()))).isEmpty();

        Paths paths = new Paths();
        paths.put("   ", new PathItem().get(new Operation()));
        paths.put("/null-item", null);
        paths.addPathItem("/items/{id}/", new PathItem().get(new Operation()).delete(new Operation()));
        paths.addPathItem("/items/active", new PathItem().post(new Operation()));
        paths.addPathItem("/items/{id}/details", new PathItem().put(new Operation()));
        paths.addPathItem("/", new PathItem().get(new Operation()));

        Map<String, PathAllowContract> index = PathAllowContractIndex.from(new OpenAPI().paths(paths));
        Assertions.assertThat(index).containsKeys("/items/{id}/", "/items/active", "/items/{id}/details", "/");

        PathAllowContract concreteActive = index.get("/items/active");
        Assertions.assertThat(concreteActive.requiredMethods()).containsExactly("POST");
        Assertions.assertThat(concreteActive.permittedMethods()).containsExactlyInAnyOrder("POST", "GET", "DELETE");

        PathAllowContract templateItem = index.get("/items/{id}/");
        Assertions.assertThat(templateItem.requiredMethods()).containsExactlyInAnyOrder("GET", "DELETE");
        Assertions.assertThat(templateItem.permittedMethods()).containsExactlyInAnyOrder("GET", "DELETE");
    }
}
