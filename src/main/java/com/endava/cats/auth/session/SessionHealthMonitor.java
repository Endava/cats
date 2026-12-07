package com.endava.cats.auth.session;

import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Detects mid-run session loss from passive response signals and triggers credential recovery.
 * <p>
 * Only requests sent with untouched credentials, method, and path are observed. A session is considered lost after
 * {@value #MAX_CONSECUTIVE_UNEXPECTED_UNAUTHORIZED} consecutive {@code 401} responses on at least
 * {@value #MIN_DISTINCT_FAILING_OPERATIONS} operations that previously succeeded with the same credentials.
 * When rotating away from a dead credential entry, the last state-changing operation that succeeded before the
 * failure streak is kept quarantined on that entry so it cannot invalidate the replacement entry as well.
 */
@ApplicationScoped
public class SessionHealthMonitor {
    static final int MAX_CONSECUTIVE_UNEXPECTED_UNAUTHORIZED = 3;
    static final int MIN_DISTINCT_FAILING_OPERATIONS = 2;
    static final int MAX_CONSECUTIVE_POST_MUTATION_UNAUTHORIZED = 3;
    static final int MIN_DISTINCT_POST_MUTATION_FAILING_OPERATIONS = 3;
    private static final int UNAUTHORIZED = 401;
    private static final Set<HttpMethod> SAFE_METHODS = Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.TRACE, HttpMethod.OPTIONS);

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(SessionHealthMonitor.class);
    private final WfcAuthProvider wfcAuthProvider;
    private final Map<String, CredentialHealth> healthByCredential = new HashMap<>();
    private final Set<String> lostSessions = new HashSet<>();

    private record Operation(String path, HttpMethod method) {
        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    private static final class CredentialHealth {
        private final Set<Operation> knownGoodOperations = new HashSet<>();
        private final Set<Operation> failingOperations = new HashSet<>();
        private final Set<Operation> postMutationFailingOperations = new HashSet<>();
        private int consecutiveUnexpectedUnauthorized;
        private int consecutivePostMutationUnauthorized;
        private Operation lastSuccessfulMutation;

        private void resetFailures() {
            failingOperations.clear();
            consecutiveUnexpectedUnauthorized = 0;
            postMutationFailingOperations.clear();
            consecutivePostMutationUnauthorized = 0;
        }
    }

    /**
     * Creates the monitor.
     *
     * @param wfcAuthProvider WFC credential provider used for recovery
     */
    @Inject
    public SessionHealthMonitor(WfcAuthProvider wfcAuthProvider) {
        this.wfcAuthProvider = wfcAuthProvider;
    }

    /**
     * Records the outcome of a completed request.
     *
     * @param path              contract path
     * @param method            HTTP method
     * @param statusCode        HTTP response code
     * @param credentialsIntact true when the request carried the configured credentials unmodified
     */
    public synchronized void recordOutcome(String path, HttpMethod method, int statusCode, boolean credentialsIntact) {
        recordOutcome(path, method, statusCode, credentialsIntact, null);
    }

    /**
     * Records the outcome of a completed request for an explicit or active identity.
     *
     * @param path              contract path
     * @param method            HTTP method
     * @param statusCode        HTTP response code
     * @param credentialsIntact true when the request carried the configured credentials unmodified
     * @param explicitIdentity  optional explicit identity name when executing multi-identity probes
     */
    public synchronized void recordOutcome(String path, HttpMethod method, int statusCode, boolean credentialsIntact,
                                           String explicitIdentity) {
        if (!credentialsIntact || method == null || method == HttpMethod.OPTIONS) {
            return;
        }
        String credential = explicitIdentity != null && !explicitIdentity.isBlank()
                ? explicitIdentity
                : wfcAuthProvider.getActiveEntryName(path, method.name());
        CredentialHealth health = healthByCredential.computeIfAbsent(credential, _ -> new CredentialHealth());
        Operation operation = new Operation(path, method);
        if (ResponseCodeFamily.is2xxCode(statusCode)) {
            recordSuccess(credential, health, operation);
        } else if (statusCode == UNAUTHORIZED) {
            recordUnauthorized(credential, health, operation);
        }
    }

    /**
     * Checks whether the session for the supplied identity was reported lost without a subsequent recovery.
     *
     * @param identity identity name (WFC entry name or {@code "headers"})
     * @return true when session loss was reported for this identity
     */
    public synchronized boolean isSessionLost(String identity) {
        if (identity == null || identity.isBlank()) {
            return lostSessions.contains("");
        }
        return lostSessions.contains(identity)
                || ("headers".equals(identity) && lostSessions.contains(""));
    }

    /**
     * Forgets all observations from a previous run.
     */
    public synchronized void reset() {
        healthByCredential.clear();
        lostSessions.clear();
    }

    private void recordSuccess(String credential, CredentialHealth health, Operation operation) {
        health.knownGoodOperations.add(operation);
        health.resetFailures();
        lostSessions.remove(credential);
        wfcAuthProvider.recordSessionHealthy(credential);
        health.lastSuccessfulMutation = SAFE_METHODS.contains(operation.method()) ? null : operation;
    }

    private void recordUnauthorized(String credential, CredentialHealth health, Operation operation) {
        if (health.knownGoodOperations.contains(operation) && recordKnownGoodUnauthorized(health, operation)) {
            triggerSessionLost(credential, health);
            return;
        }
        if (health.lastSuccessfulMutation != null && !operation.equals(health.lastSuccessfulMutation)
                && recordPostMutationUnauthorized(health, operation)) {
            triggerSessionLost(credential, health);
        }
    }

    private static boolean recordKnownGoodUnauthorized(CredentialHealth health, Operation operation) {
        health.consecutiveUnexpectedUnauthorized++;
        health.failingOperations.add(operation);
        return health.consecutiveUnexpectedUnauthorized >= MAX_CONSECUTIVE_UNEXPECTED_UNAUTHORIZED
                && health.failingOperations.size() >= MIN_DISTINCT_FAILING_OPERATIONS;
    }

    private static boolean recordPostMutationUnauthorized(CredentialHealth health, Operation operation) {
        health.consecutivePostMutationUnauthorized++;
        health.postMutationFailingOperations.add(operation);
        return health.consecutivePostMutationUnauthorized >= MAX_CONSECUTIVE_POST_MUTATION_UNAUTHORIZED
                && health.postMutationFailingOperations.size() >= MIN_DISTINCT_POST_MUTATION_FAILING_OPERATIONS;
    }

    private void triggerSessionLost(String credential, CredentialHealth health) {
        Operation suspect = health.lastSuccessfulMutation;
        logger.warning("Session for {} appears invalidated{}",
                credential.isEmpty() ? "the supplied credentials" : "WFC Auth entry " + credential,
                suspect == null ? "" : " after " + suspect + " succeeded");
        health.lastSuccessfulMutation = null;
        health.resetFailures();
        lostSessions.add(credential);
        if (suspect != null) {
            wfcAuthProvider.reportSessionLost(credential, suspect.path(), suspect.method().name());
        } else {
            wfcAuthProvider.reportSessionLost(credential);
        }
    }
}
