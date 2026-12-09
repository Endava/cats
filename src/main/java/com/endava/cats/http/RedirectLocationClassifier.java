package com.endava.cats.http;

import okhttp3.HttpUrl;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies HTTP {@code Location} redirect targets into actionable categories for reporting,
 * baseline matching, smoke diagnostics, and triage.
 */
public final class RedirectLocationClassifier {
    private static final Pattern AUTH_PATH_SEGMENT = Pattern.compile(
            "(?i)(?:^|/)(?:login|signin|sign-in|log-in|auth|oauth2?|sso|saml|oidc|authenticate)(?:[/.?;-]|$)");
    private static final Pattern URI_SCHEME = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*):");

    private RedirectLocationClassifier() {
    }

    /**
     * Checks whether the supplied {@code Location} header value points to a login or authentication endpoint.
     *
     * @param location raw or masked {@code Location} header value
     * @return {@code true} if the path contains a standard login/authentication segment
     */
    public static boolean isAuthRedirectLocation(String location) {
        if (location == null || location.isBlank()) {
            return false;
        }
        String path = extractPath(location.trim());
        return AUTH_PATH_SEGMENT.matcher(path).find();
    }

    /**
     * Checks whether {@code location} redirects solely by adding or removing a trailing slash on the same origin.
     *
     * @param requestUrl original request URL
     * @param location   raw {@code Location} header value
     * @return {@code true} for trailing-slash canonicalization redirects
     */
    public static boolean isTrailingSlashRedirect(String requestUrl, String location) {
        ResolvedPair pair = resolvePair(requestUrl, location);
        if (pair == null || !isSameOrigin(pair.from(), pair.to())) {
            return false;
        }
        String fromPath = nonNullPath(pair.from());
        String toPath = nonNullPath(pair.to());
        return (!fromPath.endsWith("/") && (fromPath + "/").equals(toPath))
                || (!toPath.endsWith("/") && (toPath + "/").equals(fromPath));
    }

    /**
     * Checks whether {@code location} is a same-host {@code http -> https} scheme upgrade redirect.
     *
     * @param requestUrl original request URL
     * @param location   raw {@code Location} header value
     * @return {@code true} for an {@code http -> https} upgrade on the same host
     */
    public static boolean isSchemeUpgradeRedirect(String requestUrl, String location) {
        ResolvedPair pair = resolvePair(requestUrl, location);
        if (pair == null || pair.from().getHost() == null || pair.to().getHost() == null) {
            return false;
        }
        return "http".equalsIgnoreCase(pair.from().getScheme())
                && "https".equalsIgnoreCase(pair.to().getScheme())
                && pair.from().getHost().equalsIgnoreCase(pair.to().getHost());
    }

    /**
     * Checks whether {@code location} targets a different origin, a non-HTTP(S) scheme, or downgrades HTTPS to HTTP.
     *
     * @param requestUrl original request URL
     * @param location   raw {@code Location} header value
     * @return {@code true} when the redirect leaves the origin or downgrades TLS
     */
    public static boolean isCrossOriginOrDowngrade(String requestUrl, String location) {
        if (location == null || location.isBlank()) {
            return false;
        }
        String trimmed = location.trim();
        if (hasNonHttpScheme(trimmed)) {
            return true;
        }
        ResolvedPair pair = resolvePair(requestUrl, trimmed);
        if (pair == null || pair.from().getHost() == null || pair.to().getHost() == null) {
            return false;
        }
        if (!pair.from().getHost().equalsIgnoreCase(pair.to().getHost())) {
            return true;
        }
        if ("https".equalsIgnoreCase(pair.from().getScheme()) && "http".equalsIgnoreCase(pair.to().getScheme())) {
            return true;
        }
        if (pair.from().getScheme().equalsIgnoreCase(pair.to().getScheme())) {
            return effectivePort(pair.from()) != effectivePort(pair.to());
        }
        return !(effectivePort(pair.from()) == 80 && effectivePort(pair.to()) == 443);
    }

    /**
     * Normalizes a {@code Location} target into a stable signature token (scheme/host if absolute + path, without query/fragment)
     * for baseline redirect matching.
     *
     * @param location raw {@code Location} header value
     * @return stable signature token, or empty string when blank
     */
    public static String normalizeSignatureKey(String location) {
        if (location == null || location.isBlank()) {
            return "";
        }
        String trimmed = location.trim();
        try {
            URI uri = URI.create(trimmed);
            String path = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
            if (uri.getHost() != null) {
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT) + "://";
                return "redirect:" + scheme + uri.getHost().toLowerCase(Locale.ROOT) + path;
            }
            return "redirect:" + path;
        } catch (IllegalArgumentException _) {
            int cut = findQueryOrFragment(trimmed);
            return "redirect:" + (cut >= 0 ? trimmed.substring(0, cut) : trimmed);
        }
    }

    private static String extractPath(String location) {
        try {
            URI uri = URI.create(location);
            if (uri.getPath() != null && !uri.getPath().isEmpty()) {
                return uri.getPath();
            }
        } catch (IllegalArgumentException _) {
            // Fall back to raw prefix before query/fragment.
        }
        int cut = findQueryOrFragment(location);
        return cut >= 0 ? location.substring(0, cut) : location;
    }

    private static int findQueryOrFragment(String value) {
        int query = value.indexOf('?');
        int fragment = value.indexOf('#');
        if (query < 0) {
            return fragment;
        }
        return fragment < 0 ? query : Math.min(query, fragment);
    }

    private static boolean hasNonHttpScheme(String value) {
        Matcher matcher = URI_SCHEME.matcher(value);
        if (!matcher.find()) {
            return false;
        }
        String scheme = matcher.group(1);
        return !"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme);
    }

    private static ResolvedPair resolvePair(String requestUrl, String location) {
        if (requestUrl == null || requestUrl.isBlank() || location == null || location.isBlank()) {
            return null;
        }
        HttpUrl fromUrl = HttpUrl.parse(requestUrl.trim());
        if (fromUrl == null) {
            return null;
        }
        HttpUrl toUrl = fromUrl.resolve(location.trim());
        if (toUrl == null) {
            return null;
        }
        return new ResolvedPair(fromUrl.uri(), toUrl.uri());
    }

    private static boolean isSameOrigin(URI from, URI to) {
        return from.getScheme() != null && to.getScheme() != null
                && from.getHost() != null && to.getHost() != null
                && from.getScheme().equalsIgnoreCase(to.getScheme())
                && from.getHost().equalsIgnoreCase(to.getHost())
                && effectivePort(from) == effectivePort(to);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static String nonNullPath(URI uri) {
        String path = uri.getRawPath();
        return path == null || path.isEmpty() ? "/" : path;
    }

    private record ResolvedPair(URI from, URI to) {
    }
}
