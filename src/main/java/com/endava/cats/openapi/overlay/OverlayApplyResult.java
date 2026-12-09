package com.endava.cats.openapi.overlay;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Outcome of applying one or more OpenAPI Overlay 1.0/1.1 documents to a base OpenAPI JSON tree.
 *
 * @param document          the mutated OpenAPI JSON tree
 * @param overlaysApplied   number of overlay documents processed
 * @param actionsProcessed  total number of actions evaluated across all overlays
 * @param targetsMatched    total number of JSONPath target nodes updated or removed
 * @param zeroMatchWarnings warnings emitted for actions whose JSONPath matched zero nodes
 */
public record OverlayApplyResult(
        JsonNode document,
        int overlaysApplied,
        int actionsProcessed,
        int targetsMatched,
        List<String> zeroMatchWarnings) {

    public OverlayApplyResult {
        zeroMatchWarnings = zeroMatchWarnings == null ? List.of() : List.copyOf(zeroMatchWarnings);
    }
}
