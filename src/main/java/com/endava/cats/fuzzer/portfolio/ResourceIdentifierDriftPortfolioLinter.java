package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.BasePortfolioLinter;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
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
public class ResourceIdentifierDriftPortfolioLinter extends BasePortfolioLinter {
    private static final Set<String> NON_RESOURCE_SEGMENTS = Set.of("api", "rest", "public", "private", "internal", "external");
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that shared resource path segments use consistent identifier variable names and types across contracts",
            "Identical resource path segments across contracts should use the same path variable name and identifier type/format",
            "Resource path identifier names and types are consistent across the portfolio",
            "Resource identifier naming or type drift detected across portfolio"
    );

    public ResourceIdentifierDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, Map<String, List<String>>> segmentVarNames = new TreeMap<>();
        Map<String, Map<String, List<String>>> segmentIdTypes = new TreeMap<>();
        Map<String, List<String>> primaryIdTypes = new LinkedHashMap<>();

        for (LoadedContract contract : portfolio.contracts()) {
            ContractIdScan scan = inspectContract(contract.openApi());
            mergeContractMap(contract.name(), scan.segmentVarNames(), segmentVarNames);
            mergeContractMap(contract.name(), scan.segmentIdTypes(), segmentIdTypes);
            String dominantPrimaryType = PortfolioDriftFormatter.dominantKey(scan.primaryIdTypeCounts());
            if (dominantPrimaryType != null) {
                primaryIdTypes.computeIfAbsent(dominantPrimaryType, _ -> new ArrayList<>()).add(contract.name());
            }
        }

        List<String> findings = new ArrayList<>();
        appendSegmentDrift("Resource '/%s/{...}' path variable name", segmentVarNames, findings);
        appendSegmentDrift("Resource '/%s/{...}' identifier type", segmentIdTypes, findings);
        PortfolioDriftFormatter.formatDrift("Primary resource identifier type", primaryIdTypes).ifPresent(findings::add);
        reportDrift(data, SPEC, findings);
    }

    @SuppressWarnings("rawtypes")
    private static ContractIdScan inspectContract(OpenAPI openAPI) {
        ContractIdScan scan = new ContractIdScan();
        if (openAPI == null || openAPI.getPaths() == null) {
            return scan;
        }
        ContractIdContext ctx = new ContractIdContext(openAPI, OpenApiUtils.getComponentSchemas(openAPI), scan);
        openAPI.getPaths().forEach((path, item) -> inspectPath(path, item, ctx));
        return scan;
    }

    private static void inspectPath(String path, PathItem item, ContractIdContext ctx) {
        if (StringUtils.isBlank(path) || item == null) {
            return;
        }
        Map<String, Set<String>> pathParamTypes = collectPathParamTypes(item, ctx.openAPI(), ctx.components());
        String[] segments = path.split("/", -1);
        for (int i = 1; i < segments.length; i++) {
            String curr = segments[i];
            if (!isTemplate(curr)) {
                continue;
            }
            String varName = curr.substring(1, curr.length() - 1).trim();
            if (!varName.isEmpty()) {
                recordPathVar(segments[i - 1], varName, pathParamTypes.getOrDefault(varName, Set.of()), ctx.scan());
            }
        }
    }

    private static void recordPathVar(String prevSegment, String varName, Set<String> typeSigs, ContractIdScan scan) {
        if (isIdParameterName(varName)) {
            typeSigs.forEach(sig -> scan.primaryIdTypeCounts().merge(sig, 1, Integer::sum));
        }
        if (!isResourceSegment(prevSegment)) {
            return;
        }
        String resource = prevSegment.toLowerCase(Locale.ROOT);
        scan.segmentVarNames().computeIfAbsent(resource, _ -> new LinkedHashSet<>()).add(varName);
        if (!typeSigs.isEmpty()) {
            scan.segmentIdTypes().computeIfAbsent(resource, _ -> new LinkedHashSet<>()).addAll(typeSigs);
        }
    }

    @SuppressWarnings("rawtypes")
    private static Map<String, Set<String>> collectPathParamTypes(PathItem item, OpenAPI openAPI, Map<String, Schema> components) {
        Map<String, Set<String>> types = new LinkedHashMap<>();
        List<Operation> ops = item.readOperationsMap() != null && !item.readOperationsMap().isEmpty()
                ? new ArrayList<>(item.readOperationsMap().values())
                : List.of(new Operation());

        for (Operation op : ops) {
            for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(item, op, openAPI)) {
                if ("path".equalsIgnoreCase(param.getIn()) && StringUtils.isNotBlank(param.getName())) {
                    String sig = extractTypeSignature(param.getSchema(), components);
                    if (sig != null) {
                        types.computeIfAbsent(param.getName().trim(), _ -> new LinkedHashSet<>()).add(sig);
                    }
                }
            }
        }
        return types;
    }

    @SuppressWarnings("rawtypes")
    private static String extractTypeSignature(Schema<?> rawSchema, Map<String, Schema> components) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(rawSchema, components);
        if (resolved == null) {
            return null;
        }
        String type = CatsModelUtils.getPrimaryType(resolved);
        if (StringUtils.isBlank(type)) {
            return null;
        }
        String lowerType = type.toLowerCase(Locale.ROOT);
        return StringUtils.isNotBlank(resolved.getFormat())
                ? lowerType + ":" + resolved.getFormat().toLowerCase(Locale.ROOT)
                : lowerType;
    }

    static boolean isIdParameterName(String name) {
        if (StringUtils.isBlank(name)) {
            return false;
        }
        String trimmed = name.trim();
        if ("id".equalsIgnoreCase(trimmed)) {
            return true;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.endsWith("_id") || lower.endsWith("-id")) {
            return true;
        }
        return trimmed.length() > 2 && (trimmed.endsWith("Id") || trimmed.endsWith("ID"))
                && Character.isLowerCase(trimmed.charAt(trimmed.length() - 3));
    }

    private static boolean isResourceSegment(String segment) {
        if (StringUtils.isBlank(segment) || isTemplate(segment)) {
            return false;
        }
        String lower = segment.toLowerCase(Locale.ROOT);
        return !isVersionSegment(lower) && !NON_RESOURCE_SEGMENTS.contains(lower);
    }

    private static boolean isVersionSegment(String lower) {
        if (lower.length() < 2 || lower.charAt(0) != 'v') {
            return false;
        }
        for (String part : StringUtils.splitPreserveAllTokens(lower.substring(1), '.')) {
            if (part.isEmpty() || !isAsciiDigits(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAsciiDigits(String value) {
        return value.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private static boolean isTemplate(String segment) {
        return segment.length() > 2 && segment.startsWith("{") && segment.endsWith("}");
    }

    private static void mergeContractMap(String contractName, Map<String, Set<String>> perContract,
                                         Map<String, Map<String, List<String>>> global) {
        perContract.forEach((resource, values) -> {
            for (String value : values) {
                global.computeIfAbsent(resource, _ -> new LinkedHashMap<>())
                        .computeIfAbsent(value, _ -> new ArrayList<>())
                        .add(contractName);
            }
        });
    }

    private static void appendSegmentDrift(String labelTemplate, Map<String, Map<String, List<String>>> map,
                                           List<String> findings) {
        map.forEach((resource, variantMap) -> {
            long distinctContracts = variantMap.values().stream().flatMap(List::stream).distinct().count();
            if (distinctContracts >= 2) {
                PortfolioDriftFormatter.formatDrift(labelTemplate.formatted(resource), variantMap)
                        .ifPresent(findings::add);
            }
        });
    }

    @SuppressWarnings("rawtypes")
    private record ContractIdContext(OpenAPI openAPI, Map<String, Schema> components, ContractIdScan scan) {
    }

    private record ContractIdScan(Map<String, Set<String>> segmentVarNames,
                                  Map<String, Set<String>> segmentIdTypes,
                                  Map<String, Integer> primaryIdTypeCounts) {
        ContractIdScan() {
            this(new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>());
        }
    }

    @Override
    public String description() {
        return "detects inconsistent path variable names and identifier types for shared resource segments and primary IDs across contracts";
    }
}
