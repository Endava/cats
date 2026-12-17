package com.endava.cats.args;

import com.endava.cats.dsl.api.Parser;
import com.endava.cats.exception.CatsException;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.Getter;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;

/**
 * Holds all args related to Authentication details.
 */
@Singleton
@Getter
public class AuthArguments {
    @Inject
    FilterArguments filterArguments;

    @CommandLine.Option(names = {"--sslKeystore"},
            description = "Location of the JKS keystore holding the client certificate and private key for mutual TLS")
    private String sslKeystore;

    @CommandLine.Option(names = {"--sslKeystorePwd"},
            description = "The password of the sslKeystore")
    private String sslKeystorePwd;

    @CommandLine.Option(names = {"--sslKeyPwd"},
            description = "The password of the private key from the sslKeystore")
    private String sslKeyPwd;

    @CommandLine.Option(names = {"--insecure"},
            description = "Disable TLS certificate and hostname verification. Use only for trusted test environments")
    private boolean insecure;

    @CommandLine.Option(names = {"--envFile"},
            description = "Load fallback environment variables from a dotenv file instead of the auto-detected ./.env")
    private File envFile;

    @CommandLine.Option(names = {"--noEnvFile"},
            description = "Disable automatic loading of ./.env")
    private boolean noEnvFile;

    private Path loadedEnvFile;
    private Map<String, String> envFileVariables = Map.of();

    @CommandLine.Option(names = {"--basicAuth"},
            description = "A username:password pair, when using basic auth")
    private String basicAuth;

    @CommandLine.Option(names = {"--proxyHost"},
            description = "The proxy server's host name")
    private String proxyHost;

    @CommandLine.Option(names = {"--proxyPort"},
            description = "The proxy server's port number")
    private int proxyPort;

    @CommandLine.Option(names = {"--noProxy"},
            description = "Disable all proxy usage, ignoring HTTP_PROXY/HTTPS_PROXY/ALL_PROXY environment variables, JVM proxy properties, and --proxyHost/--proxyPort. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean noProxy;

    @CommandLine.Option(names = {"--authRefreshScript", "--ars"},
            description = "Script to get executed after --authRefreshInterval in order to get new auth credentials. " +
                    "The script will replace any headers that have @|bold,underline auth_script|@ as value. " +
                    "If a --authRefreshInterval is not supplied, but a script is, the script " +
                    "will be used to get the initial auth credentials.")
    private String authRefreshScript = "";

    @CommandLine.Option(names = {"--authRefreshInterval", "--ari"},
            description = "Amount of time in seconds after which to get new auth credentials")
    private int authRefreshInterval;

    @CommandLine.Option(names = {"--wfcAuth"},
            description = "A Web Fuzzing Commons authentication YAML/JSON file. CATS will resolve the selected auth entry and apply its headers, cookies or query params to requests.")
    private File wfcAuthFile;

    @CommandLine.Option(names = {"--wfcAuthName"},
            description = "The name of the authentication entry to use from the Web Fuzzing Commons auth file. If omitted, CATS starts with the first entry and switches to subsequent entries on HTTP 401/403.")
    private String wfcAuthName;

    @CommandLine.Option(names = {"--wfcAuthUsers"},
            description = "Comma-separated WFC auth entry names to activate concurrently (first is primary for fuzzing; remaining entries are secondaries for access-policy oracles), or 'all' for every entry in the WFC auth file. Cannot be combined with --wfcAuthName.",
            split = ",")
    private List<String> wfcAuthUsers = List.of();


    /**
     * Checks if explicit proxy details were supplied via the {@code --proxyHost}/{@code --proxyPort} arguments
     * and proxy usage has not been disabled via {@code --noProxy}.
     *
     * @return true if explicit proxy arguments are active, false otherwise
     */
    public boolean isProxySupplied() {
        return !noProxy && StringUtils.isNotBlank(proxyHost) && proxyPort > 0;
    }

    /**
     * Checks if basic auth details were supplied via the {@code --basicAuth} argument.
     *
     * @return true if basic auth details were supplied, false otherwise
     */
    public boolean isBasicAuthSupplied() {
        return basicAuth != null;
    }

    /**
     * Checks if a Web Fuzzing Commons auth file was supplied.
     *
     * @return true if WFC auth should be loaded, false otherwise
     */
    public boolean isWfcAuthSupplied() {
        return wfcAuthFile != null;
    }

    /**
     * Checks if multi-identity WFC auth entries were requested via {@code --wfcAuthUsers}.
     *
     * @return true when {@code --wfcAuthUsers} was supplied
     */
    public boolean isWfcAuthUsersSupplied() {
        return wfcAuthUsers != null && !wfcAuthUsers.isEmpty();
    }

    /**
     * Returns trimmed, non-blank entry names supplied via {@code --wfcAuthUsers}, preserving order.
     *
     * @return normalized entry names
     */
    public List<String> getNormalizedWfcAuthUsers() {
        if (wfcAuthUsers == null || wfcAuthUsers.isEmpty()) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        wfcAuthUsers.stream()
                .filter(StringUtils::isNotBlank)
                .map(String::trim)
                .forEach(normalized::add);
        return List.copyOf(normalized);
    }

    /**
     * Checks whether {@code --wfcAuthUsers all} was supplied.
     *
     * @return true when all WFC entries should be activated concurrently
     */
    public boolean isWfcAuthUsersAll() {
        List<String> users = getNormalizedWfcAuthUsers();
        return users.size() == 1 && "all".equalsIgnoreCase(users.getFirst());
    }

    /**
     * Validates WFC multi-identity CLI option combinations, throwing a Picocli usage error (exit code 2) on conflict.
     *
     * @param spec command spec used to construct usage errors
     */
    public void validateWfcAuth(CommandLine.Model.CommandSpec spec) {
        if (!isWfcAuthUsersSupplied()) {
            return;
        }
        if (StringUtils.isNotBlank(wfcAuthName)) {
            throw parameterError(spec, "--wfcAuthName and --wfcAuthUsers cannot be used together");
        }
        if (!isWfcAuthSupplied()) {
            throw parameterError(spec, "--wfcAuthUsers requires --wfcAuth");
        }
        List<String> users = getNormalizedWfcAuthUsers();
        if (users.isEmpty()) {
            throw parameterError(spec, "--wfcAuthUsers must specify at least one auth entry name or 'all'");
        }
        if (users.size() > 1 && users.stream().anyMatch("all"::equalsIgnoreCase)) {
            throw parameterError(spec, "--wfcAuthUsers 'all' cannot be combined with explicit entry names");
        }
    }

    private static CommandLine.ParameterException parameterError(CommandLine.Model.CommandSpec spec, String message) {
        CommandLine commandLine = spec != null ? spec.commandLine() : new CommandLine(new AuthArguments());
        return new CommandLine.ParameterException(commandLine, message);
    }

    /**
     * Checks if SSL keystore was supplied via the {@code --sslKeystore} argument.
     *
     * @return true if a SSL keystore was supplied, false otherwise
     */
    public boolean isMutualTls() {
        return sslKeystore != null;
    }

    /**
     * Returns the explicit Proxy if set (and not disabled via {@code --noProxy}), or {@link Proxy#NO_PROXY} otherwise.
     *
     * @return the Proxy settings supplied through args
     */
    public Proxy getProxy() {
        Proxy proxy = Proxy.NO_PROXY;
        if (isProxySupplied()) {
            proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxyHost, proxyPort));
        }
        return proxy;
    }

    /**
     * Returns a human-readable summary of the active proxy configuration without exposing credentials.
     *
     * @return proxy configuration description
     */
    public String getProxyDescription() {
        if (noProxy) {
            return "DIRECT (--noProxy)";
        }
        if (isProxySupplied()) {
            return getProxy().toString();
        }
        return "system/environment (HTTP_PROXY/HTTPS_PROXY/NO_PROXY + JVM ProxySelector)";
    }

    /**
     * Creates a basic auth header based on the supplied --basicAuth argument.
     *
     * @return base64 encoded basic auth header
     */
    public String getBasicAuthHeader() {
        byte[] encodedAuth = Base64.getEncoder().encode(this.basicAuth.getBytes(StandardCharsets.UTF_8));
        return "Basic " + new String(encodedAuth, StandardCharsets.UTF_8);
    }

    /**
     * Creates a Map with the following elements "auth_script"=--authRefreshScript argument
     * and "auth_refresh"=--authRefreshInterval.
     *
     * @return a Map with auth refresh details
     */
    public Map<String, String> getAuthScriptAsMap() {
        return Map.of("auth_script", this.getAuthRefreshScript(), "auth_refresh", String.valueOf(getAuthRefreshInterval()));
    }

    public Map<String, String> getDynamicVariablesContext() {
        Map<String, String> context = new LinkedHashMap<>(getEnvironmentVariables());
        context.putAll(getAuthScriptAsMap());
        context.put(Parser.DRY_RUN, String.valueOf(filterArguments.isDryRun()));
        return Map.copyOf(context);
    }

    public Map<String, String> getEnvironmentVariables() {
        Path currentFile = selectedEnvironmentFile().orElse(null);
        if (currentFile == null) {
            loadedEnvFile = null;
            envFileVariables = Map.of();
            return envFileVariables;
        }
        if (currentFile.equals(loadedEnvFile)) {
            return envFileVariables;
        }
        try {
            Map<String, String> variables = new LinkedHashMap<>();
            for (String sourceLine : Files.readAllLines(currentFile, StandardCharsets.UTF_8)) {
                String line = sourceLine.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("export ")) {
                    line = line.substring("export ".length()).strip();
                }
                int separator = line.indexOf('=');
                if (separator <= 0) {
                    throw new CatsException("Invalid dotenv entry in " + currentFile + ": " + sourceLine);
                }
                String name = line.substring(0, separator).strip();
                String value = stripQuotes(line.substring(separator + 1).strip());
                variables.put(name, value);
            }
            loadedEnvFile = currentFile;
            envFileVariables = Map.copyOf(variables);
            return envFileVariables;
        } catch (IOException e) {
            throw new CatsException("Unable to read --envFile " + currentFile, e);
        }
    }

    public String getEnvironmentFileStatus() {
        Optional<Path> selected = selectedEnvironmentFile();
        if (noEnvFile) {
            return "disabled";
        }
        return selected.map(path -> path + (envFile == null ? " (auto-detected)" : "")).orElse("none");
    }

    Optional<Path> selectedEnvironmentFile() {
        if (noEnvFile && envFile != null) {
            throw new CatsException("--envFile and --noEnvFile cannot be used together");
        }
        if (noEnvFile) {
            return Optional.empty();
        }
        if (envFile != null) {
            return Optional.of(envFile.toPath().toAbsolutePath().normalize());
        }
        Path defaultFile = defaultEnvironmentFile();
        return Files.isRegularFile(defaultFile) ? Optional.of(defaultFile) : Optional.empty();
    }

    Path defaultEnvironmentFile() {
        return Path.of(".env").toAbsolutePath().normalize();
    }

    private String stripQuotes(String value) {
        if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}
