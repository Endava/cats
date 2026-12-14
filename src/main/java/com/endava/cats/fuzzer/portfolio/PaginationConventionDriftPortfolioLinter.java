package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.fuzzer.contract.util.LinterVocabulary;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.BasePortfolioLinter;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

@PortfolioLinter
@Singleton
public class PaginationConventionDriftPortfolioLinter extends BasePortfolioLinter {
    private static final Set<String> PAGINATION_HEADERS = Set.of(
            "xtotalcount", "totalcount", "xpagination", "link", "xnextpage", "nextpage"
    );
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that paginated GET endpoints across all contracts use consistent pagination query parameters, response styles, and envelope fields",
            "All paginated contracts in the portfolio should share the same pagination parameter naming, response style, and envelope property names",
            "All paginated contracts follow consistent pagination conventions",
            "Pagination convention drift detected across portfolio"
    );

    public PaginationConventionDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, List<String>> paramStyles = new LinkedHashMap<>();
        Map<String, List<String>> responseStyles = new LinkedHashMap<>();
        Map<String, List<String>> envelopeFields = new LinkedHashMap<>();

        for (LoadedContract contract : portfolio.contracts()) {
            ContractPaginationStyle style = inspectContract(contract.openApi());
            recordIfPresent(paramStyles, style.paramSignature(), contract.name());
            recordIfPresent(responseStyles, style.responseStyle(), contract.name());
            recordIfPresent(envelopeFields, style.envelopeSignature(), contract.name());
        }

        List<String> findings = new ArrayList<>();
        PortfolioDriftFormatter.formatDrift("Pagination query parameters", paramStyles).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("Pagination response style", responseStyles).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("Pagination response envelope fields", envelopeFields).ifPresent(findings::add);
        reportDrift(data, SPEC, findings);
    }

    @SuppressWarnings("rawtypes")
    private static ContractPaginationStyle inspectContract(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return new ContractPaginationStyle(null, null, null);
        }
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(openAPI);
        Map<String, Integer> paramCounts = new LinkedHashMap<>();
        Map<String, Integer> respCounts = new LinkedHashMap<>();
        Map<String, Integer> envelopeCounts = new LinkedHashMap<>();

        openAPI.getPaths().values().forEach(item -> {
            if (item == null || item.getGet() == null) {
                return;
            }
            Set<String> pagParams = extractPaginationParams(item, item.getGet(), openAPI);
            if (!pagParams.isEmpty()) {
                paramCounts.merge(String.join(",", pagParams), 1, Integer::sum);
                ResponseClassification resp = classifyResponse(item.getGet(), openAPI, components);
                if (resp != null) {
                    respCounts.merge(resp.style(), 1, Integer::sum);
                    if (resp.envelopeSignature() != null) {
                        envelopeCounts.merge(resp.envelopeSignature(), 1, Integer::sum);
                    }
                }
            }
        });
        return new ContractPaginationStyle(
                PortfolioDriftFormatter.dominantKey(paramCounts),
                PortfolioDriftFormatter.dominantKey(respCounts),
                PortfolioDriftFormatter.dominantKey(envelopeCounts));
    }

    private static Set<String> extractPaginationParams(PathItem item, Operation getOp, OpenAPI openAPI) {
        Set<String> found = new TreeSet<>();
        for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(item, getOp, openAPI)) {
            if ("query".equalsIgnoreCase(param.getIn()) && param.getName() != null
                    && LinterVocabulary.PAGINATION_PARAMS.contains(LinterVocabulary.normalizeParamName(param.getName()))) {
                found.add(param.getName());
            }
        }
        return found;
    }

    @SuppressWarnings("rawtypes")
    private static ResponseClassification classifyResponse(Operation getOp, OpenAPI openAPI, Map<String, Schema> components) {
        if (getOp.getResponses() == null) {
            return null;
        }
        return getOp.getResponses().entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getKey().startsWith("2"))
                .map(entry -> OpenApiUtils.resolveApiResponse(entry.getValue(), openAPI))
                .map(resp -> classifyResolvedResponse(resp, components))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    @SuppressWarnings("rawtypes")
    private static ResponseClassification classifyResolvedResponse(ApiResponse resp, Map<String, Schema> components) {
        if (resp == null) {
            return null;
        }
        if (hasPaginationHeaders(resp)) {
            return new ResponseClassification("pagination-headers", null);
        }
        if (resp.getContent() != null) {
            if (isBareArray(resp, components)) {
                return new ResponseClassification("bare-array", null);
            }
            return new ResponseClassification("envelope-object", extractEnvelopeSignature(resp, components));
        }
        return null;
    }

    private static boolean hasPaginationHeaders(ApiResponse resp) {
        return resp.getHeaders() != null && resp.getHeaders().keySet().stream()
                .map(h -> h.replaceAll("[-_]", "").toLowerCase(Locale.ROOT))
                .anyMatch(PAGINATION_HEADERS::contains);
    }

    @SuppressWarnings("rawtypes")
    private static boolean isBareArray(ApiResponse resp, Map<String, Schema> components) {
        for (MediaType media : resp.getContent().values()) {
            if (media != null && media.getSchema() != null
                    && CatsModelUtils.isArraySchema(CatsModelUtils.resolveSchema(media.getSchema(), components))) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("rawtypes")
    private static String extractEnvelopeSignature(ApiResponse resp, Map<String, Schema> components) {
        for (MediaType media : resp.getContent().values()) {
            if (media == null || media.getSchema() == null) {
                continue;
            }
            Set<String> keys = new TreeSet<>();
            collectObjectPropertyNames(media.getSchema(), components, Collections.newSetFromMap(new IdentityHashMap<>()), keys);
            if (!keys.isEmpty()) {
                return String.join(",", keys);
            }
        }
        return null;
    }

    @SuppressWarnings("rawtypes")
    private static void collectObjectPropertyNames(Schema<?> rawSchema, Map<String, Schema> components,
                                                   Set<Schema<?>> visited, Set<String> keys) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(rawSchema, components);
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        if (CatsUtil.isNotEmpty(resolved.getAllOf())) {
            for (Schema<?> branch : resolved.getAllOf()) {
                collectObjectPropertyNames(branch, components, visited, keys);
            }
        }
        if (resolved.getProperties() != null) {
            resolved.getProperties().keySet().forEach(key -> keys.add(String.valueOf(key)));
        }
    }

    private static void recordIfPresent(Map<String, List<String>> map, String key, String contractName) {
        if (key != null) {
            map.computeIfAbsent(key, _ -> new ArrayList<>()).add(contractName);
        }
    }

    private record ResponseClassification(String style, String envelopeSignature) {
    }

    private record ContractPaginationStyle(String paramSignature, String responseStyle, String envelopeSignature) {
    }

    @Override
    public String description() {
        return "detects pagination query parameter naming, response envelope style, and envelope field name drift across contracts in a portfolio";
    }
}
