package com.endava.cats.openapi.stats;

import com.endava.cats.util.CatsModelUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Collection and pagination evidence for GET responses. */
public final class StatsPagination {
    private static final Set<String> COLLECTION_PROPERTIES = Set.of("items", "results", "records", "data", "values", "entries");
    private static final Set<String> METADATA = Set.of("pagination", "meta", "metadata", "responsemetadata", "page", "links");
    private static final Set<String> PAGE = Set.of("page", "pagenumber", "pageindex");
    private static final Set<String> SIZE = Set.of("limit", "pagesize", "perpage", "maxpagesize", "top");
    private static final Set<String> OFFSET = Set.of("offset", "skip");
    private static final Set<String> CURSOR = Set.of("cursor", "pagetoken", "continuationtoken", "nexttoken",
            "nextpagetoken", "skiptoken", "startingafter", "endingbefore");
    private static final Set<String> NEXT_TOKEN = Set.of("nextcursor", "nextpagetoken", "nexttoken", "continuationtoken", "skiptoken");
    private static final Set<String> NEXT_LINK = Set.of("nextlink", "odatanextlink");
    private static final Set<String> MORE = Set.of("hasmore", "hasnext", "hasnextpage");
    private static final Pattern NEXT_RELATION = Pattern.compile("(?i)\\bnext[ -]page\\b|\\brel\\s*=\\s*[\"']?next\\b");

    private final StatsSchemaShape schemaView;
    private final StatsInventory inventory;

    private StatsPagination(OpenAPI api, StatsInventory inventory) {
        this.schemaView = new StatsSchemaShape(api);
        this.inventory = inventory;
    }

    public static Result analyze(OpenAPI api, StatsInventory inventory) {
        return new StatsPagination(api, inventory).collect(inventory);
    }

    private Result collect(StatsInventory inventory) {
        List<String> missing = new ArrayList<>();
        Map<String, Object> details = new TreeMap<>();
        Map<String, Integer> counts = new TreeMap<>(Map.of("paginationDeclaredOrInferred", 0,
                "collectionWithoutPaginationEvidence", 0, "responseShapeUnknown", 0));
        inventory.paths().stream().filter(op -> "GET".equals(op.site().method()))
                .forEach(op -> collectOperation(op, counts, details, missing));
        return new Result(new StatsSection(counts, Map.of("operations", details)), StatsInventory.sorted(missing.stream()));
    }

    private void collectOperation(StatsOperation op, Map<String, Integer> counts, Map<String, Object> details,
                                  List<String> missing) {
        var detection = detect(op);
        if (detection == null) {
            return;
        }
        counts.merge(detection.state(), 1, Integer::sum);
        details.put(op.site().label(), detection.details());
        if ("collectionWithoutPaginationEvidence".equals(detection.state())) {
            missing.add(op.site().name());
        }
    }

    private Detection detect(StatsOperation op) {
        var signals = new Signals();
        collectExtensions(op, signals);
        List<Shape> shapes = responseShapes(op);
        List<Shape> collections = shapes.stream().filter(shape -> shape.collection).toList();
        collections.stream().map(shape -> collectStyles(op, shape)).forEach(signals::merge);
        if (!signals.styles().isEmpty()) {
            return new Detection("paginationDeclaredOrInferred", signals.styles(), signals.evidence());
        }
        if (!collections.isEmpty()) {
            return new Detection("collectionWithoutPaginationEvidence", Set.of(),
                    StatsInventory.sorted(collections.stream().flatMap(shape -> shape.collectionEvidence.stream())));
        }
        return shapes.stream().anyMatch(shape -> !shape.known)
                ? new Detection("responseShapeUnknown", Set.of(), Set.of()) : null;
    }

    private Signals collectStyles(StatsOperation op, Shape shape) {
        var signals = new Signals();
        List<Parameter> query = op.effective().parameters().stream().filter(p -> "query".equals(p.getIn())).toList();
        List<String> sizes = parameters(query, SIZE, CatsModelUtils::isIntegerSchema);
        List<String> pages = parameters(query, PAGE, CatsModelUtils::isIntegerSchema);
        List<String> offsets = parameters(query, OFFSET, CatsModelUtils::isIntegerSchema);
        List<String> cursors = parameters(query, CURSOR, CatsModelUtils::isStringSchema);
        signals.pair("page", pages, sizes);
        signals.pair("offset", offsets, sizes);
        signals.pair("cursor", cursors, List.copyOf(shape.tokens));

        List<String> keyset = cursors.stream().filter(name -> Set.of("startingafter", "endingbefore").contains(normalize(name))).toList();
        signals.pair("keyset", keyset, List.copyOf(shape.more));
        signals.signal("nextLink", shape.links);
        if (shape.nextLinkHeader) {
            signals.signal("linkHeader", List.of("response header Link with next relation"));
        }
        if (!signals.styles().isEmpty()) {
            signals.evidence().addAll(shape.collectionEvidence);
        }
        return signals;
    }

    private static void collectExtensions(StatsOperation op, Signals signals) {
        Map<String, Object> extensions = op.definition().getExtensions();
        if (extensions == null) {
            return;
        }
        Stream.of("x-pagination", "x-paginated", "x-ms-pageable").filter(name -> enabled(extensions.get(name)))
                .forEach(name -> signals.signal("extension", List.of(name)));
    }

    private static boolean enabled(Object extension) {
        return Boolean.TRUE.equals(extension) || (extension instanceof Map<?, ?> map && !Boolean.FALSE.equals(map.get("enabled"))
                && (!map.containsKey("nextLinkName") || map.get("nextLinkName") != null));
    }

    private boolean nextLinkHeader(StatsOperation op, String code, ApiResponse response) {
        return StatsOperations.entries(response.getHeaders())
                .filter(entry -> "link".equalsIgnoreCase(entry.getKey()))
                .map(entry -> inventory.resolveHeader(op, code, entry.getKey(), entry.getValue())).anyMatch(StatsPagination::documentedNext);
    }

    private static boolean documentedNext(Header header) {
        Object example = header.getExample();
        return nextRelation(header.getDescription()) || (example instanceof String text && nextRelation(text))
                || StatsOperations.entries(header.getExamples()).anyMatch(entry ->
                entry.getValue().getValue() instanceof String value && nextRelation(value));
    }

    private static boolean nextRelation(String text) {
        return text != null && NEXT_RELATION.matcher(text).find();
    }

    private List<Shape> responseShapes(StatsOperation op) {
        var success = op.effective().responses().entrySet().stream()
                .filter(entry -> StatsResponses.inFamily(entry.getKey(), '2')).toList();
        if (success.isEmpty()) {
            return List.of(new Shape());
        }
        return success.stream().filter(entry -> !StatsResponses.bodyless(op, entry.getKey()))
                .flatMap(entry -> shapes(op, entry.getKey(), entry.getValue()).stream()).toList();
    }

    private List<Shape> shapes(StatsOperation op, String code, ApiResponse response) {
        boolean nextLink = nextLinkHeader(op, code, response);
        var media = StatsResponses.mediaTypes(response).toList();
        return media.isEmpty() ? List.of(new Shape()) : media.stream()
                .flatMap(entry -> schemaView.surfaces(entry.getValue().getSchema()).stream())
                .map(surface -> inspectShape(op, surface, nextLink)).toList();
    }

    private Shape inspectShape(StatsOperation op, List<Schema<?>> surface, boolean nextLink) {
        var shape = new Shape();
        shape.nextLinkHeader = nextLink;
        String path = StringUtils.stripEnd(op.site().name(), "/");
        String lastSegment = path.substring(path.lastIndexOf('/') + 1);
        for (Schema<?> schema : surface) {
            shape.known |= CatsModelUtils.getPrimaryType(schema) != null || schema.getProperties() != null;
            if (CatsModelUtils.isArraySchema(schema)) {
                shape.collection("array response");
            }
            StatsOperations.entries(schema.getProperties())
                    .forEach(entry -> inspectProperty(shape, lastSegment, entry.getKey(), entry.getValue()));
        }
        return shape;
    }

    private void inspectProperty(Shape shape, String lastSegment, String field, Schema<?> property) {
        var alternatives = schemaView.alternatives(property);
        if (collectionField(field, lastSegment) && alternatives.stream().anyMatch(CatsModelUtils::isArraySchema)) {
            shape.collection("array response field " + field);
        }
        alternatives.forEach(schema -> shape.continuation(field, field, schema));
        if (METADATA.contains(normalize(field))) {
            alternatives.forEach(schema -> StatsOperations.entries(schema.getProperties())
                    .forEach(child -> schemaView.alternatives(child.getValue())
                            .forEach(resolved -> shape.continuation(child.getKey(), field + "." + child.getKey(), resolved))));
        }
    }

    private static boolean collectionField(String field, String lastSegment) {
        String name = normalize(field);
        String segment = normalize(lastSegment);
        boolean resource = name.equals(segment) || field.toLowerCase(Locale.ROOT).endsWith("_" + segment);
        return !lastSegment.endsWith("}") && (COLLECTION_PROPERTIES.contains(name) || resource);
    }

    private List<String> parameters(List<Parameter> parameters, Set<String> names, Predicate<Schema<?>> type) {
        return parameters.stream().filter(parameter -> names.contains(normalize(parameter.getName())))
                .filter(parameter -> schemaView.alternatives(parameter.getSchema()).stream()
                        .anyMatch(type))
                .map(Parameter::getName).distinct().sorted().toList();
    }

    private static String normalize(String value) {
        return value.replace("_", "").replace("-", "").replace("$", "").replace("@", "")
                .replace(".", "").toLowerCase(Locale.ROOT);
    }

    public record Result(StatsSection section, Set<String> missingPaths) {
    }

    private record Signals(Set<String> styles, Set<String> evidence) {
        Signals() {
            this(new TreeSet<>(), new TreeSet<>());
        }

        void pair(String style, List<String> first, List<String> second) {
            if (!first.isEmpty() && !second.isEmpty()) {
                signal(style, first);
                signal(style, second);
            }
        }

        void merge(Signals other) {
            styles.addAll(other.styles());
            evidence.addAll(other.evidence());
        }

        void signal(String style, Iterable<String> signals) {
            for (String signal : signals) {
                styles.add(style);
                evidence.add(signal);
            }
        }
    }

    private record Detection(String state, Set<String> styles, Set<String> evidence) {
        Map<String, Object> details() {
            return new TreeMap<>(Map.of("state", state, "styles", styles, "evidence", evidence));
        }
    }

    private static final class Shape {
        private final Set<String> collectionEvidence = new TreeSet<>();
        private final Set<String> tokens = new TreeSet<>();
        private final Set<String> links = new TreeSet<>();
        private final Set<String> more = new TreeSet<>();
        private boolean collection;
        private boolean known;
        private boolean nextLinkHeader;

        void collection(String evidence) {
            collection = true;
            collectionEvidence.add(evidence);
        }

        void continuation(String field, String property, Schema<?> schema) {
            String name = normalize(field);
            String evidence = "response field " + property;
            if (NEXT_TOKEN.contains(name) && CatsModelUtils.isStringSchema(schema)) {
                tokens.add(evidence);
            }
            if (NEXT_LINK.contains(name) && CatsModelUtils.isStringSchema(schema)) {
                links.add(evidence);
            }
            if (MORE.contains(name) && CatsModelUtils.isBooleanSchema(schema)) {
                more.add(evidence);
            }
        }
    }
}
