package com.endava.cats.openapi.diff;

import com.endava.cats.openapi.diff.SpecDiffModels.BreakingChange;
import com.endava.cats.openapi.diff.SpecDiffModels.ChangeType;
import com.endava.cats.openapi.diff.SpecDiffModels.OperationChange;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffResult;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computes a transitive, cycle-safe structural diff between a base and target {@link OpenAPI} specification.
 * <p>
 * Path templates are normalized ({@code /users/{id}} &rarr; {@code /users/{}}) so path-parameter renames are
 * reported as {@code MODIFIED} + {@code PATH_PARAM_RENAMED} breaking changes rather than spurious remove+add pairs.
 */
public final class OpenApiSpecDiff {
    private static final Pattern PATH_PARAM_PATTERN = Pattern.compile("\\{([^/}]+)}");

    private OpenApiSpecDiff() {
    }

    public static SpecDiffResult diff(String baseLabel, OpenAPI base, OpenAPI target) {
        Map<NormalizedOpKey, IndexedOperation> baseOps = indexOperations(base);
        Map<NormalizedOpKey, IndexedOperation> targetOps = indexOperations(target);

        List<OperationChange> changes = new ArrayList<>();
        List<BreakingChange> breakingChanges = new ArrayList<>();

        for (Map.Entry<NormalizedOpKey, IndexedOperation> entry : targetOps.entrySet()) {
            IndexedOperation targetOp = entry.getValue();
            IndexedOperation baseOp = baseOps.get(entry.getKey());
            if (baseOp == null) {
                changes.add(new OperationChange(targetOp.method(), targetOp.rawPath(), ChangeType.ADDED, List.of("operation")));
            } else {
                compareMatchedOperation(base, target, baseOp, targetOp, changes, breakingChanges);
            }
        }
        for (Map.Entry<NormalizedOpKey, IndexedOperation> entry : baseOps.entrySet()) {
            if (!targetOps.containsKey(entry.getKey())) {
                IndexedOperation removedOp = entry.getValue();
                changes.add(new OperationChange(removedOp.method(), removedOp.rawPath(), ChangeType.REMOVED, List.of("operation")));
                breakingChanges.add(new BreakingChange(removedOp.method(), removedOp.rawPath(),
                        "OPERATION_REMOVED", "Operation %s %s was removed".formatted(removedOp.method(), removedOp.rawPath())));
            }
        }
        return new SpecDiffResult(baseLabel, changes, breakingChanges);
    }

    static String normalizePathTemplate(String path) {
        if (path == null) {
            return "";
        }
        return PATH_PARAM_PATTERN.matcher(path).replaceAll("{}");
    }

    private record NormalizedOpKey(String method, String normalizedPath) {
    }

    private record IndexedOperation(String method, String rawPath, PathItem pathItem, Operation operation) {
    }

    private static Map<NormalizedOpKey, IndexedOperation> indexOperations(OpenAPI openAPI) {
        Map<NormalizedOpKey, IndexedOperation> index = new LinkedHashMap<>();
        if (openAPI == null || openAPI.getPaths() == null) {
            return index;
        }
        openAPI.getPaths().forEach((path, pathItem) -> {
            if (pathItem != null && pathItem.readOperationsMap() != null) {
                String normalizedPath = normalizePathTemplate(path);
                pathItem.readOperationsMap().forEach((httpMethod, operation) -> {
                    if (httpMethod != null && operation != null) {
                        String method = httpMethod.name().toUpperCase(Locale.ROOT);
                        index.put(new NormalizedOpKey(method, normalizedPath),
                                new IndexedOperation(method, path, pathItem, operation));
                    }
                });
            }
        });
        return index;
    }

    private static void compareMatchedOperation(OpenAPI baseApi, OpenAPI targetApi,
                                                IndexedOperation baseOp, IndexedOperation targetOp,
                                                List<OperationChange> changes, List<BreakingChange> breakingChanges) {
        Set<String> changedFacets = new TreeSet<>();
        Set<String> referencedSchemas = new LinkedHashSet<>();

        detectPathParamRenames(baseOp, targetOp, changedFacets, breakingChanges);

        Map<String, Parameter> baseParams = effectiveParameters(baseApi, baseOp);
        Map<String, Parameter> targetParams = effectiveParameters(targetApi, targetOp);
        diffParameters(baseApi, targetApi, baseParams, targetParams, referencedSchemas, changedFacets);

        RequestBody baseBody = resolveRequestBody(baseApi, baseOp.operation().getRequestBody());
        RequestBody targetBody = resolveRequestBody(targetApi, targetOp.operation().getRequestBody());
        if (!fingerprintRequestBody(baseApi, baseBody, referencedSchemas)
                .equals(fingerprintRequestBody(targetApi, targetBody, referencedSchemas))) {
            changedFacets.add("requestBody");
        }

        ApiResponses baseResponses = baseOp.operation().getResponses();
        ApiResponses targetResponses = targetOp.operation().getResponses();
        ApiResponses resolvedBaseResponses = resolveResponses(baseApi, baseResponses);
        ApiResponses resolvedTargetResponses = resolveResponses(targetApi, targetResponses);
        diffResponses(baseApi, targetApi, resolvedBaseResponses, resolvedTargetResponses, referencedSchemas, changedFacets);

        if (!fingerprintSecurity(baseApi, baseOp.operation()).equals(fingerprintSecurity(targetApi, targetOp.operation()))) {
            changedFacets.add("security");
        }
        appendChangedSchemaFacets(baseApi, targetApi, referencedSchemas, changedFacets);

        var pair = new BreakingChangeDetector.OperationPair(baseApi, targetApi, targetOp.method(), targetOp.rawPath());
        BreakingChangeDetector.detectParameterBreaks(pair, baseParams, targetParams, breakingChanges);
        BreakingChangeDetector.detectRequestBodyBreaks(pair, baseBody, targetBody, breakingChanges);
        // An absent responses section describes no response contract to compare.
        if (baseResponses != null && targetResponses != null) {
            BreakingChangeDetector.detectResponseBreaks(pair, resolvedBaseResponses, resolvedTargetResponses, breakingChanges);
        }

        ChangeType type = changedFacets.isEmpty() ? ChangeType.UNCHANGED : ChangeType.MODIFIED;
        changes.add(new OperationChange(targetOp.method(), targetOp.rawPath(), type, List.copyOf(changedFacets)));
    }

    private static void detectPathParamRenames(IndexedOperation baseOp, IndexedOperation targetOp,
                                               Set<String> changedFacets, List<BreakingChange> breakingChanges) {
        List<String> baseNames = extractPathParamNames(baseOp.rawPath());
        List<String> targetNames = extractPathParamNames(targetOp.rawPath());
        int count = Math.min(baseNames.size(), targetNames.size());
        for (int i = 0; i < count; i++) {
            if (!baseNames.get(i).equals(targetNames.get(i))) {
                changedFacets.add("pathParam:" + baseNames.get(i) + "->" + targetNames.get(i));
                breakingChanges.add(new BreakingChange(targetOp.method(), targetOp.rawPath(),
                        "PATH_PARAM_RENAMED",
                        "Path parameter renamed from {%s} to {%s}".formatted(baseNames.get(i), targetNames.get(i))));
            }
        }
    }

    private static List<String> extractPathParamNames(String path) {
        List<String> names = new ArrayList<>();
        Matcher matcher = PATH_PARAM_PATTERN.matcher(path);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    private static Map<String, Parameter> effectiveParameters(OpenAPI api, IndexedOperation op) {
        Map<String, Parameter> resolved = new TreeMap<>();
        addResolvedParameters(api, op.pathItem().getParameters(), resolved);
        addResolvedParameters(api, op.operation().getParameters(), resolved);
        return resolved;
    }

    private static void addResolvedParameters(OpenAPI api, List<Parameter> params, Map<String, Parameter> target) {
        if (params == null) {
            return;
        }
        for (Parameter param : params) {
            Parameter resolved = resolveParameter(api, param);
            if (resolved != null && resolved.getName() != null) {
                String in = Optional.ofNullable(resolved.getIn()).orElse("query").toLowerCase(Locale.ROOT);
                target.put(in + ":" + resolved.getName(), resolved);
            }
        }
    }

    private static Parameter resolveParameter(OpenAPI api, Parameter param) {
        if (param == null || param.get$ref() == null) {
            return param;
        }
        String name = SchemaFingerprinter.extractRefName(param.get$ref());
        return Optional.ofNullable(api).map(OpenAPI::getComponents).map(Components::getParameters)
                .map(map -> map.get(name)).orElse(param);
    }

    private static void diffParameters(OpenAPI baseApi, OpenAPI targetApi,
                                       Map<String, Parameter> baseParams, Map<String, Parameter> targetParams,
                                       Set<String> referencedSchemas, Set<String> changedFacets) {
        Set<String> allKeys = new TreeSet<>(baseParams.keySet());
        allKeys.addAll(targetParams.keySet());
        for (String key : allKeys) {
            Parameter baseParam = baseParams.get(key);
            Parameter targetParam = targetParams.get(key);
            if (baseParam == null || targetParam == null
                    || !fingerprintParameter(baseApi, baseParam, referencedSchemas)
                    .equals(fingerprintParameter(targetApi, targetParam, referencedSchemas))) {
                Parameter sample = targetParam != null ? targetParam : baseParam;
                String in = Optional.ofNullable(sample.getIn()).orElse("query").toLowerCase(Locale.ROOT);
                changedFacets.add(in + "Param:" + sample.getName());
            }
        }
    }

    private static String fingerprintParameter(OpenAPI api, Parameter param, Set<String> referencedSchemas) {
        return "in=" + param.getIn()
                + "|req=" + Boolean.TRUE.equals(param.getRequired())
                + "|dep=" + Boolean.TRUE.equals(param.getDeprecated())
                + "|style=" + param.getStyle()
                + "|explode=" + param.getExplode()
                + "|example=" + param.getExample()
                + "|examples=" + fingerprintExamplesMap(api, param.getExamples())
                + "|schema=" + SchemaFingerprinter.fingerprint(api, param.getSchema(), referencedSchemas)
                + "|content=" + fingerprintContent(api, param.getContent(), referencedSchemas);
    }

    private static RequestBody resolveRequestBody(OpenAPI api, RequestBody body) {
        if (body == null || body.get$ref() == null) {
            return body;
        }
        String name = SchemaFingerprinter.extractRefName(body.get$ref());
        return Optional.ofNullable(api).map(OpenAPI::getComponents).map(Components::getRequestBodies)
                .map(map -> map.get(name)).orElse(body);
    }

    private static String fingerprintRequestBody(OpenAPI api, RequestBody body, Set<String> referencedSchemas) {
        if (body == null) {
            return "none";
        }
        return "req=" + Boolean.TRUE.equals(body.getRequired())
                + "|content=" + fingerprintContent(api, body.getContent(), referencedSchemas);
    }

    private static ApiResponses resolveResponses(OpenAPI api, ApiResponses responses) {
        ApiResponses resolved = new ApiResponses();
        if (responses != null) {
            responses.forEach((code, resp) -> resolved.addApiResponse(code, resolveApiResponse(api, resp)));
        }
        return resolved;
    }

    private static ApiResponse resolveApiResponse(OpenAPI api, ApiResponse response) {
        if (response == null || response.get$ref() == null) {
            return response;
        }
        String name = SchemaFingerprinter.extractRefName(response.get$ref());
        return Optional.ofNullable(api).map(OpenAPI::getComponents).map(Components::getResponses)
                .map(map -> map.get(name)).orElse(response);
    }

    private static void diffResponses(OpenAPI baseApi, OpenAPI targetApi,
                                      ApiResponses baseResponses, ApiResponses targetResponses,
                                      Set<String> referencedSchemas, Set<String> changedFacets) {
        Set<String> allCodes = new TreeSet<>(baseResponses.keySet());
        allCodes.addAll(targetResponses.keySet());
        for (String code : allCodes) {
            ApiResponse baseResp = baseResponses.get(code);
            ApiResponse targetResp = targetResponses.get(code);
            if (!fingerprintResponse(baseApi, baseResp, referencedSchemas)
                    .equals(fingerprintResponse(targetApi, targetResp, referencedSchemas))) {
                changedFacets.add("response:" + code);
            }
        }
    }

    private static String fingerprintResponse(OpenAPI api, ApiResponse response, Set<String> referencedSchemas) {
        if (response == null) {
            return "none";
        }
        return "headers=" + fingerprintHeaders(api, response.getHeaders(), referencedSchemas)
                + "|content=" + fingerprintContent(api, response.getContent(), referencedSchemas);
    }

    private static String fingerprintHeaders(OpenAPI api, Map<String, Header> headers, Set<String> referencedSchemas) {
        if (headers == null || headers.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        new TreeMap<>(headers).forEach((name, header) -> {
            Header resolved = resolveHeader(api, header);
            sb.append(name).append(':')
                    .append(resolved == null ? "null"
                            : Boolean.TRUE.equals(resolved.getRequired()) + ":"
                            + SchemaFingerprinter.fingerprint(api, resolved.getSchema(), referencedSchemas))
                    .append(',');
        });
        return sb.append('}').toString();
    }

    private static Header resolveHeader(OpenAPI api, Header header) {
        if (header == null || header.get$ref() == null) {
            return header;
        }
        String name = SchemaFingerprinter.extractRefName(header.get$ref());
        return Optional.ofNullable(api).map(OpenAPI::getComponents).map(Components::getHeaders)
                .map(map -> map.get(name)).orElse(header);
    }

    private static String fingerprintContent(OpenAPI api, Content content, Set<String> referencedSchemas) {
        if (content == null || content.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        new TreeMap<>(content).forEach((mediaType, mt) -> sb.append(mediaType).append(':')
                .append(fingerprintMediaType(api, mt, referencedSchemas)).append(','));
        return sb.append('}').toString();
    }

    private static String fingerprintMediaType(OpenAPI api, MediaType mediaType, Set<String> referencedSchemas) {
        if (mediaType == null) {
            return "null";
        }
        return SchemaFingerprinter.fingerprint(api, mediaType.getSchema(), referencedSchemas)
                + "|example=" + mediaType.getExample()
                + "|examples=" + fingerprintExamplesMap(api, mediaType.getExamples());
    }

    private static String fingerprintExamplesMap(OpenAPI api, Map<String, io.swagger.v3.oas.models.examples.Example> examples) {
        if (examples == null || examples.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        new TreeMap<>(examples).forEach((name, example) -> {
            io.swagger.v3.oas.models.examples.Example resolved = resolveExample(api, example);
            sb.append(name).append(':')
                    .append(resolved == null ? "null" : Objects.toString(resolved.getValue()) + "|" + resolved.getExternalValue())
                    .append(',');
        });
        return sb.append('}').toString();
    }

    private static io.swagger.v3.oas.models.examples.Example resolveExample(OpenAPI api,
                                                                            io.swagger.v3.oas.models.examples.Example example) {
        if (example == null || example.get$ref() == null) {
            return example;
        }
        String name = SchemaFingerprinter.extractRefName(example.get$ref());
        return Optional.ofNullable(api).map(OpenAPI::getComponents).map(Components::getExamples)
                .map(map -> map.get(name)).orElse(example);
    }

    private static String fingerprintSecurity(OpenAPI api, Operation operation) {
        List<SecurityRequirement> effective = operation.getSecurity() != null
                ? operation.getSecurity()
                : Optional.ofNullable(api).map(OpenAPI::getSecurity).orElse(List.of());
        if (effective.isEmpty()) {
            return "[]";
        }
        Map<String, SecurityScheme> schemes = Optional.ofNullable(api)
                .map(OpenAPI::getComponents).map(Components::getSecuritySchemes).orElse(Map.of());
        return effective.stream()
                .map(req -> fingerprintSecurityRequirement(req, schemes))
                .sorted()
                .toList()
                .toString();
    }

    private static String fingerprintSecurityRequirement(SecurityRequirement req, Map<String, SecurityScheme> schemes) {
        if (req == null || req.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        new TreeMap<>(req).forEach((schemeName, scopes) -> {
            List<String> sortedScopes = scopes == null ? List.of()
                    : scopes.stream().filter(Objects::nonNull).sorted(Comparator.naturalOrder()).toList();
            SecurityScheme scheme = schemes.get(schemeName);
            String schemeDef = scheme == null ? ""
                    : "|" + scheme.getType() + "|" + scheme.getIn() + "|" + scheme.getName() + "|" + scheme.getScheme();
            sb.append(schemeName).append(schemeDef).append('=').append(sortedScopes).append(',');
        });
        return sb.append('}').toString();
    }

    private static void appendChangedSchemaFacets(OpenAPI baseApi, OpenAPI targetApi,
                                                  Set<String> referencedSchemas, Set<String> changedFacets) {
        for (String schemaName : referencedSchemas) {
            String baseFp = SchemaFingerprinter.fingerprintComponentSchema(baseApi, schemaName);
            String targetFp = SchemaFingerprinter.fingerprintComponentSchema(targetApi, schemaName);
            if (!baseFp.equals(targetFp)) {
                changedFacets.add("schema:" + schemaName);
            }
        }
    }
}
