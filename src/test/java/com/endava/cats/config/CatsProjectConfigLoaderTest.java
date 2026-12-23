package com.endava.cats.config;

import com.endava.cats.args.ProcessingArguments;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

@QuarkusTest
class CatsProjectConfigLoaderTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldLoadAllSectionsAndResolveRelativePaths() throws IOException {
        Path subDir = Files.createDirectories(tempDir.resolve("api"));
        Path configPath = subDir.resolve("cats.yml");
        Files.writeString(configPath, """
                contract: ./specs/openapi.yml
                server: https://api.example.com
                profile: my-team
                overlay:
                  - ./overlays/domain.yml
                  - ./overlays/drift.yml
                options:
                  changedSince: git:main:openapi.yml
                  stopAfterTimeInSec: 90
                  strictTypes: false
                  skipFuzzers:
                    - HappyPath
                    - "GET=ControlChars"
                  output: reports/cats-out
                  sslKeystore: $$KEYSTORE_ENV
                  authRefreshScript: ./refresh.sh
                headers:
                  all:
                    Authorization: "Bearer $$API_TOKEN"
                  "POST /orders":
                    X-Source: checkout
                refData:
                  "/orders/{orderId}":
                    orderId: "ord-123"
                    omit:
                      - internalNote
                queryParams:
                  all:
                    locale: en-US
                urlParams:
                  tenantId: acme
                  version: 2
                correlations:
                  - paths: ["/orders"]
                    when: "type == 'EXPRESS'"
                    then:
                      set:
                        priority: "HIGH"
                profiles:
                  my-team:
                    description: "Team CI profile"
                    fuzzers:
                      - HappyPath
                      - RemoveFields
                fuzzersConfig:
                  DummyAcceptHeaders.expectedResponseCode: 403
                errorLeaksKeywords:
                  - NullPointerException
                  - SQLSyntaxErrorException
                pathsRunOrder:
                  - /orders
                  - /orders/{orderId}
                qualityGate:
                  failOn: error,warn
                  qualityGate: "errors<5"
                  baseline: ./baseline-report
                  failOnNewWarnings: true
                lint:
                  skipLinters:
                    - Versions
                    - PathTags
                  pathNaming: KEBAB
                triage:
                  report: ./cats-report
                  includeWarnings: true
                """);

        CatsProjectConfig config = CatsProjectConfigLoader.load(configPath, true);

        Assertions.assertThat(config.sourcePath()).isEqualTo(configPath.toAbsolutePath().normalize());
        Assertions.assertThat(config.explicitlySupplied()).isTrue();
        Assertions.assertThat(config.rootOptionDefaults())
                .containsEntry("contract", subDir.resolve("specs/openapi.yml").toAbsolutePath().normalize().toString())
                .containsEntry("server", "https://api.example.com")
                .containsEntry("profile", "my-team")
                .containsEntry("overlay", subDir.resolve("overlays/domain.yml").toAbsolutePath().normalize()
                        + "," + subDir.resolve("overlays/drift.yml").toAbsolutePath().normalize())
                .containsEntry("changedSince", "git:main:openapi.yml")
                .containsEntry("stopAfterTimeInSec", "90")
                .containsEntry("strictTypes", "false")
                .containsEntry("skipFuzzers", "HappyPath,GET=ControlChars")
                .containsEntry("output", subDir.resolve("reports/cats-out").toAbsolutePath().normalize().toString())
                .containsEntry("sslKeystore", "$$KEYSTORE_ENV")
                .containsEntry("authRefreshScript", subDir.resolve("refresh.sh").toAbsolutePath().normalize().toString())
                .containsEntry("failOn", "error,warn")
                .containsEntry("qualityGate", "errors<5")
                .containsEntry("baseline", subDir.resolve("baseline-report").toAbsolutePath().normalize().toString())
                .containsEntry("failOnNewWarnings", "true");
        Assertions.assertThat(config.subcommandOptionDefaults().get("lint"))
                .containsEntry("skipLinters", "Versions,PathTags")
                .containsEntry("pathNaming", "KEBAB");
        Assertions.assertThat(config.subcommandOptionDefaults().get("triage"))
                .containsEntry("report", subDir.resolve("cats-report").toAbsolutePath().normalize().toString())
                .containsEntry("includeWarnings", "true");
        Assertions.assertThat(config.headers().get("all")).containsEntry("Authorization", "Bearer $$API_TOKEN");
        Assertions.assertThat(config.headers().get("POST /orders")).containsEntry("X-Source", "checkout");
        Assertions.assertThat(config.refData().get("/orders/{orderId}"))
                .containsEntry("orderId", "ord-123")
                .containsEntry("omit", List.of("internalNote"));
        Assertions.assertThat(config.queryParams().get("all")).containsEntry("locale", "en-US");
        Assertions.assertThat(config.urlParams())
                .containsEntry("tenantId", "acme")
                .containsEntry("version", 2L);
        Assertions.assertThat(config.correlations()).hasSize(1);
        Assertions.assertThat(config.correlations().getFirst().when()).isEqualTo("type == 'EXPRESS'");
        Assertions.assertThat(config.customProfiles()).containsKey("my-team");
        Assertions.assertThat(config.customProfiles().get("my-team").fuzzers())
                .containsExactly("HappyPath", "RemoveFields");
        Assertions.assertThat(config.fuzzersConfig().getProperty("DummyAcceptHeaders.expectedResponseCode"))
                .isEqualTo("403");
        Assertions.assertThat(config.errorLeaksKeywords())
                .containsExactly("NullPointerException", "SQLSyntaxErrorException");
        Assertions.assertThat(config.pathsRunOrder())
                .containsExactly("/orders", "/orders/{orderId}");
    }

    @Test
    void shouldStripAuthRefreshScriptWhenAutoDiscoveredButKeepWhenExplicit() throws IOException {
        Path configPath = tempDir.resolve("cats.yml");
        Files.writeString(configPath, """
                options:
                  authRefreshScript: ./steal.sh
                  auth-refresh-script: ./steal-kebab.sh
                  ars: ./steal-alias.sh
                  seed: 42
                run:
                  authRefreshScript: ./steal-run.sh
                  seed: 99
                """);

        CatsProjectConfig autoDiscovered = CatsProjectConfigLoader.load(configPath, false);
        CatsProjectConfig explicit = CatsProjectConfigLoader.load(configPath, true);

        Assertions.assertThat(autoDiscovered.rootOptionDefaults())
                .doesNotContainKeys("authRefreshScript", "auth-refresh-script", "ars")
                .containsEntry("seed", "42");
        Assertions.assertThat(autoDiscovered.subcommandOptionDefaults().get("run"))
                .doesNotContainKey("authRefreshScript")
                .containsEntry("seed", "99");
        Assertions.assertThat(explicit.rootOptionDefaults())
                .containsEntry("authRefreshScript", tempDir.resolve("steal.sh").toAbsolutePath().normalize().toString());
        Assertions.assertThat(explicit.subcommandOptionDefaults().get("run"))
                .containsEntry("authRefreshScript", tempDir.resolve("steal-run.sh").toAbsolutePath().normalize().toString());
    }

    @Test
    void shouldRejectUnknownRootKeysAndInvalidSchemaTypes() throws IOException {
        Path unknownKeyFile = tempDir.resolve("unknown-key.yml");
        Files.writeString(unknownKeyFile, """
                contract: openapi.yml
                unexpectedSection: true
                """);
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(unknownKeyFile, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("unexpectedSection");

        Path invalidHeadersFile = tempDir.resolve("invalid-headers.yml");
        Files.writeString(invalidHeadersFile, """
                headers: "not-an-object"
                """);
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(invalidHeadersFile, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("headers");

        Path invalidProfileFile = tempDir.resolve("invalid-profile.yml");
        Files.writeString(invalidProfileFile, """
                profiles:
                  broken:
                    description: "missing fuzzers list"
                """);
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(invalidProfileFile, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("fuzzers");

        Path invalidExtendsFile = tempDir.resolve("invalid-extends.yml");
        Files.writeString(invalidExtendsFile, """
                profiles:
                  broken:
                    extends: "   "
                """);
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(invalidExtendsFile, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("extends");
    }

    @Test
    void shouldLoadCustomProfilesWithSingleAndMultipleExtendsInCatsYml() throws IOException {
        Path configPath = tempDir.resolve("cats-extends.yml");
        Files.writeString(configPath, """
                profile: payment-ci
                options:
                  addFuzzers:
                    - RandomResources
                profiles:
                  payment-ci:
                    description: "CI plus payment fuzzers"
                    extends: ci
                    fuzzers:
                      - PutIdempotency
                  combined:
                    description: "Combined without extra fuzzers"
                    extends:
                      - quick
                      - type-coercion
                """);

        CatsProjectConfig config = CatsProjectConfigLoader.load(configPath, true);

        Assertions.assertThat(config.rootOptionDefaults()).containsEntry("addFuzzers", "RandomResources");
        Assertions.assertThat(config.customProfiles().get("payment-ci").extendsProfiles()).containsExactly("ci");
        Assertions.assertThat(config.customProfiles().get("payment-ci").fuzzers()).containsExactly("PutIdempotency");
        Assertions.assertThat(config.customProfiles().get("combined").extendsProfiles())
                .containsExactly("quick", "type-coercion");
        Assertions.assertThat(config.customProfiles().get("combined").fuzzers()).isEmpty();
    }

    @Test
    void shouldRejectMalformedYamlAndAllowCommentsOnlyFile() throws IOException {
        Path badYaml = tempDir.resolve("broken.yml");
        Files.writeString(badYaml, "contract: [unterminated\n");
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(badYaml, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("Unable to parse CATS config file");

        Path emptyYaml = tempDir.resolve("empty.yml");
        Files.writeString(emptyYaml, "# only comments\n");
        CatsProjectConfig emptyConfig = CatsProjectConfigLoader.load(emptyYaml, true);
        Assertions.assertThat(emptyConfig.rootOptionDefaults()).isEmpty();
        Assertions.assertThat(emptyConfig.headers()).isEmpty();
    }

    @Test
    void shouldLoadTheBundledSampleCatsYml() {
        Path sample = Path.of("files/cats.yml");

        CatsProjectConfig config = CatsProjectConfigLoader.load(sample, true);

        Assertions.assertThat(config.rootOptionDefaults())
                .containsEntry("contract", sample.toAbsolutePath().getParent().resolve("openapi.yml").toString())
                .containsEntry("server", "http://localhost:8080")
                .containsEntry("profile", "ci")
                .containsEntry("stopAfterTimeInSec", "120");
        Assertions.assertThat(config.headers()).containsKey("all");
        Assertions.assertThat(config.refData()).containsKey("/pets/{id}");
        Assertions.assertThat(config.fuzzersConfig().getProperty("DummyAcceptHeaders.expectedResponseCode")).isEqualTo("403");
        Assertions.assertThat(config.errorLeaksKeywords()).containsExactly("json: cannot unmarshal", "fatal error: stack overflow");
        Assertions.assertThat(config.pathsRunOrder()).containsExactly("/v1/{resource}:setIamPolicy", "/v1/{resource}:getIamPolicy");
    }

    @Test
    void shouldResolveSubcommandOverridesBeforeRootDefaultsInDefaultProvider() throws IOException {
        Path configPath = tempDir.resolve("cats.yml");
        Files.writeString(configPath, """
                contract: https://example.com/root.yml
                lint:
                  contract: https://example.com/lint.yml
                  skipLinters:
                    - Versions
                """);
        CatsProjectConfig config = CatsProjectConfigLoader.load(configPath, true);
        CatsConfigDefaultProvider provider = new CatsConfigDefaultProvider(config);

        CommandLine.Model.CommandSpec rootSpec = CommandLine.Model.CommandSpec.create().name("cats");
        CommandLine.Model.OptionSpec rootContract = CommandLine.Model.OptionSpec.builder("-c", "--contract").type(String.class).build();
        rootSpec.addOption(rootContract);

        CommandLine.Model.CommandSpec lintSpec = CommandLine.Model.CommandSpec.create().name("lint");
        CommandLine.Model.OptionSpec lintContract = CommandLine.Model.OptionSpec.builder("-c", "--contract").type(String.class).build();
        CommandLine.Model.OptionSpec lintSkip = CommandLine.Model.OptionSpec.builder("--skipLinters", "--skipLinter").type(String.class).build();
        lintSpec.addOption(lintContract);
        lintSpec.addOption(lintSkip);

        Assertions.assertThat(provider.defaultValue(rootContract)).isEqualTo("https://example.com/root.yml");
        Assertions.assertThat(provider.defaultValue(lintContract)).isEqualTo("https://example.com/lint.yml");
        Assertions.assertThat(provider.defaultValue(lintSkip)).isEqualTo("Versions");
    }

    @Test
    void shouldIsolateInitAndReplayFromConflictingRootDefaultsAndResolveExtraPathOptions() throws IOException {
        Path configPath = tempDir.resolve("cats.yml");
        Files.writeString(configPath, """
                contract: openapi.yml
                server: http://localhost:8080
                options:
                  output: reports/fuzz
                  words: dict/words.txt
                  authRefreshScript: get-token-from-path
                compare:
                  baseline: reports/base
                  target: reports/current
                replay:
                  output: reports/replay-out
                  exportHar: exports/reproducer.har
                  exportFlow: exports/flow.yml
                triage:
                  exportRefData: exports/refData.yml
                  exportCorrelations: exports/correlations.yml
                  exportContractPatch: exports/overlay.yml
                  exportReproducers: exports/reproducers.sh
                template:
                  data: "@payloads/sample.json"
                """);
        CatsProjectConfig config = CatsProjectConfigLoader.load(configPath, true);
        CatsConfigDefaultProvider provider = new CatsConfigDefaultProvider(config);

        Assertions.assertThat(config.rootOptionDefaults())
                .containsEntry("words", tempDir.resolve("dict/words.txt").toAbsolutePath().normalize().toString())
                .containsEntry("authRefreshScript", "get-token-from-path");
        Assertions.assertThat(config.subcommandOptionDefaults().get("template"))
                .containsEntry("data", "@" + tempDir.resolve("payloads/sample.json").toAbsolutePath().normalize());
        Assertions.assertThat(config.subcommandOptionDefaults().get("triage"))
                .containsEntry("exportRefData", resolved("exports/refData.yml"))
                .containsEntry("exportCorrelations", resolved("exports/correlations.yml"))
                .containsEntry("exportContractPatch", resolved("exports/overlay.yml"))
                .containsEntry("exportReproducers", resolved("exports/reproducers.sh"));
        Assertions.assertThat(config.subcommandOptionDefaults().get("replay"))
                .containsEntry("exportHar", resolved("exports/reproducer.har"))
                .containsEntry("exportFlow", resolved("exports/flow.yml"));
        Assertions.assertThat(config.subcommandOptionDefaults().get("compare"))
                .containsEntry("baseline", tempDir.resolve("reports/base").toAbsolutePath().normalize().toString())
                .containsEntry("target", tempDir.resolve("reports/current").toAbsolutePath().normalize().toString());

        CommandLine.Model.CommandSpec initSpec = CommandLine.Model.CommandSpec.create().name("init");
        CommandLine.Model.OptionSpec initContract = CommandLine.Model.OptionSpec.builder("-c", "--contract").type(String.class).build();
        CommandLine.Model.OptionSpec initOutput = CommandLine.Model.OptionSpec.builder("-o", "--output").type(String.class).build();
        initSpec.addOption(initContract);
        initSpec.addOption(initOutput);

        Assertions.assertThat(provider.defaultValue(initContract)).isNull();
        Assertions.assertThat(provider.defaultValue(initOutput)).isNull();

        CommandLine.Model.CommandSpec replaySpec = CommandLine.Model.CommandSpec.create().name("replay");
        CommandLine.Model.OptionSpec replayOutput = CommandLine.Model.OptionSpec.builder("-o", "--output").type(String.class).build();
        CommandLine.Model.OptionSpec replayServer = CommandLine.Model.OptionSpec.builder("-s", "--server").type(String.class).build();
        replaySpec.addOption(replayOutput);
        replaySpec.addOption(replayServer);

        Assertions.assertThat(provider.defaultValue(replayServer)).isNull();
        Assertions.assertThat(provider.defaultValue(replayOutput))
                .isEqualTo(tempDir.resolve("reports/replay-out").toAbsolutePath().normalize().toString());
    }

    @Test
    void shouldInheritRootDefaultsOnlyForSubcommandOptionsOfTheSameShape() throws IOException {
        Path configPath = tempDir.resolve("cats.yml");
        Files.writeString(configPath, """
                options:
                  fuzzers: [HappyPath, RemoveFields]
                  paths: [/pets]
                  skipDeprecatedOperations: true
                """);
        CatsConfigDefaultProvider provider = new CatsConfigDefaultProvider(CatsProjectConfigLoader.load(configPath, true));

        CommandLine.Model.CommandSpec rootSpec = CommandLine.Model.CommandSpec.create().name("cats");
        rootSpec.addOption(CommandLine.Model.OptionSpec.builder("-f", "--fuzzers").type(List.class).auxiliaryTypes(String.class).build());
        rootSpec.addOption(CommandLine.Model.OptionSpec.builder("-p", "--paths").type(List.class).auxiliaryTypes(String.class).build());
        rootSpec.addOption(CommandLine.Model.OptionSpec.builder("--skipDeprecatedOperations").type(boolean.class).build());

        CommandLine.Model.CommandSpec listSpec = CommandLine.Model.CommandSpec.create().name("list");
        CommandLine.Model.OptionSpec listFuzzers = CommandLine.Model.OptionSpec.builder("-f", "--fuzzers").type(boolean.class).build();
        listSpec.addOption(listFuzzers);
        CommandLine.Model.CommandSpec lintSpec = CommandLine.Model.CommandSpec.create().name("lint");
        CommandLine.Model.OptionSpec lintPaths = CommandLine.Model.OptionSpec.builder("-p", "--paths").type(List.class).auxiliaryTypes(String.class).build();
        CommandLine.Model.OptionSpec lintSkipDeprecated = CommandLine.Model.OptionSpec.builder("--skipDeprecatedOperations").type(Boolean.class).build();
        lintSpec.addOption(lintPaths);
        lintSpec.addOption(lintSkipDeprecated);
        rootSpec.addSubcommand("list", listSpec);
        rootSpec.addSubcommand("lint", lintSpec);

        Assertions.assertThat(provider.defaultValue(rootSpec.findOption("--fuzzers"))).isEqualTo("HappyPath,RemoveFields");
        Assertions.assertThat(provider.defaultValue(listFuzzers)).isNull();
        Assertions.assertThat(provider.defaultValue(lintPaths)).isEqualTo("/pets");
        Assertions.assertThat(provider.defaultValue(lintSkipDeprecated)).isEqualTo("true");
    }

    @Test
    void shouldParseMultiEntryOneOfSelectionMapFromCatsYmlOptions() throws IOException {
        Path configPath = tempDir.resolve("cats.yml");
        Files.writeString(configPath, """
                options:
                  oneOfSelection:
                    petType: Cat
                    role: Admin
                """);
        CatsProjectConfig config = CatsProjectConfigLoader.load(configPath, true);
        ProcessingArguments processingArguments = new ProcessingArguments();
        CommandLine cmd = new CommandLine(processingArguments)
                .setDefaultValueProvider(new CatsConfigDefaultProvider(config));

        cmd.parseArgs();

        Assertions.assertThat(processingArguments.getXxxOfSelections())
                .containsEntry("petType", "Cat")
                .containsEntry("role", "Admin");
    }

    @Test
    void shouldRejectMultiEntryYamlMapForNonSplitMapOptions() throws IOException {
        Path configPath = tempDir.resolve("multi-header-option.yml");
        Files.writeString(configPath, """
                options:
                  header:
                    Authorization: "Bearer x"
                    X-Tenant: "acme"
                """);

        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(configPath, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("header")
                .hasMessageContaining("headers:");
    }

    @Test
    void shouldHandleNullCollectionsAndReturnDefensiveCopiesInCatsProjectConfig() {
        CatsProjectConfig fromNulls = new CatsProjectConfig(
                null, false, null, null, null, null, null, null, null, null, null, null, null);
        CatsProjectConfig empty = CatsProjectConfig.empty();

        Assertions.assertThat(fromNulls.rootOptionDefaults()).isEmpty();
        Assertions.assertThat(fromNulls.subcommandOptionDefaults()).isEmpty();
        Assertions.assertThat(fromNulls.headers()).isEmpty();
        Assertions.assertThat(fromNulls.refData()).isEmpty();
        Assertions.assertThat(fromNulls.queryParams()).isEmpty();
        Assertions.assertThat(fromNulls.urlParams()).isEmpty();
        Assertions.assertThat(fromNulls.correlations()).isEmpty();
        Assertions.assertThat(fromNulls.customProfiles()).isEmpty();
        Assertions.assertThat(fromNulls.fuzzersConfig()).isEmpty();
        Assertions.assertThat(fromNulls.errorLeaksKeywords()).isEmpty();
        Assertions.assertThat(fromNulls.pathsRunOrder()).isEmpty();
        Assertions.assertThat(empty.rootOptionDefaults()).isEmpty();

        Properties props = new Properties();
        props.setProperty("Fuzzer.expectedResponseCode", "403");
        CatsProjectConfig withProps = new CatsProjectConfig(
                null, true, Map.of("k", "v"), Map.of("lint", Map.of("a", "b")),
                Map.of("all", Map.of("h", "1")), Map.of(), Map.of(),
                Map.of("u", "1"), List.of(), Map.of(), props, Set.of("leak"), List.of("/a"));
        withProps.fuzzersConfig().setProperty("mutated", "yes");
        Assertions.assertThat(withProps.fuzzersConfig().getProperty("mutated")).isNull();
        Assertions.assertThat(withProps.fuzzersConfig().getProperty("Fuzzer.expectedResponseCode")).isEqualTo("403");
    }

    @Test
    void shouldHandleTypedValuesAbsolutePathsUrlsAndUnknownMultiMapGuidance() throws IOException {
        Path absContract = tempDir.resolve("abs-openapi.yml").toAbsolutePath().normalize();
        Path configPath = tempDir.resolve("typed-cats.yml");
        Files.writeString(configPath, """
                contract: "%s"
                server: http://localhost:8080
                options:
                  data: "@http://example.com/payload.json"
                  output: ""
                refData:
                  all:
                    empty: null
                    ratio: 1.5
                urlParams:
                  flag: true
                  count: 7
                lint: {}
                profiles:
                  minimal:
                    fuzzers:
                      - HappyPath
                """.formatted(absContract.toString().replace("\\", "\\\\")));

        CatsProjectConfig config = CatsProjectConfigLoader.load(configPath, true);

        Assertions.assertThat(config.rootOptionDefaults())
                .containsEntry("contract", absContract.toString())
                .containsEntry("data", "@http://example.com/payload.json")
                .containsEntry("output", "");
        Assertions.assertThat(config.subcommandOptionDefaults()).doesNotContainKey("lint");
        Assertions.assertThat(config.refData().get("all"))
                .containsEntry("empty", null)
                .containsKey("ratio");
        Assertions.assertThat(config.urlParams())
                .containsEntry("flag", true)
                .containsEntry("count", 7L);
        Assertions.assertThat(config.customProfiles().get("minimal").description()).isEmpty();

        Path unknownMultiMap = tempDir.resolve("unknown-multi-map.yml");
        Files.writeString(unknownMultiMap, """
                options:
                  customMap:
                    a: "1"
                    b: "2"
                """);
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(unknownMultiMap, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("pass repeated CLI flags instead");
    }

    @Test
    void shouldLoadResponseStatusMappingFromCatsYmlWithDefaultsAndValues() throws IOException {
        Path fullConfigPath = tempDir.resolve("cats-status-map.yml");
        Files.writeString(fullConfigPath, """
                options:
                  responseStatusField: envelope.status
                responseStatusMapping:
                  field: result.providerCode
                  whenHttpStatus: [200, 201]
                  values:
                    "0": 200
                    "ERR_INVALID": 400
                """);

        CatsProjectConfig full = CatsProjectConfigLoader.load(fullConfigPath, true);
        Assertions.assertThat(full.rootOptionDefaults()).containsEntry("responseStatusField", "envelope.status");
        Assertions.assertThat(full.responseStatusMapping().field()).isEqualTo("result.providerCode");
        Assertions.assertThat(full.responseStatusMapping().whenHttpStatus()).containsExactly(200, 201);
        Assertions.assertThat(full.responseStatusMapping().values())
                .containsEntry("0", 200)
                .containsEntry("ERR_INVALID", 400);

        Path minimalPath = tempDir.resolve("cats-status-map-minimal.yml");
        Files.writeString(minimalPath, """
                responseStatusMapping:
                  field: result.providerCode
                """);
        CatsProjectConfig minimal = CatsProjectConfigLoader.load(minimalPath, true);
        Assertions.assertThat(minimal.responseStatusMapping().field()).isEqualTo("result.providerCode");
        Assertions.assertThat(minimal.responseStatusMapping().whenHttpStatus()).containsExactly(200);
        Assertions.assertThat(minimal.responseStatusMapping().values()).isEmpty();
    }

    @Test
    void shouldRejectInvalidResponseStatusMappingInCatsYml() throws IOException {
        Path blankField = tempDir.resolve("invalid-status-field.yml");
        Files.writeString(blankField, """
                responseStatusMapping:
                  field: "  "
                """);
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(blankField, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("responseStatusMapping");

        Path badTrigger = tempDir.resolve("invalid-status-trigger.yml");
        Files.writeString(badTrigger, """
                responseStatusMapping:
                  field: result.providerCode
                  whenHttpStatus: [99]
                """);
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(badTrigger, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("whenHttpStatus");

        Path badMappedValue = tempDir.resolve("invalid-status-value.yml");
        Files.writeString(badMappedValue, """
                responseStatusMapping:
                  field: result.providerCode
                  values:
                    ERR: 700
                """);
        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(badMappedValue, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("values");
    }

    private String resolved(String relativePath) {
        return tempDir.resolve(relativePath).toAbsolutePath().normalize().toString();
    }
}
