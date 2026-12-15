package com.endava.cats.openapi.portfolio;

import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class PortfolioContractDiscoveryTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldDiscoverFromDirectoryGlobFileGlobAndExactPathsWhileSkippingFragmentsAndExcludes() throws IOException {
        Path svcA = Files.createDirectories(tempDir.resolve("svc_a_contract"));
        Path svcAComp = Files.createDirectories(svcA.resolve("components/schemas"));
        Path svcB = Files.createDirectories(tempDir.resolve("svc_b_contract"));
        Path svcC = Files.createDirectories(tempDir.resolve("other_service"));
        Path ignoredGit = Files.createDirectories(svcA.resolve(".git"));

        Path specA = svcA.resolve("svc_a.openapi.yaml");
        Path fragmentA = svcAComp.resolve("common.yaml");
        Path overlayA = svcA.resolve("fix.overlay.yaml");
        Path gitFake = ignoredGit.resolve("fake.yaml");
        Path specB = svcB.resolve("api.json");
        Path specC = svcC.resolve("c.yaml");

        Files.writeString(specA, "openapi: 3.0.3\ninfo:\n  title: A\npaths: {}\n", StandardCharsets.UTF_8);
        Files.writeString(fragmentA, "Common:\n  type: object\n", StandardCharsets.UTF_8);
        Files.writeString(overlayA, "overlay: 1.0.0\ninfo:\n  title: Ov\nactions: []\n", StandardCharsets.UTF_8);
        Files.writeString(gitFake, "openapi: 3.0.0\npaths: {}\n", StandardCharsets.UTF_8);
        Files.writeString(specB, "{\"openapi\": \"3.1.0\", \"paths\": {}}", StandardCharsets.UTF_8);
        Files.writeString(specC, "swagger: '2.0'\npaths: {}\n", StandardCharsets.UTF_8);

        List<Path> byDirGlob = PortfolioContractDiscovery.discover(
                List.of(tempDir.resolve("*_contract").toString()), List.of());
        Assertions.assertThat(byDirGlob).containsExactly(specA.toAbsolutePath().normalize(), specB.toAbsolutePath().normalize());

        List<Path> byRecursiveGlobWithExclude = PortfolioContractDiscovery.discover(
                List.of(tempDir.resolve("**/*.{yaml,json}").toString()),
                List.of("**/svc_b_contract/**"));
        Assertions.assertThat(byRecursiveGlobWithExclude).containsExactly(
                specC.toAbsolutePath().normalize(), specA.toAbsolutePath().normalize());

        List<Path> byRelativeExclude = PortfolioContractDiscovery.discover(
                List.of(tempDir.resolve("*_contract").toString()),
                List.of("svc_b_contract/**"));
        Assertions.assertThat(byRelativeExclude).containsExactly(specA.toAbsolutePath().normalize());

        Path rootSpec = tempDir.resolve("root.yaml");
        Files.writeString(rootSpec, "openapi: 3.0.0\npaths: {}\n", StandardCharsets.UTF_8);

        List<Path> byZeroDepthGlobstar = PortfolioContractDiscovery.discover(
                List.of(tempDir.resolve("**/*.yaml").toString()),
                List.of("**/other_service/**"));
        Assertions.assertThat(byZeroDepthGlobstar).contains(
                rootSpec.toAbsolutePath().normalize(),
                specA.toAbsolutePath().normalize());

        List<Path> byExactFoldersAndFile = PortfolioContractDiscovery.discover(
                List.of(svcA.toString(), specC.toString()), List.of());
        Assertions.assertThat(byExactFoldersAndFile).containsExactly(
                specC.toAbsolutePath().normalize(), specA.toAbsolutePath().normalize());
    }

    @Test
    void shouldHandleEmptyOrMissingInputsAndFormatDisplayNames() throws IOException {
        Assertions.assertThat(PortfolioContractDiscovery.discover(null, null)).isEmpty();
        Assertions.assertThat(PortfolioContractDiscovery.discover(List.of(), List.of())).isEmpty();
        Assertions.assertThat(PortfolioContractDiscovery.discover(List.of("   ", tempDir.resolve("nope").toString()), List.of(" "))).isEmpty();
        Assertions.assertThat(PortfolioContractDiscovery.discover(List.of(tempDir.resolve("missing_dir/*.yaml").toString()), List.of())).isEmpty();
        Assertions.assertThat(PortfolioContractDiscovery.discover(List.of("~/cats-nonexistent-portfolio-xyz-9999"), List.of())).isEmpty();

        Path jsonOverlay = tempDir.resolve("ov.json");
        Path pkgJson = tempDir.resolve("package.json");
        Path textFile = tempDir.resolve("readme.txt");
        Path validSpec = tempDir.resolve("valid.yml");
        Files.writeString(jsonOverlay, "{\"overlay\": \"1.0.0\", \"actions\": []}", StandardCharsets.UTF_8);
        Files.writeString(pkgJson, "{\"openapi\": \"3.0.0\"}", StandardCharsets.UTF_8);
        Files.writeString(textFile, "openapi: 3.0.0\n", StandardCharsets.UTF_8);
        Files.writeString(validSpec, "openapi: 3.0.0\npaths: {}\n", StandardCharsets.UTF_8);

        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(null)).isFalse();
        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(tempDir)).isFalse();
        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(jsonOverlay)).isFalse();
        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(pkgJson)).isFalse();
        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(textFile)).isFalse();
        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(validSpec)).isTrue();

        Assertions.assertThat(PortfolioContractDiscovery.discover(
                List.of(validSpec.toString()), List.of("valid.yml"))).isEmpty();

        Path subDir = Files.createDirectories(tempDir.resolve("trailing_contract"));
        Path subSpec = subDir.resolve("api.yaml");
        Files.writeString(subSpec, "openapi: 3.0.0\npaths: {}\n", StandardCharsets.UTF_8);
        Assertions.assertThat(PortfolioContractDiscovery.discover(
                List.of(tempDir.resolve("trailing_contract/").toString(), tempDir.resolve("trailing_*/").toString()), List.of()))
                .containsExactly(subSpec.toAbsolutePath().normalize());

        Path sample = Path.of("/repos/payments_contract/payments.yaml");
        Assertions.assertThat(PortfolioContractDiscovery.contractDisplayName(null, false)).isEqualTo("unknown");
        Assertions.assertThat(PortfolioContractDiscovery.contractDisplayName(Path.of("standalone.yaml"), false)).isEqualTo("standalone.yaml");
        Assertions.assertThat(PortfolioContractDiscovery.contractDisplayName(sample, false)).isEqualTo("payments_contract");
        Assertions.assertThat(PortfolioContractDiscovery.contractDisplayName(sample, true)).isEqualTo("payments_contract/payments.yaml");

        PortfolioContext emptyCtx = new PortfolioContext(null, null);
        Assertions.assertThat(emptyCtx.contracts()).isEmpty();
        Assertions.assertThat(emptyCtx.parseFailures()).isEmpty();
        Assertions.assertThat(emptyCtx.contractCount()).isZero();
    }

    @Test
    void shouldHandleEdgeGlobsTrailingSlashesQuestionMarksAndInvalidInputs() throws IOException {
        Path svc1 = Files.createDirectories(tempDir.resolve("svc1"));
        Path svc2 = Files.createDirectories(tempDir.resolve("svc2"));
        Path ignoredFixtures = Files.createDirectories(tempDir.resolve("fixtures"));
        Path spec1 = svc1.resolve("api.yaml");
        Path spec2 = svc2.resolve("api.yaml");
        Path ignoredSpec = ignoredFixtures.resolve("api.yaml");
        Files.writeString(spec1, "openapi: 3.0.3\npaths: {}\n", StandardCharsets.UTF_8);
        Files.writeString(spec2, "openapi: 3.0.3\npaths: {}\n", StandardCharsets.UTF_8);
        Files.writeString(ignoredSpec, "openapi: 3.0.3\npaths: {}\n", StandardCharsets.UTF_8);

        List<Path> singleCharGlob = PortfolioContractDiscovery.discover(
                List.of(tempDir.resolve("svc?").toString()), List.of("svc2"));
        Assertions.assertThat(singleCharGlob).containsExactly(spec1.toAbsolutePath().normalize());

        List<Path> braceGlob = PortfolioContractDiscovery.discover(
                List.of(tempDir.resolve("{svc1,fixtures}/api.yaml").toString()), List.of());
        Assertions.assertThat(braceGlob).containsExactly(spec1.toAbsolutePath().normalize());

        Path invalidUtf8 = tempDir.resolve("broken.yaml");
        Files.write(invalidUtf8, new byte[]{(byte) 0xFF, (byte) 0xFE});
        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(invalidUtf8)).isFalse();

        Path jsonWithOverlayProp = svc1.resolve("maps.json");
        Files.writeString(jsonWithOverlayProp,
                "{\"openapi\":\"3.0.3\",\"paths\":{},\"components\":{\"schemas\":{\"Layer\":{\"properties\":{\"overlay\":{\"type\":\"boolean\"}}}}}}",
                StandardCharsets.UTF_8);
        Path jsonOverlayDoc = svc1.resolve("patch.overlay.json");
        Files.writeString(jsonOverlayDoc,
                "{\"overlay\":\"1.0.0\",\"actions\":[{\"target\":\"$.info\",\"update\":{\"openapi\":\"3.0.3\"}}]}",
                StandardCharsets.UTF_8);
        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(jsonWithOverlayProp)).isTrue();
        Assertions.assertThat(PortfolioContractDiscovery.isRootOpenApiFile(jsonOverlayDoc)).isFalse();

        Assertions.assertThat(PortfolioContractDiscovery.discover(List.of("bad\0path"), List.of())).isEmpty();
        Assertions.assertThat(PortfolioContractDiscovery.discover(List.of("nonexistent-pattern-*.yaml"), List.of())).isEmpty();
        Assertions.assertThat(PortfolioContractDiscovery.contractDisplayName(Path.of("/"), false)).isEqualTo("/");
    }
}
