package com.endava.cats.command;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.annotations.HeaderFuzzer;
import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.annotations.Linter;
import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.command.model.FuzzerListEntry;
import com.endava.cats.command.model.MutatorEntry;
import com.endava.cats.command.model.PathDetailsEntry;
import com.endava.cats.command.model.PathListEntry;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.special.mutators.api.CustomMutatorConfig;
import com.endava.cats.fuzzer.special.mutators.api.Mutator;
import com.endava.cats.generator.format.api.OpenAPIFormat;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.AnnotationUtils;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.apache.commons.lang3.StringUtils;
import picocli.CommandLine;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;


/**
 * List various information such as: OpenAPI paths, fuzzers list, format supported by CATS and so on.
 */
@CommandLine.Command(
        name = "list",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "List Fuzzers, OpenAPI paths, OpenAPI formats, Mutators, Custom Mutator Types and FieldFuzzing strategies",
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful program execution",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: contract could not be read or an execution error occurred"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  List all paths for an OpenAPI contract:",
                "    cats list --paths -c openapi.yml",
                "", "  List all available fuzzers:",
                "    cats list --fuzzers"},
        versionProvider = VersionProvider.class)
@Unremovable
public class ListCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private static final int NAME_COLUMN_MAX_WIDTH = 34;
    private static final int FORMAT_COLUMN_MAX_WIDTH = 24;
    private static final int METHOD_COLUMN_WIDTH = 7;
    private static final int MAX_PROFILE_FUZZER_LINES = 3;
    private static final String TOKEN_SEPARATOR = " · ";
    private static final List<String> METHOD_DISPLAY_ORDER = List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE");

    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();
    private final List<Fuzzer> fuzzersList;

    private final List<String> formats;
    private final Map<String, Set<String>> formatAliases;
    private final List<MutatorEntry> mutators;
    private final ProfileLoader profileLoader;
    private int exitCode = CatsExitCode.OK;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Inject
    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.ArgGroup(multiplicity = "1")
    ListCommandGroups listCommandGroups;
    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output to console in JSON format")
    private boolean json;

    /**
     * Constructs a new instance of the {@code ListCommand} class.
     *
     * @param fuzzersList   an instance containing all registered fuzzers
     * @param formats       an instance containing a list of OpenAPI formats, including their matching formats
     * @param mutators      an instance containing a list of mutators
     * @param profileLoader an instance of the {@code ProfileLoader} class
     */
    public ListCommand(ProfileLoader profileLoader, @Any Instance<Fuzzer> fuzzersList, @Any Instance<OpenAPIFormat> formats, @Any Instance<Mutator> mutators) {
        this.fuzzersList = fuzzersList.stream().toList();
        this.formats = formats.stream().flatMap(format -> format.matchingFormats().stream())
                .filter(StringUtils::isNotBlank).distinct().sorted().toList();
        this.formatAliases = formats.stream()
                .map(format -> format.matchingFormats().stream().filter(StringUtils::isNotBlank).toList())
                .filter(aliases -> !aliases.isEmpty())
                .collect(Collectors.toMap(List::getFirst, LinkedHashSet::new, ListCommand::mergeAliases, TreeMap::new));
        this.mutators = mutators.stream().map(m -> new MutatorEntry(m.getClass().getSimpleName(), m.description())).sorted().toList();
        this.profileLoader = profileLoader;
    }

    @Override
    public void run() {
        CatsRandom.initRandom(0);
        if (listCommandGroups.listFuzzersGroup != null && listCommandGroups.listFuzzersGroup.fuzzers) {
            listFuzzers();
        }
        if (listCommandGroups.listFuzzersGroup != null && listCommandGroups.listFuzzersGroup.linters) {
            listLinters();
        }
        if (listCommandGroups.listStrategiesGroup != null && listCommandGroups.listStrategiesGroup.strategies) {
            listFuzzerStrategies();
        }
        if (listCommandGroups.listContractOptions != null && listCommandGroups.listContractOptions.paths) {
            listContractPaths();
        }
        if (listCommandGroups.listFormats != null && listCommandGroups.listFormats.formats) {
            listFormats();
        }

        if (listCommandGroups.listMutatorsGroup != null && listCommandGroups.listMutatorsGroup.mutators) {
            listMutators();
        }

        if (listCommandGroups.listMutatorsGroup != null && listCommandGroups.listMutatorsGroup.customMutatorTypes) {
            listMutatorsTypes();
        }

        if (listCommandGroups.listProfilesGroup != null && listCommandGroups.listProfilesGroup.profiles) {
            listProfiles();
        }
    }

    void listProfiles() {
        syncProjectProfiles();
        Collection<ProfileLoader.Profile> profiles = profileLoader.getAvailableProfilesDetails();
        if (json) {
            PrettyLoggerFactory.getConsoleLogger().noFormat(JsonUtils.GSON.toJson(profiles));
            return;
        }
        logger.noFormat(ConsoleStyleUtils.commandTitle("CATS Profiles", profiles.size() + " registered"));
        int nameWidth = ConsoleStyleUtils.termWidth(profiles.stream()
                .map(profile -> new ConsoleStyleUtils.Definition(profile.name(), "")).toList(), NAME_COLUMN_MAX_WIDTH);
        profiles.forEach(profile -> renderProfileEntry(profile, nameWidth));
    }

    private void renderProfileEntry(ProfileLoader.Profile profile, int nameWidth) {
        logger.noFormat("");
        ConsoleStyleUtils.definitionList(List.of(new ConsoleStyleUtils.Definition(profile.name(), profile.displayDescription())),
                nameWidth, AnsiUtils::bold, AnsiUtils::dim).forEach(logger::noFormat);
        profileFuzzerLines(profile, " ".repeat(nameWidth + 4)).forEach(logger::noFormat);
    }

    private static List<String> profileFuzzerLines(ProfileLoader.Profile profile, String indent) {
        List<String> fuzzers = profile.fuzzers();
        if (fuzzers.isEmpty()) {
            return List.of(indent + AnsiUtils.cyan("all fuzzers"));
        }
        String countLabel = AnsiUtils.cyan(ConsoleUtils.pluralize(fuzzers.size(), "fuzzer")) + "  ";
        String continuation = indent + " ".repeat(ConsoleUtils.visibleLength(countLabel));
        int width = Math.max(ConsoleUtils.getTerminalWidth() - continuation.length() - 1, 30);
        List<String> wrapped = ConsoleStyleUtils.wrapTokens(fuzzers, TOKEN_SEPARATOR, width);
        List<String> shown = wrapped.stream().limit(MAX_PROFILE_FUZZER_LINES).toList();
        List<String> lines = new ArrayList<>(ConsoleStyleUtils.hangingIndent(shown, indent + countLabel, continuation, AnsiUtils::dim));
        int hidden = fuzzers.size() - shown.stream().mapToInt(line -> line.split(TOKEN_SEPARATOR).length).sum();
        if (hidden > 0) {
            lines.add(continuation + AnsiUtils.dim("… +%d more · ".formatted(hidden)) + AnsiUtils.cyan("cats explain --type profile " + profile.name()));
        }
        return lines;
    }

    private static Set<String> mergeAliases(Set<String> first, Set<String> second) {
        Set<String> merged = new LinkedHashSet<>(first);
        merged.addAll(second);
        return merged;
    }

    private void syncProjectProfiles() {
        if (configOptions == null) {
            return;
        }
        profileLoader.resetToBuiltInProfiles();
        if (configOptions.getProjectConfig() != null) {
            try {
                profileLoader.loadProfiles(configOptions.getProjectConfig().customProfiles());
            } catch (IllegalArgumentException e) {
                if (spec != null) {
                    throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage(), e);
                }
                throw e;
            }
        }
    }

    void listLinters() {
        List<Fuzzer> linters = filterFuzzers(Linter.class);
        if (json) {
            List<FuzzerListEntry> fuzzerEntries = List.of(new FuzzerListEntry().category("Linters").fuzzers(linters));
            PrettyLoggerFactory.getConsoleLogger().noFormat(JsonUtils.GSON.toJson(fuzzerEntries));
        } else {
            logger.noFormat(ConsoleStyleUtils.commandTitle("CATS Linters", linters.size() + " registered"));
            displayFuzzers(linters, Linter.class);
        }
    }

    void listFormats() {
        if (json) {
            PrettyLoggerFactory.getConsoleLogger().noFormat(JsonUtils.GSON.toJson(formats));
        } else {
            logger.noFormat(ConsoleStyleUtils.commandTitle("OpenAPI Formats", formats.size() + " supported", formatAliases.size() + " generators"));
            List<ConsoleStyleUtils.Definition> definitions = formatAliases.entrySet().stream()
                    .map(entry -> new ConsoleStyleUtils.Definition(entry.getKey(),
                            entry.getValue().stream().skip(1).collect(Collectors.joining(TOKEN_SEPARATOR))))
                    .toList();
            ConsoleStyleUtils.definitionList(definitions, ConsoleStyleUtils.termWidth(definitions, FORMAT_COLUMN_MAX_WIDTH),
                    AnsiUtils::bold, AnsiUtils::dim).forEach(logger::noFormat);
        }
    }

    void listMutatorsTypes() {
        if (json) {
            PrettyLoggerFactory.getConsoleLogger().noFormat(JsonUtils.GSON.toJson(CustomMutatorConfig.Type.values()));
        } else {
            CustomMutatorConfig.Type[] types = CustomMutatorConfig.Type.values();
            logger.noFormat(ConsoleStyleUtils.commandTitle("Custom Mutator Types", types.length + " supported"));
            logger.noFormat("  {}", Arrays.stream(types).map(Enum::name).collect(Collectors.joining(AnsiUtils.dim(TOKEN_SEPARATOR))));
        }
    }

    void listMutators() {
        if (json) {
            PrettyLoggerFactory.getConsoleLogger().noFormat(JsonUtils.GSON.toJson(mutators));
        } else {
            logger.noFormat(ConsoleStyleUtils.commandTitle("CATS Mutators", mutators.size() + " registered"));
            List<ConsoleStyleUtils.Definition> definitions = mutators.stream()
                    .map(mutator -> new ConsoleStyleUtils.Definition(mutator.name(), mutator.description()))
                    .toList();
            ConsoleStyleUtils.definitionList(definitions, ConsoleStyleUtils.termWidth(definitions, NAME_COLUMN_MAX_WIDTH),
                    AnsiUtils::bold, AnsiUtils::dim).forEach(logger::noFormat);
        }
    }

    void listContractPaths() {
        try {
            OpenAPI openAPI = OpenApiUtils.readOpenApi(listCommandGroups.listContractOptions.contract);
            if (listCommandGroups.listContractOptions.path == null) {
                this.listAllPaths(openAPI);
            } else {
                this.listPath(openAPI, listCommandGroups.listContractOptions.path);
            }
        } catch (IOException | RuntimeException e) {
            logger.debug("Exception while reading contract!", e);
            logger.error("Error while reading contract. The file might not exist or is not reachable: {}. Error message: {}",
                    listCommandGroups.listContractOptions.contract, e.getMessage());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        }
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    void listPath(OpenAPI openAPI, String path) {
        PathItem pathItem = openAPI.getPaths().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(path))
                .map(Map.Entry::getValue)
                .findFirst().orElseThrow();
        List<PathDetailsEntry.OperationDetails> operations = new ArrayList<>();
        for (Map.Entry<PathItem.HttpMethod, Operation> entry : pathItem.readOperationsMap().entrySet()) {
            PathItem.HttpMethod httpMethod = entry.getKey();
            Operation operation = entry.getValue();
            Set<String> responseCodes = OpenApiUtils.responseCodesFromOperations(operation);
            Set<String> headers = OpenApiUtils.headersFromOperation(new String[]{""}, operation);
            Set<String> queryParams = OpenApiUtils.queryParametersFromOperations(operation);

            PathDetailsEntry.OperationDetails operationDetails = PathDetailsEntry.OperationDetails.builder()
                    .operationId(operation.getOperationId())
                    .queryParams(queryParams)
                    .responses(responseCodes)
                    .headers(headers)
                    .httpMethod(httpMethod.name())
                    .build();

            operations.add(operationDetails);
        }
        PathDetailsEntry pathDetailsEntry = PathDetailsEntry.builder()
                .path(path)
                .operations(operations)
                .build();

        if (json) {
            logger.noFormat(JsonUtils.GSON.toJson(pathDetailsEntry));
        } else {
            logger.noFormat(AnsiUtils.boldCyan(ConsoleStyleUtils.SECTION_MARK) + ConsoleStyleUtils.pathTemplate(path));
            for (PathDetailsEntry.OperationDetails operation : pathDetailsEntry.getOperations()) {
                renderOperationDetails(operation);
            }
        }
    }

    private void renderOperationDetails(PathDetailsEntry.OperationDetails operation) {
        String opId = operation.getOperationId() == null || operation.getOperationId().isBlank()
                ? "" : ConsoleUtils.dotSeparator() + AnsiUtils.dim(operation.getOperationId());
        logger.noFormat("");
        logger.noFormat("  {}{}", ConsoleStyleUtils.httpMethod(operation.getHttpMethod()), opId);
        logger.noFormat("    {}  {}", AnsiUtils.dim("%-10s".formatted("responses")), formatResponseCodes(operation.getResponses()));
        logger.noFormat("    {}  {}", AnsiUtils.dim("%-10s".formatted("headers")), formatSetOrDash(operation.getHeaders()));
        logger.noFormat("    {}  {}", AnsiUtils.dim("%-10s".formatted("query")), formatSetOrDash(operation.getQueryParams()));
    }

    private static String formatResponseCodes(Collection<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return AnsiUtils.dim("—");
        }
        return codes.stream().map(ConsoleStyleUtils::statusCode).collect(Collectors.joining(AnsiUtils.dim(", ")));
    }

    private static String formatSetOrDash(Collection<?> items) {
        if (items == null || items.isEmpty()) {
            return AnsiUtils.dim("—");
        }
        return items.stream().map(String::valueOf).collect(Collectors.joining(", "));
    }

    private void listAllPaths(OpenAPI openAPI) {
        PathListEntry pathListEntry = createPathEntryList(openAPI);
        boolean preserveExecutionOrder = listCommandGroups.listContractOptions.executionOrder;

        if (json) {
            PrettyLoggerFactory.getConsoleLogger().noFormat(JsonUtils.GSON.toJson(pathListEntry));
        } else {
            logger.noFormat("{}{}{}",
                    ConsoleStyleUtils.count(pathListEntry.getNumberOfPaths(), "path"),
                    ConsoleUtils.dotSeparator(),
                    ConsoleStyleUtils.count(pathListEntry.getNumberOfOperations(), "operation"));
            List<PathListEntry.PathDetails> items = preserveExecutionOrder
                    ? pathListEntry.getPathDetailsList()
                    : pathListEntry.getPathDetailsList().stream().sorted().toList();
            int pathWidth = Math.clamp(items.stream().mapToInt(i -> i.getPath().length()).max().orElse(0), 12, 56);
            List<String> methodColumns = methodColumns(items);
            items.forEach(item -> logger.noFormat("  {}  {}",
                    ConsoleStyleUtils.padVisible(ConsoleStyleUtils.pathTemplate(item.getPath()), pathWidth),
                    formatMethodCells(item, methodColumns)));
        }
    }

    private static List<String> methodColumns(List<PathListEntry.PathDetails> items) {
        return items.stream()
                .flatMap(item -> item.getMethods().stream().map(Enum::name))
                .distinct()
                .sorted(Comparator.comparingInt(ListCommand::methodDisplayRank).thenComparing(Comparator.naturalOrder()))
                .toList();
    }

    private static int methodDisplayRank(String method) {
        int rank = METHOD_DISPLAY_ORDER.indexOf(method);
        return rank < 0 ? METHOD_DISPLAY_ORDER.size() : rank;
    }

    private static String formatMethodCells(PathListEntry.PathDetails item, List<String> methodColumns) {
        Set<String> methods = item.getMethods().stream().map(Enum::name).collect(Collectors.toSet());
        return methodColumns.stream()
                .map(method -> methods.contains(method)
                        ? ConsoleStyleUtils.httpMethod(method, METHOD_COLUMN_WIDTH)
                        : " ".repeat(METHOD_COLUMN_WIDTH))
                .collect(Collectors.joining())
                .stripTrailing();
    }

    PathListEntry createPathEntryList(OpenAPI openAPI) {
        Map<String, PathItem> filteredPaths = Optional.ofNullable(openAPI.getPaths()).orElse(new Paths())
                .entrySet()
                .stream()
                .filter(entry -> entry.getValue().readOperationsMap().values()
                        .stream()
                        .anyMatch(operation -> listCommandGroups.listContractOptions.tag == null ||
                                Optional.ofNullable(operation.getTags()).orElse(Collections.emptyList())
                                        .contains(listCommandGroups.listContractOptions.tag)))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        int numberOfPaths = filteredPaths.size();
        int numberOfOperations = filteredPaths.values().stream().mapToInt(OpenApiUtils::countPathOperations).sum();
        List<PathListEntry.PathDetails> pathDetailsList = new ArrayList<>();
        boolean orderByDependency = listCommandGroups.listContractOptions.executionOrder;
        List<Map.Entry<String, PathItem>> pathEntries = new ArrayList<>(filteredPaths.entrySet());
        if (orderByDependency) {
            pathEntries.sort(CatsUtil.createCustomComparatorBasedOnPathsOrder(Collections.emptyList()));
            pathEntries = OperationDependencyOrder.order(openAPI, pathEntries);
        }

        for (Map.Entry<String, PathItem> pathEntry : pathEntries) {
            String pathName = pathEntry.getKey();
            PathItem pathItem = pathEntry.getValue();
            List<HttpMethod> httpMethods = HttpMethod.OPERATIONS.entrySet()
                    .stream()
                    .filter(entry -> entry.getValue().apply(pathItem) != null)
                    .map(Map.Entry::getKey)
                    .toList();

            pathDetailsList.add(PathListEntry.PathDetails
                    .builder()
                    .methods(httpMethods)
                    .path(pathName)
                    .build());
        }
        return PathListEntry.builder()
                .numberOfPaths(numberOfPaths)
                .numberOfOperations(numberOfOperations)
                .pathDetailsList(pathDetailsList)
                .build();
    }

    void listFuzzerStrategies() {
        if (json) {
            PrettyLoggerFactory.getConsoleLogger().noFormat(JsonUtils.GSON.toJson(FuzzingData.SetFuzzingStrategy.values()));
        } else {
            FuzzingData.SetFuzzingStrategy[] strategies = FuzzingData.SetFuzzingStrategy.values();
            logger.noFormat(ConsoleStyleUtils.commandTitle("Fields Fuzzing Strategies", strategies.length + " registered"));
            logger.noFormat("  {}", Arrays.stream(strategies).map(Enum::name).collect(Collectors.joining(AnsiUtils.dim(TOKEN_SEPARATOR))));
        }
    }

    void listFuzzers() {
        List<Fuzzer> fieldFuzzers = filterFuzzers(FieldFuzzer.class);
        List<Fuzzer> headerFuzzers = filterFuzzers(HeaderFuzzer.class);
        List<Fuzzer> httpFuzzers = filterFuzzers(HttpFuzzer.class);
        List<Fuzzer> contractInfo = filterFuzzers(Linter.class);

        if (json) {
            List<FuzzerListEntry> fuzzerEntries = List.of(
                    new FuzzerListEntry().category("Field").fuzzers(fieldFuzzers),
                    new FuzzerListEntry().category("Header").fuzzers(headerFuzzers),
                    new FuzzerListEntry().category("HTTP").fuzzers(httpFuzzers),
                    new FuzzerListEntry().category("Linters").fuzzers(contractInfo));
            PrettyLoggerFactory.getConsoleLogger().noFormat(JsonUtils.GSON.toJson(fuzzerEntries));
        } else {
            logger.noFormat(ConsoleStyleUtils.commandTitle("CATS Fuzzers", fuzzersList.size() + " registered"));
            displayFuzzers(fieldFuzzers, FieldFuzzer.class);
            displayFuzzers(headerFuzzers, HeaderFuzzer.class);
            displayFuzzers(httpFuzzers, HttpFuzzer.class);
            displayFuzzers(contractInfo, Linter.class);
        }
    }

    List<Fuzzer> filterFuzzers(Class<? extends Annotation> annotation) {
        return fuzzersList.stream()
                .filter(fuzzer -> AnnotationUtils.findAnnotation(fuzzer.getClass(), annotation) != null)
                .sorted(Comparator.comparing(Object::toString))
                .toList();
    }

    void displayFuzzers(List<Fuzzer> fuzzers, Class<? extends Annotation> annotation) {
        logger.noFormat("");
        logger.noFormat(ConsoleStyleUtils.sectionTitle(categoryTitle(annotation), fuzzers.size()));
        List<ConsoleStyleUtils.Definition> definitions = fuzzers.stream()
                .map(fuzzer -> new ConsoleStyleUtils.Definition(ConsoleUtils.removeFuzzerSuffix(fuzzer.toString()), fuzzer.description()))
                .toList();
        ConsoleStyleUtils.definitionList(definitions, ConsoleStyleUtils.termWidth(definitions, NAME_COLUMN_MAX_WIDTH),
                AnsiUtils::bold, AnsiUtils::dim).forEach(logger::noFormat);
    }

    private static String categoryTitle(Class<? extends Annotation> annotation) {
        return switch (annotation.getSimpleName()) {
            case "Linter" -> "Linters";
            case "HttpFuzzer" -> "HTTP fuzzers";
            default -> annotation.getSimpleName().replace("Fuzzer", "") + " fuzzers";
        };
    }

    static class ListCommandGroups {
        @CommandLine.ArgGroup(exclusive = false, heading = "List OpenAPI Contract Paths%n")
        ListContractOptions listContractOptions;

        @CommandLine.ArgGroup(multiplicity = "1", heading = "List Fuzzers%n")
        ListFuzzersGroup listFuzzersGroup;

        @CommandLine.ArgGroup(exclusive = false, heading = "List Mutators%n")
        ListMutatorsGroup listMutatorsGroup;

        @CommandLine.ArgGroup(exclusive = false, heading = "List Fields Fuzzer Strategies%n")
        ListStrategies listStrategiesGroup;

        @CommandLine.ArgGroup(exclusive = false, heading = "List Supported OpenAPI Formats%n")
        ListFormats listFormats;

        @CommandLine.ArgGroup(exclusive = false, heading = "List Profiles%n")
        ListProfilesGroup listProfilesGroup;
    }

    static class ListFormats {
        @CommandLine.Option(
                names = {"--formats", "formats"},
                description = "Display all formats supported by CATS generators",
                required = true)
        boolean formats;
    }

    static class ListStrategies {
        @CommandLine.Option(
                names = {"--fieldsFuzzingStrategies", "fieldsFuzzingStrategies"},
                description = "Display all current registered Fields Fuzzing Strategies",
                required = true)
        boolean strategies;
    }

    static class ListFuzzersGroup {
        @CommandLine.Option(
                names = {"-f", "--fuzzers", "fuzzers"},
                description = "Display all current registered Fuzzers")
        boolean fuzzers;

        @CommandLine.Option(
                names = {"--linters", "linters"},
                description = "Display all current registered Linters")
        boolean linters;
    }

    static class ListProfilesGroup {
        @CommandLine.Option(
                names = {"--profiles", "profiles"},
                description = "Display all current registered Profiles")
        boolean profiles;
    }

    static class ListMutatorsGroup {
        @CommandLine.Option(
                names = {"-m", "--mutators", "mutators"},
                description = "Display all current registered Mutators")
        boolean mutators;

        @CommandLine.Option(
                names = {"--customMutatorTypes", "--cmt"},
                description = "Display types supported by the Custom Mutator")
        boolean customMutatorTypes;
    }

    static class ListContractOptions {
        @CommandLine.Option(
                names = {"-p", "--paths", "paths"},
                description = "Display all paths from the OpenAPI contract/spec",
                required = true)
        boolean paths;

        @CommandLine.Option(names = {"--path"},
                description = "A path to display more info")
        private String path;

        @CommandLine.Option(names = {"-t", "--tag"},
                description = "Tag to filter paths")
        private String tag;

        @CommandLine.Option(names = {"--executionOrder", "--dependencyOrder"},
                description = "Display paths and operations in the producer-to-consumer execution order computed by CATS")
        boolean executionOrder;

        @CommandLine.Option(
                names = {"-c", "--contract"},
                description = "The OpenAPI contract/spec",
                required = true)
        String contract;
    }

}
