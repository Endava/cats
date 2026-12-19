package com.endava.cats.openapi.stats;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Consumer-facing success, error, and metadata declarations. */
public final class StatsCompleteness {
    private final OpenAPI api;
    private final Set<String> authoredSchemas;
    private final Map<String, List<String>> evidence = new TreeMap<>();
    private final Map<String, Set<String>> errorSchemas = new TreeMap<>();

    private StatsCompleteness(OpenAPI api, Set<String> authoredSchemas) {
        this.api = api;
        this.authoredSchemas = authoredSchemas;
    }

    public static StatsSection analyze(OpenAPI api, Set<String> authoredSchemas, StatsInventory inventory) {
        return new StatsCompleteness(api, authoredSchemas).section(inventory);
    }

    private StatsSection section(StatsInventory inventory) {
        initializeEvidence();
        inventory.paths().forEach(this::collect);
        var shared = new TreeMap<>(errorSchemas);
        shared.values().removeIf(operations -> operations.size() < 2);
        var summary = new TreeMap<String, Integer>();
        evidence.forEach((key, locations) -> summary.put(key, locations.size()));
        summary.put("sharedErrorSchemas", shared.size());
        var details = new TreeMap<String, Object>(evidence);
        details.put("sharedErrorSchemas", shared);
        return new StatsSection(summary, details);
    }

    private void initializeEvidence() {
        List.of("missingOperationIds", "missingDescriptions", "deprecatedOperations", "noExplicitSuccess",
                "successMediaTypesWithoutSchema", "successMediaTypesWithoutExamples", "successMediaTypesWithSchema",
                "successMediaTypesWithUnresolvedSchema",
                "successWithoutDeclaredContent", "bodylessSuccessResponses", "requestMediaTypesWithoutExamples",
                "explicitClientErrors", "explicitServerErrors", "defaultWithoutExplicitErrors", "noDeclaredErrors",
                "unresolvedSuccessResponses", "problemDetailsResponses")
                .forEach(key -> evidence.put(key, new ArrayList<>()));
    }

    private void collect(StatsOperation op) {
        metadata(op);
        var responses = op.effective().responses();
        boolean success = responses.keySet().stream().anyMatch(code -> StatsResponses.inFamily(code, '2'));
        recordIf(!success, "noExplicitSuccess", op.site().label());
        classifyErrors(op);
        responses.forEach((code, response) -> collectResponse(op, code, response));
        if (op.effective().body() != null) {
            StatsResponses.mediaTypes(op.effective().body().getContent()).filter(entry -> !hasExample(entry.getValue()))
                    .forEach(entry -> recordEvidence("requestMediaTypesWithoutExamples", op.site().label() + " " + entry.getKey()));
        }
    }

    private void metadata(StatsOperation op) {
        var definition = op.definition();
        String location = op.site().label();
        recordIf(StringUtils.isBlank(definition.getOperationId()), "missingOperationIds", location);
        recordIf(StringUtils.isBlank(definition.getSummary()) && StringUtils.isBlank(definition.getDescription()),
                "missingDescriptions", location);
        recordIf(Boolean.TRUE.equals(definition.getDeprecated()), "deprecatedOperations", location);
    }

    private void classifyErrors(StatsOperation op) {
        var responses = op.effective().responses();
        boolean client = responses.keySet().stream().anyMatch(code -> StatsResponses.inFamily(code, '4'));
        boolean server = responses.keySet().stream().anyMatch(code -> StatsResponses.inFamily(code, '5'));
        boolean fallback = responses.containsKey("default");
        String location = op.site().label();
        recordIf(client, "explicitClientErrors", location);
        recordIf(server, "explicitServerErrors", location);
        recordIf(!client && !server && fallback, "defaultWithoutExplicitErrors", location);
        recordIf(!client && !server && !fallback, "noDeclaredErrors", location);
    }

    private void collectResponse(StatsOperation op, String code, ApiResponse response) {
        if (StatsResponses.inFamily(code, '2')) {
            collectSuccess(op, code, response);
        } else if (StatsResponses.inFamily(code, '4') || StatsResponses.inFamily(code, '5') || "default".equals(code)) {
            recordIf(StatsResponses.mediaTypes(response).anyMatch(entry -> problemDetails(entry.getKey())),
                    "problemDetailsResponses", op.site().label() + " " + code);
            StatsResponses.mediaTypes(response).forEach(entry -> collectError(op, entry.getValue()));
        }
    }

    private void collectSuccess(StatsOperation op, String code, ApiResponse response) {
        String location = op.site().label() + " " + code;
        if (StatsResponses.bodyless(op, code)) {
            recordEvidence("bodylessSuccessResponses", location);
        } else if (response.get$ref() != null) {
            recordEvidence("unresolvedSuccessResponses", location);
        } else if (response.getContent() == null || response.getContent().isEmpty()) {
            recordEvidence("successWithoutDeclaredContent", location);
        } else {
            StatsResponses.mediaTypes(response).forEach(entry -> collectSuccessMedia(location, entry));
        }
    }

    private void collectSuccessMedia(String location, Map.Entry<String, MediaType> media) {
        String item = location + " " + media.getKey();
        recordEvidence(schemaStatus(media.getValue()), item);
        recordIf(!hasExample(media.getValue()), "successMediaTypesWithoutExamples", item);
    }

    private String schemaStatus(MediaType media) {
        Schema<?> schema = resolvedSchema(media);
        if (schema == null) {
            return "successMediaTypesWithoutSchema";
        }
        return schema.get$ref() == null ? "successMediaTypesWithSchema" : "successMediaTypesWithUnresolvedSchema";
    }

    private static boolean problemDetails(String mediaType) {
        return "application/problem+json".equalsIgnoreCase(mediaType.split(";", 2)[0].strip());
    }

    private void collectError(StatsOperation op, MediaType media) {
        Schema<?> schema = media.getSchema();
        String name = schema == null || schema.get$ref() == null ? null : StatsOperations.componentName(schema.get$ref(), "schemas");
        if (name != null && authoredSchemas.contains(name)) {
            errorSchemas.computeIfAbsent(name, _ -> new TreeSet<>()).add(op.site().label());
        }
    }

    private boolean hasExample(MediaType media) {
        if (media.getExample() != null || (media.getExamples() != null && !media.getExamples().isEmpty())) {
            return true;
        }
        Schema<?> schema = resolvedSchema(media);
        return schema != null && (schema.getExampleSetFlag() || schema.getExample() != null
                || (schema.getExamples() != null && !schema.getExamples().isEmpty()));
    }

    private Schema<?> resolvedSchema(MediaType media) {
        return StatsOperations.resolve(media.getSchema(), Schema::get$ref, api.getComponents().getSchemas(), "schemas");
    }

    private void recordIf(boolean condition, String key, String location) {
        if (condition) {
            recordEvidence(key, location);
        }
    }

    private void recordEvidence(String key, String location) {
        evidence.get(key).add(location);
    }
}
