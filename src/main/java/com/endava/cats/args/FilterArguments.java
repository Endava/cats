package com.endava.cats.args;

import com.endava.cats.annotations.ControlCharFuzzer;
import com.endava.cats.annotations.EmojiFuzzer;
import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.annotations.HeaderFuzzer;
import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.annotations.Linter;
import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.annotations.SpecialFuzzer;
import com.endava.cats.annotations.WhitespaceFuzzer;
import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.fuzzer.FuzzerTypes;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.fields.UserDictionaryFieldsFuzzer;
import com.endava.cats.fuzzer.headers.UserDictionaryHeadersFuzzer;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.util.AnnotationUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import picocli.CommandLine;

import java.lang.annotation.Annotation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Arguments used to restrict CATS run footprint. The difference between Filter and Ignore arguments
 * is that Filter arguments are focused on input filtering while Ignore are focused on response filtering.
 */
@Singleton
public class FilterArguments {

    public enum TotalCountType {
        FUZZERS,
        LINTERS,
        ALL
    }

    enum Mode {
        ALL,
        NEGATIVE,
        POSITIVE
    }

    /* local caches to avoid recompute */
    final List<String> fuzzersToBeRun = new ArrayList<>();
    final List<Fuzzer> allCatsFuzzers = new ArrayList<>();
    final List<String> pathsToInclude = new ArrayList<>();
    private static final String EXCLUDE_FROM_ALL_FUZZERS_MARK = "!";
    private boolean fuzzersToBeRunComputed = false;
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(FilterArguments.class);

    @Inject
    Instance<Fuzzer> fuzzers;
    @Inject
    @Getter
    CheckArguments checkArguments;
    @Inject
    @Getter
    ProcessingArguments processingArguments;
    @Inject
    @Getter
    UserArguments userArguments;
    @Inject
    @Getter
    ProfileLoader profileLoader;
    @Inject
    ConfigOptions configOptions;

    enum FieldType {
        STRING, NUMBER, INTEGER, BOOLEAN
    }

    enum FormatType {
        FLOAT, DOUBLE, INT32, INT64, DATE, DATE_TIME, PASSWORD, BYTE, BINARY, EMAIL, UUID, URI, URL, HOSTNAME, IPV4, IPV6
    }

    @CommandLine.Option(names = {"-f", "--fuzzers", "--fuzzer"},
            description = "A comma separated list of fuzzers to be run. They can be full or partial Fuzzer names. All available can be listed using: @|bold cats list -f|@", split = ",")
    private List<String> suppliedFuzzers;

    private Set<String> profileFuzzerKeys = Set.of();

    @CommandLine.Option(names = {"--addFuzzers", "--addFuzzer"},
            description = "A comma separated list of additional fuzzers to run on top of the selected @|bold --profile|@ (or @|bold --fuzzers|@). " +
                    "They can be full or partial Fuzzer names. All available can be listed using: @|bold cats list -f|@", split = ",")
    @Setter
    private List<String> addFuzzers;

    @CommandLine.Option(names = {"-p", "--paths", "--path"},
            description = "A comma separated list of paths to test. If no path is supplied, all paths will be considered. All available paths can be listed using: @|bold cats list -p -c api.yml|@", split = ",")
    @Setter
    private List<String> paths;

    @CommandLine.Option(names = {"--skipPaths", "--skipPath"},
            description = "A comma separated list of paths to ignore. If no path is supplied, no path will be ignored. All available paths can be listed using: @|bold cats list -p -c api.yml|@", split = ",")
    @Setter
    private List<String> skipPaths;

    @CommandLine.Option(names = {"--skipFuzzers", "--skipFuzzer"},
            description = "A comma separated list of fuzzers to ignore. They can be full or partial Fuzzer names. All available can be listed using: @|bold cats list -f|@. " +
                    "Fuzzers can also be skipped only for some operations using @|bold <scope>=Fuzzer1;Fuzzer2|@, where scope is a path (@|bold /users/*|@), " +
                    "an HTTP method (@|bold GET|@) or both (@|bold \"DELETE /users/*\"|@). Example: @|bold --skipFuzzers GET=ControlChars,DELETE=ControlChars|@", split = ",")
    @Setter
    private List<String> skipFuzzers;

    @CommandLine.Option(names = {"-X", "--httpMethods", "--httpMethod"},
            description = "A comma separated list of HTTP methods to include. Default: @|bold,underline ${DEFAULT-VALUE}|@", split = ",")
    @Setter
    private List<HttpMethod> httpMethods = defaultHttpMethods();

    @CommandLine.Option(names = {"--skipHttpMethods", "--skipHttpMethod"},
            description = "A comma separated list of HTTP methods to skip. Default: @|bold,underline ${DEFAULT-VALUE}|@", split = ",")
    @Getter
    @Setter
    private List<HttpMethod> skippedHttpMethods = Collections.emptyList();

    @CommandLine.Option(names = {"-d", "--dryRun"}, fallbackValue = "true",
            description = "Plan a standard contract run or smoke check without sending test requests. Prints the planned test counts.")
    @Getter
    @Setter
    private boolean dryRun;

    @CommandLine.Option(names = {"--fieldTypes", "--fieldType"},
            description = "A comma separated list of OpenAPI data types to include. It only supports standard types: @|underline https://swagger.io/docs/specification/data-models/data-types|@", split = ",")
    private List<FieldType> fieldTypes;

    @CommandLine.Option(names = {"--skipFieldTypes", "--skipFieldType"},
            description = "A comma separated list of OpenAPI data types to skip. It only supports standard types: @|underline https://swagger.io/docs/specification/data-models/data-types|@", split = ",")
    private List<FieldType> skipFieldTypes;

    @CommandLine.Option(names = {"--fieldFormats", "--fieldFormat"},
            description = "A comma separated list of OpenAPI data formats to include. It supports formats mentioned in the documentation: @|underline https://swagger.io/docs/specification/data-models/data-types|@", split = ",")
    private List<FormatType> fieldFormats;

    @CommandLine.Option(names = {"--skipFieldFormats", "--skipFieldFormat"},
            description = "A comma separated list of OpenAPI data formats to skip.  It supports formats mentioned in the documentation: @|underline https://swagger.io/docs/specification/data-models/data-types|@", split = ",")
    private List<FormatType> skipFieldFormats;

    @CommandLine.Option(names = {"--skipFields", "--skipField"},
            description = "A comma separated list of fields (and their nested subfields) that will be skipped by all Fuzzers. " +
                    "Use dot notation for nested paths (e.g. @|bold address.city|@)", split = ",")
    private List<String> skipFields;

    @CommandLine.Option(names = {"--skipHeaders", "--skipHeader"},
            description = "A comma separated list of headers that will be skipped by all Fuzzers", split = ",")
    private List<String> skipHeaders;

    @CommandLine.Option(names = {"--skipDeprecatedOperations"},
            description = "Skip fuzzing deprecated API operations. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    @Getter
    @Setter
    private boolean skipDeprecated;

    @CommandLine.Option(names = {"-t", "--tags", "--tag"},
            description = "A comma separated list of tags to include. If no tag is supplied, all tags will be considered. All available tags can be listed using: @|bold cats stats -c api.yml|@", split = ",")
    @Setter
    private List<String> tags;

    @CommandLine.Option(names = {"--skipTags", "--skipTag"},
            description = "A comma separated list of tags to ignore. If no tag is supplied, no tag will be ignored. All available tags can be listed using: @|bold cats stats -c api.yml|@", split = ",")
    @Setter
    private List<String> skipTags;

    @CommandLine.Option(names = {"--operationIds", "--operationId"},
            description = "A comma separated list of operationIds to include. If no operationId is supplied, all operations will be considered. All available operationIds can be listed using: @|bold cats list -p -c api.yml|@", split = ",")
    @Setter
    private List<String> operationIds;

    @CommandLine.Option(names = {"--skipOperationIds", "--skipOperationId"},
            description = "A comma separated list of operationIds to ignore. If no operationId is supplied, no operation will be ignored. All available operationIds can be listed using: @|bold cats list -p -c api.yml|@", split = ",")
    @Setter
    private List<String> skipOperationIds;

    @CommandLine.Option(names = {"--skipFuzzersForExtension", "--skipFuzzerForExtension"},
            description = "Skip specific fuzzers for endpoints with certain OpenAPI extension values. " +
                    "Format: @|bold x-extension-name=value:Fuzzer1,Fuzzer2|@. " +
                    "Example: @|bold --skipFuzzersForExtension \"x-public-endpoint=true:BypassAuthentication\"|@ " +
                    "will skip BypassAuthentication fuzzer for all endpoints that have x-public-endpoint extension set to true.", split = ",(?=x-)")
    private List<String> skipFuzzersForExtension;

    @CommandLine.Option(
            names = {"--profile"},
            description = "Use a predefined fuzzer profile: security, quick, compliance, ci, coverage, crash, type-coercion, health-check, full (default: full)")
    @Getter
    private String profile = "full";

    @Getter
    private boolean profileIgnored;

    @CommandLine.Option(
            names = {"--profileFile"},
            description = "Path to custom profile configuration file (YAML)")
    private Path customProfileFile;

    @CommandLine.Option(
            names = {"--changedSince"},
            description = "Scope fuzzing to OpenAPI operations added or modified since the given base spec (local file, URL, or git:<ref>:<path> such as git:main:openapi.yml). " +
                    "Upstream producers are automatically included in SEED_ONLY mode. Note: scopes to OpenAPI contract changes, not implementation-only PRs.")
    @Getter
    @Setter
    private String changedSince;

    @CommandLine.Option(
            names = {"--failOnBreakingChanges"},
            description = "Exit with code 1 when --changedSince detects high-confidence breaking contract changes. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    @Getter
    @Setter
    private boolean failOnBreakingChanges;

    @CommandLine.Option(
            names = "--mode",
            description = "Fuzzer selection mode. Available values:%n" +
                    "  @|bold ALL|@       - Run all fuzzers (default).%n" +
                    "  @|bold NEGATIVE|@  - Run only negative test scenarios (fuzzers expecting 4XX responses: " +
                    "validation, invalid values, authentication, etc). Excludes happy path fuzzers.%n" +
                    "  @|bold POSITIVE|@   - Run only positive test scenarios (fuzzers expecting 2XX responses: " +
                    "happy path, valid examples, default values). Excludes validation error fuzzers.",
            defaultValue = "ALL",
            showDefaultValue = CommandLine.Help.Visibility.ALWAYS
    )
    private Mode mode;

    @Setter
    private TotalCountType totalCountType = TotalCountType.FUZZERS;

    private Map<String, List<String>> skipPathFuzzers = new HashMap<>();
    private final Map<String, Map<String, List<String>>> skipFuzzersForExtensionMap = new HashMap<>();


    /**
     * Returns if CATS should run only the negative fuzzers.
     *
     * @return true if CATS should run only the negative fuzzers, false otherwise
     */
    public boolean isOnly4xxFuzzers() {
        return mode == Mode.NEGATIVE;
    }

    /**
     * Returns if CATS should run only the positive fuzzers.
     *
     * @return true if CATS should run only the positive fuzzers, false otherwise
     */
    public boolean isOnly2xxFuzzers() {
        return mode == Mode.POSITIVE;
    }

    /**
     * Gets the list of fields to skip during processing, with any optional leading {@code !} stripped
     * and dot-notation normalized to {@code #}. If the list is not set, an empty list is returned.
     *
     * @return the list of fields to skip, or an empty list if not set
     */
    public List<String> getSkipFields() {
        return Optional.ofNullable(this.skipFields).orElse(Collections.emptyList()).stream()
                .map(FilterArguments::normalizeSkippedField)
                .filter(Predicate.not(String::isBlank))
                .distinct()
                .toList();
    }

    /**
     * Returns the fields that must be skipped by all fuzzers.
     *
     * @return a list of fields that can be skipped by all fuzzers
     */
    public List<String> getSkipFieldsToBeSkippedForAllFuzzers() {
        return this.getSkipFields();
    }

    private static String normalizeSkippedField(String field) {
        String trimmed = field == null ? "" : field.trim();
        String stripped = trimmed.startsWith(EXCLUDE_FROM_ALL_FUZZERS_MARK) ? trimmed.substring(1) : trimmed;
        return FieldCorrelationEvaluator.normalizeFieldPath(stripped);
    }

    /**
     * Gets the list of headers to skip during processing. If the list is not set, an empty list is returned.
     *
     * @return the list of headers to skip, or an empty list if not set
     */
    public List<String> getSkipHeaders() {
        return Optional.ofNullable(this.skipHeaders).orElse(Collections.emptyList());
    }

    /**
     * Creates a list with the field data formats to be skipped based on the supplied {@code --skipFieldFormats} argument.
     *
     * @return the list of field data formats to skip if any supplied, an empty list otherwise
     */
    public List<String> getSkipFieldFormats() {
        return mapToString(Optional.ofNullable(this.skipFieldFormats).orElse(Collections.emptyList()));
    }

    /**
     * Creates a list with the field data formats to be included based on the supplied {@code --fieldFormats} argument.
     *
     * @return the list of field data formats to include if any supplied, an empty list otherwise
     */
    public List<String> getFieldFormats() {
        return mapToString(Optional.ofNullable(this.fieldFormats).orElse(Collections.emptyList()));
    }

    /**
     * Creates a list with the field data types to be skipped based on the supplied {@code --skipFieldTypes} argument.
     *
     * @return the list of field data types to skip if any supplied, an empty list otherwise
     */
    public List<String> getSkipFieldTypes() {
        return mapToString(Optional.ofNullable(this.skipFieldTypes).orElse(Collections.emptyList()));
    }

    /**
     * Creates a list with the field data types to be included based on the supplied {@code --fieldTypes} argument.
     *
     * @return the list of field type to include if any supplied, an empty list otherwise
     */
    public List<String> getFieldTypes() {
        return mapToString(Optional.ofNullable(this.fieldTypes).orElse(Collections.emptyList()));
    }

    /**
     * Creates a list with the fuzzers to be skipped based on the supplied {@code --skipFuzzers} argument.
     *
     * @return the list of fuzzers to skip if any supplied, an empty list otherwise
     */
    public List<String> getSkipFuzzers() {
        List<String> skipFuzzerListWithPathFuzzers = Optional.ofNullable(this.skipFuzzers).orElse(Collections.emptyList());
        skipPathFuzzers = computeSkipPathFuzzers(skipFuzzerListWithPathFuzzers);
        return skipFuzzerListWithPathFuzzers.stream()
                .filter(string -> !string.contains("="))
                .toList();
    }

    private Map<String, List<String>> computeSkipPathFuzzers(List<String> skipFuzzerListWithPathFuzzers) {
        return skipFuzzerListWithPathFuzzers.stream()
                .filter(string -> string.contains("="))
                .map(String::trim)
                .map(string -> string.split("=", 2))
                .filter(stringArray -> MethodScopedSkip.parseMethod(stringArray[0]).isEmpty())
                .collect(Collectors.toMap(stringArray -> stringArray[0].trim(),
                        stringArray -> parseScopedFuzzers(stringArray[1]),
                        (first, second) -> Stream.concat(first.stream(), second.stream()).distinct().toList()));
    }

    private static List<String> parseScopedFuzzers(String fuzzers) {
        return Stream.of(fuzzers.split("[,;:]", -1))
                .map(String::trim)
                .filter(Predicate.not(String::isEmpty))
                .toList();
    }

    /**
     * Returns the fuzzers to skip for a single operation based on the method-scoped {@code --skipFuzzers} entries,
     * such as {@code GET=Fuzzer1;Fuzzer2} or {@code DELETE /users/*=Fuzzer1}.
     *
     * @param method the HTTP method of the operation
     * @param path   the contract path of the operation
     * @return the fuzzers to skip for the given operation, or an empty list if none
     */
    public List<String> getFuzzersToSkipForOperation(HttpMethod method, String path) {
        return Optional.ofNullable(this.skipFuzzers).orElse(Collections.emptyList()).stream()
                .map(MethodScopedSkip::parse)
                .flatMap(Optional::stream)
                .filter(skip -> skip.appliesTo(method, path))
                .flatMap(skip -> skip.fuzzers().stream())
                .distinct()
                .toList();
    }

    /**
     * A {@code --skipFuzzers} entry scoped to an HTTP method and, optionally, to a path.
     *
     * @param method      the HTTP method the skip applies to
     * @param pathPattern the path (exact or with {@code *} wildcards) the skip applies to, or blank for all paths
     * @param fuzzers     the fuzzers to skip
     */
    private record MethodScopedSkip(HttpMethod method, String pathPattern, List<String> fuzzers) {

        static Optional<MethodScopedSkip> parse(String entry) {
            String[] keyAndFuzzers = entry.trim().split("=", 2);
            if (keyAndFuzzers.length < 2) {
                return Optional.empty();
            }
            String[] methodAndPath = keyAndFuzzers[0].trim().split("\\s+", 2);
            String pathPattern = methodAndPath.length == 2 ? methodAndPath[1].trim() : "";
            return parseMethod(keyAndFuzzers[0])
                    .map(method -> new MethodScopedSkip(method, pathPattern, parseScopedFuzzers(keyAndFuzzers[1])));
        }

        static Optional<HttpMethod> parseMethod(String key) {
            return HttpMethod.fromString(key.trim().split("\\s+", 2)[0]);
        }

        boolean appliesTo(HttpMethod operationMethod, String path) {
            return method == operationMethod && (pathPattern.isBlank() || matchesPathKey(pathPattern, path));
        }
    }

    /**
     * Creates a list with the paths to be skipped based on the supplied {@code --skipPaths} argument.
     *
     * @return the list of paths to skip if any supplied, an empty list otherwise
     */
    public List<String> getSkipPaths() {
        return Optional.ofNullable(this.skipPaths).orElse(Collections.emptyList());
    }

    /**
     * Creates a list with the fuzzers to be included based on the supplied {@code --fuzzers} argument.
     * If no fuzzer is explicitly supplied, ALL fuzzers will be considered.
     *
     * @return the list of fuzzers to include if any supplied, an empty list otherwise
     */
    public List<String> getSuppliedFuzzers() {
        return Optional.ofNullable(this.suppliedFuzzers).orElse(Collections.emptyList());
    }

    public void setSuppliedFuzzers(List<String> suppliedFuzzers) {
        this.suppliedFuzzers = suppliedFuzzers;
        this.profileFuzzerKeys = Set.of();
    }

    /**
     * Returns additional fuzzers supplied via {@code --addFuzzers} to merge on top of the active profile.
     *
     * @return trimmed non-blank fuzzer names to add, or an empty list if none supplied
     */
    public List<String> getAddFuzzers() {
        if (this.addFuzzers == null || this.addFuzzers.isEmpty()) {
            return List.of();
        }
        return this.addFuzzers.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(Predicate.not(String::isEmpty))
                .toList();
    }

    /**
     * Creates a list of tags to be included based on the supplied {@code --tags} argument.
     * If no tag is supplied, all tags will be considered.
     *
     * @return the list of tags to include if any supplied, or an empty list otherwise
     */
    public List<String> getTags() {
        return Optional.ofNullable(this.tags).orElse(Collections.emptyList());
    }

    /**
     * Creates a list of tags to be skipped based on the supplied {@code --skipTags} argument.
     * If no tag is supplied, all tags will be considered.
     *
     * @return the list of tags to skip if any supplied, or an empty list otherwise
     */
    public List<String> getSkippedTags() {
        return Optional.ofNullable(this.skipTags).orElse(Collections.emptyList());
    }

    /**
     * Creates a list of operationIds to be included based on the supplied {@code --operationIds} argument.
     * If no operationId is supplied, all operations will be considered.
     *
     * @return the list of operationIds to include if any supplied, or an empty list otherwise
     */
    public List<String> getOperationIds() {
        return Optional.ofNullable(this.operationIds).orElse(Collections.emptyList());
    }

    /**
     * Creates a list of operationIds to be skipped based on the supplied {@code --skipOperationIds} argument.
     * If no operationId is supplied, no operation will be skipped.
     *
     * @return the list of operationIds to skip if any supplied, or an empty list otherwise
     */
    public List<String> getSkipOperationIds() {
        return Optional.ofNullable(this.skipOperationIds).orElse(Collections.emptyList());
    }

    /**
     * Parses the {@code --skipFuzzersForExtension} argument and returns a map of extension name to
     * a map of extension value to list of fuzzers to skip.
     * Format: x-extension-name=value:Fuzzer1,Fuzzer2
     *
     * @return a map of extension name -> (extension value -> list of fuzzers to skip)
     */
    public Map<String, Map<String, List<String>>> getSkipFuzzersForExtension() {
        if (skipFuzzersForExtensionMap.isEmpty() && skipFuzzersForExtension != null) {
            for (String entry : skipFuzzersForExtension) {
                String[] parts = entry.split(":", 2);
                if (parts.length == 2) {
                    String[] extensionParts = parts[0].split("=", 2);
                    if (extensionParts.length == 2) {
                        String extensionName = extensionParts[0].trim();
                        String extensionValue = extensionParts[1].trim();
                        List<String> fuzzersList = Stream.of(parts[1].split("[,;]"))
                                .map(String::trim)
                                .toList();
                        skipFuzzersForExtensionMap
                                .computeIfAbsent(extensionName, k -> new HashMap<>())
                                .put(extensionValue, fuzzersList);
                    }
                }
            }
        }
        return skipFuzzersForExtensionMap;
    }

    private static final Set<String> DIRECT_SKIP_EXTENSIONS = Set.of("x-cats-skip-linters", "x-cats-skip-fuzzers");

    /**
     * Returns the list of fuzzers to skip for a given operation based on its extensions.
     * Supports both {@code --skipFuzzersForExtension} mappings and direct {@code x-cats-skip-linters}
     * / {@code x-cats-skip-fuzzers} OpenAPI vendor extensions.
     *
     * @param operationExtensions the extensions map from the OpenAPI operation/path
     * @return a list of fuzzer names to skip for this operation
     */
    public List<String> getFuzzersToSkipForOperationExtensions(Map<String, Object> operationExtensions) {
        if (operationExtensions == null || operationExtensions.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> fuzzersToSkip = new ArrayList<>();
        Map<String, Map<String, List<String>>> extensionConfig = getSkipFuzzersForExtension();

        for (Map.Entry<String, Object> extension : operationExtensions.entrySet()) {
            String extensionName = extension.getKey();
            Object rawValue = extension.getValue();
            if (extensionName != null && DIRECT_SKIP_EXTENSIONS.contains(extensionName.toLowerCase(Locale.ROOT))) {
                extractDirectSkippedFuzzers(rawValue, fuzzersToSkip);
            }

            String extensionValue = String.valueOf(rawValue);
            Map<String, List<String>> valueToFuzzers = extensionConfig.get(extensionName);
            if (valueToFuzzers != null) {
                List<String> fuzzersFromExtension = valueToFuzzers.get(extensionValue);
                if (fuzzersFromExtension != null) {
                    fuzzersToSkip.addAll(fuzzersFromExtension);
                }
            }
        }

        logger.debug("Fuzzers to skip for path based on extensions: {}", fuzzersToSkip);

        return Collections.unmodifiableList(fuzzersToSkip);
    }

    private static void extractDirectSkippedFuzzers(Object rawValue, List<String> fuzzersToSkip) {
        if (rawValue instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null && !item.toString().isBlank()) {
                    fuzzersToSkip.add(item.toString().trim());
                }
            }
        } else if (rawValue != null) {
            Stream.of(rawValue.toString().split(",", -1))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .forEach(fuzzersToSkip::add);
        }
    }

    /**
     * Creates a list with the paths to be included based on the supplied {@code --paths} argument.
     * If no path is explicitly supplied, ALL fuzzers will be considered.
     *
     * @return the list of paths to include if any supplied, or an empty list otherwise
     */
    public List<String> getPaths() {
        return Optional.ofNullable(this.paths).orElse(Collections.emptyList());
    }

    /**
     * Returns the fuzzers to be run initially as a group as list of {@code Fuzzer}.
     *
     * @return a list of fuzzers to be run in phase 1
     */
    public List<Fuzzer> getFirstPhaseFuzzersAsFuzzers() {
        return this.getAllRegisteredFuzzers().stream()
                .filter(fuzzer -> this.getFirstPhaseFuzzersForPath().contains(fuzzer.toString()))
                .toList();
    }

    /**
     * Excludes fuzzers that are meant to be skipped for all the provided http methods list.
     *
     * @param httpMethods the list of http methods
     * @return a filtered list with fuzzers that can be run against at least one of the provided http method
     */
    public List<Fuzzer> filterOutFuzzersNotMatchingHttpMethodsAndPath(Set<HttpMethod> httpMethods, String path) {
        Map<String, List<String>> currentSkipPathFuzzers = skipPathFuzzers.isEmpty() && skipFuzzers != null && !skipFuzzers.isEmpty()
                ? computeSkipPathFuzzers(skipFuzzers)
                : skipPathFuzzers;
        List<String> skippedForPath = getSkippedFuzzersForPath(currentSkipPathFuzzers, path);
        return this.getFirstPhaseFuzzersAsFuzzers().stream()
                .filter(fuzzer -> !httpMethods.stream().allMatch(method -> Fuzzer.skipsHttpMethod(fuzzer, method)))
                .filter(fuzzer -> skippedForPath.stream().noneMatch(string -> fuzzer.toString().contains(string)))
                .toList();
    }

    private static List<String> getSkippedFuzzersForPath(Map<String, List<String>> currentSkipPathFuzzers, String path) {
        if (currentSkipPathFuzzers.isEmpty() || path == null) {
            return List.of();
        }
        List<String> matched = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : currentSkipPathFuzzers.entrySet()) {
            if (matchesPathKey(entry.getKey(), path)) {
                matched.addAll(entry.getValue());
            }
        }
        return matched;
    }

    private static boolean matchesPathKey(String key, String path) {
        return path != null && (key.equals(path) || (key.contains("*") && matchesWildcardPath(path, key)));
    }

    private static boolean matchesWildcardPath(String path, String wildcardPattern) {
        String regex = Stream.of(wildcardPattern.split("\\*", -1))
                .map(Pattern::quote)
                .collect(Collectors.joining(".*"));
        return path.matches(regex);
    }

    /**
     * Returns the fuzzers to be run initially as a list of fuzzer names.
     *
     * @return a list of fuzzers to be run in phase 1
     */
    public List<String> getFirstPhaseFuzzersForPath() {
        if (!fuzzersToBeRunComputed) {
            fuzzersToBeRun.clear();
            if (userArguments.isUserDictionarySupplied()) {
                // if a custom dictionary is supplied, we only keep these 2 fuzzers
                fuzzersToBeRun.addAll(List.of(
                        UserDictionaryFieldsFuzzer.class.getSimpleName(),
                        UserDictionaryHeadersFuzzer.class.getSimpleName()));
            } else {
                List<String> allowedFuzzers = processSuppliedFuzzers();
                allowedFuzzers = this.removeSkippedFuzzersGlobally(allowedFuzzers);
                allowedFuzzers = this.removeSpecialFuzzers(allowedFuzzers);
                List<String> secondPhaseNames = this.getSecondPhaseFuzzers().stream().map(Object::toString).toList();
                allowedFuzzers = allowedFuzzers.stream().filter(f -> !secondPhaseNames.contains(f)).toList();
                fuzzersToBeRun.addAll(allowedFuzzers);
            }
            fuzzersToBeRunComputed = true;
        }
        return fuzzersToBeRun;
    }

    /**
     * Returns a list of fuzzers to be run as a group in phase 2.
     *
     * @return a list of fuzzers to be run in phase 2
     */
    public List<Fuzzer> getSecondPhaseFuzzers() {
        if (isLinting() || containsOnlySpecialFuzzers(this.getSuppliedFuzzers()) ||
                (!checkArguments.isCheckHttp() && (checkArguments.isCheckFields() || checkArguments.isCheckHeaders()))) {
            return Collections.emptyList();
        }
        List<String> secondPhaseFuzzersAsString = this.filterFuzzersByAnnotationWhenCheckArgumentSupplied(true, SecondPhaseFuzzer.class);
        List<String> suppliedFuzzerNames = this.getSuppliedFuzzers().stream().map(String::trim).toList();
        List<String> extraFuzzers = this.getAddFuzzers();
        List<String> fuzzersExcludingSkipped = this.removeSkippedFuzzersGlobally(secondPhaseFuzzersAsString).stream()
                .filter(fuzzer -> matchesSelectedFuzzers(fuzzer, suppliedFuzzerNames, extraFuzzers))
                .toList();
        return this.getAllRegisteredFuzzers().stream()
                .filter(fuzzer -> fuzzersExcludingSkipped.contains(fuzzer.toString()))
                .toList();
    }

    private List<String> removeSpecialFuzzers(List<String> allowedFuzzers) {
        if (containsOnlySpecialFuzzers(allowedFuzzers)) {
            return allowedFuzzers;
        }
        List<String> specialFuzzers = this.filterFuzzersByAnnotationWhenCheckArgumentSupplied(true, SpecialFuzzer.class);
        List<String> explicitlySupplied = this.getSuppliedFuzzers().stream().map(String::trim).toList();

        return allowedFuzzers.stream()
                .filter(fuzzer -> !specialFuzzers.contains(fuzzer) ||
                        explicitlySupplied.stream().anyMatch(fuzzer::equalsIgnoreCase))
                .toList();
    }

    private boolean containsOnlySpecialFuzzers(List<String> candidates) {
        List<String> specialFuzzers = this.filterFuzzersByAnnotationWhenCheckArgumentSupplied(true, SpecialFuzzer.class);

        return !candidates.isEmpty() && new HashSet<>(specialFuzzers).containsAll(candidates);
    }


    /**
     * Returns a list with ALL registered fuzzers.
     *
     * @return a list with all the fuzzers
     */
    public List<Fuzzer> getAllRegisteredFuzzers() {
        if (allCatsFuzzers.isEmpty()) {
            allCatsFuzzers.addAll(fuzzers.stream()
                    .sorted(Comparator.comparing(fuzzer -> fuzzer.getClass().getSimpleName()))
                    .toList());
        }

        return allCatsFuzzers;
    }

    private List<String> processSuppliedFuzzers() {
        List<String> initialFuzzersList = this.constructFuzzersListFromCheckArguments();

        if (!this.getSuppliedFuzzers().isEmpty()) {
            List<String> suppliedFuzzerNames = suppliedFuzzers.stream().map(String::trim).toList();
            List<String> extraFuzzers = this.getAddFuzzers();
            initialFuzzersList = initialFuzzersList.stream()
                    .filter(fuzzer -> matchesSelectedFuzzers(fuzzer, suppliedFuzzerNames, extraFuzzers))
                    .toList();
        }

        return initialFuzzersList;
    }

    private boolean matchesSelectedFuzzers(String fuzzerName, List<String> suppliedFuzzerNames, List<String> extraFuzzers) {
        if (!profileFuzzerKeys.isEmpty()) {
            return profileFuzzerKeys.contains(normalizeProfileFuzzerName(fuzzerName))
                    || extraFuzzers.stream().anyMatch(fuzzerName::contains);
        }
        return suppliedFuzzerNames.isEmpty() || suppliedFuzzerNames.stream().anyMatch(fuzzerName::contains);
    }

    private static String normalizeProfileFuzzerName(String name) {
        String lower = name.trim().toLowerCase(Locale.ROOT);
        return lower.endsWith("fuzzer") ? lower.substring(0, lower.length() - "fuzzer".length()) : lower;
    }

    private List<String> constructFuzzersListFromCheckArguments() {
        if (totalCountType == TotalCountType.LINTERS) {
            return fuzzers.stream()
                    .filter(fuzzer -> AnnotationUtils.findAnnotation(fuzzer.getClass(), Linter.class) != null)
                    .map(Object::toString)
                    .toList();
        }
        List<String> finalList = new ArrayList<>();
        finalList.addAll(this.filterFuzzersByAnnotationWhenCheckArgumentSupplied(checkArguments.isCheckFields(), FieldFuzzer.class));
        finalList.addAll(this.filterFuzzersByAnnotationWhenCheckArgumentSupplied(checkArguments.isCheckHeaders(), HeaderFuzzer.class));
        finalList.addAll(this.filterFuzzersByAnnotationWhenCheckArgumentSupplied(checkArguments.isCheckHttp(), HttpFuzzer.class));

        if (finalList.isEmpty()) {
            finalList = fuzzers.stream().map(Object::toString).toList();
        }

        finalList = this.filterByAnnotationAndIncludeArgument(checkArguments.isIncludeControlChars(), ControlCharFuzzer.class, finalList);
        finalList = this.filterByAnnotationAndIncludeArgument(checkArguments.isIncludeEmojis(), EmojiFuzzer.class, finalList);
        finalList = this.filterByAnnotationAndIncludeArgument(checkArguments.isIncludeWhitespaces(), WhitespaceFuzzer.class, finalList);
        finalList = this.filterByAnnotationAndIncludeArgument(false, Linter.class, finalList);

        return finalList;
    }

    private List<String> filterByAnnotationAndIncludeArgument(boolean includeArgument, Class<? extends Annotation> annotation, List<String> currentFuzzers) {
        if (includeArgument) {
            return currentFuzzers;
        }

        return currentFuzzers.stream()
                .filter(fuzzerStr -> fuzzers.stream()
                        .noneMatch(fuzzer -> AnnotationUtils.findAnnotation(fuzzer.getClass(), annotation) != null
                                && fuzzer.toString().equals(fuzzerStr)))
                .toList();
    }

    private List<String> filterFuzzersByAnnotationWhenCheckArgumentSupplied(boolean checkArgument, Class<? extends Annotation> annotation) {
        if (checkArgument) {
            return fuzzers.stream()
                    .filter(fuzzer -> AnnotationUtils.isAnnotationDeclaredLocally(annotation, fuzzer.getClass()))
                    .map(Object::toString)
                    .toList();
        }
        return Collections.emptyList();
    }

    private List<String> removeSkippedFuzzersGlobally(List<String> allowedFuzzers) {
        List<String> fuzzersToExclude = this.getSkipFuzzers();

        return allowedFuzzers.stream()
                .filter(fuzzer ->
                        fuzzersToExclude.stream().noneMatch(fuzzer::contains))
                .toList();
    }

    /**
     * Applies the selected fuzzer profile to filter which fuzzers will run.
     * If a custom profile file is provided, it will be loaded first.
     * If the profile specifies an empty fuzzer list, all fuzzers will run (full profile).
     * If user also specified --fuzzers, the user's fuzzer selection takes precedence and profile is ignored.
     *
     * @param spec the PicoCli command spec for error reporting
     */
    public void applyProfile(CommandLine.Model.CommandSpec spec) {
        this.profileIgnored = false;
        this.profileFuzzerKeys = Set.of();
        this.fuzzersToBeRunComputed = false;
        this.fuzzersToBeRun.clear();
        loadConfiguredProfiles(spec);

        List<String> extraFuzzers = getAddFuzzers();
        if (suppliedFuzzers != null && !suppliedFuzzers.isEmpty()) {
            applyExplicitFuzzers(extraFuzzers);
            return;
        }

        ProfileLoader.Profile profileConfig = profileLoader.getProfile(profile)
                .orElseThrow(() -> new CommandLine.ParameterException(spec.commandLine(),
                        "Profile '" + profile + "' not found. Available profiles: " + profileLoader.getAvailableProfiles()));

        if (profileConfig.fuzzers().isEmpty()) {
            logFullProfile(extraFuzzers);
            return;
        }

        List<String> combined = mergeFuzzers(profileConfig.fuzzers(), extraFuzzers);
        if (extraFuzzers.isEmpty()) {
            logger.info("Using profile '{}': {} fuzzers", profile, combined.size());
        } else {
            logger.info("Using profile '{}' with {} added fuzzer(s): {} fuzzers", profile, extraFuzzers.size(), combined.size());
        }
        this.profileFuzzerKeys = profileConfig.fuzzers().stream()
                .map(FilterArguments::normalizeProfileFuzzerName)
                .collect(Collectors.toUnmodifiableSet());
        this.suppliedFuzzers = combined;
    }

    private void loadConfiguredProfiles(CommandLine.Model.CommandSpec spec) {
        profileLoader.resetToBuiltInProfiles();
        try {
            if (configOptions != null && configOptions.getProjectConfig() != null) {
                profileLoader.loadProfiles(configOptions.getProjectConfig().customProfiles());
            }
            if (customProfileFile != null) {
                if (!Files.exists(customProfileFile)) {
                    throw new CommandLine.ParameterException(spec.commandLine(),
                            "Custom profile file not found: " + customProfileFile);
                }
                profileLoader.loadCustomProfiles(customProfileFile);
            }
        } catch (IllegalArgumentException e) {
            throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage(), e);
        }
    }

    private void applyExplicitFuzzers(List<String> extraFuzzers) {
        this.profileIgnored = true;
        if (!extraFuzzers.isEmpty()) {
            this.suppliedFuzzers = mergeFuzzers(suppliedFuzzers, extraFuzzers);
        }
        logger.info("Using user-specified fuzzers: {} fuzzers (profile ignored)", suppliedFuzzers.size());
    }

    private void logFullProfile(List<String> extraFuzzers) {
        if (extraFuzzers.isEmpty()) {
            logger.info("Using profile '{}' - ALL fuzzers enabled", profile);
        } else {
            logger.info("Using profile '{}' - ALL fuzzers already enabled (--addFuzzers has no additional effect)", profile);
        }
    }

    private static List<String> mergeFuzzers(List<String> baseFuzzers, List<String> extraFuzzers) {
        if (extraFuzzers.isEmpty()) {
            return List.copyOf(baseFuzzers);
        }
        Set<String> merged = new LinkedHashSet<>(baseFuzzers);
        merged.addAll(extraFuzzers);
        return List.copyOf(merged);
    }

    public String getEffectiveProfile() {
        if (profileIgnored) {
            return "custom";
        }
        return Optional.ofNullable(profile).orElse("full");
    }

    public void setSkipFuzzersForExtension(List<String> skipFuzzersForExtension) {
        this.skipFuzzersForExtension = skipFuzzersForExtension;
        this.skipFuzzersForExtensionMap.clear();
    }

    /**
     * Configures one fuzzer and resets operation scope for callers that supply their own scope.
     *
     * @param specialFuzzer the name of the special fuzzer to be run
     */
    public void customFilter(String specialFuzzer) {
        selectOnlyFuzzer(specialFuzzer);
        this.paths = Collections.emptyList();
        this.skipPaths = Collections.emptyList();
        this.tags = Collections.emptyList();
        this.skipTags = Collections.emptyList();
        this.operationIds = Collections.emptyList();
        this.skipOperationIds = Collections.emptyList();
        this.skipDeprecated = false;
        this.httpMethods = defaultHttpMethods();
        this.skippedHttpMethods = Collections.emptyList();
        this.dryRun = false;
    }

    /**
     * Selects one fuzzer while preserving the requested operation scope and dry-run setting.
     *
     * @param specialFuzzer the name of the fuzzer to run
     */
    public void selectOnlyFuzzer(String specialFuzzer) {
        this.suppliedFuzzers = List.of(specialFuzzer);
        this.profileFuzzerKeys = Set.of();
        this.addFuzzers = Collections.emptyList();
        this.profileIgnored = true;
        this.skipFuzzers = new ArrayList<>();
        this.skipPathFuzzers.clear();
        this.skipFuzzersForExtension = Collections.emptyList();
        this.skipFuzzersForExtensionMap.clear();
        this.totalCountType = FuzzerTypes.LINTER.equalsIgnoreCase(specialFuzzer)
                ? TotalCountType.LINTERS
                : TotalCountType.FUZZERS;
        clearCaches();
    }

    public void clearCaches() {
        this.fuzzersToBeRunComputed = false;
        this.fuzzersToBeRun.clear();
        this.allCatsFuzzers.clear();
        this.pathsToInclude.clear();
    }


    /**
     * Determines whether the current run is executing contract linters (via {@code cats lint}).
     *
     * @return {@code true} when running in linter mode, {@code false} otherwise
     */
    public boolean isLinting() {
        return totalCountType == TotalCountType.LINTERS;
    }

    /**
     * Convert list of enums to list of strings.
     *
     * @param fieldTypes types of fields
     * @param <E>        type of enum
     * @return a list of strings with enum names
     */
    public static <E extends Enum<E>> List<String> mapToString(List<E> fieldTypes) {
        return fieldTypes.stream().map(value -> value.name().toLowerCase(Locale.ROOT)).toList();
    }

    /**
     * Returns the paths to be run considering --paths and --skipPaths arguments.
     *
     * @param openAPI the OpenAPI spec
     * @return a list of paths to be run
     */
    public List<String> getPathsToRun(OpenAPI openAPI) {
        if (pathsToInclude.isEmpty()) {
            pathsToInclude.addAll(this.matchSuppliedPathsWithContractPaths(openAPI));
        }

        return pathsToInclude;
    }

    /**
     * Check if there are any supplied paths and match them against the contract
     *
     * @param openAPI the OpenAPI object parsed from the contract
     * @return the list of paths from the contract matching the supplied list
     */
    public List<String> matchSuppliedPathsWithContractPaths(OpenAPI openAPI) {
        List<String> allSuppliedPaths = new ArrayList<>(matchWildCardPaths(this.getPaths(), openAPI));

        if (this.getPaths().isEmpty()) {
            allSuppliedPaths.addAll(openAPI.getPaths().keySet());
        }

        List<String> allSkippedPaths = matchWildCardPaths(this.getSkipPaths(), openAPI);
        allSuppliedPaths = allSuppliedPaths.stream().filter(path -> !allSkippedPaths.contains(path)).toList();

        logger.debug("Supplied paths before filtering {}", allSuppliedPaths);
        allSuppliedPaths = CatsUtil.filterAndPrintNotMatching(
                allSuppliedPaths,
                path -> openAPI.getPaths().containsKey(path),
                logger,
                "Supplied path is not matching the contract {}",
                Object::toString);
        logger.debug("Supplied paths after filtering {}", allSuppliedPaths);

        return allSuppliedPaths;
    }

    private List<String> matchWildCardPaths(List<String> paths, OpenAPI openAPI) {
        Set<String> allContractPaths = openAPI.getPaths().keySet();

        List<String> result = paths.stream()
                .flatMap(path -> {
                    if (!path.contains("*")) {
                        return Stream.of(path);
                    } else {
                        return allContractPaths.stream()
                                .filter(contractPath -> matchesWildcardPath(contractPath, path));
                    }
                })
                .distinct()
                .toList();

        logger.debug("Final list of matching wildcard paths: {}", result);
        return result;
    }

    /**
     * Checks if the supplied http method was supplied through arguments.
     *
     * @param method the HTTP method to check
     * @return true if the http method is supplied, false otherwise
     */
    public boolean isHttpMethodSupplied(HttpMethod method) {
        return this.getHttpMethods().contains(method);
    }

    /**
     * Returns the list of HTTP methods to be run excluding the ones that are skipped.
     *
     * @return a list of HTTP methods to be run
     */
    public List<HttpMethod> getHttpMethods() {
        return this.httpMethods
                .stream()
                .filter(httpMethod -> !skippedHttpMethods.contains(httpMethod))
                .toList();
    }

    private static List<HttpMethod> defaultHttpMethods() {
        return Stream.concat(
                        HttpMethod.restMethods().stream().filter(method -> method != HttpMethod.TRACE),
                        HttpMethod.discoveryMethods().stream())
                .toList();
    }

    /**
     * Returns the total number of fuzzers that will be run, excluding those that are annotated with
     * {@link SpecialFuzzer} and {@link Linter}.
     *
     * @return the total number of fuzzers to be run
     */
    public long getTotalFuzzers() {
        return fuzzers.stream()
                .filter(fuzzer -> AnnotationUtils.findAnnotation(fuzzer.getClass(), SpecialFuzzer.class) == null)
                .filter(fuzzer -> AnnotationUtils.findAnnotation(fuzzer.getClass(), Linter.class) == null)
                .filter(fuzzer -> checkArguments.isIncludeControlChars() || AnnotationUtils.findAnnotation(fuzzer.getClass(), ControlCharFuzzer.class) == null)
                .filter(fuzzer -> checkArguments.isIncludeEmojis() || AnnotationUtils.findAnnotation(fuzzer.getClass(), EmojiFuzzer.class) == null)
                .filter(fuzzer -> checkArguments.isIncludeWhitespaces() || AnnotationUtils.findAnnotation(fuzzer.getClass(), WhitespaceFuzzer.class) == null)
                .count();
    }

    /**
     * Returns the total number of fuzzers that are annotated with {@link Linter}.
     *
     * @return the total number of linters to be run
     */
    public long getTotalLinters() {
        return fuzzers.stream()
                .filter(fuzzer -> AnnotationUtils.findAnnotation(fuzzer.getClass(), Linter.class) != null)
                .count();
    }

    /**
     * Returns the total number of fuzzers or linters based on the {@link TotalCountType} set.
     *
     * @return the total number of fuzzers or linters
     */
    public long getTotalFuzzersOrLinters() {
        return switch (totalCountType) {
            case FUZZERS -> this.getTotalFuzzers();
            case LINTERS -> this.getTotalLinters();
            case ALL -> this.getTotalLinters() + this.getTotalFuzzers();
        };
    }


    /**
     * Validates if the supplied paths are valid.
     *
     * @param openAPI the OpenAPI spec to validate against
     */
    public void validateValidPaths(OpenAPI openAPI) {
        if (this.getPaths().isEmpty()) {
            return;
        }
        List<String> resolvedPaths = matchWildCardPaths(this.getPaths(), openAPI);
        if (resolvedPaths.stream().noneMatch(path -> openAPI.getPaths().containsKey(path))) {
            throw new IllegalArgumentException("No paths available to run. Use 'cats list -p -c api.yml' to list available paths");
        }
    }
}
