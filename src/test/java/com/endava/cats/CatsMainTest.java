package com.endava.cats;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.NamingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.http.HttpMethod;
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

        File resolved = catsMain.findConfigFile(new String[]{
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

        File resolved = catsMain.findConfigFile(new String[]{"lint", "-c", contractFile.toString()});

        Assertions.assertThat(resolved).isEqualTo(catsYml.toFile());
    }

    @Test
    void shouldIgnoreLegacyPropertiesAndUrlContractsWhenCatsYmlAbsent() throws IOException {
        Path contractFile = tempDir.resolve("openapi.yaml");
        Files.writeString(contractFile, "openapi: 3.0.3");
        Files.writeString(tempDir.resolve(".cats.properties"), "skipLinters=Versions");

        File resolved = catsMain.findConfigFile(new String[]{"lint", "--contract=" + contractFile});
        File resolvedUrl = catsMain.findConfigFile(new String[]{"lint", "--contract=http://localhost:8080/v3/api-docs"});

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

    private void resetSharedSingletons() {
        apiArguments.setContract(null);
        apiArguments.setServer(null);
        filterArguments.setSkipFuzzers(Collections.emptyList());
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
