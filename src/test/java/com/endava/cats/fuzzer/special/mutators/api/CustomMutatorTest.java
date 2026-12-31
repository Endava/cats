package com.endava.cats.fuzzer.special.mutators.api;

import com.endava.cats.model.CatsHeader;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Set;

@QuarkusTest
class CustomMutatorTest {

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(0);
    }

    @Test
    void shouldSupportDuplicateKeyCustomMutatorType() {
        CustomMutator mutator = new CustomMutator(
                new CustomMutatorConfig("dup-key", CustomMutatorConfig.Type.DUPLICATE_KEY, List.of("injected")));
        String result = mutator.mutate("{\"user\":{\"role\":\"USER\"}}", "user#role");

        Assertions.assertThat(result).startsWith("{\"role\":\"injected\",");
        Assertions.assertThat(mutator.mutate("", "role")).isEmpty();
        Assertions.assertThat(mutator.description()).isEqualTo("dup-key");
    }

    @Test
    void shouldSupportReplaceHeaderAndTrailHeaderCustomMutatorTypes() {
        CustomMutator replaceHeader = new CustomMutator(
                new CustomMutatorConfig("hdr-replace", CustomMutatorConfig.Type.REPLACE_HEADER, List.of("evil")));
        CustomMutator trailHeader = new CustomMutator(
                new CustomMutatorConfig("hdr-trail", CustomMutatorConfig.Type.TRAIL_HEADER, List.of("-suffix")));

        Collection<CatsHeader> initial = Set.of(CatsHeader.from("X-Test", "orig", true, null));
        Assertions.assertThat(replaceHeader.mutate("{\"a\":1}", "a")).isEqualTo("{\"a\":1}");
        Assertions.assertThat(replaceHeader.mutate(initial))
                .singleElement()
                .extracting(CatsHeader::getValue)
                .isEqualTo("evil");
        Assertions.assertThat(trailHeader.mutate(initial))
                .singleElement()
                .extracting(CatsHeader::getValue)
                .isEqualTo("orig-suffix");
        Assertions.assertThat(replaceHeader.mutate(Set.of()))
                .singleElement()
                .extracting(CatsHeader::getName)
                .isEqualTo("X-Cats-Custom");
    }

    @Test
    void shouldSupportAllBodyMutationTypesAndPassThroughNonHeaderMutations() {
        String json = "{\"name\":\"alice\"}";
        CustomMutator trail = new CustomMutator(new CustomMutatorConfig("trail", CustomMutatorConfig.Type.TRAIL, List.of("_end")));
        CustomMutator insert = new CustomMutator(new CustomMutatorConfig("insert", CustomMutatorConfig.Type.INSERT, List.of("X")));
        CustomMutator prefix = new CustomMutator(new CustomMutatorConfig("prefix", CustomMutatorConfig.Type.PREFIX, List.of("pre_")));
        CustomMutator replace = new CustomMutator(new CustomMutatorConfig("replace", CustomMutatorConfig.Type.REPLACE, List.of("bob")));
        CustomMutator replaceBody = new CustomMutator(new CustomMutatorConfig("body", CustomMutatorConfig.Type.REPLACE_BODY, List.of("{\"raw\":true}")));
        CustomMutator inBody = new CustomMutator(new CustomMutatorConfig("in-body", CustomMutatorConfig.Type.IN_BODY, List.of("\"extra\":1")));
        CustomMutator dupKey = new CustomMutator(new CustomMutatorConfig("dup", CustomMutatorConfig.Type.DUPLICATE_KEY, List.of("v")));
        Collection<CatsHeader> headers = Set.of(CatsHeader.from("X-Test", "1", false, null));

        Assertions.assertThat(trail.mutate(json, "name")).contains("\"alice_end\"");
        Assertions.assertThat(insert.mutate(json, "name")).contains("X");
        Assertions.assertThat(prefix.mutate(json, "name")).contains("\"pre_alice\"");
        Assertions.assertThat(replace.mutate(json, "name")).contains("\"bob\"");
        Assertions.assertThat(replaceBody.mutate(json, "name")).isEqualTo("{\"raw\":true}");
        Assertions.assertThat(inBody.mutate(json, "name")).isEqualTo("{\"extra\":1,\"name\":\"alice\"}");
        Assertions.assertThat(dupKey.mutate("[1,2]", "name")).isEqualTo("[1,2]");
        Assertions.assertThat(dupKey.mutate(json, "name")).startsWith("{\"name\":\"v\",");
        Assertions.assertThat(trail.mutate(headers)).isSameAs(headers);
    }
}
