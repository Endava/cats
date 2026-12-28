package com.endava.cats.args;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.exception.CatsException;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import io.quarkus.test.junit.QuarkusTest;
import com.endava.cats.model.FuzzingData;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

@QuarkusTest
class FilesArgumentsTest {

    @Test
    void shouldLoadFuzzConfig() {
        Properties props = new Properties();
        props.setProperty("DummyAcceptHeaders.expectedResponseCode", "403");
        FilesArguments filesArguments = filesArgumentsWithProjectConfig(props, Set.of(), List.of());

        filesArguments.loadFuzzConfigProperties();
        String existingProperty = filesArguments.getFuzzConfigProperties().getProperty("DummyAcceptHeaders.expectedResponseCode");
        String nonExistingProperty = filesArguments.getFuzzConfigProperties().getProperty("DummyAcceptHeaders.expectedScenario");

        Assertions.assertThat(existingProperty).isEqualTo("403");
        Assertions.assertThat(nonExistingProperty).isNull();
    }

    @Test
    void shouldLoadErrorLeaksKeywordsFromProjectConfig() {
        FilesArguments filesArguments = filesArgumentsWithProjectConfig(
                new Properties(), Set.of("this is an error leak", "which is very bad"), List.of());

        filesArguments.loadErrorLeaksKeywords();

        Set<String> errorLeaksKeywords = filesArguments.getErrorLeaksKeywordsList();
        Assertions.assertThat(errorLeaksKeywords).hasSize(2)
                .containsOnly("this is an error leak", "which is very bad");
    }

    private static FilesArguments filesArgumentsWithProjectConfig(Properties fuzzersConfig,
                                                                  Set<String> errorLeaksKeywords,
                                                                  List<String> pathsRunOrder) {
        CatsProjectConfig projectConfig = new CatsProjectConfig(
                Path.of("cats.yml"), true, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of(), List.of(), Map.of(), fuzzersConfig, errorLeaksKeywords, pathsRunOrder);
        ConfigOptions configOptions = new ConfigOptions();
        configOptions.setProjectConfig(projectConfig);
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "configOptions", configOptions);
        return filesArguments;
    }

    @Test
    void shouldFindLegacyTypeExpressionsAcrossHeadersQueryParamsRefDataCorrelationsAndFlows(@TempDir Path tempDir) throws Exception {
        FilesArguments filesArguments = new FilesArguments();
        Assertions.assertThat(filesArguments.findLegacyTypeExpressions()).isEmpty();

        Path functionalFlow = tempDir.resolve("functionalFlow.yml");
        Files.writeString(functionalFlow, """
                variables:
                  seedDate: "T(java.time.LocalDate).now()"
                steps:
                  - name: createOrder
                    POST: /orders
                    body:
                      code: "#(uuid)"
                    expect:
                      that:
                        - "T(java.time.LocalDate).now().isBefore(expiry)"
                """);
        Path securityFlow = tempDir.resolve("securityFlow.yml");
        Files.writeString(securityFlow, """
                steps:
                  - name: probe
                    POST: /orders
                    body:
                      nonce: "T(org.apache.commons.lang3.RandomStringUtils).randomAlphanumeric(8)"
                """);
        Path correlations = tempDir.resolve("correlations.yml");
        Files.writeString(correlations, """
                - paths: ["/orders"]
                  when: "type == 'A'"
                  then:
                    set:
                      expiresAt: "T(java.time.OffsetDateTime).now().plusDays(1)"
                """);

        ReflectionTestUtils.setField(filesArguments, "headers", Map.of("all", Map.of("X-Request-Id", "T(java.util.UUID).randomUUID()")));
        ReflectionTestUtils.setField(filesArguments, "queryParams", Map.of("/pets", Map.of("since", "T(java.time.Instant).now().toString()")));
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("all", Map.of("id", "#(uuid)", "name", "plain", "age", 7)));
        filesArguments.setFunctionalFlowFile(functionalFlow.toFile());
        filesArguments.setSecurityFuzzerFile(securityFlow.toFile());
        filesArguments.setCorrelationsFile(correlations.toFile());

        Assertions.assertThat(filesArguments.findLegacyTypeExpressions())
                .containsExactlyInAnyOrder(
                        "T(java.util.UUID).randomUUID()",
                        "T(java.time.Instant).now().toString()",
                        "T(java.time.LocalDate).now()",
                        "T(java.time.LocalDate).now().isBefore(expiry)",
                        "T(org.apache.commons.lang3.RandomStringUtils).randomAlphanumeric(8)",
                        "T(java.time.OffsetDateTime).now().plusDays(1)");
    }

    @Test
    void shouldReturnSameUrlWhenUrlParamsEmpty() {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "params", Collections.emptyList());
        filesArguments.loadURLParams();

        String url = "http://localhost:8080";
        Assertions.assertThat(filesArguments.replacePathWithUrlParams(url)).isEqualTo(url);
    }

    @Test
    void shouldReplaceUrlWhenUrlParamsSupplied() {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "params", List.of("version:v1.0"));
        filesArguments.loadURLParams();

        String url = "http://localhost:8080/{version}";
        String expected = "http://localhost:8080/v1.0";

        Assertions.assertThat(filesArguments.replacePathWithUrlParams(url)).isEqualTo(expected);
    }


    @Test
    void shouldUrlEncodeSuppliedUrlParams() {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "params", List.of("tenantId:special chars/and&more"));
        filesArguments.loadURLParams();

        String url = "http://localhost:8080/tenants/{tenantId}";
        String expected = "http://localhost:8080/tenants/special%20chars%2Fand%26more";

        Assertions.assertThat(filesArguments.replacePathWithUrlParams(url)).isEqualTo(expected);
    }

    @Test
    void shouldPreserveColonsWhenEncodingLegacyUrlParams() {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setParams(List.of("schemaPath:localhost:3000/swagger"));
        filesArguments.loadURLParams();

        String result = filesArguments.replacePathWithUrlParams("http://localhost:3000/run/{schemaPath}");

        Assertions.assertThat(result)
                .isEqualTo("http://localhost:3000/run/localhost%3A3000%2Fswagger");
    }

    @Test
    void shouldPreserveColonsWhenEncodingMapUrlParams() {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setUrlParamsArguments(Map.of("schemaPath", "https://localhost:3000/swagger"));
        filesArguments.loadURLParams();

        String result = filesArguments.replacePathWithUrlParams("http://localhost:3000/run/{schemaPath}");

        Assertions.assertThat(result)
                .isEqualTo("http://localhost:3000/run/https%3A%2F%2Flocalhost%3A3000%2Fswagger");
    }

    @Test
    void shouldMatchUrlParamNamesExactly() {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setParams(List.of("identifier:wrong", "id:localhost:3000/swagger", "tenant=acme:corp"));
        filesArguments.loadURLParams();

        Assertions.assertThat(filesArguments.getUrlParam("id"))
                .isEqualTo("localhost:3000/swagger");
        Assertions.assertThat(filesArguments.getUrlParam("tenant"))
                .isEqualTo("acme:corp");
        Assertions.assertThat(filesArguments.isNotUrlParam("ident")).isTrue();
    }

    @Test
    void shouldNotReplaceUrlWhenUrlParamsSuppliedButNotMatching() {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "params", List.of("someOther:v1.0"));
        filesArguments.loadURLParams();

        String url = "http://localhost:8080/{version}";

        Assertions.assertThat(filesArguments.replacePathWithUrlParams(url)).isEqualTo(url);
    }

    @Test
    void shouldThrowExceptionOnMissingRefData() {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "refDataFile", new File("mumu"));

        Assertions.assertThatThrownBy(filesArguments::loadRefData).isInstanceOf(IOException.class);
    }

    @Test
    void shouldThrowExceptionOnMissingHeadersFile() {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "headersFile", new File("mumu"));

        Assertions.assertThatThrownBy(filesArguments::loadHeaders).isInstanceOf(IOException.class);
    }

    @Test
    void shouldMergeHeaders() throws Exception {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "headersFile", new File("src/test/resources/headers.yml"));
        ReflectionTestUtils.setField(filesArguments, "headersMap", Map.of("auth", "secret"));
        filesArguments.loadHeaders();
        Map<String, Object> headers = filesArguments.getHeaders("/some-path");

        Assertions.assertThat(headers).hasSize(3).containsOnlyKeys("auth", "catsFuzzedHeader", "header");
    }

    @Test
    void shouldThrowExceptionOnMissingHeadersQueryParamsFile() {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "queryFile", new File("mumu"));

        Assertions.assertThatThrownBy(filesArguments::loadQueryParams).isInstanceOf(IOException.class);
    }

    @Test
    void shouldThrowExceptionAsInvalidFormatForHeaders() {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "headersFile", new File("src/test/resources/wrong_headers.yml"));
        Assertions.assertThatThrownBy(filesArguments::loadHeaders).isInstanceOf(CatsException.class)
                .hasMessage("File format is wrong for Headers. Make sure you supply a valid yaml file!");
    }

    @Test
    void shouldLoadPathAndAllQueryParamsForPath() throws Exception {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "queryFile", new File("src/test/resources/queryParams.yml"));
        filesArguments.loadQueryParams();

        Assertions.assertThat(filesArguments.getAdditionalQueryParamsForPath("/pets"))
                .containsOnlyKeys("param", "jwt");
    }

    @Test
    void shouldLoadOnlyAllQueryParamsForPath() throws Exception {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "queryFile", new File("src/test/resources/queryParams.yml"));
        filesArguments.loadQueryParams();

        Assertions.assertThat(filesArguments.getAdditionalQueryParamsForPath("/no-pets"))
                .containsOnlyKeys("param");
    }

    @Test
    void shouldNotLoadAnyQueryParam() throws Exception {
        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "queryFile", new File("src/test/resources/refFields.yml"));
        filesArguments.loadQueryParams();
        Assertions.assertThat(filesArguments.getAdditionalQueryParamsForPath("/no-pets")).isEmpty();
    }

    @Test
    void shouldReturnEmptyUrlParams() {
        FilesArguments filesArguments = new FilesArguments();

        filesArguments.loadURLParams();
        Assertions.assertThat(filesArguments.getUrlParamsList()).isEmpty();
    }

    @Test
    void shouldProperlyParseYamlFile() throws Exception {
        Map<String, Map<String, Object>> yaml = FilesArguments.parseYaml("src/test/resources/test.yml");

        Assertions.assertThat(yaml.get("all")).isNotNull();
        Assertions.assertThat(yaml.get("all").get("Authorization")).isNotNull();
    }

    @Test
    void shouldLoadRefData() throws Exception {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setRefDataFile(new File("src/test/resources/refFields_with_all.yml"));
        filesArguments.setRefDataArguments(Map.of("argRefData", "argValue", "anotherArgRefData", "anotherValue"));
        filesArguments.loadRefData();
        Map<String, Object> refDataForPets = filesArguments.getRefData("/pets");
        Assertions.assertThat(refDataForPets).containsOnlyKeys("argRefData", "anotherArgRefData", "allField", "anotherAllField", "field", "name");
    }

    @Test
    void shouldLoadQueryParams() throws Exception {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setQueryFile(new File("src/test/resources/refFields_with_all.yml"));
        filesArguments.setQueryParamsArguments(Map.of("argRefData", "argValue", "anotherArgRefData", "anotherValue"));
        filesArguments.loadQueryParams();
        Map<String, Object> queryParamsForPets = filesArguments.getAdditionalQueryParamsForPath("/pets");
        Assertions.assertThat(queryParamsForPets).containsOnlyKeys("argRefData", "anotherArgRefData", "allField", "anotherAllField", "field", "name");
    }

    @Test
    void shouldLoadUrlParams() {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setParams(List.of("param1:value1", "param2:value2"));
        filesArguments.setUrlParamsArguments(Map.of("param3", "value3", "param4", "value4"));
        filesArguments.loadURLParams();
        List<String> urlParams = filesArguments.getUrlParamsList();
        Assertions.assertThat(urlParams).containsOnly("param1:value1", "param2:value2", "param3:value3", "param4:value4");
    }

    @Test
    void shouldLoadUrlParamsFromArgsOnly() {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setUrlParamsArguments(Map.of("param3", "value3", "param4", "value4"));
        filesArguments.loadURLParams();
        List<String> urlParams = filesArguments.getUrlParamsList();
        Assertions.assertThat(urlParams).containsOnly("param3:value3", "param4:value4");
    }

    @Test
    void shouldReturnEmptyUrlParamValueWhenNotSupplied() {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.loadURLParams();
        String urlParamValue = filesArguments.getUrlParam("myParam");
        Assertions.assertThat(urlParamValue).isEmpty();
    }

    @Test
    void shouldReturnUrlParamValue() {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setUrlParamsArguments(Map.of("param3", "value3", "param4", "value4"));
        filesArguments.loadURLParams();
        String urlParamValue = filesArguments.getUrlParam("param3");
        Assertions.assertThat(urlParamValue).isEqualTo("value3");
    }

    @Test
    void shouldLoadPathsOrder() {
        FilesArguments filesArguments = filesArgumentsWithProjectConfig(
                new Properties(), Set.of(), List.of("/path1", "/path2"));
        filesArguments.loadPathsOrder();
        Assertions.assertThat(filesArguments.getPathsOrder()).hasSize(2).containsExactly("/path1", "/path2");
    }

    @Test
    void shouldLoadMutators() throws Exception {
        FilesArguments filesArguments = new FilesArguments();
        filesArguments.setMutatorsFolder(new File("src/test/resources/mutators"));
        filesArguments.loadMutators();

        Assertions.assertThat(filesArguments.getMutatorsFolder()).isDirectory();
    }

    @Test
    void shouldCopyFromOtherInstanceAndFilterRemovedFields() {
        FilesArguments source = new FilesArguments();
        source.setExportRefDataFile(new File("exported-refdata.yml"));
        source.setParams(List.of("id:1"));
        source.setHeadersMap(Map.of("X-Test", "1"));
        source.setQueryParamsArguments(Map.of("q", "v"));
        source.setRefDataArguments(Map.of("r", "v"));

        FilesArguments target = new FilesArguments();
        target.copyFrom(null);
        target.copyFrom(target);
        target.copyFrom(source);

        Assertions.assertThat(target.getExportRefDataFile()).isEqualTo(new File("exported-refdata.yml"));
        Assertions.assertThat(FilesArguments.getFieldsToRemoveFromRefData(null)).isEmpty();
        Assertions.assertThat(FilesArguments.getFieldsToRemoveFromRefData(Map.of())).isEmpty();
        Assertions.assertThat(FilesArguments.getFieldsToRemoveFromRefData(
                Map.of("keep", "val", "address.city", ServiceCaller.CATS_REMOVE_FIELD, "omit", List.of("nested.drop", "legacy"))))
                .containsExactlyInAnyOrder("address#city", "nested#drop", "legacy");
        Assertions.assertThat(FilesArguments.getFieldsToRemoveFromRefData(
                Map.of("omit", "a.b, c.d")))
                .containsExactlyInAnyOrder("a#b", "c#d");

        Map<String, Map<String, Object>> scopedData = Map.of(
                "all", Map.of("globalKey", "g", "overrideKey", "fromAll", "omit", List.of("globalOmitted")),
                "/orders*", Map.of("wildcardKey", "w", "overrideKey", "fromWildcard"),
                "POST /orders*", Map.of("methodWildcardKey", "mw", "overrideKey", "fromMethodWildcard"),
                "/orders/{id}", Map.of("exactPathKey", "ep", "overrideKey", "fromExactPath"),
                "POST /orders/{id}", Map.of("exactMethodKey", "em", "overrideKey", "fromExactMethod", "omit", List.of("postOmitted"))
        );
        ReflectionTestUtils.setField(target, "refData", scopedData);
        ReflectionTestUtils.setField(target, "headers", scopedData);

        Map<String, Object> postOrders = target.getRefData("/orders/{id}", HttpMethod.POST);
        Assertions.assertThat(postOrders)
                .containsEntry("overrideKey", "fromExactMethod")
                .containsEntry("exactMethodKey", "em")
                .containsEntry("exactPathKey", "ep")
                .containsEntry("methodWildcardKey", "mw")
                .containsEntry("wildcardKey", "w")
                .containsEntry("globalKey", "g")
                .containsEntry("postOmitted", ServiceCaller.CATS_REMOVE_FIELD)
                .containsEntry("globalOmitted", ServiceCaller.CATS_REMOVE_FIELD);

        Map<String, Object> getOrders = target.getHeaders("/orders/{id}", HttpMethod.GET);
        Assertions.assertThat(getOrders)
                .containsEntry("overrideKey", "fromExactPath")
                .doesNotContainKey("exactMethodKey")
                .doesNotContainKey("methodWildcardKey");

        Assertions.assertThat(target.mergePathAndAll(null, "/orders", HttpMethod.GET)).isEmpty();
        Assertions.assertThat(target.mergePathAndAll(Map.of(), "/orders", HttpMethod.GET)).isEmpty();

        Map<String, Map<String, Object>> dotScopedRefData = Map.of(
                "POST /orders*", Map.of("shippingAddress.country", "DE"),
                "/orders", Map.of("customer#id", "c_1")
        );
        ReflectionTestUtils.setField(target, "refData", dotScopedRefData);
        Assertions.assertThat(FilesArguments.isRefDataField(target, "/orders/create", HttpMethod.POST, "shippingAddress#country")).isTrue();
        Assertions.assertThat(FilesArguments.isRefDataField(target, "/orders/create", HttpMethod.POST, "shippingAddress.country")).isTrue();
        Assertions.assertThat(FilesArguments.isRefDataField(target, "/orders/create", HttpMethod.GET, "shippingAddress#country")).isFalse();
        Assertions.assertThat(FilesArguments.isRefDataField(target, "/orders", HttpMethod.GET, "customer.id")).isTrue();
        Assertions.assertThat(FilesArguments.isRefDataField(null, "/orders", HttpMethod.GET, "customer.id")).isFalse();
    }

    @Test
    void shouldSeedFromProjectConfigAndHonorCliOverridePrecedence(@TempDir Path tempDir) throws Exception {
        Properties configFuzzProps = new Properties();
        configFuzzProps.setProperty("FuzzerA.expectedResponseCode", "403");
        configFuzzProps.setProperty("FuzzerB.expectedResponseCode", "404");

        FunctionalFlowDocument.FieldCorrelationRule configRule = new FunctionalFlowDocument.FieldCorrelationRule(
                List.of("/orders"), "type == 'A'", Map.of("priority", "LOW"), List.of());

        CatsProjectConfig projectConfig = new CatsProjectConfig(
                tempDir.resolve("cats.yml"),
                true,
                Map.of(),
                Map.of(),
                Map.of("ALL", Map.of("Authorization", "Bearer config", "X-Keep", "yes")),
                Map.of("ALL", Map.of("currency", "EUR", "region", "EU")),
                Map.of("ALL", Map.of("limit", "10", "sort", "asc")),
                Map.of("tenantId", "from-config", "version", "v1"),
                List.of(configRule),
                Map.of(),
                configFuzzProps,
                Set.of("ConfigLeak"),
                List.of("/first", "/second"));

        ConfigOptions configOptions = new ConfigOptions();
        configOptions.setProjectConfig(projectConfig);

        Path cliHeadersFile = tempDir.resolve("headers.yml");
        Files.writeString(cliHeadersFile, "all:\n  Authorization: \"Bearer file\"\n");
        Path cliCorrelations = tempDir.resolve("correlations.yml");
        Files.writeString(cliCorrelations, """
                - paths: ["/orders"]
                  when: "type == 'B'"
                  then:
                    set:
                      priority: "HIGH"
                """);

        FilesArguments filesArguments = new FilesArguments();
        ReflectionTestUtils.setField(filesArguments, "configOptions", configOptions);
        filesArguments.setHeadersFile(cliHeadersFile.toFile());
        filesArguments.setHeadersMap(Map.of("Authorization", "Bearer cli"));
        filesArguments.setRefDataArguments(Map.of("currency", "USD"));
        filesArguments.setQueryParamsArguments(Map.of("limit", "50"));
        filesArguments.setUrlParamsArguments(Map.of("tenantId", "from-cli"));
        filesArguments.setCorrelationsFile(cliCorrelations.toFile());

        filesArguments.loadConfig();

        Assertions.assertThat(filesArguments.getHeaders("/orders"))
                .containsEntry("Authorization", "Bearer cli")
                .containsEntry("X-Keep", "yes");
        Assertions.assertThat(filesArguments.getRefData("/orders"))
                .containsEntry("currency", "USD")
                .containsEntry("region", "EU");
        Assertions.assertThat(filesArguments.getAdditionalQueryParamsForPath("/orders"))
                .containsEntry("limit", "50")
                .containsEntry("sort", "asc");
        Assertions.assertThat(filesArguments.getUrlParam("tenantId")).isEqualTo("from-cli");
        Assertions.assertThat(filesArguments.getUrlParam("version")).isEqualTo("v1");
        Assertions.assertThat(filesArguments.getFuzzConfigProperties().getProperty("FuzzerA.expectedResponseCode"))
                .isEqualTo("403");
        Assertions.assertThat(filesArguments.getFuzzConfigProperties().getProperty("FuzzerB.expectedResponseCode"))
                .isEqualTo("404");
        Assertions.assertThat(filesArguments.getErrorLeaksKeywordsList()).containsExactly("ConfigLeak");
        Assertions.assertThat(filesArguments.getPathsOrder()).containsExactly("/first", "/second");
        Assertions.assertThat(filesArguments.getConfiguredCorrelations())
                .extracting(FunctionalFlowDocument.FieldCorrelationRule::when)
                .containsExactly("type == 'A'", "type == 'B'");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "GET,path.id,id,true", "GET,query.id,id,false", "GET,query.id,__cats_query_id,true", "GET,path.id,__cats_query_id,false",
            "GET,query.id,id2,false", "GET,query.level,level,true", "GET,level,level,true", "GET,path.level,level,false", "GET,query.level,level#deep,false", "POST,query.level,level,false", "POST,path.id,id,false", "POST,query.id,__cats_query_id,true", "POST,id,id,true"})
    void shouldFindParametersPinnedByLocation(HttpMethod method, String pinned, String field, boolean expected) {
        FilesArguments target = new FilesArguments();
        ReflectionTestUtils.setField(target, "refData", Map.of("/orders/{id}", Map.of(pinned, "7")));
        FuzzingData data = FuzzingData.builder().path("/orders/{id}").method(method).hasRequestBody(method == HttpMethod.POST)
                .queryParams(Set.of("id", "level")).queryParamAliases(Map.of("__cats_query_id", "id")).build();

        Assertions.assertThat(FilesArguments.isRefDataField(target, data, field)).isEqualTo(expected);
        Assertions.assertThat(FilesArguments.resolveRefDataValue(target, data, field).isPresent()).isEqualTo(expected);
        Assertions.assertThat(FilesArguments.isRefDataField(target, null, field)).isFalse();
    }
}
