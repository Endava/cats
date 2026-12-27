package com.endava.cats.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.callbacks.Callback;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;

import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Visits every schema declared by the components and paths of an OpenAPI document, including callbacks, headers and nested schemas.
 */
@SuppressWarnings("rawtypes")
public final class DeclaredSchemas {

    private DeclaredSchemas() {
    }

    /**
     * Visits each schema once, before its nested schemas, so the visitor can also change them. References are not followed.
     *
     * @param openAPI the parsed OpenAPI document
     * @param visitor receives each schema
     */
    public static void forEach(OpenAPI openAPI, Consumer<Schema> visitor) {
        Set<Schema> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Stream.concat(componentSchemas(openAPI.getComponents()), values(openAPI.getPaths()).flatMap(DeclaredSchemas::pathItemSchemas))
                .forEach(schema -> visit(schema, visitor, visited));
    }

    private static void visit(Schema<?> schema, Consumer<Schema> visitor, Set<Schema> visited) {
        if (visited.add(schema)) {
            visitor.accept(schema);
            children(schema).forEach(child -> visit(child, visitor, visited));
        }
    }

    private static Stream<Schema> children(Schema<?> schema) {
        return Stream.of(values(schema.getProperties()), values(schema.getPatternProperties()), values(schema.getDependentSchemas()),
                        list(schema.getAllOf()), list(schema.getAnyOf()), list(schema.getOneOf()), list(schema.getPrefixItems()),
                        Stream.of(schema.getItems(), schema.getNot(), schema.getIf(), schema.getThen(), schema.getElse(),
                                schema.getContains(), schema.getPropertyNames(), asSchema(schema.getAdditionalProperties()),
                                asSchema(schema.getUnevaluatedProperties())))
                .flatMap(Function.identity())
                .filter(Objects::nonNull);
    }

    private static Schema asSchema(Object value) {
        return value instanceof Schema<?> schema ? schema : null;
    }

    private static Stream<Schema> componentSchemas(Components components) {
        if (components == null) {
            return Stream.empty();
        }
        return Stream.of(values(components.getSchemas()),
                        values(components.getParameters()).flatMap(DeclaredSchemas::parameterSchemas),
                        values(components.getRequestBodies()).map(RequestBody::getContent).flatMap(DeclaredSchemas::contentSchemas),
                        values(components.getResponses()).flatMap(DeclaredSchemas::responseSchemas),
                        values(components.getHeaders()).flatMap(DeclaredSchemas::headerSchemas),
                        values(components.getCallbacks()).flatMap(DeclaredSchemas::callbackSchemas),
                        values(components.getPathItems()).flatMap(DeclaredSchemas::pathItemSchemas))
                .flatMap(Function.identity());
    }

    private static Stream<Schema> pathItemSchemas(PathItem pathItem) {
        return Stream.concat(list(pathItem.getParameters()).flatMap(DeclaredSchemas::parameterSchemas),
                pathItem.readOperations().stream().flatMap(DeclaredSchemas::operationSchemas));
    }

    private static Stream<Schema> operationSchemas(Operation operation) {
        return Stream.of(list(operation.getParameters()).flatMap(DeclaredSchemas::parameterSchemas),
                        Stream.ofNullable(operation.getRequestBody()).map(RequestBody::getContent).flatMap(DeclaredSchemas::contentSchemas),
                        values(operation.getResponses()).flatMap(DeclaredSchemas::responseSchemas),
                        values(operation.getCallbacks()).flatMap(DeclaredSchemas::callbackSchemas))
                .flatMap(Function.identity());
    }

    private static Stream<Schema> callbackSchemas(Callback callback) {
        return values(callback).flatMap(DeclaredSchemas::pathItemSchemas);
    }

    private static Stream<Schema> parameterSchemas(Parameter parameter) {
        return Stream.concat(Stream.ofNullable(parameter.getSchema()), contentSchemas(parameter.getContent()));
    }

    private static Stream<Schema> headerSchemas(Header header) {
        return Stream.concat(Stream.ofNullable(header.getSchema()), contentSchemas(header.getContent()));
    }

    private static Stream<Schema> responseSchemas(ApiResponse response) {
        return Stream.concat(contentSchemas(response.getContent()), values(response.getHeaders()).flatMap(DeclaredSchemas::headerSchemas));
    }

    private static Stream<Schema> contentSchemas(Content content) {
        return values(content).flatMap(mediaType -> Stream.concat(Stream.ofNullable(mediaType.getSchema()),
                values(mediaType.getEncoding()).flatMap(encoding -> values(encoding.getHeaders())).flatMap(DeclaredSchemas::headerSchemas)));
    }

    private static <T> Stream<T> values(Map<?, T> map) {
        return map == null ? Stream.empty() : map.values().stream().filter(Objects::nonNull);
    }

    private static <T> Stream<T> list(Collection<T> collection) {
        return collection == null ? Stream.empty() : collection.stream().filter(Objects::nonNull);
    }
}
