package com.endava.cats.fuzzer.http;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.AccessOutcomeLedger.Identity;
import com.endava.cats.auth.session.AccessOutcomeLedger.Operation;
import com.endava.cats.auth.session.AccessOutcomeLedger.Snapshot;
import com.endava.cats.auth.session.AccessOutcomeLedger.StatusClass;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.JsonUtils;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import okhttp3.HttpUrl;
import org.apache.commons.lang3.StringUtils;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Shared same-origin replay, session-health, and credential-proof collaborators for access-policy oracle fuzzers.
 */
@Singleton
class AccessPolicySupport {
    private static final Pattern SAFE_RESOURCE_ID = Pattern.compile("[A-Za-z0-9._:@+-]{1,128}");
    private static final Pattern UUID_PATTERN = Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern DIGITS_PATTERN = Pattern.compile("\\d+");
    private static final String CANARY_UUID = "00000000-0000-4000-8000-000000009f3a";
    private static final String CANARY_ALT_UUID = "00000000-0000-4000-8000-000000004b7c";
    private static final String CANARY_NUMERIC = "999999991";
    private static final String CANARY_ALT_NUMERIC = "999999992";
    private static final String CANARY_STRING = "cats-nonexistent-9f3a";
    private static final String CANARY_ALT_STRING = "cats-nonexistent-4b7c";

    private final AccessOutcomeLedger ledger;
    private final SessionHealthMonitor sessionHealthMonitor;
    private final WfcAuthProvider wfcAuthProvider;
    private final ApiArguments apiArguments;
    private final FilesArguments filesArguments;
    private final ServiceCaller serviceCaller;

    @Inject
    AccessPolicySupport(AccessOutcomeLedger ledger, SessionHealthMonitor sessionHealthMonitor,
                        WfcAuthProvider wfcAuthProvider, ApiArguments apiArguments,
                        FilesArguments filesArguments, ServiceCaller serviceCaller) {
        this.ledger = ledger;
        this.sessionHealthMonitor = sessionHealthMonitor;
        this.wfcAuthProvider = wfcAuthProvider;
        this.apiArguments = apiArguments;
        this.filesArguments = filesArguments;
        this.serviceCaller = serviceCaller;
    }

    record ReplayTarget(Snapshot snapshot, String relativePath) {
    }

    record ReplayReporting(ResponseCodeFamily expectedCode, String scenario, BiConsumer<CatsResponse, FuzzingData> processor) {
        private static final ReplayReporting NONE = new ReplayReporting(null, null, null);
    }

    AccessOutcomeLedger ledger() {
        return ledger;
    }

    ApiArguments apiArguments() {
        return apiArguments;
    }

    boolean isMultiIdentityEnabled() {
        return wfcAuthProvider != null && wfcAuthProvider.isMultiIdentityEnabled();
    }

    boolean hasMultipleActiveIdentities() {
        return wfcAuthProvider != null
                && (wfcAuthProvider.isMultiIdentityEnabled() || wfcAuthProvider.hasMultipleActiveIdentities());
    }

    List<String> secondaryIdentities() {
        return wfcAuthProvider == null ? List.of() : wfcAuthProvider.getSecondaryIdentityNames();
    }

    Optional<String> findAlternativeHealthyIdentity(String collectionPath) {
        if (wfcAuthProvider == null) {
            return Optional.empty();
        }
        if (wfcAuthProvider.isMultiIdentityEnabled()) {
            return wfcAuthProvider.getSecondaryIdentityNames().stream()
                    .filter(this::isSessionHealthy)
                    .findFirst();
        }
        if (!wfcAuthProvider.hasMultipleActiveIdentities()) {
            return Optional.empty();
        }
        String creator = resolveCreatorIdentity(collectionPath);
        return wfcAuthProvider.getAlternativeIdentityNames(creator).stream()
                .filter(this::isSessionHealthy)
                .findFirst();
    }

    private String resolveCreatorIdentity(String collectionPath) {
        if (StringUtils.isNotBlank(collectionPath)) {
            Optional<String> fromLedger = ledger.snapshotsFor(new Operation(collectionPath, HttpMethod.POST), StatusClass.TWO_XX)
                    .stream()
                    .map(Snapshot::identity)
                    .filter(Identity.Identified.class::isInstance)
                    .map(Identity::label)
                    .findFirst();
            if (fromLedger.isPresent()) {
                return fromLedger.get();
            }
            String activeForPost = wfcAuthProvider.getActiveEntryName(collectionPath, HttpMethod.POST.name());
            if (StringUtils.isNotBlank(activeForPost)) {
                return activeForPost;
            }
        }
        return wfcAuthProvider.getPrimaryIdentityName();
    }

    void requestReauthenticationIfWfc(String identityName) {
        String wfcIdentity = wfcIdentityOrNull(identityName);
        if (wfcIdentity != null) {
            wfcAuthProvider.requestReauthentication(wfcIdentity);
        }
    }

    AuthenticationTargets resolveAuthenticationTargets(FuzzingData data) {
        if (filesArguments == null || serviceCaller == null) {
            return new AuthenticationTargets(Set.of(), authQueryParamNames());
        }
        return AuthenticationTargets.resolve(data, filesArguments, serviceCaller);
    }

    Optional<String> replayRelativePath(String snapshotUrl) {
        Optional<String> baseRelative = ObservedHttpTarget.relativeRequestPath(apiArguments, snapshotUrl);
        if (baseRelative.isEmpty()) {
            return Optional.empty();
        }
        String sanitizedQuery = stripAuthQueryParams(snapshotUrl, authQueryParamNames());
        return Optional.of(sanitizedQuery.isEmpty() ? baseRelative.get() : baseRelative.get() + "?" + sanitizedQuery);
    }

    Optional<ReplayTarget> findProvenValidProof(Operation excludeOp, Identity.Identified identity) {
        return ledger.successfulFor(identity).stream()
                .filter(op -> !op.equals(excludeOp) && ledger.isProvenProtected(op))
                .sorted(Comparator.comparingInt(op -> HttpMethod.isReadOnlyMethod(op.method().name()) ? 0 : 1))
                .map(op -> ledger.first(op, identity, StatusClass.TWO_XX)
                        .flatMap(snap -> replayRelativePath(snap.url()).map(path -> new ReplayTarget(snap, path))))
                .flatMap(Optional::stream)
                .findFirst();
    }

    boolean isSessionHealthy(String identityName) {
        if (sessionHealthMonitor != null && sessionHealthMonitor.isSessionLost(identityName)) {
            return false;
        }
        return wfcAuthProvider == null || !wfcAuthProvider.isEntryDead(identityName);
    }

    String wfcIdentityOrNull(String identityName) {
        if (wfcAuthProvider == null || !wfcAuthProvider.isEnabled() || StringUtils.isBlank(identityName)) {
            return null;
        }
        if ("headers".equals(identityName) && !wfcAuthProvider.hasActiveIdentity(identityName)) {
            return null;
        }
        return identityName;
    }

    boolean isLoginOperation(String path, HttpMethod method) {
        if (wfcAuthProvider != null && wfcAuthProvider.isLoginEndpoint(path, method)) {
            return true;
        }
        if (method != HttpMethod.POST || StringUtils.isBlank(path)) {
            return false;
        }
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith("/login") || lower.endsWith("/signin") || lower.endsWith("/sign-in")
                || lower.endsWith("/authenticate") || lower.endsWith("/oauth/token") || lower.endsWith("/token");
    }

    SimpleExecutorContext authenticatedReplayContext(
            Fuzzer fuzzer, PrettyLogger logger, FuzzingData data, ReplayTarget target, String identityName) {
        return authenticatedReplayContext(fuzzer, logger, data, target, identityName, ReplayReporting.NONE);
    }

    SimpleExecutorContext authenticatedReplayContext(
            Fuzzer fuzzer, PrettyLogger logger, FuzzingData data, ReplayTarget target, String identityName,
            ReplayReporting reporting) {
        Snapshot snapshot = target.snapshot();
        String payload = snapshot.body() == null ? "" : snapshot.body();
        return SimpleExecutorContext.builder()
                .fuzzer(fuzzer)
                .logger(logger)
                .fuzzingData(data)
                .path(target.relativePath())
                .httpMethod(snapshot.operation().method())
                .payload(payload)
                .validJson(payload.isEmpty() || JsonUtils.isValidJson(payload))
                .pathParamsPayload(snapshot.pathParamsPayload())
                .replaceRefData(false)
                .replaceUrlParams(false)
                .identity(wfcIdentityOrNull(identityName))
                .expectedResponseCode(reporting.expectedCode())
                .scenario(reporting.scenario())
                .responseProcessor(reporting.processor())
                .build();
    }

    SimpleExecutorContext anonymousReplayContext(
            Fuzzer fuzzer, PrettyLogger logger, FuzzingData data, ReplayTarget target, AuthenticationTargets auth) {
        return anonymousReplayContext(fuzzer, logger, data, target, auth, ReplayReporting.NONE);
    }

    SimpleExecutorContext anonymousReplayContext(
            Fuzzer fuzzer, PrettyLogger logger, FuzzingData data, ReplayTarget target, AuthenticationTargets auth,
            ReplayReporting reporting) {
        Snapshot snapshot = target.snapshot();
        String payload = snapshot.body() == null ? "" : snapshot.body();
        return SimpleExecutorContext.builder()
                .fuzzer(fuzzer)
                .logger(logger)
                .fuzzingData(data)
                .path(target.relativePath())
                .httpMethod(snapshot.operation().method())
                .payload(payload)
                .validJson(payload.isEmpty() || JsonUtils.isValidJson(payload))
                .pathParamsPayload(snapshot.pathParamsPayload())
                .replaceRefData(false)
                .replaceUrlParams(false)
                .addUserHeaders(false)
                .skippedHeaders(auth.headers())
                .mutationTargets(auth.toMutationTargets())
                .expectedResponseCode(reporting.expectedCode())
                .scenario(reporting.scenario())
                .responseProcessor(reporting.processor())
                .build();
    }

    static boolean isSafeResourceId(String value) {
        return StringUtils.isNotBlank(value) && !value.contains("..") && SAFE_RESOURCE_ID.matcher(value).matches();
    }

    static String synthesizeNonExistentId(String existingId) {
        if (UUID_PATTERN.matcher(existingId).matches()) {
            return CANARY_UUID.equalsIgnoreCase(existingId) ? CANARY_ALT_UUID : CANARY_UUID;
        }
        if (DIGITS_PATTERN.matcher(existingId).matches()) {
            return CANARY_NUMERIC.equals(existingId) ? CANARY_ALT_NUMERIC : CANARY_NUMERIC;
        }
        return CANARY_STRING.equals(existingId) ? CANARY_ALT_STRING : CANARY_STRING;
    }

    private Set<String> authQueryParamNames() {
        return wfcAuthProvider == null ? Set.of() : wfcAuthProvider.getAuthenticationQueryParamNames();
    }

    private static String stripAuthQueryParams(String url, Set<String> authQueryParams) {
        if (url == null || !url.contains("?")) {
            return "";
        }
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null || parsed.querySize() == 0) {
            return "";
        }
        HttpUrl.Builder rebuilt = parsed.newBuilder().query(null);
        Set<String> toStrip = authQueryParams == null ? Set.of() : authQueryParams;
        for (int i = 0; i < parsed.querySize(); i++) {
            String name = parsed.queryParameterName(i);
            if (!toStrip.contains(name)) {
                rebuilt.addQueryParameter(name, parsed.queryParameterValue(i));
            }
        }
        return StringUtils.defaultString(rebuilt.build().encodedQuery());
    }
}
