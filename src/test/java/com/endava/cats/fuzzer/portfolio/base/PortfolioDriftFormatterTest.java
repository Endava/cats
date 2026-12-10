package com.endava.cats.fuzzer.portfolio.base;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@QuarkusTest
class PortfolioDriftFormatterTest {

    @Test
    void shouldReturnEmptyWhenConsistentAndFormatMajorityVsOutliersWhenDrifting() {
        Assertions.assertThat(PortfolioDriftFormatter.formatDrift("Errors", Map.of("a,b", List.of("svc-a", "svc-b")))).isEmpty();

        Map<String, List<String>> variants = new LinkedHashMap<>();
        variants.put("errorCode,httpCode,message", List.of("svc-1", "svc-2", "svc-3"));
        variants.put("code,message", List.of("svc-4"));

        String formatted = PortfolioDriftFormatter.formatDrift("Error envelope", variants).orElseThrow();
        Assertions.assertThat(formatted)
                .contains("majority [errorCode,httpCode,message] (3/4 contracts)")
                .contains("outliers: [code,message] in [svc-4]");

        Map<String, List<String>> tie = new LinkedHashMap<>();
        tie.put("string", List.of("svc-1"));
        tie.put("string:uuid", List.of("svc-2"));
        Assertions.assertThat(PortfolioDriftFormatter.formatDrift("Token", tie).orElseThrow())
                .contains("split across 2 contracts")
                .doesNotContain("majority");

        Map<String, List<String>> overlapping = new LinkedHashMap<>();
        overlapping.put("integer:int64", List.of("svc-1", "svc-2", "svc-3"));
        overlapping.put("number", List.of("svc-2"));
        Assertions.assertThat(PortfolioDriftFormatter.formatDrift("Amount", overlapping).orElseThrow())
                .contains("majority [integer:int64] (3/3 contracts)");
    }

    @Test
    void shouldTruncateLongContractLists() {
        List<String> many = List.of("c1", "c2", "c3", "c4", "c5", "c6", "c7", "c8", "c9", "c10");

        Assertions.assertThat(PortfolioDriftFormatter.formatContractList(many)).contains("(+2 more)");
        Assertions.assertThat(PortfolioDriftFormatter.formatContractList(List.of())).isEqualTo("[]");
    }
}
