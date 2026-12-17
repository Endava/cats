package com.endava.cats.io;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import okhttp3.Authenticator;
import okhttp3.Credentials;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * {@link ProxySelector} that honors standard {@code HTTP_PROXY}, {@code HTTPS_PROXY}, {@code ALL_PROXY},
 * and {@code NO_PROXY} environment variables (including lowercase variants) before falling back to
 * the JVM's default {@link ProxySelector}.
 */
public final class EnvironmentProxySelector extends ProxySelector {
    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(EnvironmentProxySelector.class);
    private static final List<Proxy> DIRECT = List.of(Proxy.NO_PROXY);
    private static final int DEFAULT_HTTP_PORT = 80;
    private static final int DEFAULT_HTTPS_PORT = 443;
    private static final int DEFAULT_SOCKS_PORT = 1080;
    private static final int MAX_PORT = 65535;

    private final Function<String, String> envLookup;
    private final Supplier<ProxySelector> fallbackSupplier;
    private final Set<String> warnedInvalidProxyUrls = ConcurrentHashMap.newKeySet();

    EnvironmentProxySelector(Function<String, String> envLookup, Supplier<ProxySelector> fallbackSupplier) {
        this.envLookup = envLookup;
        this.fallbackSupplier = fallbackSupplier;
    }

    /**
     * Creates a selector reading process environment variables and delegating to {@link ProxySelector#getDefault()}.
     *
     * @return configured environment-aware proxy selector
     */
    public static EnvironmentProxySelector create() {
        return new EnvironmentProxySelector(System::getenv, ProxySelector::getDefault);
    }

    @Override
    public List<Proxy> select(URI uri) {
        if (uri == null || StringUtils.isBlank(uri.getHost())) {
            return DIRECT;
        }
        if (isBypassedByNoProxy(uri)) {
            return DIRECT;
        }
        Optional<String> rawProxy = resolveProxyUrlForScheme(uri.getScheme());
        if (rawProxy.isPresent()) {
            return parseProxy(rawProxy.get())
                    .map(parsed -> List.of(parsed.proxy()))
                    .orElse(DIRECT);
        }
        return selectFromFallback(uri);
    }

    @Override
    public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
        ProxySelector fallback = fallbackSupplier.get();
        if (fallback != null && fallback != this) {
            fallback.connectFailed(uri, sa, ioe);
        }
    }

    /**
     * Returns an OkHttp proxy authenticator that supplies credentials embedded in matching
     * {@code HTTP_PROXY} / {@code HTTPS_PROXY} / {@code ALL_PROXY} URLs when challenged with HTTP 407.
     *
     * @return OkHttp {@link Authenticator} for proxy authentication
     */
    public Authenticator proxyAuthenticator() {
        return (_, response) -> {
            if (response.request().header("Proxy-Authorization") != null) {
                return null;
            }
            return resolveProxyCredentials(response.request().url().uri())
                    .map(creds -> response.request().newBuilder()
                            .header("Proxy-Authorization", Credentials.basic(creds.username(), creds.password(), StandardCharsets.UTF_8))
                            .build())
                    .orElse(null);
        };
    }

    Optional<ProxyCredentials> resolveProxyCredentials(URI uri) {
        if (uri == null || StringUtils.isBlank(uri.getHost()) || isBypassedByNoProxy(uri)) {
            return Optional.empty();
        }
        return resolveProxyUrlForScheme(uri.getScheme())
                .flatMap(this::parseProxy)
                .flatMap(ParsedProxy::credentials);
    }

    private List<Proxy> selectFromFallback(URI uri) {
        ProxySelector fallback = fallbackSupplier.get();
        if (fallback == null || fallback == this) {
            return DIRECT;
        }
        List<Proxy> selected = fallback.select(uri);
        return (selected == null || selected.isEmpty()) ? DIRECT : selected;
    }

    private Optional<String> resolveProxyUrlForScheme(String scheme) {
        String normalized = scheme == null ? "" : scheme.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "http", "ws" -> firstNonBlank("http_proxy", "HTTP_PROXY", "all_proxy", "ALL_PROXY");
            case "https", "wss" -> firstNonBlank("https_proxy", "HTTPS_PROXY", "all_proxy", "ALL_PROXY");
            default -> firstNonBlank("all_proxy", "ALL_PROXY");
        };
    }

    private Optional<String> firstNonBlank(String... variableNames) {
        for (String name : variableNames) {
            String value = envLookup.apply(name);
            if (StringUtils.isNotBlank(value)) {
                return Optional.of(value.trim());
            }
        }
        return Optional.empty();
    }

    private boolean isBypassedByNoProxy(URI uri) {
        Optional<String> noProxy = firstNonBlank("no_proxy", "NO_PROXY");
        if (noProxy.isEmpty()) {
            return false;
        }
        String targetHost = normalizeHost(uri.getHost());
        int targetPort = effectivePort(uri.getScheme(), uri.getPort());
        for (String rawRule : noProxy.get().split(",")) {
            String rule = rawRule.trim();
            if (!rule.isEmpty() && matchesNoProxyRule(targetHost, targetPort, rule)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesNoProxyRule(String targetHost, int targetPort, String rule) {
        if ("*".equals(rule)) {
            return true;
        }
        HostPort ruleHostPort = splitRuleHostPort(rule);
        if (ruleHostPort.port() != -1 && ruleHostPort.port() != targetPort) {
            return false;
        }
        String ruleHost = ruleHostPort.host();
        if (ruleHost.contains("/")) {
            return matchesCidr(targetHost, ruleHost);
        }
        String normalizedRule = stripWildcardPrefix(normalizeHost(ruleHost));
        if (normalizedRule.isEmpty()) {
            return false;
        }
        return targetHost.equals(normalizedRule) || targetHost.endsWith("." + normalizedRule);
    }

    private static HostPort splitRuleHostPort(String rule) {
        if (rule.startsWith("[")) {
            int closing = rule.indexOf(']');
            if (closing > 0) {
                String host = rule.substring(1, closing);
                int port = parseOptionalPort(rule.substring(closing + 1));
                return new HostPort(host, port);
            }
        }
        int firstColon = rule.indexOf(':');
        if (firstColon > 0 && firstColon == rule.lastIndexOf(':')) {
            int port = parseOptionalPort(rule.substring(firstColon));
            if (port != -1) {
                return new HostPort(rule.substring(0, firstColon), port);
            }
        }
        return new HostPort(rule, -1);
    }

    private static int parseOptionalPort(String portSuffix) {
        if (!portSuffix.startsWith(":") || portSuffix.length() == 1) {
            return -1;
        }
        try {
            int port = Integer.parseInt(portSuffix.substring(1));
            return (port > 0 && port <= MAX_PORT) ? port : -1;
        } catch (NumberFormatException _) {
            return -1;
        }
    }

    private static String stripWildcardPrefix(String ruleHost) {
        if (ruleHost.startsWith("*.")) {
            return ruleHost.substring(2);
        }
        if (ruleHost.startsWith(".")) {
            return ruleHost.substring(1);
        }
        return ruleHost;
    }

    private static String normalizeHost(String host) {
        String trimmed = host.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        while (trimmed.endsWith(".")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static boolean matchesCidr(String targetHost, String cidrRule) {
        int slash = cidrRule.indexOf('/');
        String networkPart = normalizeHost(cidrRule.substring(0, slash));
        try {
            int prefixLength = Integer.parseInt(cidrRule.substring(slash + 1));
            byte[] targetBytes = InetAddress.ofLiteral(targetHost).getAddress();
            byte[] networkBytes = InetAddress.ofLiteral(networkPart).getAddress();
            return targetBytes.length == networkBytes.length
                    && prefixLength >= 0
                    && prefixLength <= targetBytes.length * 8
                    && prefixMatches(targetBytes, networkBytes, prefixLength);
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static boolean prefixMatches(byte[] target, byte[] network, int prefixLength) {
        int fullBytes = prefixLength / 8;
        int remainingBits = prefixLength % 8;
        for (int i = 0; i < fullBytes; i++) {
            if (target[i] != network[i]) {
                return false;
            }
        }
        if (remainingBits == 0) {
            return true;
        }
        int mask = (-1 << (8 - remainingBits)) & 0xFF;
        return (target[fullBytes] & mask) == (network[fullBytes] & mask);
    }

    private Optional<ParsedProxy> parseProxy(String rawProxyUrl) {
        String candidate = rawProxyUrl.contains("://") ? rawProxyUrl : "http://" + rawProxyUrl;
        try {
            URI proxyUri = URI.create(candidate);
            String scheme = proxyUri.getScheme() == null ? "http" : proxyUri.getScheme().toLowerCase(Locale.ROOT);
            Optional<Proxy.Type> proxyType = resolveProxyType(scheme);
            String host = proxyUri.getHost();
            int port = effectivePort(scheme, proxyUri.getPort());
            if (proxyType.isEmpty() || StringUtils.isBlank(host) || port <= 0 || port > MAX_PORT) {
                warnInvalidProxyOnce("Ignoring invalid proxy URL '{}'", rawProxyUrl);
                return Optional.empty();
            }
            Proxy proxy = new Proxy(proxyType.get(), InetSocketAddress.createUnresolved(normalizeHost(host), port));
            return Optional.of(new ParsedProxy(proxy, extractCredentials(proxyUri.getRawUserInfo())));
        } catch (IllegalArgumentException _) {
            warnInvalidProxyOnce("Ignoring malformed proxy URL '{}'", rawProxyUrl);
            return Optional.empty();
        }
    }

    private void warnInvalidProxyOnce(String messageTemplate, String rawProxyUrl) {
        String redacted = redactUserInfo(rawProxyUrl);
        if (warnedInvalidProxyUrls.add(redacted)) {
            LOGGER.warning(messageTemplate, redacted);
        }
    }

    private static Optional<Proxy.Type> resolveProxyType(String scheme) {
        return switch (scheme) {
            case "http", "https" -> Optional.of(Proxy.Type.HTTP);
            case "socks", "socks4", "socks5", "socks5h" -> Optional.of(Proxy.Type.SOCKS);
            default -> Optional.empty();
        };
    }

    private static int effectivePort(String scheme, int port) {
        if (port > 0) {
            return port;
        }
        String normalized = scheme == null ? "" : scheme.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "http", "ws" -> DEFAULT_HTTP_PORT;
            case "https", "wss" -> DEFAULT_HTTPS_PORT;
            case "socks", "socks4", "socks5", "socks5h" -> DEFAULT_SOCKS_PORT;
            default -> -1;
        };
    }

    private static Optional<ProxyCredentials> extractCredentials(String rawUserInfo) {
        if (StringUtils.isBlank(rawUserInfo)) {
            return Optional.empty();
        }
        int colon = rawUserInfo.indexOf(':');
        if (colon < 0) {
            return Optional.of(new ProxyCredentials(decodePercent(rawUserInfo), ""));
        }
        return Optional.of(new ProxyCredentials(
                decodePercent(rawUserInfo.substring(0, colon)),
                decodePercent(rawUserInfo.substring(colon + 1))));
    }

    private static String decodePercent(String value) {
        return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    static String redactUserInfo(String rawProxyUrl) {
        int schemeEnd = rawProxyUrl.indexOf("://");
        int authorityStart = schemeEnd >= 0 ? schemeEnd + 3 : 0;
        int pathStart = rawProxyUrl.indexOf('/', authorityStart);
        int authorityEnd = pathStart >= 0 ? pathStart : rawProxyUrl.length();
        int at = rawProxyUrl.lastIndexOf('@', authorityEnd - 1);
        if (at < authorityStart) {
            return rawProxyUrl;
        }
        return rawProxyUrl.substring(0, authorityStart) + "***@" + rawProxyUrl.substring(at + 1);
    }

    private record HostPort(String host, int port) {
    }

    record ProxyCredentials(String username, String password) {
    }

    private record ParsedProxy(Proxy proxy, Optional<ProxyCredentials> credentials) {
    }
}
