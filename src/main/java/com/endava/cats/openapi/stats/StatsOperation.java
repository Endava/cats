package com.endava.cats.openapi.stats;

import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** One operation at a concrete location in the contract. */
public record StatsOperation(Site site, Operation definition, Effective effective) {
    public enum Scope { PATH, WEBHOOK, CALLBACK }

    public record Site(Scope scope, String method, String name, String pointer) {
        public String label() {
            return method + " " + name;
        }
    }

    public record Effective(List<Parameter> parameters, RequestBody body, Map<String, ApiResponse> responses,
                            List<String> servers) {
    }

    public Stream<String> consumes() {
        return effective.body() == null ? Stream.empty() : mediaTypes(effective.body().getContent());
    }

    public Stream<String> produces() {
        return effective.responses().values().stream().flatMap(response -> mediaTypes(response.getContent()));
    }

    private static Stream<String> mediaTypes(Content content) {
        return content == null ? Stream.empty() : content.keySet().stream();
    }
}
