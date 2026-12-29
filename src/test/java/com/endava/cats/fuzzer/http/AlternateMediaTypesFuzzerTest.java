package com.endava.cats.fuzzer.http;

import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class AlternateMediaTypesFuzzerTest {

    private SimpleExecutor simpleExecutor;
    private AlternateMediaTypesFuzzer fuzzer;

    @BeforeEach
    void setup() {
        simpleExecutor = Mockito.mock(SimpleExecutor.class);
        fuzzer = new AlternateMediaTypesFuzzer(simpleExecutor);
    }

    @Test
    void shouldHaveDescriptiveMetadata() {
        Assertions.assertThat(fuzzer.description()).isNotBlank();
        Assertions.assertThat(fuzzer).hasToString("AlternateMediaTypesFuzzer");
        Assertions.assertThat(fuzzer.skipForHttpMethods()).isEmpty();
    }

    @Test
    void shouldExerciseXmlAndFormAlongsidePrimaryJson() {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/pet")
                .contractPath("/pet")
                .payload("{\"name\":\"doggie\",\"id\":1}")
                .requestContentTypes(List.of("application/json", "application/xml", "application/x-www-form-urlencoded"))
                .responseContentTypes(Map.of("200", List.of("application/json", "application/xml")))
                .headers(Set.of(CatsHeader.from("Accept", "application/json", false, null)))
                .build();

        Assertions.assertThat(fuzzer.isApplicableTo(data)).isTrue();
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.atLeast(5)).execute(captor.capture());

        List<SimpleExecutorContext> contexts = captor.getAllValues();
        Assertions.assertThat(contexts)
                .anyMatch(ctx -> "application/xml".equals(ctx.getContentType()) && ctx.isValidJson()
                        && ctx.getHeaders().stream().anyMatch(h -> "Content-Type".equalsIgnoreCase(h.getName()) && "application/xml".equals(h.getValue())))
                .anyMatch(ctx -> "application/xml".equals(ctx.getContentType()) && !ctx.isValidJson()
                        && ctx.getHeaders().stream().anyMatch(h -> "Content-Type".equalsIgnoreCase(h.getName()) && "application/xml".equals(h.getValue())))
                .anyMatch(ctx -> "application/x-www-form-urlencoded".equals(ctx.getContentType()) && ctx.isValidJson())
                .anyMatch(ctx -> "application/x-www-form-urlencoded".equals(ctx.getContentType()) && !ctx.isValidJson());
    }

    @Test
    void shouldDeduplicateYamlAliasesAndSendValidAndStressProbes() {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/api/v0/lifecycle/configure")
                .contractPath("/api/v0/lifecycle/configure")
                .payload("{\"cluster\":\"test\"}")
                .requestContentTypes(List.of("application/json", "application/yaml", "text/yaml"))
                .responseContentTypes(Map.of("200", List.of("application/json")))
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(3)).execute(captor.capture());
        Assertions.assertThat(captor.getAllValues())
                .allMatch(ctx -> "application/yaml".equals(ctx.getContentType()));
    }

    @Test
    void shouldExerciseAlternateResponseAcceptMediaTypeOnGetOperation() {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/pet/{petId}")
                .contractPath("/pet/{petId}")
                .payload("{\"petId\":1}")
                .requestContentTypes(List.of("application/json"))
                .responseContentTypes(Map.of("200", List.of("application/json", "application/xml")))
                .headers(Set.of(CatsHeader.from("Accept", "application/json", false, null)))
                .build();

        Assertions.assertThat(fuzzer.isApplicableTo(data)).isTrue();
        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(1)).execute(captor.capture());
        Assertions.assertThat(captor.getValue().getHeaders())
                .anyMatch(h -> "Accept".equalsIgnoreCase(h.getName()) && "application/xml".equals(h.getValue()));
    }

    @Test
    void shouldSkipWhenNoAlternateMediaTypesDeclaredAndIgnoreWildcards() {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/items")
                .contractPath("/items")
                .payload("{\"name\":\"a\"}")
                .requestContentTypes(List.of("application/json", "*/*"))
                .responseContentTypes(Map.of("200", List.of("application/json", "*/*")))
                .headers(Set.of())
                .build();

        Assertions.assertThat(fuzzer.isApplicableTo(data)).isFalse();
        fuzzer.fuzz(data);
        Mockito.verifyNoInteractions(simpleExecutor);
    }

    @Test
    void shouldSkipValidFormProbeForJsonArrayPayload() {
        FuzzingData data = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/batch")
                .contractPath("/batch")
                .payload("[{\"id\":1}]")
                .requestContentTypes(List.of("application/json", "application/x-www-form-urlencoded"))
                .responseContentTypes(Map.of("200", List.of("application/json")))
                .headers(Set.of())
                .build();

        fuzzer.fuzz(data);

        ArgumentCaptor<SimpleExecutorContext> captor = ArgumentCaptor.forClass(SimpleExecutorContext.class);
        Mockito.verify(simpleExecutor, Mockito.times(1)).execute(captor.capture());
        Assertions.assertThat(captor.getValue().isValidJson()).isFalse();
    }
}
