package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.BasePortfolioLinter;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

@PortfolioLinter
@Singleton
public class SharedComponentSchemaDriftPortfolioLinter extends BasePortfolioLinter {
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that OpenAPI spec versions, identically named shared component schemas (including allOf compositions), and additionalProperties postures stay aligned across contracts",
            "Contracts in the portfolio should use a consistent OpenAPI version family, keep shared component schema definitions structurally aligned, and agree on open vs closed additionalProperties posture",
            "OpenAPI spec versions and shared component schemas are consistent across the portfolio",
            "OpenAPI version or shared component schema drift detected across portfolio"
    );

    public SharedComponentSchemaDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, List<String>> versionFamilies = new LinkedHashMap<>();
        Map<String, Map<Map<String, String>, List<String>>> sharedSchemaVariants = new TreeMap<>();
        Map<String, List<String>> additionalPropsPostures = new LinkedHashMap<>();

        for (LoadedContract contract : portfolio.contracts()) {
            String majorMinor = extractMajorMinor(contract.openApiVersion());
            if (majorMinor != null) {
                versionFamilies.computeIfAbsent(majorMinor, _ -> new ArrayList<>()).add(contract.name());
            }
            String posture = collectContractComponentSchemas(contract, sharedSchemaVariants);
            if (posture != null) {
                additionalPropsPostures.computeIfAbsent(posture, _ -> new ArrayList<>()).add(contract.name());
            }
        }

        List<String> findings = new ArrayList<>();
        PortfolioDriftFormatter.formatDrift("OpenAPI specification version", versionFamilies).ifPresent(findings::add);
        sharedSchemaVariants.forEach((schemaName, variantMap) -> formatSchemaDiff(schemaName, variantMap, findings));
        PortfolioDriftFormatter.formatDrift("Component schema additionalProperties posture", additionalPropsPostures)
                .ifPresent(findings::add);
        reportDrift(data, SPEC, findings);
    }

    @SuppressWarnings("rawtypes")
    private static String collectContractComponentSchemas(LoadedContract contract,
                                                          Map<String, Map<Map<String, String>, List<String>>> sharedSchemaVariants) {
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(contract.openApi());
        Map<String, Integer> postureCounts = new LinkedHashMap<>();

        components.forEach((name, schema) -> {
            if (schema == null || !CatsModelUtils.isNotGeneratedPattern(name)) {
                return;
            }
            FlattenedObject flattened = flattenObjectSchema(schema, components);
            if (flattened.properties().isEmpty()) {
                return;
            }
            Map<String, String> props = schemaPropertyMap(flattened);
            sharedSchemaVariants
                    .computeIfAbsent(name, _ -> new LinkedHashMap<>())
                    .computeIfAbsent(props, _ -> new ArrayList<>())
                    .add(contract.name());
            String posture = classifyAdditionalPropertiesPosture(schema, components);
            if (posture != null) {
                postureCounts.merge(posture, 1, Integer::sum);
            }
        });
        return PortfolioDriftFormatter.dominantKey(postureCounts);
    }

    @SuppressWarnings("rawtypes")
    private static String classifyAdditionalPropertiesPosture(Schema<?> rawSchema, Map<String, Schema> components) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(rawSchema, components);
        if (resolved == null) {
            return null;
        }
        Object additional = resolved.getAdditionalProperties();
        if (additional instanceof Schema<?>) {
            return null;
        }
        if (Boolean.FALSE.equals(additional) || hasClosedAllOfBranch(resolved, components)) {
            return "closed (additionalProperties: false)";
        }
        return "open (additionalProperties: true/omitted)";
    }

    @SuppressWarnings("rawtypes")
    private static boolean hasClosedAllOfBranch(Schema<?> schema, Map<String, Schema> components) {
        if (CatsUtil.isEmpty(schema.getAllOf())) {
            return false;
        }
        for (Schema<?> branch : schema.getAllOf()) {
            Schema<?> resolved = CatsModelUtils.resolveSchema(branch, components);
            if (resolved != null && Boolean.FALSE.equals(resolved.getAdditionalProperties())) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("rawtypes")
    private static FlattenedObject flattenObjectSchema(Schema<?> root, Map<String, Schema> components) {
        Map<String, Schema<?>> properties = new TreeMap<>();
        Set<String> required = new LinkedHashSet<>();
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        collectFlattenedProperties(root, components, visited, new FlattenedObject(properties, required));
        return new FlattenedObject(properties, required);
    }

    @SuppressWarnings("rawtypes")
    private static void collectFlattenedProperties(Schema<?> rawSchema, Map<String, Schema> components,
                                                   Set<Schema<?>> visited, FlattenedObject acc) {
        Schema<?> schema = CatsModelUtils.resolveSchema(rawSchema, components);
        if (schema == null || !visited.add(schema)) {
            return;
        }
        if (CatsUtil.isNotEmpty(schema.getAllOf())) {
            for (Schema<?> branch : schema.getAllOf()) {
                collectFlattenedProperties(branch, components, visited, acc);
            }
        }
        if (CatsUtil.isNotEmpty(schema.getRequired())) {
            acc.required().addAll(schema.getRequired());
        }
        if (schema.getProperties() != null) {
            schema.getProperties().forEach((nameObj, propSchema) ->
                    acc.properties().put(String.valueOf(nameObj), (Schema<?>) propSchema));
        }
    }

    private static void formatSchemaDiff(String schemaName, Map<Map<String, String>, List<String>> variantMap,
                                         List<String> findings) {
        if (variantMap.size() <= 1) {
            return;
        }
        List<Map.Entry<Map<String, String>, List<String>>> sorted = variantMap.entrySet().stream()
                .sorted(Comparator.<Map.Entry<Map<String, String>, List<String>>>comparingInt(e -> e.getValue().size()).reversed()
                        .thenComparing(e -> e.getKey().toString()))
                .toList();
        int total = sorted.stream().mapToInt(e -> e.getValue().size()).sum();
        Map.Entry<Map<String, String>, List<String>> baseline = sorted.getFirst();
        String baselineLabel = sorted.get(1).getValue().size() == baseline.getValue().size() ? "baseline" : "majority";

        String diffs = sorted.stream()
                .skip(1)
                .map(outlier -> "%s -> %s".formatted(
                        PortfolioDriftFormatter.formatContractList(outlier.getValue()),
                        describePropertyDiff(baseline.getKey(), outlier.getKey())))
                .collect(Collectors.joining("; "));

        findings.add("Shared component schema '%s': %s %s (%d/%d contracts); drift: %s"
                .formatted(schemaName, baselineLabel, PortfolioDriftFormatter.formatContractList(baseline.getValue()),
                        baseline.getValue().size(), total, diffs));
    }

    private static String describePropertyDiff(Map<String, String> baseline, Map<String, String> outlier) {
        List<String> missing = new ArrayList<>();
        List<String> extra = new ArrayList<>();
        List<String> changed = new ArrayList<>();

        baseline.forEach((prop, baseDesc) -> {
            String outDesc = outlier.get(prop);
            if (outDesc == null) {
                missing.add(prop);
            } else if (!Objects.equals(baseDesc, outDesc)) {
                changed.add("%s (%s vs %s)".formatted(prop, outDesc, baseDesc));
            }
        });
        outlier.keySet().stream().filter(prop -> !baseline.containsKey(prop)).forEach(extra::add);

        List<String> parts = new ArrayList<>();
        if (!missing.isEmpty()) {
            parts.add("missing " + missing);
        }
        if (!extra.isEmpty()) {
            parts.add("extra " + extra);
        }
        if (!changed.isEmpty()) {
            parts.add("changed " + changed);
        }
        return String.join(", ", parts);
    }

    private static Map<String, String> schemaPropertyMap(FlattenedObject flattened) {
        Map<String, String> props = new TreeMap<>();
        flattened.properties().forEach((propName, rawProp) ->
                props.put(propName, propertyDescriptor(rawProp, flattened.required().contains(propName))));
        return props;
    }

    private record FlattenedObject(Map<String, Schema<?>> properties, Set<String> required) {
    }

    private static String propertyDescriptor(Schema<?> prop, boolean isRequired) {
        if (prop == null) {
            return "?";
        }
        String suffix = isRequired ? "*" : "";
        if (prop.get$ref() != null) {
            return "$" + CatsModelUtils.getSimpleRef(prop.get$ref()) + suffix;
        }
        String itemPart = "";
        if (prop.getItems() != null) {
            Schema<?> items = prop.getItems();
            String inner = items.get$ref() != null
                    ? "$" + CatsModelUtils.getSimpleRef(items.get$ref())
                    : StringUtils.defaultIfBlank(CatsModelUtils.getPrimaryType(items), "any");
            itemPart = "[" + inner + "]";
        }
        String type = CatsModelUtils.getPrimaryType(prop);
        String fmt = StringUtils.isNotBlank(prop.getFormat()) ? ":" + prop.getFormat() : "";
        return (type != null ? type : "any") + itemPart + fmt + suffix;
    }

    private static String extractMajorMinor(String version) {
        if (StringUtils.isBlank(version)) {
            return null;
        }
        String[] parts = version.trim().split("\\.", -1);
        return parts.length >= 2 ? parts[0] + "." + parts[1] : parts[0];
    }

    @Override
    public String description() {
        return "detects OpenAPI version family fragmentation and structural drift across identically named component schemas in a portfolio";
    }
}
