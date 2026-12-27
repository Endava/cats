package com.endava.cats.command;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.KeyValuePair;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

@QuarkusTest
class ReplaySubstitutionTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/products/{id}:cancel|id|7|http://h/v1/products/7:cancel?x=7|http://h/v1/products/9:cancel?x=7",
            "/products/{id}.json|id|7|http://h/products/7.json|http://h/products/9.json",
            "/ranges/{from}-{to}|to|7|http://h/ranges/7-7|http://h/ranges/7-9",
            "/users/{mail}/x|mail|a@b c|http://h/users/a%40b%20c/x|http://h/users/9/x",
            "/users/{id}|id|7|http://h/users/70|http://h/users/70",
            "/users/{id}/|id|7|http://h/users/7/|http://h/users/9/",
            "/v7/users/{id}|id|7|http://h/v7/users/7|http://h/v7/users/9"})
    void shouldReplaceIdsInAnyPartOfAPathSegment(String template, String name, String old, String url, String expected) {
        Assertions.assertThat(new ReplaySubstitution(RequestTarget.path(name), old, template).url(url, "9")).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ref|a b|/x?ref=a%20b&other=a%20b|/x?ref=9&other=a%20b",
            "ref|a b|/x?ref=a+b|/x?ref=9",
            "ids|7|/x?ids=5%2C7%2C70|/x?ids=5%2C9%2C70",
            "ids|7|/x?ids=5,7|/x?ids=5,9",
            "ids|7|/x?ids=5&ids=7|/x?ids=5&ids=9",
            "filter#id|7|/x?filter%5Bid%5D=7&id2=7|/x?filter%5Bid%5D=9&id2=7",
            "filter#id|7|/x?filter[id]=7#frag|/x?filter[id]=9#frag",
            "filter#id|7|/x?id=7|/x?id=9",
            "ref|7|/x?ref|/x?ref"})
    void shouldReplaceIdsInEveryQueryStyle(String name, String old, String url, String expected) {
        Assertions.assertThat(new ReplaySubstitution(RequestTarget.query(name), old, "/x").url(url, "9")).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
            "productId|productId=7&qty=7|productId=9&qty=7",
            "order#item#id|order[item][id]=7&order[id]=7|order[item][id]=9&order[id]=7",
            "items#id|items[0][id]=7&items[1][id]=8|items[0][id]=9&items[1][id]=8",
            "items#id|{\"items\":[{\"id\":\"7\"},{\"id\":\"8\"}],\"id\":\"7\"}|{\"items\":[{\"id\":\"9\"},{\"id\":\"8\"}],\"id\":\"7\"}",
            "id|[{\"id\":7,\"n\":7}]|[{\"id\":9,\"n\":7}]",
            "ids|{\"ids\":[5,7]}|{\"ids\":[5,9]}",
            "a.b|{\"a.b\":\"7\"}|{\"a.b\":\"9\"}",
            "order#id|<root><order><id>7</id><qty>7</qty></order></root>|<root><order><id>9</id><qty>7</qty></order></root>",
            "id|<order id=\"7\" qty=\"7\"/>|<order id=\"9\" qty=\"7\"/>",
            "id|<x:order><x:id>7</x:id></x:order>|<x:order><x:id>9</x:id></x:order>",
            "id|{\"id\":7,|{\"id\":9,",
            "id|{\"other\":7,|{\"other\":7,"})
    void shouldReplaceIdsInEveryBodyFormat(String name, String payload, String expected) {
        Assertions.assertThat(new ReplaySubstitution(RequestTarget.body(name), "7", "/orders").payload(payload, "9")).isEqualTo(expected);
    }

    @Test
    void shouldEncodeValuesForTheBodyFormatAndKeepFlowPlaceholders() {
        ReplaySubstitution id = new ReplaySubstitution(RequestTarget.body("id"), "a&b", "/orders");

        Assertions.assertThat(id.payload("id=a%26b", "c&d")).isEqualTo("id=c%26d");
        Assertions.assertThat(id.payload("id=a%26b", "${orderId}")).isEqualTo("id=${orderId}");
        Assertions.assertThat(id.payload("<o><id>a&amp;b</id></o>", "c&d")).isEqualTo("<o><id>c&amp;d</id></o>");
        Assertions.assertThat(id.payload("<o><id>a&amp;b</id></o>", "${orderId}")).isEqualTo("<o><id>${orderId}</id></o>");
    }

    @Test
    void shouldReplaceWholeBodiesAndHeaders() {
        CatsRequest request = CatsRequest.builder().url("http://h/x").payload("\"7\"")
                .headers(List.of(new KeyValuePair<>("X-Ref", "7"), new KeyValuePair<>("X-Other", "7"))).build();

        new ReplaySubstitution(RequestTarget.requestBody(), "7", "/x").apply(request, "9");
        new ReplaySubstitution(RequestTarget.header("x-ref"), "7", "/x").apply(request, "9");

        Assertions.assertThat(request.getPayload()).isEqualTo("\"9\"");
        Assertions.assertThat(request.getHeaders()).extracting(KeyValuePair::getValue).containsExactly("9", "7");
        Assertions.assertThat(new ReplaySubstitution(RequestTarget.requestBody(), "7", "/x").payload("7", "9")).isEqualTo("9");
    }

    @Test
    void shouldReplaceIdsInTheRecordedMultipartBody() {
        String part = "--b\r\nContent-Disposition: form-data; name=\"%s\"\r\n\r\n%s\r\n";
        String body = part.formatted("qty", "7") + part.formatted("order[id]", "7") + "--b--\r\n";
        CatsRequest request = CatsRequest.builder().url("http://h/x").payload("{\"order\":{\"id\":\"7\"},\"qty\":\"7\"}")
                .encodedBody(Base64.getEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8))).build();

        new ReplaySubstitution(RequestTarget.body("order#id"), "7", "/x").apply(request, "9");

        Assertions.assertThat(new String(Base64.getDecoder().decode(request.getEncodedBody()), StandardCharsets.UTF_8))
                .isEqualTo(part.formatted("qty", "7") + part.formatted("order[id]", "9") + "--b--\r\n");
        Assertions.assertThat(request.getPayload()).isEqualTo("{\"order\":{\"id\":\"9\"},\"qty\":\"7\"}");
    }
}
