package com.endava.cats.fuzzer.portfolio.api;

import com.endava.cats.util.ConsoleUtils;

public interface PortfolioLinter {

    void lint(PortfolioContext portfolio);

    String description();

    default String name() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }
}
