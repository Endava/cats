package com.endava.cats.config;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

@QuarkusTest
class CatsConfigDiscoveryTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldPreferExplicitConfigFileOverContractAndWorkingDirectory() throws IOException {
        Path contractDir = Files.createDirectories(tempDir.resolve("api"));
        Path contractFile = contractDir.resolve("openapi.yml");
        Files.writeString(contractFile, "openapi: 3.0.3\n");
        Files.writeString(contractDir.resolve("cats.yml"), "profile: quick\n");
        Path explicitConfig = tempDir.resolve("custom-cats.yml");
        Files.writeString(explicitConfig, "profile: ci\n");

        Optional<CatsConfigDiscovery.DiscoveredConfig> found = CatsConfigDiscovery.discover(
                new String[]{"lint", "-c", contractFile.toString(), "--configFile=" + explicitConfig},
                tempDir);

        Assertions.assertThat(found).isPresent();
        Assertions.assertThat(found.get().path()).isEqualTo(explicitConfig.toAbsolutePath().normalize());
        Assertions.assertThat(found.get().explicit()).isTrue();
    }

    @Test
    void shouldDiscoverCatsYmlBeforeCatsYamlInContractDirectory() throws IOException {
        Path contractDir = Files.createDirectories(tempDir.resolve("spec"));
        Path contractFile = contractDir.resolve("openapi.yml");
        Files.writeString(contractFile, "openapi: 3.0.3\n");
        Path yml = contractDir.resolve("cats.yml");
        Path yaml = contractDir.resolve("cats.yaml");
        Files.writeString(yml, "profile: ci\n");
        Files.writeString(yaml, "profile: quick\n");

        Optional<CatsConfigDiscovery.DiscoveredConfig> found = CatsConfigDiscovery.discover(
                new String[]{"-c", contractFile.toString()},
                tempDir);

        Assertions.assertThat(found).isPresent();
        Assertions.assertThat(found.get().path()).isEqualTo(yml.toAbsolutePath().normalize());
        Assertions.assertThat(found.get().explicit()).isFalse();
    }

    @Test
    void shouldFallbackToCatsYamlWhenCatsYmlAbsent() throws IOException {
        Path projectDir = Files.createDirectories(tempDir.resolve("repo"));
        Files.createDirectories(projectDir.resolve(".git"));
        Path yaml = projectDir.resolve("cats.yaml");
        Files.writeString(yaml, "profile: quick\n");

        Optional<CatsConfigDiscovery.DiscoveredConfig> found = CatsConfigDiscovery.discover(
                new String[]{"lint"},
                projectDir);

        Assertions.assertThat(found).isPresent();
        Assertions.assertThat(found.get().path()).isEqualTo(yaml.toAbsolutePath().normalize());
        Assertions.assertThat(found.get().explicit()).isFalse();
    }

    @Test
    void shouldWalkUpToGitRootInclusiveAndStopAtGitBoundary() throws IOException {
        Path outerConfig = tempDir.resolve("cats.yml");
        Files.writeString(outerConfig, "profile: full\n");

        Path repoRoot = Files.createDirectories(tempDir.resolve("repo"));
        Files.createDirectories(repoRoot.resolve(".git"));
        Path nestedDir = Files.createDirectories(repoRoot.resolve("services/orders/sub"));

        // No cats.yml inside repo -> must stop at .git and NOT pick up outerConfig
        Optional<CatsConfigDiscovery.DiscoveredConfig> notFound = CatsConfigDiscovery.discover(
                new String[]{"lint"},
                nestedDir);
        Assertions.assertThat(notFound).isEmpty();

        // Adding cats.yml at repoRoot (.git directory) -> must be discovered from nestedDir
        Path repoConfig = repoRoot.resolve("cats.yml");
        Files.writeString(repoConfig, "profile: ci\n");

        Optional<CatsConfigDiscovery.DiscoveredConfig> found = CatsConfigDiscovery.discover(
                new String[]{"lint"},
                nestedDir);
        Assertions.assertThat(found).isPresent();
        Assertions.assertThat(found.get().path()).isEqualTo(repoConfig.toAbsolutePath().normalize());
        Assertions.assertThat(found.get().explicit()).isFalse();
    }

    @Test
    void shouldSearchOnlyWorkingDirectoryWhenNotInsideGitRepository() throws IOException {
        Files.writeString(tempDir.resolve("cats.yml"), "profile: full\n");
        Path nestedDir = Files.createDirectories(tempDir.resolve("no-git/project"));

        Assertions.assertThat(CatsConfigDiscovery.discover(new String[]{"lint"}, nestedDir)).isEmpty();

        Path localConfig = nestedDir.resolve("cats.yml");
        Files.writeString(localConfig, "profile: ci\n");

        Assertions.assertThat(CatsConfigDiscovery.discover(new String[]{"lint"}, nestedDir))
                .map(CatsConfigDiscovery.DiscoveredConfig::path)
                .contains(localConfig.toAbsolutePath().normalize());
    }

    @Test
    void shouldIgnoreLegacyDotCatsPropertiesAndRemoteContractUrls() throws IOException {
        Path repoRoot = Files.createDirectories(tempDir.resolve("legacy-repo"));
        Files.createDirectories(repoRoot.resolve(".git"));
        Files.writeString(repoRoot.resolve(".cats.properties"), "skipLinters=Versions\n");
        Files.writeString(repoRoot.resolve("cats.properties"), "skipLinters=Versions\n");
        Path contractFile = repoRoot.resolve("openapi.yml");
        Files.writeString(contractFile, "openapi: 3.0.3\n");

        Assertions.assertThat(CatsConfigDiscovery.discover(new String[]{"lint", "-c", contractFile.toString()}, repoRoot))
                .isEmpty();
        Assertions.assertThat(CatsConfigDiscovery.discover(new String[]{"lint", "-c", "https://example.com/openapi.yml"}, repoRoot))
                .isEmpty();
    }

    @Test
    void shouldThrowWhenExplicitConfigFileDoesNotExist() {
        Path missing = tempDir.resolve("does-not-exist.yml");
        String[] args = {"lint", "--configFile", missing.toString()};

        Assertions.assertThatThrownBy(() -> CatsConfigDiscovery.discover(args, tempDir))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("Config file does not exist");
    }

    @Test
    void shouldRejectLegacyPropertiesWhenPassedExplicitly() throws IOException {
        Path legacyProps = tempDir.resolve(".cats.properties");
        Files.writeString(legacyProps, "skipLinters=Versions\n");
        String[] args = {"lint", "--config-file", legacyProps.toString()};

        Assertions.assertThatThrownBy(() -> CatsConfigDiscovery.discover(args, tempDir))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("cats.yml")
                .hasMessageContaining("cats init");
    }

    @Test
    void shouldDiscoverConfigFromAttachedShortContractOption() throws IOException {
        Path contractDir = Files.createDirectories(tempDir.resolve("attached-spec"));
        Path contractFile = contractDir.resolve("openapi.yml");
        Path configFile = contractDir.resolve("cats.yml");
        Files.writeString(contractFile, "openapi: 3.0.3\n");
        Files.writeString(configFile, "profile: ci\n");

        Optional<CatsConfigDiscovery.DiscoveredConfig> found = CatsConfigDiscovery.discover(
                new String[]{"lint", "-c" + contractFile}, tempDir);

        Assertions.assertThat(found).isPresent();
        Assertions.assertThat(found.get().path()).isEqualTo(configFile.toAbsolutePath().normalize());
        Assertions.assertThat(found.get().explicit()).isFalse();
    }

    @Test
    void shouldHandleBlankExplicitPathEndOfOptionsNullArgsAndMissingContractDir() {
        Assertions.assertThatThrownBy(() -> CatsConfigDiscovery.discover(new String[]{"--configFile="}, tempDir))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("must not be blank");

        Assertions.assertThat(CatsConfigDiscovery.discover(new String[]{null, "--", "--configFile", "missing.yml"}, tempDir))
                .isEmpty();
        Assertions.assertThat(CatsConfigDiscovery.discover(new String[]{"-c", tempDir.resolve("no-such-dir/api.yml").toString()}, tempDir))
                .isEmpty();
        Assertions.assertThat(CatsConfigDiscovery.discover(null, tempDir)).isEmpty();
        Assertions.assertThat(CatsConfigDiscovery.discover(new String[]{"--", "noop"})).isNotNull();
    }

    @Test
    void shouldNotSkipWorkingDirectoryConfigWhenContractOptionIsBlank() throws IOException {
        Path parentDir = Files.createDirectories(tempDir.resolve("blank-contract-parent"));
        Path childDir = Files.createDirectories(parentDir.resolve("service"));
        Path parentConfig = parentDir.resolve("cats.yml");
        Path childConfig = childDir.resolve("cats.yml");
        Files.writeString(parentConfig, "profile: full\n");
        Files.writeString(childConfig, "profile: ci\n");

        Optional<CatsConfigDiscovery.DiscoveredConfig> found = CatsConfigDiscovery.discover(
                new String[]{"lint", "--contract="}, childDir);

        Assertions.assertThat(found).isPresent();
        Assertions.assertThat(found.get().path()).isEqualTo(childConfig.toAbsolutePath().normalize());
    }
}
