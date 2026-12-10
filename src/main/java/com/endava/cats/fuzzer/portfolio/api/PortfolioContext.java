package com.endava.cats.fuzzer.portfolio.api;

import java.util.List;

public record PortfolioContext(List<LoadedContract> contracts, List<String> parseFailures) {

    public PortfolioContext {
        contracts = contracts == null ? List.of() : List.copyOf(contracts);
        parseFailures = parseFailures == null ? List.of() : List.copyOf(parseFailures);
    }

    public int contractCount() {
        return contracts.size();
    }
}
