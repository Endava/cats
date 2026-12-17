package com.endava.cats.command.triage;

import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.util.JsonUtils;
import com.google.common.base.Splitter;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Mines working path-parameter values and created resource identifiers from {@code 2XX} exchanges into a
 * {@code --refData} file. Only real contract path templates are emitted, values sent by path-mutating fuzzers or
 * accepted negative tests are ignored, and identifiers later removed by a successful {@code DELETE} are excluded.
 */
final class RefDataMiner {
    private static final String HEADER = """
            # Auto-mined from 2XX exchanges by `cats triage`
            # Pinned path parameters disable runtime resource reuse for that parameter; keep only the entries you need.
            """;
    private static final Set<String> GENERIC_ID_KEYS = Set.of("id", "uuid", "guid");

    private final Map<String, List<String>> directItemParamsByCollection;
    private final Map<String, List<String>> templateParamsByPath;
    private final Map<String, Map<String, Object>> mined = new LinkedHashMap<>();
    private final Set<String> deletedValues = new LinkedHashSet<>();

    RefDataMiner(Set<String> knownPaths) {
        this.directItemParamsByCollection = indexDirectItemParams(knownPaths);
        this.templateParamsByPath = indexTemplateParams(knownPaths);
    }

    void observe(TriageTestCase testCase) {
        if (!ResponseCodeFamily.is2xxCode(testCase.statusCode()) || testCase.expected().expectsOnly4xx()) {
            return;
        }
        String path = testCase.path();
        if ("DELETE".equals(testCase.method())) {
            unmutatedPathParams(testCase).forEach((name, value) -> deletedValues.add(deletionKey(name, value)));
            return;
        }
        if (needsPath(path)) {
            unmutatedPathParams(testCase).forEach((name, value) -> store(path, name, value));
        }
        if ("POST".equals(testCase.method()) && needsCollectionPost(path)) {
            mineCreatedIdentifiers(testCase);
        }
    }

    boolean needsPath(String path) {
        if (path == null || !path.contains("{")) {
            return false;
        }
        List<String> expectedParams = templateParamsByPath.computeIfAbsent(path, RefDataMiner::extractTemplateParamNames);
        if (expectedParams.isEmpty()) {
            return false;
        }
        Map<String, Object> existing = mined.get(path);
        return existing == null || existing.size() < expectedParams.size();
    }

    boolean needsCollectionPost(String collectionPath) {
        List<String> itemParams = directItemParamsByCollection.getOrDefault(collectionPath, List.of());
        if (itemParams.isEmpty()) {
            return false;
        }
        return itemParams.stream().anyMatch(param -> !hasMinedParam(collectionPath + "/{" + param + "}", param));
    }

    private boolean hasMinedParam(String itemPath, String param) {
        Map<String, Object> existing = mined.get(itemPath);
        return existing != null && existing.containsKey(param);
    }

    /**
     * Returns mined values per contract path, excluding identifiers deleted later in the run.
     */
    Map<String, Map<String, Object>> mined() {
        Map<String, Map<String, Object>> live = new LinkedHashMap<>();
        mined.forEach((path, values) -> values.entrySet().stream()
                .filter(this::isNotDeleted)
                .forEach(entry -> live.computeIfAbsent(path, _ -> new LinkedHashMap<>()).put(entry.getKey(), entry.getValue())));
        return live;
    }

    String renderYaml() {
        Map<String, Map<String, Object>> live = mined();
        if (live.isEmpty()) {
            return "# No 2XX path parameters or resource IDs mined from report\n";
        }
        StringBuilder yaml = new StringBuilder(HEADER);
        live.forEach((path, values) -> appendPath(yaml, path, values));
        return yaml.toString();
    }

    private static void appendPath(StringBuilder yaml, String path, Map<String, Object> values) {
        yaml.append(JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(path)).append(":\n");
        values.forEach((name, value) -> yaml.append("  ")
                .append(FieldNames.isSimpleYamlKey(name) ? name : JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(name))
                .append(": ").append(JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(value)).append('\n'));
    }

    private boolean isNotDeleted(Map.Entry<String, Object> entry) {
        return !deletedValues.contains(deletionKey(entry.getKey(), String.valueOf(entry.getValue())));
    }

    private void mineCreatedIdentifiers(TriageTestCase testCase) {
        List<String> itemParams = directItemParamsByCollection.getOrDefault(testCase.path(), List.of());
        if (itemParams.isEmpty()) {
            return;
        }
        testCase.responseJson().filter(JsonElement::isJsonObject)
                .map(JsonElement::getAsJsonObject)
                .ifPresent(body -> body.entrySet().forEach(entry ->
                        mineCreatedIdentifier(testCase.path(), itemParams, entry.getKey(), entry.getValue())));
    }

    private static Map<String, String> unmutatedPathParams(TriageTestCase testCase) {
        Map<String, String> params = new LinkedHashMap<>(extractPathParams(testCase.path(), testCase.url()));
        params.keySet().removeIf(testCase::isPathMutated);
        return params;
    }

    /**
     * Aligns contract segments with the tail of the concrete URL path (tolerating a server base path).
     */
    static Map<String, String> extractPathParams(String contractPath, String url) {
        if (!contractPath.contains("{") || StringUtils.isBlank(url)) {
            return Map.of();
        }
        List<String> contractSegments = Splitter.on('/').splitToList(contractPath);
        List<String> actualSegments = urlPathSegments(url);
        int offset = actualSegments.size() - contractSegments.size();
        if (offset < 0) {
            return Map.of();
        }
        Map<String, String> params = new LinkedHashMap<>();
        IntStream.range(0, contractSegments.size())
                .filter(i -> isTemplate(contractSegments.get(i)) && StringUtils.isNotBlank(actualSegments.get(i + offset)))
                .forEach(i -> params.put(templateName(contractSegments.get(i)), actualSegments.get(i + offset)));
        return params;
    }

    private static List<String> urlPathSegments(String url) {
        try {
            return Optional.ofNullable(URI.create(url).getPath()).map(Splitter.on('/')::splitToList).orElse(List.of());
        } catch (IllegalArgumentException _) {
            return List.of();
        }
    }

    private void mineCreatedIdentifier(String collectionPath, List<String> itemParams, String key, JsonElement value) {
        if (!isIdKey(key) || !value.isJsonPrimitive() || value.getAsJsonPrimitive().isBoolean()) {
            return;
        }
        itemParams.stream()
                .filter(param -> param.equalsIgnoreCase(key) || (GENERIC_ID_KEYS.contains(key.toLowerCase(Locale.ROOT)) && itemParams.size() == 1))
                .findFirst()
                .ifPresent(param -> store(collectionPath + "/{" + param + "}", param, primitiveValue(value.getAsJsonPrimitive())));
    }

    private static Map<String, List<String>> indexDirectItemParams(Set<String> knownPaths) {
        Map<String, List<String>> index = new LinkedHashMap<>();
        for (String candidate : knownPaths) {
            if (candidate == null) {
                continue;
            }
            int lastSlash = candidate.lastIndexOf('/');
            if (lastSlash < 0) {
                continue;
            }
            String tail = candidate.substring(lastSlash + 1);
            if (isTemplate(tail)) {
                String parent = candidate.substring(0, lastSlash);
                index.computeIfAbsent(parent, _ -> new ArrayList<>()).add(templateName(tail));
            }
        }
        return index;
    }

    private static Map<String, List<String>> indexTemplateParams(Set<String> knownPaths) {
        Map<String, List<String>> index = new LinkedHashMap<>();
        for (String path : knownPaths) {
            if (path != null && path.contains("{")) {
                index.put(path, extractTemplateParamNames(path));
            }
        }
        return index;
    }

    private static List<String> extractTemplateParamNames(String path) {
        return Splitter.on('/').splitToStream(path)
                .filter(RefDataMiner::isTemplate)
                .map(RefDataMiner::templateName)
                .distinct()
                .toList();
    }

    private void store(String path, String name, Object value) {
        mined.computeIfAbsent(path, _ -> new LinkedHashMap<>()).putIfAbsent(name, value);
    }

    static boolean isIdKey(String key) {
        return GENERIC_ID_KEYS.contains(key.toLowerCase(Locale.ROOT))
                || key.endsWith("Id") || key.endsWith("ID") || key.toLowerCase(Locale.ROOT).endsWith("_id");
    }

    private static boolean isTemplate(String segment) {
        return segment.length() > 2 && segment.startsWith("{") && segment.endsWith("}") && !segment.contains("/");
    }

    private static String templateName(String segment) {
        return segment.substring(1, segment.length() - 1);
    }

    private static Object primitiveValue(JsonPrimitive primitive) {
        return primitive.isNumber() ? primitive.getAsNumber() : primitive.getAsString();
    }

    private static String deletionKey(String name, String value) {
        return name + "=" + value;
    }
}
