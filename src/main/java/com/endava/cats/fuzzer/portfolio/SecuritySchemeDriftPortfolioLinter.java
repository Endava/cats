package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.BasePortfolioLinter;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@PortfolioLinter
@Singleton
public class SecuritySchemeDriftPortfolioLinter extends BasePortfolioLinter {
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that security scheme types and authentication mechanisms are consistent across all contracts",
            "All contracts in the portfolio should declare a consistent set of authentication security schemes",
            "All contracts use consistent authentication security schemes",
            "Security scheme drift detected across portfolio"
    );

    public SecuritySchemeDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, List<String>> schemeVariants = new LinkedHashMap<>();

        for (LoadedContract contract : portfolio.contracts()) {
            String sig = securitySignature(contract.openApi());
            schemeVariants.computeIfAbsent(sig, _ -> new ArrayList<>()).add(contract.name());
        }

        List<String> findings = PortfolioDriftFormatter.formatDrift("Authentication security schemes", schemeVariants)
                .map(List::of).orElse(List.of());
        reportDrift(data, SPEC, findings);
    }

    private static String securitySignature(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getComponents() == null
                || openAPI.getComponents().getSecuritySchemes() == null
                || openAPI.getComponents().getSecuritySchemes().isEmpty()) {
            return "none";
        }
        Set<String> signatures = new TreeSet<>();
        openAPI.getComponents().getSecuritySchemes().values().forEach(scheme -> {
            if (scheme != null && scheme.getType() != null) {
                signatures.add(formatScheme(scheme));
            }
        });
        return signatures.isEmpty() ? "none" : String.join("+", signatures);
    }

    private static String formatScheme(SecurityScheme scheme) {
        String type = scheme.getType().toString().toLowerCase(Locale.ROOT);
        return switch (scheme.getType()) {
            case HTTP -> {
                String sub = StringUtils.defaultIfBlank(scheme.getScheme(), "").toLowerCase(Locale.ROOT);
                String fmt = StringUtils.isNotBlank(scheme.getBearerFormat()) ? "(" + scheme.getBearerFormat() + ")" : "";
                yield "http:" + sub + fmt;
            }
            case APIKEY -> "apiKey:" + (scheme.getIn() != null ? scheme.getIn().toString().toLowerCase(Locale.ROOT) : "unknown");
            default -> type;
        };
    }

    @Override
    public String description() {
        return "detects authentication security scheme drift across contracts in a portfolio";
    }
}
