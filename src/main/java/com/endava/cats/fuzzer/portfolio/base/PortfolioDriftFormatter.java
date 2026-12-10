package com.endava.cats.fuzzer.portfolio.base;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

public final class PortfolioDriftFormatter {
    private static final int MAX_LISTED_CONTRACTS = 8;

    private PortfolioDriftFormatter() {
    }

    public static Optional<String> formatDrift(String subject, Map<String, List<String>> variantToContracts) {
        if (variantToContracts == null || variantToContracts.size() <= 1) {
            return Optional.empty();
        }
        List<Map.Entry<String, List<String>>> sorted = variantToContracts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, List<String>>>comparingInt(e -> e.getValue().size()).reversed()
                        .thenComparing(Map.Entry::getKey))
                .toList();
        int totalContracts = (int) sorted.stream()
                .flatMap(e -> e.getValue().stream())
                .distinct()
                .count();
        Map.Entry<String, List<String>> top = sorted.getFirst();
        boolean tied = sorted.get(1).getValue().size() == top.getValue().size();
        if (tied) {
            String allVariants = sorted.stream()
                    .map(entry -> "[%s] in %s".formatted(entry.getKey(), formatContractList(entry.getValue())))
                    .collect(Collectors.joining("; "));
            return Optional.of("%s: split across %d contracts: %s".formatted(subject, totalContracts, allVariants));
        }

        String outliers = sorted.stream()
                .skip(1)
                .map(entry -> "[%s] in %s".formatted(entry.getKey(), formatContractList(entry.getValue())))
                .collect(Collectors.joining("; "));

        return Optional.of("%s: majority [%s] (%d/%d contracts); outliers: %s"
                .formatted(subject, top.getKey(), top.getValue().size(), totalContracts, outliers));
    }

    public static String dominantKey(Map<String, Integer> counts) {
        if (counts == null || counts.isEmpty()) {
            return null;
        }
        return counts.entrySet().stream()
                .max(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue)
                        .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    public static String formatContractList(List<String> contracts) {
        if (contracts == null || contracts.isEmpty()) {
            return "[]";
        }
        List<String> sorted = contracts.stream().distinct().sorted().toList();
        if (sorted.size() <= MAX_LISTED_CONTRACTS) {
            return sorted.toString();
        }
        List<String> head = sorted.subList(0, MAX_LISTED_CONTRACTS);
        return "%s (+%d more)".formatted(head, sorted.size() - MAX_LISTED_CONTRACTS);
    }
}
