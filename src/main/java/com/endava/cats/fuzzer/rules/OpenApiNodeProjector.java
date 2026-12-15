package com.endava.cats.fuzzer.rules;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleTarget;
import com.endava.cats.openapi.OpenApiSchemaFlattener;
import com.endava.cats.openapi.OpenApiSchemaFlattener.FlattenedObjectSchema;
import com.endava.cats.openapi.handler.api.SchemaLocation;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.servers.Server;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

public final class OpenApiNodeProjector {
    private static final Pattern TEMPLATE_VAR = Pattern.compile("\\{[^/]+}");

    private OpenApiNodeProjector() {
    }

    public record ProjectedNode(String contractName, String location, JsonObject data, String json) {
        static ProjectedNode of(String contractName, String location, JsonObject data) {
            return new ProjectedNode(contractName, location, data, JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(data));
        }
    }

    public static List<ProjectedNode> project(LoadedContract contract, RuleTarget target) {
        if (contract == null || contract.openApi() == null || target == null) {
            return List.of();
        }
        JsonObject contractMeta = buildContractObject(contract);
        return switch (target) {
            case CONTRACT -> projectContract(contract, contractMeta);
            case SERVER -> projectServers(contract, contractMeta);
            case OPERATION -> projectOperations(contract, contractMeta);
            case PARAMETER -> projectParameters(contract, contractMeta);
            case RESPONSE -> projectResponses(contract, contractMeta);
            case SCHEMA -> projectSchemas(contract, contractMeta);
            case PROPERTY -> projectProperties(contract, contractMeta);
        };
    }

    public static JsonObject buildContractMeta(LoadedContract contract) {
        return buildContractObject(contract);
    }

    private static List<ProjectedNode> projectContract(LoadedContract contract, JsonObject contractMeta) {
        JsonObject node = contractMeta.deepCopy();
        node.add("contract", contractMeta.deepCopy());
        return List.of(ProjectedNode.of(contract.name(), "contract", node));
    }

    private static JsonObject buildContractObject(LoadedContract contract) {
        OpenAPI api = contract.openApi();
        JsonObject obj = new JsonObject();
        obj.addProperty("name", contract.name());
        obj.addProperty("openApiVersion", StringUtils.defaultIfBlank(contract.openApiVersion(),
                StringUtils.defaultString(api.getOpenapi())));
        populateInfo(api.getInfo(), obj);
        obj.add("servers", toJsonArray(extractServerUrls(api.getServers())));
        obj.add("securitySchemes", toJsonArray(extractSecuritySchemeNames(api)));
        obj.addProperty("pathsCount", api.getPaths() == null ? 0 : api.getPaths().size());
        obj.addProperty("schemasCount", OpenApiUtils.getComponentSchemas(api).size());
        copyExtensions(api.getExtensions(), obj);
        if (api.getInfo() != null) {
            copyExtensions(api.getInfo().getExtensions(), obj);
        }
        return obj;
    }

    private static void populateInfo(Info info, JsonObject obj) {
        if (info == null) {
            return;
        }
        addStringIfNotNull(obj, "title", info.getTitle());
        addStringIfNotNull(obj, "description", info.getDescription());
        addStringIfNotNull(obj, "version", info.getVersion());
        Contact contact = info.getContact();
        if (contact != null) {
            JsonObject contactObj = new JsonObject();
            addStringIfNotNull(contactObj, "name", contact.getName());
            addStringIfNotNull(contactObj, "email", contact.getEmail());
            addStringIfNotNull(contactObj, "url", contact.getUrl());
            obj.add("contact", contactObj);
        }
        License license = info.getLicense();
        if (license != null) {
            JsonObject licenseObj = new JsonObject();
            addStringIfNotNull(licenseObj, "name", license.getName());
            addStringIfNotNull(licenseObj, "url", license.getUrl());
            obj.add("license", licenseObj);
        }
    }

    private static List<ProjectedNode> projectServers(LoadedContract contract, JsonObject contractMeta) {
        List<Server> servers = contract.openApi().getServers();
        if (CatsUtil.isEmpty(servers)) {
            return List.of();
        }
        List<ProjectedNode> nodes = new ArrayList<>();
        for (int i = 0; i < servers.size(); i++) {
            Server srv = servers.get(i);
            if (srv == null) {
                continue;
            }
            JsonObject obj = new JsonObject();
            String url = StringUtils.defaultString(srv.getUrl());
            obj.addProperty("url", url);
            populateParsedUrlParts(url, obj);
            addStringIfNotNull(obj, "description", srv.getDescription());
            obj.addProperty("hasVariables", srv.getVariables() != null && !srv.getVariables().isEmpty());
            copyExtensions(srv.getExtensions(), obj);
            obj.add("contract", contractMeta.deepCopy());
            nodes.add(ProjectedNode.of(contract.name(), "server[%d] %s".formatted(i, url), obj));
        }
        return nodes;
    }

    private static void populateParsedUrlParts(String rawUrl, JsonObject obj) {
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("/")) {
            obj.addProperty("scheme", "relative");
            obj.addProperty("basePath", trimmed);
            return;
        }
        try {
            URI uri = URI.create(TEMPLATE_VAR.matcher(trimmed).replaceAll("placeholder"));
            addStringIfNotNull(obj, "scheme", uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT));
            addStringIfNotNull(obj, "host", uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT));
            addStringIfNotNull(obj, "basePath", StringUtils.defaultString(uri.getPath()));
        } catch (IllegalArgumentException _) {
            obj.addProperty("scheme", "unparseable");
        }
    }

    private static List<ProjectedNode> projectOperations(LoadedContract contract, JsonObject contractMeta) {
        OpenAPI api = contract.openApi();
        if (api.getPaths() == null) {
            return List.of();
        }
        List<ProjectedNode> nodes = new ArrayList<>();
        api.getPaths().forEach((path, item) -> {
            if (item == null || item.readOperationsMap() == null) {
                return;
            }
            item.readOperationsMap().forEach((method, op) -> {
                if (method != null && op != null) {
                    nodes.add(buildOperationNode(new ProjectionCtx(contract, contractMeta), new OpRef(method.name(), path), op));
                }
            });
        });
        return nodes;
    }

    private static ProjectedNode buildOperationNode(ProjectionCtx ctx, OpRef opRef, Operation op) {
        JsonObject obj = new JsonObject();
        obj.addProperty("path", opRef.path());
        obj.addProperty("method", opRef.method());
        addStringIfNotNull(obj, "operationId", op.getOperationId());
        addStringIfNotNull(obj, "summary", op.getSummary());
        addStringIfNotNull(obj, "description", op.getDescription());
        obj.addProperty("deprecated", Boolean.TRUE.equals(op.getDeprecated()));
        obj.add("tags", toJsonArray(op.getTags() == null ? List.of() : op.getTags()));
        populateEffectiveSecurity(ctx.contract().openApi(), op, obj);
        obj.add("responseCodes", toJsonArray(op.getResponses() == null ? List.of() : new TreeSet<>(op.getResponses().keySet())));
        obj.add("requestMediaTypes", toJsonArray(extractRequestMediaTypes(op, ctx.contract().openApi())));
        obj.addProperty("hasRequestBody", op.getRequestBody() != null);
        copyExtensions(op.getExtensions(), obj);
        obj.add("contract", ctx.contractMeta().deepCopy());
        return ProjectedNode.of(ctx.contract().name(), opRef.label(), obj);
    }

    private static void populateEffectiveSecurity(OpenAPI api, Operation op, JsonObject obj) {
        List<SecurityRequirement> effective = op.getSecurity() != null ? op.getSecurity() : api.getSecurity();
        Set<String> schemeNames = new TreeSet<>();
        Set<String> scopes = new TreeSet<>();
        if (CatsUtil.isNotEmpty(effective)) {
            boolean hasAnonymousFallback = effective.stream().anyMatch(r -> r == null || r.isEmpty());
            if (!hasAnonymousFallback) {
                for (SecurityRequirement req : effective) {
                    req.forEach((scheme, reqScopes) -> {
                        schemeNames.add(scheme);
                        if (CatsUtil.isNotEmpty(reqScopes)) {
                            scopes.addAll(reqScopes);
                        }
                    });
                }
            }
        }
        obj.add("security", toJsonArray(schemeNames));
        obj.add("scopes", toJsonArray(scopes));
    }

    private static List<ProjectedNode> projectParameters(LoadedContract contract, JsonObject contractMeta) {
        OpenAPI api = contract.openApi();
        if (api.getPaths() == null) {
            return List.of();
        }
        ProjectionCtx ctx = new ProjectionCtx(contract, contractMeta);
        @SuppressWarnings("rawtypes")
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(api);
        List<ProjectedNode> nodes = new ArrayList<>();
        api.getPaths().forEach((path, item) -> {
            if (item == null || item.readOperationsMap() == null) {
                return;
            }
            item.readOperationsMap().forEach((method, op) -> {
                if (method == null || op == null) {
                    return;
                }
                OpRef opRef = new OpRef(method.name(), path);
                for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(item, op, api)) {
                    nodes.add(buildParameterNode(ctx, opRef, param, components));
                }
            });
        });
        return nodes;
    }

    @SuppressWarnings("rawtypes")
    private static ProjectedNode buildParameterNode(ProjectionCtx ctx, OpRef opRef, Parameter param,
                                                    Map<String, Schema> components) {
        JsonObject obj = new JsonObject();
        obj.addProperty("method", opRef.method());
        obj.addProperty("path", opRef.path());
        addStringIfNotNull(obj, "name", param.getName());
        addStringIfNotNull(obj, "in", param.getIn() == null ? null : param.getIn().toLowerCase(Locale.ROOT));
        obj.addProperty("required", Boolean.TRUE.equals(param.getRequired()));
        obj.addProperty("deprecated", Boolean.TRUE.equals(param.getDeprecated()));
        addStringIfNotNull(obj, "description", param.getDescription());
        Schema<?> schema = CatsModelUtils.resolveSchema(param.getSchema(), components);
        addStringIfNotNull(obj, "type", schema == null ? null : CatsModelUtils.getPrimaryType(schema));
        addStringIfNotNull(obj, "format", schema == null ? null : schema.getFormat());
        obj.add("enum", toJsonArray(extractEnumStrings(schema)));
        obj.addProperty("hasExample", param.getExample() != null
                || (param.getExamples() != null && !param.getExamples().isEmpty())
                || (schema != null && (schema.getExample() != null || CatsUtil.isNotEmpty(schema.getExamples()))));
        copyExtensions(param.getExtensions(), obj);
        obj.add("contract", ctx.contractMeta().deepCopy());
        return ProjectedNode.of(ctx.contract().name(),
                "%s param '%s' (%s)".formatted(opRef.label(), param.getName(), param.getIn()), obj);
    }

    private static List<ProjectedNode> projectResponses(LoadedContract contract, JsonObject contractMeta) {
        OpenAPI api = contract.openApi();
        if (api.getPaths() == null) {
            return List.of();
        }
        ProjectionCtx ctx = new ProjectionCtx(contract, contractMeta);
        List<ProjectedNode> nodes = new ArrayList<>();
        api.getPaths().forEach((path, item) -> {
            if (item == null || item.readOperationsMap() == null) {
                return;
            }
            item.readOperationsMap().forEach((method, op) -> {
                if (method != null && op != null && op.getResponses() != null) {
                    OpRef opRef = new OpRef(method.name(), path);
                    op.getResponses().forEach((status, rawResp) -> {
                        ApiResponse resp = OpenApiUtils.resolveApiResponse(rawResp, api);
                        if (resp != null) {
                            nodes.add(buildResponseNode(ctx, opRef, status, resp));
                        }
                    });
                }
            });
        });
        return nodes;
    }

    private static ProjectedNode buildResponseNode(ProjectionCtx ctx, OpRef opRef, String status, ApiResponse resp) {
        JsonObject obj = new JsonObject();
        obj.addProperty("method", opRef.method());
        obj.addProperty("path", opRef.path());
        obj.addProperty("status", status);
        addStringIfNotNull(obj, "description", resp.getDescription());
        obj.add("headers", toJsonArray(resp.getHeaders() == null ? List.of() : new TreeSet<>(resp.getHeaders().keySet())));
        obj.add("mediaTypes", toJsonArray(resp.getContent() == null ? List.of() : new TreeSet<>(resp.getContent().keySet())));
        boolean hasBody = resp.getContent() != null && !resp.getContent().isEmpty();
        obj.addProperty("hasBody", hasBody);
        addStringIfNotNull(obj, "schemaName", extractResponseSchemaName(resp));
        copyExtensions(resp.getExtensions(), obj);
        obj.add("contract", ctx.contractMeta().deepCopy());
        return ProjectedNode.of(ctx.contract().name(), "%s response %s".formatted(opRef.label(), status), obj);
    }

    @SuppressWarnings("rawtypes")
    private static List<ProjectedNode> projectSchemas(LoadedContract contract, JsonObject contractMeta) {
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(contract.openApi());
        List<ProjectedNode> nodes = new ArrayList<>();
        components.forEach((name, rawSchema) -> {
            if (rawSchema == null || !CatsModelUtils.isNotGeneratedPattern(name)) {
                return;
            }
            Schema<?> resolved = CatsModelUtils.resolveSchema(rawSchema, components);
            if (resolved == null) {
                return;
            }
            JsonObject obj = new JsonObject();
            obj.addProperty("name", name);
            addStringIfNotNull(obj, "type", CatsModelUtils.getPrimaryType(resolved));
            addStringIfNotNull(obj, "format", resolved.getFormat());
            addStringIfNotNull(obj, "description", resolved.getDescription());
            obj.addProperty("deprecated", Boolean.TRUE.equals(resolved.getDeprecated()));
            FlattenedObjectSchema flat = OpenApiSchemaFlattener.flatten(resolved, components);
            obj.add("properties", toJsonArray(flat.properties().keySet()));
            obj.add("required", toJsonArray(flat.required()));
            obj.add("enum", toJsonArray(extractEnumStrings(resolved)));
            obj.addProperty("additionalProperties", flat.additionalPropertiesPosture());
            obj.addProperty("hasAllOf", CatsUtil.isNotEmpty(resolved.getAllOf()));
            obj.addProperty("hasOneOf", CatsUtil.isNotEmpty(resolved.getOneOf()));
            obj.addProperty("hasAnyOf", CatsUtil.isNotEmpty(resolved.getAnyOf()));
            copyExtensions(resolved.getExtensions(), obj);
            obj.add("contract", contractMeta.deepCopy());
            nodes.add(ProjectedNode.of(contract.name(), "schema '%s'".formatted(name), obj));
        });
        return nodes;
    }

    @SuppressWarnings("rawtypes")
    private static List<ProjectedNode> projectProperties(LoadedContract contract, JsonObject contractMeta) {
        OpenAPI api = contract.openApi();
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(api);
        ProjectionCtx ctx = new ProjectionCtx(contract, contractMeta);
        List<ProjectedNode> nodes = new ArrayList<>();
        SchemaWalker.walk(api, (loc, schema) -> {
            if (schema == null || schema.getProperties() == null) {
                return;
            }
            Set<String> req = CatsUtil.isEmpty(schema.getRequired()) ? Set.of() : Set.copyOf(schema.getRequired());
            schema.getProperties().forEach((propNameObj, rawProp) -> {
                if (rawProp == null) {
                    return;
                }
                String propName = String.valueOf(propNameObj);
                Schema<?> resolved = CatsModelUtils.resolveSchema(rawProp, components);
                if (resolved != null) {
                    nodes.add(buildPropertyNode(ctx, new PropertyRef(loc, propName, req.contains(propName)), resolved));
                }
            });
        });
        return nodes;
    }

    private static ProjectedNode buildPropertyNode(ProjectionCtx ctx, PropertyRef ref, Schema<?> resolved) {
        Objects.requireNonNull(resolved, "resolved schema");
        JsonObject obj = new JsonObject();
        obj.addProperty("name", ref.name());
        obj.addProperty("schemaName", ref.loc().fqn());
        obj.addProperty("location", ref.loc().pointer());
        addStringIfNotNull(obj, "type", CatsModelUtils.getPrimaryType(resolved));
        addStringIfNotNull(obj, "format", resolved.getFormat());
        addStringIfNotNull(obj, "description", resolved.getDescription());
        obj.addProperty("required", ref.required());
        obj.addProperty("nullable", isSchemaNullable(resolved));
        obj.addProperty("readOnly", Boolean.TRUE.equals(resolved.getReadOnly()));
        obj.addProperty("writeOnly", Boolean.TRUE.equals(resolved.getWriteOnly()));
        obj.addProperty("deprecated", Boolean.TRUE.equals(resolved.getDeprecated()));
        addNumberIfNotNull(obj, "minLength", resolved.getMinLength());
        addNumberIfNotNull(obj, "maxLength", resolved.getMaxLength());
        addNumberIfNotNull(obj, "minimum", resolved.getMinimum());
        addNumberIfNotNull(obj, "maximum", resolved.getMaximum());
        addStringIfNotNull(obj, "pattern", resolved.getPattern());
        List<String> enums = extractEnumStrings(resolved);
        obj.add("enum", toJsonArray(enums));
        obj.addProperty("hasMaxLength", resolved.getMaxLength() != null);
        obj.addProperty("hasBounds", hasAnyBound(resolved, enums));
        copyExtensions(resolved.getExtensions(), obj);
        obj.add("contract", ctx.contractMeta().deepCopy());
        return ProjectedNode.of(ctx.contract().name(), "%s.%s".formatted(ref.loc().fqn(), ref.name()), obj);
    }

    private static boolean isSchemaNullable(Schema<?> s) {
        return Boolean.TRUE.equals(s.getNullable())
                || (s.getTypes() != null && s.getTypes().contains("null"));
    }

    private static boolean hasAnyBound(Schema<?> s, List<String> enums) {
        return s.getMinLength() != null || s.getMaxLength() != null
                || s.getMinimum() != null || s.getMaximum() != null
                || s.getExclusiveMinimum() != null || s.getExclusiveMaximum() != null
                || s.getExclusiveMinimumValue() != null || s.getExclusiveMaximumValue() != null
                || StringUtils.isNotBlank(s.getPattern()) || StringUtils.isNotBlank(s.getFormat())
                || !enums.isEmpty();
    }

    private record ProjectionCtx(LoadedContract contract, JsonObject contractMeta) {
    }

    private record OpRef(String method, String path) {
        String label() {
            return method + " " + path;
        }
    }

    private record PropertyRef(SchemaLocation loc, String name, boolean required) {
    }

    private static List<String> extractServerUrls(List<Server> servers) {
        if (CatsUtil.isEmpty(servers)) {
            return List.of();
        }
        return servers.stream()
                .filter(s -> s != null && StringUtils.isNotBlank(s.getUrl()))
                .map(s -> s.getUrl().trim())
                .toList();
    }

    private static Set<String> extractSecuritySchemeNames(OpenAPI api) {
        if (api.getComponents() == null || api.getComponents().getSecuritySchemes() == null) {
            return Set.of();
        }
        return new TreeSet<>(api.getComponents().getSecuritySchemes().keySet());
    }

    private static Set<String> extractRequestMediaTypes(Operation op, OpenAPI api) {
        if (op.getRequestBody() == null) {
            return Set.of();
        }
        var resolved = OpenApiUtils.resolveRequestBody(op.getRequestBody(), api);
        if (resolved == null || resolved.getContent() == null) {
            return Set.of();
        }
        return new TreeSet<>(resolved.getContent().keySet());
    }

    private static String extractResponseSchemaName(ApiResponse resp) {
        if (resp.getContent() == null) {
            return null;
        }
        for (MediaType media : resp.getContent().values()) {
            if (media != null && media.getSchema() != null && media.getSchema().get$ref() != null) {
                return CatsModelUtils.getSimpleRef(media.getSchema().get$ref());
            }
        }
        return null;
    }

    private static List<String> extractEnumStrings(Schema<?> schema) {
        if (schema == null || CatsUtil.isEmpty(schema.getEnum())) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (Object v : schema.getEnum()) {
            if (v != null) {
                values.add(String.valueOf(v));
            }
        }
        return values;
    }

    private static void copyExtensions(Map<String, Object> extensions, JsonObject target) {
        if (extensions == null || extensions.isEmpty()) {
            return;
        }
        extensions.forEach((key, value) -> {
            if (key != null && value != null) {
                target.add(key, JsonUtils.GSON_NO_PRETTY_PRINTING.toJsonTree(value));
            }
        });
    }

    private static JsonArray toJsonArray(Collection<String> items) {
        JsonArray arr = new JsonArray();
        for (String item : items) {
            if (item != null) {
                arr.add(item);
            }
        }
        return arr;
    }

    private static void addStringIfNotNull(JsonObject obj, String key, String value) {
        if (value != null) {
            obj.addProperty(key, value);
        }
    }

    private static void addNumberIfNotNull(JsonObject obj, String key, Number value) {
        if (value != null) {
            obj.addProperty(key, value);
        }
    }
}
