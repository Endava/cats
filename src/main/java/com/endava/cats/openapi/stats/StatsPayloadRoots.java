package com.endava.cats.openapi.stats;

import com.endava.cats.openapi.stats.StatsRaw.Node;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;

/** Selects schema-bearing contract positions, excluding examples and links. */
final class StatsPayloadRoots {
    private final StatsRaw raw;
    private final Node path;
    private final Node operation;

    StatsPayloadRoots(StatsRaw raw, String pointer) {
        this.raw = raw;
        this.operation = raw.at(pointer);
        this.path = raw.at(pointer.substring(0, pointer.lastIndexOf('/')));
        if (operation == null) {
            raw.issue("Authored operation not assessed at #" + pointer);
        }
    }

    Stream<Node> request() {
        if (operation == null) {
            return Stream.empty();
        }
        var parameters = new TreeMap<String, Node>();
        if (path != null) {
            addParameters(parameters, path.child("parameters"));
        }
        addParameters(parameters, operation.child("parameters"));
        return Stream.concat(parameters.values().stream().flatMap(StatsPayloadRoots::schemas),
                schemas(raw.resolve(operation.child("requestBody"))));
    }

    Stream<Node> response() {
        if (operation == null) {
            return Stream.empty();
        }
        return operation.child("responses").children().map(raw::resolve).filter(Objects::nonNull)
                .flatMap(response -> Stream.concat(schemas(response), headerSchemas(response)));
    }

    private Stream<Node> headerSchemas(Node response) {
        return response.child("headers").children().map(raw::resolve).flatMap(StatsPayloadRoots::schemas);
    }

    private void addParameters(Map<String, Node> parameters, Node list) {
        list.children().map(raw::resolve).filter(Objects::nonNull).forEach(parameter -> {
            String name = parameter.value().path("name").asText();
            String in = parameter.value().path("in").asText();
            parameters.put(in + "\0" + name, parameter);
        });
    }

    private static Stream<Node> schemas(Node node) {
        if (node == null) {
            return Stream.empty();
        }
        return Stream.concat(Stream.of(node.child("schema"), node.child("items")),
                node.child("content").children().map(media -> media.child("schema")))
                .filter(schema -> schema.value().isObject() || schema.value().isBoolean());
    }
}
