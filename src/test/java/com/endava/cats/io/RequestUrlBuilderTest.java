package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.QueryParameterSerialization;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.model.RequestTarget;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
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

    @Test
    void shouldNotFailParsingTruncatedJsonBodyOnNonBodyPathParamOperation() {
        ServiceData data = ServiceData.builder()
                .relativePath("/sys/namespaces/{path}")
                .contractPath("/sys/namespaces/{path}")
                .httpMethod(HttpMethod.POST)
                .sendsRequestBody(false)
                .validJson(false)
                .mutationTargets(Set.of(RequestTarget.requestBody()))
                .build();

        String url = urlBuilder.constructUrl(data, "{\"n\":{\"n\":{\"n\":1", null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/sys/namespaces/");
    }

    @Test
    void shouldUseRefDataPathParamsWhenMalformedJsonSentWithoutBodyMutationTarget() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/sys/namespaces/{path}", Map.of("path", "team-a")));
        ServiceData data = ServiceData.builder()
                .relativePath("/sys/namespaces/{path}")
                .contractPath("/sys/namespaces/{path}")
                .httpMethod(HttpMethod.POST)
                .sendsRequestBody(false)
                .validJson(false)
                .build();

        String url = urlBuilder.constructUrl(data, "{\"n\":{\"n\":1", null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/sys/namespaces/team-a");
    }

    @Test
    void shouldNotFailParsingTruncatedJsonWhenReplaceUrlParamsDisabled() {
        ServiceData data = ServiceData.builder()
                .relativePath("/sys/namespaces/{path}")
                .contractPath("/sys/namespaces/{path}")
                .httpMethod(HttpMethod.POST)
                .sendsRequestBody(false)
                .validJson(false)
                .replaceUrlParams(false)
                .build();

        String url = urlBuilder.constructUrl(data, "{\"n\":{\"n\":1", null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/sys/namespaces/");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "{\"value\":", "{\"value\":\"a=b\""})
    void shouldResolveAnAvailablePathParameterBeforeRemovingPlaceholders(String processedPayload) {
        ServiceData data = ServiceData.builder().relativePath("/items/{id}").httpMethod(HttpMethod.GET).build();

        String url = urlBuilder.constructUrl(data, processedPayload, "{\"id\":7}", UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/items/7");
    }

    @Test
    void shouldKeepTheMissingValueMarkerForAValidRequestWithoutPathValues() {
        ServiceData data = ServiceData.builder().relativePath("/items/{id}").httpMethod(HttpMethod.GET).build();

        String url = urlBuilder.constructUrl(data, "{}", null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/items/NOT_SET");
    }

    @Test
    void shouldRetainFormParameterConversion() {
        ServiceData data = ServiceData.builder().relativePath("/items/{id}").httpMethod(HttpMethod.GET).build();

        String url = urlBuilder.constructUrl(data, "id=7&color=blue", null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/items/7?color=blue");
    }

    @ParameterizedTest
    @ValueSource(strings = {"hello", "\"hello\"", "null", "true", "7", "[7]"})
    void shouldUseReferenceDataWhenPayloadHasNoNamedParameters(String payload) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/items/{id}", Map.of("id", "47")));
        ServiceData data = ServiceData.builder().relativePath("/items/{id}").httpMethod(HttpMethod.GET).build();

        String url = urlBuilder.constructUrl(data, payload, null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/items/47");
    }

    @Test
    void shouldDistinguishAValidJsonScalarFromBareTextForUnresolvedParameters() {
        ServiceData data = ServiceData.builder().relativePath("/items/{id}").httpMethod(HttpMethod.GET).build();

        Assertions.assertThat(urlBuilder.constructUrl(data, "\"hello\"", null, UnaryOperator.identity()))
                .isEqualTo("http://localhost:8080/api/items/NOT_SET");
        Assertions.assertThat(urlBuilder.constructUrl(data, "hello", null, UnaryOperator.identity()))
                .isEqualTo("http://localhost:8080/api/items/");
    }

    @Test
    void shouldDecodeExplicitFormParametersEvenWhenTheyAreMarkedNonJson() {
        ServiceData data = ServiceData.builder().relativePath("/items/{id}").httpMethod(HttpMethod.GET)
                .contentType("application/x-www-form-urlencoded; charset=UTF-8").validJson(false).build();

        String url = urlBuilder.constructUrl(data, "id=7%2F8&color=blue+green&color=%2B", null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/items/7%2F8?color=blue%20green&color=%2B");
    }

    @Test
    void shouldKeepAnExplicitFormBodyMutationOutOfTheUrlParameters() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/items/{id}", Map.of("id", "47")));
        ServiceData data = ServiceData.builder().relativePath("/items/{id}").httpMethod(HttpMethod.GET)
                .contentType("application/x-www-form-urlencoded").validJson(false)
                .mutationTargets(Set.of(RequestTarget.requestBody())).build();

        String url = urlBuilder.constructUrl(data, "id=7&color=blue", null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/items/47");
    }

    @ParameterizedTest
    @ValueSource(strings = {"id=%ZZ&color=blue", "id=7&"})
    void shouldFallBackToReferenceDataWhenTheExplicitFormEncodingIsMalformed(String payload) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/items/{id}", Map.of("id", "47")));
        ServiceData data = ServiceData.builder().relativePath("/items/{id}").httpMethod(HttpMethod.GET)
                .contentType("application/x-www-form-urlencoded").validJson(false).build();

        String url = urlBuilder.constructUrl(data, payload, null, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/items/47");
    }

    @Test
    void shouldExplodeArrayPropertiesInsideFormExplodedObjectQueryParameter() {
        ServiceData data = ServiceData.builder()
                .relativePath("/spot")
                .httpMethod(HttpMethod.GET)
                .queryParams(Set.of("LaunchSpecification"))
                .queryParameterSerializations(Map.of("LaunchSpecification", QueryParameterSerialization.defaults()))
                .build();
        String payload = "{\"LaunchSpecification\":{\"SecurityGroupIds\":[\"sg-1\",\"sg-2\"],\"EbsOptimized\":true}}";

        String url = urlBuilder.constructUrl(data, payload, null, UnaryOperator.identity());

        Assertions.assertThat(url)
                .isEqualTo("http://localhost:8080/api/spot?SecurityGroupIds=sg-1&SecurityGroupIds=sg-2&EbsOptimized=true");
    }

    @Test
    void shouldSkipExplodedObjectPropertyThatCollidesWithTopLevelQueryParameter() {
        ServiceData data = ServiceData.builder()
                .relativePath("/env")
                .httpMethod(HttpMethod.GET)
                .queryParams(Set.of("Tier", "Version"))
                .queryParameterSerializations(Map.of(
                        "Tier", QueryParameterSerialization.defaults(),
                        "Version", QueryParameterSerialization.defaults()))
                .build();
        String payload = "{\"Tier\":{\"Name\":\"WebServer\",\"Version\":\"7.11.30\"},\"Version\":\"2010-12-01\"}";

        String url = urlBuilder.constructUrl(data, payload, null, UnaryOperator.identity());

        Assertions.assertThat(url)
                .contains("Name=WebServer")
                .contains("Version=2010-12-01")
                .doesNotContain("Version=7.11.30");
    }

    @Test
    void shouldResolveDottedQueryAndPathParameterNamesDirectlyFromTopLevelPayload() {
        ServiceData postData = ServiceData.builder()
                .relativePath("/jobs/{job.id}")
                .httpMethod(HttpMethod.POST)
                .queryParams(Set.of("user.name"))
                .pathParamsPayload("{\"job.id\":\"job-7\",\"user.name\":\"alice\"}")
                .build();
        String postUrl = urlBuilder.constructUrl(postData, "{\"cmd\":\"run\"}", postData.getPathParamsPayload(), UnaryOperator.identity());

        Assertions.assertThat(postUrl).isEqualTo("http://localhost:8080/api/jobs/job-7?user.name=alice");

        ServiceData getData = ServiceData.builder()
                .relativePath("/jobs/{job.id}")
                .httpMethod(HttpMethod.GET)
                .queryParams(Set.of("user.name"))
                .build();
        String getUrl = urlBuilder.constructUrl(getData, "{\"job.id\":\"job-9\",\"user.name\":\"bob\"}", null, UnaryOperator.identity());

        Assertions.assertThat(getUrl).isEqualTo("http://localhost:8080/api/jobs/job-9?user.name=bob");
    }

    @Test
    void shouldEmitIndependentWireValuesForCollidingPathAndQueryParamsOnGetAndPost() {
        ServiceData getData = ServiceData.builder()
                .relativePath("/reports/events/{type}")
                .httpMethod(HttpMethod.GET)
                .queryParams(Set.of("type"))
                .queryParamAliases(Map.of("__cats_query_type", "type"))
                .build();
        String getUrl = urlBuilder.constructUrl(getData,
                "{\"type\":\"xlsx\",\"__cats_query_type\":[\"audit\",\"alert\"]}", null, UnaryOperator.identity());

        Assertions.assertThat(getUrl)
                .isEqualTo("http://localhost:8080/api/reports/events/xlsx?type=audit&type=alert");

        ServiceData postData = ServiceData.builder()
                .relativePath("/items/{id}")
                .httpMethod(HttpMethod.POST)
                .queryParams(Set.of("id"))
                .queryParamAliases(Map.of("__cats_query_id", "id"))
                .pathParamsPayload("{\"id\":42,\"__cats_query_id\":\"Q_ONLY\"}")
                .build();
        String postUrl = urlBuilder.constructUrl(postData, "{\"name\":\"demo\"}",
                postData.getPathParamsPayload(), UnaryOperator.identity());

        Assertions.assertThat(postUrl)
                .isEqualTo("http://localhost:8080/api/items/42?id=Q_ONLY");

        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(
                "/items/{id}", Map.of("id", "BODY_OR_DEFAULT", "path.id", "PATH_REF", "query.id", "QUERY_REF")));
        String postWithRefData = urlBuilder.constructUrl(postData, "{\"name\":\"demo\"}",
                postData.getPathParamsPayload(), UnaryOperator.identity());

        Assertions.assertThat(postWithRefData)
                .isEqualTo("http://localhost:8080/api/items/PATH_REF?id=QUERY_REF");
    }

    @Test
    void shouldStripBareDeclaredQueryPlaceholdersEmbeddedInPathKeyWhileKeepingValuedOnes() {
        ServiceData getData = ServiceData.builder()
                .relativePath("/sellers?id&limit&fixed=yes")
                .httpMethod(HttpMethod.GET)
                .queryParams(Set.of("id", "limit", "fixed"))
                .build();
        String populated = urlBuilder.constructUrl(getData,
                "{\"id\":\"00f692dc-b39e-4bef-abb7-581187da010c\",\"limit\":25}", null, UnaryOperator.identity());

        Assertions.assertThat(populated)
                .isEqualTo("http://localhost:8080/api/sellers?fixed=yes&id=00f692dc-b39e-4bef-abb7-581187da010c&limit=25");

        String empty = urlBuilder.constructUrl(getData, "{}", null, UnaryOperator.identity());
        Assertions.assertThat(empty).isEqualTo("http://localhost:8080/api/sellers?fixed=yes");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET|{\"active\":true}|/sessions/?active=true", "GET|{\"active\":true,\"API_KEY\":\"a&b\"}|/sessions/?key=a%26b&active=true",
            "GET|{\"active\":\"{active}\"}|/sessions/?active={active}", "GET|{}|/sessions/", "POST|{\"active\":true,\"API_KEY\":\"k\"}|/sessions/?key=k&active=true", "POST|{}|/sessions/"})
    void shouldReplaceOrLeaveOutQueryPlaceholdersOfThePathKey(HttpMethod method, String parameters, String expected) {
        ServiceData data = ServiceData.builder().relativePath("/sessions/?key={API_KEY}&active={active}").httpMethod(method).sendsRequestBody(method == HttpMethod.POST)
                .queryParams(Set.of("active")).pathParamsPayload(parameters).build();

        String url = urlBuilder.constructUrl(data, method == HttpMethod.POST ? "{\"name\":\"cats\"}" : parameters, parameters, UnaryOperator.identity());

        Assertions.assertThat(CatsUtil.unescapeCurlyBrackets(url)).isEqualTo("http://localhost:8080/api" + expected);
    }

    @Test
    void shouldKeepSuppliedAndFixedQueryValuesOfThePathKey() {
        ReflectionTestUtils.setField(filesArguments, "urlParams", List.of("API_KEY:secret"));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/sessions?op=LIST&key={API_KEY}&zone={zone}&x={x}", Map.of("zone", "eu")));
        ServiceData data = ServiceData.builder().relativePath("/sessions?op=LIST&key={API_KEY}&zone={zone}&x={x}").httpMethod(HttpMethod.PUT).build();

        Assertions.assertThat(urlBuilder.constructUrl(data, "{\"name\":\"cats\"}", null, UnaryOperator.identity()))
                .isEqualTo("http://localhost:8080/api/sessions?op=LIST&key=secret&zone=eu");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET|{\"id\":7,\"API_KEY\":\"k\",\"active\":true}|/sessions/7?key=k&active=true", "GET|{\"id\":7,\"API_KEY\":\"k\"}|/sessions/7?key=k",
            "DELETE|{\"id\":7,\"API_KEY\":\"k\",\"active\":true}|/sessions/7?key=k&active=true"})
    void shouldReplaceQueryPlaceholdersOfExplicitPaths(HttpMethod method, String parameters, String expected) {
        boolean body = method == HttpMethod.DELETE;
        ServiceData data = ServiceData.builder().relativePath("/sessions/{id}?key={API_KEY}&active={active}&other={other}").httpMethod(method).sendsRequestBody(body)
                .queryParams(Set.of("active")).replaceUrlParams(false).build();

        Assertions.assertThat(urlBuilder.constructUrl(data, body ? "{\"reason\":\"x\"}" : parameters, parameters, UnaryOperator.identity()))
                .isEqualTo("http://localhost:8080/api" + expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "/search|/search?filter=%7B%22status%22%3A%22open%22%7D", "/search|/search?filter={abc}", "/search?key={key}|/search?key=%7Babc%7D", "/search?a=1&a=1|/search?a=1&a=1", "/search?filter|/search?filter=%7B%22a%22:1%7D"})
    void shouldKeepQueryValuesWhichLookLikePlaceholders(String contractPath, String actualPath) {
        ServiceData data = ServiceData.builder().contractPath(contractPath).relativePath(actualPath).httpMethod(HttpMethod.GET).queryParams(Set.of("filter"))
                .replaceUrlParams(false).build();

        String url = urlBuilder.constructUrl(data, "{\"filter\":\"other\"}", null, UnaryOperator.identity());

        Assertions.assertThat(URLDecoder.decode(url, StandardCharsets.UTF_8)).isEqualTo("http://localhost:8080/api" + URLDecoder.decode(actualPath, StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @CsvSource({"GET", "POST"})
    void shouldUseReferenceDataForQueryPlaceholdersOnce(HttpMethod method) {
        String path = "/sessions?sig={sig}&active={active}";
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(path, Map.of("sig", "s&g", "active", "false")));
        ServiceData data = ServiceData.builder().contractPath(path).relativePath(path).httpMethod(method).sendsRequestBody(method == HttpMethod.POST)
                .queryParams(Set.of("active")).pathParamsPayload("{\"active\":\"false\"}").build();

        Assertions.assertThat(urlBuilder.constructUrl(data, "{\"active\":\"false\"}", "{\"active\":\"false\"}", UnaryOperator.identity()))
                .isEqualTo("http://localhost:8080/api/sessions?sig=s%26g&active=false");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "mode,-,?mode=pinned", "query.mode,-,?mode=pinned", "query#mode,-,?mode=pinned", "mode,generated,?mode=pinned", "mode2,-,''", "name,-,''", "both,-,''", "query.both,-,?both=pinned",
            "query.filter.status,-,?filter%5Bstatus%5D=pinned", "filter#status,-,?filter%5Bstatus%5D=pinned"})
    void shouldSendPinnedQueryParametersOfRequestsWithABody(String key, String generated, String expected) {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/configs/{id}", Map.of(key, "pinned")));
        Schema<?> text = new Schema<>().type("string");
        ServiceData data = ServiceData.builder().relativePath("/configs/{id}").contractPath("/configs/{id}").httpMethod(HttpMethod.PUT)
                .requestPropertyTypes(Map.of("name", text, "both", text))
                .queryParams(generated == null ? Set.of() : Set.of("mode"))
                .queryParameterSerializations(Map.of("mode", new QueryParameterSerialization("form", true), "both", new QueryParameterSerialization("form", true),
                        "filter", new QueryParameterSerialization("deepObject", true)))
                .build();
        String pathParams = generated == null ? "{\"id\":\"7\"}" : "{\"id\":\"7\",\"mode\":\"generated\"}";

        String url = urlBuilder.constructUrl(data, "{\"name\":\"a\"}", pathParams, UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/configs/7" + expected);
    }

    @Test
    void shouldKeepResolvedPathValuesAndSendQueryParametersWithTheSameName() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/configs/{id}", Map.of("id", "pinned")));
        ServiceData data = ServiceData.builder().relativePath("/configs/{id}").contractPath("/configs/{id}").httpMethod(HttpMethod.PATCH)
                .replaceRefData(false).stepUrlParams(Set.of("id")).queryParamAliases(Map.of("__cats_query_id", "id"))
                .queryParameterSerializations(Map.of("id", new QueryParameterSerialization("form", true))).build();

        String url = urlBuilder.constructUrl(data, "{}", "{\"id\":\"step\",\"__cats_query_id\":\"q\"}", UnaryOperator.identity());

        Assertions.assertThat(url).isEqualTo("http://localhost:8080/api/configs/step?id=q");
    }

    @Test
    void shouldSendParametersSetInBothFilesOnce() {
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/configs", Map.of("query.mode", "pinned")));
        ReflectionTestUtils.setField(filesArguments, "queryParams", Map.of("/configs", Map.of("mode", "added")));
        ServiceData data = ServiceData.builder().relativePath("/configs").contractPath("/configs").httpMethod(HttpMethod.PUT)
                .queryParameterSerializations(Map.of("mode", new QueryParameterSerialization("form", true))).build();

        Assertions.assertThat(urlBuilder.constructUrl(data, "{}", "{}", UnaryOperator.identity())).isEqualTo("http://localhost:8080/api/configs?mode=added");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|key|REF|?key=REF&active=true", "POST|path.key|REF|?key=REF&active=true", "POST|query.key|REF|?key=REF&active=true", "POST|key|cats_remove_field|?active=true",
            "GET|other|x|?key=generated&active=true", "GET|key|cats_remove_field|?active=true"})
    void shouldApplyReferenceDataToQueryPlaceholdersOfThePath(HttpMethod method, String pin, String value, String expected) {
        String path = "/p?key={key}&active={active}";
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(path, Map.of(pin, value)));
        boolean removed = "GET".equals(method.name()) && "key".equals(pin);
        String parameters = removed ? "{\"active\":true}" : "{\"key\":\"generated\",\"active\":true}";
        ServiceData data = ServiceData.builder().contractPath(path).relativePath(path).httpMethod(method).sendsRequestBody(method == HttpMethod.POST)
                .queryParams(Set.of("active")).pathParamsPayload(parameters).build();

        Assertions.assertThat(urlBuilder.constructUrl(data, method == HttpMethod.POST ? "{}" : parameters, parameters, UnaryOperator.identity()))
                .isEqualTo("http://localhost:8080/api/p" + expected);
    }

    @Test
    void shouldKeepFuzzedValuesOfQueryPlaceholders() {
        String path = "/p?key={key}";
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of(path, Map.of("key", "REF")));
        ServiceData data = ServiceData.builder().contractPath(path).relativePath(path).httpMethod(HttpMethod.POST).sendsRequestBody(true)
                .pathParamsPayload("{\"key\":\"fuzzed\"}").mutationTargets(List.of(RequestTarget.path("key"))).build();

        Assertions.assertThat(urlBuilder.constructUrl(data, "{}", "{\"key\":\"fuzzed\"}", UnaryOperator.identity())).isEqualTo("http://localhost:8080/api/p?key=fuzzed");
    }

    @Test
    void shouldSendQueryPlaceholdersConfiguredByTheUserOnce() {
        String path = "/p?key={key}";
        ReflectionTestUtils.setField(filesArguments, "queryParams", Map.of(path, Map.of("key", "USER")));
        ServiceData data = ServiceData.builder().contractPath(path).relativePath(path).httpMethod(HttpMethod.GET).build();

        Assertions.assertThat(urlBuilder.constructUrl(data, "{\"key\":\"generated\"}", null, UnaryOperator.identity())).isEqualTo("http://localhost:8080/api/p?key=USER");
    }

    @Test
    void shouldSerializeArraysOfQueryPlaceholdersInExplicitPaths() {
        ServiceData data = ServiceData.builder().contractPath("/p/{id}?tags={tags}").relativePath("/p/7?tags={tags}").httpMethod(HttpMethod.DELETE).sendsRequestBody(true)
                .queryParams(Set.of("tags")).replaceUrlParams(false).build();

        Assertions.assertThat(urlBuilder.constructUrl(data, "{}", "{\"tags\":[\"a\",\"b&c\"]}", UnaryOperator.identity())).isEqualTo("http://localhost:8080/api/p/7?tags=a&tags=b%26c");
    }

    @Test
    void shouldReplaceQueryPlaceholdersOfRawRequestTargets() {
        String path = "/p/{id}?key={key}&active={active}";
        ServiceData data = ServiceData.builder().contractPath(path).relativePath(path).rawRequestTarget("/p/..%2f?key={key}&active={active}").httpMethod(HttpMethod.GET)
                .queryParams(Set.of("active")).build();
        String parameters = "{\"id\":7,\"key\":\"k\",\"active\":true}";
        String url = urlBuilder.constructUrl(data, parameters, null, UnaryOperator.identity());

        Assertions.assertThat(urlBuilder.resolveRawRequestTarget(data, parameters, null, url)).isEqualTo("/api/p/..%2f?key=k&active=true");
    }
}
