package com.endava.cats;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.args.NamingArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.command.CatsCommand;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.command.triage.TriageReportFixtures;
import com.endava.cats.config.CatsConfigDiscovery;
import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.report.ComparisonFixtures;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.CatsRandom;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.fusesource.jansi.Ansi;
import com.endava.cats.logging.PrettyLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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
    AuthArguments authArguments;

    @Inject
    StopArguments stopArguments;

    @Inject
    MatchArguments matchArguments;

    @Inject
    FilesArguments filesArguments;

    @Inject
    NamingArguments namingArguments;

    @Inject
    ProfileLoader profileLoader;

    @Inject
    ProcessingArguments processingArguments;

    @Inject
    ReportingArguments reportingArguments;

    @Inject
    CatsCommand catsCommand;

    @Inject
    CommandLine.IFactory factory;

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

    @ParameterizedTest
    @CsvSource({"--no-color, missing.yml, 3, NoSuchFileException", "-q, missing.yml, 3, NoSuchFileException", "-j, missing.yml, 3, NoSuchFileException",
            "--no-color, valid.yml, 2, missing-overlay.yml"})
    void shouldLogWhyADryRunFailed(String option, String contract, int expectedExitCode, String expectedError) throws IOException {
        Files.copy(Path.of("src/test/resources/openapi.yml"), tempDir.resolve("valid.yml"));
        List<String> args = new ArrayList<>(List.of("-c", tempDir.resolve(contract).toString(), "-s", "http://127.0.0.1:1", "--dryRun", option));
        if (contract.startsWith("valid")) {
            args.addAll(List.of("--overlay", tempDir.resolve("missing-overlay.yml").toString()));
        }
        PrintStream originalOut = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RecordingHandler logs = new RecordingHandler();
        Logger logger = Logger.getLogger("com.endava.cats");
        logger.addHandler(logs);
        try (PrintStream ps = new PrintStream(out, true, StandardCharsets.UTF_8)) {
            System.setOut(ps);

            Assertions.assertThat(catsMain.run(args.toArray(String[]::new))).isEqualTo(expectedExitCode);

            Assertions.assertThat(logs.messages).anyMatch(message -> message.contains(expectedError));
            Assertions.assertThat(out.toString(StandardCharsets.UTF_8)).doesNotContain("planned");
        } finally {
            System.setOut(originalOut);
            logger.removeHandler(logs);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldNotPrintPlannedTestsForADryRunWithoutServer() throws IOException {
        Path contract = Files.writeString(tempDir.resolve("no-server.yml"), """
                openapi: 3.0.3
                info: {title: API, version: '1'}
                paths:
                  /alpha: {get: {responses: {'200': {description: OK}}}}
                """);
        PrintStream originalOut = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (PrintStream ps = new PrintStream(out, true, StandardCharsets.UTF_8)) {
            System.setOut(ps);

            Assertions.assertThat(catsMain.run("-c", contract.toString(), "--dryRun")).isEqualTo(CatsExitCode.USAGE);

            Assertions.assertThat(out.toString(StandardCharsets.UTF_8)).doesNotContain("planned");
        } finally {
            System.setOut(originalOut);
            resetSharedSingletons();
        }
    }

    private static final class RecordingHandler extends Handler {
        private final List<String> messages = new ArrayList<>();

        @Override
        public void publish(LogRecord logRecord) {
            messages.add(new SimpleFormatter().formatMessage(logRecord));
        }

        @Override
        public void flush() {
            // nothing is buffered
        }

        @Override
        public void close() {
            // no resources to release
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

    @Test
    void shouldRejectConfiguredDryRunBeforeInitWrites() throws IOException {
        Path config = tempDir.resolve("dry-run.yml");
        Files.writeString(config, """
                options:
                  dryRun: true
                """);
        Path output = tempDir.resolve("init-output");
        try {
            assertUsageError("--dryRun is unavailable for 'cats init'",
                    "init", "--configFile", config.toString(), "-c", "src/test/resources/openapi.yml",
                    "-o", output.toString());
            Assertions.assertThat(output).doesNotExist();
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldRejectDryRunForBothFlowEntryPoints() {
        String contract = "src/test/resources/openapi.yml";
        String flow = tempDir.resolve("flow.yml").toString();
        String server = "http://127.0.0.1:1";
        try {
            assertUsageError("--dryRun is unavailable for 'cats run'",
                    "--dryRun", "run", "-c", contract, "-s", server, flow);
            assertUsageError("--dryRun is unavailable for flow execution",
                    "--dryRun", "-c", contract, "-s", server, "--functionalFlow", flow);
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldRejectLegacyFlowOptionsOnSmoke() {
        try {
            assertUsageError("'cats smoke' does not accept --functionalFlow or --securityFlow",
                    "smoke", "-c", "src/test/resources/openapi.yml", "-s", "http://127.0.0.1:1",
                    "--functionalFlow", tempDir.resolve("flow.yml").toString());
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldRejectConfiguredTriageVerificationBeforeLoadingReports() throws IOException {
        Path config = tempDir.resolve("dry-run.yml");
        Files.writeString(config, """
                options:
                  dryRun: true
                triage:
                  verify: true
                """);
        try {
            assertUsageError("--dryRun is unavailable for 'cats triage'",
                    "triage", "--configFile", config.toString(), "-r", tempDir.resolve("no-report").toString());
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldHonorSmokeDryRunConfiguredForProbe() throws IOException {
        Path config = tempDir.resolve("dry-run.yml");
        Files.writeString(config, """
                smoke:
                  dryRun: true
                """);
        Path output = tempDir.resolve("smoke-output");
        try {
            String[] probe = {"probe", "--configFile", config.toString(), "-c", "src/test/resources/openapi.yml",
                    "-s", "http://127.0.0.1:1", "-o", output.toString()};
            Assertions.assertThat(catsMain.run(probe)).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(catsMain.run("probe", "--dryRun", "--configFile", config.toString(),
                    "-c", "src/test/resources/openapi.yml", "-s", "http://127.0.0.1:1",
                    "-o", output.toString())).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(output).doesNotExist();
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldUseTheExplicitServerForAContractWithAnUnresolvedServerVariable() throws IOException {
        Path contract = tempDir.resolve("openapi.yml");
        Files.writeString(contract, """
                openapi: 3.0.3
                info: {title: Health API, version: '1'}
                servers:
                  - url: https://api.example.com/spaces/{spaceId}
                paths:
                  /health:
                    get:
                      responses:
                        '200': {description: OK}
                """);
        String explicitServer = "http://127.0.0.1:1/local";
        try {
            int exit = catsMain.run("--dryRun", "-c", contract.toString(), "-s", explicitServer, "-f", "HappyPath");
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(apiArguments.getServer()).isEqualTo(explicitServer);
        } finally {
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldPreferExplicitSmokeDestinationAndStatusField(boolean rootOptions) throws IOException {
        Path contract = smokeContract();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = smokeServer(requests);
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        try {
            String[] options = {"-s", url, "--paths", "/alpha", "--responseStatusField", "error"};
            List<String> args = new ArrayList<>(List.of(options));
            args.add(rootOptions ? args.size() : 0, "smoke");
            args.addAll(List.of("-c", contract.toString(), "-o", tempDir.resolve("report").toString()));
            int exit = catsMain.run(args.toArray(String[]::new));
            Assertions.assertThat(requests).hasValue(1);
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.FINDINGS);
        } finally {
            server.stop(0);
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldUseTheStatusFieldOfRandomBeforeOrAfterTheCommandName(boolean rootOption) throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = smokeServer(requests);
        Path report = tempDir.resolve("report");
        try {
            List<String> args = liveCommandArgs("random", "after", localUrl(server), localUrl(server));
            args.addAll(rootOption ? 0 : args.size(), List.of("--responseStatusField", "error"));
            args.addAll(List.of("--mc", "500"));

            Assertions.assertThat(catsMain.run(args.toArray(String[]::new))).isEqualTo(CatsExitCode.FINDINGS);

            Assertions.assertThat(requests.get()).isPositive();
            Assertions.assertThat(Files.readString(report.resolve("Test1.json"))).contains("\"responseCode\": 500", "\"statusMappedFrom\": \"error\"");
        } finally {
            server.stop(0);
            filesArguments.setHeadersMap(null);
            processingArguments.setSeed(0L);
            ReflectionTestUtils.setField(stopArguments, "stopAfterMutations", 0L);
            ReflectionTestUtils.setField(matchArguments, "matchResponseCodes", null);
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "smoke, true, --maxRequestsPerMinute, 60", "smoke, false, --maxRequestsPerMinute, 60", "smoke, true, --readTimeout, 3",
            "run, true, --maxRequestsPerMinute, 60", "run, false, --readTimeout, 3", "random, true, --maxRequestsPerMinute, 60",
            "smoke, true, --maxHtmlPerProblem, 1", "run, true, --maxHtmlPerProblem, 1", "lint, true, --maxHtmlPerProblem, 1", "lint, false, --maxHtmlPerProblem, 1"
    })
    void shouldKeepExplicitValuesOfOptionsWithDefaults(String command, boolean afterCommand, String option, String value) throws IOException {
        HttpServer server = smokeServer(new AtomicInteger());
        try {
            List<String> args = new ArrayList<>(List.of("-c", smokeContract().toString(), "-o", tempDir.resolve("report").toString()));
            if (!"lint".equals(command)) {
                args.addAll(List.of("-s", localUrl(server)));
            }
            addCommandInputs(command, args);
            args.addFirst(command);
            args.addAll(afterCommand ? args.size() : 0, List.of(option, value));

            catsMain.run(args.toArray(String[]::new));

            Object holder = option.contains("Html") ? reportingArguments : apiArguments;
            Assertions.assertThat(ReflectionTestUtils.getField(holder, option.substring(2))).hasToString(value);
        } finally {
            server.stop(0);
            processingArguments.setSeed(0L);
            ReflectionTestUtils.setField(stopArguments, "stopAfterMutations", 0L);
            ReflectionTestUtils.setField(reportingArguments, "maxHtmlPerProblem", 0);
            ReflectionTestUtils.setField(apiArguments, "maxRequestsPerMinute", 10_000);
            ReflectionTestUtils.setField(apiArguments, "readTimeout", 10);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldLimitLintPagesWithoutDeadLinksAndRejectTriageOfTheReport() throws IOException {
        Path report = tempDir.resolve("lint-report");
        try {
            catsMain.run("lint", "-c", "src/test/resources/openapi.yml", "-o", report.toString(), "--maxHtmlPerProblem", "1");

            List<String> files = reportFiles(report);
            JsonObject summary = JsonParser.parseString(Files.readString(report.resolve("cats-summary-report.json"))).getAsJsonObject();
            Assertions.assertThat(files).noneMatch(file -> file.matches("Test\\d+\\.json"));
            Assertions.assertThat(files.stream().filter(file -> file.matches("Test\\d+\\.html")).count())
                    .isPositive().isLessThan(summary.getAsJsonArray("testCases").size());
            Assertions.assertThat(Pattern.compile("Test\\d+\\.(?:html|json)").matcher(Files.readString(report.resolve("index.html")))
                    .results().map(MatchResult::group)).isNotEmpty().allMatch(files::contains);
            Assertions.assertThat(filterArguments.isLinting()).isFalse();

            Assertions.assertThat(catsMain.run("triage", "-r", report.toString())).isEqualTo(CatsExitCode.USAGE);
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "maxHtmlPerProblem", 0);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldRejectTriageAndReplayOfSummaryOnlyReports() throws IOException {
        Path report = tempDir.resolve("summary-only");
        HttpServer server = smokeServer(new AtomicInteger());
        try {
            catsMain.run("-c", smokeContract().toString(), "-s", localUrl(server), "-o", report.toString(), "-f", "HappyPath", "--summaryOnly");

            Assertions.assertThat(catsMain.run("triage", "-r", report.toString())).isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(catsMain.run("replay", "Test1", "-r", report.toString())).isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(catsMain.run("replay", "Test1", "-r", report.toString(), "--exportHar", report.resolve("a.har").toString()))
                    .isEqualTo(CatsExitCode.USAGE);
        } finally {
            server.stop(0);
            ReflectionTestUtils.setField(reportingArguments, "summaryOnly", false);
            resetSharedSingletons();
        }
    }

    private static List<String> reportFiles(Path report) throws IOException {
        try (Stream<Path> files = Files.list(report)) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }

    @Test
    void shouldHonorSmokeDefaultsWhenNoExplicitOverrideIsPresent() throws IOException {
        Path contract = smokeContract();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = smokeServer(requests);
        try {
            Files.writeString(tempDir.resolve("cats.yml"), """
                    server: http://127.0.0.1:%d
                    options:
                      paths: /alpha
                      responseStatusField: error
                    """.formatted(server.getAddress().getPort()));
            int exit = catsMain.run("probe", "-c", contract.toString(), "-o", tempDir.resolve("report").toString());
            Assertions.assertThat(requests).hasValue(1);
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.FINDINGS);
        } finally {
            server.stop(0);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldKeepRepeatedSmokeHeadersAndLeaveTheQueryEmpty() throws IOException {
        Path contract = smokeContract();
        Files.writeString(tempDir.resolve("cats.yml"), "options: {header: X-One=config}");
        AtomicReference<List<String>> observed = new AtomicReference<>();
        HttpServer server = captureServer(observed);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            catsMain.run("smoke", "-c", contract.toString(), "-s", url, "--paths", "/alpha", "-H", "X-One=first",
                    "-H", "X-Two=second", "-R", "privateValue=TEST_ONLY", "-o", tempDir.resolve("report").toString());
            Assertions.assertThat(observed.get()).containsExactly("/alpha", "first", "second");
        } finally {
            server.stop(0);
            filesArguments.setHeadersMap(null);
            filesArguments.setRefDataArguments(null);
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @CsvSource({"run,before", "run,after", "random,before", "random,after", "run,split", "random,split", "smoke,split"})
    void shouldHonorExplicitLiveCommandDestinationAndHeaders(String command, String placement) throws IOException {
        AtomicReference<List<String>> request = new AtomicReference<>();
        HttpServer explicit = captureServer(request);
        AtomicInteger unintended = new AtomicInteger();
        HttpServer configured = smokeServer(unintended);
        try {
            List<String> args = liveCommandArgs(command, placement, localUrl(explicit), localUrl(configured));
            catsMain.run(args.toArray(String[]::new));

            Assertions.assertThat(unintended).hasValue(0);
            Assertions.assertThat(request.get()).isNotNull().endsWith("first", "second");
        } finally {
            explicit.stop(0);
            configured.stop(0);
            filesArguments.setHeadersMap(null);
            processingArguments.setSeed(0L);
            ReflectionTestUtils.setField(stopArguments, "stopAfterMutations", 0L);
            resetSharedSingletons();
        }
    }

    private List<String> liveCommandArgs(String command, String placement, String explicit, String configured) throws IOException {
        Files.writeString(tempDir.resolve("cats.yml"), "server: " + configured + "\noptions: {header: X-One=config}");
        Path contract = Files.writeString(tempDir.resolve("api.yml"), """
                openapi: 3.0.3
                info: {title: API, version: '1'}
                paths:
                  /alpha:
                    get:
                      parameters: [{in: query, name: limit, schema: {type: integer}}]
                      responses: {'200': {description: OK}}
                """);
        List<String> args = new ArrayList<>(List.of("-s", explicit, "-H", "X-One=first", "-H", "X-Two=second"));
        int position = switch (placement) {
            case "before" -> args.size();
            case "split" -> args.indexOf("X-One=first") + 1;
            default -> 0;
        };
        args.add(position, command);
        args.addAll(List.of("-c", contract.toString(), "-o", tempDir.resolve("report").toString()));
        addCommandInputs(command, args);
        return args;
    }

    private void addCommandInputs(String command, List<String> args) throws IOException {
        if ("run".equals(command)) {
            args.add(Files.writeString(tempDir.resolve("flow.yml"), "steps:\n  - GET: /alpha\n    status: 200\n").toString());
        } else if ("random".equals(command)) {
            args.addAll(List.of("--stopAfterTests", "1", "--seed", "42", "-X", "GET", "-p", "/alpha"));
        }
    }

    private static String localUrl(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @ParameterizedTest
    @CsvSource({"replay,true", "replay,false", "triage,true", "triage,false"})
    void shouldHonorReplayServerAndHeaderOverridesBeforeTheCommand(String command, boolean rootServer) throws IOException {
        AtomicInteger unintended = new AtomicInteger();
        HttpServer recorded = smokeServer(unintended);
        AtomicReference<List<String>> request = new AtomicReference<>();
        HttpServer explicit = captureServer(request);
        try {
            List<String> args = new ArrayList<>(List.of("-H", "X-One=first", "-H", "X-Two=second", "-s", localUrl(explicit)));
            args.add(rootServer ? args.size() : 4, command);
            args.addAll(replaySelection(command, localUrl(recorded)));
            catsMain.run(args.toArray(String[]::new));

            Assertions.assertThat(unintended).hasValue(0);
            Assertions.assertThat(request.get()).containsExactly("/alpha", "first", "second");
        } finally {
            explicit.stop(0);
            recorded.stop(0);
            filesArguments.setHeadersMap(null);
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @CsvSource({"triage,localhost:1234", "triage,''", "replay,''", "replay,localhost:1234"})
    void shouldNeverContactTheSavedServerWhenAnOverrideIsInvalid(String command, String server) throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer recorded = smokeServer(requests);
        try {
            List<String> args = new ArrayList<>(List.of(command, "-s", server));
            args.addAll(replaySelection(command, localUrl(recorded)));
            int exit = catsMain.run(args.toArray(String[]::new));

            Assertions.assertThat(requests).hasValue(0);
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.USAGE);
        } finally {
            recorded.stop(0);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldHonorRootStatusFieldAndPreferCommandServerForLiveTriage() throws IOException {
        AtomicInteger unintended = new AtomicInteger();
        HttpServer recorded = smokeServer(unintended);
        AtomicInteger requests = new AtomicInteger();
        HttpServer explicit = smokeServer(requests);
        try {
            List<String> args = new ArrayList<>(List.of("-s", localUrl(recorded), "--responseStatusField", "error",
                    "triage", "-s", localUrl(explicit)));
            args.addAll(replaySelection("triage", localUrl(recorded)));

            int exit = catsMain.run(args.toArray(String[]::new));

            Assertions.assertThat(unintended).hasValue(0);
            Assertions.assertThat(requests).hasValue(1);
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.FINDINGS);
        } finally {
            explicit.stop(0);
            recorded.stop(0);
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"replay", "triage"})
    void shouldMergeExplicitHeadersAcrossTheCommandAndReplaceSavedNamesIgnoringCase(String command) throws IOException {
        AtomicReference<List<String>> request = new AtomicReference<>();
        HttpServer server = captureServer(request);
        try {
            List<String> args = new ArrayList<>(List.of("-H", "X-Two=second", command, "-H", "x-one=first"));
            args.addAll(replaySelection(command, localUrl(server)));

            catsMain.run(args.toArray(String[]::new));

            Assertions.assertThat(request.get()).containsExactly("/alpha", "first", "second");
        } finally {
            server.stop(0);
            filesArguments.setHeadersMap(null);
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @CsvSource({"0,true", "2,true", "4,false"})
    void shouldApplyRootOptionsToTemplate(int position, boolean fixedRootSeed) throws IOException {
        AtomicReference<List<String>> request = new AtomicReference<>();
        HttpServer server = captureServer(request);
        try {
            List<String> args = new ArrayList<>(List.of("-H", "X-One=first", "-H", "X-Two=second"));
            args.add(position, "template");
            args.addAll(fixedRootSeed ? args.size() : 0, List.of("--seed", "4242"));
            args.addAll(List.of("-X", "GET", "--targetFields", "limit", "--mc", "500", "-o", tempDir.resolve("report").toString(),
                    localUrl(server) + "/alpha?limit=1"));

            catsMain.run(args.toArray(String[]::new));

            Assertions.assertThat(request.get()).isNotNull().endsWith("first", "second");
            Assertions.assertThat(CatsRandom.getStoredSeed()).isEqualTo(4242L);
        } finally {
            server.stop(0);
            processingArguments.setSeed(0L);
            ReflectionTestUtils.setField(matchArguments, "matchResponseCodes", null);
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"validate", "stats"})
    void shouldApplyRootJsonOptionToCommandsWithTheirOwnField(String command) throws IOException {
        Path contract = smokeContract();
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream original = System.out;
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            catsMain.run("-j", command, "-c", contract.toString());
        } finally {
            System.setOut(original);
            resetSharedSingletons();
        }

        Assertions.assertThat(JsonParser.parseString(captured.toString(StandardCharsets.UTF_8)).isJsonObject()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"true,lintout", "false,rootout"})
    void shouldPreferTheSectionOfTheCommandOverRootOptions(boolean section, String expected) throws IOException {
        Path contract = smokeContract();
        Files.writeString(tempDir.resolve("cats.yml"), "options: {output: %1$s/rootout, maxHtmlPerProblem: 3}%n%2$s".formatted(
                tempDir, section ? "lint: {output: %s/lintout, maxHtmlPerProblem: 1}".formatted(tempDir) : ""));
        try {
            catsMain.run("lint", "-c", contract.toString());

            Assertions.assertThat(tempDir.resolve(expected)).exists();
            Assertions.assertThat(tempDir.resolve(section ? "rootout" : "lintout")).doesNotExist();
            Assertions.assertThat(ReflectionTestUtils.getField(reportingArguments, "maxHtmlPerProblem")).isEqualTo(section ? 1 : 3);
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "maxHtmlPerProblem", 0);
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", "cats-report");
            resetSharedSingletons();
        }
    }

    @ParameterizedTest
    @CsvSource({"-X PUT,template,httpMethod,PUT", "-X PUT -X POST,template,httpMethod,GET", "-o out,init,output,out", "--exportRefData r.yml,triage,exportRefData,r.yml",
            "--skipDeprecatedOperations,lint,skipDeprecatedOperations,true", "-vv,replay,verbose,2", "-v,compare,verbose,true"})
    void shouldConvertRootOptionsToTheTypeOfTheCommand(String rootOption, String command, String option, String expected) {
        CommandLine line = new CommandLine(catsCommand, factory);
        List<String> args = new ArrayList<>(List.of(rootOption.split(" ")));
        args.add(command);
        args.addAll(switch (command) {
            case "template" -> expected.equals("GET") ? List.of("http://localhost", "-X", "GET") : List.of("http://localhost");
            case "compare" -> List.of("--baseline", "a", "--target", "b");
            case "init" -> List.of("-c", "a.yml");
            default -> List.<String>of();
        });

        CommandLine.ParseResult parsed = line.parseArgs(args.toArray(String[]::new));
        CliExecutionPolicy.applyExplicitOptions(parsed);

        Object value = parsed.subcommand().commandSpec().findOption("--" + option).getValue();
        Assertions.assertThat(String.valueOf(value instanceof boolean[] flags ? flags.length : value)).isEqualTo(expected);
    }

    private List<String> replaySelection(String command, String saved) throws IOException {
        Path test = Files.writeString(tempDir.resolve("Test1.json"), """
                {"testId":"Test 1","result":"error","resultReason":"Server error (HTTP 500)",
                 "expectedResult":"Should return [2XX]","fuzzer":"HappyPath","contractPath":"/alpha","path":"/alpha",
                 "server":"%1$s","request":{"httpMethod":"GET","url":"%1$s/alpha","headers":[{"key":"X-One","value":"saved"}]},
                 "response":{"responseCode":500,"jsonBody":{"message":"server error"}}}
                """.formatted(saved));
        if ("replay".equals(command)) {
            return List.of(test.toString());
        }
        TriageReportFixtures.writeSummary(tempDir);
        return List.of("--verify", "-r", tempDir.toString(), "-j");
    }

    private static HttpServer captureServer(AtomicReference<List<String>> observed) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0), 0);
        server.createContext("/alpha", exchange -> {
            try (exchange) {
                observed.set(List.of(exchange.getRequestURI().toString(),
                        String.valueOf(exchange.getRequestHeaders().getFirst("X-One")),
                        String.valueOf(exchange.getRequestHeaders().getFirst("X-Two"))));
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        return server;
    }

    private Path smokeContract() throws IOException {
        Files.writeString(tempDir.resolve("cats.yml"), """
                server: http://127.0.0.1:1
                options:
                  paths: /beta
                  responseStatusField: code
                """);
        return Files.writeString(tempDir.resolve("smoke.yml"), """
                openapi: 3.0.3
                info: {title: API, version: '1'}
                paths:
                  /alpha: {get: {responses: {'200': {description: OK}}}}
                  /beta: {get: {responses: {'200': {description: OK}}}}
                """);
    }

    private static HttpServer smokeServer(AtomicInteger requests) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/alpha", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                byte[] body = "{\"code\":201,\"error\":500}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        return server;
    }

    @Test
    void shouldSendOnlyOneSmokeRequestToASelectedCollectionGet() throws IOException {
        List<HttpMethod> previousHttpMethods = filterArguments.getHttpMethods();
        boolean previousNoProxy = authArguments.isNoProxy();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/monitoring/status", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            int exit = catsMain.run("smoke", "-c", "src/test/resources/openapi.yml", "-s", url,
                    "-p", "/monitoring/status", "-X", "GET", "--noProxy", "-o", tempDir.resolve("smoke-report").toString());
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(requests).hasValue(1);
        } finally {
            server.stop(0);
            filterArguments.setHttpMethods(previousHttpMethods);
            ReflectionTestUtils.setField(authArguments, "noProxy", previousNoProxy);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldRejectExplicitRootOperationScopeForGenerate() {
        try {
            assertUsageError("Root option --operationIds does not select operations for 'cats generate'",
                    "--operationIds", "missing", "generate", "-c", "src/test/resources/allof-string-patterns.yml",
                    "-p", "/inline-string", "-X", "POST");
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldGeneratePayloadDespiteRootConfiguredOperationScope() throws IOException {
        Path config = tempDir.resolve("root-scope.yml");
        Files.writeString(config, """
                options:
                  operationIds: [doesNotExist]
                """);
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            int exit = catsMain.run("generate", "--configFile", config.toString(), "-c",
                    "src/test/resources/allof-string-patterns.yml", "-p", "/inline-string", "-X", "POST");
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(captured.toString(StandardCharsets.UTF_8).trim()).isEqualTo("\"cats\"");
        } finally {
            System.setOut(original);
            resetSharedSingletons();
        }
    }

    private void assertUsageError(String message, String... args) {
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            Assertions.assertThat(catsMain.run(args)).isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(captured.toString(StandardCharsets.UTF_8)).contains(message);
        } finally {
            System.setErr(original);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"paths: {'/empty': {}}", "paths: {'/empty': {summary: Empty}}",
            "webhooks: {newOrder: {post: {responses: {'200': {description: OK}}}}}",
            "components: {schemas: {Order: {type: object}}}"})
    void shouldReturnUsageForContractsWithoutCallableOperations(String section) throws IOException {
        Path contract = Files.writeString(tempDir.resolve("empty.yml"), """
                openapi: 3.1.0
                info: {title: Empty API, version: '1'}
                %s
                """.formatted(section));
        Path report = tempDir.resolve("empty-report");
        try {
            int root = catsMain.run("--dryRun", "-c", contract.toString(), "-s", "http://127.0.0.1:1", "-o", report.toString());
            int generate = catsMain.run("generate", "-c", contract.toString(), "-p", "/empty", "-X", "GET");

            Assertions.assertThat(List.of(root, generate)).containsExactly(CatsExitCode.USAGE, CatsExitCode.USAGE);
            Assertions.assertThat(report).doesNotExist();
        } finally {
            resetSharedSingletons();
        }
    }

    @Test
    void shouldAcceptAReferencedOperationAlongsideAnEmptyPath() throws IOException {
        Path contract = Files.writeString(tempDir.resolve("referenced.yml"), """
                openapi: 3.1.0
                info: {title: API, version: '1'}
                paths:
                  /empty: {}
                  /alpha: {$ref: '#/components/pathItems/Orders'}
                components:
                  pathItems:
                    Orders: {get: {responses: {'200': {description: OK}}}}
                """);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = smokeServer(requests);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            int exit = catsMain.run("smoke", "-c", contract.toString(), "-s", url, "-o", tempDir.resolve("report").toString());
            Assertions.assertThat(requests).hasValue(1);
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.OK);
        } finally {
            server.stop(0);
            resetSharedSingletons();
        }
    }

    @Test
    void shouldReportNoOperationsForAValidEmptySwaggerContract() throws IOException {
        Path contract = tempDir.resolve("empty-swagger.yml");
        Files.writeString(contract, """
                swagger: '2.0'
                info: {title: Empty API, version: '1'}
                paths: {}
                """);
        Path report = tempDir.resolve("empty-report");

        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (PrintStream ps = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            Assertions.assertThat(catsMain.run("validate", "-c", contract.toString())).isEqualTo(CatsExitCode.OK);
            System.setOut(ps);

            int exit = catsMain.run("lint", "-j", "-c", contract.toString(), "-o", report.toString());
            JsonObject summary = JsonParser.parseString(captured.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            Assertions.assertThat(exit).isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(summary.get("exitCode").getAsInt()).isEqualTo(CatsExitCode.USAGE);
            Assertions.assertThat(summary.get("requestsAttempted").getAsInt()).isZero();
            Assertions.assertThat(report).doesNotExist();
        } finally {
            System.setOut(originalOut);
            resetSharedSingletons();
        }
    }

    private static File findConfigFile(String[] args) {
        return CatsConfigDiscovery.discover(args)
                .map(found -> found.path().toFile())
                .orElse(null);
    }

    private void resetSharedSingletons() {
        processingArguments.setResponseStatusField(null);
        apiArguments.setContract(null);
        apiArguments.setServer(null);
        ReflectionTestUtils.setField(apiArguments, "overlays", null);
        filterArguments.setSkipFuzzers(Collections.emptyList());
        filterArguments.setSuppliedFuzzers(Collections.emptyList());
        filterArguments.setAddFuzzers(Collections.emptyList());
        filterArguments.setPaths(Collections.emptyList());
        filterArguments.setOperationIds(Collections.emptyList());
        filterArguments.setDryRun(false);
        filesArguments.setFunctionalFlowFile(null);
        filesArguments.setMutatorsFolder(null);
        filesArguments.setSecurityFuzzerFile(null);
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
