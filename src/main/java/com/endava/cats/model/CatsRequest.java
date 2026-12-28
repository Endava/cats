package com.endava.cats.model;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.ann.Exclude;
import com.endava.cats.util.KeyValuePair;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Model class used to stored request details.
 */
@Getter
@Setter
@Builder(toBuilder = true)
public class CatsRequest {
    private static final Pattern MASKED_PLACEHOLDER = Pattern.compile("\\$\\$([A-Za-z_]\\w*)");

    List<KeyValuePair<String, Object>> headers;
    String payload;
    String encodedBody;
    String httpMethod;
    String url;
    String rawRequestTarget;
    boolean sendBody;
    boolean omitRequestBody;
    boolean preserveContentType;
    @Exclude
    boolean expectsRateLimit;
    boolean redirectOnlyOperation;
    int maxRedirects;

    @Builder.Default
    String timestamp = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS));

    /**
     * Creates an empty CatsRequest with placeholder values.
     * The generated request has an empty JSON payload, an undefined HTTP method ("####"),
     * an undefined URL ("####"), and an empty list of headers.
     *
     * @return An empty CatsRequest instance.
     */
    public static CatsRequest empty() {
        CatsRequest request = CatsRequest.builder().build();
        request.payload = "{}";
        request.httpMethod = "####";
        request.url = "####";
        request.headers = Collections.emptyList();
        return request;
    }

    /**
     * Formats this request as a shell-escaped single-line {@code curl} command. Placeholder requests that were never
     * sent over HTTP (e.g. contract linter results, whose method is {@code N/A} or {@code ####}) yield an empty string.
     */
    public String toCurlCommand() {
        return HttpMethod.fromString(httpMethod).map(this::toCurlCommand).orElse("");
    }

    private String toCurlCommand(HttpMethod method) {
        boolean hasBody = sendsBody(method);
        boolean binaryBody = hasBody && StringUtils.isNotBlank(encodedBody);
        StringBuilder cmd = new StringBuilder();
        if (binaryBody) {
            cmd.append("printf '%s' ").append(shellQuote(encodedBody)).append(" | base64 --decode | ");
        }
        cmd.append("curl -i");
        if (StringUtils.isNotBlank(rawRequestTarget)) {
            cmd.append(" --path-as-is");
        }
        cmd.append(" -X ").append(httpMethod);
        for (KeyValuePair<String, Object> header : Optional.ofNullable(headers).orElse(Collections.emptyList())) {
            if (StringUtils.isNotBlank(header.getKey())) {
                cmd.append(" -H ").append(shellQuote(header.getKey() + ": " + header.getValue()));
            }
        }
        if (binaryBody) {
            cmd.append(" --data-binary @-");
        } else if (StringUtils.isNotBlank(payload) && hasBody) {
            cmd.append(" -d ").append(shellQuote(payload));
        }
        cmd.append(" ").append(shellQuote(effectiveUrl()));
        return cmd.toString();
    }

    /**
     * Checks if the payload was sent as the body of the request. It holds the path and query parameters of requests without a body.
     *
     * @return true if the request had a body
     */
    public boolean sendsBody() {
        return HttpMethod.fromString(httpMethod).filter(this::sendsBody).isPresent();
    }

    private boolean sendsBody(HttpMethod method) {
        return !omitRequestBody && (HttpMethod.requiresBody(method) || sendBody);
    }

    /**
     * Returns the decoded size of the binary body embedded by {@link #toCurlCommand()}.
     *
     * @return the size in bytes, or {@code 0} when the command carries no binary body
     */
    public long binaryBodySize() {
        boolean binaryBody = StringUtils.isNotBlank(encodedBody) && HttpMethod.fromString(httpMethod).filter(this::sendsBody).isPresent();
        return binaryBody ? encodedBody.length() / 4 * 3L - StringUtils.countMatches(StringUtils.right(encodedBody, 2), '=') : 0;
    }

    /**
     * Returns the full wire-equivalent URL for display, HAR export, and curl reproducers, combining
     * the scheme/authority of {@link #url} with {@link #rawRequestTarget} when present.
     */
    public String effectiveUrl() {
        String fallbackUrl = Optional.ofNullable(url).orElse("");
        if (StringUtils.isBlank(rawRequestTarget)) {
            return fallbackUrl;
        }
        if (isAbsoluteHttpUrl(rawRequestTarget)) {
            return rawRequestTarget;
        }
        String origin = extractOrigin(fallbackUrl);
        if (origin.isEmpty()) {
            return rawRequestTarget;
        }
        return rawRequestTarget.startsWith("/") ? origin + rawRequestTarget : origin + "/" + rawRequestTarget;
    }

    /**
     * Rewrites {@code rawTarget} from {@code oldServer} to {@code newServer} without normalizing raw path segments
     * such as {@code ..}, {@code %2e%2e}, {@code //}, or matrix parameters.
     */
    public static String rewriteRawRequestTarget(String rawTarget, String oldServer, String newServer) {
        String normalizedOld = stripTrailingSlashes(oldServer);
        String normalizedNew = stripTrailingSlashes(newServer);
        if (StringUtils.isBlank(rawTarget) || "*".equals(rawTarget.trim()) || normalizedNew.isEmpty()) {
            return rawTarget;
        }
        String oldBasePath = extractBasePath(normalizedOld);
        String newBasePath = extractBasePath(normalizedNew);
        if (isAbsoluteHttpUrl(rawTarget)) {
            return rewriteAbsoluteRawTarget(rawTarget, normalizedOld, normalizedNew, oldBasePath, newBasePath);
        }
        return rewriteTargetPath(rawTarget, oldBasePath, newBasePath);
    }

    static boolean isAbsoluteHttpUrl(String value) {
        return Strings.CI.startsWithAny(value, "http://", "https://");
    }

    static String stripTrailingSlashes(String value) {
        return StringUtils.isBlank(value) ? "" : StringUtils.stripEnd(value.trim(), "/");
    }

    static boolean matchesServerPrefix(String value, String prefix) {
        if (value == null || prefix.isEmpty() || !value.startsWith(prefix)) {
            return false;
        }
        if (value.length() == prefix.length()) {
            return true;
        }
        char next = value.charAt(prefix.length());
        boolean hasPathSegment = !isAbsoluteHttpUrl(prefix) || !extractBasePath(prefix).isEmpty();
        return next == '/' || next == '?' || next == '#' || (hasPathSegment && next == ';');
    }

    static String extractOrigin(String fullUrl) {
        if (StringUtils.isBlank(fullUrl)) {
            return "";
        }
        int schemeEnd = fullUrl.indexOf("://");
        if (schemeEnd < 0) {
            return "";
        }
        int authorityStart = schemeEnd + 3;
        int end = firstDelimiterIndex(fullUrl, authorityStart);
        return end < 0 ? fullUrl : fullUrl.substring(0, end);
    }

    static String extractBasePath(String serverUrl) {
        if (StringUtils.isBlank(serverUrl)) {
            return "";
        }
        String origin = extractOrigin(serverUrl);
        if (origin.isEmpty()) {
            return "";
        }
        String remainder = serverUrl.substring(origin.length());
        int queryOrFragment = StringUtils.indexOfAny(remainder, '?', '#');
        String path = queryOrFragment >= 0 ? remainder.substring(0, queryOrFragment) : remainder;
        return stripTrailingSlashes(path);
    }

    static String rewriteTargetPath(String target, String oldBasePath, String newBasePath) {
        String stripped = stripBasePath(target, oldBasePath);
        if (newBasePath.isEmpty()) {
            return needsLeadingSlash(stripped) ? "/" + stripped : stripped;
        }
        if (stripped.isEmpty() || stripped.startsWith("/") || startsWithSuffixDelimiter(stripped)) {
            return newBasePath + stripped;
        }
        return newBasePath + "/" + stripped;
    }

    private static String rewriteAbsoluteRawTarget(String rawTarget, String oldServer, String newServer,
                                                   String oldBasePath, String newBasePath) {
        if (!oldServer.isEmpty() && matchesServerPrefix(rawTarget, oldServer)) {
            String suffix = rawTarget.substring(oldServer.length());
            return formatAbsoluteResult(newServer, newBasePath, suffix);
        }
        String rawOrigin = extractOrigin(rawTarget);
        String newOrigin = extractOrigin(newServer);
        if (rawOrigin.isEmpty() || newOrigin.isEmpty()) {
            return rawTarget;
        }
        String tail = rawTarget.substring(rawOrigin.length());
        return newOrigin + rewriteTargetPath(tail, oldBasePath, newBasePath);
    }

    static String formatAbsoluteResult(String newServer, String newBasePath, String suffix) {
        if (newBasePath.isEmpty() && needsLeadingSlash(suffix)) {
            return newServer + "/" + suffix;
        }
        return newServer + suffix;
    }

    private static boolean needsLeadingSlash(String suffix) {
        return suffix.isEmpty() || startsWithSuffixDelimiter(suffix);
    }

    private static boolean startsWithSuffixDelimiter(String value) {
        return value.startsWith(";") || value.startsWith("?") || value.startsWith("#");
    }

    private static String stripBasePath(String target, String oldBasePath) {
        if (oldBasePath.isEmpty() || !matchesServerPrefix(target, oldBasePath)) {
            return target;
        }
        return target.substring(oldBasePath.length());
    }

    private static int firstDelimiterIndex(String value, int fromIndex) {
        for (int i = fromIndex; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '/' || ch == '?' || ch == '#') {
                return i;
            }
        }
        return -1;
    }

    /**
     * Single-quotes {@code value} for POSIX shells while expanding masked {@code $$VAR} report placeholders as
     * {@code "${VAR}"}, so reproducers read secrets from the environment instead of sending the literal placeholder.
     */
    private static String shellQuote(String value) {
        String escaped = value.replace("'", "'\\''");
        return "'" + MASKED_PLACEHOLDER.matcher(escaped).replaceAll("'\"\\${$1}\"'") + "'";
    }
}
