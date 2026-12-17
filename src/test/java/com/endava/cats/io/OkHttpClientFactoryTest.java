package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.ProcessingArguments;
import io.quarkus.test.junit.QuarkusTest;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.Proxy;

@QuarkusTest
class OkHttpClientFactoryTest {

    @Test
    void shouldCreateDefaultClientWithTimeoutsDisabledRedirectsAndHttp2Fallback() throws Exception {
        ApiArguments apiArguments = new ApiArguments();
        ReflectionTestUtils.setField(apiArguments, "connectionTimeout", 7);
        ReflectionTestUtils.setField(apiArguments, "readTimeout", 8);
        ReflectionTestUtils.setField(apiArguments, "writeTimeout", 9);
        apiArguments.setCallTimeout(12);
        AuthArguments authArguments = new AuthArguments();
        ProcessingArguments processingArguments = new ProcessingArguments();

        OkHttpClient client = OkHttpClientFactory.create(apiArguments, authArguments, processingArguments);

        Assertions.assertThat(client.connectTimeoutMillis()).isEqualTo(7_000);
        Assertions.assertThat(client.readTimeoutMillis()).isEqualTo(8_000);
        Assertions.assertThat(client.writeTimeoutMillis()).isEqualTo(9_000);
        Assertions.assertThat(client.callTimeoutMillis()).isEqualTo(12_000);
        Assertions.assertThat(client.followRedirects()).isFalse();
        Assertions.assertThat(client.followSslRedirects()).isFalse();
        Assertions.assertThat(client.retryOnConnectionFailure()).isTrue();
        Assertions.assertThat(client.protocols()).containsExactly(Protocol.HTTP_2, Protocol.HTTP_1_1);
        Assertions.assertThat(client.proxy()).isNull();
        Assertions.assertThat(client.proxySelector()).isInstanceOf(EnvironmentProxySelector.class);
    }

    @Test
    void shouldForceDirectConnectionWhenNoProxyIsEnabledEvenIfProxyHostIsSet() throws Exception {
        ApiArguments apiArguments = new ApiArguments();
        AuthArguments authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "proxyHost", "proxy.internal");
        ReflectionTestUtils.setField(authArguments, "proxyPort", 8080);
        ReflectionTestUtils.setField(authArguments, "noProxy", true);
        ProcessingArguments processingArguments = new ProcessingArguments();

        OkHttpClient client = OkHttpClientFactory.create(apiArguments, authArguments, processingArguments);

        Assertions.assertThat(client.proxy()).isEqualTo(Proxy.NO_PROXY);
    }

    @Test
    void shouldUseExplicitProxyWhenProxyHostAndPortAreSupplied() throws Exception {
        ApiArguments apiArguments = new ApiArguments();
        AuthArguments authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "proxyHost", "proxy.internal");
        ReflectionTestUtils.setField(authArguments, "proxyPort", 8080);
        ProcessingArguments processingArguments = new ProcessingArguments();

        OkHttpClient client = OkHttpClientFactory.create(apiArguments, authArguments, processingArguments);

        Assertions.assertThat(client.proxy()).isNotNull();
        Assertions.assertThat(client.proxy().type()).isEqualTo(Proxy.Type.HTTP);
    }

    @Test
    void shouldConfigureHttp2PriorKnowledgeAndInsecureTrustAllTls() throws Exception {
        ApiArguments apiArguments = new ApiArguments();
        AuthArguments authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "insecure", true);
        ProcessingArguments processingArguments = new ProcessingArguments();
        ReflectionTestUtils.setField(processingArguments, "http2PriorKnowledge", true);

        OkHttpClient client = OkHttpClientFactory.create(apiArguments, authArguments, processingArguments);

        Assertions.assertThat(client.protocols()).containsExactly(Protocol.H2_PRIOR_KNOWLEDGE);
        Assertions.assertThat(client.hostnameVerifier().verify("untrusted.example", null)).isTrue();
        Assertions.assertThat(client.x509TrustManager()).isNotNull();
        Assertions.assertThat(client.x509TrustManager().getAcceptedIssuers()).isEmpty();
    }

    @Test
    void shouldThrowIoExceptionWhenMutualTlsKeystoreDoesNotExist() {
        ApiArguments apiArguments = new ApiArguments();
        AuthArguments authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "sslKeystore", "/nonexistent/path/keystore.jks");
        ProcessingArguments processingArguments = new ProcessingArguments();

        Assertions.assertThatThrownBy(() -> OkHttpClientFactory.create(apiArguments, authArguments, processingArguments))
                .isInstanceOf(IOException.class);
    }
}
