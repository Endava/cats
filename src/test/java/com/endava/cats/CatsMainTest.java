package com.endava.cats;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.NamingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.CatsConfigDiscovery;
import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.report.ComparisonFixtures;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.fusesource.jansi.Ansi;
import com.endava.cats.logging.PrettyLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

@QuarkusTest
class CatsMainTest {

    @Inject
    CatsMain catsMain;

    @Inject
    FilterArguments filterArguments;

    @Inject
    ConfigOptions configOptions;

    @Inject
    ApiArguments apiArguments;

    @Inject
    FilesArguments filesArguments;

    @Inject
    NamingArguments namingArguments;

    @Inject
    ProfileLoader profileLoader;

    @Inject
    ReportingArguments reportingArguments;

    @TempDir
    Path tempDir;

    @Test
    void shouldPreferExplicitConfigFileOverContractDirectory() throws IOException {
        Path contractFile = tempDir.resolve("openapi.yaml");
        Files.writeString(contractFile, "openapi: 3.0.3");
        Files.writeString(tempDir.resolve("cats.yml"), "lint:\n  skipLinters: [Versions]\n");

        Path explicitFile = tempDir.resolve("custom-cats.yml");
        Files.writeString(explicitFile, "lint:\n  skipLinters: [PathPlurals]\n");

        File resolved = findConfigFile(new String[]{
                "lint", "-c", contractFile.toString(), "--configFile=" + explicitFile
        });

        Assertions.assertThat(resolved).isEqualTo(explicitFile.toFile());
    }

    @Test
    void shouldDiscoverCatsYmlInContractDirectory() throws IOException {
        Path contractFile = tempDir.resolve("openapi.yaml");
        Files.writeString(contractFile, "openapi: 3.0.3");
        Path catsYml = tempDir.resolve("cats.yml");
        Files.writeString(catsYml, "lint:\n  skipLinters: [Versions]\n");
        Files.writeString(tempDir.resolve(".cats.properties"), "skipLinters=Other\n");

        File resolved = findConfigFile(new String[]{"lint", "-c", contractFile.toString()});

        Assertions.assertThat(resolved).isEqualTo(catsYml.toFile());
    }

    @Test
    void shouldIgnoreLegacyPropertiesAndUrlContractsWhenCatsYmlAbsent() throws IOException {
        Path contractFile = tempDir.resolve("openapi.yaml");
        Files.writeString(contractFile, "openapi: 3.0.3");
        Files.writeString(tempDir.resolve(".cats.properties"), "skipLinters=Versions");

        File resolved = findConfigFile(new String[]{"lint", "--contract=" + contractFile});
        File resolvedUrl = findConfigFile(new String[]{"lint", "--contract=http://localhost:8080/v3/api-docs"});

        Assertions.assertThat(resolved).isNull();
        Assertions.assertThat(resolvedUrl).isNull();
    }

    @Test
    void shouldApplyUnifiedCatsYmlSectionsAndSubcommandDefaultsToLintCommand() throws IOException {
        Path contractFile = tempDir.resolve("petstore.yml");
        Path outputDir = tempDir.resolve("cats-report");
        Path catsYml = tempDir.resolve("cats.yml");
        Files.copy(Path.of("src/test/resources/petstore-empty.yml"), contractFile);
        Files.writeString(catsYml, """
                headers:
                  all:
                    X-Api-Client: from-config
                refData:
                  "/pets":
                    status: available
                queryParams:
                  all:
                    limit: 25
                urlParams:
                  petId: "99"
                correlations:
                  - paths: ["/pets"]
                    when: "category == 'DOG'"
                    then:
                      set:
                        barks: true
                profiles:
                  custom-team:
                    description: "Team profile"
                    fuzzers:
                      - HappyPath
                fuzzersConfig:
                  DummyAcceptHeaders.expectedResponseCode: 403
                errorLeaksKeywords:
                  - StackOverflowError
                pathsRunOrder:
                  - /pets
                lint:
                  skipLinters:
                    - Versions
                    - PathTags
                  pathNaming: KEBAB
                """);

        try {
            int exitCode = catsMain.run("lint", "-c", contractFile.toString(), "-o", outputDir.toString());

            Assertions.assertThat(exitCode).isGreaterThanOrEqualTo(0);
            Assertions.assertThat(filterArguments.getSkipFuzzers()).contains("Versions", "PathTags");
            Assertions.assertThat(namingArguments.getPathNaming()).isEqualTo(NamingArguments.Naming.KEBAB);
            Assertions.assertThat(configOptions.getResolvedConfigFile())
                    .isEqualTo(catsYml.toAbsolutePath().normalize());
            Assertions.assertThat(filesArguments.getHeaders("/pets", HttpMethod.GET))
                    .containsEntry("X-Api-Client", "from-config");
            Assertions.assertThat(filesArguments.getRefData("/pets"))
                    .containsEntry("status", "available");
            Assertions.assertThat(filesArguments.getAdditionalQueryParamsForPath("/pets"))
                    .containsEntry("limit", 25L);
            Assertions.assertThat(filesArguments.getUrlParam("petId")).isEqualTo("99");
            Assertions.assertThat(filesArguments.getConfiguredCorrelations()).hasSize(1);
            Assertions.assertThat(profileLoader.getProfile("custom-team")).isPresent();
            Assertions.assertThat(filesArguments.getFuzzConfigProperties().getProperty("DummyAcceptHeaders.expectedResponseCode"))
                    .isEqualTo("403");
            Assertions.assertThat(filesArguments.getErrorLeaksKeywordsList()).contains("StackOverflowError");
            Assertions.assertThat(filesArguments.getPathsOrder()).containsExactly("/pets");
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldAcceptKebabCaseFlagsAndOverrideCatsYmlValues() throws IOException {
        Path contractFile = tempDir.resolve("petstore.yml");
        Path outputDir = tempDir.resolve("cats-report-kebab");
        Path customConfig = tempDir.resolve("custom-cats.yml");
        Files.copy(Path.of("src/test/resources/petstore-empty.yml"), contractFile);
        Files.writeString(customConfig, """
                lint:
                  skipLinters:
                    - Versions
                """);

        try {
            int exitCode = catsMain.run("lint", "-c", contractFile.toString(),
                    "--config-file", customConfig.toString(),
                    "--skip-linters", "PathTags",
                    "-o", outputDir.toString());

            Assertions.assertThat(exitCode).isGreaterThanOrEqualTo(0);
            Assertions.assertThat(filterArguments.getSkipFuzzers()).contains("PathTags").doesNotContain("Versions");
            Assertions.assertThat(configOptions.getResolvedConfigFile())
                    .isEqualTo(customConfig.toAbsolutePath().normalize());
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldReturnUsageExitCodeOnInvalidOrLegacyConfigFile() throws IOException {
        Path invalidConfig = tempDir.resolve("invalid-cats.yml");
        Files.writeString(invalidConfig, "unknownRootKey: true\n");
        Path legacyConfig = tempDir.resolve("legacy.properties");
        Files.writeString(legacyConfig, "skipLinters=Versions\n");

        try {
            Assertions.assertThat(catsMain.run("lint", "--configFile", invalidConfig.toString()))
                    .isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(catsMain.run("lint", "--configFile", legacyConfig.toString()))
                    .isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(catsMain.run("lint", "--configFile", tempDir.resolve("missing.yml").toString()))
                    .isEqualTo(CatsExitCode.USAGE);
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldEmitSingleValidJsonSummaryToStdoutWhenJsonFlagIsEnabled() throws IOException {
        Path contractFile = tempDir.resolve("petstore-json.yml");
        Path outputDir = tempDir.resolve("cats-report-json");
        Files.copy(Path.of("src/test/resources/petstore-empty.yml"), contractFile);

        PrintStream originalOut = System.out;
        ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
        System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
        try {
            int exitCode = catsMain.run("lint", "-c", contractFile.toString(), "-j", "-o", outputDir.toString());

            String stdout = capturedOut.toString(StandardCharsets.UTF_8).trim();
            JsonObject parsed = JsonParser.parseString(stdout).getAsJsonObject();
            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.FINDINGS);
            Assertions.assertThat(parsed.get("exitCode").getAsInt()).isEqualTo(CatsExitCode.FINDINGS);
            Assertions.assertThat(parsed.get("errors").getAsLong()).isGreaterThan(0);
            Assertions.assertThat(List.of("requestsAttempted", "reportedResults", "success", "warnings", "errors", "skippedFromReporting"))
                    .isNotEmpty()
                    .allMatch(counter -> parsed.getAsJsonPrimitive(counter).isNumber());
            Assertions.assertThat(parsed.get("qualityGatePassed").getAsBoolean()).isFalse();
            Assertions.assertThat(parsed.getAsJsonArray("problems")).isNotEmpty();
            Assertions.assertThat(parsed.get("reportPath").getAsString()).contains("cats-report-json");
        } finally {
            System.setOut(originalOut);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldSuppressConsoleProgressWhenQuietFlagIsEnabled() throws IOException {
        Path contractFile = tempDir.resolve("petstore-quiet.yml");
        Path outputDir = tempDir.resolve("cats-report-quiet");
        Files.copy(Path.of("src/test/resources/petstore-empty.yml"), contractFile);

        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
        ByteArrayOutputStream capturedErr = new ByteArrayOutputStream();
        System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(capturedErr, true, StandardCharsets.UTF_8));
        try {
            int exitCode = catsMain.run("lint", "-c", contractFile.toString(), "-q", "-o", outputDir.toString());

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.FINDINGS);
            Assertions.assertThat(capturedOut.toString(StandardCharsets.UTF_8)).isBlank();
            Assertions.assertThat(capturedErr.toString(StandardCharsets.UTF_8)).doesNotContain("FUZZING");
            Assertions.assertThat(Files.exists(outputDir.resolve("cats-summary-report.json"))).isTrue();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldReturnRuntimeErrorExitCodeWhenContractCannotBeRead() {
        try {
            int exitCode = catsMain.run("lint", "-c", tempDir.resolve("missing.yml").toString(), "-q");

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.RUNTIME_ERROR);
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldPreserveNonTtyColorPolicyWithoutPicocliDefaultValueOverride() {
        try {
            catsMain.run("lint", "-c", tempDir.resolve("missing.yml").toString(), "-q");

            Assertions.assertThat(reportingArguments.isColor()).isFalse();
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldReturnUsageExitCodeAndLeaveStdoutCleanWhenRequiredOptionMissingInJsonMode() {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
        System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
        try {
            int exitCode = catsMain.run("-j");

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(capturedOut.toString(StandardCharsets.UTF_8)).isBlank();
        } finally {
            System.setOut(originalOut);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldRejectTuiCombinedWithJsonOrQuiet() {
        try {
            Assertions.assertThat(catsMain.run("--tui", "-j")).isEqualTo(CatsExitCode.USAGE);
        } finally {
            resetSharedSingletons();
        }
        try {
            Assertions.assertThat(catsMain.run("--tui", "-q")).isEqualTo(CatsExitCode.USAGE);
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldExposeCustomProfilesFromCatsYmlInListAndExplainCommands() throws IOException {
        Path catsYml = tempDir.resolve("cats.yml");
        Files.writeString(catsYml, """
                profiles:
                  custom-team:
                    description: "Custom team profile"
                    extends: health-check
                    fuzzers:
                      - RemoveFields
                """);

        PrintStream originalOut = System.out;
        ByteArrayOutputStream listOut = new ByteArrayOutputStream();
        ByteArrayOutputStream explainOut = new ByteArrayOutputStream();
        try (PrintStream listStream = new PrintStream(listOut, true, StandardCharsets.UTF_8);
             PrintStream explainStream = new PrintStream(explainOut, true, StandardCharsets.UTF_8)) {
            System.setOut(listStream);
            int listCode = catsMain.run("list", "--profiles", "-j", "--configFile", catsYml.toString());

            System.setOut(explainStream);
            int explainCode = catsMain.run("explain", "--type", "PROFILE", "custom-team", "--configFile", catsYml.toString());

            Assertions.assertThat(listCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(listOut.toString(StandardCharsets.UTF_8))
                    .contains("custom-team")
                    .contains("\"extends\"")
                    .contains("health-check")
                    .contains("RemoveFields");
            Assertions.assertThat(explainCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(explainOut.toString(StandardCharsets.UTF_8))
                    .contains("custom-team")
                    .contains("Custom team profile")
                    .contains("extends: health-check")
                    .contains("HappyPath")
                    .contains("RemoveFields");
        } finally {
            System.setOut(originalOut);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldReturnUsageExitCodeWhenCatsYmlProfileExtendsUnknownProfile() throws IOException {
        Path catsYml = tempDir.resolve("cats-bad-extends.yml");
        Files.writeString(catsYml, """
                profiles:
                  broken:
                    extends: non-existent-parent
                """);
        try {
            int listCode = catsMain.run("list", "--profiles", "--configFile", catsYml.toString());
            int explainCode = catsMain.run("explain", "--type", "PROFILE", "broken", "--configFile", catsYml.toString());

            Assertions.assertThat(listCode).isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(explainCode).isEqualTo(CatsExitCode.USAGE);
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldAcceptExplicitColorFlagsOnSubcommandsWithoutReportingOptions() {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream plainOut = new ByteArrayOutputStream();
        ByteArrayOutputStream colouredOut = new ByteArrayOutputStream();
        ByteArrayOutputStream lastWinsOut = new ByteArrayOutputStream();
        try (PrintStream plainStream = new PrintStream(plainOut, true, StandardCharsets.UTF_8);
             PrintStream colouredStream = new PrintStream(colouredOut, true, StandardCharsets.UTF_8);
             PrintStream lastWinsStream = new PrintStream(lastWinsOut, true, StandardCharsets.UTF_8)) {
            System.setOut(plainStream);
            int plainCode = catsMain.run("list", "-f", "--no-color");

            System.setOut(colouredStream);
            int colouredCode = catsMain.run("list", "-f", "--color");

            Assertions.assertThat(plainCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(plainOut.toString(StandardCharsets.UTF_8)).contains("HappyPath").doesNotContain("\u001B[");
            Assertions.assertThat(colouredCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(colouredOut.toString(StandardCharsets.UTF_8)).contains("HappyPath", "\u001B[");

            System.setOut(lastWinsStream);
            int lastWinsCode = catsMain.run("list", "-f", "--color", "--no-color");

            Assertions.assertThat(lastWinsCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(lastWinsOut.toString(StandardCharsets.UTF_8)).contains("HappyPath").doesNotContain("\u001B[");
        } finally {
            System.setOut(originalOut);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldNotApplyRootListDefaultsToBooleanListFlagsOfTheSameName() throws IOException {
        Path catsYml = tempDir.resolve("cats.yml");
        Files.writeString(catsYml, """
                options:
                  fuzzers: [HappyPath]
                  mutators: custom-mutators
                  paths: [/pets]
                """);

        PrintStream originalOut = System.out;
        ByteArrayOutputStream fuzzersOut = new ByteArrayOutputStream();
        ByteArrayOutputStream mutatorsOut = new ByteArrayOutputStream();
        ByteArrayOutputStream pathsOut = new ByteArrayOutputStream();
        try (PrintStream fuzzersStream = new PrintStream(fuzzersOut, true, StandardCharsets.UTF_8);
             PrintStream mutatorsStream = new PrintStream(mutatorsOut, true, StandardCharsets.UTF_8);
             PrintStream pathsStream = new PrintStream(pathsOut, true, StandardCharsets.UTF_8)) {
            System.setOut(fuzzersStream);
            int fuzzersCode = catsMain.run("list", "-f", "-j", "--configFile", catsYml.toString());

            System.setOut(mutatorsStream);
            int mutatorsCode = catsMain.run("list", "-m", "-j", "--configFile", catsYml.toString());

            System.setOut(pathsStream);
            int pathsCode = catsMain.run("list", "--paths", "-c", "src/test/resources/petstore.yml", "-j", "--configFile", catsYml.toString());

            Assertions.assertThat(fuzzersCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(fuzzersOut.toString(StandardCharsets.UTF_8)).contains("HappyPathFuzzer", "RemoveFieldsFuzzer");
            Assertions.assertThat(mutatorsCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(mutatorsOut.toString(StandardCharsets.UTF_8)).contains("Mutator");
            Assertions.assertThat(pathsCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(pathsOut.toString(StandardCharsets.UTF_8)).contains("/pets");
        } finally {
            System.setOut(originalOut);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldNotOverwriteExistingCatsYmlWhenRunningInitSkillsForce() throws IOException {
        Path contractFile = tempDir.resolve("petstore.yml");
        Files.copy(Path.of("src/test/resources/petstore-empty.yml"), contractFile);
        Path catsYml = tempDir.resolve("cats.yml");
        String originalConfig = """
                contract: petstore.yml
                server: https://custom.example.com
                options:
                  output: custom-report-dir
                """;
        Files.writeString(catsYml, originalConfig);

        try {
            int exitCode = catsMain.run("init", "--skills", "devin", "--force",
                    "-o", tempDir.toString(), "--configFile", catsYml.toString());

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(Files.readString(catsYml)).isEqualTo(originalConfig);
            Assertions.assertThat(Files.exists(tempDir.resolve("functionalTests.yml"))).isFalse();
            Assertions.assertThat(Files.exists(tempDir.resolve(".devin/skills/cats/SKILL.md"))).isTrue();
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldRejectUnknownOptionKeysInCatsYmlWithUsageExitCode() throws IOException {
        Path badRootOption = tempDir.resolve("bad-root-option.yml");
        Files.writeString(badRootOption, """
                options:
                  skpFuzzers:
                    - HappyPath
                """);
        Path badSubcommandOption = tempDir.resolve("bad-sub-option.yml");
        Files.writeString(badSubcommandOption, """
                lint:
                  nonExistentLintFlag: true
                """);
        Path selfReferencingConfigFile = tempDir.resolve("self-config-file.yml");
        Files.writeString(selfReferencingConfigFile, """
                options:
                  configFile: other.yml
                """);

        try {
            Assertions.assertThat(catsMain.run("info", "--configFile", badRootOption.toString()))
                    .isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(catsMain.run("info", "--configFile", badSubcommandOption.toString()))
                    .isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(catsMain.run("info", "--configFile", selfReferencingConfigFile.toString()))
                    .isEqualTo(CatsExitCode.USAGE);
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldApplyCatsYmlFingerprintingRulesInCompareAndResetContext() throws IOException {
        Path catsYml = tempDir.resolve("fp-cats.yml");
        Files.writeString(catsYml, """
                fingerprinting:
                  masks:
                    - "tenant_[a-z]{10}"
                """);
        Path baseline = tempDir.resolve("baseline.json");
        Path target = tempDir.resolve("target.json");
        Files.writeString(baseline, JsonUtils.GSON.toJson(ComparisonFixtures.report(
                ComparisonFixtures.typed("p1", "Failed for tenant_abcdefghij", "", ""))));
        Files.writeString(target, JsonUtils.GSON.toJson(ComparisonFixtures.report(
                ComparisonFixtures.typed("p2", "Failed for tenant_zyxwvutsrq", "", ""))));

        try {
            int exitCode = catsMain.run("compare", "--configFile", catsYml.toString(),
                    "--baseline", baseline.toString(), "--target", target.toString(), "-j");

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(FingerprintingContext.current().isEmpty()).isTrue();
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldReturnUsageExitCodeWhenCatsYmlHasInvalidFingerprintingRegex() throws IOException {
        Path badConfig = tempDir.resolve("bad-fp.yml");
        Files.writeString(badConfig, """
                fingerprinting:
                  masks:
                    - "(unclosed"
                """);
        try {
            int exitCode = catsMain.run("compare", "--configFile", badConfig.toString(),
                    "--baseline", "a", "--target", "b");

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(FingerprintingContext.current().isEmpty()).isTrue();
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldSupportListFuzzersAndListPathsWhenCatsYmlDefinesContract() throws IOException {
        Path contractFile = tempDir.resolve("petstore.yml");
        Files.copy(Path.of("src/test/resources/petstore-empty.yml"), contractFile);
        Path catsYml = tempDir.resolve("cats.yml");
        Files.writeString(catsYml, "contract: petstore.yml\n");

        PrintStream originalOut = System.out;
        ByteArrayOutputStream fuzzersOut = new ByteArrayOutputStream();
        ByteArrayOutputStream pathsOut = new ByteArrayOutputStream();
        try (PrintStream fuzzersStream = new PrintStream(fuzzersOut, true, StandardCharsets.UTF_8);
             PrintStream pathsStream = new PrintStream(pathsOut, true, StandardCharsets.UTF_8)) {
            System.setOut(fuzzersStream);
            int fuzzersCode = catsMain.run("list", "--fuzzers", "-j", "--configFile", catsYml.toString());

            System.setOut(pathsStream);
            int pathsCode = catsMain.run("list", "--paths", "-j", "--configFile", catsYml.toString());

            Assertions.assertThat(fuzzersCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(fuzzersOut.toString(StandardCharsets.UTF_8)).contains("HappyPath");
            Assertions.assertThat(pathsCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(pathsOut.toString(StandardCharsets.UTF_8)).contains("/pets/{id}");
        } finally {
            System.setOut(originalOut);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldAllowHelpAndVersionEvenWhenExplicitOrInvalidConfigFileIsPassed() throws IOException {
        Path brokenConfig = tempDir.resolve("broken-cats.yml");
        Files.writeString(brokenConfig, "unknownRootKey: true\n");

        try {
            Assertions.assertThat(catsMain.run("--help", "--configFile", brokenConfig.toString()))
                    .isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(catsMain.run("lint", "--help", "--configFile", brokenConfig.toString()))
                    .isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(catsMain.run("--version", "--configFile", brokenConfig.toString()))
                    .isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(catsMain.run("help", "lint"))
                    .isEqualTo(CatsExitCode.OK);
        } finally {
            resetSharedSingletons();
        }
    }

    private static File findConfigFile(String[] args) {
        return CatsConfigDiscovery.discover(args)
                .map(found -> found.path().toFile())
                .orElse(null);
    }

    private void resetSharedSingletons() {
        apiArguments.setContract(null);
        apiArguments.setServer(null);
        filterArguments.setSkipFuzzers(Collections.emptyList());
        filterArguments.setSuppliedFuzzers(Collections.emptyList());
        filterArguments.setAddFuzzers(Collections.emptyList());
        configOptions.setResolvedConfigFile(null);
        configOptions.setProjectConfig(null);
        profileLoader.resetToBuiltInProfiles();
        ReflectionTestUtils.setField(namingArguments, "pathNaming", NamingArguments.Naming.KEBAB);
        ReflectionTestUtils.setField(reportingArguments, "jsonOutput", false);
        ReflectionTestUtils.setField(reportingArguments, "quiet", false);
        ReflectionTestUtils.setField(reportingArguments, "tui", false);
        reportingArguments.setColor(true);
        PrettyLogger.enableColors();
        Ansi.setEnabled(true);
    }
}
