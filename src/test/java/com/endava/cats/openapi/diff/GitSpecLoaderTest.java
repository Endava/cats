package com.endava.cats.openapi.diff;

import com.endava.cats.exception.CatsUsageException;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class GitSpecLoaderTest {

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {
            "git:-flag:openapi.yml",
            "git:--exec=bad:openapi.yml",
            "git:main;rm -rf /:openapi.yml",
            "git:main:-badpath.yml",
            "git:main",
            "git::openapi.yml",
            "git:main:"
    })
    void shouldRejectUnsafeOrMalformedGitSpecs(String badSpec) {
        Assertions.assertThatThrownBy(() -> GitSpecLoader.parseGitRefSpec(badSpec))
                .isInstanceOf(CatsUsageException.class);
    }

    @Test
    void shouldLoadBaseSpecFromLocalFileAndGitCommit() throws Exception {
        Path specFile = tempDir.resolve("openapi.yml");
        Files.writeString(specFile, """
                openapi: 3.0.3
                info: { title: GitTest, version: "1.0.0" }
                paths:
                  /ping:
                    get:
                      responses:
                        '200': { description: OK }
                """);

        OpenAPI fromFile = GitSpecLoader.load(specFile.toString());
        Assertions.assertThat(fromFile.getPaths()).containsKey("/ping");

        runGit(tempDir, List.of("init"));
        runGit(tempDir, List.of("add", "openapi.yml"));
        runGit(tempDir, List.of("-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-m", "init"));

        OpenAPI fromGit = GitSpecLoader.load("git:HEAD:openapi.yml", tempDir);
        Assertions.assertThat(fromGit.getPaths()).containsKey("/ping");

        Assertions.assertThatThrownBy(() -> GitSpecLoader.load("git:nonexistent-branch-xyz:openapi.yml", tempDir))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("git fetch origin nonexistent-branch-xyz");
    }

    @Test
    void shouldMaterializeMultiFileGitSpecIdenticallyToDisk() throws Exception {
        Path apiDir = Files.createDirectories(tempDir.resolve("api/schemas"));
        Path schemaFile = apiDir.resolve("pet.yml");
        Files.writeString(schemaFile, """
                type: object
                required: [name]
                properties:
                  name: { type: string, minLength: 2 }
                """);
        Path rootSpec = tempDir.resolve("api/openapi.yml");
        Files.writeString(rootSpec, """
                openapi: 3.0.3
                info: { title: MultiGit, version: "1.0.0" }
                paths:
                  /pets:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: './schemas/pet.yml'
                      responses:
                        '201': { description: Created }
                """);

        runGit(tempDir, List.of("init"));
        runGit(tempDir, List.of("add", "api"));
        runGit(tempDir, List.of("-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-m", "multi-file"));

        OpenAPI fromGit = GitSpecLoader.load("git:HEAD:api/openapi.yml", tempDir);
        OpenAPI fromDisk = GitSpecLoader.load(rootSpec.toString());

        SpecDiffModels.SpecDiffResult diff = OpenApiSpecDiff.diff("git:HEAD:api/openapi.yml", fromGit, fromDisk);
        Assertions.assertThat(diff.hasChanges()).isFalse();
        Assertions.assertThat(diff.breakingChanges()).isEmpty();
    }

    @Test
    void shouldFailWithUsageExceptionWhenBaseFileMissing() {
        Assertions.assertThatThrownBy(() -> GitSpecLoader.load(tempDir.resolve("missing.yml").toString()))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("not found");
    }

    private static void runGit(Path dir, List<String> args) throws Exception {
        List<String> cmd = new java.util.ArrayList<>();
        cmd.add("git");
        cmd.addAll(args);
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        int exit = p.waitFor();
        Assertions.assertThat(exit).as("git %s", args).isZero();
    }
}
