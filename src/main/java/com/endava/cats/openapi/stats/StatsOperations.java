package com.endava.cats.openapi.stats;

import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.stats.StatsOperation.Effective;
import com.endava.cats.openapi.stats.StatsOperation.Scope;
import com.endava.cats.openapi.stats.StatsOperation.Site;
import com.endava.cats.openapi.stats.StatsRaw.Node;
import com.endava.cats.util.JsonUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.callbacks.Callback;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.servers.Server;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Stream;

final class StatsOperations {
    private final OpenAPI api;
    private final StatsRaw raw;
    private final ObjectMapper mapper;

    StatsOperations(StatsSource source) {
        this.api = source.api();
        this.raw = source.authored().filter(document -> !document.isSwagger20()).map(StatsRaw::new).orElse(null);
        this.mapper = source.api().getSpecVersion() == SpecVersion.V31 ? Json31.mapper() : Json.mapper();
    }

    List<StatsOperation> collect() {
        List<StatsOperation> operations = new ArrayList<>();
        var pending = new ArrayDeque<PathLocation>();
        enqueue(api.getPaths(), pending, new Location(Scope.PATH, "", "/paths"), Set.of());
        enqueue(api.getWebhooks(), pending, new Location(Scope.WEBHOOK, "", "/webhooks"), Set.of());
        while (!pending.isEmpty()) {
            visit(pending.removeFirst(), pending, operations);
        }
        return operations.stream().sorted(Comparator.comparing(op -> op.site().pointer())).toList();
    }

    private void visit(PathLocation entry, ArrayDeque<PathLocation> pending, List<StatsOperation> operations) {
        PathItem item = resolve(entry.item(), PathItem::get$ref, api.getComponents().getPathItems(), "pathItems");
        if (item == null || entry.ancestors().contains(item)) {
            return;
        }
        Set<PathItem> ancestors = Collections.newSetFromMap(new IdentityHashMap<>());
        ancestors.addAll(entry.ancestors());
        ancestors.add(item);
        item.readOperationsMap().forEach((method, definition) -> {
            String name = method.name();
            Site site = entry.location().site(name);
            operations.add(new StatsOperation(site, definition, effective(item, definition, site)));
            enqueueCallbacks(definition, pending, site, ancestors);
        });
    }

    private void enqueueCallbacks(Operation definition, ArrayDeque<PathLocation> pending, Site site,
                                  Set<PathItem> ancestors) {
        entries(definition.getCallbacks()).forEach(entry -> {
            Callback callback = resolve(entry.getValue(), Callback::get$ref, api.getComponents().getCallbacks(), "callbacks");
            var location = new Location(Scope.CALLBACK, site.label() + " callback " + entry.getKey() + " ",
                    site.pointer() + "/callbacks/" + JsonUtils.escape(entry.getKey()));
            enqueue(callback, pending, location, ancestors);
        });
    }

    private static void enqueue(Map<String, PathItem> items, ArrayDeque<PathLocation> pending,
                                Location parent, Set<PathItem> ancestors) {
        entries(items).forEach(entry -> pending.addLast(new PathLocation(entry.getValue(),
                parent.child(entry.getKey()), ancestors)));
    }

    private Effective effective(PathItem path, Operation op, Site site) {
        Node authoredOperation = authored(site.pointer());
        Node authoredPath = authored(site.pointer().substring(0, site.pointer().lastIndexOf('/')));
        var parameters = new TreeMap<String, Parameter>();
        addParameters(parameters, path.getParameters(), authoredPath);
        addParameters(parameters, op.getParameters(), authoredOperation);
        RequestBody body = resolve(op.getRequestBody(), RequestBody::get$ref,
                api.getComponents().getRequestBodies(), "requestBodies");
        if (body != null && body.get$ref() != null && authoredOperation != null) {
            body = readOr(authoredOperation.child("requestBody"), RequestBody.class, body);
        }
        var responses = new TreeMap<String, ApiResponse>();
        entries(op.getResponses()).forEach(entry -> responses.put(entry.getKey(),
                resolveResponse(entry.getKey(), entry.getValue(), authoredOperation)));
        return new Effective(List.copyOf(parameters.values()), body, Collections.unmodifiableMap(responses),
                effectiveServers(path, op));
    }

    private ApiResponse resolveResponse(String code, ApiResponse value, Node operation) {
        var response = resolve(value, ApiResponse::get$ref, api.getComponents().getResponses(), "responses");
        return response.get$ref() == null || operation == null ? response
                : readOr(operation.child("responses").child(code), ApiResponse.class, response);
    }

    private void addParameters(Map<String, Parameter> target, List<Parameter> parameters, Node authoredScope) {
        Stream<Parameter> fallback = authoredScope == null ? Stream.empty() : authoredScope.child("parameters").children()
                .filter(param -> param.value().has("$ref")).map(param -> readOr(param, Parameter.class, null));
        Stream<Parameter> normalized = values(parameters)
                .map(p -> resolve(p, Parameter::get$ref, api.getComponents().getParameters(), "parameters"));
        Stream.concat(fallback, normalized).filter(Objects::nonNull).filter(p -> p.getName() != null && p.getIn() != null)
                .forEach(p -> target.put(p.getIn() + "\0" + p.getName(), p));
    }

    private Node authored(String pointer) {
        return raw == null ? null : raw.at(pointer);
    }

    private <T> T readOr(Node declaration, Class<T> type, T fallback) {
        Node effective = raw.resolve(declaration);
        if (effective == null || !effective.value().isObject()) {
            return fallback;
        }
        try {
            return mapper.treeToValue(effective.value(), type);
        } catch (JsonProcessingException _) {
            return fallback;
        }
    }

    private List<String> effectiveServers(PathItem path, Operation op) {
        List<String> operation = serverUrls(op.getServers());
        if (!operation.isEmpty()) {
            return operation;
        }
        List<String> pathLevel = serverUrls(path.getServers());
        return pathLevel.isEmpty() ? serverUrls(api.getServers()) : pathLevel;
    }

    static List<String> serverUrls(List<Server> servers) {
        return values(servers).map(Server::getUrl).filter(Objects::nonNull).distinct().sorted().toList();
    }

    Header resolveHeader(StatsOperation op, String code, String name, Header header) {
        Header resolved = resolve(header, Header::get$ref, api.getComponents().getHeaders(), "headers");
        if (resolved.get$ref() == null) {
            return resolved;
        }
        Node authored = authored(op.site().pointer() + "/responses/" + JsonUtils.escape(code) + "/headers");
        return authored == null ? resolved : readOr(authored.child(name), Header.class, resolved);
    }

    static <T> T resolve(T value, Function<T, String> refOf, Map<String, T> components, String type) {
        if (value == null || components == null) {
            return value;
        }
        Set<String> seen = new HashSet<>();
        T current = value;
        while (refOf.apply(current) != null && seen.add(refOf.apply(current))) {
            String name = componentName(refOf.apply(current), type);
            T next = name == null ? null : components.get(name);
            if (next == null) {
                break;
            }
            current = next;
        }
        return current;
    }

    static String componentName(String ref, String type) {
        String prefix = "#/components/" + type + "/";
        if (!ref.startsWith(prefix) || ref.indexOf('/', prefix.length()) >= 0) {
            return null;
        }
        return RawOpenApiDocument.decodeUriPart(ref.substring(prefix.length()))
                .replace("~1", "/").replace("~0", "~");
    }

    static <T> Stream<Map.Entry<String, T>> entries(Map<String, T> map) {
        return Optional.ofNullable(map).stream().flatMap(m -> m.entrySet().stream())
                .filter(entry -> entry.getKey() != null && entry.getValue() != null).sorted(Map.Entry.comparingByKey());
    }

    static <T> Stream<T> values(List<T> list) {
        return Optional.ofNullable(list).stream().flatMap(List::stream).filter(Objects::nonNull);
    }

    private record PathLocation(PathItem item, Location location, Set<PathItem> ancestors) {
    }

    private record Location(Scope scope, String name, String pointer) {
        Location child(String key) {
            return new Location(scope, name + key, pointer + "/" + JsonUtils.escape(key));
        }

        Site site(String method) {
            return new Site(scope, method, name, pointer + "/" + method.toLowerCase(Locale.ROOT));
        }
    }
}
