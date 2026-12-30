package com.endava.cats.report;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.util.KeyValuePair;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.StringReader;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Identifies the structural shape of a JSON request body: the HTTP method, the {@code Content-Type} media type,
 * the set of present JSON key paths (with array indices normalized to {@code []}), and the values of declared
 * OpenAPI discriminator properties. Random scalar field values are ignored so unseeded runs targeting the same
 * {@code oneOf}/{@code anyOf} variant or optional-field subset share a shape, while distinct variants do not collide
 * under one scenario key during baseline comparison.
 */
public final class RequestShape {
    static final int MAX_PAYLOAD_LENGTH = 256 * 1024;
    private static final int MAX_DEPTH = 32;
    private static final int MAX_FEATURES = 256;
    private static final int MAX_ARRAY_ELEMENTS = 16;

    private RequestShape() {
    }

    /**
     * Computes the structural shape of the request a test sent without OpenAPI discriminator keys.
     *
     * @param testCase the test case, possibly null
     * @return 16 hex characters, or {@code null} when the request has no structured JSON body
     */
    public static String of(CatsTestCase testCase) {
        return of(testCase, Set.of());
    }

    /**
     * Computes the structural shape of the request a test sent.
     *
     * @param testCase          the test case, possibly null
     * @param discriminatorKeys OpenAPI discriminator keys (e.g. {@code payload#type} or {@code type}), possibly null
     * @return 16 hex characters, or {@code null} when the request has no structured JSON body
     */
    public static String of(CatsTestCase testCase, Collection<String> discriminatorKeys) {
        return of(testCase, DiscriminatorPaths.of(discriminatorKeys));
    }

    /**
     * Computes the structural shape of the request a test sent, reusing discriminator paths prepared once for many tests.
     *
     * @param testCase           the test case, possibly null
     * @param discriminatorPaths the prepared OpenAPI discriminator paths
     * @return 16 hex characters, or {@code null} when the request has no structured JSON body
     */
    public static String of(CatsTestCase testCase, DiscriminatorPaths discriminatorPaths) {
        return testCase == null ? null : of(testCase.getRequest(), discriminatorPaths);
    }

    /**
     * Computes the structural shape of a request without OpenAPI discriminator keys.
     *
     * @param request the request, possibly null
     * @return 16 hex characters, or {@code null} when the request has no structured JSON body
     */
    public static String of(CatsRequest request) {
        return of(request, Set.of());
    }

    /**
     * Computes the structural shape of a request.
     *
     * @param request           the request, possibly null
     * @param discriminatorKeys OpenAPI discriminator keys (e.g. {@code payload#type} or {@code type}), possibly null
     * @return 16 hex characters, or {@code null} when the request has no structured JSON body
     */
    public static String of(CatsRequest request, Collection<String> discriminatorKeys) {
        return of(request, DiscriminatorPaths.of(discriminatorKeys));
    }

    private static String of(CatsRequest request, DiscriminatorPaths discriminatorPaths) {
        if (request == null) {
            return null;
        }
        JsonElement root = parseStructuredJson(request.getPayload());
        if (root == null) {
            return null;
        }
        Walker walker = new Walker(discriminatorPaths, new TreeSet<>());
        if (!walker.collect(root, "", "", 0)) {
            return null;
        }
        String canonical = StringUtils.defaultString(request.getHttpMethod()).toUpperCase(Locale.ROOT)
                + "\n" + contentType(request)
                + "\n" + String.join("\n", walker.features());
        return DigestUtils.sha256Hex(canonical).substring(0, 16);
    }

    private static JsonElement parseStructuredJson(String payload) {
        if (StringUtils.isBlank(payload) || payload.length() > MAX_PAYLOAD_LENGTH) {
            return null;
        }
        String trimmed = payload.trim();
        if ((!trimmed.startsWith("{") && !trimmed.startsWith("[")) || exceedsMaxNesting(trimmed)) {
            return null;
        }
        try (JsonReader reader = new JsonReader(new StringReader(trimmed))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement parsed = JsonParser.parseReader(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                return null;
            }
            return parsed.isJsonObject() || parsed.isJsonArray() ? parsed : null;
        } catch (JsonParseException | IOException _) {
            return null;
        }
    }

    private static boolean exceedsMaxNesting(String json) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                inString = escaped || c != '"';
                escaped = !escaped && c == '\\';
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{' || c == '[') {
                if (++depth > MAX_DEPTH) {
                    return true;
                }
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        return false;
    }

    /**
     * OpenAPI discriminator keys normalized for matching JSON paths, prepared once so they can be reused across requests.
     *
     * @param paths          normalized discriminator paths, using {@code .} as the nesting separator
     * @param nestedSuffixes nested discriminator paths prefixed with {@code .}, matched against the end of a JSON path
     */
    public record DiscriminatorPaths(Set<String> paths, List<String> nestedSuffixes) {
        public DiscriminatorPaths {
            paths = Set.copyOf(paths);
            nestedSuffixes = List.copyOf(nestedSuffixes);
        }

        /**
         * Normalizes OpenAPI discriminator keys such as {@code payload#type} or {@code type}.
         *
         * @param keys the discriminator keys, possibly null
         * @return the prepared discriminator paths
         */
        public static DiscriminatorPaths of(Collection<String> keys) {
            Set<String> paths = normalizeDiscriminators(keys);
            return new DiscriminatorPaths(paths, paths.stream().filter(path -> path.contains(".")).map(path -> "." + path).toList());
        }

        private static Set<String> normalizeDiscriminators(Collection<String> keys) {
            return Optional.ofNullable(keys).orElse(List.of()).stream()
                    .filter(StringUtils::isNotBlank)
                    .map(key -> key.replace('#', '.').toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());
        }

        boolean matches(String plainPath) {
            if (paths.isEmpty() || plainPath.isEmpty()) {
                return false;
            }
            String lower = plainPath.toLowerCase(Locale.ROOT);
            return paths.contains(lower) || nestedSuffixes.stream().anyMatch(lower::endsWith);
        }
    }

    private static String contentType(CatsRequest request) {
        return Optional.ofNullable(request.getHeaders()).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .filter(header -> "content-type".equalsIgnoreCase(header.getKey()))
                .map(KeyValuePair::getValue)
                .map(value -> Objects.toString(value, ""))
                .filter(StringUtils::isNotBlank)
                .findFirst()
                .map(RequestShape::mediaTypeOf)
                .orElse("");
    }

    private static String mediaTypeOf(String headerValue) {
        int semicolon = headerValue.indexOf(';');
        String type = semicolon >= 0 ? headerValue.substring(0, semicolon) : headerValue;
        return type.trim().toLowerCase(Locale.ROOT);
    }

    private record Walker(DiscriminatorPaths discriminators, Set<String> features) {
        boolean collect(JsonElement element, String structuralPath, String plainPath, int depth) {
            if (depth > MAX_DEPTH || features.size() >= MAX_FEATURES) {
                return false;
            }
            if (element instanceof JsonObject obj) {
                return collectObject(obj, structuralPath, plainPath, depth);
            }
            if (element instanceof JsonArray arr) {
                return collectArray(arr, structuralPath, plainPath, depth);
            }
            if (element instanceof JsonPrimitive primitive && discriminators.matches(plainPath)) {
                return addFeature("disc:" + structuralPath + "=" + primitive.getAsString());
            }
            return true;
        }

        private boolean collectObject(JsonObject obj, String structuralPath, String plainPath, int depth) {
            if (!addFeature(structuralPath.isEmpty() ? "$" : structuralPath)) {
                return false;
            }
            for (var entry : obj.entrySet()) {
                String key = entry.getKey();
                String childStructural = structuralPath.isEmpty() ? key : structuralPath + "." + key;
                String childPlain = plainPath.isEmpty() ? key : plainPath + "." + key;
                if (!addFeature(childStructural) || !collect(entry.getValue(), childStructural, childPlain, depth + 1)) {
                    return false;
                }
            }
            return true;
        }

        private boolean collectArray(JsonArray arr, String structuralPath, String plainPath, int depth) {
            String arrayPath = structuralPath.isEmpty() ? "[]" : structuralPath + "[]";
            if (!addFeature(arrayPath)) {
                return false;
            }
            int limit = Math.min(arr.size(), MAX_ARRAY_ELEMENTS);
            for (int i = 0; i < limit; i++) {
                if (!collect(arr.get(i), arrayPath, plainPath, depth + 1)) {
                    return false;
                }
            }
            return true;
        }

        private boolean addFeature(String feature) {
            features.add(feature);
            return features.size() < MAX_FEATURES;
        }
    }
}
