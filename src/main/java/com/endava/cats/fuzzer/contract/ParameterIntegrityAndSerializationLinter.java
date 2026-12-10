package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Linter
@Singleton
public class ParameterIntegrityAndSerializationLinter extends BaseLinter {
    private static final Set<String> FORBIDDEN_HEADER_PARAMS = Set.of("authorization", "content-type", "accept");
    private static final Map<String, Set<Parameter.StyleEnum>> ALLOWED_STYLES = Map.of(
            "path", Set.of(Parameter.StyleEnum.MATRIX, Parameter.StyleEnum.LABEL, Parameter.StyleEnum.SIMPLE),
            "query", Set.of(Parameter.StyleEnum.FORM, Parameter.StyleEnum.SPACEDELIMITED,
                    Parameter.StyleEnum.PIPEDELIMITED, Parameter.StyleEnum.DEEPOBJECT),
            "header", Set.of(Parameter.StyleEnum.SIMPLE),
            "cookie", Set.of(Parameter.StyleEnum.FORM)
    );
    private static final Pattern CSV_DESCRIPTION_PATTERN = Pattern.compile(
            "\\bcomma[- ]separated\\b|\\bcomma[- ]delimited\\b", Pattern.CASE_INSENSITIVE
    );

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    public ParameterIntegrityAndSerializationLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check parameter uniqueness, forbidden HTTP headers, style validity, and multi-value/object query serialization for {} {}", data.getMethod(), data.getPath());
        testCaseListener.addExpectedResult(log, "Parameters must have unique (name, in) pairs, valid styles, no manual Authorization/Content-Type/Accept headers, and explicit array/object query serialization");

        PathItem pathItem = data.getPathItem();
        Operation operation = pathItem != null && data.getMethod() != null
                ? HttpMethod.getOperation(data.getMethod(), pathItem)
                : null;
        if (operation == null) {
            testCaseListener.skipTest(log, "Operation not present");
            return;
        }

        OpenAPI openAPI = data.getOpenApi();
        Findings findings = new Findings();
        checkDuplicatesInScope("path", pathItem.getParameters(), openAPI, findings);
        checkDuplicatesInScope("operation", operation.getParameters(), openAPI, findings);
        inspectEffectiveParameters(pathItem, operation, openAPI, findings);

        reportFindings(data, findings);
    }

    private void reportFindings(FuzzingData data, Findings findings) {
        if (!findings.errors().isEmpty()) {
            List<String> all = new ArrayList<>(findings.errors());
            all.addAll(findings.warnings());
            testCaseListener.reportResultError(log, data, "Invalid parameter declarations found", String.join("\n", all));
        } else if (!findings.warnings().isEmpty()) {
            testCaseListener.reportResultWarn(log, data, "Parameter serialization issues found", String.join("\n", findings.warnings()));
        } else {
            testCaseListener.reportResultInfo(log, data, "All parameters are unique, valid, and explicitly serialized");
        }
    }

    private static void checkDuplicatesInScope(String scope, List<Parameter> params, OpenAPI openAPI, Findings findings) {
        if (CatsUtil.isEmpty(params)) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (Parameter raw : params) {
            Parameter param = OpenApiUtils.resolveParameter(raw, openAPI);
            if (param == null || StringUtils.isAnyBlank(param.getName(), param.getIn())) {
                continue;
            }
            String inLower = param.getIn().toLowerCase(Locale.ROOT);
            String keyName = "header".equals(inLower) ? param.getName().toLowerCase(Locale.ROOT) : param.getName();
            if (!seen.add(inLower + ":" + keyName)) {
                findings.errors().add("Duplicate %s-level parameter '%s' (in: %s)".formatted(scope, param.getName(), param.getIn()));
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static void inspectEffectiveParameters(PathItem pathItem, Operation operation, OpenAPI openAPI, Findings findings) {
        Map<String, Schema> componentSchemas = OpenApiUtils.getComponentSchemas(openAPI);
        for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(pathItem, operation, openAPI)) {
            if (StringUtils.isAnyBlank(param.getName(), param.getIn())) {
                continue;
            }
            String inLower = param.getIn().toLowerCase(Locale.ROOT);
            checkForbiddenHeader(param.getName(), inLower, findings);
            checkStyleAllowed(param, inLower, findings);
            if ("query".equals(inLower) && (param.getContent() == null || param.getContent().isEmpty())) {
                Schema<?> resolved = CatsModelUtils.resolveSchema(param.getSchema(), componentSchemas);
                checkQuerySerialization(param, resolved, findings);
            }
        }
    }

    private static void checkForbiddenHeader(String name, String inLower, Findings findings) {
        if ("header".equals(inLower) && FORBIDDEN_HEADER_PARAMS.contains(name.toLowerCase(Locale.ROOT))) {
            findings.errors().add("Header parameter '%s' is forbidden by OpenAPI 3.0 §4.7.12 and ignored by tooling; use securitySchemes or content media types instead".formatted(name));
        }
    }

    private static void checkStyleAllowed(Parameter param, String inLower, Findings findings) {
        if (param.getStyle() == null) {
            return;
        }
        Set<Parameter.StyleEnum> allowed = ALLOWED_STYLES.get(inLower);
        if (allowed != null && !allowed.contains(param.getStyle())) {
            findings.errors().add("Parameter '%s' (in: %s) uses invalid style '%s' (allowed: %s)"
                    .formatted(param.getName(), param.getIn(), param.getStyle(), allowed));
        } else if (param.getStyle() == Parameter.StyleEnum.DEEPOBJECT && Boolean.FALSE.equals(param.getExplode())) {
            findings.errors().add("Parameter '%s' uses style 'deepObject' with explode: false, which is undefined in OpenAPI 3.0"
                    .formatted(param.getName()));
        }
    }

    private static void checkQuerySerialization(Parameter param, Schema<?> schema, Findings findings) {
        if (schema == null) {
            return;
        }
        if (CatsModelUtils.isArraySchema(schema)) {
            if (param.getStyle() == null || param.getExplode() == null) {
                findings.warnings().add("Array query parameter '%s' omits explicit 'style' and/or 'explode' (e.g. style: form, explode: true)".formatted(param.getName()));
            }
            return;
        }
        if (CatsModelUtils.isObjectSchema(schema) && param.getStyle() != Parameter.StyleEnum.DEEPOBJECT) {
            findings.warnings().add("Object query parameter '%s' should declare style: deepObject or use 'content' for unambiguous serialization".formatted(param.getName()));
            return;
        }
        if (CatsModelUtils.isStringSchema(schema) && CatsUtil.isEmpty(schema.getEnum()) && schema.getConst() == null
                && StringUtils.isNotBlank(param.getDescription())
                && CSV_DESCRIPTION_PATTERN.matcher(param.getDescription()).find()) {
            findings.warnings().add("Query parameter '%s' describes comma-separated values as a string; model multi-value query parameters as type: array with explicit style/explode".formatted(param.getName()));
        }
    }

    private record Findings(List<String> errors, List<String> warnings) {
        Findings() {
            this(new ArrayList<>(), new ArrayList<>());
        }
    }

    @Override
    protected String runKey(FuzzingData data) {
        return data.getPath() + data.getMethod();
    }

    @Override
    public String description() {
        return "validates parameter uniqueness, forbids manual Authorization/Content-Type/Accept headers, checks OAS style matrices, and enforces explicit array/object query serialization";
    }
}
