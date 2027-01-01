package com.endava.cats.pool;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

@QuarkusTest
class ResourceHeaderEnricherTest {
    private RuntimeResourcePool pool;

    @BeforeEach
    void setup() throws Exception {
        ProcessingArguments processingArguments = new ProcessingArguments();
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.loadRefData();
        filesArguments.loadQueryParams();
        filesArguments.loadURLParams();
        filesArguments.loadHeaders();
        pool = new RuntimeResourcePool(processingArguments, filesArguments);
    }

    @Test
    void shouldEnrichCorrelatableHeadersRespectFormatAndPreserveFuzzing() {
        ServiceData createUser = ServiceData.builder()
                .relativePath("/users")
                .httpMethod(HttpMethod.POST)
                .payload("{\"name\":\"Alice\"}")
                .build();
        CatsRequest request = CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost/users")
                .payload("{\"name\":\"Alice\"}")
                .build();
        CatsResponse created = CatsResponse.builder()
                .responseCode(201)
                .body("{\"id\":\"550e8400-e29b-41d4-a716-446655440000\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"v1\"")))
                .build();
        pool.observe(createUser, request, created);

        ServiceData validUuidHeader = ServiceData.builder()
                .relativePath("/orders")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of(
                        CatsHeader.builder().name("X-User-Id").value("placeholder").format("uuid").build(),
                        CatsHeader.builder().name("Accept").value("application/json").build()))
                .build();
        RuntimeResourcePool.ResolvedHeaders resolved = pool.enrichHeaders(validUuidHeader, List.of(
                new KeyValuePair<>("X-User-Id", "placeholder"),
                new KeyValuePair<>("Accept", "application/json")), null);

        Assertions.assertThat(resolved.headers())
                .containsExactly(
                        new KeyValuePair<>("X-User-Id", "550e8400-e29b-41d4-a716-446655440000"),
                        new KeyValuePair<>("Accept", "application/json"));
        Assertions.assertThat(resolved.correlations())
                .hasSize(1)
                .first()
                .satisfies(c -> {
                    Assertions.assertThat(c.getTarget()).isEqualTo(RequestTarget.header("X-User-Id"));
                    Assertions.assertThat(c.getValue()).isEqualTo("550e8400-e29b-41d4-a716-446655440000");
                });

        RuntimeResourcePool.ResolvedHeaders unchanged = pool.enrichHeaders(validUuidHeader, List.of(
                new KeyValuePair<>("X-User-Id", "550e8400-e29b-41d4-a716-446655440000")), null);
        Assertions.assertThat(unchanged.correlations()).isEmpty();

        ServiceData mismatchedFormat = ServiceData.builder()
                .relativePath("/orders")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of(CatsHeader.builder().name("X-User-Id").value("123").format("int32").build()))
                .build();
        RuntimeResourcePool.ResolvedHeaders rejected = pool.enrichHeaders(mismatchedFormat, List.of(
                new KeyValuePair<>("X-User-Id", "123")), null);
        Assertions.assertThat(rejected.headers()).containsExactly(new KeyValuePair<>("X-User-Id", "123"));
        Assertions.assertThat(rejected.correlations()).isEmpty();

        ServiceData fuzzedHeader = ServiceData.builder()
                .relativePath("/orders")
                .httpMethod(HttpMethod.GET)
                .mutationTargets(List.of(RequestTarget.header("X-User-Id")))
                .headers(null)
                .build();
        RuntimeResourcePool.ResolvedHeaders merged = pool.enrichHeaders(fuzzedHeader, List.of(
                new KeyValuePair<>("X-User-Id", "\u200Bplaceholder")), null);
        Assertions.assertThat(merged.headers().getFirst().getValue())
                .isEqualTo("\u200B550e8400-e29b-41d4-a716-446655440000");
        Assertions.assertThat(merged.correlations()).hasSize(1);

        RuntimeResourcePool.ResolvedHeaders replacementPreserved = pool.enrichHeaders(fuzzedHeader, List.of(
                new KeyValuePair<>("X-User-Id", "FUZZED_VALUE")), null);
        Assertions.assertThat(replacementPreserved.headers().getFirst().getValue()).isEqualTo("FUZZED_VALUE");
        Assertions.assertThat(replacementPreserved.correlations()).isEmpty();
    }

    @Test
    void shouldUpdateCaseInsensitiveDuplicateHeadersAndSkipNonCorrelatableOnes() {
        ServiceData createUser = ServiceData.builder()
                .relativePath("/users")
                .httpMethod(HttpMethod.POST)
                .payload("{\"name\":\"Bob\"}")
                .build();
        CatsRequest request = CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost/users")
                .payload("{\"name\":\"Bob\"}")
                .build();
        pool.observe(createUser, request,
                CatsResponse.builder().responseCode(201).body("{\"id\":\"user-42\"}").build());

        ServiceData noFormatHeader = ServiceData.builder()
                .relativePath("/orders")
                .httpMethod(HttpMethod.GET)
                .headers(Set.of(
                        CatsHeader.builder().name("X-User-Id").value("old").build(),
                        CatsHeader.builder().name("X-Other").value("val").build()))
                .build();

        RuntimeResourcePool.ResolvedHeaders resolved = pool.enrichHeaders(noFormatHeader, List.of(
                new KeyValuePair<>("X-User-Id", "old"),
                new KeyValuePair<>("x-user-id", "old-dup")), null);

        Assertions.assertThat(resolved.headers())
                .containsExactly(
                        new KeyValuePair<>("X-User-Id", "user-42"),
                        new KeyValuePair<>("x-user-id", "user-42"));
        Assertions.assertThat(resolved.correlations()).hasSize(1);
    }
}
