package com.endava.cats.openapi.diff;

import com.endava.cats.exception.CatsUsageException;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
            "git:main: ",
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
        String missingSpec = tempDir.resolve("missing.yml").toString();
        Assertions.assertThatThrownBy(() -> GitSpecLoader.load(missingSpec))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("not found");
    }

    @Test
    void shouldLoadABaseSpecOverHttp() throws Exception {
        byte[] spec = """
                openapi: 3.0.3
                info: { title: Remote, version: "1.0" }
                paths:
                  /ping:
                    get:
                      responses: { '200': { description: OK } }
                """.getBytes(StandardCharsets.UTF_8);
        InetAddress loopback = InetAddress.getLoopbackAddress();
        HttpServer server = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        server.createContext("/openapi.yml", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/yaml");
                exchange.sendResponseHeaders(200, spec.length);
                exchange.getResponseBody().write(spec);
            }
        });
        server.start();
        try {
            String host = loopback instanceof Inet6Address ? "[" + loopback.getHostAddress() + "]" : loopback.getHostAddress();
            String url = "http://" + host + ":" + server.getAddress().getPort() + "/openapi.yml";
            Assertions.assertThat(GitSpecLoader.load(url).getPaths()).containsOnlyKeys("/ping");
        } finally {
            server.stop(0);
        }
    }

    private static void runGit(Path dir, List<String> args) throws Exception {
        List<String> cmd = new java.util.ArrayList<>();
        cmd.add("git");
        cmd.addAll(args);
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        int exit = p.waitFor();
        Assertions.assertThat(exit).as("git %s", args).isZero();
    }

    @Test
    void shouldRejectBlankBaseSpecLocation() {
        Assertions.assertThatThrownBy(() -> GitSpecLoader.load("  "))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("must not be blank");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "{broken", "summary: no refs"})
    void shouldReturnNoRelativeReferencesForEmptyOrUnreadableDocuments(String contents) {
        Assertions.assertThat(GitSpecLoader.extractRelativeExternalRefs(contents)).isEmpty();
    }

    @Test
    void shouldCollectOnlyUniqueLocalFileReferencesThroughObjectsAndArrays() {
        String contents = """
                {"one":{"$ref":"./pet.json#/Pet"},"nested":[{"$ref":"./pet.json#/Name"},
                {"$ref":"other.yml"},{"$ref":"#local"},{"$ref":"http://example.test/remote.yml"},
                {"$ref":"https://example.test/remote.yml"},{"$ref":"/root.yml"},{"$ref":" "},{"$ref":12}]}
                """;

        Assertions.assertThat(GitSpecLoader.extractRelativeExternalRefs(contents))
                .containsExactly("./pet.json", "other.yml");
    }

    @Test
    void shouldLoadSharedTransitiveReferencesFromTheCommit() throws Exception {
        Files.writeString(tempDir.resolve("openapi.yml"), """
                openapi: 3.0.3
                info: { title: Nested, version: "1.0.0" }
                paths:
                  /pets:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema: { $ref: './models/pet.yml' }
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'models/pet.yml' }
                """);
        Files.createDirectory(tempDir.resolve("models"));
        Files.writeString(tempDir.resolve("models/pet.yml"), """
                type: object
                properties:
                  name: { $ref: '../name.yml' }
                """);
        Files.writeString(tempDir.resolve("name.yml"), "type: string\nminLength: 4\n");
        runGit(tempDir, List.of("init"));
        runGit(tempDir, List.of("add", "."));
        runGit(tempDir, List.of("-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-m", "nested"));

        OpenAPI disk = GitSpecLoader.load(tempDir.resolve("openapi.yml").toString());
        Files.writeString(tempDir.resolve("name.yml"), "type: string\nminLength: 99\n");
        OpenAPI committed = GitSpecLoader.load("git:HEAD:openapi.yml", tempDir);

        Assertions.assertThat(OpenApiSpecDiff.diff("base", disk, committed).hasChanges()).isFalse();
    }

    @Test
    void shouldReportGitLaunchFailureWhenTheWorkingDirectoryIsMissing() {
        Path missingRepository = tempDir.resolve("removed-checkout");

        Assertions.assertThatThrownBy(() -> GitSpecLoader.load("git:HEAD:openapi.yml", missingRepository))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("Unable to execute git");
    }

    @Test
    void shouldRejectAnEmptySpecFromACommit() throws Exception {
        Files.createFile(tempDir.resolve("openapi.yml"));
        runGit(tempDir, List.of("init"));
        runGit(tempDir, List.of("add", "openapi.yml"));
        runGit(tempDir, List.of("-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-m", "empty"));

        Assertions.assertThatThrownBy(() -> GitSpecLoader.load("git:HEAD:openapi.yml", tempDir))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("valid OpenAPI specification");
    }

    @Test
    void shouldHandleUnparseableLocalFileEscapingRefsAndInterrupts() throws Exception {
        Path invalidLocal = Files.writeString(tempDir.resolve("bad.yml"), "not: an: openapi: [");
        String invalidLocalPath = invalidLocal.toString();
        Assertions.assertThatThrownBy(() -> GitSpecLoader.load(invalidLocalPath))
                .isInstanceOf(CatsUsageException.class);

        Files.writeString(tempDir.resolve("escape.yml"), """
                openapi: 3.0.3
                info: { title: Escape, version: "1.0.0" }
                paths:
                  /pets:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: '../../outside.yml' }
                """);
        runGit(tempDir, List.of("init"));
        runGit(tempDir, List.of("add", "escape.yml"));
        runGit(tempDir, List.of("-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-m", "escape"));

        OpenAPI loaded = GitSpecLoader.load("git:HEAD:escape.yml", tempDir);
        Assertions.assertThat(loaded.getPaths()).containsKey("/pets");

        Assertions.assertThatThrownBy(() -> GitSpecLoader.parseGitRefSpec("git:main:-bad"))
                .isInstanceOf(CatsUsageException.class);
        Assertions.assertThatThrownBy(() -> GitSpecLoader.parseGitRefSpec("git:main:a\0b"))
                .isInstanceOf(CatsUsageException.class);
        Assertions.assertThatThrownBy(() -> GitSpecLoader.parseGitRefSpec("git:main:   "))
                .isInstanceOf(CatsUsageException.class);

        Thread.currentThread().interrupt();
        try {
            Assertions.assertThatThrownBy(() -> GitSpecLoader.load("git:HEAD:escape.yml", tempDir))
                    .isInstanceOf(CatsUsageException.class)
                    .hasMessageContaining("Interrupted");
        } finally {
            Thread.interrupted();
        }
    }
}
