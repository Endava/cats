package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class AccessPolicySupportTest {
    private WfcAuthProvider auth;
    private SessionHealthMonitor monitor;
    private ApiArguments api;
    private AccessPolicySupport support;

    @BeforeEach
    void setUp() {
        auth = Mockito.mock(WfcAuthProvider.class);
        monitor = Mockito.mock(SessionHealthMonitor.class);
        api = Mockito.mock(ApiArguments.class);
        support = new AccessPolicySupport(new AccessOutcomeLedger(), monitor, auth, api, null, null);
    }

    @Test
    void shouldPermitOperationWithoutAConfiguredAuthProvider() {
        var noAuth = new AccessPolicySupport(new AccessOutcomeLedger(), null, null, api, null, null);

        assertThat(noAuth.isMultiIdentityEnabled()).isFalse();
        assertThat(noAuth.hasMultipleActiveIdentities()).isFalse();
        assertThat(noAuth.secondaryIdentities()).isEmpty();
        assertThat(noAuth.findAlternativeHealthyIdentity("/items")).isEmpty();
        assertThat(noAuth.isSessionHealthy("reader")).isTrue();
        assertThat(noAuth.wfcIdentityOrNull("reader")).isNull();
        assertThat(noAuth.resolveAuthenticationTargets(FuzzingData.builder().build()).queryParams()).isEmpty();
    }

    @Test
    void shouldExcludeSecondaryIdentitiesWithLostOrDeadSessions() {
        Mockito.when(auth.isMultiIdentityEnabled()).thenReturn(true);
        Mockito.when(auth.getSecondaryIdentityNames()).thenReturn(List.of("lost", "dead", "healthy"));
        Mockito.when(monitor.isSessionLost("lost")).thenReturn(true);
        Mockito.when(auth.isEntryDead("dead")).thenReturn(true);

        assertThat(support.isMultiIdentityEnabled()).isTrue();
        assertThat(support.secondaryIdentities()).containsExactly("lost", "dead", "healthy");
        assertThat(support.findAlternativeHealthyIdentity("/items")).contains("healthy");
        Mockito.verify(auth, Mockito.never()).isEntryDead("lost");
    }

    @Test
    void shouldAvoidSelectingAnAlternativeWhenOnlyOneIdentityIsActive() {
        assertThat(support.findAlternativeHealthyIdentity("/items")).isEmpty();
        Mockito.verify(auth, Mockito.never()).getAlternativeIdentityNames(Mockito.anyString());
    }

    @Test
    void shouldUseConfiguredCreatorOrPrimaryWhenCheckingAlternativeSessionHealth() {
        Mockito.when(auth.hasMultipleActiveIdentities()).thenReturn(true);
        Mockito.when(auth.getActiveEntryName("/items", HttpMethod.POST.name())).thenReturn("creator");
        Mockito.when(auth.getPrimaryIdentityName()).thenReturn("primary");
        Mockito.when(auth.getAlternativeIdentityNames("creator")).thenReturn(List.of("expired"));
        Mockito.when(auth.getAlternativeIdentityNames("primary")).thenReturn(List.of("expired"));
        Mockito.when(monitor.isSessionLost("expired")).thenReturn(true);

        assertThat(support.findAlternativeHealthyIdentity("/items")).isEmpty();
        assertThat(support.findAlternativeHealthyIdentity("/other")).isEmpty();
        assertThat(support.findAlternativeHealthyIdentity(" ")).isEmpty();
        Mockito.verify(auth).getAlternativeIdentityNames("creator");
        Mockito.verify(auth, Mockito.times(2)).getAlternativeIdentityNames("primary");
    }

    @Test
    void shouldKeepConfiguredCredentialNamesEvenWithoutRequestMetadata() {
        Mockito.when(auth.getAuthenticationQueryParamNames()).thenReturn(Set.of("token"));

        assertThat(support.resolveAuthenticationTargets(FuzzingData.builder().build()).queryParams()).containsExactly("token");
    }

    @Test
    void shouldReauthenticateOnlyAnEnabledNamedSession() {
        support.requestReauthenticationIfWfc("reader");

        Mockito.when(auth.isEnabled()).thenReturn(true);
        support.requestReauthenticationIfWfc(" ");
        support.requestReauthenticationIfWfc("headers");
        support.requestReauthenticationIfWfc("reader");

        Mockito.verify(auth, Mockito.times(1)).requestReauthentication(Mockito.any());
        Mockito.verify(auth).requestReauthentication("reader");
    }

    @Test
    void shouldRecognizeConfiguredLoginAndConventionalPostLoginEndpoints() {
        Mockito.when(auth.isLoginEndpoint("/custom/session", HttpMethod.PUT)).thenReturn(true);

        assertThat(support.isLoginOperation("/custom/session", HttpMethod.PUT)).isTrue();
        assertThat(support.isLoginOperation("/api/SIGN-IN", HttpMethod.POST)).isTrue();
        assertThat(support.isLoginOperation("/api/signin", HttpMethod.POST)).isTrue();
        assertThat(support.isLoginOperation("/api/authenticate", HttpMethod.POST)).isTrue();
        assertThat(support.isLoginOperation("/api/oauth/token", HttpMethod.POST)).isTrue();
        assertThat(support.isLoginOperation("/api/token", HttpMethod.POST)).isTrue();
        assertThat(support.isLoginOperation("/api/login", HttpMethod.GET)).isFalse();
        assertThat(support.isLoginOperation(" ", HttpMethod.POST)).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"https://other.example.test/api/items", "https://example.test/other/items", "not a URL"})
    void shouldRejectTargetsOutsideTheConfiguredApi(String input) {
        Mockito.when(api.getServer()).thenReturn("https://example.test/api");

        assertThat(support.replayRelativePath(input)).isEmpty();
    }

    @Test
    void shouldStripCredentialsWithoutDroppingRepeatedNonCredentialQueryParameters() {
        Mockito.when(api.getServer()).thenReturn("https://example.test/api");
        Mockito.when(auth.getAuthenticationQueryParamNames()).thenReturn(Set.of("token", "session"));

        assertThat(support.replayRelativePath("https://example.test/api/items?token=redacted&tag=a%2Bb&session=redacted&tag=c"))
                .contains("/items?tag=a%2Bb&tag=c");
        assertThat(support.replayRelativePath("https://example.test/api/items?token=redacted")).contains("/items");
    }

    @Test
    void shouldPreserveActiveWfcIdentityNamedHeadersInsteadOfFallingBackToPrimary(@TempDir Path tempDir) throws Exception {
        Path wfcFile = tempDir.resolve("wfc-headers-identity.yml");
        Files.writeString(wfcFile, """
                auth:
                  - name: primary
                    fixedHeaders:
                      - name: Authorization
                        value: Bearer primary-token
                  - name: headers
                    fixedHeaders:
                      - name: Authorization
                        value: Bearer headers-user-token
                """);
        AuthArguments authArgs = new AuthArguments();
        ReflectionTestUtils.setField(authArgs, "wfcAuthFile", wfcFile.toFile());
        ReflectionTestUtils.setField(authArgs, "wfcAuthUsers", List.of("primary", "headers"));
        ApiArguments apiArgs = new ApiArguments();
        apiArgs.setServer("https://example.test");
        WfcAuthProvider realProvider = new WfcAuthProvider(authArgs, apiArgs);
        AccessPolicySupport realSupport = new AccessPolicySupport(
                new AccessOutcomeLedger(), new SessionHealthMonitor(realProvider), realProvider, apiArgs, null, null);

        assertThat(realProvider.hasActiveIdentity("headers")).isTrue();
        assertThat(realSupport.wfcIdentityOrNull("headers")).isEqualTo("headers");
        assertThat(realProvider.headersFor(realSupport.wfcIdentityOrNull("headers"), null))
                .containsExactlyInAnyOrderEntriesOf(Map.of("Authorization", "Bearer headers-user-token"));

        var snapshot = new AccessOutcomeLedger.Snapshot(
                new AccessOutcomeLedger.Operation("/items/{id}", HttpMethod.GET),
                AccessOutcomeLedger.Identity.identified("headers"),
                401, "https://example.test/items/1", List.of(), "", null, Map.of(), true, 0L);
        var context = realSupport.authenticatedReplayContext(
                null, null, FuzzingData.builder().path("/items/{id}").build(),
                new AccessPolicySupport.ReplayTarget(snapshot, "/items/1"), "headers");
        assertThat(context.getIdentity()).isEqualTo("headers");
    }
}
