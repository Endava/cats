package com.endava.cats.openapi.diff;

import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.swagger.v3.oas.models.OpenAPI;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Loads a base OpenAPI specification for {@code --changedSince} from a local file, HTTP(S) URL, or safe
 * {@code git:<ref>:<path>} reference (invoking {@code git show} directly via {@link ProcessBuilder} with no shell).
 * Multi-file OpenAPI specs referenced from Git are materialized together in a temporary directory so relative
 * {@code $ref} links resolve identically to on-disk specs.
 */
public final class GitSpecLoader {
    private static final String GIT_PREFIX = "git:";
    private static final Pattern SAFE_GIT_REF = Pattern.compile("^[A-Za-z0-9._/@^~-]+$");
    private static final long GIT_TIMEOUT_SECONDS = 10L;
    private static final int MAX_GIT_REF_FILES = 200;
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());

    private GitSpecLoader() {
    }

    public static OpenAPI load(String location) {
        return load(location, null);
    }

    public static OpenAPI load(String location, Path workingDirectory) {
        if (StringUtils.isBlank(location)) {
            throw new CatsUsageException("Base spec location for --changedSince must not be blank");
        }
        String trimmed = location.trim();
        if (trimmed.startsWith(GIT_PREFIX)) {
            return loadFromGit(trimmed, workingDirectory);
        }
        return loadFromFileOrUrl(trimmed);
    }

    private static OpenAPI loadFromFileOrUrl(String location) {
        if (!location.startsWith("http://") && !location.startsWith("https://") && !Files.isRegularFile(Path.of(location))) {
            throw new CatsUsageException("Base OpenAPI spec not found for --changedSince: " + location);
        }
        try {
            OpenAPI openAPI = OpenApiUtils.readOpenApi(location);
            if (openAPI == null) {
                throw new CatsUsageException("Unable to parse base OpenAPI spec for --changedSince: " + location);
            }
            return openAPI;
        } catch (IOException e) {
            throw new CatsUsageException("Failed to read base OpenAPI spec '%s': %s".formatted(location, e.getMessage()), e);
        }
    }

    private static OpenAPI loadFromGit(String spec, Path workingDirectory) {
        GitRefSpec refSpec = parseGitRefSpec(spec);
        String rootContent = executeGitShow(refSpec, workingDirectory);
        Set<String> externalRefs = extractRelativeExternalRefs(rootContent);
        OpenAPI openAPI = externalRefs.isEmpty()
                ? OpenApiUtils.readOpenApiFromContents(rootContent)
                : loadMultiFileFromGit(refSpec, rootContent, externalRefs, workingDirectory);
        if (openAPI == null) {
            throw new CatsUsageException("Content loaded from '%s' is not a valid OpenAPI specification".formatted(spec));
        }
        return openAPI;
    }

    private static OpenAPI loadMultiFileFromGit(GitRefSpec rootSpec, String rootContent,
                                                Set<String> rootExternalRefs, Path workingDirectory) {
        Path tempRoot = createTempDir();
        try {
            Set<String> visited = new HashSet<>();
            String normalizedRootPath = normalizeGitPath(rootSpec.path());
            Path rootFile = writeMaterializedFile(tempRoot, normalizedRootPath, rootContent);
            visited.add(normalizedRootPath);
            materializeRefs(rootSpec.ref(), normalizedRootPath, rootExternalRefs, tempRoot, workingDirectory, visited);
            return OpenApiUtils.readOpenApi(rootFile.toString());
        } catch (IOException e) {
            throw new CatsUsageException("Failed to materialize multi-file git spec '%s': %s"
                    .formatted(rootSpec.objectSpec(), e.getMessage()), e);
        } finally {
            deleteQuietly(tempRoot);
        }
    }

    private static void materializeRefs(String ref, String currentGitPath, Set<String> relativeRefs,
                                        Path tempRoot, Path workingDirectory, Set<String> visited) throws IOException {
        for (String relRef : relativeRefs) {
            if (visited.size() >= MAX_GIT_REF_FILES) {
                return;
            }
            String resolvedGitPath = resolveGitRelativePath(currentGitPath, relRef);
            if (resolvedGitPath == null || !visited.add(resolvedGitPath)) {
                continue;
            }
            String content = executeGitShow(new GitRefSpec(ref, resolvedGitPath), workingDirectory);
            writeMaterializedFile(tempRoot, resolvedGitPath, content);
            Set<String> nestedRefs = extractRelativeExternalRefs(content);
            if (!nestedRefs.isEmpty()) {
                materializeRefs(ref, resolvedGitPath, nestedRefs, tempRoot, workingDirectory, visited);
            }
        }
    }

    private static Path writeMaterializedFile(Path tempRoot, String gitPath, String content) throws IOException {
        Path target = tempRoot.resolve(gitPath).normalize();
        if (!target.startsWith(tempRoot)) {
            throw new CatsUsageException("Refused unsafe relative $ref path outside repository root: " + gitPath);
        }
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        return Files.writeString(target, content, StandardCharsets.UTF_8);
    }

    static Set<String> extractRelativeExternalRefs(String content) {
        if (StringUtils.isBlank(content)) {
            return Set.of();
        }
        try {
            ObjectMapper mapper = content.stripLeading().startsWith("{") ? JSON_MAPPER : YAML_MAPPER;
            JsonNode tree = mapper.readTree(content);
            Set<String> refs = new LinkedHashSet<>();
            collectRelativeRefs(tree, refs);
            return refs;
        } catch (IOException _) {
            return Set.of();
        }
    }

    private static void collectRelativeRefs(JsonNode node, Set<String> refs) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            JsonNode refNode = node.get("$ref");
            if (refNode != null && refNode.isTextual()) {
                addIfRelativeFileRef(refNode.asText(), refs);
            }
            node.properties().forEach(entry -> collectRelativeRefs(entry.getValue(), refs));
        } else if (node.isArray()) {
            node.forEach(item -> collectRelativeRefs(item, refs));
        }
    }

    private static void addIfRelativeFileRef(String ref, Set<String> refs) {
        if (StringUtils.isBlank(ref) || ref.startsWith("#") || ref.startsWith("http://") || ref.startsWith("https://")) {
            return;
        }
        int hash = ref.indexOf('#');
        String filePart = hash >= 0 ? ref.substring(0, hash) : ref;
        if (StringUtils.isNotBlank(filePart) && !filePart.startsWith("/")) {
            refs.add(filePart);
        }
    }

    private static String normalizeGitPath(String gitPath) {
        return Path.of(gitPath).normalize().toString().replace('\\', '/');
    }

    private static String resolveGitRelativePath(String currentGitPath, String relativeRef) {
        Path current = Path.of(currentGitPath);
        Path parent = current.getParent();
        Path resolved = (parent != null ? parent.resolve(relativeRef) : Path.of(relativeRef)).normalize();
        String normalized = resolved.toString().replace('\\', '/');
        if (normalized.isEmpty() || normalized.startsWith("..") || normalized.startsWith("/")) {
            return null;
        }
        return normalized;
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("cats-git-spec-");
        } catch (IOException e) {
            throw new CatsUsageException("Unable to create temporary directory for multi-file git spec: " + e.getMessage(), e);
        }
    }

    private static void deleteQuietly(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException _) {
                    // best-effort temp cleanup
                }
            });
        } catch (IOException _) {
            // best-effort temp cleanup
        }
    }

    record GitRefSpec(String ref, String path) {
        String objectSpec() {
            return ref + ":" + path;
        }
    }

    static GitRefSpec parseGitRefSpec(String spec) {
        String remainder = spec.substring(GIT_PREFIX.length());
        int colon = remainder.indexOf(':');
        if (colon <= 0 || colon == remainder.length() - 1) {
            throw new CatsUsageException("Invalid git spec '%s'. Expected format: git:<ref>:<path> (e.g. git:main:openapi.yml)".formatted(spec));
        }
        String ref = remainder.substring(0, colon);
        String path = remainder.substring(colon + 1);
        validateGitRef(ref, spec);
        validateGitPath(path, spec);
        return new GitRefSpec(ref, path);
    }

    private static void validateGitRef(String ref, String spec) {
        if (ref.startsWith("-") || !SAFE_GIT_REF.matcher(ref).matches()) {
            throw new CatsUsageException("Unsafe or invalid git ref '%s' in '%s'".formatted(ref, spec));
        }
    }

    private static void validateGitPath(String path, String spec) {
        if (StringUtils.isBlank(path) || path.startsWith("-") || path.indexOf('\0') >= 0) {
            throw new CatsUsageException("Unsafe or invalid git path '%s' in '%s'".formatted(path, spec));
        }
    }

    private static String executeGitShow(GitRefSpec refSpec, Path workingDirectory) {
        ProcessBuilder pb = new ProcessBuilder("git", "show", refSpec.objectSpec());
        if (workingDirectory != null) {
            pb.directory(workingDirectory.toFile());
        }
        try {
            Process process = pb.start();
            AtomicReference<String> stdoutRef = new AtomicReference<>("");
            AtomicReference<String> stderrRef = new AtomicReference<>("");
            Thread outReader = readStreamAsync(process.getInputStream(), stdoutRef);
            Thread errReader = readStreamAsync(process.getErrorStream(), stderrRef);
            boolean finished = process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new CatsUsageException(
                        "Timed out reading '%s' from git after %ds. Run 'git fetch origin %s' or supply a file path."
                                .formatted(refSpec.objectSpec(), GIT_TIMEOUT_SECONDS, refSpec.ref()));
            }
            outReader.join(1000);
            errReader.join(1000);
            if (process.exitValue() != 0) {
                String stderr = stderrRef.get().trim();
                throw new CatsUsageException(
                        "Failed to read 'git:%s' (exit %d%s). Run 'git fetch origin %s' or supply a file path."
                                .formatted(refSpec.objectSpec(), process.exitValue(),
                                        stderr.isEmpty() ? "" : ": " + stderr, refSpec.ref()));
            }
            return stdoutRef.get();
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new CatsUsageException("Interrupted while reading 'git:%s'".formatted(refSpec.objectSpec()));
        } catch (IOException e) {
            throw new CatsUsageException(
                    "Unable to execute git for 'git:%s': %s. Supply a local file path instead.".formatted(refSpec.objectSpec(), e.getMessage()), e);
        }
    }

    private static Thread readStreamAsync(InputStream stream, AtomicReference<String> target) {
        return Thread.ofVirtual().start(() -> {
            try (InputStream in = stream) {
                target.set(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException _) {
                // process terminated or stream closed
            }
        });
    }
}
