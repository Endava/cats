package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import lombok.Builder;
import lombok.ToString;
import picocli.CommandLine;

import java.lang.reflect.Field;
import java.text.DecimalFormat;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Gets stats about an OpenAPI spec.
 */
@CommandLine.Command(
        name = "stats",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Prints statistics about an OpenAPI spec file",
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful program execution",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: contract could not be read or parsed"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Print stats for an OpenAPI contract:",
                "    cats stats -c openapi.yml",
                "", "  Print stats for an OpenAPI contract, but exclude description:",
                "    cats stats -c openapi.yml --skip DESCRIPTION"},
        versionProvider = VersionProvider.class)
@Unremovable
public class StatsCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();
    private int exitCode = CatsExitCode.OK;
    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output to console in JSON format")
    private boolean json;

    @CommandLine.Option(names = {"--detailed"},
            description = "Enumerate additional elements from the Components section")
    private boolean detailed;

    @CommandLine.Option(names = {"-c", "--contract"},
            description = "The OpenAPI contract/spec", required = true)
    private String contract;

    @CommandLine.Option(names = {"--skip"},
            description = "Details to skip printing on console. JSON output will still include them", split = ",")
    private List<Details> skip = Collections.emptyList();

    DecimalFormat df = new DecimalFormat("#.##");

    /**
     * Holds the type of details extracted from OpenAPI.
     */
    enum Details {
        TITLE("Title", "title", false),
        DESCRIPTION("Description", "description", false),
        VERSION("Version", "version", false),
        DOCS("Docs URL", "docsUrl", false),
        OPENAPI_VERSION("OpenAPI version", "openApiVersion", false),
        PATHS("Paths", "pathSize", false),
        OPERATIONS("Operations", "operationSize", false),
        DEPRECATED_OPERATIONS("Deprecated operations", "deprecatedOperations", true),
        DEPRECATED_HEADERS("Deprecated headers", "deprecatedHeaders", true),
        OPERATIONS_MISSING_DESCRIPTION("Missing descriptions", "operationsMissingDescription", true),
        SERVERS("Servers", "servers", false),
        SECURITY_SCHEMES("Security schemes", "securitySchemes", true),
        UNUSED_SCHEMES("Unused schemas", "unusedSchemes", true),
        TAGS("Global tags", "tags", true),
        TAGS_OPERATIONS("Operation tags", "operationsTags", true),
        VERSIONING("API versioning", "apiVersions", false),
        CONSUMES("Consumes", "consumesContentTypes", false),
        PRODUCES("Produces", "producesContentTypes", false),
        HTTP_METHODS("HTTP methods", "usedHttpMethods", false),
        RATE_LIMIT("Rate limit headers", "rateLimitHeaders", false),
        TRACING("Tracing headers", "traceIdHeaders", false),
        IDEMPOTENCY("Idempotency headers", "idempotencyHeaders", false),
        AUTHENTICATION("Auth headers", "authenticationHeaders", false),
        RESPONSE_CODES("Response codes", "responseCodes", false),
        EXTENSIONS("Global extensions", "extensions", false),
        PAGINATION("Missing pagination", "pathsMissingPagination", false),
        MONITORING("Monitoring endpoints", "monitoringEndpoints", false);

        private final String label;
        private final String property;
        private final boolean showCount;

        Details(String label, String property, boolean showCount) {
            this.label = label;
            this.property = property;
            this.showCount = showCount;
        }

    }

    @Override
    public void run() {
        try {
            OpenAPI openAPI = OpenApiUtils.readOpenApi(this.contract);
            String pathSize = String.valueOf(openAPI.getPaths().size());
            String operationsSize = String.valueOf(OpenApiUtils.getNumberOfOperations(openAPI));
            Set<String> servers = OpenApiUtils.getServers(openAPI);
            Set<String> requestBodies = OpenApiUtils.getRequestBodies(openAPI);
            Set<String> schemas = OpenApiUtils.getSchemas(openAPI);
            Set<String> responses = OpenApiUtils.getResponses(openAPI);
            Set<String> securitySchemes = OpenApiUtils.getSecuritySchemes(openAPI);
            Set<String> parameters = OpenApiUtils.getParameters(openAPI);
            Set<String> headers = OpenApiUtils.getHeaders(openAPI);
            Info info = OpenApiUtils.getInfo(openAPI);
            Set<String> apiVersions = OpenApiUtils.getApiVersions(openAPI);
            Set<String> deprecatedOperations = OpenApiUtils.getDeprecatedOperations(openAPI);
            Set<String> operationsMissingDescription = OpenApiUtils.getOperationsMissingDescription(openAPI);
            Set<String> consumesContentTypes = OpenApiUtils.getAllConsumesHeaders(openAPI);
            Set<String> producesContentTypes = OpenApiUtils.getAllProducesHeaders(openAPI);
            Set<String> rateLimitHeaders = OpenApiUtils.searchHeader(openAPI, "ratelimit");
            Set<String> traceIdHeaders = OpenApiUtils.searchHeader(openAPI, "traceid", "correlationid", "requestid", "sessionid");
            Set<String> idempotencyHeaders = OpenApiUtils.searchHeader(openAPI, "idempotency");
            Set<String> authenticationHeaders = OpenApiUtils.searchHeader(openAPI, "authorization", "authorisation", "token", "jwt", "apikey", "secret", "secretkey", "apisecret", "apitoken", "appkey", "appid");
            Set<String> tags = OpenApiUtils.getAllTags(openAPI);
            Set<String> operationsTags = OpenApiUtils.getOperationTags(openAPI);
            Set<String> responseCodes = OpenApiUtils.getAllResponseCodes(openAPI);
            Set<String> deprecatedHeaders = OpenApiUtils.getDeprecatedHeaders(openAPI);
            Set<String> examples = OpenApiUtils.getExamples(openAPI).keySet();
            Set<String> extensions = OpenApiUtils.getExtensions(openAPI);
            Set<String> pathsMissingPagination = OpenApiUtils.getPathsMissingPaginationSupport(openAPI);
            Set<String> possibleMonitoringEndpoints = OpenApiUtils.getMonitoringEndpoints(openAPI);
            Set<String> usedHttpMethods = OpenApiUtils.getUsedHttpMethods(openAPI);
            String docsUrl = OpenApiUtils.getDocumentationUrl(openAPI);
            List<String> unusedSchemas = CatsModelUtils.getUnusedSchemas(openAPI);

            Stats stats = new Stats.StatsBuilder().pathSize(pathSize).operationSize(operationsSize)
                    .servers(servers).requestBodies(requestBodies).schemas(schemas).responses(responses)
                    .securitySchemes(securitySchemes).parameters(parameters).headers(headers)
                    .title(info.getTitle()).description(info.getDescription()).version(info.getVersion())
                    .openApiVersion(openAPI.getSpecVersion().name()).apiVersions(apiVersions).deprecatedOperations(deprecatedOperations)
                    .operationsMissingDescription(operationsMissingDescription).consumesContentTypes(consumesContentTypes).producesContentTypes(producesContentTypes)
                    .rateLimitHeaders(rateLimitHeaders).traceIdHeaders(traceIdHeaders).tags(tags).operationsTags(operationsTags)
                    .responseCodes(responseCodes).deprecatedHeaders(deprecatedHeaders).examples(examples)
                    .docsUrl(docsUrl).extensions(extensions).pathsMissingPagination(pathsMissingPagination)
                    .monitoringEndpoints(possibleMonitoringEndpoints).usedHttpMethods(usedHttpMethods)
                    .authenticationHeaders(authenticationHeaders).idempotencyHeaders(idempotencyHeaders)
                    .unusedSchemes(unusedSchemas)
                    .build();

            if (json) {
                displayJson(stats);
            } else {
                displayText(stats);
            }
            exitCode = CatsExitCode.OK;
        } catch (Exception e) {
            logger.fatal("Something went wrong while running stats {}", e.toString());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        }
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    void displayJson(Stats stats) {
        logger.noFormat(JsonUtils.GSON.toJson(stats));
    }


    void displayText(Stats stats) {
        String sep = ConsoleUtils.dotSeparator();
        String contractName = contract == null ? "" : contract;
        String title = !skip.contains(Details.TITLE) && stats.title != null && !stats.title.isBlank() ? stats.title : contractName;
        String version = !skip.contains(Details.VERSION) && stats.version != null && !stats.version.isBlank()
                ? " " + AnsiUtils.dim(stats.version) : "";
        String specVer = !skip.contains(Details.OPENAPI_VERSION) && stats.openApiVersion != null
                ? sep + AnsiUtils.dim(stats.openApiVersion) : "";
        String contractSuffix = contractName.isEmpty() || title.equals(contractName) ? "" : sep + AnsiUtils.dim(contractName);
        logger.noFormat("{}{}{}{}", AnsiUtils.bold(title), version, specVer, contractSuffix);
        renderScopeLine(stats, sep);
        logger.noFormat("");

        Arrays.stream(Details.values())
                .filter(details -> !skip.contains(details))
                .filter(details -> details != Details.TITLE && details != Details.VERSION
                        && details != Details.OPENAPI_VERSION && details != Details.PATHS && details != Details.OPERATIONS)
                .forEach(details -> renderDetailRow(details, getField(stats, details.property)));

        logger.noFormat("");
        logger.noFormat(AnsiUtils.bold("Components"));
        this.renderComponentSection("requestBodies", stats.requestBodies);
        this.renderComponentSection("responses", stats.responses);
        this.renderComponentSection("parameters", stats.parameters);
        this.renderComponentSection("headers", stats.headers);
        this.renderComponentSection("schemas", stats.schemas);
        this.renderComponentSection("examples", stats.examples);
    }

    private void renderScopeLine(Stats stats, String sep) {
        boolean showPaths = !skip.contains(Details.PATHS);
        boolean showOps = !skip.contains(Details.OPERATIONS);
        long pathCount = parseLongOrZero(stats.pathSize);
        long opCount = parseLongOrZero(stats.operationSize);
        if (showPaths && showOps) {
            logger.noFormat("{}{}{}", ConsoleUtils.pluralize(pathCount, "path"), sep, ConsoleUtils.pluralize(opCount, "operation"));
        } else if (showPaths) {
            logger.noFormat(ConsoleUtils.pluralize(pathCount, "path"));
        } else if (showOps) {
            logger.noFormat(ConsoleUtils.pluralize(opCount, "operation"));
        }
    }

    private static long parseLongOrZero(String value) {
        if (value == null || value.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException _) {
            return 0L;
        }
    }

    private void renderDetailRow(Details details, Object value) {
        String label = AnsiUtils.dim("%-22s".formatted(details.label));
        String formatted = formatDetailValue(value, details.showCount);
        logger.noFormat("  {}  {}", label, formatted);
    }

    private static String formatDetailValue(Object value, boolean showCount) {
        if (value instanceof Collection<?> col) {
            if (col.isEmpty()) {
                return AnsiUtils.dim(showCount ? "0" : "—");
            }
            String joined = col.stream().map(String::valueOf).collect(Collectors.joining(", "));
            return showCount ? "%s  %s".formatted(AnsiUtils.bold(String.valueOf(col.size())), AnsiUtils.dim(joined)) : joined;
        }
        String text = value == null ? "" : String.valueOf(value).replaceAll("\\s+", " ").strip();
        return text.isEmpty() || "Not set".equalsIgnoreCase(text) ? AnsiUtils.dim("—") : text;
    }

    private Object getField(Object obj, String fieldName) {
        try {
            Class<?> objClass = obj.getClass();
            Field field = objClass.getDeclaredField(fieldName);
            return field.get(obj);

        } catch (NoSuchFieldException | IllegalAccessException _) {
            logger.fatal("Field not available {}", fieldName);
        }
        return "";
    }

    void renderComponentSection(String textToPrint, Set<String> componentsSection) {
        String label = AnsiUtils.dim("%-16s".formatted(textToPrint));
        String count = componentsSection.isEmpty()
                ? AnsiUtils.dim("0")
                : String.valueOf(componentsSection.size());
        if (detailed && !componentsSection.isEmpty()) {
            String names = String.join(", ", componentsSection);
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
    public static class Stats {
        String pathSize;
        String operationSize;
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
    }
}
