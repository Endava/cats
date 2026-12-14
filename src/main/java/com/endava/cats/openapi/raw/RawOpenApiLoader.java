package com.endava.cats.openapi.raw;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.openapi.overlay.OpenApiOverlayApplier;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.apache.commons.lang3.StringUtils;
import org.yaml.snakeyaml.LoaderOptions;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class RawOpenApiLoader {
    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(RawOpenApiLoader.class);
    private static final int MAX_YAML_CODE_POINTS = 99_999_999;
    private static final int MAX_FILES = 500;
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final ObjectMapper YAML_MAPPER = createYamlMapper();

    private RawOpenApiLoader() {
    }

    private static ObjectMapper createYamlMapper() {
        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setCodePointLimit(MAX_YAML_CODE_POINTS);
        loaderOptions.setMaxAliasesForCollections(1000);
        return new ObjectMapper(YAMLFactory.builder().loaderOptions(loaderOptions).build());
    }

    public static Optional<RawOpenApiDocument> load(String contractLocation) {
        return load(contractLocation, List.of());
    }

    public static Optional<RawOpenApiDocument> load(String contractLocation, List<File> overlays) {
        if (StringUtils.isBlank(contractLocation) || isHttpUrl(contractLocation)) {
            return Optional.empty();
        }
        Path rootPath = resolveLocalPath(contractLocation);
        if (rootPath == null || !Files.isRegularFile(rootPath)) {
            return Optional.empty();
        }
        JsonNode rootNode = parseFile(rootPath);
        if (rootNode == null || !rootNode.isObject()) {
            return Optional.empty();
        }
        JsonNode effectiveRoot = applyOverlaysIfPresent(rootNode, overlays);
        return Optional.of(loadGraph(rootPath, effectiveRoot));
    }

    public static Optional<RawOpenApiDocument> loadFromContent(String content) {
        if (StringUtils.isBlank(content)) {
            return Optional.empty();
        }
        try {
            ObjectMapper mapper = content.stripLeading().startsWith("{") ? JSON_MAPPER : YAML_MAPPER;
            JsonNode root = mapper.readTree(content);
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            return Optional.of(new RawOpenApiDocument(null, root, extractVersion(root), Map.of(), Set.of()));
        } catch (IOException e) {
            LOGGER.debug("Unable to parse raw OpenAPI content: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private static RawOpenApiDocument loadGraph(Path rootPath, JsonNode rootNode) {
        Map<Path, JsonNode> documents = new LinkedHashMap<>();
        Set<Path> missingFiles = new LinkedHashSet<>();
        Deque<Path> queue = new ArrayDeque<>();

        documents.put(rootPath, rootNode);
        enqueueExternalRefFiles(rootPath, rootNode, documents, missingFiles, queue);

        while (!queue.isEmpty() && documents.size() < MAX_FILES) {
            loadExternalFile(queue.poll(), documents, missingFiles, queue);
        }

        return new RawOpenApiDocument(rootPath, rootNode, extractVersion(rootNode), documents, missingFiles);
    }

    private static void loadExternalFile(Path next, Map<Path, JsonNode> documents,
                                         Set<Path> missingFiles, Deque<Path> queue) {
        if (next == null || documents.containsKey(next) || missingFiles.contains(next)) {
            return;
        }
        if (!Files.isRegularFile(next)) {
            missingFiles.add(next);
            return;
        }
        JsonNode parsed = parseFile(next);
        if (parsed == null) {
            missingFiles.add(next);
            return;
        }
        documents.put(next, parsed);
        enqueueExternalRefFiles(next, parsed, documents, missingFiles, queue);
    }

    private static void enqueueExternalRefFiles(Path currentFile, JsonNode node,
                                                Map<Path, JsonNode> documents,
                                                Set<Path> missingFiles, Deque<Path> queue) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            JsonNode refNode = node.get("$ref");
            if (refNode != null && refNode.isTextual()) {
                enqueueIfLocalFileRef(currentFile, refNode.asText(), documents, missingFiles, queue);
            }
            node.properties().forEach(entry ->
                    enqueueExternalRefFiles(currentFile, entry.getValue(), documents, missingFiles, queue));
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                enqueueExternalRefFiles(currentFile, item, documents, missingFiles, queue);
            }
        }
    }

    private static void enqueueIfLocalFileRef(Path currentFile, String rawRef,
                                              Map<Path, JsonNode> documents,
                                              Set<Path> missingFiles, Deque<Path> queue) {
        String trimmed = rawRef.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#") || isHttpUrl(trimmed)) {
            return;
        }
        int hashIdx = trimmed.indexOf('#');
        String filePart = hashIdx >= 0 ? trimmed.substring(0, hashIdx) : trimmed;
        if (filePart.isEmpty() || hasScheme(filePart) || currentFile.getParent() == null) {
            return;
        }
        try {
            Path resolved = currentFile.getParent().resolve(RawOpenApiDocument.decodeUriPart(filePart)).toAbsolutePath().normalize();
            if (!documents.containsKey(resolved) && !missingFiles.contains(resolved)) {
                queue.add(resolved);
            }
        } catch (InvalidPathException _) {
            LOGGER.debug("Ignoring malformed relative $ref '{}'", rawRef);
        }
    }

    private static JsonNode applyOverlaysIfPresent(JsonNode rootNode, List<File> overlays) {
        if (overlays == null || overlays.isEmpty()) {
            return rootNode;
        }
        try {
            return OpenApiOverlayApplier.apply(rootNode, overlays, false).document();
        } catch (RuntimeException e) {
            LOGGER.debug("Skipping overlay application on raw OpenAPI AST: {}", e.getMessage());
            return rootNode;
        }
    }

    private static JsonNode parseFile(Path file) {
        ObjectMapper mapper = isJsonFile(file) ? JSON_MAPPER : YAML_MAPPER;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return mapper.readTree(reader);
        } catch (IOException e) {
            LOGGER.debug("Unable to parse raw OpenAPI file '{}': {}", file, e.getMessage());
            return null;
        }
    }

    private static Path resolveLocalPath(String contractLocation) {
        try {
            return Paths.get(contractLocation).toAbsolutePath().normalize();
        } catch (RuntimeException _) {
            return null;
        }
    }

    private static String extractVersion(JsonNode root) {
        if (root == null) {
            return null;
        }
        JsonNode openapi = root.get("openapi");
        if (openapi != null && openapi.isTextual()) {
            return openapi.asText();
        }
        JsonNode swagger = root.get("swagger");
        return swagger != null && swagger.isTextual() ? swagger.asText() : null;
    }

    private static boolean isJsonFile(Path file) {
        Path name = file.getFileName();
        return name != null && name.toString().toLowerCase(Locale.ROOT).endsWith(".json");
    }

    private static boolean isHttpUrl(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static boolean hasScheme(String value) {
        int colon = value.indexOf(':');
        return colon > 1 && (value.indexOf('/') < 0 || colon < value.indexOf('/'));
    }
}
