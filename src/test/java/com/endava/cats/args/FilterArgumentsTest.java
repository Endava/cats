package com.endava.cats.args;

import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.fields.UserDictionaryFieldsFuzzer;
import com.endava.cats.fuzzer.headers.UserDictionaryHeadersFuzzer;
import com.endava.cats.fuzzer.http.CheckDeletedResourcesNotAvailableFuzzer;
import com.endava.cats.fuzzer.http.HappyPathFuzzer;
import com.endava.cats.http.HttpMethod;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

@QuarkusTest
class FilterArgumentsTest {

    @Inject
    FilterArguments filterArguments;

    IgnoreArguments ignoreArguments;

    CheckArguments checkArguments;

    ProcessingArguments processingArguments;

    CommandLine.Model.CommandSpec spec;

    @BeforeEach
    void setup() {
        checkArguments = new CheckArguments();
        ignoreArguments = new IgnoreArguments();
        processingArguments = new ProcessingArguments();
        ReflectionTestUtils.setField(filterArguments, "checkArguments", checkArguments);
        ReflectionTestUtils.setField(filterArguments, "processingArguments", processingArguments);
        ReflectionTestUtils.setField(filterArguments, "skipFuzzers", Collections.emptyList());
        filterArguments.setSuppliedFuzzers(Collections.emptyList());
        ReflectionTestUtils.setField(filterArguments, "addFuzzers", Collections.emptyList());
        ReflectionTestUtils.setField(filterArguments, "profile", "full");
        ReflectionTestUtils.setField(filterArguments, "customProfileFile", null);
        ReflectionTestUtils.setField(filterArguments, "skipFields", Collections.emptyList());
        ReflectionTestUtils.setField(filterArguments, "paths", Collections.emptyList());
        ReflectionTestUtils.setField(filterArguments, "fuzzersToBeRunComputed", false);
        filterArguments.setTotalCountType(FilterArguments.TotalCountType.FUZZERS);

        // Create a mock CommandSpec for testing
        CommandLine commandLine = new CommandLine(filterArguments);
        spec = commandLine.getCommandSpec();
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension", null);
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtensionMap", new HashMap<>());

        filterArguments.clearCaches();
        filterArguments.getUserArguments().words = null;
    }

    @ParameterizedTest
    @CsvSource({"checkHeaders,CheckSecurityHeadersFuzzer,RemoveFieldsFuzzer",
            "checkFields,RemoveFieldsFuzzer,CheckSecurityHeadersFuzzer",
            "checkHttp,HappyPathFuzzer,CheckSecurityHeadersFuzzer", "includeControlChars,LeadingControlCharsInHeadersFuzzer,LeadingWhitespacesInHeadersFuzzer",
            "includeEmojis,LeadingMultiCodePointEmojisInFieldsFuzzer,LeadingControlCharsInHeadersFuzzer",
            "includeWhitespaces,LeadingWhitespacesInFieldsFuzzer,LeadingControlCharsInHeadersFuzzer"})
    void shouldReturnCheckHeadersFuzzers(String argument, String matching, String notMatching) {
        ReflectionTestUtils.setField(checkArguments, argument, true);
        List<String> fuzzers = filterArguments.getFirstPhaseFuzzersForPath();

        Assertions.assertThat(fuzzers).contains(matching).doesNotContain(notMatching);
    }

    @Test
    void shouldIncludeAllFuzzers() {
        ReflectionTestUtils.setField(checkArguments, "includeControlChars", true);
        ReflectionTestUtils.setField(checkArguments, "includeEmojis", true);
        ReflectionTestUtils.setField(checkArguments, "includeWhitespaces", true);
        List<String> fuzzers = filterArguments.getFirstPhaseFuzzersForPath();

        Assertions.assertThat(fuzzers).contains("LeadingControlCharsInHeadersFuzzer", "LeadingWhitespacesInHeadersFuzzer", "LeadingMultiCodePointEmojisInFieldsFuzzer"
                , "RemoveFieldsFuzzer", "CheckSecurityHeadersFuzzer", "SingleElementArrayToScalarFieldsFuzzer",
                        "DuplicateItemsInUniqueArraysFieldsFuzzer", "FreeFormObjectFieldsFuzzer",
                        "FreeFormArrayItemsFieldsFuzzer", "Base64DecoderBoundaryFieldsFuzzer", "EncodedAuthenticationHeadersFuzzer",
                        "JsonNestingDepthFuzzer", "NumericParserBoundaryFieldsFuzzer",
                        "RegexEngineAndPatternDifferentialFieldsFuzzer", "UnicodeNormalizationDifferentialFieldsFuzzer",
                        "ContentTypeParameterDifferentialHeadersFuzzer", "CombinatorialBoundaryAndHeaderHavocFuzzer",
                        "HeadGetParityAndAuthBypassFuzzer", "PathNormalizationAclBypassFuzzer",
                        "ErrorGuidedInputRepairFuzzer", "AlternateMediaTypesFuzzer", "SemanticValidValuesFuzzer")
                .noneMatch(f -> f.endsWith("Linter"))
                .hasSize(213);
    }

    @Test
    void shouldNeverIncludeContractLintersInNormalFuzzingMode() {
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", List.of("TopLevelElementsLinter", "Linter"));
        Assertions.assertThat(filterArguments.isLinting()).isFalse();
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).isEmpty();

        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", Collections.emptyList());
        ReflectionTestUtils.setField(filterArguments, "addFuzzers", List.of("PathTagsLinter"));
        filterArguments.clearCaches();
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                .noneMatch(f -> f.endsWith("Linter"));
    }

    @Test
    void shouldReturnAllFuzzersWhenNoCheckSupplied() {
        List<String> fuzzers = filterArguments.getFirstPhaseFuzzersForPath();

        Assertions.assertThat(fuzzers).contains("CheckSecurityHeadersFuzzer", "HappyPathFuzzer", "RemoveFieldsFuzzer");
    }

    @Test
    void shouldNotReturnContractFuzzersWhenIgnoredSupplied() {
        ReflectionTestUtils.setField(ignoreArguments, "ignoreResponseCodes", List.of("2xx"));

        List<String> fuzzers = filterArguments.getFirstPhaseFuzzersForPath();

        Assertions.assertThat(fuzzers).contains("CheckSecurityHeadersFuzzer", "HappyPathFuzzer", "RemoveFieldsFuzzer")
                .doesNotContain("TopLevelElementsLinter");
    }

    @Test
    void shouldNotReturnContractFuzzersWhenBlackbox() {
        ReflectionTestUtils.setField(ignoreArguments, "blackbox", true);

        List<String> fuzzers = filterArguments.getFirstPhaseFuzzersForPath();

        Assertions.assertThat(fuzzers).contains("CheckSecurityHeadersFuzzer", "HappyPathFuzzer", "RemoveFieldsFuzzer")
                .doesNotContain("TopLevelElementsLinter");
    }

    @Test
    void shouldRemoveSkippedFuzzers() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzers", List.of("VeryLarge", "SecurityHeaders", "Jumbo"));
        List<String> fuzzers = filterArguments.getFirstPhaseFuzzersForPath();

        Assertions.assertThat(fuzzers).contains("HappyPathFuzzer", "RemoveFieldsFuzzer")
                .doesNotContain("CheckSecurityHeadersFuzzer", "VeryLargeStringsInFieldsFuzzer", "Jumbo");

    }

    @Test
    void shouldOnlyIncludeSuppliedFuzzers() {
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", List.of("VeryLarge", "SecurityHeaders", "Jumbo"));
        List<String> fuzzers = filterArguments.getFirstPhaseFuzzersForPath();

        Assertions.assertThat(fuzzers).doesNotContain("TopLevelElementsLinter", "HappyPathFuzzer", "RemoveFieldsFuzzer", "Jumbo")
                .containsOnly("CheckSecurityHeadersFuzzer", "VeryLargeStringsInFieldsFuzzer", "VeryLargeUnicodeStringsInFieldsFuzzer", "VeryLargeUnicodeStringsInHeadersFuzzer", "VeryLargeStringsInHeadersFuzzer",
                        "VeryLargeDecimalsInNumericFieldsFuzzer", "VeryLargeIntegersInNumericFieldsFuzzer");
    }

    @Test
    void shouldExcludeTraceFromDefaultHttpMethods() {
        List<HttpMethod> httpMethods = new FilterArguments().getHttpMethods();

        Assertions.assertThat(httpMethods)
                .containsExactly(HttpMethod.POST, HttpMethod.PUT, HttpMethod.GET, HttpMethod.DELETE, HttpMethod.PATCH, HttpMethod.HEAD, HttpMethod.OPTIONS)
                .doesNotContain(HttpMethod.TRACE);
    }

    @Test
    void shouldFilterOutBodyAndNonDiscoveryFuzzersForOptionsOnlyPath() {
        List<String> optionsFuzzers = filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Set.of(HttpMethod.OPTIONS), "/items")
                .stream()
                .map(Object::toString)
                .toList();

        Assertions.assertThat(optionsFuzzers)
                .contains("HappyPathFuzzer", "CheckSecurityHeadersFuzzer")
                .doesNotContain("RemoveFieldsFuzzer", "PutIdempotencyFuzzer", "RandomResourcesFuzzer", "DummyRequestFuzzer");
    }

    @Test
    void shouldReturnExplicitlySelectedHttpMethods() {
        FilterArguments arguments = new FilterArguments();
        arguments.setHttpMethods(List.of(HttpMethod.GET, HttpMethod.TRACE));

        Assertions.assertThat(arguments.getHttpMethods()).containsExactly(HttpMethod.GET, HttpMethod.TRACE);
        Assertions.assertThat(arguments.isHttpMethodSupplied(HttpMethod.TRACE)).isTrue();
    }

    @Test
    void shouldReturnAllRegisteredFuzzers() {
        Assertions.assertThat(filterArguments.getAllRegisteredFuzzers()).hasSize(300);
    }

    @Test
    void shouldReturnEmptySkippedPaths() {
        Assertions.assertThat(filterArguments.getSkipPaths()).isEmpty();
    }

    @Test
    void shouldReturnEmptyPaths() {
        Assertions.assertThat(filterArguments.getPaths()).isEmpty();
    }

    @Test
    void shouldReturnEmptyOnlyOperationIds() {
        Assertions.assertThat(filterArguments.getOperationIds()).isEmpty();
    }

    @Test
    void shouldReturnEmptySkipOperationIds() {
        Assertions.assertThat(filterArguments.getSkipOperationIds()).isEmpty();
    }

    @Test
    void shouldSetAllFuzzersToCustomFuzzer() {
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", List.of("VeryLarge", "SecurityHeaders", "Jumbo"));
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).contains("VeryLargeUnicodeStringsInFieldsFuzzer");
        filterArguments.clearCaches();
        filterArguments.customFilter("FunctionalFlowFuzzer");
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).doesNotContain("VeryLargeUnicodeStringsInFieldsFuzzer");
    }

    @Test
    void shouldOnlyReturnUserDictionaryFuzzersWhenWordsSupplied() {
        filterArguments.getUserArguments().setWords(new File("src/test/resources/headers/yml"));
        List<String> fuzzerList = filterArguments.getFirstPhaseFuzzersForPath();

        Assertions.assertThat(fuzzerList).containsOnly(UserDictionaryFieldsFuzzer.class.getSimpleName(), UserDictionaryHeadersFuzzer.class.getSimpleName());
    }

    @Test
    void shouldNotGetFuzzersWhenAllFuzzersPopulated() {
        HappyPathFuzzer happyPathFuzzer = new HappyPathFuzzer(null);
        filterArguments.allCatsFuzzers.add(happyPathFuzzer);

        Assertions.assertThat(filterArguments.getAllRegisteredFuzzers()).containsOnly(happyPathFuzzer);
    }

    @Test
    void shouldNotGetFuzzersToBeRunWhenPopulated() {
        filterArguments.fuzzersToBeRun.add("HappyPathFuzzer");
        ReflectionTestUtils.setField(filterArguments, "fuzzersToBeRunComputed", true);

        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).containsOnly("HappyPathFuzzer");
    }

    @Test
    void shouldNotAddSecondPhaseFuzzersInFirstPhase() {
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                .doesNotContain("CheckDeletedResourcesNotAvailableFuzzer", "CheckReadsStillWorkFuzzer");
    }

    @Test
    void shouldNotAddFirstPhaseFuzzersInSecondPhase() {
        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).extracting(Object::toString)
                .containsExactlyInAnyOrder("CheckDeletedResourcesNotAvailableFuzzer", "CheckReadsStillWorkFuzzer",
                        "CrossParentResourceIsolationFuzzer", "CreatedResourceLocationFuzzer", "UpdateReadConsistencyFuzzer",
                        "ConditionalEtagFuzzer", "PutIdempotencyFuzzer", "MisleadingCreatePutFuzzer",
                        "PartialUpdatePutFuzzer", "PatchOmittedFieldsClobberFuzzer",
                        "RejectedUpdateSideEffectsFuzzer", "FilterParameterHonoredFuzzer",
                        "AuthenticatedRejectedAsAnonymousFuzzer", "ResourceExistenceLeakageFuzzer",
                        "AnonymousAccessWhereDeniedFuzzer");
    }

    @ParameterizedTest
    @CsvSource({"CheckDeletedResourcesNotAvailableFuzzer", "CheckDeletedResourcesNotAvailable", "CheckDeleted"})
    void shouldMatchSuppliedSecondPhaseFuzzersLikeFirstPhaseFuzzers(String suppliedName) {
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", List.of("HappyPath", suppliedName));

        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).singleElement().isInstanceOf(CheckDeletedResourcesNotAvailableFuzzer.class);
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).contains("HappyPathFuzzer")
                .doesNotContain("CheckDeletedResourcesNotAvailableFuzzer");
    }

    @Test
    void shouldNotReturnSecondPhaseFuzzersWhenNotSupplied() {
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", List.of("HappyPath"));

        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"CheckDeletedResourcesNotAvailableFuzzer", "CheckDeletedResourcesNotAvailable"})
    void shouldSkipSecondPhaseFuzzersLikeFirstPhaseFuzzers(String skippedName) {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzers", List.of(skippedName));

        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).extracting(Object::toString)
                .contains("CheckReadsStillWorkFuzzer").doesNotContain("CheckDeletedResourcesNotAvailableFuzzer");
    }

    @Test
    void shouldRespectHttpCategoryForSecondPhaseFuzzers() {
        checkArguments.setCheckFields(true);
        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).isEmpty();

        checkArguments.setCheckHttp(true);
        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).hasSize(15);
    }

    @Test
    void shouldNotCarrySecondPhaseSelectionIntoLintMode() {
        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).isNotEmpty();
        filterArguments.customFilter("Linter");
        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).isEmpty();
    }

    @Test
    void shouldReturnEmptySecondPhaseWhenSpecialFuzzer() {
        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).hasSize(15);
        filterArguments.customFilter("FunctionalFlowFuzzer");
        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers()).isEmpty();
    }

    @Test
    void shouldOnlyReturnSpecialFuzzer() {
        filterArguments.customFilter("FunctionalFlowFuzzer");
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).containsOnly("FunctionalFlowFuzzer");
    }

    @Test
    void shouldHave4FieldTypes() {
        Assertions.assertThat(FilterArguments.FieldType.values()).hasSize(4);
    }

    @Test
    void shouldHave16FieldFormats() {
        Assertions.assertThat(FilterArguments.FormatType.values()).hasSize(16);
    }

    @Test
    void shouldReturnSkippedFields() {
        ReflectionTestUtils.setField(filterArguments, "skipFields", List.of("field1", "field2"));

        List<String> skipFields = filterArguments.getSkipFields();
        Assertions.assertThat(skipFields).containsOnly("field1", "field2");
    }

    @Test
    void shouldReturnSkippedFieldsForAllFuzzers() {
        ReflectionTestUtils.setField(filterArguments, "skipFields", List.of("field1", "!field2", "address.city"));

        List<String> skipFields = filterArguments.getSkipFields();
        List<String> skipFieldsForAllFuzzers = filterArguments.getSkipFieldsToBeSkippedForAllFuzzers();
        Assertions.assertThat(skipFields).containsOnly("field1", "field2", "address#city");
        Assertions.assertThat(skipFieldsForAllFuzzers).containsOnly("field1", "field2", "address#city");
    }

    @Test
    void shouldReturnEmptySkipFields() {
        Assertions.assertThat(filterArguments.getSkipFields()).isEmpty();
    }

    @Test
    void shouldReturnEmptySkipHeaders() {
        Assertions.assertThat(filterArguments.getSkipHeaders()).isEmpty();
    }

    @Test
    void shouldNotFilter() {
        Paths paths = new Paths();
        paths.addPathItem("/path1", new PathItem());
        paths.addPathItem("/path2", new PathItem());
        OpenAPI openAPI = Mockito.mock(OpenAPI.class);
        Mockito.when(openAPI.getPaths()).thenReturn(paths);

        List<String> filteredPaths = filterArguments.getPathsToRun(openAPI);
        Assertions.assertThat(filteredPaths).containsOnly("/path1", "/path2");
    }

    @Test
    void shouldCachePathsToRun() {
        Paths paths = new Paths();
        paths.addPathItem("/path1", new PathItem());
        paths.addPathItem("/path11", new PathItem());
        paths.addPathItem("/path2", new PathItem());
        ReflectionTestUtils.setField(filterArguments, "paths", List.of("/path1"));

        OpenAPI openAPI = Mockito.mock(OpenAPI.class);
        Mockito.when(openAPI.getPaths()).thenReturn(paths);

        List<String> filteredPaths = filterArguments.getPathsToRun(openAPI);
        Assertions.assertThat(filteredPaths).containsOnly("/path1");
        ReflectionTestUtils.setField(filterArguments, "paths", List.of("/path1", "/path11", "/path2"));

        List<String> secondTimeFilteredPaths = filterArguments.getPathsToRun(openAPI);
        Assertions.assertThat(secondTimeFilteredPaths).containsOnly("/path1");

        filterArguments.pathsToInclude.clear();
        List<String> thirdTimeFilteredPaths = filterArguments.getPathsToRun(openAPI);
        Assertions.assertThat(thirdTimeFilteredPaths).containsOnly("/path1", "/path11", "/path2");
    }

    @Test
    void shouldOnlyIncludeSuppliedPaths() {
        Paths paths = new Paths();
        paths.addPathItem("/path1", new PathItem());
        paths.addPathItem("/path11", new PathItem());
        paths.addPathItem("/path2", new PathItem());
        ReflectionTestUtils.setField(filterArguments, "paths", List.of("/path1"));

        OpenAPI openAPI = Mockito.mock(OpenAPI.class);
        Mockito.when(openAPI.getPaths()).thenReturn(paths);

        List<String> filteredPaths = filterArguments.getPathsToRun(openAPI);
        Assertions.assertThat(filteredPaths).containsOnly("/path1");
    }

    @Test
    void shouldExcludeSkipPaths() {
        Paths paths = new Paths();
        paths.addPathItem("/path1", new PathItem());
        paths.addPathItem("/path2", new PathItem());
        ReflectionTestUtils.setField(filterArguments, "skipPaths", List.of("/path1"));

        OpenAPI openAPI = Mockito.mock(OpenAPI.class);
        Mockito.when(openAPI.getPaths()).thenReturn(paths);

        List<String> filteredPaths = filterArguments.getPathsToRun(openAPI);
        Assertions.assertThat(filteredPaths).containsOnly("/path2");
    }

    @ParameterizedTest
    @CsvSource({"/path1*,/path11", "/path2*,/path2", "*path3,/another-path3", "*another*,/another-path3"})
    void shouldIncludeWildcard(String wildcardPattern, String result) {
        Paths paths = new Paths();
        paths.addPathItem("/path11", new PathItem());
        paths.addPathItem("/path2", new PathItem());
        paths.addPathItem("/another-path3", new PathItem());
        ReflectionTestUtils.setField(filterArguments, "paths", List.of(wildcardPattern));

        OpenAPI openAPI = Mockito.mock(OpenAPI.class);
        Mockito.when(openAPI.getPaths()).thenReturn(paths);

        List<String> filteredPaths = filterArguments.getPathsToRun(openAPI);
        Assertions.assertThat(filteredPaths).containsOnly(result);
    }

    @Test
    void shouldHaveDefaultHttpMethods() {
        Assertions.assertThat(filterArguments.isHttpMethodSupplied(HttpMethod.POST)).isTrue();
        Assertions.assertThat(filterArguments.isHttpMethodSupplied(HttpMethod.BIND)).isFalse();
    }

    @Test
    void shouldReturnFuzzersAsClasses() {
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersAsFuzzers()).hasSize(186);
    }

    @Test
    void shouldNotReturnAllFuzzers() {
        Set<HttpMethod> httpMethods = Set.of(HttpMethod.GET);
        List<Fuzzer> filteredFuzzers = filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(httpMethods, "");
        int allFuzzersSize = filterArguments.getFirstPhaseFuzzersAsFuzzers().size();
        int filteredSize = filteredFuzzers.size();
        Assertions.assertThat(filteredSize).isNotEqualTo(allFuzzersSize);
    }

    @Test
    void shouldReturnAllFuzzers() {
        Set<HttpMethod> httpMethods = Set.of(HttpMethod.GET, HttpMethod.POST);
        List<Fuzzer> filteredFuzzers = filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(httpMethods, "");
        int allFuzzersSize = filterArguments.getFirstPhaseFuzzersAsFuzzers().size();
        Assertions.assertThat(filteredFuzzers).hasSize(allFuzzersSize);
    }

    @Test
    void shouldSkipHttpMethods() {
        List<HttpMethod> skipped = List.of(HttpMethod.DELETE);
        filterArguments.setSkippedHttpMethods(skipped);

        Assertions.assertThat(filterArguments.getHttpMethods()).doesNotContain(HttpMethod.DELETE);
    }

    @Test
    void shouldCountTotalFuzzers() {
        Assertions.assertThat(filterArguments.getTotalFuzzers()).isEqualTo(201);

        ReflectionTestUtils.setField(checkArguments, "includeWhitespaces", true);
        ReflectionTestUtils.setField(checkArguments, "includeEmojis", true);
        ReflectionTestUtils.setField(checkArguments, "includeControlChars", true);
        try {
            Assertions.assertThat(filterArguments.getTotalFuzzers()).isEqualTo(228);
        } finally {
            ReflectionTestUtils.setField(checkArguments, "includeWhitespaces", false);
            ReflectionTestUtils.setField(checkArguments, "includeEmojis", false);
            ReflectionTestUtils.setField(checkArguments, "includeControlChars", false);
        }
    }

    @Test
    void shouldCountTotalLinters() {
        Assertions.assertThat(filterArguments.getTotalLinters()).isEqualTo(68);
    }

    @ParameterizedTest
    @CsvSource({"ALL,269", "FUZZERS,201", "LINTERS,68"})
    void shouldCountBaseOnCountType(FilterArguments.TotalCountType countType, int expectedCount) {
        filterArguments.setTotalCountType(countType);
        Assertions.assertThat(filterArguments.getTotalFuzzersOrLinters()).isEqualTo(expectedCount);
    }

    @Test
    void shouldHandleTemplatedWildcardInSkipPathFuzzersWithoutPatternSyntaxException() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzers", List.of("/users/{id}/*=HappyPath"));

        List<Fuzzer> filtered = filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(
                Set.of(HttpMethod.GET), "/users/{id}/orders");

        Assertions.assertThat(filtered)
                .noneMatch(fuzzer -> fuzzer.toString().contains("HappyPath"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET=ControlChars|GET|/pets|ControlChars",
            "GET=ControlChars|DELETE|/pets|''",
            "get=ControlChars;Emojis|GET|/orders|ControlChars;Emojis",
            "DELETE /users/*=ControlChars|DELETE|/users/{id}|ControlChars",
            "DELETE /users/*=ControlChars|DELETE|/orders/{id}|''",
            "DELETE /users/*=ControlChars|GET|/users/{id}|''",
            "PATCH /users/{id}=ControlChars|PATCH|/users/{id}|ControlChars",
            "/users/*=ControlChars|GET|/users/{id}|''",
            "ControlChars|GET|/users/{id}|''"
    })
    void shouldReturnFuzzersToSkipForMethodScopedEntries(String entry, HttpMethod method, String path, String expected) {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzers", List.of(entry));

        List<String> skipped = filterArguments.getFuzzersToSkipForOperation(method, path);

        Assertions.assertThat(skipped)
                .containsExactlyElementsOf(expected.isEmpty() ? List.of() : List.of(expected.split(";")));
    }

    @Test
    void shouldParseMethodScopedSkipFuzzersThroughPicocliAlongsideGlobalAndPathEntries() {
        ReflectionTestUtils.setField(filterArguments, "skipPathFuzzers", new HashMap<>());
        new CommandLine(filterArguments).parseArgs(
                "--skipFuzzers", "GET=HappyPath,DELETE=HappyPath;Jumbo,RandomResources,/users/*=VeryLarge");

        Assertions.assertThat(filterArguments.getSkipFuzzers()).containsExactly("RandomResources");
        Assertions.assertThat(filterArguments.getFuzzersToSkipForOperation(HttpMethod.GET, "/users/{id}"))
                .containsExactly("HappyPath");
        Assertions.assertThat(filterArguments.getFuzzersToSkipForOperation(HttpMethod.DELETE, "/users/{id}"))
                .containsExactly("HappyPath", "Jumbo");
        Assertions.assertThat(filterArguments.getFuzzersToSkipForOperation(HttpMethod.POST, "/users/{id}")).isEmpty();
    }

    @Test
    void shouldNotSkipFuzzersForWholePathWhenEntryIsMethodScoped() {
        ReflectionTestUtils.setField(filterArguments, "skipPathFuzzers", new HashMap<>());
        ReflectionTestUtils.setField(filterArguments, "skipFuzzers", List.of("GET=HappyPath", "GET /users/*=HappyPath"));

        List<Fuzzer> filtered = filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(
                Set.of(HttpMethod.GET, HttpMethod.POST), "/users/{id}");

        Assertions.assertThat(filtered).anyMatch(HappyPathFuzzer.class::isInstance);
    }

    @Test
    void shouldParseSkipFuzzersForExtension() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension",
                List.of("x-public-endpoint=true:BypassAuthentication,RemoveAuthHeaders"));

        var result = filterArguments.getSkipFuzzersForExtension();

        Assertions.assertThat(result).containsKey("x-public-endpoint");
        Assertions.assertThat(result.get("x-public-endpoint")).containsKey("true");
        Assertions.assertThat(result.get("x-public-endpoint").get("true"))
                .containsExactly("BypassAuthentication", "RemoveAuthHeaders");
    }

    @Test
    void shouldParseMultipleSkipFuzzersForExtension() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension",
                List.of("x-public-endpoint=true:BypassAuthentication", "x-auth-required=false:RemoveAuthHeaders"));

        var result = filterArguments.getSkipFuzzersForExtension();

        Assertions.assertThat(result).containsKeys("x-public-endpoint", "x-auth-required");
        Assertions.assertThat(result.get("x-public-endpoint").get("true")).containsExactly("BypassAuthentication");
        Assertions.assertThat(result.get("x-auth-required").get("false")).containsExactly("RemoveAuthHeaders");
    }

    @Test
    void shouldParseSkipFuzzersForExtensionThroughPicocliWithoutSplittingFuzzerCommaList() {
        new CommandLine(filterArguments).parseArgs(
                "--skipFuzzersForExtension",
                "x-public=true:BypassAuthentication,RemoveAuthHeaders,x-internal=yes:HappyPath");

        var result = filterArguments.getSkipFuzzersForExtension();

        Assertions.assertThat(result).containsKeys("x-public", "x-internal");
        Assertions.assertThat(result.get("x-public").get("true"))
                .containsExactly("BypassAuthentication", "RemoveAuthHeaders");
        Assertions.assertThat(result.get("x-internal").get("yes"))
                .containsExactly("HappyPath");
    }

    @Test
    void shouldReturnEmptyMapWhenNoSkipFuzzersForExtension() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension", null);

        var result = filterArguments.getSkipFuzzersForExtension();

        Assertions.assertThat(result).isEmpty();
    }

    @Test
    void shouldGetFuzzersToSkipForOperationExtensions() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension",
                List.of("x-public-endpoint=true:BypassAuthentication,RemoveAuthHeaders"));

        var extensions = new HashMap<String, Object>();
        extensions.put("x-public-endpoint", "true");
        extensions.put("x-cats-skip-linters", List.of("PathPluralsLinter", "RecommendedHttpCodesLinter"));

        var result = filterArguments.getFuzzersToSkipForOperationExtensions(extensions);

        Assertions.assertThat(result).containsExactlyInAnyOrder(
                "BypassAuthentication", "RemoveAuthHeaders", "PathPluralsLinter", "RecommendedHttpCodesLinter");
    }

    @Test
    void shouldReturnEmptyListWhenExtensionValueDoesNotMatch() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension",
                List.of("x-public-endpoint=true:BypassAuthentication"));

        var extensions = new HashMap<String, Object>();
        extensions.put("x-public-endpoint", "false");

        var result = filterArguments.getFuzzersToSkipForOperationExtensions(extensions);

        Assertions.assertThat(result).isEmpty();
    }

    @Test
    void shouldReturnEmptyListWhenNoExtensions() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension",
                List.of("x-public-endpoint=true:BypassAuthentication"));

        var result = filterArguments.getFuzzersToSkipForOperationExtensions(null);

        Assertions.assertThat(result).isEmpty();
    }

    @Test
    void shouldReturnEmptyListWhenEmptyExtensions() {
        ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension",
                List.of("x-public-endpoint=true:BypassAuthentication"));

        var result = filterArguments.getFuzzersToSkipForOperationExtensions(Collections.emptyMap());

        Assertions.assertThat(result).isEmpty();
    }

    @Test
    void shouldApplySecurityProfile() {
        ReflectionTestUtils.setField(filterArguments, "profile", "security");

        filterArguments.applyProfile(spec);

        List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
        Assertions.assertThat(suppliedFuzzers)
                .contains("SqlInjectionInStringFields", "MassAssignment", "BypassAuthentication");
    }

    @Test
    void shouldApplyQuickProfile() {
        ReflectionTestUtils.setField(filterArguments, "profile", "quick");

        filterArguments.applyProfile(spec);

        List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
        Assertions.assertThat(suppliedFuzzers)
                .contains("HappyPath", "OnlyRequiredFields", "RemoveFields", "NullValuesInFields");
    }

    @Test
    void shouldApplyFullProfileWithoutFiltering() {
        ReflectionTestUtils.setField(filterArguments, "profile", "full");
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", null);

        filterArguments.applyProfile(spec);

        List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
        Assertions.assertThat(suppliedFuzzers).isNullOrEmpty();
    }

    @Test
    void shouldUseUserFuzzersWhenBothProfileAndFuzzersSupplied() {
        ReflectionTestUtils.setField(filterArguments, "profile", "security");
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers",
                List.of("SqlInjectionInStringFieldsFuzzer", "HappyPathFuzzer"));

        filterArguments.applyProfile(spec);

        List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
        Assertions.assertThat(suppliedFuzzers)
                .containsExactlyInAnyOrder("SqlInjectionInStringFieldsFuzzer", "HappyPathFuzzer")
                .hasSize(2);
        Assertions.assertThat(filterArguments.isProfileIgnored()).isTrue();
        Assertions.assertThat(filterArguments.getEffectiveProfile()).isEqualTo("custom");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "security|MultipartDuplicateParts;MultipartOversizedFile;MultipartHostileFileNames",
            "quick|MultipartEmptyFile",
            "compliance|MultipartOversizedFile",
            "ci|MultipartMalformedBoundary;MultipartMissingPartHeaders;MultipartEmptyFile;MultipartHostileFileNames",
            "crash|MultipartDuplicateParts;MultipartMalformedBoundary;MultipartMissingPartHeaders;MultipartEmptyFile",
            "coverage|''",
            "health-check|''",
            "type-coercion|''",
            "full|MultipartDuplicateParts;MultipartMalformedBoundary;MultipartMissingPartHeaders;MultipartEmptyFile;MultipartOversizedFile;MultipartHostileFileNames"
    })
    void shouldSelectMultipartFuzzersThroughProfile(String profile, String expected) {
        try {
            ReflectionTestUtils.setField(filterArguments, "profile", profile);
            ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", null);

            filterArguments.applyProfile(spec);

            Assertions.assertThat(multipartFuzzerNames()).containsExactlyInAnyOrderElementsOf(
                    expected.isEmpty() ? List.of() : List.of(expected.split(";")));
        } finally {
            ReflectionTestUtils.setField(filterArguments, "profile", "full");
        }
    }

    @Test
    void shouldSelectMultipartFuzzersSuppliedExplicitly() {
        List<String> multipartFuzzers = List.of("MultipartDuplicateParts", "MultipartMalformedBoundary", "MultipartMissingPartHeaders",
                "MultipartEmptyFile", "MultipartOversizedFile", "MultipartHostileFileNames");
        try {
            ReflectionTestUtils.setField(filterArguments, "profile", "quick");
            ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", multipartFuzzers);

            filterArguments.applyProfile(spec);

            Assertions.assertThat(multipartFuzzerNames()).containsExactlyInAnyOrderElementsOf(multipartFuzzers);
            Assertions.assertThat(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Set.of(HttpMethod.POST), "/upload"))
                    .map(fuzzer -> fuzzer.toString().replaceFirst("Fuzzer$", "")).containsExactlyInAnyOrderElementsOf(multipartFuzzers);
        } finally {
            ReflectionTestUtils.setField(filterArguments, "profile", "full");
        }
    }

    private List<String> multipartFuzzerNames() {
        return filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Set.of(HttpMethod.POST), "/upload").stream()
                .map(fuzzer -> fuzzer.toString().replaceFirst("Fuzzer$", ""))
                .filter(name -> name.startsWith("Multipart"))
                .toList();
    }

    @Test
    void shouldThrowExceptionForInvalidProfile() {
        ReflectionTestUtils.setField(filterArguments, "profile", "non-existent-profile");

        Assertions.assertThatThrownBy(() -> filterArguments.applyProfile(spec))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("Profile 'non-existent-profile' not found");
    }

    @Test
    void shouldLoadCustomProfileFile() throws Exception {
        String customProfileContent = """
                profiles:
                  custom-test:
                    description: "Custom test profile"
                    fuzzers:
                      - HappyPathFuzzer
                      - RemoveFieldsFuzzer
                """;

        Path tempFile = Files.createTempFile("custom-profile", ".yml");
        Files.writeString(tempFile, customProfileContent);

        try {
            ReflectionTestUtils.setField(filterArguments, "profile", "custom-test");
            ReflectionTestUtils.setField(filterArguments, "customProfileFile", tempFile);

            filterArguments.applyProfile(spec);

            List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
            Assertions.assertThat(suppliedFuzzers)
                    .containsExactlyInAnyOrder("HappyPathFuzzer", "RemoveFieldsFuzzer");
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void shouldNotThrowIllegalArgumentWhenPathsNotSupplied() {
        Assertions.assertThatNoException().isThrownBy(() -> filterArguments.validateValidPaths(null));
    }

    @Test
    void shouldThrowIllegalArgumentExceptionWhenPathNotExistsInOpenAPI() {
        filterArguments.setPaths(List.of("/non-existent-path"));
        OpenAPI openApi = Mockito.mock(OpenAPI.class);
        Paths paths = Mockito.mock(Paths.class);
        Mockito.when(paths.containsKey("/non-existent-path")).thenReturn(false);
        Mockito.when(paths.keySet()).thenReturn(Set.of("/api/pets", "/api/dogs"));
        Mockito.when(openApi.getPaths()).thenReturn(paths);
        Assertions.assertThatThrownBy(() -> filterArguments.validateValidPaths(openApi))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No paths available to run. Use 'cats list -p -c api.yml' to list available paths");
    }

    @Test
    void shouldNotThrowExceptionWhenPathExists() {
        filterArguments.setPaths(List.of("/api/pets"));
        OpenAPI openApi = Mockito.mock(OpenAPI.class);
        Paths paths = Mockito.mock(Paths.class);
        Mockito.when(paths.containsKey("/api/pets")).thenReturn(true);
        Mockito.when(paths.keySet()).thenReturn(Set.of("/api/pets"));
        Mockito.when(openApi.getPaths()).thenReturn(paths);
        Assertions.assertThatNoException().isThrownBy(() -> filterArguments.validateValidPaths(openApi));
    }

    @Test
    void shouldNotThrowExceptionWhenWildcardPathMatchesContractPaths() {
        filterArguments.setPaths(List.of("/api/pets*"));
        OpenAPI openApi = Mockito.mock(OpenAPI.class);
        Paths paths = Mockito.mock(Paths.class);
        Mockito.when(paths.keySet()).thenReturn(Set.of("/api/pets", "/api/pets/{petId}", "/api/dogs"));
        Mockito.when(paths.containsKey("/api/pets")).thenReturn(true);
        Mockito.when(paths.containsKey("/api/pets/{petId}")).thenReturn(true);
        Mockito.when(openApi.getPaths()).thenReturn(paths);
        Assertions.assertThatNoException().isThrownBy(() -> filterArguments.validateValidPaths(openApi));
    }

    @Test
    void shouldThrowExceptionWhenWildcardPathMatchesNothingInContract() {
        filterArguments.setPaths(List.of("/api/xyz*"));
        OpenAPI openApi = Mockito.mock(OpenAPI.class);
        Paths paths = Mockito.mock(Paths.class);
        Mockito.when(paths.keySet()).thenReturn(Set.of("/api/pets", "/api/dogs"));
        Mockito.when(openApi.getPaths()).thenReturn(paths);
        Assertions.assertThatThrownBy(() -> filterArguments.validateValidPaths(openApi))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No paths available to run. Use 'cats list -p -c api.yml' to list available paths");
    }

    @Test
    void shouldApplyHealthCheckProfile() {
        ReflectionTestUtils.setField(filterArguments, "profile", "health-check");

        filterArguments.applyProfile(spec);

        List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
        Assertions.assertThat(suppliedFuzzers)
                .containsExactly("HappyPath")
                .hasSize(1);
    }

    @Test
    void shouldUseNormalProfile() {
        ReflectionTestUtils.setField(filterArguments, "profile", "quick");

        filterArguments.applyProfile(spec);

        List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
        Assertions.assertThat(suppliedFuzzers)
                .contains("HappyPath", "RemoveFields", "NullElementsInArrayFields", "BypassAuthentication")
                .hasSizeGreaterThan(10);
    }

    @Test
    void shouldPrioritizeFuzzerOverProfile() {
        ReflectionTestUtils.setField(filterArguments, "profile", "security");
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", List.of("HappyPathFuzzer"));

        filterArguments.applyProfile(spec);

        List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
        Assertions.assertThat(suppliedFuzzers)
                .containsExactly("HappyPathFuzzer")
                .hasSize(1);
    }

    @Test
    void shouldApplyProfileWhenNoFuzzerSupplied() {
        ReflectionTestUtils.setField(filterArguments, "profile", "security");
        ReflectionTestUtils.setField(filterArguments, "suppliedFuzzers", null);

        filterArguments.applyProfile(spec);

        List<String> suppliedFuzzers = (List<String>) ReflectionTestUtils.getField(filterArguments, "suppliedFuzzers");
        Assertions.assertThat(suppliedFuzzers)
                .isNotEmpty()
                .contains("HappyPath", "OnlyRequiredFields", "SqlInjectionInStringFields", "MassAssignment")
                .doesNotContain("BooleanStringInBooleanFields");
    }

    @Test
    void shouldAddFuzzersOnTopOfProfileAndPreserveProfileStatus() {
        new CommandLine(filterArguments).parseArgs(
                "--profile", "health-check", "--addFuzzers", "RemoveFields,CheckDeletedResourcesNotAvailable,HappyPath");

        filterArguments.applyProfile(spec);

        Assertions.assertThat(filterArguments.isProfileIgnored()).isFalse();
        Assertions.assertThat(filterArguments.getEffectiveProfile()).isEqualTo("health-check");
        Assertions.assertThat(filterArguments.getSuppliedFuzzers())
                .containsExactly("HappyPath", "RemoveFields", "CheckDeletedResourcesNotAvailable");
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                .containsExactlyInAnyOrder("HappyPathFuzzer", "RemoveFieldsFuzzer");
        Assertions.assertThat(filterArguments.getSecondPhaseFuzzers())
                .singleElement().isInstanceOf(CheckDeletedResourcesNotAvailableFuzzer.class);
    }

    @Test
    void shouldAllowSkipFuzzersToExcludeProfileAndAddedFuzzers() {
        new CommandLine(filterArguments).parseArgs(
                "--profile", "health-check",
                "--addFuzzer", "RemoveFields,OnlyRequiredFields",
                "--skipFuzzers", "RemoveFields");

        filterArguments.applyProfile(spec);

        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                .containsExactlyInAnyOrder("HappyPathFuzzer", "OnlyRequiredFieldsFuzzer")
                .doesNotContain("RemoveFieldsFuzzer");
    }

    @Test
    void shouldKeepAllFuzzersEnabledWhenAddFuzzersUsedWithFullProfile() {
        new CommandLine(filterArguments).parseArgs("--profile", "full", "--addFuzzers", "RemoveFields");

        filterArguments.applyProfile(spec);

        Assertions.assertThat(filterArguments.getSuppliedFuzzers()).isEmpty();
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).hasSizeGreaterThan(100);
    }

    @Test
    void shouldMergeAddFuzzersWithExplicitFuzzersWhenBothSupplied() {
        new CommandLine(filterArguments).parseArgs(
                "--profile", "security",
                "--fuzzers", "HappyPath",
                "--addFuzzers", "RemoveFields,HappyPath");

        filterArguments.applyProfile(spec);

        Assertions.assertThat(filterArguments.isProfileIgnored()).isTrue();
        Assertions.assertThat(filterArguments.getSuppliedFuzzers()).containsExactly("HappyPath", "RemoveFields");
    }

    @Test
    void shouldApplyExtendedProfileFromCustomProfileFileAndAddFuzzers() throws Exception {
        Path tempFile = Files.createTempFile("extended-profile", ".yml");
        Files.writeString(tempFile, """
                profiles:
                  payment-smoke:
                    description: "Extended health check"
                    extends: health-check
                    fuzzers:
                      - OnlyRequiredFields
                """);
        try {
            new CommandLine(filterArguments).parseArgs(
                    "--profileFile", tempFile.toString(),
                    "--profile", "payment-smoke",
                    "--addFuzzers", "RemoveFields");

            filterArguments.applyProfile(spec);

            Assertions.assertThat(filterArguments.getSuppliedFuzzers())
                    .containsExactly("HappyPath", "OnlyRequiredFields", "RemoveFields");
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void shouldThrowParameterExceptionWhenProfileFileHasInvalidExtendsOrIsMissing() throws Exception {
        Path missingFile = Path.of("does-not-exist-profiles.yml");
        ReflectionTestUtils.setField(filterArguments, "customProfileFile", missingFile);
        Assertions.assertThatThrownBy(() -> filterArguments.applyProfile(spec))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("Custom profile file not found");

        Path tempFile = Files.createTempFile("invalid-extends", ".yml");
        Files.writeString(tempFile, """
                profiles:
                  broken:
                    extends: unknown-parent
                """);
        try {
            ReflectionTestUtils.setField(filterArguments, "customProfileFile", tempFile);
            ReflectionTestUtils.setField(filterArguments, "profile", "broken");

            Assertions.assertThatThrownBy(() -> filterArguments.applyProfile(spec))
                    .isInstanceOf(CommandLine.ParameterException.class)
                    .hasMessageContaining("unknown-parent");
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void shouldResetAddFuzzersInCustomFilter() {
        filterArguments.setAddFuzzers(List.of("RemoveFields"));
        filterArguments.customFilter("FunctionalFlowFuzzer");

        Assertions.assertThat(filterArguments.getAddFuzzers()).isEmpty();
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).containsOnly("FunctionalFlowFuzzer");
    }

    @Test
    void shouldInvalidateCachedFuzzersWhenApplyProfileRuns() {
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).hasSizeGreaterThan(100);

        new CommandLine(filterArguments).parseArgs("--profile", "health-check", "--addFuzzers", "RemoveFields");
        filterArguments.applyProfile(spec);

        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                .containsExactlyInAnyOrder("HappyPathFuzzer", "RemoveFieldsFuzzer");
    }

    @Test
    void shouldMatchProfileFuzzersExactlyWithoutSubstringSpillover() {
        new CommandLine(filterArguments).parseArgs("--profile", "quick");
        filterArguments.applyProfile(spec);

        List<String> firstPhase = filterArguments.getFirstPhaseFuzzersForPath();
        int totalMatched = firstPhase.size() + filterArguments.getSecondPhaseFuzzers().size();

        Assertions.assertThat(totalMatched).isEqualTo(54);
        Assertions.assertThat(firstPhase)
                .contains("StringsInNumericFieldsFuzzer")
                .doesNotContain("NumericStringsInNumericFieldsFuzzer");
    }

    @Test
    void shouldMatchCiProfileFuzzersExactlyWithoutSubstringSpillover() {
        new CommandLine(filterArguments).parseArgs("--profile", "ci");
        filterArguments.applyProfile(spec);

        List<String> firstPhase = filterArguments.getFirstPhaseFuzzersForPath();
        int totalMatched = firstPhase.size() + filterArguments.getSecondPhaseFuzzers().size();

        Assertions.assertThat(totalMatched).isEqualTo(93);
        Assertions.assertThat(firstPhase)
                .contains("StringsInNumericFieldsFuzzer", "MassAssignmentFuzzer", "SqlInjectionInStringFieldsFuzzer", "HttpMethodsFuzzer")
                .doesNotContain(
                        "NumericStringsInNumericFieldsFuzzer",
                        "AdditionalPropertiesMassAssignmentFieldsFuzzer",
                        "NoSqlInjectionInStringFieldsFuzzer",
                        "NonRestHttpMethodsFuzzer",
                        "CustomHttpMethodsFuzzer");
    }

    @Test
    void shouldMatchProfileFuzzersCaseInsensitivelyWithOrWithoutFuzzerSuffixWhileKeepingAddFuzzersPartial() throws Exception {
        Path tempFile = Files.createTempFile("case-profile", ".yml");
        Files.writeString(tempFile, """
                profiles:
                  mixed-case:
                    description: "Mixed case and suffix profile"
                    fuzzers:
                      - happypath
                      - stringsinnumericfieldsfuzzer
                      - CHECKDELETEDRESOURCESNOTAVAILABLEFUZZER
                """);
        try {
            new CommandLine(filterArguments).parseArgs(
                    "--profileFile", tempFile.toString(),
                    "--profile", "mixed-case",
                    "--addFuzzers", "VeryLarge");

            filterArguments.applyProfile(spec);

            Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                    .contains(
                            "HappyPathFuzzer",
                            "StringsInNumericFieldsFuzzer",
                            "VeryLargeStringsInFieldsFuzzer",
                            "VeryLargeStringsInHeadersFuzzer")
                    .doesNotContain("NumericStringsInNumericFieldsFuzzer");
            Assertions.assertThat(filterArguments.getSecondPhaseFuzzers())
                    .singleElement().isInstanceOf(CheckDeletedResourcesNotAvailableFuzzer.class);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void shouldKeepCliFuzzersPartialSubstringMatchingUnchanged() {
        new CommandLine(filterArguments).parseArgs("--fuzzers", "StringsInNumericFields");
        filterArguments.applyProfile(spec);

        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                .containsExactlyInAnyOrder("StringsInNumericFieldsFuzzer", "NumericStringsInNumericFieldsFuzzer");
    }
}
