package com.endava.cats.config;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Discovers the active CATS project configuration file ({@code cats.yml} / {@code cats.yaml}).
 * <p>
 * Resolution order:
 * <ol>
 *   <li>Explicit {@code --configFile} / {@code --config-file} CLI option.</li>
 *   <li>Contract directory (when {@code -c}/{@code --contract} points to a local file).</li>
 *   <li>Working directory walking upward to the nearest {@code .git} boundary (inclusive).</li>
 * </ol>
 */
public final class CatsConfigDiscovery {
    private static final List<String> DEFAULT_CONFIG_NAMES = List.of("cats.yml", "cats.yaml");
    private static final String LEGACY_PROPERTIES_SUFFIX = ".properties";

    private CatsConfigDiscovery() {
    }

    public record DiscoveredConfig(Path path, boolean explicit) {
    }

    public static Optional<DiscoveredConfig> discover(String[] args) {
        return discover(args, Path.of(System.getProperty("user.dir", ".")));
    }

    public static Optional<DiscoveredConfig> discover(String[] args, Path workingDirectory) {
        String[] safeArgs = args == null ? new String[0] : args;
        Path baseDir = normalizeDir(workingDirectory);

        Optional<String> explicitArg = extractOptionValue(safeArgs, "--configFile", "--config-file");
        if (explicitArg.isPresent()) {
            return Optional.of(resolveExplicitConfig(explicitArg.get(), baseDir));
        }

        return findInContractDirectory(safeArgs, baseDir)
                .or(() -> findWalkingUpToGitRoot(baseDir));
    }

    private static DiscoveredConfig resolveExplicitConfig(String rawPath, Path baseDir) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new CatsConfigValidationException("Config file path must not be blank");
        }
        if (rawPath.toLowerCase(Locale.ROOT).endsWith(LEGACY_PROPERTIES_SUFFIX)) {
            throw new CatsConfigValidationException(
                    "Legacy .properties config files (%s) are no longer supported. Migrate to cats.yml or run 'cats init -c <contract>' to generate a starter cats.yml."
                            .formatted(rawPath));
        }
        Path resolved = toNormalizedPath(rawPath, baseDir);
        if (!Files.isRegularFile(resolved)) {
            throw new CatsConfigValidationException("Config file does not exist: " + resolved);
        }
        return new DiscoveredConfig(resolved, true);
    }

    private static Path toNormalizedPath(String rawPath, Path baseDir) {
        try {
            Path candidate = Path.of(rawPath);
            return (candidate.isAbsolute() ? candidate : baseDir.resolve(candidate)).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new CatsConfigValidationException("Invalid config file path: " + rawPath, e);
        }
    }

    private static Optional<DiscoveredConfig> findInContractDirectory(String[] args, Path baseDir) {
        Optional<String> contractArg = extractOptionValue(args, "-c", "--contract");
        if (contractArg.isEmpty() || isRemoteUrl(contractArg.get())) {
            return Optional.empty();
        }
        try {
            Path contractPath = Path.of(contractArg.get());
            Path resolved = (contractPath.isAbsolute() ? contractPath : baseDir.resolve(contractPath))
                    .toAbsolutePath().normalize();
            return findInDirectory(resolved.getParent()).map(path -> new DiscoveredConfig(path, false));
        } catch (InvalidPathException _) {
            return Optional.empty();
        }
    }

    private static Optional<DiscoveredConfig> findWalkingUpToGitRoot(Path startDir) {
        Path current = startDir;
        while (current != null) {
            Optional<Path> found = findInDirectory(current);
            if (found.isPresent()) {
                return Optional.of(new DiscoveredConfig(found.get(), false));
            }
            if (Files.exists(current.resolve(".git"))) {
                return Optional.empty();
            }
            current = current.getParent();
        }
        return Optional.empty();
    }

    private static Optional<Path> findInDirectory(Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return Optional.empty();
        }
        for (String fileName : DEFAULT_CONFIG_NAMES) {
            Path candidate = directory.resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                return Optional.of(candidate.toAbsolutePath().normalize());
            }
        }
        return Optional.empty();
    }

    private static Path normalizeDir(Path dir) {
        Path effective = dir == null ? Path.of(System.getProperty("user.dir", ".")) : dir;
        return effective.toAbsolutePath().normalize();
    }

    private static boolean isRemoteUrl(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static Optional<String> extractOptionValue(String[] args, String... optionNames) {
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--".equals(arg)) {
                return Optional.empty();
            }
            if (arg == null) {
                continue;
            }
            Optional<String> matched = matchOptionAt(args, i, optionNames);
            if (matched.isPresent()) {
                return matched;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> matchOptionAt(String[] args, int index, String... optionNames) {
        String arg = args[index];
        for (String optionName : optionNames) {
            if (optionName.equals(arg) && index + 1 < args.length) {
                return Optional.ofNullable(args[index + 1]);
            }
            if (arg.startsWith(optionName + "=")) {
                return Optional.of(arg.substring(optionName.length() + 1));
            }
        }
        return Optional.empty();
    }
}
