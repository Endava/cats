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
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.WordUtils;
import io.swagger.v3.oas.models.OpenAPI;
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
import java.util.TreeMap;

@PortfolioLinter
@Singleton
public class DomainFieldDriftPortfolioLinter extends BasePortfolioLinter {
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that shared domain property names use consistent types and formats across all contracts",
            "Domain properties shared by 2 or more contracts should declare the same type and format",
            "All shared domain fields across contracts use consistent types and formats",
            "Domain field type/format drift detected across portfolio"
    );

    public DomainFieldDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, Map<String, List<String>>> fieldToVariants = new TreeMap<>();

        for (LoadedContract contract : portfolio.contracts()) {
            Map<String, Set<String>> contractFields = collectContractDomainFields(contract.openApi());
            contractFields.forEach((propName, signatures) -> {
                for (String sig : signatures) {
                    fieldToVariants
                            .computeIfAbsent(propName, _ -> new LinkedHashMap<>())
                            .computeIfAbsent(sig, _ -> new ArrayList<>())
                            .add(contract.name());
                }
            });
        }

        List<String> findings = new ArrayList<>();
        fieldToVariants.forEach((propName, variantMap) -> {
            long distinctContracts = variantMap.values().stream().flatMap(List::stream).distinct().count();
            if (distinctContracts >= 2) {
                PortfolioDriftFormatter.formatDrift("Domain field '%s'".formatted(propName), variantMap)
                        .ifPresent(findings::add);
            }
        });
        reportDrift(data, SPEC, findings);
    }

    @SuppressWarnings("rawtypes")
    private static Map<String, Set<String>> collectContractDomainFields(OpenAPI openAPI) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        if (openAPI == null) {
            return result;
        }
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(openAPI);
        SchemaWalker.walk(openAPI, (_, schema) -> inspectSchema(schema, components, result));
        return result;
    }

    @SuppressWarnings("rawtypes")
    private static void inspectSchema(Schema<?> schema, Map<String, Schema> components, Map<String, Set<String>> result) {
        if (schema == null || schema.getProperties() == null) {
            return;
        }
        schema.getProperties().forEach((propNameObj, rawProp) -> {
            String propName = String.valueOf(propNameObj);
            Schema<?> resolved = CatsModelUtils.resolveSchema((Schema<?>) rawProp, components);
            if (resolved == null) {
                return;
            }
            String primaryType = CatsModelUtils.getPrimaryType(resolved);
            String normalized = WordUtils.normalizeAlphaNumeric(propName);
            if (isTrackableScalarField(normalized, primaryType)) {
                String sig = formatSignature(primaryType, resolved.getFormat());
                result.computeIfAbsent(propName, _ -> new LinkedHashSet<>()).add(sig);
            }
        });
    }

    private static boolean isTrackableScalarField(String normalized, String primaryType) {
        return !normalized.isEmpty()
                && StringUtils.isNotBlank(primaryType)
                && !LinterVocabulary.POLYMORPHIC_GENERIC_NAMES.contains(normalized)
                && !"object".equalsIgnoreCase(primaryType)
                && !"array".equalsIgnoreCase(primaryType);
    }

    private static String formatSignature(String primaryType, String format) {
        String lowerType = primaryType.toLowerCase(Locale.ROOT);
        return StringUtils.isNotBlank(format) ? lowerType + ":" + format.toLowerCase(Locale.ROOT) : lowerType;
    }

    @Override
    public String description() {
        return "detects type and format drift on shared domain property names across contracts in a portfolio";
    }
}
