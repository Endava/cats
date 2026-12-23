package com.endava.cats.config;

import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FieldCorrelationRule;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Immutable parsed representation of a unified {@code cats.yml} / {@code cats.yaml} project configuration.
 */
public record CatsProjectConfig(
        Path sourcePath,
        boolean explicitlySupplied,
        Map<String, String> rootOptionDefaults,
        Map<String, Map<String, String>> subcommandOptionDefaults,
        Map<String, Map<String, Object>> headers,
        Map<String, Map<String, Object>> refData,
        Map<String, Map<String, Object>> queryParams,
        Map<String, Object> urlParams,
        List<FieldCorrelationRule> correlations,
        Map<String, ProfileLoader.Profile> customProfiles,
        Properties fuzzersConfig,
        Set<String> errorLeaksKeywords,
        List<String> pathsRunOrder,
        FingerprintingConfig fingerprinting,
        ResponseStatusMappingConfig responseStatusMapping) {

    public CatsProjectConfig(
            Path sourcePath,
            boolean explicitlySupplied,
            Map<String, String> rootOptionDefaults,
            Map<String, Map<String, String>> subcommandOptionDefaults,
            Map<String, Map<String, Object>> headers,
            Map<String, Map<String, Object>> refData,
            Map<String, Map<String, Object>> queryParams,
            Map<String, Object> urlParams,
            List<FieldCorrelationRule> correlations,
            Map<String, ProfileLoader.Profile> customProfiles,
            Properties fuzzersConfig,
            Set<String> errorLeaksKeywords,
            List<String> pathsRunOrder,
            FingerprintingConfig fingerprinting) {
        this(sourcePath, explicitlySupplied, rootOptionDefaults, subcommandOptionDefaults,
                headers, refData, queryParams, urlParams, correlations, customProfiles,
                fuzzersConfig, errorLeaksKeywords, pathsRunOrder, fingerprinting, ResponseStatusMappingConfig.EMPTY);
    }

    public CatsProjectConfig(
            Path sourcePath,
            boolean explicitlySupplied,
            Map<String, String> rootOptionDefaults,
            Map<String, Map<String, String>> subcommandOptionDefaults,
            Map<String, Map<String, Object>> headers,
            Map<String, Map<String, Object>> refData,
            Map<String, Map<String, Object>> queryParams,
            Map<String, Object> urlParams,
            List<FieldCorrelationRule> correlations,
            Map<String, ProfileLoader.Profile> customProfiles,
            Properties fuzzersConfig,
            Set<String> errorLeaksKeywords,
            List<String> pathsRunOrder) {
        this(sourcePath, explicitlySupplied, rootOptionDefaults, subcommandOptionDefaults,
                headers, refData, queryParams, urlParams, correlations, customProfiles,
                fuzzersConfig, errorLeaksKeywords, pathsRunOrder, FingerprintingConfig.EMPTY,
                ResponseStatusMappingConfig.EMPTY);
    }

    public CatsProjectConfig {
        rootOptionDefaults = copyStringMap(rootOptionDefaults);
        subcommandOptionDefaults = copyNestedStringMap(subcommandOptionDefaults);
        headers = copyScopedObjectMap(headers);
        refData = copyScopedObjectMap(refData);
        queryParams = copyScopedObjectMap(queryParams);
        urlParams = copyNullableValueMap(urlParams);
        correlations = correlations == null ? List.of() : List.copyOf(correlations);
        customProfiles = customProfiles == null ? Map.of() : Map.copyOf(customProfiles);
        fuzzersConfig = copyProperties(fuzzersConfig);
        errorLeaksKeywords = copyOrderedSet(errorLeaksKeywords);
        pathsRunOrder = pathsRunOrder == null ? List.of() : List.copyOf(pathsRunOrder);
        fingerprinting = fingerprinting == null ? FingerprintingConfig.EMPTY : fingerprinting;
        responseStatusMapping = responseStatusMapping == null
                ? ResponseStatusMappingConfig.EMPTY : responseStatusMapping;
    }

    @Override
    public Properties fuzzersConfig() {
        return copyProperties(fuzzersConfig);
    }

    public static CatsProjectConfig empty() {
        return new CatsProjectConfig(
                null, false, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of(), List.of(), Map.of(), new Properties(), Set.of(), List.of(),
                FingerprintingConfig.EMPTY, ResponseStatusMappingConfig.EMPTY);
    }

    private static Map<String, String> copyStringMap(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Map.copyOf(source);
    }

    private static Map<String, Map<String, String>> copyNestedStringMap(Map<String, Map<String, String>> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Map<String, String>> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, copyStringMap(value)));
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Map<String, Object>> copyScopedObjectMap(Map<String, Map<String, Object>> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Map<String, Object>> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, copyNullableValueMap(value)));
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Object> copyNullableValueMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static Properties copyProperties(Properties source) {
        Properties copy = new Properties();
        if (source != null) {
            source.stringPropertyNames().forEach(name -> copy.setProperty(name, source.getProperty(name)));
        }
        return copy;
    }

    private static Set<String> copyOrderedSet(Set<String> source) {
        if (source == null || source.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(source));
    }
}
