package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.fuzzer.contract.util.LinterVocabulary;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.BasePortfolioLinter;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.WordUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

@PortfolioLinter
@Singleton
public class SharedEnumDriftPortfolioLinter extends BasePortfolioLinter {
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that identically named component enum schemas and shared domain enum fields declare consistent value sets across contracts",
            "Shared component enums and domain enum fields should declare identical enum values across all contracts",
            "All shared component enums and domain enum fields are consistent across the portfolio",
            "Shared enum value drift detected across portfolio"
    );

    public SharedEnumDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, Map<Set<String>, List<String>>> componentEnumVariants = collectComponentEnums(portfolio);
        List<String> findings = new ArrayList<>();
        Set<String> reportedComponentEnums = new LinkedHashSet<>();

        componentEnumVariants.forEach((name, variantMap) -> {
            if (appendEnumDiff("Shared component enum '%s'".formatted(name), variantMap, findings)) {
                reportedComponentEnums.add(name);
            }
        });

        Map<String, Map<Set<String>, List<String>>> fieldEnumVariants = collectDomainFieldEnums(portfolio, reportedComponentEnums);
        fieldEnumVariants.forEach((propName, variantMap) ->
                appendEnumDiff("Shared domain enum field '%s'".formatted(propName), variantMap, findings));

        reportDrift(data, SPEC, findings);
    }

    @SuppressWarnings("rawtypes")
    private static Map<String, Map<Set<String>, List<String>>> collectComponentEnums(PortfolioContext portfolio) {
        Map<String, Map<Set<String>, List<String>>> variants = new TreeMap<>();
        for (LoadedContract contract : portfolio.contracts()) {
            Map<String, Schema> components = OpenApiUtils.getComponentSchemas(contract.openApi());
            components.forEach((name, rawSchema) -> {
                if (!CatsModelUtils.isNotGeneratedPattern(name)) {
                    return;
                }
                Schema<?> resolved = CatsModelUtils.resolveSchema(rawSchema, components);
                Set<String> enumValues = extractEnumValues(resolved);
                if (!enumValues.isEmpty()) {
                    variants.computeIfAbsent(name, _ -> new LinkedHashMap<>())
                            .computeIfAbsent(enumValues, _ -> new ArrayList<>())
                            .add(contract.name());
                }
            });
        }
        return variants;
    }

    private static Map<String, Map<Set<String>, List<String>>> collectDomainFieldEnums(PortfolioContext portfolio,
                                                                                       Set<String> reportedComponentEnums) {
        Map<String, Map<Set<String>, List<String>>> variants = new TreeMap<>();
        for (LoadedContract contract : portfolio.contracts()) {
            Map<String, Set<Set<String>>> contractFields = collectContractFieldEnums(contract.openApi(), reportedComponentEnums);
            contractFields.forEach((propName, valueSets) -> {
                for (Set<String> values : valueSets) {
                    variants.computeIfAbsent(propName, _ -> new LinkedHashMap<>())
                            .computeIfAbsent(values, _ -> new ArrayList<>())
                            .add(contract.name());
                }
            });
        }
        return variants;
    }

    @SuppressWarnings("rawtypes")
    private static Map<String, Set<Set<String>>> collectContractFieldEnums(OpenAPI openAPI, Set<String> reportedComponentEnums) {
        Map<String, Set<Set<String>>> result = new LinkedHashMap<>();
        if (openAPI == null) {
            return result;
        }
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(openAPI);
        SchemaWalker.walk(openAPI, (_, schema) -> inspectSchemaProperties(schema, components, reportedComponentEnums, result));
        return result;
    }

    @SuppressWarnings("rawtypes")
    private static void inspectSchemaProperties(Schema<?> schema, Map<String, Schema> components,
                                                Set<String> reportedComponentEnums, Map<String, Set<Set<String>>> result) {
        if (schema == null || schema.getProperties() == null) {
            return;
        }
        schema.getProperties().forEach((propNameObj, rawProp) -> {
            String propName = String.valueOf(propNameObj);
            if (!isTrackableEnumField(propName, rawProp, reportedComponentEnums)) {
                return;
            }
            Set<String> values = extractEnumValues(CatsModelUtils.resolveSchema(rawProp, components));
            if (!values.isEmpty()) {
                result.computeIfAbsent(propName, _ -> new LinkedHashSet<>()).add(values);
            }
        });
    }

    private static boolean isTrackableEnumField(String propName, Schema<?> rawProp, Set<String> reportedComponentEnums) {
        if (rawProp == null) {
            return false;
        }
        if (rawProp.get$ref() != null && reportedComponentEnums.contains(CatsModelUtils.getSimpleRef(rawProp.get$ref()))) {
            return false;
        }
        String normalized = WordUtils.normalizeAlphaNumeric(propName);
        return !normalized.isEmpty() && !LinterVocabulary.POLYMORPHIC_GENERIC_NAMES.contains(normalized);
    }

    private static Set<String> extractEnumValues(Schema<?> schema) {
        if (schema == null || CatsUtil.isEmpty(schema.getEnum())) {
            return Set.of();
        }
        Set<String> values = new TreeSet<>();
        for (Object value : schema.getEnum()) {
            if (value != null) {
                values.add(String.valueOf(value));
            }
        }
        return values;
    }

    private static boolean appendEnumDiff(String subject, Map<Set<String>, List<String>> variantMap, List<String> findings) {
        long distinctContracts = variantMap.values().stream().flatMap(List::stream).distinct().count();
        if (distinctContracts < 2 || variantMap.size() <= 1) {
            return false;
        }
        List<Map.Entry<Set<String>, List<String>>> sorted = variantMap.entrySet().stream()
                .sorted(Comparator.<Map.Entry<Set<String>, List<String>>>comparingInt(e -> e.getValue().size()).reversed()
                        .thenComparing(e -> e.getKey().toString()))
                .toList();
        Map.Entry<Set<String>, List<String>> baseline = sorted.getFirst();
        String baselineLabel = sorted.get(1).getValue().size() == baseline.getValue().size() ? "baseline" : "majority";

        String diffs = sorted.stream()
                .skip(1)
                .map(outlier -> "%s -> %s".formatted(
                        PortfolioDriftFormatter.formatContractList(outlier.getValue()),
                        describeValueDiff(baseline.getKey(), outlier.getKey())))
                .collect(Collectors.joining("; "));

        findings.add("%s: %s %s %s (%d/%d contracts); drift: %s"
                .formatted(subject, baselineLabel, baseline.getKey(),
                        PortfolioDriftFormatter.formatContractList(baseline.getValue()),
                        baseline.getValue().size(), distinctContracts, diffs));
        return true;
    }

    private static String describeValueDiff(Set<String> baseline, Set<String> outlier) {
        List<String> missing = baseline.stream().filter(v -> !outlier.contains(v)).toList();
        List<String> extra = outlier.stream().filter(v -> !baseline.contains(v)).toList();
        List<String> parts = new ArrayList<>();
        if (!missing.isEmpty()) {
            parts.add("missing " + missing);
        }
        if (!extra.isEmpty()) {
            parts.add("extra " + extra);
        }
        return String.join(", ", parts);
    }

    @Override
    public String description() {
        return "detects missing, extra, or misspelled values across shared component enum schemas and domain enum fields in a portfolio";
    }
}
