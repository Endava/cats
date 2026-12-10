package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.args.NamingArguments.Naming;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.BasePortfolioLinter;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@PortfolioLinter
@Singleton
public class NamingConventionDriftPortfolioLinter extends BasePortfolioLinter {
    private static final List<Naming> IDENTIFIER_STYLES = List.of(
            Naming.KEBAB, Naming.SNAKE, Naming.CAMEL, Naming.PASCAL, Naming.UPPER_UNDERSCORE
    );
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that path segments, query parameters, JSON properties, and enum values follow consistent naming conventions across contracts",
            "All contracts in the portfolio should share the same naming casing conventions",
            "All contracts follow consistent naming conventions for paths, query params, properties, and enums",
            "Naming convention drift detected across portfolio"
    );

    public NamingConventionDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, List<String>> pathStyles = new LinkedHashMap<>();
        Map<String, List<String>> queryStyles = new LinkedHashMap<>();
        Map<String, List<String>> propStyles = new LinkedHashMap<>();
        Map<String, List<String>> enumStyles = new LinkedHashMap<>();

        for (LoadedContract contract : portfolio.contracts()) {
            ContractNamingProfile profile = inferNamingProfile(contract.openApi());
            recordIfPresent(pathStyles, profile.pathStyle(), contract.name());
            recordIfPresent(queryStyles, profile.queryStyle(), contract.name());
            recordIfPresent(propStyles, profile.propertyStyle(), contract.name());
            recordIfPresent(enumStyles, profile.enumStyle(), contract.name());
        }

        List<String> findings = new ArrayList<>();
        PortfolioDriftFormatter.formatDrift("Path segment casing", pathStyles).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("Query parameter casing", queryStyles).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("JSON property casing", propStyles).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("String enum casing", enumStyles).ifPresent(findings::add);
        reportDrift(data, SPEC, findings);
    }

    private static void recordIfPresent(Map<String, List<String>> map, String style, String contractName) {
        if (style != null) {
            map.computeIfAbsent(style, _ -> new ArrayList<>()).add(contractName);
        }
    }

    private static ContractNamingProfile inferNamingProfile(OpenAPI openAPI) {
        if (openAPI == null) {
            return new ContractNamingProfile(null, null, null, null);
        }
        Map<String, Integer> pathCounts = new LinkedHashMap<>();
        Map<String, Integer> queryCounts = new LinkedHashMap<>();
        Map<String, Integer> propCounts = new LinkedHashMap<>();
        Map<String, Integer> enumCounts = new LinkedHashMap<>();

        if (openAPI.getPaths() != null) {
            openAPI.getPaths().forEach((path, item) -> collectPathAndQueryNames(path, item, openAPI, pathCounts, queryCounts));
        }
        SchemaWalker.walk(openAPI, (_, schema) -> collectSchemaNames(schema, propCounts, enumCounts));

        return new ContractNamingProfile(
                PortfolioDriftFormatter.dominantKey(pathCounts),
                PortfolioDriftFormatter.dominantKey(queryCounts),
                PortfolioDriftFormatter.dominantKey(propCounts),
                PortfolioDriftFormatter.dominantKey(enumCounts));
    }

    private static void collectPathAndQueryNames(String path, PathItem item, OpenAPI openAPI,
                                                 Map<String, Integer> pathCounts, Map<String, Integer> queryCounts) {
        for (String segment : OpenApiUtils.getPathElements(path)) {
            if (OpenApiUtils.isNotAPathVariable(segment)) {
                tallyIdentifierStyle(segment, pathCounts);
            }
        }
        if (item == null || item.readOperationsMap() == null) {
            return;
        }
        item.readOperationsMap().values().forEach(op -> {
            for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(item, op, openAPI)) {
                if ("query".equalsIgnoreCase(param.getIn())) {
                    tallyIdentifierStyle(param.getName(), queryCounts);
                }
            }
        });
    }

    private static void collectSchemaNames(Schema<?> schema, Map<String, Integer> propCounts, Map<String, Integer> enumCounts) {
        if (schema == null) {
            return;
        }
        if (schema.getProperties() != null) {
            schema.getProperties().keySet().forEach(prop -> tallyIdentifierStyle(String.valueOf(prop), propCounts));
        }
        if (CatsUtil.isNotEmpty(schema.getEnum())) {
            for (Object val : schema.getEnum()) {
                if (val instanceof String str) {
                    tallyEnumStyle(str, enumCounts);
                }
            }
        }
    }

    private static void tallyIdentifierStyle(String identifier, Map<String, Integer> counts) {
        if (!isDistinguishingIdentifier(identifier)) {
            return;
        }
        String style = detectStyle(identifier);
        if (style != null) {
            counts.merge(style, 1, Integer::sum);
        }
    }

    private static void tallyEnumStyle(String value, Map<String, Integer> counts) {
        if (StringUtils.isBlank(value) || value.length() < 2) {
            return;
        }
        if (!isDistinguishingIdentifier(value)) {
            return;
        }
        String style = detectStyle(value);
        if (style != null) {
            counts.merge(style, 1, Integer::sum);
        }
    }

    private static boolean isDistinguishingIdentifier(String name) {
        if (StringUtils.isBlank(name)) {
            return false;
        }
        return name.indexOf('-') >= 0 || name.indexOf('_') >= 0 || name.chars().anyMatch(Character::isUpperCase);
    }

    private static String detectStyle(String value) {
        for (Naming naming : IDENTIFIER_STYLES) {
            if (naming.getPattern().matcher(value).matches()) {
                return naming.getDescription();
            }
        }
        return null;
    }

    private record ContractNamingProfile(String pathStyle, String queryStyle, String propertyStyle, String enumStyle) {
    }

    @Override
    public String description() {
        return "detects path, query parameter, JSON property, and enum naming convention drift across contracts in a portfolio";
    }
}
