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
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@PortfolioLinter
@Singleton
public class StandardHeaderDriftPortfolioLinter extends BasePortfolioLinter {
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that platform tracing and idempotency headers use consistent names, types/formats, and required flags across contracts",
            "Tracing and idempotency headers should share a single canonical name and schema definition across the portfolio",
            "All contracts use consistent tracing and idempotency header definitions",
            "Standard platform header drift detected across portfolio"
    );

    public StandardHeaderDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, List<String>> tracingHeaders = new LinkedHashMap<>();
        Map<String, List<String>> idempotencyHeaders = new LinkedHashMap<>();

        for (LoadedContract contract : portfolio.contracts()) {
            ContractStandardHeaders headers = inspectContract(contract.openApi());
            if (headers.tracingSignature() != null) {
                tracingHeaders.computeIfAbsent(headers.tracingSignature(), _ -> new ArrayList<>()).add(contract.name());
            }
            if (headers.idempotencySignature() != null) {
                idempotencyHeaders.computeIfAbsent(headers.idempotencySignature(), _ -> new ArrayList<>()).add(contract.name());
            }
        }

        List<String> findings = new ArrayList<>();
        PortfolioDriftFormatter.formatDrift("Tracing header convention", tracingHeaders).ifPresent(findings::add);
        PortfolioDriftFormatter.formatDrift("Idempotency header convention", idempotencyHeaders).ifPresent(findings::add);
        reportDrift(data, SPEC, findings);
    }

    @SuppressWarnings("rawtypes")
    private static ContractStandardHeaders inspectContract(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return new ContractStandardHeaders(null, null);
        }
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(openAPI);
        Map<String, Integer> tracingCounts = new LinkedHashMap<>();
        Map<String, Integer> idempCounts = new LinkedHashMap<>();

        openAPI.getPaths().values().forEach(item -> inspectPathItem(item, openAPI, components, tracingCounts, idempCounts));
        return new ContractStandardHeaders(
                PortfolioDriftFormatter.dominantKey(tracingCounts),
                PortfolioDriftFormatter.dominantKey(idempCounts));
    }

    @SuppressWarnings("rawtypes")
    private static void inspectPathItem(PathItem item, OpenAPI openAPI, Map<String, Schema> components,
                                        Map<String, Integer> tracingCounts, Map<String, Integer> idempCounts) {
        if (item == null || item.readOperationsMap() == null) {
            return;
        }
        item.readOperationsMap().values().forEach(op -> {
            for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(item, op, openAPI)) {
                if (!"header".equalsIgnoreCase(param.getIn()) || StringUtils.isBlank(param.getName())) {
                    continue;
                }
                String norm = LinterVocabulary.normalizeParamName(param.getName());
                if (isTracingHeader(norm)) {
                    tracingCounts.merge(headerSignature(param, components), 1, Integer::sum);
                } else if (norm.contains("idempotency")) {
                    idempCounts.merge(headerSignature(param, components), 1, Integer::sum);
                }
            }
        });
    }

    private static boolean isTracingHeader(String normalizedName) {
        return LinterVocabulary.TRACING_HEADER_TOKENS.stream().anyMatch(normalizedName::contains);
    }

    @SuppressWarnings("rawtypes")
    private static String headerSignature(Parameter param, Map<String, Schema> components) {
        Schema<?> schema = CatsModelUtils.resolveSchema(param.getSchema(), components);
        String type = schema != null ? CatsModelUtils.getPrimaryType(schema) : null;
        String format = schema != null ? schema.getFormat() : null;
        String typePart = type == null ? "untyped" : (StringUtils.isNotBlank(format) ? type + ":" + format : type);
        String reqPart = Boolean.TRUE.equals(param.getRequired()) ? "required" : "optional";
        return "%s (%s, %s)".formatted(param.getName(), typePart.toLowerCase(Locale.ROOT), reqPart);
    }

    private record ContractStandardHeaders(String tracingSignature, String idempotencySignature) {
    }

    @Override
    public String description() {
        return "detects naming, schema, and requiredness drift on platform tracing and idempotency headers across contracts";
    }
}
