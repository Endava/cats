package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.fuzzer.contract.util.HttpMethodConsistencyAnalyzer;
import com.endava.cats.fuzzer.contract.util.LinterVocabulary;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Linter
@Singleton
public class StatusCodeAndHeaderSemanticsLinter extends BaseLinter {
    private static final Set<String> NO_CONTENT_CODES = Set.of("204", "205");
    private static final Set<HttpMethod> METHODS_FORBIDDING_201 = Set.of(
            HttpMethod.GET, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.PATCH
    );
    private static final Set<String> ERROR_SCHEMA_NAMES = Set.of(
            "error", "apierror", "errorresponse", "problemdetails", "problem", "fault"
    );

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());
    private final HttpMethodConsistencyAnalyzer analyzer;

    @Inject
    public StatusCodeAndHeaderSemanticsLinter(TestCaseListener tcl, HttpMethodConsistencyAnalyzer analyzer) {
        super(tcl);
        this.analyzer = analyzer;
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check HTTP status code, response header, and method/path semantics for {} {}", data.getMethod(), data.getPath());
        testCaseListener.addExpectedResult(log, "Responses must obey RFC 9110 status/header rules (no 204/205 body, no 201 on GET/DELETE/PATCH, Location on 201, Retry-After on 429, no error schema on 200) and REST resource semantics");

        Operation operation = data.getPathItem() != null && data.getMethod() != null
                ? HttpMethod.getOperation(data.getMethod(), data.getPathItem())
                : null;
        if (operation == null) {
            testCaseListener.skipTest(log, "Operation not present");
            return;
        }

        Findings findings = new Findings();
        checkPostOnItemPath(data, findings);
        if (operation.getResponses() != null) {
            inspectResponses(data, operation, findings);
        }

        reportFindings(data, findings);
    }

    private void reportFindings(FuzzingData data, Findings findings) {
        if (!findings.errors().isEmpty()) {
            List<String> all = new ArrayList<>(findings.errors());
            all.addAll(findings.warnings());
            testCaseListener.reportResultError(log, data, "Invalid HTTP status code semantics detected", String.join("\n", all));
        } else if (!findings.warnings().isEmpty()) {
            testCaseListener.reportResultWarn(log, data, "HTTP status code or response header semantic issues detected", String.join("\n", findings.warnings()));
        } else {
            testCaseListener.reportResultInfo(log, data, "HTTP status codes, headers, and method semantics are consistent");
        }
    }

    private void checkPostOnItemPath(FuzzingData data, Findings findings) {
        String path = data.getPath();
        if (data.getMethod() != HttpMethod.POST || StringUtils.isBlank(path) || !analyzer.isItemPath(path)) {
            return;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("webhook") || lower.contains("callback") || lower.contains("notification")) {
            return;
        }
        findings.warnings().add("POST targets an item path '%s'; prefer POST on a collection or explicit sub-resource/action segment, or PUT/PATCH on the item".formatted(path));
    }

    @SuppressWarnings("rawtypes")
    private void inspectResponses(FuzzingData data, Operation operation, Findings findings) {
        OpenAPI openAPI = data.getOpenApi();
        Map<String, Schema> componentSchemas = OpenApiUtils.getComponentSchemas(openAPI);
        Set<String> errorRefNames = collectErrorResponseRefNames(operation, openAPI);
        boolean unpaginatedCollectionGet = isUnpaginatedCollectionGet(data, operation);

        operation.getResponses().forEach((code, rawResp) -> {
            ApiResponse resp = OpenApiUtils.resolveApiResponse(rawResp, openAPI);
            if (resp == null || code == null) {
                return;
            }
            checkStatusSpecificRules(data, code, resp, findings);
            if ("200".equals(code) && returnsErrorSchema(resp, errorRefNames)) {
                findings.warnings().add("200 response on %s %s returns an error schema instead of a 4xx/5xx status code".formatted(data.getMethod(), data.getPath()));
            }
            if (unpaginatedCollectionGet && code.startsWith("2") && returnsBareJsonArray(resp, componentSchemas)) {
                findings.warnings().add("GET %s returns a bare top-level JSON array; wrap collections in an object envelope for extensibility".formatted(data.getPath()));
            }
        });
    }

    private static void checkStatusSpecificRules(FuzzingData data, String code, ApiResponse resp, Findings findings) {
        if (NO_CONTENT_CODES.contains(code) && resp.getContent() != null && !resp.getContent().isEmpty()) {
            findings.errors().add("Response %s on %s %s must not declare a response body (RFC 9110)".formatted(code, data.getMethod(), data.getPath()));
        }
        if ("201".equals(code)) {
            if (METHODS_FORBIDDING_201.contains(data.getMethod())) {
                findings.errors().add("Response 201 Created is invalid for %s %s".formatted(data.getMethod(), data.getPath()));
            } else if (!hasResponseHeader(resp, "Location")) {
                findings.warnings().add("Response 201 Created on %s %s does not declare a 'Location' header".formatted(data.getMethod(), data.getPath()));
            }
        }
        if ("429".equals(code) && !hasResponseHeader(resp, "Retry-After")) {
            findings.warnings().add("Response 429 Too Many Requests on %s %s does not declare a 'Retry-After' header".formatted(data.getMethod(), data.getPath()));
        }
    }

    private static boolean hasResponseHeader(ApiResponse resp, String headerName) {
        return resp.getHeaders() != null && LinterVocabulary.hasHeader(resp.getHeaders().keySet(), headerName);
    }

    private record Findings(List<String> errors, List<String> warnings) {
        Findings() {
            this(new ArrayList<>(), new ArrayList<>());
        }
    }

    private static Set<String> collectErrorResponseRefNames(Operation operation, OpenAPI openAPI) {
        Set<String> names = new LinkedHashSet<>();
        operation.getResponses().forEach((code, rawResp) -> {
            if (code == null || (!code.startsWith("4") && !code.startsWith("5"))) {
                return;
            }
            ApiResponse resp = OpenApiUtils.resolveApiResponse(rawResp, openAPI);
            collectSchemaRefNames(resp, names);
        });
        return names;
    }

    private static void collectSchemaRefNames(ApiResponse resp, Set<String> target) {
        if (resp == null || resp.getContent() == null) {
            return;
        }
        for (MediaType media : resp.getContent().values()) {
            if (media != null && media.getSchema() != null && media.getSchema().get$ref() != null) {
                String simple = CatsModelUtils.getSimpleRef(media.getSchema().get$ref());
                if (StringUtils.isNotBlank(simple)) {
                    target.add(simple.toLowerCase(Locale.ROOT));
                }
            }
        }
    }

    private static boolean returnsErrorSchema(ApiResponse resp, Set<String> errorRefNames) {
        Set<String> refs = new LinkedHashSet<>();
        collectSchemaRefNames(resp, refs);
        return refs.stream().anyMatch(ref -> ERROR_SCHEMA_NAMES.contains(ref) || errorRefNames.contains(ref));
    }

    private boolean isUnpaginatedCollectionGet(FuzzingData data, Operation operation) {
        if (data.getMethod() != HttpMethod.GET || StringUtils.isBlank(data.getPath()) || analyzer.isItemPath(data.getPath())) {
            return false;
        }
        PathItem pathItem = data.getPathItem();
        for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(pathItem, operation, data.getOpenApi())) {
            if ("query".equalsIgnoreCase(param.getIn())
                    && LinterVocabulary.PAGINATION_PARAMS.contains(LinterVocabulary.normalizeParamName(param.getName()))) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("rawtypes")
    private static boolean returnsBareJsonArray(ApiResponse resp, Map<String, Schema> componentSchemas) {
        if (resp.getContent() == null) {
            return false;
        }
        for (Map.Entry<String, MediaType> entry : resp.getContent().entrySet()) {
            if (entry.getKey() != null && entry.getKey().toLowerCase(Locale.ROOT).contains("json")
                    && entry.getValue() != null && entry.getValue().getSchema() != null
                    && CatsModelUtils.isArraySchema(CatsModelUtils.resolveSchema(entry.getValue().getSchema(), componentSchemas))) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected String runKey(FuzzingData data) {
        return data.getPath() + data.getMethod();
    }

    @Override
    public String description() {
        return "validates RFC 9110 and REST status/header semantics (forbids 204/205 bodies and 201 on GET/DELETE/PATCH, checks Location on 201, Retry-After on 429, error schemas on 200, bare array GETs, and POST on item paths)";
    }
}
