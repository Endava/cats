package com.endava.cats.tui.model;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsConfiguration;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

@QuarkusTest
class RunConfigurationSnapshotTest {
    @Test
    void shouldCarryTheExplicitBlackboxModeAndKeepLegacySnapshotsDisabled() {
        CatsConfiguration configuration = new CatsConfiguration("1", "synthetic.yml", "http://localhost", List.of(HttpMethod.GET), 1, 1, 1, 1);

        Assertions.assertThat(RunConfigurationSnapshot.from(configuration, true).blackbox()).isTrue();
        Assertions.assertThat(RunConfigurationSnapshot.from(configuration).blackbox()).isFalse();
        Assertions.assertThat(new RunConfigurationSnapshot("1", "synthetic.yml", "http://localhost", List.of("GET"), 1, 1, 1, 1).blackbox()).isFalse();
    }

    @Test
    void shouldPreserveRateLimitsForCallersThatDoNotSupplyIdentities() {
        var standard = new RunConfigurationSnapshot("1", "synthetic.yml", "/api", List.of("GET"), 2, 4, 3, 5, 120, 2, 15);
        var blackbox = new RunConfigurationSnapshot("1", "synthetic.yml", "/api", List.of("GET"), 2, 4, 3, 5, 120, 2, 15, true);

        Assertions.assertThat(standard).extracting(RunConfigurationSnapshot::maxRequestsPerMinute,
                RunConfigurationSnapshot::maxRateLimitRetries, RunConfigurationSnapshot::maxRetryAfterInSec,
                RunConfigurationSnapshot::blackbox, RunConfigurationSnapshot::identities)
                .containsExactly(120, 2, 15, false, List.of());
        Assertions.assertThat(blackbox).isEqualTo(new RunConfigurationSnapshot(
                "1", "synthetic.yml", "/api", List.of("GET"), 2, 4, 3, 5, 120, 2, 15, true, null));
    }

    @Test
    void shouldSnapshotIdentityNamesInDisplayOrder() {
        CatsConfiguration configuration = new CatsConfiguration("1", "synthetic.yml", "/api", List.of(HttpMethod.GET), 1, 1, 1, 1);
        var identities = new ArrayList<>(List.of("primary", "secondary"));
        var snapshot = RunConfigurationSnapshot.from(configuration, false, identities);

        identities.clear();

        Assertions.assertThat(snapshot.identities()).containsExactly("primary", "secondary");
    }
}
