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
            "Check that paginated GET endpoints across all contracts use consistent pagination query parameters and response styles",
            "All paginated contracts in the portfolio should share the same pagination parameter naming and response envelope style",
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

        for (LoadedContract contract : portfolio.contracts()) {
            ContractPaginationStyle style = inspectContract(contract.openApi());
            if (style.paramSignature() != null) {
                paramStyles.computeIfAbsent(style.paramSignature(), _ -> new ArrayList<>()).add(contract.name());
            }
            if (style.responseStyle() != null) {
                responseStyles.computeIfAbsent(style.responseStyle(), _ -> new ArrayList<>()).add(contract.name());
            }
        }

        List<String> findings = new ArrayList<>();
        PortfolioDriftFormatter.formatDrift("Pagination query parameters", paramStyles).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("Pagination response style", responseStyles).ifPresent(findings::add);
        reportDrift(data, SPEC, findings);
    }

    @SuppressWarnings("rawtypes")
    private static ContractPaginationStyle inspectContract(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return new ContractPaginationStyle(null, null);
        }
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(openAPI);
        Map<String, Integer> paramCounts = new LinkedHashMap<>();
        Map<String, Integer> respCounts = new LinkedHashMap<>();

        openAPI.getPaths().values().forEach(item -> {
            if (item == null || item.getGet() == null) {
                return;
            }
            Set<String> pagParams = extractPaginationParams(item, item.getGet(), openAPI);
            if (!pagParams.isEmpty()) {
                paramCounts.merge(String.join(",", pagParams), 1, Integer::sum);
                String respStyle = classifyResponseStyle(item.getGet(), openAPI, components);
                if (respStyle != null) {
                    respCounts.merge(respStyle, 1, Integer::sum);
                }
            }
        });
        return new ContractPaginationStyle(PortfolioDriftFormatter.dominantKey(paramCounts),
                PortfolioDriftFormatter.dominantKey(respCounts));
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
    private static String classifyResponseStyle(Operation getOp, OpenAPI openAPI, Map<String, Schema> components) {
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
    private static String classifyResolvedResponse(ApiResponse resp, Map<String, Schema> components) {
        if (resp == null) {
            return null;
        }
        if (hasPaginationHeaders(resp)) {
            return "pagination-headers";
        }
        if (resp.getContent() != null) {
            return isBareArray(resp, components) ? "bare-array" : "envelope-object";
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

    private record ContractPaginationStyle(String paramSignature, String responseStyle) {
    }

    @Override
    public String description() {
        return "detects pagination query parameter naming and response envelope style drift across contracts in a portfolio";
    }
}
