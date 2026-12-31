package com.endava.cats.io;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class RefDataPathTest {

    @Test
    void shouldBuildSelectorsForMapAndListRoots() {
        Assertions.assertThat(RefDataPath.selector(Map.of(), "name")).isEqualTo("$.name");
        Assertions.assertThat(RefDataPath.selector(Map.of(), "")).isEqualTo("$");
        Assertions.assertThat(RefDataPath.selector(List.of(), "name")).isEqualTo("$[*].name");
        Assertions.assertThat(RefDataPath.selector(List.of(), "")).isEqualTo("$[*]");
        Assertions.assertThat(RefDataPath.selector(List.of(), "[0]#name")).isEqualTo("$[0].name");
        Assertions.assertThat(RefDataPath.selector(Map.of(), "[*]#id")).isEqualTo("$[*].id");
    }

    @Test
    void shouldEscapeWhitespaceSegmentsWhilePreservingValidArraySuffixes() {
        Assertions.assertThat(RefDataPath.escapeWhitespaceKeys("plain#path")).isEqualTo("plain#path");
        Assertions.assertThat(RefDataPath.escapeWhitespaceKeys("first name#last name"))
                .isEqualTo("[\"first\\u0020name\"]#[\"last\\u0020name\"]");
        Assertions.assertThat(RefDataPath.escapeWhitespaceKeys("my items[0][*]#plain"))
                .isEqualTo("[\"my\\u0020items\"][0][*]#plain");
        Assertions.assertThat(RefDataPath.escapeWhitespaceKeys("my key[abc]"))
                .isEqualTo("[\"my\\u0020key[abc]\"]");
        Assertions.assertThat(RefDataPath.escapeWhitespaceKeys("my key[]"))
                .isEqualTo("[\"my\\u0020key[]\"]");
        Assertions.assertThat(RefDataPath.escapeWhitespaceKeys("my key*]"))
                .isEqualTo("[\"my\\u0020key*]\"]");
        Assertions.assertThat(RefDataPath.escapeWhitespaceKeys("a]"))
                .isEqualTo("a]");
        Assertions.assertThat(RefDataPath.escapeWhitespaceKeys(" ]"))
                .isEqualTo("[\"\\u0020]\"]");
    }
}
