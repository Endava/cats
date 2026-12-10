package com.endava.cats.command.triage;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

@QuarkusTest
class TriageOptionsTest {
    @Test
    void shouldDefaultContractMetadataToEmptyForEitherConstructor() {
        var explicit = new TriageOptions(true, false, null, Map.of(), UnaryOperator.identity(), true, null, null);
        var withoutMetadata = new TriageOptions(true, false, null, Map.of(), UnaryOperator.identity(), true);

        for (TriageOptions options : List.of(explicit, withoutMetadata)) {
            Assertions.assertThat(options.includeResponseFields()).isTrue();
            Assertions.assertThat(options.componentResponseRefs()).isEmpty();
            Assertions.assertThat(options.declaredComponentSchemas()).isEmpty();
        }
    }

    @Test
    void shouldKeepContractMetadataEvenWhenOriginalCollectionsChange() {
        var refs = new HashMap<>(Map.of(String.join("\0", "/pets", "get", "200"), "PetResponse"));
        var schemas = new HashSet<>(Set.of("Pet"));
        var options = new TriageOptions(false, false, null, Map.of(), UnaryOperator.identity(), false, refs, schemas);

        refs.clear();
        schemas.clear();

        Assertions.assertThat(options.componentResponseRefs()).containsValue("PetResponse");
        Assertions.assertThat(options.declaredComponentSchemas()).containsExactly("Pet");
    }
}
