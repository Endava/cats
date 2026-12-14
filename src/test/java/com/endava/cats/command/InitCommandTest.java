package com.endava.cats.command;

import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.config.CatsProjectConfigLoader;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@QuarkusTest
class InitCommandTest {

    @Test
    void shouldGenerateUnifiedCatsConfigAndPreserveExistingUnlessForceSet(@TempDir Path tempDir) throws Exception {
        InitCommand initCommand = new InitCommand();
        initCommand.contract = "src/test/resources/petstore.yml";
        initCommand.outputDir = tempDir.toFile();

        initCommand.run();

        Assertions.assertThat(initCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        Path catsYml = tempDir.resolve("cats.yml");
        Assertions.assertThat(catsYml).exists();
        Assertions.assertThat(tempDir.resolve("functionalTests.yml")).exists();
        Assertions.assertThat(tempDir.resolve("headers.yml")).doesNotExist();
        Assertions.assertThat(tempDir.resolve("refData.yml")).doesNotExist();
        Assertions.assertThat(initCommand.getLastResult().writtenFiles())
                .containsExactly("cats.yml", "functionalTests.yml");
        Assertions.assertThat(initCommand.getLastResult().suggestedCommand())
                .isEqualTo("cats --configFile " + catsYml);
        String catsYmlContent = Files.readString(catsYml);
        Assertions.assertThat(catsYmlContent)
                .contains("yaml-language-server")
                .contains("profile: ci")
                .contains("headers:")
                .contains("hook_id");
        Assertions.assertThat(Files.readString(tempDir.resolve("functionalTests.yml"))).contains("steps:");

        // Generated cats.yml must pass strict JSON Schema validation
        CatsProjectConfig parsed = CatsProjectConfigLoader.load(catsYml, true);
        Assertions.assertThat(parsed.rootOptionDefaults()).containsEntry("profile", "ci");
        Assertions.assertThat(parsed.headers()).containsKey("all");
        Assertions.assertThat(parsed.refData()).isNotEmpty();

        // Second run without --force should skip existing files
        initCommand.json = true;
        initCommand.run();
        Assertions.assertThat(initCommand.getLastResult().writtenFiles()).isEmpty();
        Assertions.assertThat(initCommand.getLastResult().skippedFiles())
                .containsExactly("cats.yml", "functionalTests.yml");

        // Run with --force overwrites existing files
        initCommand.force = true;
        initCommand.run();
        Assertions.assertThat(initCommand.getLastResult().writtenFiles())
                .containsExactly("cats.yml", "functionalTests.yml");
    }

    @Test
    void shouldInstallSkillsForAllPlatformsInProjectDirectory(@TempDir Path tempDir) throws Exception {
        InitCommand initCommand = new InitCommand();
        initCommand.skillPlatforms = List.of("all");
        initCommand.outputDir = tempDir.toFile();

        initCommand.run();

        Assertions.assertThat(initCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        Assertions.assertThat(initCommand.getLastResult().writtenFiles()).hasSize(30);
        Assertions.assertThat(tempDir.resolve(".devin/skills/cats/SKILL.md")).exists();
        Assertions.assertThat(tempDir.resolve(".agents/skills/cats-analyze-api/SKILL.md")).exists();
        Assertions.assertThat(tempDir.resolve(".devin/skills/cats-write-lint-rules/SKILL.md")).exists();
        Assertions.assertThat(tempDir.resolve(".claude/skills/cats-write-tests/SKILL.md")).exists();
        Assertions.assertThat(tempDir.resolve(".opencode/skills/cats-fuzz-api/SKILL.md")).exists();
        Assertions.assertThat(tempDir.resolve(".cursor/skills/cats-triage-results/SKILL.md")).exists();
        Assertions.assertThat(Files.readString(tempDir.resolve(".devin/skills/cats-write-lint-rules/SKILL.md")))
                .contains("--rules")
                .contains("expect:");
        Assertions.assertThat(Files.readString(tempDir.resolve(".claude/skills/cats-write-tests/SKILL.md")))
                .contains("--functionalFlow")
                .doesNotContain("functionalFuzzerFile");
    }

    @Test
    void shouldInstallSkillsForSelectedPlatformsGlobally(@TempDir Path tempHome) {
        InitCommand initCommand = new InitCommand();
        initCommand.skillPlatforms = List.of("devin", "claude", "opencode");
        initCommand.globalSkills = true;
        initCommand.userHomeDir = tempHome;

        initCommand.run();

        Assertions.assertThat(initCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        Assertions.assertThat(initCommand.getLastResult().writtenFiles()).hasSize(18);
        Assertions.assertThat(tempHome.resolve(".config/devin/skills/cats/SKILL.md")).exists();
        Assertions.assertThat(tempHome.resolve(".config/devin/skills/cats-write-lint-rules/SKILL.md")).exists();
        Assertions.assertThat(tempHome.resolve(".claude/skills/cats-fuzz-api/SKILL.md")).exists();
        Assertions.assertThat(tempHome.resolve(".config/opencode/skills/cats-triage-results/SKILL.md")).exists();
        Assertions.assertThat(tempHome.resolve(".cursor/skills/cats/SKILL.md")).doesNotExist();

        // Second run without --force skips existing global skill files
        initCommand.run();
        Assertions.assertThat(initCommand.getLastResult().writtenFiles()).isEmpty();
        Assertions.assertThat(initCommand.getLastResult().skippedFiles()).hasSize(18);
    }

    @Test
    void shouldReturnUsageExitCodeWhenNeitherContractNorSkillsProvided(@TempDir Path tempDir) {
        InitCommand initCommand = new InitCommand();
        initCommand.outputDir = tempDir.toFile();

        initCommand.run();

        Assertions.assertThat(initCommand.getExitCode()).isEqualTo(CommandLine.ExitCode.USAGE);
    }

    @Test
    void shouldReturnSoftwareExitCodeWhenContractIsMissing(@TempDir Path tempDir) {
        InitCommand initCommand = new InitCommand();
        initCommand.contract = "src/test/resources/non_existent_spec.yml";
        initCommand.outputDir = tempDir.toFile();

        initCommand.run();

        Assertions.assertThat(initCommand.getExitCode()).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @Test
    void shouldExtractAllSecuritySchemeTypesAndHandlePlatformAliases() {
        OpenAPI api = new OpenAPI();
        Assertions.assertThat(InitCommand.extractSecurityHeaders(api)).containsEntry("Authorization", "Bearer $$API_TOKEN");

        Components components = new Components()
                .addSecuritySchemes("basicAuth", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("basic"))
                .addSecuritySchemes("headerKey", new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.HEADER).name("X-API-Key"))
                .addSecuritySchemes("queryKey", new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.QUERY).name("api_key"))
                .addSecuritySchemes("oauth", new SecurityScheme()
                        .type(SecurityScheme.Type.OAUTH2))
                .addSecuritySchemes("mtls", new SecurityScheme()
                        .type(SecurityScheme.Type.MUTUALTLS));
        api.setComponents(components);

        Map<String, String> headers = InitCommand.extractSecurityHeaders(api);
        Assertions.assertThat(headers).containsKeys("Authorization", "X-API-Key");

        Assertions.assertThat(InitCommand.AgentPlatform.parsePlatforms(List.of("codex", "cursor")))
                .containsExactlyInAnyOrder(InitCommand.AgentPlatform.CODEX, InitCommand.AgentPlatform.CURSOR);
        Assertions.assertThat(InitCommand.AgentPlatform.parsePlatforms(null)).hasSize(5);
        List<String> unknownPlatforms = List.of("unknown-agent");
        Assertions.assertThatThrownBy(() -> InitCommand.AgentPlatform.parsePlatforms(unknownPlatforms))
                .isInstanceOf(IllegalArgumentException.class);

        Assertions.assertThat(InitCommand.AgentPlatform.DEVIN.id()).isEqualTo("devin");
        Assertions.assertThat(InitCommand.AgentPlatform.parsePlatforms(List.of("  "))).hasSize(5);
        Assertions.assertThatThrownBy(() -> InitCommand.loadBundledSkillContent("non-existent-skill"))
                .isInstanceOf(IOException.class);

        // Cover bearer HTTP scheme, null scheme in map, and empty headers fallback
        Components bearerComp = new Components()
                .addSecuritySchemes("bearerAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer"))
                .addSecuritySchemes("nullType", new SecurityScheme());
        Assertions.assertThat(InitCommand.extractSecurityHeaders(new OpenAPI().components(bearerComp)))
                .containsEntry("Authorization", "Bearer $$BEARERAUTH_TOKEN");
        Components onlyMtls = new Components()
                .addSecuritySchemes("mtls", new SecurityScheme().type(SecurityScheme.Type.MUTUALTLS));
        Assertions.assertThat(InitCommand.extractSecurityHeaders(new OpenAPI().components(onlyMtls)))
                .containsEntry("Authorization", "Bearer $$API_TOKEN");
    }

    @Test
    void shouldScaffoldContractWithAllResolvedPathParamsAndPostOnlyFirstOperation(@TempDir Path tempDir) throws Exception {
        Path specFile = tempDir.resolve("resolved-spec.yml");
        Files.writeString(specFile, """
                openapi: 3.0.0
                info:
                  title: Resolved Spec
                  version: 1.0.0
                servers:
                  - url: /relative-server
                paths:
                  /orders:
                    post:
                      responses:
                        '201':
                          description: Created
                  /orders/{orderId}:
                    get:
                      responses:
                        '200':
                          description: OK
                """);
        InitCommand cmd = new InitCommand();
        cmd.contract = specFile.toString();
        cmd.outputDir = tempDir.toFile();
        cmd.run();
        Assertions.assertThat(cmd.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        Path catsYml = tempDir.resolve("cats.yml");
        Assertions.assertThat(Files.readString(catsYml))
                .contains("All path parameters have matching POST producers");
        CatsProjectConfig parsed = CatsProjectConfigLoader.load(catsYml, true);
        Assertions.assertThat(parsed.refData()).isEmpty();
        Assertions.assertThat(Files.readString(tempDir.resolve("functionalTests.yml")))
                .contains("POST: \"/orders\"");
    }

    @Test
    void shouldRelativizeContractPathWhenScaffoldingIntoSubdirectory(@TempDir Path tempDir) {
        Path subDir = tempDir.resolve("config");
        InitCommand cmd = new InitCommand();
        cmd.contract = "src/test/resources/petstore.yml";
        cmd.outputDir = subDir.toFile();

        cmd.run();

        Assertions.assertThat(cmd.getExitCode()).isEqualTo(CommandLine.ExitCode.OK);
        CatsProjectConfig parsed = CatsProjectConfigLoader.load(subDir.resolve("cats.yml"), true);
        Assertions.assertThat(Path.of(parsed.rootOptionDefaults().get("contract")))
                .isEqualTo(Path.of("src/test/resources/petstore.yml").toAbsolutePath().normalize());
    }
}
