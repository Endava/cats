package com.endava.cats.args;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.config.ResponseStatusMappingConfig;
import com.endava.cats.dsl.LegacyExpressions;
import com.endava.cats.exception.CatsException;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument;
import com.endava.cats.fuzzer.special.FunctionalFlowParser;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.QueryParamAliases;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.CatsDSLWords;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import picocli.CommandLine;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Holds all arguments related to different files used by CATS like: headers, reference data, etc.
 */
@Singleton
public class FilesArguments {
    private static final String ALL = "all";
    private static final ObjectMapper LEGACY_SCAN_YAML_MAPPER = new ObjectMapper(new YAMLFactory());
    private static final Pattern LOCATION_PREFIX = Pattern.compile("(?:path|query)[.#]");
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());
    private Map<String, Map<String, Object>> headers;
    private Map<String, Map<String, Object>> queryParams;
    private Map<String, Map<String, Object>> refData;
    private List<String> urlParams;
    private List<String> pathsOrder;
    private File cachedCorrelationsFile;
    private List<FunctionalFlowDocument.FieldCorrelationRule> cachedFileCorrelationRules = List.of();

    @Inject
    ConfigOptions configOptions;

    @Getter
    private Set<String> errorLeaksKeywordsList;
    @Getter
    private Properties fuzzConfigProperties;
    @Getter
    private FunctionalFlowDocument securityFlowDocument;

    @CommandLine.Option(names = {"--urlParams"},
            description = "A comma separated list of @|bold name:value|@ or @|bold name=value|@ pairs of parameters to be replaced inside the URLs", split = ",")
    @Setter
    private List<String> params;

    @CommandLine.Option(names = {"-P", "--urlParam"},
            description = "Specifies the url/path params (@|bold name=value|@) to be replaced in request paths")
    @Setter
    Map<String, Object> urlParamsArguments;

    @CommandLine.Option(names = {"--headers"},
            description = "A YAML file with custom headers that will be passed along with the request. Root elements are paths, while children are header_name:header_value pairs. This can be used to pass oauth or JWT tokens for authentication")
    @Setter
    private File headersFile;

    @CommandLine.Option(names = {"-H", "--header"},
            description = "Specifies the headers (@|bold name=value|@) that will be passed along with the request. When supplied it will be applied to ALL paths. For per-path control, the `--headers` arg must be used")
    @Setter
    Map<String, Object> headersMap;

    @CommandLine.Option(names = {"--queryParams"},
            description = "A YAML file with additional query parameters that will be passed along with the request. This can be used to pass non-documented query params")
    @Setter
    private File queryFile;

    @CommandLine.Option(names = {"-Q", "--queryParam"},
            description = "Specifies additional query parameters (@|bold name=value|@) that will be passed along with the request. This can be used to pass non-documented query params. When supplied it will be applied to ALL paths. " +
                    "For per-path control, the `--queryParams` argument must be used")
    @Setter
    Map<String, Object> queryParamsArguments;

    @CommandLine.Option(names = {"--refData"},
            description = "A YAML file with fields that must have a fixed value in order for requests to succeed")
    @Setter
    @Getter
    private File refDataFile;

    @CommandLine.Option(names = {"-R", "--refDataParam"},
            description = "Specifies fields (@|bold name=value|@) that must have a fixed value in order for requests to succeed. When supplied it will be applied to ALL paths. " +
                    "For per-path control, the `--refData` argument must be used")
    @Setter
    Map<String, Object> refDataArguments;

    @CommandLine.Option(names = {"--functionalFlow"},
            description = "Deprecated. Use @|bold cats run <flow.yml>|@ for request-only flows. This option remains available for existing mixed flows.")
    @Getter
    @Setter
    private File functionalFlowFile;

    @CommandLine.Option(names = {"--correlations", "--correlate"},
            description = "Specifies a YAML file with cross-field correlation rules (when/then set or omit) applied to request payloads")
    @Getter
    @Setter
    private File correlationsFile;

    @CommandLine.Option(names = {"--securityFlow"},
            description = "The YAML file used by @|bold SecurityFuzzer|@ to inject special strings in order to exploit possible vulnerabilities")
    @Getter
    @Setter
    private File securityFuzzerFile;

    @CommandLine.Option(names = {"--exportRefData"},
            description = "Write a --refData YAML file populated with variables captured by FunctionalFlowFuzzer")
    @Getter
    @Setter
    private File exportRefDataFile;

    @CommandLine.Option(names = {"--stepTags", "--stepTag"},
            description = "A comma separated list of flow step tags to include when running functional or security flows. If not supplied, all steps are considered",
            split = ",")
    @Setter
    private List<String> stepTags;

    @CommandLine.Option(names = {"--skipStepTags", "--skipStepTag"},
            description = "A comma separated list of flow step tags to skip when running functional or security flows",
            split = ",")
    @Setter
    private List<String> skipStepTags;

    @CommandLine.Option(names = {"-m", "--mutators"},
            description = "A folder containing custom mutators. This argument is taken in consideration only when using the `cats random` sub-command")
    @Getter
    @Setter
    private File mutatorsFolder;

    public List<String> getStepTags() {
        return Optional.ofNullable(stepTags).orElse(List.of());
    }

    public List<String> getSkipStepTags() {
        return Optional.ofNullable(skipStepTags).orElse(List.of());
    }

    /**
     * Copies configured file and parameter options from another {@link FilesArguments} instance.
     *
     * @param other the source {@link FilesArguments}
     */
    public void copyFrom(FilesArguments other) {
        if (other == null || other == this) {
            return;
        }
        this.params = other.params;
        this.urlParamsArguments = other.urlParamsArguments;
        this.headersFile = other.headersFile;
        this.headersMap = other.headersMap;
        this.queryFile = other.queryFile;
        this.queryParamsArguments = other.queryParamsArguments;
        this.refDataFile = other.refDataFile;
        this.refDataArguments = other.refDataArguments;
        this.functionalFlowFile = other.functionalFlowFile;
        this.correlationsFile = other.correlationsFile;
        this.securityFuzzerFile = other.securityFuzzerFile;
        this.securityFlowDocument = other.securityFlowDocument;
        this.exportRefDataFile = other.exportRefDataFile;
        this.stepTags = other.stepTags;
        this.skipStepTags = other.skipStepTags;
        this.mutatorsFolder = other.mutatorsFolder;
    }


    /**
     * Loads all supplied files for --securityFlow, --refData, --urlParams and --headers.
     *
     * @throws IOException if something happens during file processing
     */
    public void loadConfig() throws IOException {
        cachedCorrelationsFile = null;
        cachedFileCorrelationRules = List.of();
        loadSecurityFuzzerFile();
        loadRefData();
        loadURLParams();
        loadHeaders();
        loadQueryParams();
        loadFuzzConfigProperties();
        loadErrorLeaksKeywords();
        loadMutators();
        loadPathsOrder();
    }

    /**
     * Finds legacy reflective {@code T(...)} expressions still present in the loaded headers, query params,
     * reference data, correlations, and functional or security flow files. They are no longer evaluated and
     * are sent to the service as literal values.
     *
     * @return the distinct legacy expressions, or an empty list when the configuration is clean
     */
    public List<String> findLegacyTypeExpressions() {
        List<Object> sources = new ArrayList<>(Arrays.asList(
                headers,
                queryParams,
                refData,
                readYamlForLegacyScan(functionalFlowFile),
                readYamlForLegacyScan(securityFuzzerFile),
                readYamlForLegacyScan(correlationsFile)));
        CatsProjectConfig projectConfig = getProjectConfig();
        if (projectConfig != null) {
            projectConfig.correlations().forEach(rule -> {
                sources.add(rule.when());
                sources.add(rule.set());
            });
        }
        return LegacyExpressions.findTypeExpressions(sources);
    }

    private Object readYamlForLegacyScan(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try {
            return LEGACY_SCAN_YAML_MAPPER.readValue(file, Object.class);
        } catch (IOException | RuntimeException e) {
            log.debug("Skipping legacy T(...) scan for {}: {}", file, e.getMessage());
            return null;
        }
    }

    public void loadPathsOrder() {
        CatsProjectConfig projectConfig = getProjectConfig();
        if (projectConfig != null && !projectConfig.pathsRunOrder().isEmpty()) {
            pathsOrder = new ArrayList<>(projectConfig.pathsRunOrder());
            log.config("Paths order from config: {} path(s)",
                    AnsiUtils.boldYellow(pathsOrder.size()));
            return;
        }
        pathsOrder = Collections.emptyList();
        log.debug("No paths order configured");
    }

    public void loadMutators() throws IOException {
        if (mutatorsFolder == null) {
            log.debug("No custom Mutators folder provided");
            return;
        }
        log.config("Custom Mutators folder: {}",
                AnsiUtils.boldYellow(mutatorsFolder.getCanonicalPath()));
    }

    /**
     * Loads the supplied security fuzzer file into a FunctionalFlowDocument.
     *
     * @throws IOException if something happens while reading the file
     */
    public void loadSecurityFuzzerFile() throws IOException {
        if (securityFuzzerFile == null) {
            log.debug("No SecurityFuzzer file provided");
            securityFlowDocument = null;
            return;
        }
        if (!securityFuzzerFile.isFile()) {
            throw new FileNotFoundException("SecurityFuzzer file does not exist: " + securityFuzzerFile);
        }
        if (!FunctionalFlowParser.isFunctionalFlowFile(securityFuzzerFile)) {
            throw new CatsException("File format is wrong for SecurityFuzzer. Make sure you supply a valid 'steps:' flow yaml file!");
        }
        log.config("SecurityFuzzer file: {}",
                AnsiUtils.boldYellow(securityFuzzerFile.getCanonicalPath()));
        securityFlowDocument = FunctionalFlowParser.parse(securityFuzzerFile);
    }

    /**
     * Loads the supplied reference data file into a Map.
     *
     * @throws IOException if something happens while reading the file
     */
    public void loadRefData() throws IOException {
        CatsProjectConfig projectConfig = getProjectConfig();
        Map<String, Map<String, Object>> fromConfig = projectConfig != null ? projectConfig.refData() : Map.of();
        Map<String, Map<String, Object>> fromFile = this.loadFileAsMapOfMapsOfStrings(refDataFile, "Reference Data");
        this.refData = mergeScopedMaps(fromConfig, fromFile);
        mergeAllEntries(this.refData, refDataArguments);
    }

    /**
     * Loads the supplied query params file into a Map.
     *
     * @throws IOException if something happens while reading the file
     */
    public void loadQueryParams() throws IOException {
        CatsProjectConfig projectConfig = getProjectConfig();
        Map<String, Map<String, Object>> fromConfig = projectConfig != null ? projectConfig.queryParams() : Map.of();
        Map<String, Map<String, Object>> fromFile = this.loadFileAsMapOfMapsOfStrings(queryFile, "Query Params");
        this.queryParams = mergeScopedMaps(fromConfig, fromFile);
        mergeAllEntries(this.queryParams, queryParamsArguments);
    }

    /**
     * Loads the supplied url params into a Map.
     */
    public void loadURLParams() {
        Map<String, String> merged = new LinkedHashMap<>();
        CatsProjectConfig projectConfig = getProjectConfig();
        if (projectConfig != null) {
            projectConfig.urlParams().forEach((k, v) -> merged.put(k, String.valueOf(v)));
        }
        Optional.ofNullable(this.params).orElse(List.of())
                .forEach(param -> merged.put(getUrlParamName(param), getUrlParamValue(param)));
        Optional.ofNullable(urlParamsArguments).orElse(Collections.emptyMap())
                .forEach((k, v) -> merged.put(k, String.valueOf(v)));

        urlParams = new ArrayList<>(merged.entrySet().stream()
                .map(entry -> entry.getKey() + ":" + entry.getValue())
                .toList());

        if (!urlParams.isEmpty()) {
            log.config("URL parameters: {}",
                    AnsiUtils.boldYellow(urlParams));
        }
    }

    /**
     * Loads the supplied headers file into a Map. The method also merges the headers supplied
     * in the file with the ones supplied via the {@code -H} argument.
     *
     * @throws IOException if something happens while reading the file
     */
    public void loadHeaders() throws IOException {
        CatsProjectConfig projectConfig = getProjectConfig();
        Map<String, Map<String, Object>> fromConfig = projectConfig != null ? projectConfig.headers() : Map.of();
        Map<String, Map<String, Object>> fromFile = this.loadFileAsMapOfMapsOfStrings(headersFile, "Headers");
        this.headers = mergeScopedMaps(fromConfig, fromFile);
        mergeAllEntries(this.headers, headersMap);
    }

    /**
     * Returns a list of the --urlParams supplied. The list will contain strings in the {@code name:value} pairs.
     *
     * @return a name:value list of url params to be replaced when calling the service
     */
    public List<String> getUrlParamsList() {
        return Optional.ofNullable(this.urlParams).orElse(Collections.emptyList());
    }

    /**
     * Gets a specific value of the provided url param name provided through the {@code --urlParams} argument.
     * If the url parameter is not found, an empty string will be returned.
     *
     * @param urlParamName the name of the URL parameter
     * @return the value of the url parameter if provided or empty string otherwise
     */
    public String getUrlParam(String urlParamName) {
        return this.getUrlParamsList().stream()
                .filter(param -> getUrlParamName(param).equals(urlParamName))
                .map(FilesArguments::getUrlParamValue)
                .findFirst()
                .orElse("");
    }

    /**
     * Tests if a given parameter is not present in the --urlParams argument.
     *
     * @param parameter the parameter to be tested
     * @return true if the parameter is not present in the --urlParams argument, false otherwise
     */
    public boolean isNotUrlParam(String parameter) {
        return parameter != null && this.getUrlParamsList()
                .stream()
                .map(FilesArguments::getUrlParamName)
                .noneMatch(parameter::equals);
    }

    /**
     * Replaces the current URL parameters with the {@code --urlParams} arguments supplied.
     * The URL parameters are expected to be included in curly brackets.
     *
     * @param startingUrl the base url: {@code http://localhost:8080/{petId}}
     * @return the initial URL with the parameters replaced with --urlParams supplied values: {@code http://localhost:8080/123}
     */
    public String replacePathWithUrlParams(String startingUrl) {
        for (String nameValueParam : this.getUrlParamsList()) {
            String pathVar = "{" + getUrlParamName(nameValueParam) + "}";

            startingUrl = startingUrl.replace(pathVar, CatsUtil.urlEncodePathSegment(getUrlParamValue(nameValueParam)));
        }
        return startingUrl;
    }

    private static String getUrlParamName(String nameValueParam) {
        int separatorIndex = findUrlParamSeparator(nameValueParam);
        return separatorIndex < 0 ? nameValueParam : nameValueParam.substring(0, separatorIndex);
    }

    private static String getUrlParamValue(String nameValueParam) {
        int separatorIndex = findUrlParamSeparator(nameValueParam);
        return separatorIndex < 0 ? "" : nameValueParam.substring(separatorIndex + 1);
    }

    private static int findUrlParamSeparator(String nameValueParam) {
        int colon = nameValueParam.indexOf(':');
        int eq = nameValueParam.indexOf('=');
        if (colon < 0) {
            return eq;
        }
        if (eq < 0) {
            return colon;
        }
        return Math.min(colon, eq);
    }

    /**
     * Returns the header values supplied in the --headers argument.
     * <p>
     * The map keys are the contract paths or {@code all} if headers are applied to all paths.
     *
     * @param path the current path
     * @return a Map representation of the --headers file with paths being the Map keys
     */
    public Map<String, Object> getHeaders(String path) {
        return mergePathAndAll(headers, path, null, false);
    }

    public Map<String, Object> getHeaders(String path, HttpMethod method) {
        return mergePathAndAll(headers, path, method, false);
    }

    public static Map<String, Object> resolveHeaders(FilesArguments filesArguments, String path, HttpMethod method) {
        if (filesArguments == null) {
            return Map.of();
        }
        Map<String, Object> merged = new HashMap<>( Optional.ofNullable(filesArguments.getHeaders(path, method)).orElse(Map.of()));
        Optional.ofNullable(filesArguments.getHeaders(path)).orElse(Map.of()).forEach(merged::putIfAbsent);
        return merged;
    }

    /**
     * Returns the reference data from the --refData file supplied as argument.
     * <p>
     * It returns the reference data for both the given path and the {@code all} key.
     *
     * @param currentPath the current API path
     * @return a Map with the supplied --refData
     */
    public Map<String, Object> getRefData(String currentPath) {
        return mergePathAndAll(refData, currentPath, null, true);
    }

    public Map<String, Object> getRefData(String currentPath, HttpMethod method) {
        return mergePathAndAll(refData, currentPath, method, true);
    }

    public static Map<String, Object> resolveRefData(FilesArguments filesArguments, String path, HttpMethod method) {
        if (filesArguments == null) {
            return Map.of();
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        Optional.ofNullable(filesArguments.getRefData(path, method)).orElse(Map.of())
                .forEach((k, v) -> merged.putIfAbsent(normalizeRefDataKey(k), v));
        Optional.ofNullable(filesArguments.getRefData(path)).orElse(Map.of())
                .forEach((k, v) -> merged.putIfAbsent(normalizeRefDataKey(k), v));
        return merged;
    }

    public static boolean isRefDataField(FilesArguments filesArguments, String path, HttpMethod method, String field) {
        if (filesArguments == null || field == null) {
            return false;
        }
        String normalizedField = FieldCorrelationEvaluator.normalizeFieldPath(field);
        Map<String, Object> resolved = resolveRefData(filesArguments, path, method);
        return resolved.get(field) != null || resolved.get(normalizedField) != null;
    }

    /**
     * Resolves the pinned {@code --refData} value for a field, excluding {@link ServiceCaller#CATS_REMOVE_FIELD}.
     *
     * @param filesArguments the files arguments
     * @param path           the contract path
     * @param method         the HTTP method
     * @param field          the field path
     * @return the pinned reference data value, or empty if absent or marked for removal
     */
    public static Optional<Object> resolveRefDataValue(FilesArguments filesArguments, String path, HttpMethod method, String field) {
        if (filesArguments == null || field == null) {
            return Optional.empty();
        }
        String normalizedField = FieldCorrelationEvaluator.normalizeFieldPath(field);
        Map<String, Object> resolved = resolveRefData(filesArguments, path, method);
        Object value = resolved.getOrDefault(field, resolved.get(normalizedField));
        if (value == null || ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(value))) {
            return Optional.empty();
        }
        return Optional.of(value);
    }

    /**
     * Checks if a field is pinned in {@code --refData} for the path and method being fuzzed. Path and query parameters sharing
     * a name can be pinned separately, using the {@code path.} and {@code query.} prefixes.
     *
     * @param filesArguments the files arguments, possibly null
     * @param data           the current fuzzing data
     * @param field          the field path inside the payload
     * @return true if the field has a reference data entry
     */
    public static boolean isRefDataField(FilesArguments filesArguments, FuzzingData data, String field) {
        return refDataKeys(data, field).anyMatch(key -> isRefDataField(filesArguments, data.getPath(), data.getMethod(), key));
    }

    /**
     * Resolves the pinned {@code --refData} value of a field for the path and method being fuzzed.
     *
     * @param filesArguments the files arguments, possibly null
     * @param data           the current fuzzing data
     * @param field          the field path inside the payload
     * @return the pinned reference data value, or empty if absent or marked for removal
     */
    public static Optional<Object> resolveRefDataValue(FilesArguments filesArguments, FuzzingData data, String field) {
        return refDataKeys(data, field)
                .flatMap(key -> resolveRefDataValue(filesArguments, data.getPath(), data.getMethod(), key).stream())
                .findFirst();
    }

    private static Stream<String> refDataKeys(FuzzingData data, String field) {
        if (data == null || field == null) {
            return Stream.empty();
        }
        Map<String, String> aliases = data.getQueryParamAliases();
        if (QueryParamAliases.isAliasedKey(aliases, field)) {
            return Stream.of("query." + QueryParamAliases.toWireName(aliases, field), field);
        }
        if (data.sendsRequestBody()) {
            return Stream.of(field);
        }
        boolean pathParameter = OpenApiUtils.getPathVariables(data.getPath()).contains(field);
        return pathParameter || QueryParamAliases.isQueryParamKey(data.getQueryParams(), aliases, StringUtils.substringBefore(field, "#"))
                ? Stream.of((pathParameter ? "path." : "query.") + field, field) : Stream.of(field);
    }

    /**
     * Orders pins so that {@code path.id} and {@code query.id} are applied after {@code id}, because they are more specific.
     *
     * @param refData the values pinned for an operation
     * @return the pins, otherwise in the declared order
     */
    public static List<Map.Entry<String, Object>> prefixedLast(Map<String, Object> refData) {
        return refData.entrySet().stream().sorted(Comparator.comparing(pin -> LOCATION_PREFIX.matcher(Objects.toString(pin.getKey(), "")).lookingAt())).toList();
    }

    private static String normalizeRefDataKey(String key) {
        if (key == null || key.matches(CatsDSLWords.ADDITIONAL_PROPERTIES)) {
            return key;
        }
        return FieldCorrelationEvaluator.normalizeFieldPath(key);
    }

    /**
     * Returns the list of field names marked with {@link ServiceCaller#CATS_REMOVE_FIELD}
     * in {@code --refData} for the given path.
     *
     * @param refDataForPath the reference data map for the current API path
     * @return list of field names to remove/skip from fuzzing
     */
    public static List<String> getFieldsToRemoveFromRefData(Map<String, Object> refDataForPath) {
        if (refDataForPath == null || refDataForPath.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> removed = new HashSet<>();
        refDataForPath.forEach((key, val) -> {
            if ("omit".equalsIgnoreCase(key)) {
                extractOmittedFields(val).forEach(f -> removed.add(FieldCorrelationEvaluator.normalizeFieldPath(f)));
            } else if (ServiceCaller.CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(val))) {
                removed.add(FieldCorrelationEvaluator.normalizeFieldPath(key));
            }
        });
        return List.copyOf(removed);
    }

    private static List<String> extractOmittedFields(Object omitValue) {
        if (omitValue instanceof List<?> list) {
            return list.stream().filter(Objects::nonNull).map(o -> String.valueOf(o).trim())
                    .filter(Predicate.not(String::isEmpty)).toList();
        }
        if (omitValue instanceof String str && !str.isBlank()) {
            List<String> items = new ArrayList<>();
            for (String token : str.replace("[", "").replace("]", "").split(",", -1)) {
                if (!token.isBlank()) {
                    items.add(token.trim());
                }
            }
            return items;
        }
        return List.of();
    }

    /**
     * Returns a map with key-value pairs for all additional query parameters corresponding
     * to the given path as well as the ALL entry.
     *
     * @param path the given path
     * @return a key-value map with all additional query params
     */
    public Map<String, Object> getAdditionalQueryParamsForPath(String path) {
        return mergePathAndAll(queryParams, path, null, false);
    }

    /**
     * Returns a list of paths as they are ordered in the pathsOrder file.
     *
     * @return a list of paths in the order they are defined in the pathsOrder file
     */
    public List<String> getPathsOrder() {
        return Optional.ofNullable(pathsOrder).orElse(Collections.emptyList());
    }

    /**
     * Loads per-fuzzer custom configuration from the {@code fuzzersConfig:} section of {@code cats.yml}.
     */
    public void loadFuzzConfigProperties() {
        fuzzConfigProperties = new Properties();
        CatsProjectConfig projectConfig = getProjectConfig();
        if (projectConfig != null && !projectConfig.fuzzersConfig().isEmpty()) {
            fuzzConfigProperties.putAll(projectConfig.fuzzersConfig());
            log.config("Fuzzers custom configuration from config: {} entries",
                    AnsiUtils.boldYellow(projectConfig.fuzzersConfig().size()));
            return;
        }
        log.debug("No Fuzzer custom configuration provided!");
    }

    /**
     * Loads custom error-leak keywords from the {@code errorLeaksKeywords:} section of {@code cats.yml}.
     */
    public void loadErrorLeaksKeywords() {
        errorLeaksKeywordsList = new HashSet<>();
        CatsProjectConfig projectConfig = getProjectConfig();
        if (projectConfig != null && !projectConfig.errorLeaksKeywords().isEmpty()) {
            errorLeaksKeywordsList.addAll(projectConfig.errorLeaksKeywords());
            log.config("Error leaks keywords from config: {} keyword(s)",
                    AnsiUtils.boldYellow(projectConfig.errorLeaksKeywords().size()));
            return;
        }
        log.debug("No error leaks keywords configured!");
    }

    /**
     * Returns all configured cross-field correlation rules, combining inline {@code cats.yml}
     * {@code correlations:} rules with any explicit {@code --correlations} file (which takes precedence).
     *
     * @return immutable list of configured correlation rules
     */
    public List<FunctionalFlowDocument.FieldCorrelationRule> getConfiguredCorrelations() {
        List<FunctionalFlowDocument.FieldCorrelationRule> rules = new ArrayList<>();
        CatsProjectConfig projectConfig = getProjectConfig();
        if (projectConfig != null && !projectConfig.correlations().isEmpty()) {
            rules.addAll(projectConfig.correlations());
        }
        if (correlationsFile != null) {
            rules.addAll(loadCorrelationRulesFromFile(correlationsFile));
        }
        return List.copyOf(rules);
    }

    private List<FunctionalFlowDocument.FieldCorrelationRule> loadCorrelationRulesFromFile(File file) {
        if (file.equals(cachedCorrelationsFile)) {
            return cachedFileCorrelationRules;
        }
        try {
            cachedFileCorrelationRules = FunctionalFlowParser.parseCorrelationFile(file);
            cachedCorrelationsFile = file;
            return cachedFileCorrelationRules;
        } catch (IOException e) {
            log.debug("Unable to parse correlations file {}", file, e);
            return List.of();
        }
    }

    /**
     * Returns the configured {@code responseStatusMapping:} section from {@code cats.yml}, or
     * {@link ResponseStatusMappingConfig#EMPTY} when not configured.
     *
     * @return immutable response status mapping configuration
     */
    public ResponseStatusMappingConfig getResponseStatusMapping() {
        CatsProjectConfig projectConfig = getProjectConfig();
        return projectConfig != null ? projectConfig.responseStatusMapping() : ResponseStatusMappingConfig.EMPTY;
    }

    private CatsProjectConfig getProjectConfig() {
        return configOptions != null ? configOptions.getProjectConfig() : null;
    }

    private static Map<String, Map<String, Object>> mergeScopedMaps(
            Map<String, Map<String, Object>> base, Map<String, Map<String, Object>> overlay) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        putAllScopedEntries(merged, base);
        putAllScopedEntries(merged, overlay);
        return merged;
    }

    private static void putAllScopedEntries(Map<String, Map<String, Object>> target,
                                            Map<String, Map<String, Object>> source) {
        if (source == null || source.isEmpty()) {
            return;
        }
        source.forEach((scope, values) -> {
            if (scope != null && values != null) {
                String canonicalScope = ALL.equalsIgnoreCase(scope.trim()) ? ALL : scope;
                target.computeIfAbsent(canonicalScope, _ -> new LinkedHashMap<>()).putAll(values);
            }
        });
    }

    private static void mergeAllEntries(Map<String, Map<String, Object>> target, Map<String, Object> inlineOverrides) {
        if (inlineOverrides == null || inlineOverrides.isEmpty()) {
            return;
        }
        target.computeIfAbsent(ALL, _ -> new LinkedHashMap<>()).putAll(inlineOverrides);
    }

    Map<String, Object> mergePathAndAll(Map<String, Map<String, Object>> collection, String path, HttpMethod method) {
        return mergePathAndAll(collection, path, method, false);
    }

    Map<String, Object> mergePathAndAll(Map<String, Map<String, Object>> collection, String path, HttpMethod method, boolean normalizeFieldPaths) {
        if (collection == null || collection.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if (path != null) {
            if (method != null) {
                putMatchingEntries(collection, key -> isExactMethodPathMatch(key, path, method), result, normalizeFieldPaths);
            }
            putMatchingEntries(collection, path::equals, result, normalizeFieldPaths);
            if (method != null) {
                putMatchingEntries(collection, key -> isWildcardMethodPathMatch(key, path, method), result, normalizeFieldPaths);
            }
            putMatchingEntries(collection, key -> isWildcardPathMatch(key, path), result, normalizeFieldPaths);
        }
        putMatchingEntries(collection, ALL::equalsIgnoreCase, result, normalizeFieldPaths);
        return result;
    }

    private static void putMatchingEntries(Map<String, Map<String, Object>> collection,
                                           Predicate<String> keyMatcher,
                                           Map<String, Object> target,
                                           boolean normalizeFieldPaths) {
        collection.forEach((k, v) -> {
            if (k != null && v != null && keyMatcher.test(k.trim())) {
                v.forEach((entryKey, entryVal) -> putSingleMatchingEntry(entryKey, entryVal, target, normalizeFieldPaths));
            }
        });
    }

    private static void putSingleMatchingEntry(String entryKey,
                                               Object entryVal,
                                               Map<String, Object> target,
                                               boolean normalizeFieldPaths) {
        if ("omit".equalsIgnoreCase(entryKey)) {
            extractOmittedFields(entryVal).forEach(f ->
                    target.putIfAbsent(effectiveEntryKey(f, normalizeFieldPaths), ServiceCaller.CATS_REMOVE_FIELD));
            return;
        }
        target.putIfAbsent(effectiveEntryKey(entryKey, normalizeFieldPaths), entryVal);
    }

    private static String effectiveEntryKey(String key, boolean normalizeFieldPaths) {
        return normalizeFieldPaths ? normalizeRefDataKey(key) : key;
    }

    private static boolean isExactMethodPathMatch(String key, String path, HttpMethod method) {
        int space = key.indexOf(' ');
        if (space <= 0) {
            return false;
        }
        String keyMethod = key.substring(0, space).trim();
        String keyPath = key.substring(space + 1).trim();
        return method.name().equalsIgnoreCase(keyMethod) && path.equals(keyPath);
    }

    private static boolean isWildcardMethodPathMatch(String key, String path, HttpMethod method) {
        int space = key.indexOf(' ');
        if (space <= 0) {
            return false;
        }
        String keyMethod = key.substring(0, space).trim();
        String keyPath = key.substring(space + 1).trim();
        return method.name().equalsIgnoreCase(keyMethod) && isWildcardPathMatch(keyPath, path);
    }

    private static boolean isWildcardPathMatch(String pattern, String path) {
        if (!pattern.endsWith("*") || pattern.contains(" ")) {
            return false;
        }
        String prefix = pattern.substring(0, pattern.length() - 1);
        return !prefix.isEmpty() && path.startsWith(prefix);
    }

    private Map<String, Map<String, Object>> loadFileAsMapOfMapsOfStrings(File file, String fileType) throws IOException {
        try {
            if (file == null) {
                log.debug("No {} file provided!", fileType);
                return new HashMap<>();
            }

            log.config("{} file: {}", fileType,
                    AnsiUtils.boldYellow(file.getCanonicalPath()));
            Map<String, Map<String, Object>> fromFile = parseYaml(file.getCanonicalPath());
            log.debug("{} file loaded successfully: {}", fileType, fromFile);

            return fromFile;
        } catch (IllegalArgumentException e) {
            throw new CatsException("File format is wrong for " + fileType + ". Make sure you supply a valid yaml file!", e);
        }
    }

    static Map<String, Map<String, Object>> parseYaml(String yaml) throws IOException {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        ObjectMapper mapper = new ObjectMapper(new YAMLFactory());
        try (Reader reader = new InputStreamReader(new FileInputStream(yaml), StandardCharsets.UTF_8)) {
            JsonNode node = mapper.reader().readTree(reader);
            Map<String, Object> paths = mapper.convertValue(node, Map.class);

            for (Map.Entry<String, Object> entry : Optional.ofNullable(paths).orElse(Collections.emptyMap()).entrySet()) {
                Map<String, Object> properties = mapper.convertValue(entry.getValue(), LinkedHashMap.class);
                result.put(entry.getKey(), properties);
            }
        }
        return result;
    }
}
