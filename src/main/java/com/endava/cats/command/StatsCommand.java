package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.openapi.stats.StatsAccess;
import com.endava.cats.openapi.stats.StatsCompleteness;
import com.endava.cats.openapi.stats.StatsInventory;
import com.endava.cats.openapi.stats.StatsOperational;
import com.endava.cats.openapi.stats.StatsPagination;
import com.endava.cats.openapi.stats.StatsSchemaUsage;
import com.endava.cats.openapi.stats.StatsSection;
import com.endava.cats.openapi.stats.StatsSource;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.VersionProvider;
import com.google.errorprone.annotations.Immutable;
import io.quarkus.arc.Unremovable;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;
import picocli.CommandLine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Gets stats about an OpenAPI spec.
 */
@CommandLine.Command(
        name = "stats",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Summarize the API surface and conventions declared in an OpenAPI contract",
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful program execution",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: contract could not be read or parsed",
                "@|bold 130|@:Execution was cancelled"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Print stats for an OpenAPI contract:",
                "    cats stats -c openapi.yml",
                "", "  Show method, tag, access, and schema breakdowns:",
                "    cats stats -c openapi.yml -v",
                "", "  Show the full evidence and component names:",
                "    cats stats -c openapi.yml -vv",
                "", "  Print stats for an OpenAPI contract, but exclude description:",
                "    cats stats -c openapi.yml --skip DESCRIPTION"},
        versionProvider = VersionProvider.class)
@Unremovable
public class StatsCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private static final int PREVIEW_ITEMS = 5;
    private static final int SUMMARY_LINE_WIDTH = 84;
    private static final Pattern ATTENTION_FACT = Pattern.compile("\\b(without|missing|duplicate|no|unspecified|undeclared|unused|inconsistent|orphan|deprecated)\\b");
    private static final int PREVIEW_TEXT_WIDTH = 160;

    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();
    private int exitCode = CatsExitCode.OK;
    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output to console in JSON format")
    private boolean json;

    @CommandLine.Option(names = {"-v", "--verbose"},
            description = "Show short breakdowns. Repeat (-vv) for full operation and component details. Text only.")
    private boolean[] verbose = new boolean[0];

    @CommandLine.Option(names = {"--detailed"},
            description = "Show full operation and component details (equivalent to -vv). Text only.")
    private boolean detailed;

    @CommandLine.Option(names = {"-c", "--contract"},
            description = "The OpenAPI contract/spec", required = true)
    private String contract;

    @CommandLine.Option(names = {"--skip"},
            description = "Sections to skip in text output. JSON output will still include them", split = ",")
    private List<Details> skip = Collections.emptyList();

    /**
     * Holds the type of details extracted from OpenAPI.
     */
    enum Details {
        TITLE("Title", null, false),
        DESCRIPTION("Description", stats -> stats.description, false),
        VERSION("Version", null, false),
        DOCS("Docs URL", stats -> stats.docsUrl, false),
        OPENAPI_VERSION("OpenAPI version", null, false),
        PATHS("Paths", null, false),
        OPERATIONS("Operations", null, false),
        DEPRECATED_OPERATIONS("Deprecated operations", stats -> stats.deprecatedOperations, true),
        DEPRECATED_HEADERS("Deprecated headers", stats -> stats.deprecatedHeaders, true),
        OPERATIONS_MISSING_DESCRIPTION("Missing descriptions", stats -> stats.operationsMissingDescription, true),
        SERVERS("Servers", stats -> stats.servers, false),
        SECURITY_SCHEMES("Security schemes", stats -> stats.securitySchemes, true),
        UNUSED_SCHEMES("Unused schemas", stats -> stats.unusedSchemes, true),
        TAGS("Global tags", stats -> stats.tags, true),
        TAGS_OPERATIONS("Operation tags", stats -> stats.operationsTags, true),
        VERSIONING("API versioning", stats -> stats.apiVersions, false),
        CONSUMES("Consumes", stats -> stats.consumesContentTypes, false),
        PRODUCES("Produces", stats -> stats.producesContentTypes, false),
        HTTP_METHODS("HTTP methods", stats -> stats.usedHttpMethods, false),
        RATE_LIMIT("Rate limit headers", stats -> stats.rateLimitHeaders, false),
        TRACING("Tracing headers", stats -> stats.traceIdHeaders, false),
        IDEMPOTENCY("Idempotency headers", stats -> stats.idempotencyHeaders, false),
        AUTHENTICATION("Auth headers", stats -> stats.authenticationHeaders, false),
        RESPONSE_CODES("Response codes", stats -> stats.responseCodes, false),
        EXTENSIONS("Global extensions", stats -> stats.extensions, false),
        PAGINATION("Pagination", null, false),
        MONITORING("Monitoring candidates", stats -> stats.monitoringEndpoints, false),
        INVENTORY("Inventory", null, false),
        ACCESS("Declared access", null, false),
        COMPLETENESS("Consumer contract", null, false),
        SCHEMAS("Schema use", null, false),
        OPERATIONAL("Operational declarations", null, false);

        private final String label;
        private final StatValue property;
        private final boolean showCount;

        Details(String label, StatValue property, boolean showCount) {
            this.label = label;
            this.property = property;
            this.showCount = showCount;
        }

    }

    @FunctionalInterface
    @Immutable
    private interface StatValue {
        Object apply(Stats stats);
    }

    @Override
    public void run() {
        try {
            StatsSource source = StatsSource.read(contract);
            Stats stats = summarize(source);
            if (json) {
                displayJson(stats);
            } else {
                displayText(stats);
            }
            exitCode = CatsExitCode.OK;
        } catch (CatsExecutionCancelledException _) {
            exitCode = CatsExitCode.CANCELLED;
        } catch (Exception e) {
            logger.fatal("Could not read or analyze the OpenAPI contract ({})", e.getClass().getSimpleName());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        }
    }

    private static Stats summarize(StatsSource source) {
        OpenAPI api = source.api();
        StatsInventory inventory = new StatsInventory(source);
        var components = inventory.components(normalizedComponents(api));
        var access = new StatsAccess(api, inventory);
        var graph = StatsSchemaUsage.analyze(source, inventory, components.get("schemas"));
        var pagination = StatsPagination.analyze(api, inventory);
        var operational = StatsOperational.analyze(api, inventory);
        Stats stats = baseStats(source, inventory, components);
        stats.authenticationHeaders = access.authenticationHeaders();
        stats.unusedSchemes = graph.unusedSchemas();
        stats.pathsMissingPagination = pagination.missingPaths();
        addOperationalDetails(operational, stats);
        var overview = new TreeMap<>(Map.of("inventory", inventory.section(components), "access", access.section(),
                "schemas", graph.section(), "pagination", pagination.section(), "operational", operational.section(),
                "completeness", StatsCompleteness.analyze(api, components.get("schemas"), inventory)));
        stats.overview = Collections.unmodifiableMap(overview);
        return stats;
    }

    private static Stats baseStats(StatsSource source, StatsInventory inventory, Map<String, Set<String>> components) {
        OpenAPI api = source.api();
        Stats stats = new Stats();
        stats.pathSize = api.getPaths().size();
        stats.operationSize = inventory.paths().size();
        stats.openApiVersion = api.getSpecVersion().name();
        stats.sourceOpenApiVersion = source.version();
        stats.diagnostics = source.diagnostics();
        addMetadata(api, inventory, stats);
        addComponents(components, stats);
        addOperationDetails(inventory, stats);
        return stats;
    }

    private static void addMetadata(OpenAPI api, StatsInventory inventory, Stats stats) {
        Info info = OpenApiUtils.getInfo(api);
        stats.title = info.getTitle();
        stats.description = info.getDescription();
        stats.version = info.getVersion();
        stats.servers = inventory.servers();
        stats.docsUrl = OpenApiUtils.getDocumentationUrl(api);
        stats.tags = StatsInventory.sorted(OpenApiUtils.getAllTags(api).stream());
        stats.extensions = StatsInventory.sorted(OpenApiUtils.getExtensions(api).stream());
        stats.apiVersions = inventory.versionLabels();
    }

    private static Map<String, Set<String>> normalizedComponents(OpenAPI api) {
        return Map.of("requestBodies", OpenApiUtils.getRequestBodies(api), "schemas", OpenApiUtils.getSchemas(api),
                "responses", OpenApiUtils.getResponses(api), "securitySchemes", OpenApiUtils.getSecuritySchemes(api),
                "parameters", OpenApiUtils.getParameters(api), "headers", OpenApiUtils.getHeaders(api),
                "examples", OpenApiUtils.getExamples(api).keySet(), "links", names(api.getComponents().getLinks()),
                "callbacks", names(api.getComponents().getCallbacks()), "pathItems", names(api.getComponents().getPathItems()));
    }

    private static Set<String> names(Map<String, ?> section) {
        return section == null ? Set.of() : section.keySet();
    }

    private static void addComponents(Map<String, Set<String>> components, Stats stats) {
        stats.requestBodies = components.get("requestBodies");
        stats.schemas = components.get("schemas");
        stats.responses = components.get("responses");
        stats.securitySchemes = components.get("securitySchemes");
        stats.parameters = components.get("parameters");
        stats.headers = components.get("headers");
        stats.examples = components.get("examples");
    }

    private static void addOperationDetails(StatsInventory inventory, Stats stats) {
        stats.deprecatedOperations = inventory.operationLabels(op -> Boolean.TRUE.equals(op.definition().getDeprecated()));
        stats.operationsMissingDescription = inventory.operationLabels(op -> StringUtils.isBlank(op.definition().getDescription())
                && StringUtils.isBlank(op.definition().getSummary()));
        stats.consumesContentTypes = inventory.requestMediaTypes();
        stats.producesContentTypes = inventory.responseMediaTypes();
        stats.operationsTags = inventory.operationTags();
        stats.responseCodes = inventory.responseCodes();
        stats.deprecatedHeaders = inventory.deprecatedHeaders();
        stats.usedHttpMethods = inventory.methods();
    }

    private static void addOperationalDetails(StatsOperational.Result operational, Stats stats) {
        stats.rateLimitHeaders = operational.headers().rateLimit();
        stats.traceIdHeaders = operational.headers().tracing();
        stats.idempotencyHeaders = operational.headers().idempotency();
        stats.monitoringEndpoints = operational.monitoringPaths();
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    void displayJson(Stats stats) {
        logger.noFormat(JsonUtils.GSON.toJson(stats));
    }


    void displayText(Stats stats) {
        renderHeading(stats);
        renderScopeLine(stats, ConsoleUtils.dotSeparator());
        renderDiagnostics(stats.diagnostics);
        logger.noFormat("");
        renderOverview(stats);
        renderLegacyDetails(stats);
        renderComponents(stats);
    }

    private void renderHeading(Stats stats) {
        String sep = ConsoleUtils.dotSeparator();
        String contractName = consoleText(StatsSource.displayLocation(contract));
        String title = !skip.contains(Details.TITLE) && StringUtils.isNotBlank(stats.title) ? consoleText(stats.title) : contractName;
        String version = !skip.contains(Details.VERSION) && StringUtils.isNotBlank(stats.version)
                ? " " + AnsiUtils.dim(consoleText(stats.version)) : "";
        String specVer = !skip.contains(Details.OPENAPI_VERSION) && stats.sourceOpenApiVersion != null
                ? sep + AnsiUtils.dim("OpenAPI " + consoleText(stats.sourceOpenApiVersion)) : "";
        String suffix = contractName.isEmpty() || title.equals(contractName) ? "" : sep + AnsiUtils.dim(contractName);
        logger.noFormat("{}{}{}{}", AnsiUtils.bold(title), version, specVer, suffix);
    }

    private void renderDiagnostics(List<String> diagnostics) {
        if (!fullDetails() && verbosity() == 0) {
            if (!diagnostics.isEmpty()) {
                logger.noFormat("  {}", AnsiUtils.dim(ConsoleUtils.pluralize(diagnostics.size(), "diagnostic") + " (see -v)"));
            }
            return;
        }
        int limit = fullDetails() ? diagnostics.size() : Math.min(PREVIEW_ITEMS, diagnostics.size());
        diagnostics.stream().limit(limit).map(this::detailText)
                .forEach(issue -> logger.noFormat("  {}", AnsiUtils.dim(issue)));
        if (limit < diagnostics.size()) {
            logger.noFormat("  {}", AnsiUtils.dim(omittedItems(diagnostics.size() - limit) + " (see -vv)"));
        }
    }

    private void renderLegacyDetails(Stats stats) {
        logger.noFormat("");
        Arrays.stream(Details.values())
                .filter(this::showLegacyDetail)
                .forEach(details -> renderDetailRow(details, details.property.apply(stats)));
    }

    private boolean showLegacyDetail(Details detail) {
        if (detail.property == null || skip.contains(detail)) {
            return false;
        }
        boolean hasBreakdowns = !fullDetails() && verbosity() == 1 && !skip.contains(Details.INVENTORY);
        return !hasBreakdowns || (detail != Details.HTTP_METHODS && detail != Details.TAGS_OPERATIONS);
    }

    private void renderComponents(Stats stats) {
        logger.noFormat("");
        logger.noFormat(ConsoleStyleUtils.sectionTitle("Components"));
        renderComponentSection("requestBodies", stats.requestBodies);
        renderComponentSection("responses", stats.responses);
        renderComponentSection("parameters", stats.parameters);
        renderComponentSection("headers", stats.headers);
        renderComponentSection("schemas", stats.schemas);
        renderComponentSection("examples", stats.examples);
    }

    private void renderOverview(Stats stats) {
        for (Details detail : List.of(Details.INVENTORY, Details.ACCESS, Details.COMPLETENESS, Details.SCHEMAS,
                Details.PAGINATION, Details.OPERATIONAL)) {
            StatsSection section = stats.overview.get(detail.name().toLowerCase(Locale.ROOT));
            if (section != null && !skip.contains(detail)) {
                renderSection(detail, section);
            }
        }
    }

    private void renderSection(Details detail, StatsSection section) {
        var facts = section.summary().entrySet().stream()
                .filter(entry -> fullDetails() || !(entry.getValue() instanceof Number number) || number.longValue() != 0)
                .map(this::summaryFact).toList();
        if (!facts.isEmpty()) {
            renderSummary(detail.label, facts);
        }
        if (fullDetails()) {
            section.details().forEach(this::renderEvidence);
        } else if (verbosity() == 1) {
            renderBreakdowns(detail, section.details());
        }
    }

    private void renderBreakdowns(Details section, Map<String, ?> evidence) {
        switch (section) {
            case INVENTORY -> {
                if (!skip.contains(Details.HTTP_METHODS)) {
                    renderBreakdown("Methods", evidence.get("methods"), Integer.MAX_VALUE);
                }
                if (!skip.contains(Details.TAGS_OPERATIONS)) {
                    renderBreakdown("Top operation tags", evidence.get("operationsByTag"), PREVIEW_ITEMS);
                }
            }
            case ACCESS -> renderBreakdown("OAuth scopes", evidence.get("oauthScopesUsed"), PREVIEW_ITEMS);
            case SCHEMAS -> renderBreakdown("Most reused schemas", evidence.get("mostReusedSchemas"), PREVIEW_ITEMS);
            default -> { /* The other sections already show their aggregate counts. */ }
        }
    }

    private void renderBreakdown(String label, Object value, int limit) {
        if (!(value instanceof Map<?, ?> entries) || entries.isEmpty()) {
            return;
        }
        var rank = Comparator.<Map.Entry<?, ?>>comparingLong(entry ->
                entry.getValue() instanceof Number number ? number.longValue() : 0L)
                .reversed().thenComparing(entry -> String.valueOf(entry.getKey()));
        var facts = entries.entrySet().stream().sorted(rank).limit(limit)
                .map(StatsCommand::breakdownFact).collect(Collectors.toCollection(ArrayList::new));
        if (entries.size() > limit) {
            facts.add(omittedItems(entries.size() - limit));
        }
        renderSummary(label, facts);
    }

    private static String breakdownFact(Map.Entry<?, ?> entry) {
        String value = entry.getValue() instanceof Collection<?> items
                ? previewItems(items) : consoleText(String.valueOf(entry.getValue()));
        String amount = StringUtils.abbreviate(value, 48);
        String name = StringUtils.abbreviateMiddle(consoleText(String.valueOf(entry.getKey())), "…", 83 - amount.length());
        return name + " " + amount;
    }

    private int verbosity() {
        int count = 0;
        for (boolean value : verbose) {
            if (value) {
                count++;
            }
        }
        return count;
    }

    private boolean fullDetails() {
        return detailed || verbosity() >= 2;
    }

    private void renderSummary(String label, List<String> facts) {
        String heading = AnsiUtils.bold("%-24s".formatted(label));
        String separator = ConsoleUtils.dotSeparator();
        var line = new StringBuilder();
        for (String fact : facts) {
            if (!line.isEmpty() && ConsoleUtils.visibleLength(line + separator + fact) > SUMMARY_LINE_WIDTH) {
                logger.noFormat("  {}  {}", heading, line.toString());
                heading = " ".repeat(24);
                line.setLength(0);
            }
            line.append(line.isEmpty() ? "" : separator).append(fact);
        }
        logger.noFormat("  {}  {}", heading, line.toString());
    }

    private String summaryFact(Map.Entry<String, ?> entry) {
        String key = humanize(entry.getKey());
        if (entry.getValue() instanceof Number number) {
            return AnsiUtils.dim(key) + " " + styleFactValue(key, number);
        }
        return formatDetailValue(entry.getValue(), false);
    }

    private static String styleFactValue(String key, Number value) {
        boolean attention = value.longValue() > 0 && ATTENTION_FACT.matcher(key).find();
        return attention ? AnsiUtils.boldYellow(String.valueOf(value)) : AnsiUtils.bold(String.valueOf(value));
    }

    private void renderEvidence(String key, Object value) {
        if (value instanceof Map<?, ?> map && !map.isEmpty()) {
            logger.noFormat("    {}", AnsiUtils.dim(humanize(key)));
            map.forEach((name, evidence) -> logger.noFormat("      {}  {}", consoleText(String.valueOf(name)),
                    formatDetailValue(evidence, false)));
        } else if (!(value instanceof Map<?, ?>) && !(value instanceof Collection<?> col && col.isEmpty())) {
            logger.noFormat("    {}  {}", AnsiUtils.dim(humanize(key)), formatDetailValue(value, false));
        }
    }

    private static String humanize(String key) {
        return key.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
    }

    private void renderScopeLine(Stats stats, String sep) {
        boolean showPaths = !skip.contains(Details.PATHS);
        boolean showOps = !skip.contains(Details.OPERATIONS);
        if (showPaths && showOps) {
            logger.noFormat("{}{}{}", ConsoleStyleUtils.count(stats.pathSize, "path"), sep, ConsoleStyleUtils.count(stats.operationSize, "operation"));
        } else if (showPaths) {
            logger.noFormat(ConsoleStyleUtils.count(stats.pathSize, "path"));
        } else if (showOps) {
            logger.noFormat(ConsoleStyleUtils.count(stats.operationSize, "operation"));
        }
    }

    private void renderDetailRow(Details details, Object value) {
        if (!fullDetails() && value instanceof Collection<?> collection && collection.isEmpty()) {
            return;
        }
        String label = AnsiUtils.dim("%-22s".formatted(details.label));
        String formatted = switch (details) {
            case HTTP_METHODS -> styleItems(value, ConsoleStyleUtils::httpMethod);
            case RESPONSE_CODES -> styleItems(value, ConsoleStyleUtils::statusCode);
            default -> formatDetailValue(value, details.showCount);
        };
        logger.noFormat("  {}  {}", label, formatted);
    }

    private String styleItems(Object value, UnaryOperator<String> style) {
        if (!(value instanceof Collection<?> items) || items.isEmpty()) {
            return formatDetailValue(value, false);
        }
        int limit = fullDetails() ? items.size() : PREVIEW_ITEMS;
        String styled = items.stream().limit(limit)
                .map(item -> style.apply(consoleText(String.valueOf(item))))
                .collect(Collectors.joining(AnsiUtils.dim(", ")));
        return items.size() > limit ? styled + " " + AnsiUtils.dim(omittedItems(items.size() - limit)) : styled;
    }

    private String formatDetailValue(Object value, boolean showCount) {
        if (value instanceof Collection<?> col) {
            if (col.isEmpty()) {
                return AnsiUtils.dim(showCount ? "0" : "—");
            }
            String joined = fullDetails() ? displayValues(col.stream()) : previewItems(col);
            return showCount ? "%s  %s".formatted(AnsiUtils.bold(String.valueOf(col.size())), AnsiUtils.dim(joined)) : joined;
        }
        String text = detailText(value == null ? "" : String.valueOf(value));
        return text.isEmpty() || "Not set".equalsIgnoreCase(text) ? AnsiUtils.dim("—") : text;
    }

    private static String previewItems(Collection<?> items) {
        String preview = items.stream().limit(PREVIEW_ITEMS)
                .map(item -> StringUtils.abbreviate(consoleText(String.valueOf(item)), 30))
                .collect(Collectors.joining(", "));
        return items.size() > PREVIEW_ITEMS ? preview + " " + omittedItems(items.size() - PREVIEW_ITEMS) : preview;
    }

    private static String displayValues(Stream<?> items) {
        return items.map(String::valueOf).map(StatsCommand::consoleText).collect(Collectors.joining(", "));
    }

    private static String omittedItems(int count) {
        return "(+" + count + " more)";
    }

    private String detailText(String value) {
        String text = consoleText(value);
        return fullDetails() ? text : StringUtils.abbreviate(text, PREVIEW_TEXT_WIDTH);
    }

    private static String consoleText(String value) {
        return value == null ? "" : ConsoleUtils.stripAnsi(value).replaceAll("[\\p{Cntrl}]+", " ")
                .replaceAll("\\s+", " ").strip();
    }

    void renderComponentSection(String textToPrint, Set<String> componentsSection) {
        String label = AnsiUtils.dim("%-16s".formatted(textToPrint));
        String count = componentsSection.isEmpty()
                ? AnsiUtils.dim("0")
                : AnsiUtils.bold(String.valueOf(componentsSection.size()));
        if (fullDetails() && !componentsSection.isEmpty()) {
            String names = displayValues(componentsSection.stream());
            logger.noFormat("  {}  {}  {}", label, count, AnsiUtils.dim(names));
        } else {
            logger.noFormat("  {}  {}", label, count);
        }
    }

    /**
     * Entity to hold what data is extracted from OpenAPI spec.
     */
    @Builder
    @ToString
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    @AllArgsConstructor(access = AccessLevel.PACKAGE)
    public static class Stats {
        int pathSize;
        int operationSize;
        Set<String> examples;
        Set<String> servers;
        Set<String> requestBodies;
        Set<String> schemas;
        Set<String> responses;
        Set<String> securitySchemes;
        Set<String> parameters;
        Set<String> headers;
        String title;
        String version;
        String description;
        String openApiVersion;
        String sourceOpenApiVersion;
        @Builder.Default
        List<String> diagnostics = List.of();
        Set<String> apiVersions;
        Set<String> deprecatedOperations;
        Set<String> consumesContentTypes;
        Set<String> producesContentTypes;
        Set<String> rateLimitHeaders;
        Set<String> traceIdHeaders;
        Set<String> idempotencyHeaders;
        Set<String> authenticationHeaders;
        Set<String> tags;
        Set<String> responseCodes;
        Set<String> deprecatedHeaders;
        Set<String> extensions;
        Set<String> pathsMissingPagination;
        Set<String> monitoringEndpoints;
        Set<String> usedHttpMethods;
        List<String> unusedSchemes;
        Set<String> operationsMissingDescription;
        Set<String> operationsTags;
        String docsUrl;
        @Builder.Default
        Map<String, StatsSection> overview = Map.of();
    }
}
