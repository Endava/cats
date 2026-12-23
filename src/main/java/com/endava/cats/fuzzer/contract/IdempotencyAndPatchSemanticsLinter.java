package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.args.NamingArguments;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.fuzzer.contract.util.LinterVocabulary;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Linter
@Singleton
public class IdempotencyAndPatchSemanticsLinter extends BaseLinter {
    private static final Set<String> CONFLICT_CODES = Set.of("409", "422", "4XX", "4xx", "default");
    private static final Set<String> NON_CREATING_SEGMENTS = Set.of(
            "search", "query", "filter", "login", "logout", "signin", "signout", "authenticate", "token",
            "refresh", "validate", "verify", "check", "stream", "cancel", "revoke", "rebuild", "reset",
            "webhook", "webhooks", "callback", "callbacks", "notifications", "notify", "preview",
            "calculate", "compute", "estimate", "export", "download", "ping", "health", "status", "test"
    );
    private static final Set<String> NON_CREATING_OP_PREFIXES = Set.of(
            "search", "query", "find", "list", "get", "login", "logout", "validate", "verify", "check",
            "stream", "cancel", "revoke", "rebuild", "calculate", "compute", "estimate", "preview", "test"
    );
    private static final Set<String> CREATING_OP_PREFIXES = Set.of(
            "create", "add", "submit", "register", "initiate", "place", "open", "issue"
    );

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());
    private final NamingArguments namingArguments;

    public IdempotencyAndPatchSemanticsLinter(TestCaseListener tcl, NamingArguments namingArguments) {
        super(tcl);
        this.namingArguments = namingArguments;
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check idempotency semantics for POST and partial-update schema semantics for PATCH on {} {}", data.getMethod(), data.getPath());
        testCaseListener.addExpectedResult(log, "State-creating POST operations should document idempotency headers and conflict responses, and PATCH schemas should allow partial updates");

        Operation operation = data.getPathItem() != null && data.getMethod() != null
                ? HttpMethod.getOperation(data.getMethod(), data.getPathItem())
                : null;
        if (operation == null) {
            testCaseListener.skipTest(log, "Operation not present");
            return;
        }

        List<String> violations = new ArrayList<>();
        if (data.getMethod() == HttpMethod.POST) {
            checkPostIdempotency(data, operation, violations);
        } else if (data.getMethod() == HttpMethod.PATCH) {
            checkPatchSemantics(data, operation, violations);
        }

        if (violations.isEmpty()) {
            testCaseListener.reportResultInfo(log, data, "Operation satisfies idempotency and PATCH semantics");
        } else {
            testCaseListener.reportResultWarn(log, data, "Idempotency or PATCH semantic issues detected", String.join("\n", violations));
        }
    }

    private void checkPostIdempotency(FuzzingData data, Operation operation, List<String> violations) {
        Optional<HeaderMatch> idempHeader = findIdempotencyHeader(data, operation);
        if (idempHeader.isPresent()) {
            validateIdempotentPost(data, operation, idempHeader.get(), violations);
            return;
        }
        if (isStateCreatingPost(data, operation)) {
            String expected = StringUtils.isNotBlank(namingArguments.getIdempotencyHeader())
                    ? namingArguments.getIdempotencyHeader()
                    : "Idempotency-Key";
            violations.add("State-creating POST %s does not declare an idempotency key header (e.g. %s)"
                    .formatted(data.getPath(), expected));
        }
    }

    private void validateIdempotentPost(FuzzingData data, Operation operation, HeaderMatch header, List<String> violations) {
        Set<String> codes = resolveResponseCodes(data, operation);
        boolean hasConflict = codes.stream().anyMatch(CONFLICT_CODES::contains);
        if (!hasConflict) {
            violations.add("Idempotent POST %s declares '%s' but does not document a 409/422 conflict response for payload mismatch on key reuse"
                    .formatted(data.getPath(), header.name()));
        }
        if (header.schema() != null && !CatsModelUtils.isStringSchema(header.schema())) {
            violations.add("Idempotency header '%s' on POST %s should use type 'string' rather than '%s'"
                    .formatted(header.name(), data.getPath(), CatsModelUtils.getPrimaryType(header.schema())));
        }
    }

    @SuppressWarnings("rawtypes")
    private Optional<HeaderMatch> findIdempotencyHeader(FuzzingData data, Operation operation) {
        Map<String, Schema> componentSchemas = OpenApiUtils.getComponentSchemas(data.getOpenApi());
        for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(data.getPathItem(), operation, data.getOpenApi())) {
            if ("header".equalsIgnoreCase(param.getIn()) && matchesIdempotencyHeaderName(param.getName())) {
                Schema<?> resolved = CatsModelUtils.resolveSchema(param.getSchema(), componentSchemas);
                return Optional.of(new HeaderMatch(param.getName(), resolved));
            }
        }
        if (data.getHeaders() != null) {
            for (CatsHeader header : data.getHeaders()) {
                if (matchesIdempotencyHeaderName(header.getName())) {
                    return Optional.of(new HeaderMatch(header.getName(), null));
                }
            }
        }
        return Optional.empty();
    }

    private boolean matchesIdempotencyHeaderName(String headerName) {
        if (StringUtils.isBlank(headerName)) {
            return false;
        }
        String configured = namingArguments.getIdempotencyHeader();
        if (StringUtils.isNotBlank(configured)) {
            return configured.equalsIgnoreCase(headerName.trim());
        }
        return LinterVocabulary.normalizeParamName(headerName).contains("idempotency");
    }

    private static boolean isStateCreatingPost(FuzzingData data, Operation operation) {
        if (isMonitoringEndpoint(data) || isNonCreatingPathOrOperation(data.getPath(), operation.getOperationId())) {
            return false;
        }
        Set<String> codes = resolveResponseCodes(data, operation);
        if (codes.contains("201")) {
            return true;
        }
        String opId = operation.getOperationId();
        if (StringUtils.isNotBlank(opId)) {
            String lowerOp = opId.toLowerCase(Locale.ROOT);
            return CREATING_OP_PREFIXES.stream().anyMatch(lowerOp::startsWith);
        }
        return false;
    }

    private static boolean isMonitoringEndpoint(FuzzingData data) {
        return data.getOpenApi() != null && data.getOpenApi().getPaths() != null
                && data.getPath() != null
                && data.getOpenApi().getPaths().containsKey(data.getPath())
                && OpenApiUtils.isMonitoringEndpoint(data.getPath());
    }

    private static boolean isNonCreatingPathOrOperation(String path, String operationId) {
        if (StringUtils.isNotBlank(path)) {
            String lowerPath = StringUtils.stripEnd(path.toLowerCase(Locale.ROOT), "/");
            String lastSegment = lowerPath.substring(lowerPath.lastIndexOf('/') + 1);
            if (NON_CREATING_SEGMENTS.contains(lastSegment) || lowerPath.contains("webhook")) {
                return true;
            }
        }
        if (StringUtils.isNotBlank(operationId)) {
            String lowerOp = operationId.toLowerCase(Locale.ROOT);
            return lowerOp.contains("webhook")
                    || NON_CREATING_OP_PREFIXES.stream().anyMatch(lowerOp::startsWith);
        }
        return false;
    }

    @SuppressWarnings("rawtypes")
    private static void checkPatchSemantics(FuzzingData data, Operation operation, List<String> violations) {
        OpenAPI openAPI = data.getOpenApi();
        RequestBody rb = OpenApiUtils.resolveRequestBody(operation.getRequestBody(), openAPI);
        if (rb == null || rb.getContent() == null) {
            return;
        }
        Map<String, Schema> componentSchemas = OpenApiUtils.getComponentSchemas(openAPI);
        rb.getContent().forEach((mediaType, media) -> {
            Schema<?> resolved = media != null ? CatsModelUtils.resolveSchema(media.getSchema(), componentSchemas) : null;
            if (resolved != null) {
                inspectPatchMedia(data.getPath(), mediaType, resolved, componentSchemas, violations);
            }
        });
    }

    @SuppressWarnings("rawtypes")
    private static void inspectPatchMedia(String path, String contentType, Schema<?> resolved,
                                          Map<String, Schema> componentSchemas, List<String> violations) {
        if ("application/json-patch+json".equalsIgnoreCase(contentType)) {
            if (!CatsModelUtils.isArraySchema(resolved)) {
                violations.add("PATCH %s uses 'application/json-patch+json' (RFC 6902) but its request schema is not an array".formatted(path));
            }
            return;
        }
        FlattenedObject flattened = flattenAllOfObject(resolved, componentSchemas);
        if (flattened.properties().size() < 2) {
            return;
        }
        int totalProps = flattened.properties().size();
        long requiredDefined = flattened.properties().keySet().stream().filter(flattened.required()::contains).count();
        if (requiredDefined == totalProps) {
            violations.add("PATCH %s request schema marks all %d properties as required; partial updates should keep fields optional or use PUT"
                    .formatted(path, totalProps));
        } else if (requiredDefined == 0 && !flattened.hasMinProperties()) {
            violations.add("PATCH %s request schema has all %d properties optional without minProperties: 1, allowing empty {} no-op payloads"
                    .formatted(path, totalProps));
        }
    }

    @SuppressWarnings("rawtypes")
    private static FlattenedObject flattenAllOfObject(Schema<?> schema, Map<String, Schema> componentSchemas) {
        Map<String, Schema> props = new LinkedHashMap<>();
        Set<String> required = new LinkedHashSet<>();
        boolean[] hasMinProps = new boolean[1];
        collectAllOfObject(schema, componentSchemas, Collections.newSetFromMap(new IdentityHashMap<>()), props, required, hasMinProps);
        return new FlattenedObject(props, required, hasMinProps[0]);
    }

    @SuppressWarnings("rawtypes")
    private static void collectAllOfObject(Schema<?> raw, Map<String, Schema> componentSchemas, Set<Schema<?>> visited,
                                           Map<String, Schema> props, Set<String> required, boolean[] hasMinProps) {
        Schema<?> schema = CatsModelUtils.resolveSchema(raw, componentSchemas);
        if (schema == null || !visited.add(schema)) {
            return;
        }
        if (schema.getMinProperties() != null && schema.getMinProperties() >= 1) {
            hasMinProps[0] = true;
        }
        if (schema.getProperties() != null) {
            schema.getProperties().forEach(props::putIfAbsent);
        }
        if (CatsUtil.isNotEmpty(schema.getRequired())) {
            required.addAll(schema.getRequired());
        }
        if (CatsUtil.isNotEmpty(schema.getAllOf())) {
            schema.getAllOf().forEach(sub -> collectAllOfObject(sub, componentSchemas, visited, props, required, hasMinProps));
        }
    }

    @SuppressWarnings("rawtypes")
    private record FlattenedObject(Map<String, Schema> properties, Set<String> required, boolean hasMinProperties) {
    }

    private static Set<String> resolveResponseCodes(FuzzingData data, Operation operation) {
        if (data.getResponseCodes() != null) {
            return data.getResponseCodes();
        }
        return operation.getResponses() != null ? operation.getResponses().keySet() : Collections.emptySet();
    }

    private record HeaderMatch(String name, Schema<?> schema) {
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.GET, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.TRACE);
    }

    @Override
    protected String runKey(FuzzingData data) {
        return data.getPath() + data.getMethod();
    }

    @Override
    public String description() {
        return "verifies that state-creating POST operations document idempotency keys and conflict responses, and PATCH schemas support partial updates";
    }
}
