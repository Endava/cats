package com.endava.cats.config;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe ambient holder for the active {@link FingerprintingConfig}.
 * <p>
 * CLI runs activate the project configuration via {@link #setProcessDefault(FingerprintingConfig)} (visible across all
 * threads and always reset at run exit). Single-threaded programmatic callers and tests can apply an isolated
 * thread-local override with {@code try (var _ = FingerprintingContext.use(config)) { ... }}.
 */
public final class FingerprintingContext {
    private static final AtomicReference<FingerprintingConfig> PROCESS_DEFAULT = new AtomicReference<>(FingerprintingConfig.EMPTY);
    private static final ThreadLocal<FingerprintingConfig> SCOPED = new ThreadLocal<>();

    private FingerprintingContext() {
    }

    /**
     * Returns the effective fingerprinting configuration for the current thread.
     *
     * @return the thread override when active, otherwise the process default (never {@code null})
     */
    public static FingerprintingConfig current() {
        FingerprintingConfig scoped = SCOPED.get();
        return scoped != null ? scoped : PROCESS_DEFAULT.get();
    }

    /**
     * Sets the process-wide default configuration for the active CLI execution.
     *
     * @param config the configuration to activate, or {@code null} to clear
     */
    public static void setProcessDefault(FingerprintingConfig config) {
        PROCESS_DEFAULT.set(config == null ? FingerprintingConfig.EMPTY : config);
    }

    /**
     * Restores the process-wide default configuration to {@link FingerprintingConfig#EMPTY}.
     */
    public static void resetProcessDefault() {
        PROCESS_DEFAULT.set(FingerprintingConfig.EMPTY);
    }

    /**
     * Activates the given configuration on the current thread until the returned {@link Scope} is closed.
     *
     * @param config the configuration to activate, or {@code null} for {@link FingerprintingConfig#EMPTY}
     * @return a scope handle restoring the prior thread configuration on {@link Scope#close()}
     */
    public static Scope use(FingerprintingConfig config) {
        FingerprintingConfig previous = SCOPED.get();
        SCOPED.set(config == null ? FingerprintingConfig.EMPTY : config);
        return () -> restore(previous);
    }

    /**
     * Activates the fingerprinting configuration of the given project config on the current thread when present and
     * non-empty; otherwise returns a no-op scope.
     *
     * @param projectConfig the project configuration, possibly {@code null}
     * @return a scope handle restoring the prior thread configuration on {@link Scope#close()}
     */
    public static Scope useIfPresent(CatsProjectConfig projectConfig) {
        if (projectConfig == null || projectConfig.fingerprinting().isEmpty()) {
            return () -> {
            };
        }
        return use(projectConfig.fingerprinting());
    }

    private static void restore(FingerprintingConfig previous) {
        if (previous == null) {
            SCOPED.remove();
        } else {
            SCOPED.set(previous);
        }
    }

    /**
     * Auto-closeable scope handle that does not throw checked exceptions.
     */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
