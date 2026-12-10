package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.fuzzer.contract.util.SchemaReachabilityAnalyzer;
import com.endava.cats.fuzzer.contract.util.SchemaReachabilityAnalyzer.SchemaDirectionMap;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.api.SchemaLocation;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Linter
@Singleton
public class SchemaDirectionMutabilityLinter extends BaseLinter {
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    public SchemaDirectionMutabilityLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check that readOnly and writeOnly flags align with request-only and response-only schema directionality");
        testCaseListener.addExpectedResult(log, "Request-only schemas should not declare readOnly fields, response-only schemas should not declare writeOnly fields, and no property should be both readOnly and writeOnly");
        super.addDefaultsForPathAgnosticFuzzers();

        OpenAPI openAPI = data.getOpenApi();
        if (openAPI == null) {
            testCaseListener.skipTest(log, "OpenAPI specification not available");
            return;
        }

        MutabilityState state = new MutabilityState(
                OpenApiUtils.getComponentSchemas(openAPI),
                SchemaReachabilityAnalyzer.analyze(openAPI));
        SchemaWalker.walk(openAPI, (loc, schema) -> inspectSchema(loc, schema, state));

        reportFindings(data, state);
    }

    private void reportFindings(FuzzingData data, MutabilityState state) {
        if (!state.errors().isEmpty()) {
            List<String> all = new ArrayList<>(state.errors());
            all.addAll(state.warnings());
            testCaseListener.reportResultError(log, data, "Invalid readOnly/writeOnly usage for schema direction", String.join("\n", all));
        } else if (!state.warnings().isEmpty()) {
            testCaseListener.reportResultWarn(log, data, "Suspicious readOnly/writeOnly usage for schema direction", String.join("\n", state.warnings()));
        } else {
            testCaseListener.reportResultInfo(log, data, "All readOnly and writeOnly property annotations match schema directionality");
        }
    }

    @SuppressWarnings("rawtypes")
    private static void inspectSchema(SchemaLocation loc, Schema<?> schema, MutabilityState state) {
        if (schema == null) {
            return;
        }
        boolean requestOnly = state.directions().isRequestOnly(schema);
        boolean responseOnly = state.directions().isResponseOnly(schema);
        Map<String, Schema> props = new LinkedHashMap<>();
        Set<String> required = new LinkedHashSet<>();
        if (schema.getProperties() != null) {
            props.putAll(schema.getProperties());
        }
        if (CatsUtil.isNotEmpty(schema.getRequired())) {
            required.addAll(schema.getRequired());
        }
        if ((requestOnly || responseOnly) && CatsUtil.isNotEmpty(schema.getAllOf())) {
            collectAllOfPropsAndRequired(schema, state.componentSchemas(),
                    Collections.newSetFromMap(new IdentityHashMap<>()), props, required);
        }
        if (props.isEmpty()) {
            return;
        }
        SchemaDirectionContext ctx = new SchemaDirectionContext(loc.fqn(), requestOnly, responseOnly, required);
        for (Map.Entry<String, Schema> entry : props.entrySet()) {
            inspectProperty(entry.getKey(), entry.getValue(), ctx, state);
        }
    }

    @SuppressWarnings("rawtypes")
    private static void collectAllOfPropsAndRequired(Schema<?> raw, Map<String, Schema> componentSchemas,
                                                     Set<Schema<?>> visited, Map<String, Schema> props, Set<String> required) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(raw, componentSchemas);
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        if (resolved.getProperties() != null) {
            resolved.getProperties().forEach(props::putIfAbsent);
        }
        if (CatsUtil.isNotEmpty(resolved.getRequired())) {
            required.addAll(resolved.getRequired());
        }
        if (CatsUtil.isNotEmpty(resolved.getAllOf())) {
            resolved.getAllOf().forEach(sub -> collectAllOfPropsAndRequired(sub, componentSchemas, visited, props, required));
        }
    }

    private static void inspectProperty(String propName, Schema<?> rawProp, SchemaDirectionContext ctx, MutabilityState state) {
        if (rawProp == null) {
            return;
        }
        Schema<?> resolved = CatsModelUtils.resolveSchema(rawProp, state.componentSchemas());
        boolean readOnly = isFlagTrue(rawProp.getReadOnly(), resolved != null ? resolved.getReadOnly() : null);
        boolean writeOnly = isFlagTrue(rawProp.getWriteOnly(), resolved != null ? resolved.getWriteOnly() : null);

        if (readOnly && writeOnly) {
            state.errors().add("Schema '%s' marks property '%s' as both readOnly and writeOnly".formatted(ctx.location(), propName));
            return;
        }
        boolean isRequired = ctx.required().contains(propName);
        if (ctx.requestOnly() && readOnly) {
            recordDirectionViolation(state, isRequired,
                    "Request-only schema '%s' marks readOnly property '%s' as required".formatted(ctx.location(), propName),
                    "Request-only schema '%s' declares readOnly property '%s'".formatted(ctx.location(), propName));
        }
        if (ctx.responseOnly() && writeOnly) {
            recordDirectionViolation(state, isRequired,
                    "Response-only schema '%s' marks writeOnly property '%s' as required".formatted(ctx.location(), propName),
                    "Response-only schema '%s' declares writeOnly property '%s'".formatted(ctx.location(), propName));
        }
    }

    private record SchemaDirectionContext(String location, boolean requestOnly, boolean responseOnly, Set<String> required) {
    }

    private static void recordDirectionViolation(MutabilityState state, boolean isRequired, String errorMsg, String warnMsg) {
        if (isRequired) {
            state.errors().add(errorMsg);
        } else {
            state.warnings().add(warnMsg);
        }
    }

    private static boolean isFlagTrue(Boolean rawFlag, Boolean resolvedFlag) {
        return Boolean.TRUE.equals(rawFlag) || Boolean.TRUE.equals(resolvedFlag);
    }

    @SuppressWarnings("rawtypes")
    private record MutabilityState(Map<String, Schema> componentSchemas,
                                   SchemaDirectionMap directions,
                                   Set<String> errors,
                                   Set<String> warnings) {
        MutabilityState(Map<String, Schema> componentSchemas, SchemaDirectionMap directions) {
            this(componentSchemas, directions, new LinkedHashSet<>(), new LinkedHashSet<>());
        }
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "schema-direction-mutability-linter";
    }

    @Override
    public String description() {
        return "verifies that readOnly and writeOnly annotations are consistent with request-only and response-only schema directionality";
    }
}
