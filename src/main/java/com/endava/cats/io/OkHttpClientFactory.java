package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.ProcessingArguments;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

final class OkHttpClientFactory {
    private static final int MAX_IDLE_CONNECTIONS = 10;
    private static final long KEEP_ALIVE_MINUTES = 15L;

    private OkHttpClientFactory() {
    }

    static OkHttpClient create(ApiArguments apiArguments, AuthArguments authArguments,
                               ProcessingArguments processingArguments) throws GeneralSecurityException, IOException {
        OkHttpClient.Builder clientBuilder = new OkHttpClient.Builder()
                .connectTimeout(apiArguments.getConnectionTimeout(), TimeUnit.SECONDS)
                .callTimeout(apiArguments.getCallTimeout(), TimeUnit.SECONDS)
                .readTimeout(apiArguments.getReadTimeout(), TimeUnit.SECONDS)
                .writeTimeout(apiArguments.getWriteTimeout(), TimeUnit.SECONDS)
                .connectionPool(new ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_ALIVE_MINUTES, TimeUnit.MINUTES))
                .retryOnConnectionFailure(true)
                .followRedirects(false)
                .followSslRedirects(false)
                .protocols(resolveProtocols(processingArguments));

        configureProxy(clientBuilder, authArguments);
        configureTls(clientBuilder, authArguments);
        return clientBuilder.build();
    }

    private static void configureProxy(OkHttpClient.Builder clientBuilder, AuthArguments authArguments) {
        if (authArguments.isNoProxy()) {
            clientBuilder.proxy(Proxy.NO_PROXY);
        } else if (authArguments.isProxySupplied()) {
            clientBuilder.proxy(authArguments.getProxy());
        } else {
            EnvironmentProxySelector selector = EnvironmentProxySelector.create();
            clientBuilder.proxySelector(selector)
                    .proxyAuthenticator(selector.proxyAuthenticator());
        }
    }

    private static List<Protocol> resolveProtocols(ProcessingArguments processingArguments) {
        return processingArguments.isHttp2PriorKnowledge()
                ? List.of(Protocol.H2_PRIOR_KNOWLEDGE)
                : List.of(Protocol.HTTP_2, Protocol.HTTP_1_1);
    }

    private static void configureTls(OkHttpClient.Builder clientBuilder, AuthArguments authArguments)
            throws GeneralSecurityException, IOException {
        if (authArguments.isMutualTls() || authArguments.isInsecure()) {
            X509TrustManager trustManager = authArguments.isInsecure() ? buildTrustAllManager() : buildDefaultTrustManager();
            clientBuilder.sslSocketFactory(buildSslSocketFactory(authArguments, trustManager), trustManager);
        }
        if (authArguments.isInsecure()) {
            clientBuilder.hostnameVerifier((_, _) -> true);
        }
    }

    private static X509TrustManager buildTrustAllManager() {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
                // intentionally trusting all client certificates when --insecure is enabled
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
                // intentionally trusting all server certificates when --insecure is enabled
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }

    private static X509TrustManager buildDefaultTrustManager() throws GeneralSecurityException {
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init((KeyStore) null);
        return Arrays.stream(trustManagerFactory.getTrustManagers())
                .filter(X509TrustManager.class::isInstance)
                .map(X509TrustManager.class::cast)
                .findFirst()
                .orElseThrow(() -> new GeneralSecurityException("No default X509 trust manager available"));
    }

    private static SSLSocketFactory buildSslSocketFactory(AuthArguments authArguments, X509TrustManager trustManager)
            throws IOException, GeneralSecurityException {
        SSLContext sslContext = SSLContext.getInstance("TLS");
        KeyManager[] keyManagers = authArguments.isMutualTls() ? loadMutualTlsKeyManagers(authArguments) : null;
        sslContext.init(keyManagers, new TrustManager[]{trustManager}, new SecureRandom());
        return sslContext.getSocketFactory();
    }

    private static KeyManager[] loadMutualTlsKeyManagers(AuthArguments authArguments)
            throws IOException, GeneralSecurityException {
        String storePwd = Objects.requireNonNullElse(authArguments.getSslKeystorePwd(), "");
        String keyPwd = Objects.requireNonNullElse(authArguments.getSslKeyPwd(), storePwd);
        try (InputStream inputStream = new FileInputStream(authArguments.getSslKeystore())) {
            KeyStore keyStore = KeyStore.getInstance("jks");
            keyStore.load(inputStream, storePwd.toCharArray());
            KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagerFactory.init(keyStore, keyPwd.toCharArray());
            return keyManagerFactory.getKeyManagers();
        }
    }
}
