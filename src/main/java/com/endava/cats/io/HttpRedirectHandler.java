package com.endava.cats.io;

import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.model.RedirectStopReason;
import com.endava.cats.util.HttpHeaders;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes HTTP requests with explicit, bounded, same-origin redirect handling (RFC 9110 section 15.4).
 * <p>
 * OkHttp's built-in redirector is always disabled in CATS so cross-host redirects and custom authentication
 * headers can never leak automatically. When redirect following is enabled ({@code maxRedirects > 0}), this
 * handler follows only same-origin redirects (plus safe {@code http:80 -> https:443} upgrades on the same host),
 * detects loops, enforces the hop cap and overall call timeout, and records every followed hop.
 */
public final class HttpRedirectHandler {
    private static final String LOCATION_HEADER = "Location";
    private static final String HOST_HEADER = "Host";
    private static final String TRANSFER_ENCODING_HEADER = "Transfer-Encoding";
    private static final String CONTENT_LENGTH_HEADER = "Content-Length";
    private static final Pattern URI_SCHEME_PATTERN = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*):");

    private HttpRedirectHandler() {
    }

    @FunctionalInterface
    public interface HopExecutor {
        Response execute(Request request, long remainingTimeoutMillis) throws IOException;
    }

    public record RedirectExecution(Response finalResponse, List<RedirectHop> redirectChain, RedirectStopReason stopReason) {
    }

    /**
     * Wraps an {@link IOException} thrown on a follow-up redirect hop while preserving the hops already completed.
     */
    public static final class RedirectHopException extends IOException {
        private final List<RedirectHop> redirectChain;

        public RedirectHopException(IOException cause, List<RedirectHop> redirectChain) {
            super(cause.getMessage(), cause);
            this.redirectChain = List.copyOf(redirectChain);
        }

        public List<RedirectHop> getRedirectChain() {
            return redirectChain;
        }

        @Override
        public synchronized IOException getCause() {
            return (IOException) super.getCause();
        }
    }

    public static RedirectExecution execute(Request initialRequest, int maxRedirects, long callTimeoutSeconds,
                                            HopExecutor hopExecutor) throws IOException {
        long startNanos = System.nanoTime();
        return execute(initialRequest, maxRedirects, callTimeoutSeconds,
                () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos), _ -> {}, hopExecutor);
    }

    public static RedirectExecution execute(Request initialRequest, int maxRedirects, long callTimeoutSeconds,
                                            LongSupplier elapsedNetworkMillis, LongConsumer addCloseNanos,
                                            HopExecutor hopExecutor) throws IOException {
        long timeoutMillis = callTimeoutSeconds > 0 ? TimeUnit.SECONDS.toMillis(callTimeoutSeconds) : 0L;
        if (maxRedirects <= 0) {
            return new RedirectExecution(hopExecutor.execute(initialRequest, timeoutMillis), List.of(), RedirectStopReason.NONE);
        }
        return followChain(initialRequest, maxRedirects, timeoutMillis, elapsedNetworkMillis, addCloseNanos, hopExecutor);
    }

    private static RedirectExecution followChain(Request initialRequest, int maxRedirects, long timeoutMillis,
                                                 LongSupplier elapsedNetworkMillis, LongConsumer addCloseNanos,
                                                 HopExecutor hopExecutor) throws IOException {
        List<RedirectHop> followedHops = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();
        Request currentRequest = initialRequest;
        visited.add(visitKey(currentRequest.method(), currentRequest.url()));
        Response currentResponse = hopExecutor.execute(currentRequest, remainingMillis(timeoutMillis, elapsedNetworkMillis));

        while (ResponseCodeFamily.isRedirectCode(currentResponse.code())) {
            HopStep step = planNextHop(currentRequest, currentResponse, visited, followedHops.size(), maxRedirects);
            if (step.nextRequest() == null) {
                return new RedirectExecution(currentResponse, List.copyOf(followedHops), step.stopReason());
            }
            long closeStartNanos = System.nanoTime();
            currentResponse.close();
            addCloseNanos.accept(System.nanoTime() - closeStartNanos);
            long remaining;
            try {
                remaining = remainingMillis(timeoutMillis, elapsedNetworkMillis);
            } catch (IOException e) {
                if (!followedHops.isEmpty()) {
                    throw new RedirectHopException(e, followedHops);
                }
                throw e;
            }
            followedHops.add(step.recordedHop());
            try {
                currentRequest = step.nextRequest();
                currentResponse = hopExecutor.execute(currentRequest, remaining);
            } catch (IOException e) {
                throw new RedirectHopException(e, followedHops);
            }
        }
        return new RedirectExecution(currentResponse, List.copyOf(followedHops), RedirectStopReason.NONE);
    }

    private static HopStep planNextHop(Request currentRequest, Response currentResponse, Set<String> visited,
                                       int hopsSoFar, int maxRedirects) {
        String rawLocation = currentResponse.header(LOCATION_HEADER);
        if (StringUtils.isBlank(rawLocation)) {
            return HopStep.stop(RedirectStopReason.NONE);
        }
        String trimmedLocation = rawLocation.trim();
        TargetDecision decision = resolveAllowedTarget(currentRequest.url(), trimmedLocation);
        if (decision.stopReason() != RedirectStopReason.NONE || decision.targetUrl() == null) {
            return HopStep.stop(decision.stopReason());
        }
        Request nextRequest = buildFollowUpRequest(currentRequest, decision.targetUrl(), currentResponse.code());
        if (!visited.add(visitKey(nextRequest.method(), nextRequest.url()))) {
            return HopStep.stop(RedirectStopReason.REDIRECT_LOOP);
        }
        if (hopsSoFar >= maxRedirects) {
            return HopStep.stop(RedirectStopReason.MAX_REDIRECTS_EXCEEDED);
        }
        RedirectHop hop = new RedirectHop(currentResponse.code(), currentRequest.method(),
                currentRequest.url().toString(), trimmedLocation);
        return new HopStep(nextRequest, hop, RedirectStopReason.NONE);
    }

    private static long remainingMillis(long timeoutMillis, LongSupplier elapsedNetworkMillis) throws InterruptedIOException {
        if (timeoutMillis <= 0L) {
            return 0L;
        }
        long remaining = timeoutMillis - Math.max(0L, elapsedNetworkMillis.getAsLong());
        if (remaining <= 0L) {
            throw new InterruptedIOException("timeout");
        }
        return remaining;
    }

    private static TargetDecision resolveAllowedTarget(HttpUrl currentUrl, String rawLocation) {
        HttpUrl resolved = currentUrl.resolve(rawLocation);
        if (resolved == null) {
            return hasNonHttpScheme(rawLocation)
                    ? new TargetDecision(null, RedirectStopReason.CROSS_ORIGIN_BLOCKED)
                    : new TargetDecision(null, RedirectStopReason.NONE);
        }
        RedirectStopReason policyResult = evaluateOriginPolicy(currentUrl, resolved);
        return policyResult == RedirectStopReason.NONE
                ? new TargetDecision(resolved, RedirectStopReason.NONE)
                : new TargetDecision(null, policyResult);
    }

    static RedirectStopReason evaluateOriginPolicy(HttpUrl from, HttpUrl to) {
        if (!from.host().equalsIgnoreCase(to.host()) || introducesUserInfo(from, to)) {
            return RedirectStopReason.CROSS_ORIGIN_BLOCKED;
        }
        if ("https".equalsIgnoreCase(from.scheme()) && "http".equalsIgnoreCase(to.scheme())) {
            return RedirectStopReason.PROTOCOL_DOWNGRADE_BLOCKED;
        }
        if (from.scheme().equalsIgnoreCase(to.scheme())) {
            return from.port() == to.port() ? RedirectStopReason.NONE : RedirectStopReason.CROSS_ORIGIN_BLOCKED;
        }
        boolean safeTlsUpgrade = "http".equalsIgnoreCase(from.scheme()) && "https".equalsIgnoreCase(to.scheme())
                && from.port() == 80 && to.port() == 443;
        return safeTlsUpgrade ? RedirectStopReason.NONE : RedirectStopReason.CROSS_ORIGIN_BLOCKED;
    }

    private static boolean introducesUserInfo(HttpUrl from, HttpUrl to) {
        boolean toHasCreds = !to.username().isEmpty() || !to.password().isEmpty();
        return toHasCreds && (!to.username().equals(from.username()) || !to.password().equals(from.password()));
    }

    private static boolean hasNonHttpScheme(String rawLocation) {
        Matcher matcher = URI_SCHEME_PATTERN.matcher(rawLocation);
        if (!matcher.find()) {
            return false;
        }
        String scheme = matcher.group(1);
        return !"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme);
    }

    static Request buildFollowUpRequest(Request current, HttpUrl targetUrl, int statusCode) {
        String currentMethod = current.method();
        boolean rewriteToGet = shouldRewriteToGet(currentMethod, statusCode);
        String nextMethod = rewriteToGet ? "GET" : currentMethod;
        boolean keepBody = !rewriteToGet && current.body() != null;
        RequestBody nextBody = keepBody ? current.body() : null;
        boolean portChanged = current.url().port() != targetUrl.port();
        Headers nextHeaders = buildNextHeaders(current.headers(), keepBody, portChanged);

        return new Request.Builder()
                .url(targetUrl)
                .headers(nextHeaders)
                .method(nextMethod, nextBody)
                .build();
    }

    /**
     * Matches OkHttp 5.5.0's {@code HttpMethod.redirectsToGet}: {@code GET} and {@code HEAD} never change method,
     * {@code 307}/{@code 308} preserve every method and body, {@code 303} preserves {@code PROPFIND}, and
     * {@code 301}/{@code 302} preserve {@code PROPFIND} and {@code QUERY}.
     */
    public static boolean shouldRewriteToGet(String currentMethod, int statusCode) {
        if ("GET".equalsIgnoreCase(currentMethod) || "HEAD".equalsIgnoreCase(currentMethod)) {
            return false;
        }
        if (statusCode == 307 || statusCode == 308) {
            return false;
        }
        if (statusCode == 303) {
            return !"PROPFIND".equalsIgnoreCase(currentMethod);
        }
        return !"PROPFIND".equalsIgnoreCase(currentMethod) && !"QUERY".equalsIgnoreCase(currentMethod);
    }

    private static Headers buildNextHeaders(Headers headers, boolean keepBody, boolean portChanged) {
        if (keepBody && !portChanged) {
            return headers;
        }
        Headers.Builder builder = headers.newBuilder();
        if (!keepBody) {
            builder.removeAll(TRANSFER_ENCODING_HEADER)
                    .removeAll(CONTENT_LENGTH_HEADER)
                    .removeAll(HttpHeaders.CONTENT_TYPE);
        }
        if (portChanged) {
            builder.removeAll(HOST_HEADER);
        }
        return builder.build();
    }

    private static String visitKey(String method, HttpUrl url) {
        HttpUrl withoutFragment = url.newBuilder().fragment(null).build();
        return method.toUpperCase(Locale.ROOT) + " " + withoutFragment;
    }

    private record TargetDecision(HttpUrl targetUrl, RedirectStopReason stopReason) {
    }

    private record HopStep(Request nextRequest, RedirectHop recordedHop, RedirectStopReason stopReason) {
        private static HopStep stop(RedirectStopReason stopReason) {
            return new HopStep(null, null, stopReason);
        }
    }
}
