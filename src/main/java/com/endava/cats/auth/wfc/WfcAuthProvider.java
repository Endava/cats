package com.endava.cats.auth.wfc;

import com.endava.cats.annotations.DryRun;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.exception.CatsException;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.ExecutionCancellation;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.BoundedResponseBodyReader;
import com.endava.cats.io.HttpRedirectHandler;
import com.endava.cats.util.SensitiveDataPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.webfuzzing.commons.auth.Auth;
import com.webfuzzing.commons.auth.AuthenticationInfo;
import com.webfuzzing.commons.auth.Header;
import com.webfuzzing.commons.auth.LoginEndpoint;
import com.webfuzzing.commons.auth.PayloadUsernamePassword;
import com.webfuzzing.commons.auth.TokenHandling;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Resolves WFC Auth credentials into request headers and query parameters.
 */
@DryRun
@ApplicationScoped
public class WfcAuthProvider {
    private static final String APPLICATION_JSON = "application/json";
    private static final String APPLICATION_FORM_URLENCODED = "application/x-www-form-urlencoded";
    private static final String COOKIE = "Cookie";
    private static final String LOCATION = "Location";
    private static final String SET_COOKIE = "Set-Cookie";
    private static final String TOKEN_PLACEHOLDER = "{token}";
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(WfcAuthProvider.class);
    private final WfcAuthConfigLoader loader = new WfcAuthConfigLoader();
    private final ObjectMapper jsonMapper = new ObjectMapper();
    private final AuthArguments authArguments;
    private final ApiArguments apiArguments;
    private final ReportingArguments reportingArguments;
    private File loadedFile;
    private String loadedAuthName;
    private List<String> loadedAuthUsers = List.of();
    private AuthenticationInfo selectedAuth;
    private List<AuthenticationInfo> authEntries = List.of();
    private List<AuthenticationInfo> activeUserEntries = List.of();
    private final Map<String, WfcCredentials> cachedCredentialsByName = new HashMap<>();
    private final Map<String, Long> lastRefreshByName = new HashMap<>();
    private final Map<String, Integer> activeIndexByOperation = new HashMap<>();
    private final Set<String> lockedOperations = new HashSet<>();
    private final Map<String, EntryHealth> healthByName = new HashMap<>();
    private int lastSuccessfulIndex;
    private boolean anyLoginSucceeded;
    private boolean anyRequestSucceeded;
    private boolean anyRequestRejectedBeforeSuccess;
    private boolean unauthenticatedBootstrapSucceeded;

    /**
     * Session health of a credential entry. {@code REAUTH} forces one new login; {@code DEAD} entries are never
     * logged in again and operations bound to them rotate to the next healthy entry.
     */
    private enum EntryHealth {
        HEALTHY, REAUTH, DEAD
    }

    /**
     * Creates a new WFC auth provider.
     *
     * @param authArguments      auth arguments
     * @param apiArguments       API arguments
     * @param reportingArguments reporting arguments for header and URL masking
     */
    @Inject
    public WfcAuthProvider(AuthArguments authArguments, ApiArguments apiArguments, ReportingArguments reportingArguments) {
        this.authArguments = authArguments;
        this.apiArguments = apiArguments;
        this.reportingArguments = reportingArguments != null ? reportingArguments : new ReportingArguments();
    }

    /**
     * Creates a new WFC auth provider with default reporting masking settings.
     *
     * @param authArguments auth arguments
     * @param apiArguments  API arguments
     */
    public WfcAuthProvider(AuthArguments authArguments, ApiArguments apiArguments) {
        this(authArguments, apiArguments, new ReportingArguments());
    }

    /**
     * Checks if WFC Auth is enabled for this run.
     *
     * @return true when a WFC auth file was supplied
     */
    public boolean isEnabled() {
        return authArguments.isWfcAuthSupplied();
    }

    /**
     * Checks if concurrent multi-identity WFC auth is active ({@code --wfcAuthUsers}).
     *
     * @return true when multi-identity mode is enabled
     */
    public boolean isMultiIdentityEnabled() {
        return isEnabled() && authArguments.isWfcAuthUsersSupplied();
    }

    /**
     * Returns all active WFC identity names in order (primary first, followed by secondaries).
     *
     * @return active identity names, or an empty list when WFC Auth is disabled
     */
    public synchronized List<String> getActiveIdentityNames() {
        if (!isEnabled()) {
            return List.of();
        }
        selectedAuth("");
        return activeUserEntries.stream().map(AuthenticationInfo::getName).toList();
    }

    /**
     * Checks whether {@code identityName} is an active WFC authentication entry for this run.
     *
     * @param identityName WFC entry name
     * @return true when WFC auth is enabled and {@code identityName} is active
     */
    public synchronized boolean hasActiveIdentity(String identityName) {
        return isEnabled() && StringUtils.isNotBlank(identityName)
                && getActiveIdentityNames().contains(identityName);
    }

    /**
     * Returns the primary WFC identity name.
     *
     * @return primary entry name, or empty string when WFC Auth is disabled
     */
    public synchronized String getPrimaryIdentityName() {
        return getSelectedAuthenticationName();
    }

    /**
     * Returns secondary WFC identity names activated for access-policy oracles and probes.
     *
     * @return secondary identity names (empty in single-identity mode)
     */
    public synchronized List<String> getSecondaryIdentityNames() {
        if (!isMultiIdentityEnabled()) {
            return List.of();
        }
        List<String> names = getActiveIdentityNames();
        return names.size() <= 1 ? List.of() : List.copyOf(names.subList(1, names.size()));
    }

    /**
     * Checks whether more than one WFC identity is active in this run (either automatically from a multi-entry
     * {@code --wfcAuth} file without {@code --wfcAuthName}, or explicitly via {@code --wfcAuthUsers}).
     *
     * @return true when at least two identities are active
     */
    public synchronized boolean hasMultipleActiveIdentities() {
        return getActiveIdentityNames().size() > 1;
    }

    /**
     * Returns active WFC identity names other than the supplied identity, preserving configuration order.
     *
     * @param excludedIdentity identity name to exclude (e.g. the resource creator)
     * @return alternative active identity names
     */
    public synchronized List<String> getAlternativeIdentityNames(String excludedIdentity) {
        return getActiveIdentityNames().stream()
                .filter(name -> !name.equals(excludedIdentity))
                .toList();
    }

    /**
     * Checks whether the given WFC entry was marked dead after unrecoverable session loss.
     *
     * @param entryName WFC entry name
     * @return true when the entry is dead
     */
    public synchronized boolean isEntryDead(String entryName) {
        return StringUtils.isNotBlank(entryName) && health(entryName) == EntryHealth.DEAD;
    }

    /**
     * Checks whether the given contract path and HTTP method correspond to any configured WFC login endpoint.
     *
     * @param path   contract path
     * @param method HTTP method
     * @return true when any WFC auth entry uses this operation for dynamic login
     */
    public synchronized boolean isLoginEndpoint(String path, HttpMethod method) {
        if (!isEnabled() || StringUtils.isBlank(path) || method == null) {
            return false;
        }
        selectedAuth("");
        return authEntries.stream()
                .map(AuthenticationInfo::getLoginEndpointAuth)
                .filter(Objects::nonNull)
                .anyMatch(login -> matchesLoginEndpoint(login, path, method));
    }

    private static boolean matchesLoginEndpoint(LoginEndpoint login, String path, HttpMethod method) {
        if (login.getVerb() == null || !login.getVerb().value().equalsIgnoreCase(method.name())) {
            return false;
        }
        String endpoint = login.getEndpoint();
        if (StringUtils.isBlank(endpoint)) {
            return false;
        }
        String normalizedEndpoint = endpoint.startsWith("/") ? endpoint : "/" + endpoint;
        return normalizedEndpoint.equalsIgnoreCase(path) || path.endsWith(normalizedEndpoint);
    }

    /**
     * Gets the selected WFC auth entry name without resolving runtime credentials.
     *
     * @return the selected authentication entry name
     */
    public synchronized String getSelectedAuthenticationName() {
        if (!isEnabled()) {
            return "";
        }
        return selectedAuth("").getName();
    }

    /**
     * Gets WFC auth headers for the current request.
     *
     * @param okHttpClient HTTP client to use for dynamic login
     * @return headers resolved from WFC Auth
     */
    public synchronized Map<String, String> getHeaders(OkHttpClient okHttpClient) {
        return getHeaders(okHttpClient, "", "");
    }

    /**
     * Gets WFC auth headers for the specified operation.
     *
     * @param okHttpClient HTTP client to use for dynamic login
     * @param path         contract path
     * @param method       HTTP method
     * @return headers resolved from WFC Auth
     */
    public synchronized Map<String, String> getHeaders(OkHttpClient okHttpClient, String path, String method) {
        return resolveCredentials(okHttpClient, operationKey(path, method)).headers();
    }

    /**
     * Gets WFC auth query parameters for the current request.
     *
     * @param okHttpClient HTTP client to use for dynamic login
     * @return query parameters resolved from WFC Auth
     */
    public synchronized Map<String, String> getQueryParams(OkHttpClient okHttpClient) {
        return getQueryParams(okHttpClient, "", "");
    }

    /**
     * Gets WFC auth query parameters for the specified operation.
     *
     * @param okHttpClient HTTP client to use for dynamic login
     * @param path         contract path
     * @param method       HTTP method
     * @return query parameters resolved from WFC Auth
     */
    public synchronized Map<String, String> getQueryParams(OkHttpClient okHttpClient, String path, String method) {
        return resolveCredentials(okHttpClient, operationKey(path, method)).queryParams();
    }

    /**
     * Resolves WFC auth headers for a specific named entry (primary or secondary), reusing caching,
     * dynamic login, refresh intervals, and per-entry health tracking.
     *
     * @param entryName    WFC auth entry name
     * @param okHttpClient HTTP client to use for dynamic login
     * @return headers resolved for the named entry
     */
    public synchronized Map<String, String> headersFor(String entryName, OkHttpClient okHttpClient) {
        return resolveCredentialsForEntry(entryName, okHttpClient).headers();
    }

    /**
     * Resolves WFC auth query parameters for a specific named entry (primary or secondary).
     *
     * @param entryName    WFC auth entry name
     * @param okHttpClient HTTP client to use for dynamic login
     * @return query parameters resolved for the named entry
     */
    public synchronized Map<String, String> queryParamsFor(String entryName, OkHttpClient okHttpClient) {
        return resolveCredentialsForEntry(entryName, okHttpClient).queryParams();
    }

    /**
     * Applies WFC auth query parameters for a specific named entry to the supplied URL.
     *
     * @param entryName    WFC auth entry name
     * @param url          starting URL
     * @param okHttpClient HTTP client to use for dynamic login
     * @return URL with the entry's auth query parameters applied
     */
    public String applyQueryParamsFor(String entryName, String url, OkHttpClient okHttpClient) {
        return applyQueryParamsToUrl(url, queryParamsFor(entryName, okHttpClient));
    }

    /**
     * WFC auth header names across all candidate entries when entry switching is active,
     * or for the pinned entry when {@code --wfcAuthName} is specified, without triggering a login request.
     *
     * @return auth header names declared or implied by the WFC configuration
     */
    public synchronized Set<String> getAuthenticationHeaderNames() {
        if (!isEnabled()) {
            return Set.of();
        }

        Set<String> headerNames = new LinkedHashSet<>();
        for (AuthenticationInfo auth : candidateEntries()) {
            headers(auth.getFixedHeaders()).stream().map(Header::getName).forEach(headerNames::add);

            LoginEndpoint login = auth.getLoginEndpointAuth();
            if (login != null) {
                if (login.getToken() != null && TokenHandling.SendIn.HEADER.equals(login.getToken().getSendIn())) {
                    headerNames.add(login.getToken().getSendName());
                }
                if (Boolean.TRUE.equals(login.getExpectCookies())) {
                    headerNames.add(COOKIE);
                }
            }
        }
        return Collections.unmodifiableSet(headerNames);
    }

    /**
     * WFC auth query parameter names across all candidate entries when entry switching is active,
     * or for the pinned entry when {@code --wfcAuthName} is specified, without triggering a login request.
     *
     * @return auth query parameter names declared by the WFC configuration
     */
    public synchronized Set<String> getAuthenticationQueryParamNames() {
        if (!isEnabled()) {
            return Set.of();
        }

        Set<String> queryNames = new LinkedHashSet<>();
        for (AuthenticationInfo auth : candidateEntries()) {
            LoginEndpoint login = auth.getLoginEndpointAuth();
            if (login != null && login.getToken() != null && TokenHandling.SendIn.QUERY.equals(login.getToken().getSendIn())) {
                queryNames.add(login.getToken().getSendName());
            }
        }
        return Collections.unmodifiableSet(queryNames);
    }

    private List<AuthenticationInfo> candidateEntries() {
        AuthenticationInfo primary = selectedAuth("");
        if (isMultiIdentityEnabled()) {
            return activeUserEntries;
        }
        if (StringUtils.isBlank(authArguments.getWfcAuthName()) && authEntries.size() > 1) {
            return authEntries;
        }
        return List.of(primary);
    }

    /**
     * Checks if a header name is known to be supplied by WFC Auth.
     *
     * @param header header name
     * @return true when the selected WFC Auth entry declares this auth header
     */
    public boolean isAuthenticationHeader(String header) {
        return getAuthenticationHeaderNames().stream().anyMatch(authHeader -> authHeader.equalsIgnoreCase(header));
    }

    /**
     * Records the HTTP status code of an unmutated baseline request so multi-entry WFC files
     * can lock in a working entry on 2XX or advance to the next entry on 401/403.
     *
     * @param path       contract path
     * @param method     HTTP method
     * @param statusCode HTTP response code
     */
    public synchronized void recordOutcome(String path, String method, int statusCode) {
        if (!isEnabled() || HttpMethod.OPTIONS.name().equalsIgnoreCase(method)) {
            return;
        }
        String opKey = operationKey(path, method);
        selectedAuth(opKey);
        recordInitialAuthProgress(statusCode);
        if (isMultiIdentityEnabled() || StringUtils.isNotBlank(authArguments.getWfcAuthName()) || authEntries.size() <= 1) {
            return;
        }
        int currentIdx = activeIndexByOperation.getOrDefault(opKey, lastSuccessfulIndex);
        if (ResponseCodeFamily.is2xxCode(statusCode)) {
            lockedOperations.add(opKey);
            activeIndexByOperation.put(opKey, currentIdx);
            lastSuccessfulIndex = currentIdx;
        } else if (!lockedOperations.contains(opKey) && (statusCode == 401 || statusCode == 403)) {
            int nextIdx = nextUsableIndex(currentIdx);
            if (nextIdx >= 0) {
                activeIndexByOperation.put(opKey, nextIdx);
            }
        }
    }

    private void recordInitialAuthProgress(int statusCode) {
        if (ResponseCodeFamily.is2xxCode(statusCode)) {
            anyRequestSucceeded = true;
        } else if (!anyRequestSucceeded && (statusCode == 401 || statusCode == 403)) {
            anyRequestRejectedBeforeSuccess = true;
        }
    }

    /**
     * Checks whether any authenticated request has succeeded with a 2XX status code in the current session.
     *
     * @return true after the first 2XX authenticated response
     */
    public synchronized boolean hasAnyRequestSucceeded() {
        return anyRequestSucceeded;
    }

    /**
     * Records that a state-changing request succeeded without authentication while WFC credentials were still rejected.
     */
    public synchronized void recordUnauthenticatedBootstrapSuccess() {
        if (isEnabled() && !anyRequestSucceeded) {
            unauthenticatedBootstrapSucceeded = true;
        }
    }

    /**
     * Checks whether earlier unresolved seed operations should be retried because initial authenticated requests were
     * rejected before a later operation either bootstrapped state or succeeded with WFC credentials.
     *
     * @return true when unresolved seed operations should be retried
     */
    public synchronized boolean shouldRetryUnresolvedSeeds() {
        return isEnabled() && anyRequestRejectedBeforeSuccess
                && (anyRequestSucceeded || unauthenticatedBootstrapSucceeded);
    }

    /**
     * Gets the name of the WFC entry used for the specified operation without resolving credentials.
     *
     * @param path   contract path
     * @param method HTTP method
     * @return the active entry name, or an empty string when WFC Auth is disabled
     */
    public synchronized String getActiveEntryName(String path, String method) {
        if (!isEnabled()) {
            return "";
        }
        return selectedAuth(operationKey(path, method)).getName();
    }

    /**
     * Forces a new login for a dynamic entry on its next use, e.g. after a session destructive operation succeeded.
     * Entries with fixed headers or entries already marked as unusable are left unchanged.
     *
     * @param entryName WFC entry name
     */
    public synchronized void requestReauthentication(String entryName) {
        AuthenticationInfo auth = entry(entryName);
        if (auth == null || auth.getLoginEndpointAuth() == null || health(entryName) == EntryHealth.DEAD) {
            return;
        }
        cachedCredentialsByName.remove(entryName);
        lastRefreshByName.remove(entryName);
        healthByName.put(entryName, EntryHealth.REAUTH);
        logger.note("WFC Auth entry {} will log in again before the next request", entryName);
    }

    /**
     * Reacts to a confirmed session loss: a healthy dynamic entry logs in again once, while an entry that already
     * re-authenticated, or that cannot log in again, is marked unusable and rotated away from.
     *
     * @param entryName WFC entry name
     */
    public synchronized void reportSessionLost(String entryName) {
        reportSessionLost(entryName, null, null);
    }

    /**
     * Reacts to a confirmed session loss while keeping the suspect operation that preceded the failure streak
     * quarantined on the invalidated entry so it cannot destroy the replacement entry as well.
     *
     * @param entryName     WFC entry name
     * @param suspectPath   contract path of the last state-changing 2XX operation before the 401 streak
     * @param suspectMethod HTTP method of the last state-changing 2XX operation before the 401 streak
     */
    public synchronized void reportSessionLost(String entryName, String suspectPath, String suspectMethod) {
        AuthenticationInfo auth = entry(entryName);
        if (auth == null || health(entryName) == EntryHealth.DEAD) {
            return;
        }
        String quarantinedOpKey = StringUtils.isNotBlank(suspectPath) && StringUtils.isNotBlank(suspectMethod)
                ? operationKey(suspectPath, suspectMethod) : null;
        if (auth.getLoginEndpointAuth() != null && health(entryName) == EntryHealth.HEALTHY) {
            requestReauthentication(entryName);
            return;
        }
        markDead(entryName, quarantinedOpKey);
    }

    /**
     * Records that a request authenticated with the entry succeeded, completing a pending re-authentication.
     *
     * @param entryName WFC entry name
     */
    public synchronized void recordSessionHealthy(String entryName) {
        if (health(entryName) == EntryHealth.REAUTH && cachedCredentialsByName.containsKey(entryName)) {
            healthByName.put(entryName, EntryHealth.HEALTHY);
        }
    }

    private AuthenticationInfo entry(String entryName) {
        if (!isEnabled() || StringUtils.isBlank(entryName)) {
            return null;
        }
        selectedAuth("");
        return authEntries.stream().filter(auth -> auth.getName().equals(entryName)).findFirst().orElse(null);
    }

    private EntryHealth health(String entryName) {
        return healthByName.getOrDefault(entryName, EntryHealth.HEALTHY);
    }

    private int nextUsableIndex(int fromIndex) {
        for (int step = 1; step <= authEntries.size(); step++) {
            int candidate = Math.floorMod(fromIndex + step, authEntries.size());
            if (health(authEntries.get(candidate).getName()) != EntryHealth.DEAD) {
                return candidate;
            }
        }
        return -1;
    }

    private void markDead(String entryName) {
        markDead(entryName, null);
    }

    private void markDead(String entryName, String quarantinedOpKey) {
        healthByName.put(entryName, EntryHealth.DEAD);
        int deadIndex = authEntries.indexOf(entry(entryName));
        int nextIndex = nextUsableIndex(deadIndex);
        if (isMultiIdentityEnabled() || StringUtils.isNotBlank(authArguments.getWfcAuthName()) || nextIndex < 0) {
            logger.warning("WFC Auth entry {} is no longer usable and no other entry is available; later authenticated results may be unreliable", entryName);
            return;
        }
        String nextName = authEntries.get(nextIndex).getName();
        logger.warning("WFC Auth entry {} is no longer usable; rotating to entry {}", entryName, nextName);
        for (Map.Entry<String, Integer> binding : activeIndexByOperation.entrySet()) {
            if (Math.floorMod(binding.getValue(), authEntries.size()) == deadIndex &&
                    !binding.getKey().equals(quarantinedOpKey)) {
                binding.setValue(nextIndex);
                lockedOperations.remove(binding.getKey());
            }
        }
        if (quarantinedOpKey != null) {
            activeIndexByOperation.put(quarantinedOpKey, deadIndex);
            lockedOperations.add(quarantinedOpKey);
        }
        if (Math.floorMod(lastSuccessfulIndex, authEntries.size()) == deadIndex) {
            lastSuccessfulIndex = nextIndex;
        }
    }

    private static String operationKey(String path, String method) {
        return (path == null ? "" : path) + ":" + (method == null ? "" : method);
    }

    private WfcCredentials resolveCredentials(OkHttpClient okHttpClient, String opKey) {
        if (!isEnabled()) {
            return WfcCredentials.empty();
        }
        return resolveCredentialsForAuth(selectedAuth(opKey), okHttpClient, true, opKey);
    }

    private WfcCredentials resolveCredentialsForEntry(String entryName, OkHttpClient okHttpClient) {
        if (!isEnabled()) {
            return WfcCredentials.empty();
        }
        if (StringUtils.isBlank(entryName)) {
            return resolveCredentials(okHttpClient, "");
        }
        AuthenticationInfo auth = entry(entryName);
        if (auth == null) {
            throw new CatsException("No WFC auth entry named " + entryName);
        }
        return resolveCredentialsForAuth(auth, okHttpClient, false, "");
    }

    private WfcCredentials resolveCredentialsForAuth(AuthenticationInfo auth, OkHttpClient okHttpClient,
                                                     boolean allowRotation, String opKey) {
        if (auth.getLoginEndpointAuth() == null) {
            return fixedCredentials(auth);
        }
        String entryName = auth.getName();
        WfcCredentials existing = cachedCredentialsByName.get(entryName);
        long lastRefresh = lastRefreshByName.getOrDefault(entryName, 0L);
        if (existing != null && !refreshIntervalElapsed(lastRefresh)) {
            return existing;
        }
        if (health(entryName) == EntryHealth.DEAD) {
            return existing != null ? existing : fixedCredentials(auth);
        }

        if (okHttpClient == null) {
            throw new CatsException("WFC Auth requires an initialized HTTP client before resolving dynamic credentials");
        }

        WfcCredentials resolved;
        try {
            resolved = login(auth, okHttpClient);
        } catch (CatsException e) {
            if (!anyLoginSucceeded || !allowRotation) {
                if (!allowRotation) {
                    healthByName.put(entryName, EntryHealth.DEAD);
                }
                throw e;
            }
            logger.warning("WFC Auth re-login failed for entry {}: {}", entryName, e.getMessage());
            markDead(entryName);
            return resolveCredentials(okHttpClient, opKey);
        }
        anyLoginSucceeded = true;
        long now = System.currentTimeMillis();
        cachedCredentialsByName.put(entryName, resolved);
        lastRefreshByName.put(entryName, now);
        return resolved;
    }

    private AuthenticationInfo selectedAuth(String opKey) {
        File currentFile = authArguments.getWfcAuthFile();
        String currentAuthName = authArguments.getWfcAuthName();
        List<String> currentAuthUsers = authArguments.isWfcAuthUsersSupplied()
                ? authArguments.getNormalizedWfcAuthUsers() : List.of();
        if (selectedAuth == null || !Objects.equals(loadedFile, currentFile)
                || !Objects.equals(loadedAuthName, currentAuthName)
                || !Objects.equals(loadedAuthUsers, currentAuthUsers)) {
            reloadAuthConfig(currentFile, currentAuthName, currentAuthUsers);
        }
        if (!isMultiIdentityEnabled() && StringUtils.isBlank(currentAuthName) && authEntries.size() > 1
                && StringUtils.isNotBlank(opKey) && !":".equals(opKey)) {
            int idx = activeIndexByOperation.getOrDefault(opKey, lastSuccessfulIndex);
            return authEntries.get(Math.floorMod(idx, authEntries.size()));
        }
        return selectedAuth;
    }

    private void reloadAuthConfig(File currentFile, String currentAuthName, List<String> currentAuthUsers) {
        Auth config = loader.load(currentFile);
        authEntries = config.getAuth() == null ? List.of() : List.copyOf(config.getAuth());
        if (authArguments.isWfcAuthUsersSupplied()) {
            activeUserEntries = authArguments.isWfcAuthUsersAll()
                    ? authEntries
                    : currentAuthUsers.stream().map(name -> loader.select(config, name)).toList();
            selectedAuth = activeUserEntries.getFirst();
        } else {
            selectedAuth = loader.select(config, currentAuthName);
            activeUserEntries = StringUtils.isBlank(currentAuthName) ? authEntries : List.of(selectedAuth);
        }
        loadedFile = currentFile;
        loadedAuthName = currentAuthName;
        loadedAuthUsers = currentAuthUsers;
        resetCachedState();
    }

    private void resetCachedState() {
        cachedCredentialsByName.clear();
        lastRefreshByName.clear();
        activeIndexByOperation.clear();
        lockedOperations.clear();
        healthByName.clear();
        lastSuccessfulIndex = 0;
        anyLoginSucceeded = false;
        anyRequestSucceeded = false;
        anyRequestRejectedBeforeSuccess = false;
        unauthenticatedBootstrapSucceeded = false;
    }

    private WfcCredentials fixedCredentials(AuthenticationInfo auth) {
        return new WfcCredentials(fixedHeaders(auth), Map.of());
    }

    private WfcCredentials login(AuthenticationInfo auth, OkHttpClient okHttpClient) {
        LoginEndpoint login = auth.getLoginEndpointAuth();
        String loginUrl = loginUrl(login);
        String payload = loginPayload(login);
        Request request = loginRequest(login, loginUrl, payload);

        // Disable automatic redirect following for cookie logins so the Set-Cookie header on a 302 login
        // response is captured directly without making an unauthenticated follow-up request that could
        // overwrite the session cookie or mask a redirect to /login?error.
        boolean expectCookies = Boolean.TRUE.equals(login.getExpectCookies());
        OkHttpClient clientToUse = expectCookies
                ? okHttpClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
                : okHttpClient;
        int loginMaxRedirects = resolveLoginMaxRedirects(expectCookies);

        logger.note("Running WFC Auth login for entry {} at {}", auth.getName(), loginUrl);
        try {
            HttpRedirectHandler.RedirectExecution execution = HttpRedirectHandler.execute(
                    request, loginMaxRedirects, apiArguments.getCallTimeout(),
                    (hopRequest, remainingTimeoutMillis) -> executeLoginHop(clientToUse, hopRequest, remainingTimeoutMillis));
            try (Response response = execution.finalResponse()) {
                BoundedResponseBodyReader.CapturedBody capturedBody = BoundedResponseBodyReader.read(response, apiArguments.getMaxResponseBytes());
                if (capturedBody.truncated()) {
                    throw new CatsException("WFC Auth login response exceeded --maxResponseBytes=" + apiArguments.getMaxResponseBytes());
                }
                String responseBody = capturedBody.body();
                List<String> cookies = response.headers(SET_COOKIE);
                boolean cookieRedirect = expectCookies && login.getToken() == null
                        && ResponseCodeFamily.is3xxCode(response.code()) && !cookies.isEmpty() && !isErrorRedirect(response);
                if (!response.isSuccessful() && !cookieRedirect) {
                    String locationNote = formatMaskedLocationNote(response);
                    throw new CatsException("WFC Auth login failed for entry %s with HTTP %s%s and body %s"
                            .formatted(auth.getName(), response.code(), locationNote, responseBody));
                }

                Map<String, String> headers = fixedHeaders(auth);
                Map<String, String> queryParams = new LinkedHashMap<>();

                if (login.getToken() != null) {
                    addTokenCredential(login.getToken(), response, responseBody, headers, queryParams);
                }
                if (expectCookies) {
                    headers.put(COOKIE, extractCookieHeader(cookies, auth.getName()));
                }

                return new WfcCredentials(headers, queryParams);
            }
        } catch (IOException e) {
            CatsExecutionCancelledException.check();
            throw new CatsException("WFC Auth login failed for entry " + auth.getName(), e);
        } finally {
            ExecutionCancellation.clearAbortAction();
        }
    }

    private static Response executeLoginHop(OkHttpClient client, Request hopRequest,
                                            long remainingTimeoutMillis) throws IOException {
        Call call = client.newCall(hopRequest);
        if (remainingTimeoutMillis > 0L) {
            call.timeout().timeout(remainingTimeoutMillis, TimeUnit.MILLISECONDS);
        }
        CatsExecutionCancelledException.check();
        ExecutionCancellation.onCancel(call::cancel);
        return call.execute();
    }

    private int resolveLoginMaxRedirects(boolean expectCookies) {
        if (expectCookies || Boolean.FALSE.equals(apiArguments.getFollowRedirects())) {
            return 0;
        }
        Integer configured = apiArguments.getMaxRedirects();
        if (configured != null) {
            return Math.max(0, configured);
        }
        return ApiArguments.DEFAULT_MAX_REDIRECTS;
    }

    private String formatMaskedLocationNote(Response response) {
        if (!ResponseCodeFamily.is3xxCode(response.code()) || StringUtils.isBlank(response.header(LOCATION))) {
            return "";
        }
        String masked = reportingArguments.shouldMaskHeader(LOCATION)
                ? SensitiveDataPolicy.REDACTED
                : SensitiveDataPolicy.maskUrlPreservingPathForDisplay(response.header(LOCATION), reportingArguments);
        return " (Location: " + masked + ")";
    }

    private boolean isErrorRedirect(Response response) {
        String location = response.header(LOCATION);
        return location != null && location.toLowerCase(Locale.ROOT).contains("error");
    }

    private Request loginRequest(LoginEndpoint login, String loginUrl, String payload) {
        Request.Builder builder = new Request.Builder().url(loginUrl);
        for (Header header : headers(login.getHeaders())) {
            builder.addHeader(header.getName(), header.getValue());
        }

        RequestBody requestBody = requestBody(login, payload);
        builder.method(login.getVerb().value(), requestBody);
        return builder.build();
    }

    private RequestBody requestBody(LoginEndpoint login, String payload) {
        boolean hasPayload = payload != null;
        boolean methodRequiresBody = Set.of(LoginEndpoint.HttpVerb.POST, LoginEndpoint.HttpVerb.PUT, LoginEndpoint.HttpVerb.PATCH).contains(login.getVerb());
        boolean methodAllowsBody = methodRequiresBody || (LoginEndpoint.HttpVerb.DELETE.equals(login.getVerb()) && hasPayload);

        if (!methodAllowsBody) {
            return null;
        }

        String contentType = StringUtils.defaultIfBlank(login.getContentType(), APPLICATION_JSON);
        byte[] payloadBytes = StringUtils.defaultString(payload).getBytes(StandardCharsets.UTF_8);
        return RequestBody.create(payloadBytes, MediaType.parse(contentType));
    }

    private String loginPayload(LoginEndpoint login) {
        if (login.getPayloadRaw() != null) {
            return login.getPayloadRaw();
        }
        if (login.getPayloadUserPwd() == null) {
            return null;
        }

        String contentType = StringUtils.defaultIfBlank(login.getContentType(), APPLICATION_JSON).toLowerCase(Locale.ROOT);
        PayloadUsernamePassword payload = login.getPayloadUserPwd();
        if (contentType.contains(APPLICATION_FORM_URLENCODED)) {
            return formEntry(payload.getUsernameField(), payload.getUsername()) + "&" + formEntry(payload.getPasswordField(), payload.getPassword());
        }
        if (contentType.contains("json")) {
            Map<String, String> body = new LinkedHashMap<>();
            body.put(payload.getUsernameField(), payload.getUsername());
            body.put(payload.getPasswordField(), payload.getPassword());
            try {
                return jsonMapper.writeValueAsString(body);
            } catch (IOException e) {
                throw new CatsException("Unable to create WFC username/password JSON payload", e);
            }
        }

        throw new CatsException("Unsupported WFC payloadUserPwd content type: " + contentType);
    }

    private String formEntry(String name, String value) {
        return URLEncoder.encode(name, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private void addTokenCredential(TokenHandling tokenHandling, Response response, String responseBody, Map<String, String> headers, Map<String, String> queryParams) {
        String token = extractToken(tokenHandling, response, responseBody);
        String value = StringUtils.defaultIfBlank(tokenHandling.getSendTemplate(), TOKEN_PLACEHOLDER).replace(TOKEN_PLACEHOLDER, token);

        if (TokenHandling.SendIn.HEADER.equals(tokenHandling.getSendIn())) {
            headers.put(tokenHandling.getSendName(), value);
        } else {
            queryParams.put(tokenHandling.getSendName(), value);
        }
    }

    private String extractToken(TokenHandling tokenHandling, Response response, String responseBody) {
        if (TokenHandling.ExtractFrom.HEADER.equals(tokenHandling.getExtractFrom())) {
            String value = response.header(tokenHandling.getExtractSelector());
            if (StringUtils.isBlank(value)) {
                throw new CatsException("WFC Auth token header not found: " + tokenHandling.getExtractSelector());
            }
            return value;
        }

        try {
            JsonNode tokenNode = jsonMapper.readTree(responseBody).at(tokenHandling.getExtractSelector());
            if (tokenNode.isMissingNode() || tokenNode.isNull()) {
                throw new CatsException("WFC Auth token selector not found in response body: " + tokenHandling.getExtractSelector());
            }
            return tokenNode.isValueNode() ? tokenNode.asText() : tokenNode.toString();
        } catch (IOException e) {
            throw new CatsException("Unable to parse WFC Auth login response as JSON", e);
        }
    }

    private String extractCookieHeader(List<String> setCookies, String authName) {
        if (setCookies == null || setCookies.isEmpty()) {
            throw new CatsException("WFC Auth entry " + authName + " expected cookies, but login response did not include Set-Cookie");
        }

        return setCookies.stream()
                .filter(StringUtils::isNotBlank)
                .map(cookie -> cookie.split(";", 2)[0])
                .collect(Collectors.joining("; "));
    }

    private String loginUrl(LoginEndpoint login) {
        if (StringUtils.isNotBlank(login.getExternalEndpointURL())) {
            return login.getExternalEndpointURL();
        }

        String server = apiArguments.getServer();
        if (StringUtils.isBlank(server)) {
            throw new CatsException("WFC Auth endpoint requires a resolved --server URL");
        }

        String normalizedServer = Strings.CS.removeEnd(server, "/");
        HttpUrl baseUrl = HttpUrl.parse(normalizedServer + "/");
        if (baseUrl != null) {
            HttpUrl resolved = baseUrl.resolve(login.getEndpoint());
            if (resolved != null) {
                return resolved.toString();
            }
        }
        return normalizedServer + (login.getEndpoint().startsWith("/") ? login.getEndpoint() : "/" + login.getEndpoint());
    }

    private Map<String, String> fixedHeaders(AuthenticationInfo auth) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (Header fixedHeader : headers(auth.getFixedHeaders())) {
            headers.put(fixedHeader.getName(), fixedHeader.getValue());
        }
        return headers;
    }

    private List<Header> headers(List<Header> headers) {
        return headers == null ? List.of() : headers;
    }

    private boolean refreshIntervalElapsed(long lastRefreshMillis) {
        int refreshInterval = authArguments.getAuthRefreshInterval();
        return refreshInterval > 0 && (System.currentTimeMillis() - lastRefreshMillis) / 1000 >= refreshInterval;
    }

    /**
     * Adds WFC auth query params to the supplied URL.
     *
     * @param url          starting URL
     * @param okHttpClient HTTP client to use for dynamic login
     * @return URL with WFC auth query params applied
     */
    public String applyQueryParams(String url, OkHttpClient okHttpClient) {
        return applyQueryParams(url, okHttpClient, "", "");
    }

    /**
     * Adds WFC auth query params to the supplied URL for the specified operation.
     *
     * @param url          starting URL
     * @param okHttpClient HTTP client to use for dynamic login
     * @param path         contract path
     * @param method       HTTP method
     * @return URL with WFC auth query params applied
     */
    public String applyQueryParams(String url, OkHttpClient okHttpClient, String path, String method) {
        return applyQueryParamsToUrl(url, getQueryParams(okHttpClient, path, method));
    }

    private static String applyQueryParamsToUrl(String url, Map<String, String> queryParams) {
        if (queryParams.isEmpty()) {
            return url;
        }

        HttpUrl.Builder builder = HttpUrl.get(url).newBuilder();
        queryParams.forEach(builder::setQueryParameter);
        return builder.build().toString();
    }
}
