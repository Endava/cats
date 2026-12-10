package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.api.SchemaLocation;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.WordUtils;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Verifies semantic property consistency across schemas: ensures audit timestamp fields
 * and shared domain property names use a consistent type/format across the contract
 * and flags floating-point monetary fields.
 */
@Linter
@Singleton
public class PropertySemanticsConsistencyLinter extends BaseLinter {
    private static final Set<String> MONETARY_FIELD_NAMES = Set.of(
            "amount", "price", "fee", "balance", "totalamount", "unitprice", "subtotal", "taxamount"
    );
    private static final Set<String> POLYMORPHIC_GENERIC_NAMES = Set.of(
            "id", "value", "data", "result", "details", "metadata", "content", "payload",
            "items", "type", "code", "status", "state", "error", "message", "name",
            "description", "label", "key", "target", "source", "config", "options",
            "parameters", "properties", "attributes", "context", "info", "summary",
            "extra", "extensions", "body", "response", "request", "input", "output",
            "field", "size", "total", "count", "page", "limit", "offset", "default", "example"
    );

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    /**
     * Creates a new PropertySemanticsConsistencyLinter instance.
     *
     * @param tcl the test case listener
     */
    public PropertySemanticsConsistencyLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check that audit timestamp and domain properties share consistent types/formats and monetary properties avoid floating-point types");
        testCaseListener.addExpectedResult(log, "Audit timestamp and shared domain properties should use a consistent type/format across schemas, and monetary fields should avoid binary floating-point number types");
        super.addDefaultsForPathAgnosticFuzzers();

        if (data.getOpenApi() == null) {
            testCaseListener.skipTest(log, "OpenAPI specification not available");
            return;
        }

        PropertyScanState state = new PropertyScanState(OpenApiUtils.getComponentSchemas(data.getOpenApi()));
        SchemaWalker.walk(data.getOpenApi(), (loc, schema) -> inspectSchemaProperties(loc, schema, state));

        appendTimestampDriftViolations(state);
        appendPropertyDriftViolations(state);

        if (state.violations().isEmpty()) {
            testCaseListener.reportResultInfo(log, data, "All semantic properties (timestamps, domain fields, and monetary fields) use consistent, safe types");
        } else {
            testCaseListener.reportResultWarn(log, data, "Property semantics consistency issues detected", String.join("\n", state.violations()));
        }
    }

    @SuppressWarnings("rawtypes")
    private static void inspectSchemaProperties(SchemaLocation loc, Schema<?> schema, PropertyScanState state) {
        if (schema == null || schema.getProperties() == null) {
            return;
        }
        Set<String> seenProps = new LinkedHashSet<>();
        for (Map.Entry<String, Schema> entry : schema.getProperties().entrySet()) {
            String propName = entry.getKey();
            Schema<?> resolved = CatsModelUtils.resolveSchema(entry.getValue(), state.componentSchemas());
            if (resolved != null && seenProps.add(propName)) {
                inspectProperty(loc.fqn() + "." + propName, propName, resolved, state);
            }
        }
    }

    private static void inspectProperty(String propLocation, String propName, Schema<?> propSchema, PropertyScanState state) {
        String normalized = WordUtils.normalizeAlphaNumeric(propName);
        String primaryType = CatsModelUtils.getPrimaryType(propSchema);

        if (MONETARY_FIELD_NAMES.contains(normalized) && isFloatingPointMonetarySchema(propSchema)) {
            String formatSuffix = StringUtils.isNotBlank(propSchema.getFormat()) ? " (" + propSchema.getFormat() + ")" : "";
            state.violations().add("Monetary property '%s' uses floating-point type '%s'%s; prefer integer minor units or string decimal"
                    .formatted(propLocation, primaryType, formatSuffix));
        }

        if (StringUtils.isBlank(primaryType)) {
            return;
        }
        String sig = typeSignature(primaryType, propSchema.getFormat());
        if (WordUtils.isAuditTimestampField(propName)) {
            state.timestampFormats().computeIfAbsent(sig, _ -> new ArrayList<>()).add(propLocation);
        } else if (isTrackableDomainProperty(normalized, primaryType)) {
            state.propertySignatures()
                    .computeIfAbsent(propName, _ -> new LinkedHashMap<>())
                    .computeIfAbsent(sig, _ -> new ArrayList<>())
                    .add(propLocation);
        }
    }

    private static boolean isTrackableDomainProperty(String normalizedName, String primaryType) {
        return !normalizedName.isEmpty()
                && !POLYMORPHIC_GENERIC_NAMES.contains(normalizedName)
                && !"object".equalsIgnoreCase(primaryType)
                && !"array".equalsIgnoreCase(primaryType);
    }

    private static String typeSignature(String primaryType, String format) {
        String lowerType = primaryType.toLowerCase(Locale.ROOT);
        return StringUtils.isNotBlank(format) ? lowerType + ":" + format.toLowerCase(Locale.ROOT) : lowerType;
    }

    private static void appendTimestampDriftViolations(PropertyScanState state) {
        if (state.timestampFormats().size() <= 1) {
            return;
        }
        state.violations().add(formatDrift("Audit timestamp properties use inconsistent types/formats across schemas: ",
                state.timestampFormats()));
    }

    private static void appendPropertyDriftViolations(PropertyScanState state) {
        state.propertySignatures().forEach((propName, sigMap) -> {
            if (sigMap.size() > 1) {
                state.violations().add(formatDrift("Property '%s' uses inconsistent types/formats across schemas: ".formatted(propName), sigMap));
            }
        });
    }

    private static String formatDrift(String prefix, Map<String, List<String>> sigMap) {
        StringBuilder drift = new StringBuilder(prefix);
        sigMap.forEach((sig, locations) -> drift.append("[").append(sig).append("] at ").append(locations).append("; "));
        return drift.toString().stripTrailing();
    }

    private static boolean isFloatingPointMonetarySchema(Schema<?> propSchema) {
        if (!CatsModelUtils.isNumberSchema(propSchema) || CatsModelUtils.isIntegerSchema(propSchema)) {
            return false;
        }
        String format = propSchema.getFormat();
        return format == null || "float".equalsIgnoreCase(format) || "double".equalsIgnoreCase(format);
    }

    @SuppressWarnings("rawtypes")
    private record PropertyScanState(Map<String, Schema> componentSchemas,
                                     Map<String, List<String>> timestampFormats,
                                     Map<String, Map<String, List<String>>> propertySignatures,
                                     List<String> violations) {
        PropertyScanState(Map<String, Schema> componentSchemas) {
            this(componentSchemas, new LinkedHashMap<>(), new LinkedHashMap<>(), new ArrayList<>());
        }
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "property-semantics-consistency-linter";
    }

    @Override
    public String description() {
        return "verifies that audit timestamp and shared domain properties share consistent types/formats across schemas and flags floating-point monetary fields";
    }
}
