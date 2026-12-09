package com.endava.cats.model;

/**
 * Explains why CATS stopped following a redirect chain when redirect following is enabled.
 */
public enum RedirectStopReason {
    /**
     * Normal completion (either redirects were disabled or the chain ended with a non-redirect response).
     */
    NONE,
    /**
     * Stopped because the {@code Location} target points to a different host, non-default port, non-HTTP(S) scheme,
     * or introduced credentials in the URL.
     */
    CROSS_ORIGIN_BLOCKED,
    /**
     * Stopped because the {@code Location} target attempted an {@code https} to {@code http} protocol downgrade.
     */
    PROTOCOL_DOWNGRADE_BLOCKED,
    /**
     * Stopped because the redirect chain exceeded the configured {@code --maxRedirects} hop budget.
     */
    MAX_REDIRECTS_EXCEEDED,
    /**
     * Stopped because the {@code Location} target repeated a previously visited request URL in the same chain.
     */
    REDIRECT_LOOP;

    /**
     * Whether redirect following stopped due to a loop or hop-limit overflow.
     *
     * @return {@code true} for {@link #MAX_REDIRECTS_EXCEEDED} and {@link #REDIRECT_LOOP}
     */
    public boolean isLimitOrLoop() {
        return this == MAX_REDIRECTS_EXCEEDED || this == REDIRECT_LOOP;
    }

    /**
     * Whether redirect following was stopped by the same-origin or protocol-downgrade security guard.
     *
     * @return {@code true} for {@link #CROSS_ORIGIN_BLOCKED} and {@link #PROTOCOL_DOWNGRADE_BLOCKED}
     */
    public boolean isBlocked() {
        return this == CROSS_ORIGIN_BLOCKED || this == PROTOCOL_DOWNGRADE_BLOCKED;
    }
}
