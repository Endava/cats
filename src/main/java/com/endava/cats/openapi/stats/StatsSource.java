package com.endava.cats.openapi.stats;

import com.endava.cats.openapi.raw.RawNodeLocation;
import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import com.endava.cats.openapi.stats.StatsRaw.Location;
import com.endava.cats.openapi.stats.StatsRaw.Node;
import com.endava.cats.util.OpenApiParseResult.OpenApiVersion;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Paths;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Parsed contract and, when available, the authored local document. */
public record StatsSource(OpenAPI api, Optional<RawOpenApiDocument> authored, String version,
                          long parserWarnings) {
    private static final Set<String> CONVERTER_FIELDS = Set.of("exampleSetFlag", "extensions", "jsonSchema", "types");
    private static final Set<String> VALUE_FIELDS = Set.of("example", "default", "enum", "const");
    private static final Set<String> SCHEMA_MAPS = Set.of("properties", "patternProperties", "dependentSchemas", "$defs", "definitions");

    public static StatsSource read(String contract) throws IOException {
        var result = OpenApiUtils.readAsParseResult(contract);
        var parsed = result.getSwaggerParseResult();
        OpenAPI api = parsed.getOpenAPI();
        if (api == null) {
            throw new IOException("Unable to parse the OpenAPI contract");
        }
        normalize(api);
        var raw = RawOpenApiLoader.load(contract);
        String parsedVersion = result.getVersion() == OpenApiVersion.V20 ? "2.0" : api.getOpenapi();
        String version = raw.map(RawOpenApiDocument::openApiVersion).orElse(parsedVersion);
        return new StatsSource(api, raw, version, countWarnings(result.getVersion(), parsed.getMessages()));
    }

    static long countWarnings(OpenApiVersion dialect, List<String> messages) {
        if (messages == null) {
            return 0;
        }
        // The Swagger 2 converter reparses a serialized OpenAPI model. Its native serializer
        // can expose internal model fields that were absent from the source document.
        return dialect == OpenApiVersion.V20
                ? messages.stream().filter(message -> !converterFieldWarning(message)).count()
                : messages.size();
    }

    private static boolean converterFieldWarning(String message) {
        return message.startsWith("attribute ") && CONVERTER_FIELDS.stream()
                .anyMatch(field -> message.endsWith("." + field + " is unexpected"));
    }

    public static String displayLocation(String location) {
        if (location == null || !location.regionMatches(true, 0, "http", 0, 4) || !location.contains("://")) {
            return location;
        }
        String base = location.split("[?#]", 2)[0];
        return SensitiveDataPolicy.maskUrlPreservingPathForDisplay(base, null);
    }

    private static void normalize(OpenAPI api) {
        if (api.getPaths() == null) {
            api.setPaths(new Paths());
        }
        if (api.getComponents() == null) {
            api.setComponents(new Components());
        }
    }

    public List<String> diagnostics() {
        List<String> issues = new ArrayList<>();
        if (parserWarnings > 0) {
            issues.add("OpenAPI parser reported " + parserWarnings + " diagnostic(s)");
        }
        if (authored.isEmpty()) {
            issues.add("Authored source unavailable. Some statistics use the normalized contract");
        }
        authored.ifPresent(document -> {
            var raw = new StatsRaw(document);
            document.walkObjects((location, node) -> checkReference(raw, location, node));
            issues.addAll(raw.issues());
        });
        return issues.stream().distinct().sorted().toList();
    }

    private static void checkReference(StatsRaw raw, RawNodeLocation location, JsonNode node) {
        JsonNode ref = node.path("$ref");
        if (ref.isTextual() && !insideData(location.pointer())) {
            raw.follow(new Node(new Location(location.file(), location.pointer()), node), ref.textValue());
        }
    }

    private static boolean insideData(String pointer) {
        String[] segments = pointer.split("/", -1);
        boolean examples = false;
        for (int i = 1; i < segments.length; i++) {
            if (isMapKey(segments, i)) {
                continue;
            }
            String segment = segments[i];
            if (VALUE_FIELDS.contains(segment) || (examples && "value".equals(segment))) {
                return true;
            }
            examples |= "examples".equals(segment);
        }
        return false;
    }

    private static boolean isMapKey(String[] segments, int i) {
        String parent = segments[i - 1];
        return SCHEMA_MAPS.contains(parent) || (i == 3 && "components".equals(segments[1]))
                || ("responses".equals(parent) && "default".equals(segments[i]));
    }
}
