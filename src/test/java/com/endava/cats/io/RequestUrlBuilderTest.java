package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.QueryParameterSerialization;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

@QuarkusTest
class RequestUrlBuilderTest {
    private ApiArguments apiArguments;
    private AuthArguments authArguments;
    private FilesArguments filesArguments;
    private RequestUrlBuilder urlBuilder;

    @BeforeEach
    void setup() {
        apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "server", "http://localhost:8080/api");
        authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "filterArguments", new FilterArguments());
        filesArguments = new FilesArguments();
        urlBuilder = new RequestUrlBuilder(apiArguments, authArguments, filesArguments, new ReportingArguments());
    }

    @Test
    void shouldBuildGetUrlWithPathParamsAndSerializedQueryParameters() {
        ServiceData data = ServiceData.builder()
                .relativePath("/pets/{id}")
                .contractPath("/pets/{id}")
                .httpMethod(HttpMethod.GET)
                .queryParams(Set.of("tags", "filter"))
                .queryParameterSerializations(Map.of(
                        "tags", new QueryParameterSerialization("pipeDelimited", false),
                        "filter", new QueryParameterSerialization("deepObject", true)))
                .build();

        String url = urlBuilder.constructUrl(data,
                "{\"id\":\"a/b\",\"tags\":[\"cat\",\"dog\"],\"filter\":{\"age\":\"3\"}}",
                null, UnaryOperator.identity());

        Assertions.assertThat(url)
                .startsWith("http://localhost:8080/api/pets/a%2Fb?")
                .contains("tags=cat%7Cdog")
                .contains("filter%5Bage%5D=3");
    }

    @Test
    void shouldResolveRawRequestTargetWithServerBasePathAndConstructedQuery() {
        ServiceData data = ServiceData.builder()
                .relativePath("/users/{id}")
                .contractPath("/users/{id}")
                .rawRequestTarget("/../admin/users/{id}")
                .httpMethod(HttpMethod.GET)
                .build();

        String rawTarget = urlBuilder.resolveRawRequestTarget(data, "{\"id\":\"42\",\"role\":\"a\"}",
                "{\"id\":\"42\"}", "http://localhost:8080/api/users/42?role=a");

        Assertions.assertThat(rawTarget).isEqualTo("/api/../admin/users/42?role=a");
        Assertions.assertThat(RequestUrlBuilder.extractServerBasePath("http://localhost:8080/api/")).isEqualTo("/api");
        Assertions.assertThat(RequestUrlBuilder.extractServerBasePath("http://localhost:8080")).isEmpty();
    }

    @Test
    void shouldBypassUrlParamReplacementWhenDisabledAndApplyAuthQueryApplier() {
        ServiceData data = ServiceData.builder()
                .relativePath("/items/{id}")
                .contractPath("/items/{id}")
                .httpMethod(HttpMethod.GET)
                .replaceUrlParams(false)
                .build();

        String url = urlBuilder.constructUrl(data, "{\"id\":\"7\"}", null, u -> u + "?token=abc");

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/items/7?token=abc");
    }
}
