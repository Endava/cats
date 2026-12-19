package com.endava.cats.openapi.stats;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.links.Link;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;

import java.net.URI;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Protocol and workflow clues declared by REST operations. */
public final class StatsOperational {
    private static final Set<String> IDEMPOTENCY = Set.of("idempotency-key", "x-idempotency-key", "paypal-request-id",
            "repeatability-request-id", "repeatability-first-sent");
    private static final Set<String> TRACE_CONTEXT = Set.of("traceparent", "tracestate");
    private static final Set<String> CORRELATION = Set.of("request-id", "x-request-id", "correlation-id", "x-correlation-id",
            "trace-id", "x-trace-id");
    private static final Set<String> RATE = Set.of("ratelimit", "ratelimit-policy", "ratelimit-limit", "ratelimit-remaining",
            "ratelimit-reset", "ratelimit-reset-after");
    private static final Set<String> PROBES = Set.of("health", "healthz", "healthcheck", "health-check", "readiness",
            "liveness", "ready", "readyz", "live", "livez", "metrics", "status", "ping");
    private static final Set<String> PROBE_PREFIXES = Set.of("api", "internal", "admin", "system", "management", "actuator", "ops", "health");
    private static final Set<String> OPERATION_RESOURCES = Set.of("operations", "jobs", "tasks");
    private static final Set<String> SIGNALS = Set.of("idempotency", "rateLimit", "retryAfter429Or503", "etag",
            "ifMatch", "ifNoneMatch", "traceContext", "correlation", "deprecationHeaders", "serverSentEvents",
            "accepted202", "polling", "monitoringCandidates", "markedInternal");

    private final OpenAPI api;
    private final Map<String, StatsOperation> byPointer = new HashMap<>();
    private final Map<String, StatsOperation> byId = new HashMap<>();
    private final Map<String, Map<String, Set<String>>> evidence = new TreeMap<>();
    private final Set<String> idempotencyHeaders = new TreeSet<>();
    private final Set<String> rateHeaders = new TreeSet<>();
    private final Set<String> tracing = new TreeSet<>();
    private final Set<String> monitoring = new TreeSet<>();

    private StatsOperational(OpenAPI api, StatsInventory inventory) {
        this.api = api;
        var ids = StatsInventory.histogram(inventory.operations().stream().map(op -> op.definition().getOperationId())
                .filter(id -> id != null && !id.isBlank()));
        inventory.paths().forEach(op -> index(op, ids));
        SIGNALS.forEach(signal -> evidence.put(signal, new TreeMap<>()));
    }

    private void index(StatsOperation op, Map<String, Long> ids) {
        byPointer.put(op.site().pointer(), op);
        String id = op.definition().getOperationId();
        if (id != null && ids.getOrDefault(id, 0L) == 1) {
            byId.put(id, op);
        }
    }

    public static Result analyze(OpenAPI api, StatsInventory inventory) {
        var signals = new StatsOperational(api, inventory);
        inventory.paths().forEach(signals::collect);
        return signals.result();
    }

    private void collect(StatsOperation op) {
        Set<String> request = StatsInventory.sorted(StatsInventory.requestHeaders(op)
                .map(Parameter::getName).map(StatsInventory::headerName));
        Set<String> response = StatsInventory.sorted(StatsInventory.responseHeaderEntries(op)
                .map(Map.Entry::getKey).map(StatsInventory::headerName));
        collectHeaders(op, request, response);
        op.effective().responses().forEach((code, declaration) -> collectResponse(op, code, declaration));
        collectOperationMetadata(op);
    }

    private void collectHeaders(StatsOperation op, Set<String> request, Set<String> response) {
        Set<String> keys = intersect(request, IDEMPOTENCY);
        idempotencyHeaders.addAll(keys);
        recordEvidence(op, "idempotency", keys);
        Set<String> limits = StatsInventory.sorted(response.stream().filter(StatsOperational::rateHeader));
        rateHeaders.addAll(limits);
        recordEvidence(op, "rateLimit", limits);
        recordEvidence(op, "etag", intersect(response, Set.of("etag")));
        recordEvidence(op, "ifMatch", intersect(request, Set.of("if-match")));
        recordEvidence(op, "ifNoneMatch", intersect(request, Set.of("if-none-match")));
        recordEvidence(op, "deprecationHeaders", intersect(response, Set.of("deprecation", "sunset")));
        collectTracing(op, request, response);
    }

    private void collectTracing(StatsOperation op, Set<String> request, Set<String> response) {
        Set<String> headers = StatsInventory.sorted(Stream.concat(request.stream(), response.stream()));
        Set<String> traceContext = intersect(headers, TRACE_CONTEXT);
        Set<String> correlation = intersect(headers, CORRELATION);
        tracing.addAll(traceContext);
        tracing.addAll(correlation);
        recordEvidence(op, "traceContext", traceContext);
        recordEvidence(op, "correlation", correlation);
    }

    private void collectResponse(StatsOperation op, String code, ApiResponse response) {
        Set<String> headers = StatsInventory.sorted(StatsOperations.entries(response.getHeaders())
                .map(Map.Entry::getKey).map(StatsInventory::headerName));
        if (Set.of("429", "503").contains(code) && headers.contains("retry-after")) {
            recordEvidence(op, "retryAfter429Or503", Set.of(code + " response header Retry-After"));
        }
        if ("202".equals(code)) {
            recordEvidence(op, "accepted202", Set.of("202 response"));
            recordEvidence(op, "polling", statusLinks(response));
        }
        if (StatsResponses.inFamily(code, '2') && !StatsResponses.bodyless(op, code)) {
            collectSuccessfulResponse(op, code, response, headers);
        }
    }

    private void collectSuccessfulResponse(StatsOperation op, String code, ApiResponse response, Set<String> headers) {
        Set<String> locations = intersect(headers, Set.of("operation-location", "azure-asyncoperation"));
        recordEvidence(op, "polling", StatsInventory.sorted(locations.stream().map(header -> code + " response header " + header)));
        if (StatsResponses.mediaTypes(response).anyMatch(media -> eventStream(media.getKey()))) {
            recordEvidence(op, "serverSentEvents", Set.of(code + " response media type text/event-stream"));
        }
    }

    private static boolean eventStream(String mediaType) {
        return "text/event-stream".equalsIgnoreCase(mediaType.split(";", 2)[0].strip());
    }

    private void collectOperationMetadata(StatsOperation op) {
        if (monitoringCandidate(op)) {
            monitoring.add(op.site().name());
            recordEvidence(op, "monitoringCandidates", Set.of("probe path and read method"));
        }
        Map<String, Object> extensions = op.definition().getExtensions();
        if (extensions == null) {
            return;
        }
        if (Boolean.TRUE.equals(extensions.get("x-ms-long-running-operation"))) {
            recordEvidence(op, "polling", Set.of("x-ms-long-running-operation"));
        }
        if (Boolean.TRUE.equals(extensions.get("x-internal"))) {
            recordEvidence(op, "markedInternal", Set.of("x-internal"));
        }
    }

    private Set<String> statusLinks(ApiResponse response) {
        return StatsInventory.sorted(StatsOperations.entries(response.getLinks())
                .map(entry -> StatsOperations.resolve(entry.getValue(), Link::get$ref, api.getComponents().getLinks(), "links"))
                .map(this::linkedOperation).filter(StatsOperational::statusOperation)
                .map(op -> "202 response link to " + op.site().label()));
    }

    private StatsOperation linkedOperation(Link link) {
        if (link.getOperationId() != null) {
            return byId.get(link.getOperationId());
        }
        String ref = link.getOperationRef();
        if (ref == null || !ref.startsWith("#")) {
            return null;
        }
        try {
            return byPointer.get(URI.create(ref).getFragment());
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    private static boolean statusOperation(StatsOperation op) {
        if (op == null || !"GET".equals(op.site().method())) {
            return false;
        }
        var segments = segments(op.site().name());
        String id = op.definition().getOperationId();
        return !segments.isEmpty() && ("status".equals(segments.getLast()) || operationInstance(segments)
                || (id != null && id.toLowerCase(Locale.ROOT).endsWith("status")));
    }

    private static boolean operationInstance(List<String> segments) {
        String last = segments.getLast();
        return segments.size() > 1 && last.startsWith("{") && last.endsWith("}")
                && OPERATION_RESOURCES.contains(segments.get(segments.size() - 2));
    }

    private static boolean monitoringCandidate(StatsOperation op) {
        if (!Set.of("GET", "HEAD").contains(op.site().method())) {
            return false;
        }
        var segments = segments(op.site().name());
        if (segments.isEmpty() || !PROBES.contains(segments.getLast())) {
            return false;
        }
        return segments.subList(0, segments.size() - 1).stream()
                .allMatch(name -> PROBE_PREFIXES.contains(name) || StatsVersionEvidence.isVersionSegment(name));
    }

    private static List<String> segments(String path) {
        return Arrays.stream(path.split("/", -1)).filter(segment -> !segment.isBlank())
                .map(segment -> segment.toLowerCase(Locale.ROOT)).toList();
    }

    private static boolean rateHeader(String value) {
        String name = value.startsWith("x-") ? value.substring(2) : value;
        return RATE.contains(name.replace("rate-limit", "ratelimit"));
    }

    private static Set<String> intersect(Set<String> names, Set<String> selected) {
        return StatsInventory.sorted(names.stream().filter(selected::contains));
    }

    private void recordEvidence(StatsOperation op, String signal, Set<String> signals) {
        if (!signals.isEmpty()) {
            evidence.get(signal).computeIfAbsent(op.site().label(), _ -> new TreeSet<>()).addAll(signals);
        }
    }

    private Result result() {
        var counts = evidence.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                entry -> entry.getValue().size(), (first, _) -> first, TreeMap::new));
        return new Result(new StatsSection(counts, evidence),
                new Headers(StatsInventory.sorted(idempotencyHeaders.stream()), StatsInventory.sorted(rateHeaders.stream()),
                        StatsInventory.sorted(tracing.stream())), StatsInventory.sorted(monitoring.stream()));
    }

    public record Headers(Set<String> idempotency, Set<String> rateLimit, Set<String> tracing) {
    }

    public record Result(StatsSection section, Headers headers, Set<String> monitoringPaths) {
    }
}
