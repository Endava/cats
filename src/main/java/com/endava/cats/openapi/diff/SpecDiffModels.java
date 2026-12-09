package com.endava.cats.openapi.diff;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Immutable data models representing structural OpenAPI specification diffs and breaking changes.
 */
public final class SpecDiffModels {

    private SpecDiffModels() {
    }

    public enum ChangeType {
        ADDED,
        MODIFIED,
        REMOVED,
        UNCHANGED
    }

    public record OperationKey(String method, String path) {
        public String displayName() {
            return method + " " + path;
        }
    }

    public record OperationChange(String method, String path, ChangeType changeType, List<String> changedFacets) {
        public OperationChange {
            changedFacets = changedFacets == null ? List.of() : List.copyOf(changedFacets);
        }

        public OperationKey key() {
            return new OperationKey(method, path);
        }

        public String displayName() {
            return method + " " + path;
        }
    }

    public record BreakingChange(String method, String path, String category, String description) {
    }

    /**
     * Compact JSON-serializable summary emitted under {@code specDiff} in {@code cats -j} and {@code cats analyze -j}.
     */
    public record SpecDiffSummary(
            String base,
            List<String> added,
            List<String> modified,
            List<String> removed,
            List<String> seedOnlyProducers,
            List<BreakingChange> breakingChanges,
            int changedOperations) {

        public SpecDiffSummary {
            added = added == null ? List.of() : List.copyOf(added);
            modified = modified == null ? List.of() : List.copyOf(modified);
            removed = removed == null ? List.of() : List.copyOf(removed);
            seedOnlyProducers = seedOnlyProducers == null ? List.of() : List.copyOf(seedOnlyProducers);
            breakingChanges = breakingChanges == null ? List.of() : List.copyOf(breakingChanges);
        }
    }

    public record SpecDiffResult(
            String base,
            List<OperationChange> changes,
            List<BreakingChange> breakingChanges) {

        public SpecDiffResult {
            changes = changes == null ? List.of() : List.copyOf(changes);
            breakingChanges = breakingChanges == null ? List.of() : List.copyOf(breakingChanges);
        }

        public Set<OperationKey> changedOperationKeys() {
            return changes.stream()
                    .filter(c -> c.changeType() == ChangeType.ADDED || c.changeType() == ChangeType.MODIFIED)
                    .map(OperationChange::key)
                    .collect(Collectors.toUnmodifiableSet());
        }

        public Set<String> changedPaths() {
            return changedOperationKeys().stream()
                    .map(OperationKey::path)
                    .collect(Collectors.toUnmodifiableSet());
        }

        public List<OperationChange> added() {
            return filterByType(ChangeType.ADDED);
        }

        public List<OperationChange> modified() {
            return filterByType(ChangeType.MODIFIED);
        }

        public List<OperationChange> removed() {
            return filterByType(ChangeType.REMOVED);
        }

        public boolean hasChanges() {
            return !changedOperationKeys().isEmpty();
        }

        public boolean hasBreakingChanges() {
            return !breakingChanges.isEmpty();
        }

        public SpecDiffSummary toSummary(List<String> seedOnlyProducers) {
            List<String> addedNames = added().stream().map(OperationChange::displayName).toList();
            List<String> modifiedNames = modified().stream().map(OperationChange::displayName).toList();
            List<String> removedNames = removed().stream().map(OperationChange::displayName).toList();
            return new SpecDiffSummary(
                    base,
                    addedNames,
                    modifiedNames,
                    removedNames,
                    seedOnlyProducers,
                    breakingChanges,
                    addedNames.size() + modifiedNames.size());
        }

        private List<OperationChange> filterByType(ChangeType type) {
            return changes.stream().filter(c -> c.changeType() == type).toList();
        }
    }
}
