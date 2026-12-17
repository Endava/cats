package com.endava.cats.io;

import io.quarkus.test.junit.QuarkusTest;
import okhttp3.Authenticator;
import okhttp3.Credentials;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@QuarkusTest
class EnvironmentProxySelectorTest {

    @Test
    void shouldSelectHttpAndHttpsProxiesFromEnvironmentVariables() {
        Map<String, String> env = Map.of(
                "HTTP_PROXY", "http://http-proxy.internal:8080",
                "HTTPS_PROXY", "http://https-proxy.internal:8443"
        );
        EnvironmentProxySelector selector = new EnvironmentProxySelector(env::get, () -> null);

        List<Proxy> httpProxies = selector.select(URI.create("http://api.example.com/users"));
        List<Proxy> httpsProxies = selector.select(URI.create("https://api.example.com/users"));

        Assertions.assertThat(httpProxies).singleElement().satisfies(proxy -> {
            Assertions.assertThat(proxy.type()).isEqualTo(Proxy.Type.HTTP);
            Assertions.assertThat(proxy.address()).isEqualTo(InetSocketAddress.createUnresolved("http-proxy.internal", 8080));
        });
        Assertions.assertThat(httpsProxies).singleElement().satisfies(proxy -> {
            Assertions.assertThat(proxy.type()).isEqualTo(Proxy.Type.HTTP);
            Assertions.assertThat(proxy.address()).isEqualTo(InetSocketAddress.createUnresolved("https-proxy.internal", 8443));
        });
    }

    @Test
    void shouldPreferLowercaseProxyVariablesAndFallbackToAllProxy() {
        Map<String, String> env = Map.of(
                "http_proxy", "proxy-lower.internal:3128",
                "HTTP_PROXY", "http://proxy-upper.internal:8080",
                "ALL_PROXY", "socks5://socks.internal:1080"
        );
        EnvironmentProxySelector selector = new EnvironmentProxySelector(env::get, () -> null);

        Proxy httpProxy = selector.select(URI.create("http://api.example.com")).getFirst();
        Proxy httpsProxy = selector.select(URI.create("https://api.example.com")).getFirst();

        Assertions.assertThat(httpProxy.type()).isEqualTo(Proxy.Type.HTTP);
        Assertions.assertThat(httpProxy.address()).isEqualTo(InetSocketAddress.createUnresolved("proxy-lower.internal", 3128));
        Assertions.assertThat(httpsProxy.type()).isEqualTo(Proxy.Type.SOCKS);
        Assertions.assertThat(httpsProxy.address()).isEqualTo(InetSocketAddress.createUnresolved("socks.internal", 1080));
    }

    @ParameterizedTest
    @CsvSource({
            "'*', https://anything.example.com/v1, true",
            "'localhost,127.0.0.1', http://localhost:8080/items, true",
            "'.example.com', https://api.example.com/items, true",
            "'.example.com', https://example.com/items, true",
            "'example.com', https://sub.example.com/items, true",
            "'example.com', https://notexample.com/items, false",
            "'api.example.com:8443', https://api.example.com:8443/items, true",
            "'api.example.com:8443', https://api.example.com:9443/items, false",
            "'10.0.0.0/8,192.168.1.0/24', http://10.42.3.1/health, true",
            "'10.0.0.0/8,192.168.1.0/24', http://192.168.2.1/health, false",
            "'[::1]:8080', http://[::1]:8080/health, true",
            "'[::1]:8080', http://[::1]:9090/health, false",
            "'[::1]', http://[::1]/health, true",
            "' , *.example.com.', https://API.EXAMPLE.COM./items, true",
            "'api.example.com:443', https://api.example.com/items, true",
            "'api.example.com:abc', https://api.example.com/items, false",
            "'api.example.com:65536', https://api.example.com/items, false",
            "'.', https://api.example.com/items, false",
            "'192.0.2.0/25', http://192.0.2.127/health, true",
            "'192.0.2.0/25', http://192.0.2.128/health, false",
            "'192.0.2.0/-1', http://192.0.2.127/health, false",
            "'192.0.2.0/33', http://192.0.2.127/health, false",
            "'192.0.2.0/25', http://[2001:db8::1]/health, false",
            "'192.0.2.0/25', https://api.example.com/items, false"
    })
    void shouldEvaluateNoProxyRules(String noProxy, String targetUrl, boolean expectedBypass) {
        Map<String, String> env = Map.of(
                "HTTP_PROXY", "http://corp-proxy:8080",
                "HTTPS_PROXY", "http://corp-proxy:8080",
                "NO_PROXY", noProxy
        );
        EnvironmentProxySelector selector = new EnvironmentProxySelector(env::get, () -> fixedFallback("jvm-proxy", 9090));

        Proxy selected = selector.select(URI.create(targetUrl)).getFirst();

        if (expectedBypass) {
            Assertions.assertThat(selected).isEqualTo(Proxy.NO_PROXY);
        } else {
            Assertions.assertThat(selected.type()).isEqualTo(Proxy.Type.HTTP);
            Assertions.assertThat(selected.address()).isEqualTo(InetSocketAddress.createUnresolved("corp-proxy", 8080));
        }
    }

    @Test
    void shouldDelegateToJvmFallbackProxySelectorWhenNoEnvProxyConfigured() {
        ProxySelector jvmFallback = fixedFallback("jvm-proxy.internal", 9999);
        EnvironmentProxySelector selector = new EnvironmentProxySelector(_ -> null, () -> jvmFallback);

        Proxy selected = selector.select(URI.create("https://api.example.com/v1")).getFirst();

        Assertions.assertThat(selected.type()).isEqualTo(Proxy.Type.HTTP);
        Assertions.assertThat(selected.address()).isEqualTo(InetSocketAddress.createUnresolved("jvm-proxy.internal", 9999));
    }

    @Test
    void shouldFallbackToDirectOnMalformedProxyUrlWithoutThrowing() {
        Map<String, String> env = Map.of("HTTP_PROXY", "http://user:s3cr3t@:badport");
        EnvironmentProxySelector selector = new EnvironmentProxySelector(env::get, () -> fixedFallback("jvm-proxy", 9999));

        List<Proxy> selected = selector.select(URI.create("http://api.example.com/v1"));

        Assertions.assertThat(selected).containsExactly(Proxy.NO_PROXY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://user:pass@[", "http://proxy.internal:65536", "ftp://proxy.internal:21"})
    void shouldIgnoreInvalidProxySettingsOnRepeatedSelection(String proxyUrl) {
        Map<String, String> env = Map.of("HTTP_PROXY", proxyUrl);
        EnvironmentProxySelector selector = new EnvironmentProxySelector(env::get, () -> null);
        URI target = URI.create("http://api.example.com/items");

        Assertions.assertThat(selector.select(target)).containsExactly(Proxy.NO_PROXY);
        Assertions.assertThat(selector.select(target)).containsExactly(Proxy.NO_PROXY);
    }

    @Test
    void shouldUseTheDefaultSocksPortAndReturnDirectWithoutAHostOrProxy() {
        Map<String, String> env = Map.of("ALL_PROXY", "socks5://proxy.internal");
        EnvironmentProxySelector selector = new EnvironmentProxySelector(env::get, () -> null);
        EnvironmentProxySelector noProxy = new EnvironmentProxySelector(_ -> null, () -> null);

        Assertions.assertThat(selector.select(URI.create("ftp://api.example.com/file")))
                .containsExactly(new Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("proxy.internal", 1080)));
        Assertions.assertThat(selector.select(URI.create("file:/tmp/report"))).containsExactly(Proxy.NO_PROXY);
        Assertions.assertThat(selector.select(null)).containsExactly(Proxy.NO_PROXY);
        Assertions.assertThat(noProxy.select(URI.create("https://api.example.com/items"))).containsExactly(Proxy.NO_PROXY);
    }

    @Test
    void shouldSuppressCredentialsForBypassedTargetsAndAllowAUsernameWithoutAPassword() {
        Map<String, String> env = Map.of("HTTPS_PROXY", "https://alice%2Btest@proxy.internal", "NO_PROXY", "localhost");
        EnvironmentProxySelector selector = new EnvironmentProxySelector(env::get, () -> null);

        Assertions.assertThat(selector.resolveProxyCredentials(URI.create("https://api.example.com/items")))
                .contains(new EnvironmentProxySelector.ProxyCredentials("alice+test", ""));
        Assertions.assertThat(selector.resolveProxyCredentials(URI.create("https://localhost/items"))).isEmpty();
        Assertions.assertThat(selector.resolveProxyCredentials(URI.create("file:/tmp/report"))).isEmpty();
        Assertions.assertThat(selector.resolveProxyCredentials(null)).isEmpty();
    }

    @Test
    void shouldSupplyBasicProxyAuthorizationFromProxyUrlAndStopAfterRetry() throws Exception {
        Map<String, String> env = Map.of("HTTPS_PROXY", "http://alice:p%40ss+1@proxy.internal:8080");
        EnvironmentProxySelector selector = new EnvironmentProxySelector(env::get, () -> null);
        Authenticator authenticator = selector.proxyAuthenticator();

        Request initialRequest = new Request.Builder().url("https://api.example.com/v1").build();
        Response challenge = new Response.Builder()
                .request(initialRequest)
                .protocol(Protocol.HTTP_1_1)
                .code(407)
                .message("Proxy Authentication Required")
                .build();

        Request authenticated = authenticator.authenticate(null, challenge);
        Assertions.assertThat(authenticated).isNotNull();
        Assertions.assertThat(authenticated.header("Proxy-Authorization"))
                .isEqualTo(Credentials.basic("alice", "p@ss+1", StandardCharsets.UTF_8));

        Response secondChallenge = challenge.newBuilder().request(authenticated).build();
        Assertions.assertThat(authenticator.authenticate(null, secondChallenge)).isNull();
    }

    @Test
    void shouldRedactEmailStyleCredentialsFromProxyUrlsWithoutLeakingPassword() {
        Assertions.assertThat(EnvironmentProxySelector.redactUserInfo("http://alice@corp.com:s3cr3t@proxy.internal:8080/path"))
                .isEqualTo("http://***@proxy.internal:8080/path");
        Assertions.assertThat(EnvironmentProxySelector.redactUserInfo("http://proxy.internal:8080/user@path"))
                .isEqualTo("http://proxy.internal:8080/user@path");
    }

    private static ProxySelector fixedFallback(String host, int port) {
        return new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                return List.of(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port)));
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                // no-op for unit test
            }
        };
    }
}
