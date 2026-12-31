package com.endava.cats.model;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

@QuarkusTest
class QueryParamAliasesTest {

    private static final Map<String, String> ALIASES = Map.of("__cats_query_id", "id");

    @Test
    void shouldAllocateUniqueSyntheticKeys() {
        Assertions.assertThat(QueryParamAliases.allocate("id", null)).isEqualTo("__cats_query_id");
        Assertions.assertThat(QueryParamAliases.allocate("id", Set.of("other"))).isEqualTo("__cats_query_id");
        Assertions.assertThat(QueryParamAliases.allocate("id", Set.of("__cats_query_id"))).isEqualTo("__cats_query_id_2");
        Assertions.assertThat(QueryParamAliases.allocate("id", Set.of("__cats_query_id", "__cats_query_id_2")))
                .isEqualTo("__cats_query_id_3");
    }

    @Test
    void shouldCheckAliasedKeysAndCollidingWireNames() {
        Assertions.assertThat(QueryParamAliases.isAliasedKey(null, "__cats_query_id")).isFalse();
        Assertions.assertThat(QueryParamAliases.isAliasedKey(Map.of(), "__cats_query_id")).isFalse();
        Assertions.assertThat(QueryParamAliases.isAliasedKey(ALIASES, null)).isFalse();
        Assertions.assertThat(QueryParamAliases.isAliasedKey(ALIASES, "__cats_query_id")).isTrue();
        Assertions.assertThat(QueryParamAliases.isAliasedKey(ALIASES, "__cats_query_id#nested")).isTrue();
        Assertions.assertThat(QueryParamAliases.isAliasedKey(ALIASES, "id")).isFalse();

        Assertions.assertThat(QueryParamAliases.hasCollidingWireName(null, "id")).isFalse();
        Assertions.assertThat(QueryParamAliases.hasCollidingWireName(Map.of(), "id")).isFalse();
        Assertions.assertThat(QueryParamAliases.hasCollidingWireName(ALIASES, null)).isFalse();
        Assertions.assertThat(QueryParamAliases.hasCollidingWireName(ALIASES, "id")).isTrue();
        Assertions.assertThat(QueryParamAliases.hasCollidingWireName(ALIASES, "other")).isFalse();
    }

    @Test
    void shouldTranslateBetweenWireNamesAndPayloadKeys() {
        Assertions.assertThat(QueryParamAliases.toWireName(null, "__cats_query_id")).isEqualTo("__cats_query_id");
        Assertions.assertThat(QueryParamAliases.toWireName(Map.of(), "__cats_query_id")).isEqualTo("__cats_query_id");
        Assertions.assertThat(QueryParamAliases.toWireName(ALIASES, null)).isNull();
        Assertions.assertThat(QueryParamAliases.toWireName(ALIASES, "plain")).isEqualTo("plain");
        Assertions.assertThat(QueryParamAliases.toWireName(ALIASES, "__cats_query_id")).isEqualTo("id");
        Assertions.assertThat(QueryParamAliases.toWireName(ALIASES, "__cats_query_id#sub")).isEqualTo("id#sub");

        Assertions.assertThat(QueryParamAliases.toPayloadKey(null, "id")).isEqualTo("id");
        Assertions.assertThat(QueryParamAliases.toPayloadKey(Map.of(), "id")).isEqualTo("id");
        Assertions.assertThat(QueryParamAliases.toPayloadKey(ALIASES, null)).isNull();
        Assertions.assertThat(QueryParamAliases.toPayloadKey(ALIASES, "id")).isEqualTo("__cats_query_id");
        Assertions.assertThat(QueryParamAliases.toPayloadKey(ALIASES, "other")).isEqualTo("other");

        Assertions.assertThat(QueryParamAliases.toPayloadPath(ALIASES, "id")).isEqualTo("__cats_query_id");
        Assertions.assertThat(QueryParamAliases.toPayloadPath(ALIASES, "id#child")).isEqualTo("__cats_query_id#child");
    }

    @Test
    void shouldIdentifyQueryParamKeysAndResolveLocationSelectors() {
        Set<String> queryParams = Set.of("page", "id");
        Assertions.assertThat(QueryParamAliases.isQueryParamKey(queryParams, ALIASES, null)).isFalse();
        Assertions.assertThat(QueryParamAliases.isQueryParamKey(queryParams, ALIASES, "__cats_query_id")).isTrue();
        Assertions.assertThat(QueryParamAliases.isQueryParamKey(queryParams, ALIASES, "id")).isFalse();
        Assertions.assertThat(QueryParamAliases.isQueryParamKey(queryParams, ALIASES, "page")).isTrue();
        Assertions.assertThat(QueryParamAliases.isQueryParamKey(queryParams, null, "page")).isTrue();
        Assertions.assertThat(QueryParamAliases.isQueryParamKey(null, null, "page")).isFalse();
        Assertions.assertThat(QueryParamAliases.isQueryParamKey(queryParams, ALIASES, "missing")).isFalse();

        Assertions.assertThat(QueryParamAliases.resolveLocationSelector(ALIASES, null)).isNull();
        Assertions.assertThat(QueryParamAliases.resolveLocationSelector(null, "query#id")).isEqualTo("query#id");
        Assertions.assertThat(QueryParamAliases.resolveLocationSelector(Map.of(), "query#id")).isEqualTo("query#id");
        Assertions.assertThat(QueryParamAliases.resolveLocationSelector(ALIASES, "query#id")).isEqualTo("__cats_query_id");
        Assertions.assertThat(QueryParamAliases.resolveLocationSelector(ALIASES, "query#id#nested"))
                .isEqualTo("__cats_query_id#nested");
        Assertions.assertThat(QueryParamAliases.resolveLocationSelector(ALIASES, "path#id")).isEqualTo("id");
        Assertions.assertThat(QueryParamAliases.resolveLocationSelector(ALIASES, "path#other")).isEqualTo("path#other");
        Assertions.assertThat(QueryParamAliases.resolveLocationSelector(ALIASES, "plain")).isEqualTo("plain");
    }

    @Test
    void shouldMatchFieldSelectorsForExplicitAndAliasedFields() {
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, null, "id")).isFalse();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "id", null)).isFalse();

        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "__cats_query_id", "query#id")).isTrue();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "__cats_query_id#sub", "query#id")).isTrue();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "id", "query#id")).isFalse();

        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "id", "path#id")).isTrue();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "id#sub", "path#id")).isTrue();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "__cats_query_id", "path#id")).isFalse();

        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "name", "name")).isTrue();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "name#first", "name")).isTrue();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "__cats_query_id", "id")).isTrue();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "__cats_query_id#sub", "id")).isTrue();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "other", "id")).isFalse();
        Assertions.assertThat(QueryParamAliases.matchesFieldSelector(ALIASES, "__cats_query_id", "other")).isFalse();
    }
}
