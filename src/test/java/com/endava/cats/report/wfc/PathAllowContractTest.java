package com.endava.cats.report.wfc;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

@QuarkusTest
class PathAllowContractTest {

    @Test
    void shouldSkipValidationWhenContractOrHeaderIsUnavailable() {
        PathAllowContract known = new PathAllowContract(Set.of("GET"), Set.of("GET"), true);

        Assertions.assertThat(PathAllowContract.UNKNOWN.matches(Set.of("DELETE"))).isTrue();
        Assertions.assertThat(known.matches(null)).isTrue();
        Assertions.assertThat(known.matches(Set.of())).isFalse();
    }

    @Test
    void shouldAllowOnlyImplicitMethodsWhenContractSetsAreNull() {
        PathAllowContract contract = new PathAllowContract(null, null, true);

        Assertions.assertThat(contract.matches(Set.of(" head ", "OPTIONS", " "))).isTrue();
        Assertions.assertThat(contract.matches(Set.of("GET"))).isFalse();
    }

    @Test
    void shouldMatchRequiredMethodsAndPermitOptionalAndImplicitMethods() {
        Set<String> required = new HashSet<>(Set.of("GET", "HEAD"));
        Set<String> permitted = new HashSet<>(Set.of("GET", "POST", "HEAD"));
        PathAllowContract contract = new PathAllowContract(required, permitted, true);
        required.clear();
        permitted.clear();

        Assertions.assertThat(contract.matches(Set.of(" get ", "post", "OPTIONS"))).isTrue();
        Assertions.assertThat(contract.matches(Set.of("GET"))).isTrue();
        Assertions.assertThat(contract.matches(Set.of("POST"))).isFalse();
        Assertions.assertThat(contract.matches(Set.of("GET", "DELETE"))).isFalse();
    }
}
