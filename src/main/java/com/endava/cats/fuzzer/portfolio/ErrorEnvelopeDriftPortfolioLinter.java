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
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@PortfolioLinter
@Singleton
public class ErrorEnvelopeDriftPortfolioLinter extends BasePortfolioLinter {
    private static final DriftReportSpec SPEC = new DriftReportSpec(
            "Check that 4xx/5xx error responses across all contracts share a consistent error envelope schema",
            "All contracts in the portfolio should use the same structured error response envelope",
            "All contracts use a consistent error response envelope",
            "Error envelope schema drift detected across portfolio"
    );

    public ErrorEnvelopeDriftPortfolioLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    protected void analyze(PortfolioContext portfolio, FuzzingData data) {
        Map<String, List<String>> envelopeToContracts = new LinkedHashMap<>();
        for (LoadedContract contract : portfolio.contracts()) {
            String dominant = dominantErrorEnvelope(contract.openApi());
            if (dominant != null) {
                envelopeToContracts.computeIfAbsent(dominant, _ -> new ArrayList<>()).add(contract.name());
            }
        }
        List<String> findings = PortfolioDriftFormatter.formatDrift("Error response envelope", envelopeToContracts)
                .map(List::of).orElse(List.of());
        reportDrift(data, SPEC, findings);
    }

    @SuppressWarnings("rawtypes")
    private static String dominantErrorEnvelope(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return null;
        }
        Map<String, Schema> components = OpenApiUtils.getComponentSchemas(openAPI);
        Map<String, Integer> counts = new LinkedHashMap<>();
        openAPI.getPaths().values().forEach(item -> collectFromPathItem(item, openAPI, components, counts));
        return PortfolioDriftFormatter.dominantKey(counts);
    }

    @SuppressWarnings("rawtypes")
    private static void collectFromPathItem(PathItem item, OpenAPI openAPI, Map<String, Schema> components,
                                            Map<String, Integer> counts) {
        if (item == null || item.readOperationsMap() == null) {
            return;
        }
        item.readOperationsMap().values().forEach(op -> collectFromOperation(op, openAPI, components, counts));
    }

    @SuppressWarnings("rawtypes")
    private static void collectFromOperation(Operation op, OpenAPI openAPI, Map<String, Schema> components,
                                             Map<String, Integer> counts) {
        if (op == null || op.getResponses() == null) {
            return;
        }
        op.getResponses().forEach((status, rawResp) -> {
            if (status == null || (!status.startsWith("4") && !status.startsWith("5") && !"default".equalsIgnoreCase(status))) {
                return;
            }
            ApiResponse resp = OpenApiUtils.resolveApiResponse(rawResp, openAPI);
            if (resp != null && resp.getContent() != null) {
                resp.getContent().forEach((ct, media) -> recordErrorMedia(ct, media, components, counts));
            }
        });
    }

    @SuppressWarnings("rawtypes")
    private static void recordErrorMedia(String contentType, MediaType media, Map<String, Schema> components,
                                         Map<String, Integer> counts) {
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).contains("json")
                || media == null || media.getSchema() == null) {
            return;
        }
        Schema<?> resolved = CatsModelUtils.resolveSchema(media.getSchema(), components);
        if (resolved == null) {
            return;
        }
        Set<String> props = extractPropertyNames(resolved, components);
        if (!props.isEmpty()) {
            counts.merge(String.join(",", props), 1, Integer::sum);
        }
    }

    @SuppressWarnings("rawtypes")
    private static Set<String> extractPropertyNames(Schema<?> schema, Map<String, Schema> components) {
        Set<String> props = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (schema.getProperties() != null) {
            props.addAll(schema.getProperties().keySet());
        }
        for (Schema<?> sub : CatsModelUtils.getComposedSchemas(schema)) {
            Schema<?> resolvedSub = CatsModelUtils.resolveSchema(sub, components);
            if (resolvedSub != null && resolvedSub.getProperties() != null) {
                props.addAll(resolvedSub.getProperties().keySet());
            }
        }
        return props;
    }

    @Override
    public String description() {
        return "detects 4xx/5xx error response envelope schema drift across contracts in a portfolio";
    }
}
