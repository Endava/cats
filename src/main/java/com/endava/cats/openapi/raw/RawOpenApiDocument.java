package com.endava.cats.openapi.raw;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

public record RawOpenApiDocument(
        Path rootPath,
        JsonNode root,
        String openApiVersion,
        Map<Path, JsonNode> documents,
        Set<Path> missingFiles) {

    private static final Path IN_MEMORY_PATH = Path.of("<memory>");

    public RawOpenApiDocument {
        documents = documents == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(documents));
        missingFiles = missingFiles == null ? Set.of() : Set.copyOf(missingFiles);
    }

    public boolean isOpenApi30() {
        return openApiVersion != null && openApiVersion.startsWith("3.0");
    }

    public boolean isOpenApi31OrHigher() {
        return openApiVersion != null && openApiVersion.startsWith("3.") && !openApiVersion.startsWith("3.0");
    }

    public boolean isSwagger20() {
        return openApiVersion != null && openApiVersion.startsWith("2.");
    }

    public String displayPath(Path file) {
        if (file == null || file.equals(IN_MEMORY_PATH) || rootPath == null) {
            return "";
        }
        if (file.equals(rootPath)) {
            return rootPath.getFileName() != null ? rootPath.getFileName().toString() : "";
        }
        Path baseDir = rootPath.getParent();
        if (baseDir != null && file.startsWith(baseDir)) {
            return baseDir.relativize(file).toString().replace('\\', '/');
        }
        return file.getFileName() != null ? file.getFileName().toString() : file.toString();
    }

    public RefResolution resolveRef(Path sourceFile, String ref) {
        if (ref == null || ref.isBlank()) {
            return RefResolution.missingPointer(sourceFile);
        }
        String trimmed = ref.trim();
        if (isRemoteOrUnsupportedUri(trimmed)) {
            return RefResolution.unsupportedUri();
        }
        int hashIdx = trimmed.indexOf('#');
        String filePart = hashIdx >= 0 ? trimmed.substring(0, hashIdx) : trimmed;
        String fragment = hashIdx >= 0 ? trimmed.substring(hashIdx + 1) : "";

        Path targetFile = resolveTargetPath(sourceFile, filePart);
        if (!filePart.isEmpty() && targetFile == null) {
            return RefResolution.unsupportedUri();
        }
        if (targetFile != null && missingFiles.contains(targetFile)) {
            return RefResolution.missingFile(targetFile);
        }
        JsonNode targetDoc = targetFile != null ? documents.get(targetFile) : root;
        if (targetDoc == null) {
            return filePart.isEmpty() ? RefResolution.missingPointer(targetFile) : RefResolution.unsupportedUri();
        }
        JsonNode resolved = resolvePointer(targetDoc, fragment);
        return resolved != null
                ? RefResolution.resolved(targetFile, resolved)
                : RefResolution.missingPointer(targetFile);
    }

    public void walkObjects(BiConsumer<RawNodeLocation, JsonNode> visitor) {
        StringBuilder pointerBuf = new StringBuilder(128);
        if (documents.isEmpty() && root != null) {
            walkNode(IN_MEMORY_PATH, "", root, pointerBuf, visitor);
            return;
        }
        for (Map.Entry<Path, JsonNode> entry : documents.entrySet()) {
            Path file = entry.getKey();
            String display = documents.size() == 1 ? "" : displayPath(file);
            pointerBuf.setLength(0);
            walkNode(file, display, entry.getValue(), pointerBuf, visitor);
        }
    }

    public static boolean isInsideSampleValue(String pointer) {
        if (pointer == null || pointer.isEmpty()) {
            return false;
        }
        String[] segments = pointer.split("/", -1);
        boolean inExamples = false;
        for (int i = 1; i < segments.length; i++) {
            if ("properties".equals(segments[i - 1])) {
                continue;
            }
            String seg = segments[i];
            if ("example".equals(seg) || "default".equals(seg) || (inExamples && "value".equals(seg))) {
                return true;
            }
            inExamples |= "examples".equals(seg);
        }
        return false;
    }

    public static JsonNode resolvePointer(JsonNode doc, String fragment) {
        if (doc == null) {
            return null;
        }
        if (fragment == null || fragment.isEmpty() || "/".equals(fragment)) {
            return doc;
        }
        if (!fragment.startsWith("/")) {
            return null;
        }
        JsonNode current = doc;
        int start = 1;
        int len = fragment.length();
        while (start <= len && current != null) {
            int slash = fragment.indexOf('/', start);
            String rawToken = slash < 0 ? fragment.substring(start) : fragment.substring(start, slash);
            current = stepPointer(current, decodePointerToken(rawToken));
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        return current;
    }

    private static JsonNode stepPointer(JsonNode current, String token) {
        if (current.isObject()) {
            return current.get(token);
        }
        if (current.isArray()) {
            return stepArrayIndex(current, token);
        }
        return null;
    }

    private static JsonNode stepArrayIndex(JsonNode arrayNode, String token) {
        try {
            int idx = Integer.parseInt(token);
            return idx >= 0 && idx < arrayNode.size() ? arrayNode.get(idx) : null;
        } catch (NumberFormatException _) {
            return null;
        }
    }

    public static String decodeUriPart(String raw) {
        if (raw == null || raw.indexOf('%') < 0) {
            return raw;
        }
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            return raw;
        }
    }

    private static String decodePointerToken(String rawToken) {
        String unescaped = rawToken.indexOf('~') >= 0
                ? rawToken.replace("~1", "/").replace("~0", "~")
                : rawToken;
        return decodeUriPart(unescaped);
    }

    private Path resolveTargetPath(Path sourceFile, String filePart) {
        if (filePart.isEmpty()) {
            return sourceFile != null && !IN_MEMORY_PATH.equals(sourceFile) ? sourceFile : rootPath;
        }
        Path base = sourceFile != null && !IN_MEMORY_PATH.equals(sourceFile) && sourceFile.getParent() != null
                ? sourceFile.getParent()
                : (rootPath != null ? rootPath.getParent() : null);
        if (base == null) {
            return null;
        }
        try {
            return base.resolve(decodeUriPart(filePart)).toAbsolutePath().normalize();
        } catch (InvalidPathException _) {
            return null;
        }
    }

    private static boolean isRemoteOrUnsupportedUri(String ref) {
        int colon = ref.indexOf(':');
        if (colon <= 0) {
            return false;
        }
        int slash = ref.indexOf('/');
        int hash = ref.indexOf('#');
        boolean schemeBeforeDelim = (slash < 0 || colon < slash) && (hash < 0 || colon < hash);
        return schemeBeforeDelim && colon > 1;
    }

    private static void walkNode(Path file, String display, JsonNode node, StringBuilder pointerBuf,
                                 BiConsumer<RawNodeLocation, JsonNode> visitor) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            visitor.accept(new RawNodeLocation(file, display, pointerBuf.toString()), node);
            int savedLen = pointerBuf.length();
            node.properties().forEach(entry -> {
                pointerBuf.append('/');
                appendEscapedToken(pointerBuf, entry.getKey());
                walkNode(file, display, entry.getValue(), pointerBuf, visitor);
                pointerBuf.setLength(savedLen);
            });
            return;
        }
        if (node.isArray()) {
            int savedLen = pointerBuf.length();
            for (int i = 0; i < node.size(); i++) {
                pointerBuf.append('/').append(i);
                walkNode(file, display, node.get(i), pointerBuf, visitor);
                pointerBuf.setLength(savedLen);
            }
        }
    }

    private static void appendEscapedToken(StringBuilder sb, String token) {
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '~') {
                sb.append("~0");
            } else if (c == '/') {
                sb.append("~1");
            } else {
                sb.append(c);
            }
        }
    }
}
