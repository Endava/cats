package com.endava.cats.auth.session;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.util.KeyValuePair;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Bounded per-run ledger of access-control outcomes grouped by {@code (operation, identity)}.
 */
@Singleton
public class AccessOutcomeLedger {
    static final int MAX_OPERATIONS = 512;
    static final int MAX_IDENTITIES_PER_OPERATION = 4;
    static final int MAX_BODY_LENGTH = 32_768;
    static final int MAX_URL_LENGTH = 2_048;

    private final Map<Operation, Map<Identity, IdentityRecord>> ledger = new LinkedHashMap<>();
    private long generation;

    public enum StatusClass {
        TWO_XX,
        UNAUTHORIZED,
        FORBIDDEN,
        NOT_FOUND,
        OTHER;

        public static StatusClass of(int statusCode) {
            if (ResponseCodeFamily.is2xxCode(statusCode)) {
                return TWO_XX;
            }
            return switch (statusCode) {
                case 401 -> UNAUTHORIZED;
                case 403 -> FORBIDDEN;
                case 404 -> NOT_FOUND;
                default -> OTHER;
            };
        }
    }

    public sealed interface Identity permits Identity.Identified, Identity.Anonymous, Identity.Tampered {
        record Identified(String name) implements Identity {
            public Identified {
                name = StringUtils.isBlank(name) ? "headers" : name.trim();
            }

            @Override
            public String label() {
                return name;
            }
        }

        record Anonymous() implements Identity {
            private static final Anonymous INSTANCE = new Anonymous();

            @Override
            public String label() {
                return "anonymous";
            }
        }

        record Tampered() implements Identity {
            private static final Tampered INSTANCE = new Tampered();

            @Override
            public String label() {
                return "tampered";
            }
        }

        String label();

        default boolean isIdentified() {
            return this instanceof Identified;
        }

        default boolean isAnonymous() {
            return this instanceof Anonymous;
        }

        default boolean isTampered() {
            return this instanceof Tampered;
        }

        static Identity identified(String name) {
            return new Identified(name);
        }

        static Identity anonymous() {
            return Anonymous.INSTANCE;
        }

        static Identity tampered() {
            return Tampered.INSTANCE;
        }
    }

    public record Operation(String contractPath, HttpMethod method) {
        @Override
        public String toString() {
            return method + " " + contractPath;
        }
    }

    public record Snapshot(Operation operation,
                           Identity identity,
                           int statusCode,
                           String url,
                           List<KeyValuePair<String, Object>> headers,
                           String body,
                           String pathParamsPayload,
                           Map<String, String> pathParamValues,
                           boolean unmodified,
                           long timestampMillis) {
        public Snapshot {
            headers = headers == null ? List.of() : List.copyOf(headers);
            pathParamValues = pathParamValues == null ? Map.of() : Map.copyOf(pathParamValues);
        }
    }

    public record Observation(Operation operation,
                              Identity identity,
                              int statusCode,
                              String url,
                              List<KeyValuePair<String, Object>> headers,
                              String body,
                              String pathParamsPayload,
                              Map<String, String> pathParamValues,
                              boolean unmodified,
                              long timestampMillis) {
    }

    private static final class IdentityRecord {
        private final EnumMap<StatusClass, Integer> counts = new EnumMap<>(StatusClass.class);
        private final EnumMap<StatusClass, Snapshot> snapshots = new EnumMap<>(StatusClass.class);

        void increment(StatusClass statusClass) {
            counts.merge(statusClass, 1, Integer::sum);
        }

        int count(StatusClass statusClass) {
            return counts.getOrDefault(statusClass, 0);
        }

        boolean hasAuthRejection() {
            return count(StatusClass.UNAUTHORIZED) > 0 || count(StatusClass.FORBIDDEN) > 0;
        }

        boolean hasSuccess() {
            return count(StatusClass.TWO_XX) > 0;
        }

        Optional<Snapshot> snapshot(StatusClass statusClass) {
            return Optional.ofNullable(snapshots.get(statusClass));
        }

        void storeSnapshotIfEligible(StatusClass statusClass, Snapshot candidate, Map<String, String> forbiddenPathValues) {
            if (statusClass == StatusClass.OTHER) {
                return;
            }
            Snapshot existing = snapshots.get(statusClass);
            if (existing == null || shouldReplaceSnapshot(statusClass, existing, candidate, forbiddenPathValues)) {
                snapshots.put(statusClass, candidate);
            }
        }

        private static boolean shouldReplaceSnapshot(StatusClass statusClass, Snapshot existing, Snapshot candidate,
                                                     Map<String, String> forbiddenPathValues) {
            if (statusClass == StatusClass.NOT_FOUND && forbiddenPathValues != null
                    && Objects.equals(existing.pathParamValues(), forbiddenPathValues)
                    && !Objects.equals(candidate.pathParamValues(), forbiddenPathValues)) {
                return true;
            }
            return !existing.unmodified() && candidate.unmodified();
        }
    }

    public synchronized void record(Observation observation) {
        if (!isRecordable(observation)) {
            return;
        }
        Map<Identity, IdentityRecord> byIdentity = operationBucket(observation.operation());
        if (byIdentity == null) {
            return;
        }
        IdentityRecord record = identityBucket(byIdentity, observation.identity());
        if (record == null) {
            return;
        }
        StatusClass statusClass = StatusClass.of(observation.statusCode());
        record.increment(statusClass);
        if (withinSnapshotBounds(observation)) {
            Map<String, String> forbiddenPathValues = forbiddenPathValues(byIdentity, observation.identity());
            record.storeSnapshotIfEligible(statusClass, toSnapshot(observation), forbiddenPathValues);
        }
    }

    public synchronized Optional<Snapshot> first(Operation op, Identity identity, StatusClass statusClass) {
        if (op == null || identity == null || statusClass == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(ledger.get(op))
                .map(byIdentity -> byIdentity.get(identity))
                .flatMap(record -> record.snapshot(statusClass));
    }

    public synchronized boolean isProvenProtected(Operation op) {
        if (op == null) {
            return false;
        }
        Map<Identity, IdentityRecord> byIdentity = ledger.get(op);
        return byIdentity != null && byIdentity.values().stream().anyMatch(IdentityRecord::hasAuthRejection);
    }

    public synchronized Set<Operation> successfulFor(Identity identity) {
        if (identity == null || identity.isTampered()) {
            return Set.of();
        }
        Set<Operation> ops = new LinkedHashSet<>();
        ledger.forEach((op, byIdentity) -> {
            IdentityRecord record = byIdentity.get(identity);
            if (record != null && record.hasSuccess()) {
                ops.add(op);
            }
        });
        return Set.copyOf(ops);
    }

    public synchronized Set<Identity.Identified> identifiedUsers() {
        Set<Identity.Identified> users = new LinkedHashSet<>();
        ledger.values().forEach(byIdentity -> byIdentity.keySet().stream()
                .filter(Identity.Identified.class::isInstance)
                .map(Identity.Identified.class::cast)
                .forEach(users::add));
        return Set.copyOf(users);
    }

    public synchronized List<Snapshot> snapshotsFor(Operation op, StatusClass statusClass) {
        if (op == null || statusClass == null) {
            return List.of();
        }
        Map<Identity, IdentityRecord> byIdentity = ledger.get(op);
        if (byIdentity == null) {
            return List.of();
        }
        return byIdentity.values().stream()
                .map(record -> record.snapshot(statusClass))
                .flatMap(Optional::stream)
                .toList();
    }

    public synchronized int count(Operation op, Identity identity, StatusClass statusClass) {
        if (op == null || identity == null || statusClass == null) {
            return 0;
        }
        return Optional.ofNullable(ledger.get(op))
                .map(byIdentity -> byIdentity.get(identity))
                .map(record -> record.count(statusClass))
                .orElse(0);
    }

    public synchronized long generation() {
        return generation;
    }

    public synchronized void clear() {
        ledger.clear();
        generation++;
    }

    private Map<Identity, IdentityRecord> operationBucket(Operation operation) {
        Map<Identity, IdentityRecord> existing = ledger.get(operation);
        if (existing != null) {
            return existing;
        }
        if (ledger.size() >= MAX_OPERATIONS) {
            return null;
        }
        Map<Identity, IdentityRecord> created = new LinkedHashMap<>();
        ledger.put(operation, created);
        return created;
    }

    private static IdentityRecord identityBucket(Map<Identity, IdentityRecord> byIdentity, Identity identity) {
        IdentityRecord existing = byIdentity.get(identity);
        if (existing != null) {
            return existing;
        }
        if (byIdentity.size() >= MAX_IDENTITIES_PER_OPERATION) {
            return null;
        }
        IdentityRecord created = new IdentityRecord();
        byIdentity.put(identity, created);
        return created;
    }

    private static Map<String, String> forbiddenPathValues(Map<Identity, IdentityRecord> byIdentity, Identity identity) {
        return Optional.ofNullable(byIdentity.get(identity))
                .flatMap(record -> record.snapshot(StatusClass.FORBIDDEN))
                .map(Snapshot::pathParamValues)
                .orElse(null);
    }

    private static boolean isRecordable(Observation observation) {
        return observation != null
                && observation.identity() != null
                && !observation.identity().isTampered()
                && observation.operation() != null
                && StringUtils.isNotBlank(observation.operation().contractPath())
                && observation.operation().method() != null
                && observation.operation().method() != HttpMethod.OPTIONS;
    }

    private static boolean withinSnapshotBounds(Observation observation) {
        return StringUtils.isNotBlank(observation.url())
                && observation.url().length() <= MAX_URL_LENGTH
                && (observation.body() == null || observation.body().length() <= MAX_BODY_LENGTH)
                && (observation.pathParamsPayload() == null || observation.pathParamsPayload().length() <= MAX_BODY_LENGTH);
    }

    private static Snapshot toSnapshot(Observation observation) {
        return new Snapshot(
                observation.operation(),
                observation.identity(),
                observation.statusCode(),
                observation.url(),
                observation.headers(),
                observation.body(),
                observation.pathParamsPayload(),
                observation.pathParamValues(),
                observation.unmodified(),
                observation.timestampMillis());
    }
}
