package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.BasePortfolioLinter;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.responses.ApiResponse;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@PortfolioLinter
@Singleton
public class ErrorStatusConventionDriftPortfolioLinter extends BasePortfolioLinter {
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that validation error status codes (400 vs 422) and error media types are consistent across contracts",
            "All contracts in the portfolio should follow a consistent validation error status code and error media type convention",
            "All contracts follow consistent error status code and media type conventions",
            "Error status code or error media type convention drift detected across portfolio"
    );

    public ErrorStatusConventionDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, List<String>> validationCodeStyles = new LinkedHashMap<>();
        Map<String, List<String>> errorMediaStyles = new LinkedHashMap<>();

        for (LoadedContract contract : portfolio.contracts()) {
            ContractErrorConventions conv = inspectContract(contract.openApi());
            if (conv.validationStyle() != null) {
                validationCodeStyles.computeIfAbsent(conv.validationStyle(), _ -> new ArrayList<>()).add(contract.name());
            }
            if (conv.errorMediaType() != null) {
                errorMediaStyles.computeIfAbsent(conv.errorMediaType(), _ -> new ArrayList<>()).add(contract.name());
            }
        }

        List<String> findings = new ArrayList<>();
        PortfolioDriftFormatter.formatDrift("Validation error status convention", validationCodeStyles).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("Error response media type", errorMediaStyles).ifPresent(findings::add);
        reportDrift(data, SPEC, findings);
    }

    private static ContractErrorConventions inspectContract(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return new ContractErrorConventions(null, null);
        }
        boolean[] flags = new boolean[2];
        Map<String, Integer> mediaCounts = new LinkedHashMap<>();
        openAPI.getPaths().values().forEach(item -> inspectPathItem(item, openAPI, flags, mediaCounts));

        String validationStyle = classifyValidationStyle(flags[0], flags[1]);
        String dominantMedia = PortfolioDriftFormatter.dominantKey(mediaCounts);
        return new ContractErrorConventions(validationStyle, dominantMedia);
    }

    private static void inspectPathItem(PathItem item, OpenAPI openAPI, boolean[] flags, Map<String, Integer> mediaCounts) {
        if (item == null || item.readOperationsMap() == null) {
            return;
        }
        item.readOperationsMap().values().forEach(op -> inspectOperation(op, openAPI, flags, mediaCounts));
    }

    private static void inspectOperation(Operation op, OpenAPI openAPI, boolean[] flags, Map<String, Integer> mediaCounts) {
        if (op == null || op.getResponses() == null) {
            return;
        }
        op.getResponses().forEach((code, rawResp) -> {
            if (code == null) {
                return;
            }
            if ("400".equals(code)) {
                flags[0] = true;
            } else if ("422".equals(code)) {
                flags[1] = true;
            }
            if (code.startsWith("4") || code.startsWith("5") || "default".equalsIgnoreCase(code)) {
                ApiResponse resp = OpenApiUtils.resolveApiResponse(rawResp, openAPI);
                if (resp != null && resp.getContent() != null) {
                    resp.getContent().keySet().forEach(ct -> mediaCounts.merge(ct.toLowerCase(Locale.ROOT), 1, Integer::sum));
                }
            }
        });
    }

    private static String classifyValidationStyle(boolean has400, boolean has422) {
        if (has400 && has422) {
            return "400+422";
        }
        if (has400) {
            return "400-only";
        }
        return has422 ? "422-only" : null;
    }

    private record ContractErrorConventions(String validationStyle, String errorMediaType) {
    }

    @Override
    public String description() {
        return "detects validation error status code (400 vs 422) and error response media type drift across contracts in a portfolio";
    }
}
