package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Infers discriminator values from contract-wide enum definitions and schema descriptions when an OpenAPI
 * discriminator omits explicit {@code mapping} entries and declares no {@code enum} on the discriminator property.
 */
public final class DiscriminatorValueInference {
    private static final int MIN_MATCHED_SIBLINGS = 2;
    private static final String AMBIGUOUS = "\0";
    private static final List<Pattern> DESCRIPTION_TOKEN_PATTERNS = List.of(
            Pattern.compile("\\*\\*([A-Za-z][A-Za-z0-9_-]{1,63})\\*\\*"),
            Pattern.compile("`([A-Za-z][A-Za-z0-9_-]{1,63})`"),
            Pattern.compile("['\"]([A-Za-z][A-Za-z0-9_-]{1,63})['\"]"),
            Pattern.compile("(?m)^\\s*[-*]\\s+([A-Za-z][A-Za-z0-9_-]{1,63})\\s*[:\\-–—]")
    );
    private static final List<String> COMMON_SCHEMA_SUFFIXES = List.of(
            "Request", "Response", "Payload", "Details", "Variant", "Config",
            "Model", "Event", "Data", "Item", "Info", "Type", "Dto", "DTO"
    );

    @SuppressWarnings("rawtypes")
    private final Map<String, Schema> schemaMap;
    private final IdentityHashMap<Schema<?>, String> schemaNamesByIdentity;
    private final Map<String, Set<String>> allChildrenByParent;
    private final List<EnumCandidate> contractEnums;
    private final Map<InferenceKey, Map<String, String>> cache = new HashMap<>();

    public record DiscriminatorContext(Schema<?> parentSchema, String parentSchemaName,
                                       String discriminatorPropertyName, List<String> siblingSchemaNames) {
    }

    private record EnumCandidate(String contextName, List<String> values) {
    }

    private record ScoringScope(List<String> siblings, String parentName, String propName) {
    }

    private record ScoredMapping(Map<String, String> mapping, int matchedCount, int exactMatches,
                                 int candidateSize, boolean nameAffinity) {
    }

    private record InferenceKey(String parentSchemaName, String discriminatorPropertyName,
                                List<String> siblings, String descriptionKey) {
    }

    @SuppressWarnings("rawtypes")
    public DiscriminatorValueInference(Map<String, Schema> schemaMap) {
        this.schemaMap = schemaMap == null ? Map.of() : schemaMap;
        this.schemaNamesByIdentity = indexSchemaNamesByIdentity(this.schemaMap);
        this.allChildrenByParent = CatsModelUtils.findAllOfChildrenByParent(this.schemaMap);
        this.contractEnums = collectContractEnums(this.schemaMap);
    }

    /**
     * Infers the discriminator value for {@code targetSchemaName} within {@code context}.
     */
    public Optional<String> inferValue(String targetSchemaName, DiscriminatorContext context) {
        if (StringUtils.isBlank(targetSchemaName) || context == null) {
            return Optional.empty();
        }
        Map<String, String> mapping = inferMapping(context);
        return Optional.ofNullable(mapping.get(CatsModelUtils.getSimpleRef(targetSchemaName)));
    }

    /**
     * Infers a mapping from concrete subtype schema name to discriminator literal for a polymorphic group.
     */
    public Map<String, String> inferMapping(DiscriminatorContext context) {
        if (context == null) {
            return Map.of();
        }
        String parentName = resolveParentSchemaName(context);
        List<String> siblings = collectSiblings(context, parentName);
        if (siblings.size() < MIN_MATCHED_SIBLINGS) {
            return Map.of();
        }
        List<String> descriptions = collectDescriptions(context);
        List<String> sortedSiblings = siblings.stream().sorted().toList();
        InferenceKey key = new InferenceKey(parentName, normalizePropertyName(context.discriminatorPropertyName()),
                sortedSiblings, String.join("\n", descriptions));
        return cache.computeIfAbsent(key, _ -> computeMapping(context, parentName, siblings, descriptions));
    }

    /**
     * Normalizes an identifier by stripping non-alphanumeric separators and lowercasing with {@link Locale#ROOT}.
     */
    public static String normalizeIdentifier(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder normalized = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                normalized.append(Character.toLowerCase(ch));
            }
        }
        return normalized.toString();
    }

    private Map<String, String> computeMapping(DiscriminatorContext context, String parentName,
                                               List<String> siblings, List<String> descriptions) {
        ScoringScope scope = new ScoringScope(siblings, parentName, context.discriminatorPropertyName());
        Map<String, String> resolved = new LinkedHashMap<>(matchBestContractEnum(scope));
        if (resolved.size() < siblings.size()) {
            Map<String, String> fromDescription = matchFromDescriptions(scope, descriptions);
            fromDescription.forEach(resolved::putIfAbsent);
        }
        return resolved.isEmpty() ? Map.of() : Collections.unmodifiableMap(resolved);
    }

    private String resolveParentSchemaName(DiscriminatorContext context) {
        if (StringUtils.isNotBlank(context.parentSchemaName())) {
            return CatsModelUtils.getSimpleRef(context.parentSchemaName());
        }
        Schema<?> parent = context.parentSchema();
        if (parent == null) {
            return "";
        }
        String byIdentity = schemaNamesByIdentity.get(parent);
        return byIdentity != null ? byIdentity : StringUtils.defaultString(parent.getName());
    }

    @SuppressWarnings("rawtypes")
    private static IdentityHashMap<Schema<?>, String> indexSchemaNamesByIdentity(Map<String, Schema> schemaMap) {
        IdentityHashMap<Schema<?>, String> byIdentity = new IdentityHashMap<>();
        schemaMap.forEach((key, value) -> {
            if (value != null && isContractSchemaKey(key)) {
                byIdentity.putIfAbsent(value, CatsModelUtils.getSimpleRef(key));
            }
        });
        return byIdentity;
    }

    private List<String> collectSiblings(DiscriminatorContext context, String parentName) {
        Set<String> siblings = new LinkedHashSet<>();
        if (context.siblingSchemaNames() != null) {
            context.siblingSchemaNames().stream()
                    .filter(StringUtils::isNotBlank)
                    .map(CatsModelUtils::getSimpleRef)
                    .forEach(siblings::add);
        }
        if (StringUtils.isNotBlank(parentName)) {
            siblings.addAll(allChildrenByParent.getOrDefault(parentName, Set.of()));
            siblings.remove(parentName);
        }
        addOneOfAnyOfRefSiblings(context.parentSchema(), siblings);
        return List.copyOf(siblings);
    }

    @SuppressWarnings("rawtypes")
    private void addOneOfAnyOfRefSiblings(Schema<?> parentSchema, Set<String> siblings) {
        if (parentSchema == null) {
            return;
        }
        List<Schema> variants = CatsModelUtils.getInterfaces(parentSchema);
        if (CatsUtil.isEmpty(variants)) {
            return;
        }
        List<Schema> filtered = CatsModelUtils.filterPolymorphicBaseSchemas(variants, this::resolveSchemaByRef);
        for (Schema<?> variant : filtered) {
            if (variant != null && StringUtils.isNotBlank(variant.get$ref())) {
                siblings.add(CatsModelUtils.getSimpleRef(variant.get$ref()));
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private Schema resolveSchemaByRef(String ref) {
        if (ref == null) {
            return null;
        }
        Schema direct = schemaMap.get(ref);
        return direct != null ? direct : schemaMap.get(CatsModelUtils.getSimpleRef(ref));
    }

    private Map<String, String> matchBestContractEnum(ScoringScope scope) {
        List<ScoredMapping> matches = contractEnums.stream()
                .map(candidate -> scoreCandidate(scope, candidate, true))
                .flatMap(Optional::stream)
                .toList();
        return selectUnanimousBest(matches);
    }

    private Map<String, String> matchFromDescriptions(ScoringScope scope, List<String> descriptions) {
        if (descriptions.isEmpty()) {
            return Map.of();
        }
        String combined = String.join("\n", descriptions);
        List<ScoredMapping> perPatternMatches = DESCRIPTION_TOKEN_PATTERNS.stream()
                .map(pattern -> extractTokens(combined, pattern))
                .filter(tokens -> tokens.size() >= MIN_MATCHED_SIBLINGS)
                .map(tokens -> scoreCandidate(scope, new EnumCandidate("", tokens), false))
                .flatMap(Optional::stream)
                .toList();
        Map<String, String> bestPerPattern = selectUnanimousBest(perPatternMatches);
        if (!bestPerPattern.isEmpty()) {
            return bestPerPattern;
        }
        List<String> allTokens = extractAllFormattedTokens(combined);
        return scoreCandidate(scope, new EnumCandidate("", allTokens), false)
                .map(ScoredMapping::mapping)
                .orElse(Map.of());
    }

    private List<String> collectDescriptions(DiscriminatorContext context) {
        List<String> descriptions = new ArrayList<>();
        Schema<?> parent = context.parentSchema();
        if (parent == null) {
            return descriptions;
        }
        addIfNotBlank(descriptions, parent.getDescription());
        if (parent.getProperties() != null && StringUtils.isNotBlank(context.discriminatorPropertyName())) {
            Schema<?> prop = parent.getProperties().get(context.discriminatorPropertyName());
            if (prop != null) {
                addIfNotBlank(descriptions, prop.getDescription());
            }
        }
        return descriptions;
    }

    private static void addIfNotBlank(List<String> target, String value) {
        if (StringUtils.isNotBlank(value)) {
            target.add(value);
        }
    }

    private static List<String> extractTokens(String text, Pattern pattern) {
        Set<String> tokens = new LinkedHashSet<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            tokens.add(matcher.group(1));
        }
        return List.copyOf(tokens);
    }

    private static List<String> extractAllFormattedTokens(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        for (Pattern pattern : DESCRIPTION_TOKEN_PATTERNS) {
            tokens.addAll(extractTokens(text, pattern));
        }
        return List.copyOf(tokens);
    }

    private Optional<ScoredMapping> scoreCandidate(ScoringScope scope, EnumCandidate candidate, boolean enforcePrecision) {
        Map<String, String> lookup = buildNormalizedLookup(candidate.values());
        if (lookup.isEmpty()) {
            return Optional.empty();
        }
        Map<String, String> matched = new LinkedHashMap<>();
        int exactMatches = matchExactSiblings(scope.siblings(), lookup, matched);
        matchStrippedSiblings(scope.siblings(), scope.parentName(), lookup, matched);
        removeDuplicateValues(matched);

        int matchedCount = matched.size();
        if (!meetsThresholds(matchedCount, scope.siblings().size(), candidate.values().size(), enforcePrecision)) {
            return Optional.empty();
        }
        boolean affinity = hasNameAffinity(candidate.contextName(), scope.parentName(), scope.propName());
        return Optional.of(new ScoredMapping(Map.copyOf(matched), matchedCount, exactMatches, candidate.values().size(), affinity));
    }

    private static Map<String, String> buildNormalizedLookup(List<String> values) {
        Map<String, String> lookup = new LinkedHashMap<>();
        for (String value : values) {
            String normalized = normalizeIdentifier(value);
            if (normalized.isEmpty()) {
                continue;
            }
            lookup.merge(normalized, value, (existing, incoming) -> existing.equals(incoming) ? existing : AMBIGUOUS);
        }
        lookup.values().removeIf(AMBIGUOUS::equals);
        return lookup;
    }

    private static int matchExactSiblings(List<String> siblings, Map<String, String> lookup, Map<String, String> matched) {
        int exact = 0;
        for (String sibling : siblings) {
            String value = lookup.get(normalizeIdentifier(sibling));
            if (value != null) {
                matched.put(sibling, value);
                exact++;
            }
        }
        return exact;
    }

    private static void matchStrippedSiblings(List<String> siblings, String parentName,
                                              Map<String, String> lookup, Map<String, String> matched) {
        List<String> unmatched = siblings.stream().filter(s -> !matched.containsKey(s)).toList();
        if (unmatched.isEmpty()) {
            return;
        }
        Map<String, String> stripped = stripSharedAffix(unmatched, parentName);
        for (String sibling : unmatched) {
            String stem = stripped.get(sibling);
            if (stem != null) {
                String value = lookup.get(normalizeIdentifier(stem));
                if (value != null) {
                    matched.put(sibling, value);
                }
            }
        }
    }

    private static Map<String, String> stripSharedAffix(List<String> siblings, String parentName) {
        if (StringUtils.isNotBlank(parentName)) {
            Map<String, String> byParentSuffix = tryStripSuffix(siblings, parentName);
            if (!byParentSuffix.isEmpty()) {
                return byParentSuffix;
            }
            Map<String, String> byParentPrefix = tryStripPrefix(siblings, parentName);
            if (!byParentPrefix.isEmpty()) {
                return byParentPrefix;
            }
        }
        for (String suffix : COMMON_SCHEMA_SUFFIXES) {
            Map<String, String> bySuffix = tryStripSuffix(siblings, suffix);
            if (!bySuffix.isEmpty()) {
                return bySuffix;
            }
        }
        return Map.of();
    }

    private static Map<String, String> tryStripSuffix(List<String> siblings, String suffix) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String sibling : siblings) {
            if (sibling.length() <= suffix.length() || !endsWithIgnoreCase(sibling, suffix)) {
                return Map.of();
            }
            result.put(sibling, sibling.substring(0, sibling.length() - suffix.length()));
        }
        return result;
    }

    private static Map<String, String> tryStripPrefix(List<String> siblings, String prefix) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String sibling : siblings) {
            if (sibling.length() <= prefix.length() || !startsWithIgnoreCase(sibling, prefix)) {
                return Map.of();
            }
            result.put(sibling, sibling.substring(prefix.length()));
        }
        return result;
    }

    private static boolean endsWithIgnoreCase(String value, String suffix) {
        return value.regionMatches(true, value.length() - suffix.length(), suffix, 0, suffix.length());
    }

    private static boolean startsWithIgnoreCase(String value, String prefix) {
        return value.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static void removeDuplicateValues(Map<String, String> matched) {
        Map<String, Integer> valueCounts = new HashMap<>();
        matched.values().forEach(v -> valueCounts.merge(v, 1, Integer::sum));
        matched.entrySet().removeIf(entry -> valueCounts.getOrDefault(entry.getValue(), 0) > 1);
    }

    private static boolean meetsThresholds(int matchedCount, int siblingCount, int candidateSize, boolean enforcePrecision) {
        if (matchedCount < MIN_MATCHED_SIBLINGS) {
            return false;
        }
        if (matchedCount * 5 < siblingCount * 4) {
            return false;
        }
        return !enforcePrecision || matchedCount * 5 >= candidateSize * 2;
    }

    private static boolean hasNameAffinity(String contextName, String parentName, String propName) {
        String normalizedContext = normalizeIdentifier(contextName);
        if (normalizedContext.isEmpty()) {
            return false;
        }
        String normalizedParent = normalizeIdentifier(parentName);
        if (normalizedParent.length() >= 3 && normalizedContext.contains(normalizedParent)) {
            return true;
        }
        String normalizedProp = normalizeIdentifier(propName);
        return normalizedProp.length() >= 4 && normalizedContext.contains(normalizedProp);
    }

    private static Map<String, String> selectUnanimousBest(List<ScoredMapping> matches) {
        if (matches.isEmpty()) {
            return Map.of();
        }
        ScoredMapping best = matches.getFirst();
        for (ScoredMapping candidate : matches) {
            if (compareScore(candidate, best) > 0) {
                best = candidate;
            }
        }
        ScoredMapping top = best;
        List<ScoredMapping> tied = matches.stream()
                .filter(candidate -> compareScore(candidate, top) == 0)
                .toList();
        return intersectMappings(tied);
    }

    private static int compareScore(ScoredMapping a, ScoredMapping b) {
        int cmp = Integer.compare(a.matchedCount(), b.matchedCount());
        if (cmp != 0) {
            return cmp;
        }
        cmp = Integer.compare(a.exactMatches(), b.exactMatches());
        if (cmp != 0) {
            return cmp;
        }
        cmp = Integer.compare(b.candidateSize(), a.candidateSize());
        if (cmp != 0) {
            return cmp;
        }
        return Boolean.compare(a.nameAffinity(), b.nameAffinity());
    }

    private static Map<String, String> intersectMappings(List<ScoredMapping> tied) {
        if (tied.size() == 1) {
            return tied.getFirst().mapping();
        }
        Map<String, String> consensus = new LinkedHashMap<>();
        Map<String, String> first = tied.getFirst().mapping();
        for (Map.Entry<String, String> entry : first.entrySet()) {
            boolean allAgree = tied.stream()
                    .allMatch(other -> Objects.equals(entry.getValue(), other.mapping().get(entry.getKey())));
            if (allAgree) {
                consensus.put(entry.getKey(), entry.getValue());
            }
        }
        return consensus.size() >= MIN_MATCHED_SIBLINGS ? Map.copyOf(consensus) : Map.of();
    }

    @SuppressWarnings("rawtypes")
    private static List<EnumCandidate> collectContractEnums(Map<String, Schema> schemaMap) {
        List<EnumCandidate> candidates = new ArrayList<>();
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        schemaMap.forEach((name, schema) -> {
            if (isContractSchemaKey(name) && schema != null) {
                collectEnumsFromSchema(CatsModelUtils.getSimpleRef(name), schema, visited, candidates);
            }
        });
        return List.copyOf(candidates);
    }

    @SuppressWarnings("rawtypes")
    private static void collectEnumsFromSchema(String contextName, Schema<?> schema,
                                               Set<Schema<?>> visited, List<EnumCandidate> candidates) {
        if (schema == null || !visited.add(schema)) {
            return;
        }
        extractStringEnumValues(schema).ifPresent(values -> candidates.add(new EnumCandidate(contextName, values)));
        if (schema.getProperties() != null) {
            schema.getProperties().forEach((propName, propSchema) -> {
                if (propSchema != null) {
                    collectEnumsFromSchema(propName, propSchema, visited, candidates);
                }
            });
        }
        if (schema.getItems() != null) {
            collectEnumsFromSchema(contextName, schema.getItems(), visited, candidates);
        }
        if (schema.getAdditionalProperties() instanceof Schema<?> additionalSchema) {
            collectEnumsFromSchema(contextName, additionalSchema, visited, candidates);
        }
        for (Schema<?> sub : CatsModelUtils.getComposedSchemas(schema)) {
            collectEnumsFromSchema(contextName, sub, visited, candidates);
        }
    }

    private static Optional<List<String>> extractStringEnumValues(Schema<?> schema) {
        List<?> rawEnum = schema.getEnum();
        if (CatsUtil.isEmpty(rawEnum)) {
            return Optional.empty();
        }
        Set<String> values = new LinkedHashSet<>();
        for (Object item : rawEnum) {
            if (item == null) {
                continue;
            }
            if (!(item instanceof CharSequence)) {
                return Optional.empty();
            }
            String text = item.toString().trim();
            if (!text.isEmpty()) {
                values.add(text);
            }
        }
        return values.size() >= MIN_MATCHED_SIBLINGS ? Optional.of(List.copyOf(values)) : Optional.empty();
    }

    private static boolean isContractSchemaKey(String key) {
        if (StringUtils.isBlank(key)) {
            return false;
        }
        String simple = CatsModelUtils.getSimpleRef(key);
        return CatsModelUtils.isNotGeneratedPattern(simple)
                && !simple.endsWith(CatsModelUtils.ORIGINAL_SCHEMA_SUFFIX)
                && !simple.startsWith("CatsChanged");
    }

    private static String normalizePropertyName(String propertyName) {
        return propertyName == null ? "" : propertyName.trim().toLowerCase(Locale.ROOT);
    }
}
