package com.endava.cats.openapi.overlay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
class CanonicalJsonPathTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void shouldResolveRootAndNavigateQuotedPropertiesAndArrayIndexes() throws Exception {
        JsonNode root = MAPPER.readTree("""
                {"group":[{"apostrophe's key":{"name":"first"}},{"name":"second"}]}
                """);
        CanonicalJsonPath rootPath = CanonicalJsonPath.parse("$");
        CanonicalJsonPath child = CanonicalJsonPath.parse("$['group'][ 0 ][\"apostrophe's key\"]['name']");

        Assertions.assertThat(rootPath.isRoot()).isTrue();
        Assertions.assertThat(rootPath.resolve(root)).contains(root);
        Assertions.assertThat(rootPath.resolveParent(root)).isEmpty();
        Assertions.assertThat(rootPath.lastSegment()).isEmpty();
        Assertions.assertThat(child.parentPathKey()).isEqualTo("$['group'][0]['apostrophe's key']");
        Assertions.assertThat(child.resolveParent(root)).contains(root.at("/group/0/apostrophe's key"));
        Assertions.assertThat(child.resolve(root)).contains(root.at("/group/0/apostrophe's key/name"));
        Assertions.assertThat(child.lastSegment()).contains(new CanonicalJsonPath.PropertySegment("name"));
        Assertions.assertThat(CanonicalJsonPath.parse("$['group']").parentPathKey()).isEqualTo("$");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "$['missing']['value']", "$['group'][-1]['value']", "$['group'][1]['value']",
            "$['scalar'][0]['value']", "$['group']['name']['value']"
    })
    void shouldReturnEmptyWhenTheParentDoesNotExistOrHasTheWrongType(String path) throws Exception {
        JsonNode root = MAPPER.readTree("{\"group\":[{}],\"scalar\":42}");
        CanonicalJsonPath parsed = CanonicalJsonPath.parse(path);

        Assertions.assertThat(parsed.resolve(root)).isEmpty();
        Assertions.assertThat(parsed.resolveParent(root)).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"items", "$.items", "$[", "$[1", "$['item", "$['item']x", "$[first]"})
    void shouldRejectMalformedCanonicalPaths(String path) {
        Assertions.assertThatIllegalArgumentException().isThrownBy(() -> CanonicalJsonPath.parse(path));
    }
}
