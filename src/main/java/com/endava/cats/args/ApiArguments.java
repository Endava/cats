package com.endava.cats.args;

import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiServerExtractor;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.Strings;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import picocli.CommandLine;

import java.io.File;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Holds all arguments related to API details.
 */
@Getter
@Singleton
public class ApiArguments {
    private static final Pattern SERVER_BASE_TEMPLATE = Pattern.compile("\\{[^{}]+}(?:[/#?][^{}]*)?");

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    @CommandLine.Option(names = {"--maxRequestsPerMinute"},
            description = "Maximum number of requests per minute; this is useful when APIs have rate limiting implemented. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "10000")
    private int maxRequestsPerMinute = 10000;

    @Setter
    @CommandLine.Option(names = {"--maxRateLimitRetries"},
            description = "Maximum number of retries when a request is throttled with 429 (or 503 with Retry-After). Use 0 to disable rate-limit retries. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "3")
    private int maxRateLimitRetries = 3;

    @Setter
    @CommandLine.Option(names = {"--maxRetryAfterInSec"},
            description = "Maximum time in seconds to wait when honouring a Retry-After header or rate-limit backoff on 429/503 responses. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "30")
    private int maxRetryAfterInSec = 30;

    @CommandLine.Option(names = {"--connectionTimeout"},
            description = "Time period in seconds within which CATS should establish a connection with the server. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "10")
    private int connectionTimeout = 10;

    @CommandLine.Option(names = {"--writeTimeout"},
            description = "Maximum time of inactivity in seconds between two data packets when sending the request to the server. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "10")
    private int writeTimeout = 10;

    @CommandLine.Option(names = {"--readTimeout"},
            description = "Maximum time of inactivity in seconds between two data packets when waiting for the server's response. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "10")
    private int readTimeout = 10;

    @Setter
    @CommandLine.Option(names = {"--callTimeout"},
            description = "Maximum total time in seconds for an HTTP call. Use 0 to disable. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "20")
    private int callTimeout = 20;

    @Setter
    @CommandLine.Option(names = {"--maxResponseBytes"},
            description = "Maximum number of decompressed response-body bytes to capture. Use 0 to disable. Default: @|bold,underline ${DEFAULT-VALUE}|@",
            defaultValue = "10485760")
    private long maxResponseBytes = 10485760;

    public static final int DEFAULT_MAX_REDIRECTS = 10;

    @Setter
    @CommandLine.Option(names = {"--followRedirects"}, negatable = true, fallbackValue = "true",
            description = "Follow same-origin HTTP redirects (301, 302, 303, 307, 308) up to --maxRedirects hops. Cross-host redirects and HTTPS-to-HTTP downgrades are never followed. Default: @|bold,underline false|@")
    private Boolean followRedirects;

    @Setter
    @CommandLine.Option(names = {"--maxRedirects"},
            description = "Maximum number of same-origin HTTP redirects to follow per request. Setting a positive value enables redirect following unless --no-followRedirects is supplied; 0 disables redirects. Default: @|bold,underline 0|@ (or @|bold,underline 10|@ when --followRedirects is set)")
    private Integer maxRedirects;

    @CommandLine.Option(names = {"--userAgent"},
            description = "The user agent to be set in the User-Agent HTTP header. Default: @|bold,underline cats/${app.version}|@")
    private String userAgent;

    @Setter
    @CommandLine.Option(names = {"-c", "--contract"},
            description = "The OpenAPI contract/spec")
    private String contract;

    @Setter
    @CommandLine.Option(names = {"-s", "--server"},
            description = "Base URL of the service")
    private String server;

    @Setter
    @CommandLine.Option(names = {"--overlay"},
            split = ",",
            description = "OpenAPI Overlay 1.0/1.1 YAML/JSON file(s) applied to the contract in supplied order. Repeatable or comma-separated.")
    private List<File> overlays;

    @Setter
    @CommandLine.Option(names = {"--strictOverlay"},
            description = "Fail with exit code 2 if any OpenAPI Overlay action target matches zero nodes. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean strictOverlay;

    @ConfigProperty(name = "quarkus.application.version", defaultValue = "1.0.0")
    String appVersion;

    public List<File> getOverlays() {
        return Optional.ofNullable(overlays).orElse(Collections.emptyList());
    }

    /**
     * Verifies if the supplied OpenAPI spec is from a local location or an http one.
     *
     * @return true if the contract is from an http location, false otherwise
     */
    public boolean isRemoteContract() {
        return contract != null && contract.startsWith("http");
    }

    /**
     * Validates the required {@code --contract} and {@code --server} arguments are present.
     *
     * @param spec the PicoCli command spec
     */
    public void validateRequired(CommandLine.Model.CommandSpec spec) {
        if (this.contract == null) {
            throw new CommandLine.ParameterException(spec.commandLine(), "Missing required option --contract=<contract>");
        }
        validateResponseLimits(spec);
    }

    public void validateResponseLimits(CommandLine.Model.CommandSpec spec) {
        if (callTimeout < 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--callTimeout must be 0 or greater");
        }
        if (maxResponseBytes < 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--maxResponseBytes must be 0 or greater");
        }
        if (maxRateLimitRetries < 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--maxRateLimitRetries must be 0 or greater");
        }
        if (maxRetryAfterInSec < 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--maxRetryAfterInSec must be 0 or greater");
        }
        if (maxRedirects != null && maxRedirects < 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--maxRedirects must be 0 or greater");
        }
    }

    /**
     * Computes the effective maximum number of same-origin redirects to follow per request.
     *
     * @return {@code 0} when redirects are disabled; otherwise the positive hop limit
     */
    public int getEffectiveMaxRedirects() {
        if (followRedirects != null) {
            if (!followRedirects) {
                return 0;
            }
            return maxRedirects != null ? Math.max(0, maxRedirects) : DEFAULT_MAX_REDIRECTS;
        }
        return maxRedirects != null ? Math.max(0, maxRedirects) : 0;
    }

    /**
     * Checks whether same-origin redirect following is currently active.
     *
     * @return {@code true} when {@link #getEffectiveMaxRedirects()} is greater than zero
     */
    public boolean isFollowRedirectsEnabled() {
        return getEffectiveMaxRedirects() > 0;
    }

    /**
     * Validates the required {@code --server} argument is present and valid.
     * The contract supplies a default server when the input is absent. An explicit URL may inherit a concrete
     * contract base path or supply the base of a template such as {@code {apiRoot}/v2}.
     * An explicit URL takes precedence when the contract still has unresolved server variables.
     *
     * @param spec    the PicoCli command spec
     * @param openAPI the OpenAPI spec, if provided
     */
    public void validateValidServer(CommandLine.Model.CommandSpec spec, OpenAPI openAPI) {
        String serverFromInput = this.server;

        this.server = extractFromOpenApi(openAPI, serverFromInput);

        if (this.server != null && serverFromInput != null && !this.server.equals(serverFromInput)) {
            if (!Strings.CI.startsWith(this.server, "http")) {
                String baseServer = this.server.startsWith("/") && serverFromInput.endsWith("/")
                        ? serverFromInput.substring(0, serverFromInput.length() - 1)
                        : serverFromInput;
                this.server = baseServer + this.server;
            }
            if (!CatsUtil.isValidURL(this.server) && CatsUtil.isValidURL(serverFromInput)) {
                this.server = serverFromInput;
            }
        }

        this.validateURL(spec);

        if (this.server.endsWith("/")) {
            this.server = this.server.substring(0, this.server.length() - 1);
        }
        log.debug("Final server URL: {}", this.server);
    }

    private String extractFromOpenApi(OpenAPI openAPI, String serverFromInput) {
        if (openAPI != null) {
            List<String> servers = OpenApiServerExtractor.getServerUrls(openAPI);
            log.debug("Servers from OpenAPI: {}", servers);

            if (serverFromInput == null) {
                // No CLI server provided, use OpenAPI server
                return servers.stream().findFirst()
                        .map(s -> s.startsWith("//") ? "http:" + s : s)
                        .orElse(null);
            } else {
                // CLI server provided, check if OpenAPI server has placeholders or relative paths
                return servers.stream().findFirst()
                        .map(openApiServer -> resolveOpenApiServerWithInput(openApiServer, serverFromInput))
                        .orElse(serverFromInput);
            }
        }
        return serverFromInput;
    }

    /**
     * Resolves the effective server URL when both an OpenAPI {@code servers} entry and a CLI {@code --server} are present.
     * <p>
     * Swagger 2.0 specs with {@code host} and {@code basePath} but no {@code schemes} are converted by SwaggerParser
     * into protocol-relative URLs ({@code //host/basePath}). Stripping the {@code //host} authority leaves only the
     * relative {@code basePath} (if any) to be appended to the CLI {@code --server}, while concrete {@code http(s)://}
     * OpenAPI servers always yield to the explicit CLI {@code --server}.
     */
    private String resolveOpenApiServerWithInput(String openApiServer, String serverFromInput) {
        if (openApiServer.contains("{")) {
            return resolveServerTemplate(openApiServer, serverFromInput);
        }
        if (openApiServer.startsWith("//")) {
            return openApiServer.replaceFirst("^//[^/]+", "");
        }
        if (!Strings.CI.startsWith(openApiServer, "http")) {
            return openApiServer;
        }
        if (extractNonRootPath(serverFromInput).isEmpty()) {
            String openApiBasePath = extractNonRootPath(openApiServer);
            if (!openApiBasePath.isEmpty()) {
                return openApiBasePath;
            }
        }
        return serverFromInput;
    }

    private static String resolveServerTemplate(String template, String serverFromInput) {
        if (CatsUtil.isValidURL(serverFromInput) && !SERVER_BASE_TEMPLATE.matcher(template).matches()) {
            return serverFromInput;
        }
        return template.replaceAll("\\{[^}]*+}", Matcher.quoteReplacement(serverFromInput));
    }

    private static String extractNonRootPath(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            String path = URI.create(url.trim()).getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) {
                return "";
            }
            return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        } catch (IllegalArgumentException _) {
            return "";
        }
    }

    private void validateURL(CommandLine.Model.CommandSpec spec) {
        if (this.server == null) {
            throw new CommandLine.ParameterException(spec.commandLine(),
                    "Missing required option --server=<server>");
        }

        if (!CatsUtil.isValidURL(this.server)) {
            throw new CommandLine.ParameterException(spec.commandLine(),
                    "You must provide a valid <server> URL which must start with http or https");
        }
    }

    /**
     * Returns the full user agent, appending the testId and the fuzzer name.
     *
     * @param testId the id of the test case being run
     * @param fuzzer the name of the fuzzer being run
     * @return a full name for the user agent containing both version data and testId and fuzzer name
     */
    public String getUserAgent(int testId, String fuzzer) {
        if (userAgent == null) {
            userAgent = "cats/" + appVersion;
        }
        return this.userAgent + " (Test " + testId + " - " + fuzzer + ")";
    }
}
