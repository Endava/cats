package com.endava.cats.logging;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe logging configuration holding active {@link PrettyLevel} visibility and ANSI color settings.
 * Supports both process-wide defaults via an {@link AtomicReference} and per-scope overrides via {@link ScopedValue}.
 */
public final class PrettyLogConfig {
    private static final Snapshot DEFAULT_SNAPSHOT = new Snapshot(EnumSet.allOf(PrettyLevel.class), true);
    private static final AtomicReference<Snapshot> GLOBAL_CONFIG = new AtomicReference<>(DEFAULT_SNAPSHOT);
    private static final ScopedValue<Snapshot> SCOPED_CONFIG = ScopedValue.newInstance();

    private PrettyLogConfig() {
        // Utility holder
    }

    /**
     * Immutable logging configuration snapshot.
     *
     * @param enabledLevels the set of enabled semantic log levels
     * @param colorEnabled  whether ANSI color codes are emitted in prefixes
     */
    public record Snapshot(Set<PrettyLevel> enabledLevels, boolean colorEnabled) {
        public Snapshot {
            enabledLevels = copyToUnmodifiableEnumSet(enabledLevels);
        }

        public boolean isLevelEnabled(PrettyLevel level) {
            return level != null && enabledLevels.contains(level);
        }

        private static Set<PrettyLevel> copyToUnmodifiableEnumSet(Set<PrettyLevel> levels) {
            EnumSet<PrettyLevel> copy = EnumSet.noneOf(PrettyLevel.class);
            if (levels != null) {
                levels.stream().filter(Objects::nonNull).forEach(copy::add);
            }
            return Collections.unmodifiableSet(copy);
        }
    }

    public static Snapshot current() {
        return SCOPED_CONFIG.orElse(GLOBAL_CONFIG.get());
    }

    public static void withScopedConfig(Snapshot snapshot, Runnable action) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Objects.requireNonNull(action, "action must not be null");
        ScopedValue.where(SCOPED_CONFIG, snapshot).run(action);
    }

    public static <T, X extends Throwable> T callWithScopedConfig(
            Snapshot snapshot, ScopedValue.CallableOp<T, X> action) throws X {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Objects.requireNonNull(action, "action must not be null");
        return ScopedValue.where(SCOPED_CONFIG, snapshot).call(action);
    }

    static void enableLevels(PrettyLevel... levels) {
        if (levels == null || levels.length == 0) {
            return;
        }
        Set<PrettyLevel> enabled = EnumSet.noneOf(PrettyLevel.class);
        Arrays.stream(levels).filter(Objects::nonNull).forEach(enabled::add);
        GLOBAL_CONFIG.updateAndGet(current -> new Snapshot(enabled, current.colorEnabled()));
    }

    static void disableLevels(PrettyLevel... levels) {
        if (levels == null || levels.length == 0) {
            return;
        }
        Set<PrettyLevel> toDisable = EnumSet.noneOf(PrettyLevel.class);
        Arrays.stream(levels).filter(Objects::nonNull).forEach(toDisable::add);
        if (toDisable.isEmpty()) {
            return;
        }
        GLOBAL_CONFIG.updateAndGet(current -> {
            EnumSet<PrettyLevel> remaining = EnumSet.noneOf(PrettyLevel.class);
            remaining.addAll(current.enabledLevels());
            remaining.removeAll(toDisable);
            return new Snapshot(remaining, current.colorEnabled());
        });
    }

    static void enableColors() {
        GLOBAL_CONFIG.updateAndGet(current -> new Snapshot(current.enabledLevels(), true));
    }

    static void disableColors() {
        GLOBAL_CONFIG.updateAndGet(current -> new Snapshot(current.enabledLevels(), false));
    }

    static boolean isColorEnabled() {
        return current().colorEnabled();
    }

    static boolean isLevelEnabled(PrettyLevel level) {
        return current().isLevelEnabled(level);
    }
}
