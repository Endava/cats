package com.endava.cats.openapi.diff;

import com.endava.cats.openapi.diff.SpecDiffModels.ChangeType;
import com.endava.cats.openapi.diff.SpecDiffModels.OperationChange;
import com.endava.cats.openapi.diff.SpecDiffModels.OperationKey;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffResult;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffSummary;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

@QuarkusTest
class SpecDiffModelsTest {
    @Test
    void shouldTreatMissingCollectionsAsEmptyInDecodedDiffs() {
        var diff = new SpecDiffResult("base", null, null);
        var summary = new SpecDiffSummary("base", null, null, null, null, null, 0);

        Assertions.assertThat(diff.hasChanges()).isFalse();
        Assertions.assertThat(diff.hasBreakingChanges()).isFalse();
        Assertions.assertThat(diff.toSummary(null)).isEqualTo(summary);
    }

    @Test
    void shouldSnapshotChangedFacetsAndKeepRemovedOperationsOutOfTheExecutionScope() {
        var facets = new ArrayList<>(List.of("requestBody"));
        var changed = new OperationChange("POST", "/items", ChangeType.MODIFIED, facets);
        var removed = new OperationChange("GET", "/old", ChangeType.REMOVED, null);
        var diff = new SpecDiffResult("base", List.of(changed, removed), null);

        facets.clear();

        Assertions.assertThat(changed.changedFacets()).containsExactly("requestBody");
        Assertions.assertThat(diff.changedOperationKeys()).containsExactly(new OperationKey("POST", "/items"));
        Assertions.assertThat(diff.toSummary(null).removed()).containsExactly(removed.key().displayName());
    }
}
