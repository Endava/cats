package com.endava.cats.model;

import java.io.Serializable;

/**
 * Represents a single HTTP redirect hop followed by CATS before reaching the final response.
 *
 * @param statusCode the 3xx HTTP status code returned by this hop
 * @param method     the HTTP method used for the request that received the redirect
 * @param fromUrl    the request URL that returned the redirect
 * @param location   the raw {@code Location} header returned by the server
 */
public record RedirectHop(int statusCode, String method, String fromUrl, String location) implements Serializable {

    /**
     * Formats this hop as a concise human-readable arrow expression for reports and TUI output.
     *
     * @return formatted hop summary
     */
    public String format() {
        return "%d %s %s -> %s".formatted(statusCode, method, fromUrl, location);
    }
}
