package com.endava.cats.config;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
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
 *   <li>Working directory walking upward to the nearest {@code .git} boundary (inclusive); only the working
 *   directory itself when it is not inside a Git repository.</li>
 * </ol>
 * Legacy {@code .cats.properties} files are ignored during auto-discovery (with a warning)
 * and rejected when supplied explicitly via {@code --configFile}.
 */
public final class CatsConfigDiscovery {
    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(CatsConfigDiscovery.class);
    private static final List<String> DEFAULT_CONFIG_NAMES = List.of("cats.yml", "cats.yaml");
    private static final String LEGACY_DEFAULT_CONFIG_NAME = ".cats.properties";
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
            return explicitArg.map(path -> resolveExplicitConfig(path, baseDir));
        }

        List<Path> legacyCandidates = new ArrayList<>();
        Optional<DiscoveredConfig> discovered = findInContractDirectory(safeArgs, baseDir, legacyCandidates)
                .or(() -> findWalkingUpToGitRoot(baseDir, legacyCandidates));
        if (discovered.isEmpty()) {
            legacyCandidates.stream().distinct().findFirst().ifPresent(legacyPath ->
                    LOGGER.warn("Ignoring legacy {} at {}; migrate to cats.yml or run 'cats init -c <contract>' to generate a starter cats.yml.",
                            LEGACY_DEFAULT_CONFIG_NAME, legacyPath));
        }
        return discovered;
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

    private static Optional<DiscoveredConfig> findInContractDirectory(String[] args, Path baseDir,
                                                                      List<Path> legacyCandidates) {
        return extractOptionValue(args, "-c", "--contract")
                .filter(contract -> !contract.isBlank() && !isRemoteUrl(contract))
                .flatMap(contract -> findConfigNearContract(contract, baseDir, legacyCandidates));
    }

    private static Optional<DiscoveredConfig> findConfigNearContract(String contract, Path baseDir,
                                                                     List<Path> legacyCandidates) {
        try {
            Path contractPath = Path.of(contract);
            Path resolved = (contractPath.isAbsolute() ? contractPath : baseDir.resolve(contractPath))
                    .toAbsolutePath().normalize();
            return findInDirectory(resolved.getParent(), legacyCandidates).map(path -> new DiscoveredConfig(path, false));
        } catch (InvalidPathException _) {
            return Optional.empty();
        }
    }

    private static Optional<DiscoveredConfig> findWalkingUpToGitRoot(Path startDir, List<Path> legacyCandidates) {
        return directoriesUpToGitRoot(startDir).stream()
                .map(directory -> findInDirectory(directory, legacyCandidates))
                .flatMap(Optional::stream)
                .findFirst()
                .map(path -> new DiscoveredConfig(path, false));
    }

    /**
     * Lists the directories searched during auto-discovery: {@code startDir} and its ancestors up to the nearest
     * {@code .git} boundary (inclusive). Outside a Git repository only {@code startDir} is searched, so an unrelated
     * {@code cats.yml} sitting in a home or filesystem-root directory is never picked up.
     */
    private static List<Path> directoriesUpToGitRoot(Path startDir) {
        List<Path> directories = new ArrayList<>();
        for (Path current = startDir; current != null; current = current.getParent()) {
            directories.add(current);
            if (Files.exists(current.resolve(".git"))) {
                return directories;
            }
        }
        return List.of(startDir);
    }

    private static Optional<Path> findInDirectory(Path directory, List<Path> legacyCandidates) {
        if (directory == null || !Files.isDirectory(directory)) {
            return Optional.empty();
        }
        for (String fileName : DEFAULT_CONFIG_NAMES) {
            Path candidate = directory.resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                return Optional.of(candidate.toAbsolutePath().normalize());
            }
        }
        Path legacyCandidate = directory.resolve(LEGACY_DEFAULT_CONFIG_NAME);
        if (Files.isRegularFile(legacyCandidate)) {
            legacyCandidates.add(legacyCandidate.toAbsolutePath().normalize());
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
            if (isShortOption(optionName) && arg.startsWith(optionName) && arg.length() > optionName.length()) {
                return Optional.of(arg.substring(optionName.length()));
            }
        }
        return Optional.empty();
    }

    private static boolean isShortOption(String optionName) {
        return optionName.length() == 2 && optionName.startsWith("-") && !optionName.startsWith("--");
    }
}
