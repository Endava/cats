package com.endava.cats.openapi.portfolio;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import org.apache.commons.lang3.StringUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class PortfolioContractDiscovery {
    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(PortfolioContractDiscovery.class);
    private static final int MAX_HEADER_SCAN_LINES = 400;
    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", ".idea", ".mvn", ".github", "node_modules", "target",
            "build", "dist", "out", "conformance", "fixtures", "overlays"
    );
    private static final Set<String> IGNORED_FILENAMES = Set.of(
            "version.json", "package.json", "package-lock.json", "tsconfig.json",
            "bitbucket-pipelines.yml", ".gitlab-ci.yml"
    );
    private static final Pattern YAML_OPENAPI_ROOT = Pattern.compile("^(?:openapi|swagger)\\s*:");
    private static final Pattern YAML_OVERLAY_ROOT = Pattern.compile("^overlay\\s*:");
    private static final Pattern JSON_OPENAPI_ROOT = Pattern.compile("\"(?:openapi|swagger)\"\\s*:");
    private static final Pattern JSON_OVERLAY_ROOT = Pattern.compile("\"overlay\"\\s*:\\s*\"\\d+\\.");

    private PortfolioContractDiscovery() {
    }

    public static List<Path> discover(List<String> inputs, List<String> excludes) {
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }
        List<PathMatcher> excludeMatchers = compileExcludeMatchers(excludes);
        Set<Path> discovered = new LinkedHashSet<>();

        for (String rawInput : inputs) {
            if (StringUtils.isBlank(rawInput)) {
                continue;
            }
            discoverSingleInput(expandHome(rawInput.trim()), excludeMatchers, discovered);
        }

        return discovered.stream()
                .sorted(Comparator.comparing(Path::toString))
                .toList();
    }

    public static String contractDisplayName(Path specPath, boolean disambiguateWithFile) {
        if (specPath == null) {
            return "unknown";
        }
        Path fileName = specPath.getFileName();
        Path parent = specPath.getParent();
        if (parent != null && parent.getFileName() != null) {
            String dirName = parent.getFileName().toString();
            return disambiguateWithFile && fileName != null ? dirName + "/" + fileName : dirName;
        }
        return fileName != null ? fileName.toString() : specPath.toString();
    }

    private static void discoverSingleInput(String input, List<PathMatcher> excludes, Set<Path> discovered) {
        if (hasGlobMeta(input)) {
            discoverByGlob(input, excludes, discovered);
            return;
        }
        Path path = safePath(input);
        if (path == null) {
            return;
        }
        if (Files.isRegularFile(path)) {
            if (!isExcluded(path.getParent(), path, excludes)) {
                discovered.add(path);
            }
        } else if (Files.isDirectory(path)) {
            scanDirectory(path, excludes, discovered);
        }
    }

    private static void discoverByGlob(String globInput, List<PathMatcher> excludes, Set<Path> discovered) {
        String normalized = globInput.replace('\\', '/');
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        int firstMeta = firstGlobMetaIndex(normalized);
        int lastSlashBeforeMeta = normalized.lastIndexOf('/', firstMeta);

        Path baseDir = lastSlashBeforeMeta >= 0
                ? safePath(normalized.substring(0, Math.max(1, lastSlashBeforeMeta)))
                : Paths.get("").toAbsolutePath().normalize();
        if (baseDir == null || !Files.isDirectory(baseDir)) {
            return;
        }

        String relGlob = lastSlashBeforeMeta >= 0 ? normalized.substring(lastSlashBeforeMeta + 1) : normalized;
        int maxDepth = relGlob.contains("**") ? Integer.MAX_VALUE : countPathSegments(relGlob);
        PathMatcher matcher = compileGlobMatcher(relGlob);

        walkGlobMatches(baseDir, matcher, maxDepth, excludes, discovered);
    }

    private static PathMatcher compileGlobMatcher(String relGlob) {
        FileSystem fs = FileSystems.getDefault();
        PathMatcher primary = fs.getPathMatcher("glob:" + relGlob);
        if (!relGlob.startsWith("**/") || relGlob.length() <= 3) {
            return primary;
        }
        PathMatcher zeroDepth = fs.getPathMatcher("glob:" + relGlob.substring(3));
        return path -> primary.matches(path) || zeroDepth.matches(path);
    }

    private static void walkGlobMatches(Path baseDir, PathMatcher matcher, int maxDepth,
                                        List<PathMatcher> excludes, Set<Path> discovered) {
        List<Path> matchedDirs = new ArrayList<>();
        try {
            Files.walkFileTree(baseDir, Set.of(), maxDepth, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return handleGlobDirectory(baseDir, dir, matcher, excludes, matchedDirs);
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    handleGlobEntry(baseDir, file, attrs, matcher, excludes, matchedDirs, discovered);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            LOGGER.debug("Error traversing glob base '{}': {}", baseDir, e.getMessage());
        }
        matchedDirs.forEach(dir -> scanDirectory(baseDir, dir, excludes, discovered));
    }

    private static FileVisitResult handleGlobDirectory(Path baseDir, Path dir, PathMatcher matcher,
                                                       List<PathMatcher> excludes, List<Path> matchedDirs) {
        if (dir.equals(baseDir)) {
            return FileVisitResult.CONTINUE;
        }
        if (isIgnoredDir(dir) || isExcluded(baseDir, dir, excludes)) {
            return FileVisitResult.SKIP_SUBTREE;
        }
        if (matcher.matches(baseDir.relativize(dir))) {
            matchedDirs.add(dir.toAbsolutePath().normalize());
            return FileVisitResult.SKIP_SUBTREE;
        }
        return FileVisitResult.CONTINUE;
    }

    private static void handleGlobEntry(Path baseDir, Path file, BasicFileAttributes attrs, PathMatcher matcher,
                                        List<PathMatcher> excludes, List<Path> matchedDirs, Set<Path> discovered) {
        Path rel = baseDir.relativize(file);
        if (!matcher.matches(rel) || isExcluded(baseDir, file, excludes)) {
            return;
        }
        if (attrs.isDirectory()) {
            if (!isIgnoredDir(file)) {
                matchedDirs.add(file.toAbsolutePath().normalize());
            }
            return;
        }
        if (isRootOpenApiFile(file)) {
            discovered.add(file.toAbsolutePath().normalize());
        }
    }

    private static void scanDirectory(Path directory, List<PathMatcher> excludes, Set<Path> discovered) {
        scanDirectory(directory, directory, excludes, discovered);
    }

    private static void scanDirectory(Path rootBase, Path directory, List<PathMatcher> excludes, Set<Path> discovered) {
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(directory) && (isIgnoredDir(dir) || isExcluded(rootBase, dir, excludes))) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!isExcluded(rootBase, file, excludes) && isRootOpenApiFile(file)) {
                        discovered.add(file.toAbsolutePath().normalize());
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            LOGGER.debug("Error scanning directory '{}': {}", directory, e.getMessage());
        }
    }

    static boolean isRootOpenApiFile(Path file) {
        if (file == null || !Files.isRegularFile(file) || file.getFileName() == null) {
            return false;
        }
        String lowerName = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (IGNORED_FILENAMES.contains(lowerName)
                || (!lowerName.endsWith(".yaml") && !lowerName.endsWith(".yml") && !lowerName.endsWith(".json"))) {
            return false;
        }
        return hasOpenApiHeader(file, lowerName.endsWith(".json"));
    }

    private static boolean hasOpenApiHeader(Path file, boolean isJson) {
        Pattern openApiPattern = isJson ? JSON_OPENAPI_ROOT : YAML_OPENAPI_ROOT;
        Pattern overlayPattern = isJson ? JSON_OVERLAY_ROOT : YAML_OVERLAY_ROOT;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            boolean foundOpenApi = false;
            String line;
            int linesRead = 0;
            while ((line = reader.readLine()) != null && linesRead++ < MAX_HEADER_SCAN_LINES) {
                if (overlayPattern.matcher(line).find()) {
                    return false;
                }
                if (openApiPattern.matcher(line).find()) {
                    foundOpenApi = true;
                }
            }
            return foundOpenApi;
        } catch (IOException _) {
            return false;
        }
    }

    private static List<PathMatcher> compileExcludeMatchers(List<String> excludes) {
        if (excludes == null || excludes.isEmpty()) {
            return List.of();
        }
        FileSystem fs = FileSystems.getDefault();
        return excludes.stream()
                .filter(StringUtils::isNotBlank)
                .map(raw -> fs.getPathMatcher("glob:" + expandHome(raw.trim()).replace('\\', '/')))
                .toList();
    }

    private static boolean isExcluded(Path baseDir, Path path, List<PathMatcher> excludes) {
        if (excludes.isEmpty()) {
            return false;
        }
        Path abs = path.toAbsolutePath().normalize();
        Path fileName = abs.getFileName();
        Path rel = baseDir != null && abs.startsWith(baseDir) ? baseDir.relativize(abs) : null;
        return excludes.stream().anyMatch(m -> m.matches(abs)
                || (rel != null && m.matches(rel))
                || (fileName != null && m.matches(fileName)));
    }

    private static boolean isIgnoredDir(Path dir) {
        Path name = dir.getFileName();
        return name != null && IGNORED_DIRS.contains(name.toString().toLowerCase(Locale.ROOT));
    }

    private static String expandHome(String path) {
        if ("~".equals(path)) {
            return System.getProperty("user.home");
        }
        if (path.startsWith("~/") || path.startsWith("~\\")) {
            return System.getProperty("user.home") + path.substring(1);
        }
        return path;
    }

    private static Path safePath(String raw) {
        try {
            return Paths.get(raw).toAbsolutePath().normalize();
        } catch (RuntimeException _) {
            return null;
        }
    }

    private static boolean hasGlobMeta(String input) {
        return firstGlobMetaIndex(input) >= 0;
    }

    private static int firstGlobMetaIndex(String input) {
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '*' || c == '?' || c == '[' || c == '{') {
                return i;
            }
        }
        return -1;
    }

    private static int countPathSegments(String relGlob) {
        int count = 0;
        for (String seg : relGlob.split("/", -1)) {
            if (!seg.isEmpty()) {
                count++;
            }
        }
        return Math.max(count, 1);
    }
}
