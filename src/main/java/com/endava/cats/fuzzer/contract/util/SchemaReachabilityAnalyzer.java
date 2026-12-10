package com.endava.cats.fuzzer.contract.util;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

public final class SchemaReachabilityAnalyzer {

    private SchemaReachabilityAnalyzer() {
    }

    @SuppressWarnings("rawtypes")
    public static SchemaDirectionMap analyze(OpenAPI openAPI) {
        Set<Schema<?>> requestSchemas = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Schema<?>> responseSchemas = Collections.newSetFromMap(new IdentityHashMap<>());
        if (openAPI == null || openAPI.getPaths() == null) {
            return new SchemaDirectionMap(requestSchemas, responseSchemas);
        }
        Map<String, Schema> componentSchemas = OpenApiUtils.getComponentSchemas(openAPI);
        openAPI.getPaths().values().forEach(item -> collectFromPathItem(item, openAPI, componentSchemas, requestSchemas, responseSchemas));
        return new SchemaDirectionMap(requestSchemas, responseSchemas);
    }

    @SuppressWarnings("rawtypes")
    private static void collectFromPathItem(PathItem item, OpenAPI openAPI, Map<String, Schema> componentSchemas,
                                            Set<Schema<?>> requestSchemas, Set<Schema<?>> responseSchemas) {
        if (item == null || item.readOperationsMap() == null) {
            return;
        }
        item.readOperationsMap().values().forEach(op ->
                collectFromOperation(item, op, openAPI, componentSchemas, requestSchemas, responseSchemas));
    }

    @SuppressWarnings("rawtypes")
    private static void collectFromOperation(PathItem item, Operation op, OpenAPI openAPI,
                                             Map<String, Schema> componentSchemas,
                                             Set<Schema<?>> requestSchemas, Set<Schema<?>> responseSchemas) {
        if (op == null) {
            return;
        }
        for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(item, op, openAPI)) {
            markReachable(param.getSchema(), componentSchemas, requestSchemas);
        }
        RequestBody rb = OpenApiUtils.resolveRequestBody(op.getRequestBody(), openAPI);
        if (rb != null && rb.getContent() != null) {
            rb.getContent().values().forEach(media -> markMediaReachable(media, componentSchemas, requestSchemas));
        }
        if (op.getResponses() != null) {
            op.getResponses().forEach((code, rawResp) ->
                    collectSuccessResponse(code, rawResp, openAPI, componentSchemas, responseSchemas));
        }
    }

    @SuppressWarnings("rawtypes")
    private static void collectSuccessResponse(String code, ApiResponse rawResp, OpenAPI openAPI,
                                               Map<String, Schema> componentSchemas, Set<Schema<?>> responseSchemas) {
        if (code == null || !code.startsWith("2")) {
            return;
        }
        ApiResponse resp = OpenApiUtils.resolveApiResponse(rawResp, openAPI);
        if (resp != null && resp.getContent() != null) {
            resp.getContent().values().forEach(media -> markMediaReachable(media, componentSchemas, responseSchemas));
        }
    }

    @SuppressWarnings("rawtypes")
    private static void markMediaReachable(MediaType media, Map<String, Schema> componentSchemas, Set<Schema<?>> target) {
        if (media != null && media.getSchema() != null) {
            markReachable(media.getSchema(), componentSchemas, target);
        }
    }

    @SuppressWarnings("rawtypes")
    private static void markReachable(Schema<?> rawSchema, Map<String, Schema> componentSchemas, Set<Schema<?>> target) {
        if (rawSchema == null) {
            return;
        }
        Schema<?> resolved = CatsModelUtils.resolveSchema(rawSchema, componentSchemas);
        if (resolved == null || !target.add(resolved)) {
            return;
        }
        target.add(rawSchema);
        if (resolved.getProperties() != null) {
            resolved.getProperties().values().forEach(prop -> markReachable(prop, componentSchemas, target));
        }
        if (resolved.getItems() != null) {
            markReachable(resolved.getItems(), componentSchemas, target);
        }
        if (resolved.getAdditionalProperties() instanceof Schema<?> apSchema) {
            markReachable(apSchema, componentSchemas, target);
        }
        for (Schema<?> sub : CatsModelUtils.getComposedSchemas(resolved)) {
            markReachable(sub, componentSchemas, target);
        }
    }

    public record SchemaDirectionMap(Set<Schema<?>> requestSchemas, Set<Schema<?>> responseSchemas) {

        public boolean isRequestReachable(Schema<?> schema) {
            return schema != null && requestSchemas.contains(schema);
        }

        public boolean isResponseReachable(Schema<?> schema) {
            return schema != null && responseSchemas.contains(schema);
        }

        public boolean isRequestOnly(Schema<?> schema) {
            return isRequestReachable(schema) && !isResponseReachable(schema);
        }

        public boolean isResponseOnly(Schema<?> schema) {
            return isResponseReachable(schema) && !isRequestReachable(schema);
        }
    }
}
