package com.endava.cats.pool;

import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.KeyValuePair;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Enriches correlatable request headers with values captured in {@link RuntimeResourcePool}.
 */
final class ResourceHeaderEnricher {

    private ResourceHeaderEnricher() {
    }

    private record HeaderEnrichmentContext(ResourceRequestEnricher enricher, ServiceData data,
                                           List<KeyValuePair<String, Object>> headers, ResourceInstance pathResource,
                                           Map<String, ResourceInstance> requestBindings,
                                           List<KeyValuePair<String, Object>> enriched,
                                           List<ResourceCorrelation> correlations) {
    }

    static RuntimeResourcePool.ResolvedHeaders enrichHeaders(ResourceRequestEnricher enricher,
                                                             ServiceData data,
                                                             List<KeyValuePair<String, Object>> headers,
                                                             ResourceInstance pathResource) {
        HeaderEnrichmentContext ctx = new HeaderEnrichmentContext(
                enricher, data, headers, pathResource, new LinkedHashMap<>(), new ArrayList<>(headers), new ArrayList<>());
        Set<String> seen = new HashSet<>();
        headers.stream().map(KeyValuePair::getKey)
                .filter(Objects::nonNull)
                .filter(name -> seen.add(name.toLowerCase(Locale.ROOT)))
                .forEach(name -> enrichHeader(ctx, name));
        return new RuntimeResourcePool.ResolvedHeaders(List.copyOf(ctx.enriched()), List.copyOf(ctx.correlations()));
    }

    private static void enrichHeader(HeaderEnrichmentContext ctx, String name) {
        if (!ResourceSemanticNaming.isCorrelatableHeader(name) || ctx.enricher().hasExplicitHeader(ctx.data(), name)) {
            return;
        }
        Object currentValue = ctx.headers().stream().filter(header -> header.getKey().equalsIgnoreCase(name))
                .map(KeyValuePair::getValue).findFirst().orElse("");
        TargetField target = new TargetField(name, name, RequestTarget.Location.HEADER,
                ResourceSemanticNaming.valueShape(currentValue));
        String bindingKey = ResourceSemanticNaming.bindingKey(ctx.data().getRelativePath(), target);
        ResourceInstance boundResource = ctx.pathResource() == null ? ctx.requestBindings().get(bindingKey) : ctx.pathResource();
        ctx.enricher().resolve(ctx.data().getRelativePath(), target, boundResource, ctx.pathResource() != null).ifPresent(value -> {
            Object replacement = ctx.data().isFuzzedHeader(name)
                    ? FuzzingStrategy.mergeFuzzing(currentValue, value.value()) : value.value();
            if (Objects.equals(currentValue, replacement) || !matchesDeclaredHeaderFormat(ctx.data(), name, replacement)) {
                return;
            }
            for (int i = 0; i < ctx.enriched().size(); i++) {
                KeyValuePair<String, Object> header = ctx.enriched().get(i);
                if (header.getKey().equalsIgnoreCase(name)) {
                    ctx.enriched().set(i, new KeyValuePair<>(header.getKey(), replacement));
                }
            }
            ctx.requestBindings().put(bindingKey, value.resource());
            ctx.correlations().add(ResourceCorrelation.builder()
                    .sourceMethod(value.resource().sourceMethod().name())
                    .sourcePath(value.resource().sourcePath())
                    .sourceLocation(value.storedValue().sourceLocation())
                    .target(RequestTarget.header(name))
                    .value(value.value())
                    .build());
        });
    }

    private static boolean matchesDeclaredHeaderFormat(ServiceData data, String headerName, Object candidate) {
        if (data.getHeaders() == null || candidate == null) {
            return true;
        }
        return data.getHeaders().stream()
                .filter(header -> header.getName() != null && header.getName().equalsIgnoreCase(headerName))
                .map(CatsHeader::getFormat)
                .filter(StringUtils::isNotBlank)
                .allMatch(format -> ServiceData.isValidRuntimeFormat(format, String.valueOf(candidate)));
    }
}
