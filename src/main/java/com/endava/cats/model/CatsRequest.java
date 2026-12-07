package com.endava.cats.model;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.ann.Exclude;
import com.endava.cats.util.KeyValuePair;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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

    @Builder.Default
    String timestamp = DateTimeFormatter.RFC_1123_DATE_TIME.format(OffsetDateTime.now(ZoneId.of("UTC")));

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
        boolean hasBody = !omitRequestBody && (HttpMethod.requiresBody(method) || sendBody);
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
     * Returns the full wire-equivalent URL for display, HAR export, and curl reproducers, combining
     * the scheme/authority of {@link #url} with {@link #rawRequestTarget} when present.
     */
    public String effectiveUrl() {
        String fallbackUrl = Optional.ofNullable(url).orElse("");
        if (StringUtils.isBlank(rawRequestTarget)) {
            return fallbackUrl;
        }
        if (rawRequestTarget.startsWith("http://") || rawRequestTarget.startsWith("https://")) {
            return rawRequestTarget;
        }
        String origin = extractOrigin(fallbackUrl);
        if (origin.isEmpty()) {
            return rawRequestTarget;
        }
        return rawRequestTarget.startsWith("/") ? origin + rawRequestTarget : origin + "/" + rawRequestTarget;
    }

    private static String extractOrigin(String fullUrl) {
        int schemeEnd = fullUrl.indexOf("://");
        if (schemeEnd < 0) {
            return "";
        }
        int authorityStart = schemeEnd + 3;
        int pathStart = fullUrl.indexOf('/', authorityStart);
        int queryStart = fullUrl.indexOf('?', authorityStart);
        int end = pathStart >= 0 && queryStart >= 0 ? Math.min(pathStart, queryStart)
                : Math.max(pathStart, queryStart);
        return end < 0 ? fullUrl : fullUrl.substring(0, end);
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
