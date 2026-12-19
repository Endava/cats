package com.endava.cats.command;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.openapi.diff.GitSpecLoader;
import com.endava.cats.openapi.diff.OpenApiSpecDiff;
import com.endava.cats.openapi.diff.SpecDiffModels.BreakingChange;
import com.endava.cats.openapi.diff.SpecDiffModels.OperationKey;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffResult;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffSummary;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.ConsoleUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Set;

/**
 * Resolves and holds the operation scope computed by {@code --changedSince}, separating changed operations
 * (full fuzzing) from unchanged upstream producers (run as {@code SEED_ONLY} diagnostic seeders).
 */
record SpecDiffScope(
        SpecDiffResult diffResult,
        Set<OperationKey> changedOperations,
        Set<String> changedPaths,
        Set<String> seedOnlyProducerPaths,
        SpecDiffSummary summary) {

    static final int MAX_PRODUCER_CLOSURE_DEPTH = 5;

    static SpecDiffScope compute(String changedSince, OpenAPI targetOpenApi) {
        OpenAPI baseOpenApi = GitSpecLoader.load(changedSince);
        return fromApis(changedSince, baseOpenApi, targetOpenApi);
    }

    static SpecDiffScope fromApis(String baseLabel, OpenAPI baseOpenApi, OpenAPI targetOpenApi) {
        SpecDiffResult diff = OpenApiSpecDiff.diff(baseLabel, baseOpenApi, targetOpenApi);
        Set<OperationKey> changedOps = diff.changedOperationKeys();
        Set<String> changedPaths = diff.changedPaths();
        List<String> seedOnlyList = changedPaths.isEmpty()
                ? List.of()
                : OperationDependencyOrder.upstreamProducerClosure(targetOpenApi, changedPaths, MAX_PRODUCER_CLOSURE_DEPTH)
                        .stream()
                        .filter(path -> hasUnchangedProducerMethod(targetOpenApi, path, changedOps))
                        .toList();
        Set<String> seedOnlySet = Set.copyOf(new LinkedHashSet<>(seedOnlyList));
        SpecDiffSummary summary = diff.toSummary(seedOnlyList);
        return new SpecDiffScope(diff, changedOps, changedPaths, seedOnlySet, summary);
    }

    private static boolean hasUnchangedProducerMethod(OpenAPI api, String path, Set<OperationKey> changedOps) {
        PathItem item = api != null && api.getPaths() != null ? api.getPaths().get(path) : null;
        if (item == null) {
            return false;
        }
        boolean unchangedPost = item.getPost() != null && !changedOps.contains(new OperationKey(HttpMethod.POST.name(), path));
        boolean unchangedGet = item.getGet() != null && !changedOps.contains(new OperationKey(HttpMethod.GET.name(), path));
        return unchangedPost || unchangedGet;
    }

    boolean isEmpty() {
        return changedOperations.isEmpty();
    }

    boolean hasBreakingChanges() {
        return diffResult.hasBreakingChanges();
    }

    boolean isPathInScope(String path) {
        return changedPaths.contains(path) || seedOnlyProducerPaths.contains(path);
    }

    boolean isSeedOnlyProducerPath(String path) {
        return seedOnlyProducerPaths.contains(path);
    }

    boolean isChangedOperation(HttpMethod method, String path) {
        return method != null && changedOperations.contains(new OperationKey(method.name(), path));
    }

    boolean isSeedOnlyOperation(HttpMethod method, String path) {
        if (method == null || isChangedOperation(method, path) || !seedOnlyProducerPaths.contains(path)) {
            return false;
        }
        return method == HttpMethod.POST || method == HttpMethod.GET;
    }

    boolean shouldIncludeOperation(HttpMethod method, String path) {
        return isChangedOperation(method, path) || isSeedOnlyOperation(method, path);
    }

    void logSummary(PrettyLogger logger) {
        String sep = ConsoleUtils.dotSeparator();
        logger.config("Spec diff vs {}{}{} added{}{} modified{}{} removed{}{} seed-only",
                AnsiUtils.bold(summary.base()), sep,
                summary.added().size(), sep,
                summary.modified().size(), sep,
                summary.removed().size(), sep,
                summary.seedOnlyProducers().size());
        if (!summary.added().isEmpty()) {
            logger.info("  {}  {}", AnsiUtils.dim("Added"), joinOperations(summary.added()));
        }
        if (!summary.modified().isEmpty()) {
            logger.info("  {}  {}", AnsiUtils.dim("Modified"), joinOperations(summary.modified()));
        }
        if (!summary.removed().isEmpty()) {
            logger.warning("  {}  {}", AnsiUtils.dim("Removed"), joinOperations(summary.removed()));
        }
        if (!summary.seedOnlyProducers().isEmpty()) {
            logger.info("  {}  {}", AnsiUtils.dim("Seed-only"), joinOperations(summary.seedOnlyProducers()));
        }
        logBreakingChanges(logger, summary.breakingChanges());
    }

    static void logBreakingChanges(PrettyLogger logger, List<BreakingChange> breakingChanges) {
        if (breakingChanges.isEmpty()) {
            return;
        }
        logger.warning("Detected {} potential breaking contract {}:",
                breakingChanges.size(), breakingChanges.size() == 1 ? "change" : "changes");
        breakingChanges.forEach(bc -> logger.warning("  {} {}  {}",
                AnsiUtils.dim("[" + bc.category() + "]"), ConsoleStyleUtils.operation("%s %s".formatted(bc.method(), bc.path())),
                bc.description()));
    }

    private static String joinOperations(List<String> operations) {
        return operations.stream().map(ConsoleStyleUtils::operation).collect(Collectors.joining(AnsiUtils.dim(", ")));
    }
}
