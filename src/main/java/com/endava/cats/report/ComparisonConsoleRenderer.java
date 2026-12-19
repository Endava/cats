package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.report.ComparisonRunSummary.ScopeOverlap;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.NotComparableReason;
import com.endava.cats.report.problem.OccurrenceDelta.State;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.ConsoleUtils;
import org.fusesource.jansi.Ansi;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Presents occurrence changes as a concise summary by default, or per-occurrence details when verbose. */
final class ComparisonConsoleRenderer {
    static final int SUMMARY_NOT_COMPARABLE_LIMIT = 10;
    private static final int FIELD_PREVIEW_LIMIT = 2;

    private ComparisonConsoleRenderer() {
    }

    static void render(PrettyLogger logger, ComparisonResult result, BaselineComparisonEngine.Reports reports) {
        render(logger, result, reports, false);
    }

    static void render(PrettyLogger logger, ComparisonResult result, BaselineComparisonEngine.Reports reports, boolean verbose) {
        new Context(logger, result, reports, verbose).render();
    }

    private record Context(PrettyLogger logger, ComparisonResult result, BaselineComparisonEngine.Reports reports, boolean verbose) {
        void render() {
            renderHeader();
            logger.noFormat("");
            logger.noFormat(formatOverview());
            renderSection("New", result.newOccurrences(), 0);
            renderSection("New variants of unchanged occurrences", result.newVariants(), 0);
            renderSection("Escalated from warning to error", result.escalatedOccurrences(), 0);
            renderSection("Fixed", result.fixedOccurrences(), 0);
            renderSection("Not comparable", result.notComparable(), verbose ? 0 : SUMMARY_NOT_COMPARABLE_LIMIT);
            if (verbose) {
                renderCountChanges();
            }
            renderVerdict();
        }

        private void renderHeader() {
            ComparisonRunSummary baselineSummary = reports == null ? ComparisonRunSummary.EMPTY : ComparisonRunSummary.from(reports.baseline());
            ComparisonRunSummary targetSummary = reports == null ? ComparisonRunSummary.EMPTY : ComparisonRunSummary.from(reports.target());
            logger.noFormat("{}  {}{}", AnsiUtils.dim("Baseline"), result.baseline(), formatRunSuffix(baselineSummary));
            logger.noFormat("{}    {}{}", AnsiUtils.dim("Target"), result.target(), formatRunSuffix(targetSummary));
            renderScopeLine(ScopeOverlap.of(baselineSummary, targetSummary));
        }

        private static String formatRunSuffix(ComparisonRunSummary summary) {
            return summary.hasMetadata()
                    ? "  " + AnsiUtils.dim("(" + summary.formatParts(ConsoleUtils.dotSeparator()) + ")")
                    : "";
        }

        private void renderScopeLine(ScopeOverlap scope) {
            if (scope.mismatch()) {
                logger.noFormat("{}     {}", AnsiUtils.dim("Scope"),
                        AnsiUtils.boldColor("⚠ " + scope.describe(ConsoleUtils.dotSeparator()), Ansi.Color.YELLOW));
            } else if (verbose && scope.hasFuzzers()) {
                logger.noFormat("{}     {}", AnsiUtils.dim("Scope"), AnsiUtils.dim(scope.describe(ConsoleUtils.dotSeparator())));
            }
        }

        private String formatOverview() {
            String sep = ConsoleUtils.dotSeparator();
            int newCount = result.newOccurrences().size();
            int fixedCount = result.fixedOccurrences().size();
            int unchangedCount = result.unchangedOccurrences().size();
            int notCompCount = result.notComparable().size();
            String newText = newCount == 0 ? AnsiUtils.dim("0 new")
                    : (result.newOccurrencesGate() ? AnsiUtils.boldRed(newCount + " new")
                    : AnsiUtils.boldColor(newCount + " new", Ansi.Color.YELLOW));
            String fixedText = fixedCount == 0 ? AnsiUtils.dim("0 fixed") : AnsiUtils.green(fixedCount + " fixed");
            String unchangedText = unchangedCount == 0 ? AnsiUtils.dim("0 unchanged") : unchangedCount + " unchanged";
            Ansi.Color notCompColor = result.notComparableGate() ? Ansi.Color.RED : Ansi.Color.YELLOW;
            String notCompText = notCompCount == 0 ? AnsiUtils.dim("0 not comparable")
                    : AnsiUtils.boldColor(notCompCount + " not comparable", notCompColor);
            Ansi.Color variantColor = result.newVariantsGate() ? Ansi.Color.RED : Ansi.Color.YELLOW;
            String optional = whenPresent(result.newVariants().size(), "new variants", variantColor)
                    + whenPresent(result.escalatedOccurrences().size(), "escalated", Ansi.Color.RED);
            return newText + optional + sep + fixedText + sep + unchangedText + sep + notCompText;
        }

        private static String whenPresent(int count, String noun, Ansi.Color color) {
            return count == 0 ? "" : ConsoleUtils.dotSeparator() + AnsiUtils.boldColor(count + " " + noun, color);
        }

        private void renderSection(String name, List<OccurrenceDelta> deltas, int groupLimit) {
            if (deltas.isEmpty()) {
                return;
            }
            if (verbose) {
                renderVerboseSection(name, deltas);
                return;
            }
            renderSummarySection(name, deltas, groupLimit);
        }

        private void renderVerboseSection(String name, List<OccurrenceDelta> deltas) {
            logger.noFormat("");
            logger.noFormat(ConsoleStyleUtils.sectionTitle(name, "(" + deltas.size() + ")"));
            deltas.forEach(this::renderOccurrence);
        }

        private void renderSummarySection(String name, List<OccurrenceDelta> deltas, int groupLimit) {
            List<DeltaGroup> groups = groupDeltas(deltas, groupLimit > 0);
            logger.noFormat("");
            logger.noFormat(ConsoleStyleUtils.sectionTitle(name, formatSectionCount(deltas.size(), groups.size())));
            int shown = groupLimit > 0 ? Math.min(groupLimit, groups.size()) : groups.size();
            groups.subList(0, shown).forEach(this::renderGroup);
            if (shown < groups.size()) {
                int omittedGroups = groups.size() - shown;
                int omittedItems = groups.subList(shown, groups.size()).stream().mapToInt(DeltaGroup::size).sum();
                logger.noFormat("  {}", AnsiUtils.dim("... and %s (%s omitted)"
                        .formatted(ConsoleUtils.pluralize(omittedGroups, "more group"), ConsoleUtils.pluralize(omittedItems, "occurrence"))));
            }
        }

        private static String formatSectionCount(int totalItems, int groupCount) {
            return groupCount < totalItems
                    ? "(%s in %s)".formatted(ConsoleUtils.pluralize(totalItems, "occurrence"), ConsoleUtils.pluralize(groupCount, "group"))
                    : "(" + totalItems + ")";
        }

        private void renderCountChanges() {
            List<OccurrenceDelta> changed = changedUnchanged();
            if (!changed.isEmpty()) {
                renderVerboseSection("Unchanged · test counts changed (%d total)".formatted(result.unchangedOccurrences().size()), changed);
            }
        }

        private List<OccurrenceDelta> changedUnchanged() {
            return result.unchangedOccurrences().stream()
                    .filter(delta -> delta.baselineTests() != delta.targetTests()).toList();
        }

        private void renderGroup(DeltaGroup group) {
            OccurrenceDelta first = group.representative();
            String level = Optional.ofNullable(first.level()).orElse("unknown").toUpperCase(Locale.ROOT);
            String badge = formatBadge(first.state(), level);
            String fieldBadge = group.fieldBadge();
            String sep = ConsoleUtils.dotSeparator();
            logger.noFormat("  {} {}{}  {}", badge, ConsoleStyleUtils.operation(first.operation()), fieldBadge, AnsiUtils.dim(first.problemId()));
            logger.noFormat("    {}", ConsoleStyleUtils.statusCodesIn(first.title()));
            String counts = "%s %s%s%s %s".formatted(
                    AnsiUtils.dim("baseline"), testCount(first.state(), group.baselineTests()), sep,
                    AnsiUtils.dim("target"), testCount(first.state(), group.targetTests()));
            logger.noFormat("    {}{}", counts, group.summaryDetail(sep));
        }

        private void renderOccurrence(OccurrenceDelta delta) {
            String level = Optional.ofNullable(delta.level()).orElse("unknown").toUpperCase(Locale.ROOT);
            String badge = formatBadge(delta.state(), level);
            String field = delta.field().isEmpty() ? "" : " " + AnsiUtils.dim("[" + delta.field() + "]");
            String sep = ConsoleUtils.dotSeparator();
            logger.noFormat("  {} {}{}  {}", badge, ConsoleStyleUtils.operation(delta.operation()), field, AnsiUtils.dim(delta.problemId()));
            logger.noFormat("    {}", ConsoleStyleUtils.statusCodesIn(delta.title()));
            logger.noFormat("    {} {}{}{} {}",
                    AnsiUtils.dim("baseline"), testCount(delta.state(), delta.baselineTests()), sep,
                    AnsiUtils.dim("target"), testCount(delta.state(), delta.targetTests()));
            if (delta.state() == State.NOT_COMPARABLE) {
                logger.noFormat("    {}", AnsiUtils.dim("Coverage: " + notComparableExplanation(delta) + "."));
            }
        }

        private static String notComparableExplanation(OccurrenceDelta delta) {
            if (delta.reasonDetail() != null && !delta.reasonDetail().isBlank()) {
                return delta.reasonDetail();
            }
            String side = delta.baselineTests() == 0 ? "baseline" : "target";
            String fuzzers = delta.fuzzers().isEmpty() ? "this occurrence's fuzzers" : String.join(", ", delta.fuzzers());
            return Optional.ofNullable(delta.reason()).map(reason -> reason.explain(side, fuzzers))
                    .orElse("the %s has no equivalent test of %s".formatted(side, fuzzers));
        }

        private static String formatBadge(State state, String level) {
            if (state == State.FIXED) {
                return AnsiUtils.green("✔ [" + level + "]");
            }
            if (state == State.NOT_COMPARABLE) {
                return AnsiUtils.dim("? [" + level + "]");
            }
            return "ERROR".equals(level)
                    ? AnsiUtils.boldRed("✖ [ERROR]")
                    : AnsiUtils.boldColor("⚠ [" + level + "]", Ansi.Color.YELLOW);
        }

        private void renderVerdict() {
            logger.noFormat("");
            logger.noFormat(verdict());
            if (result.newWarningsPass()) {
                logger.noFormat(ConsoleStyleUtils.commandHintsIn("New warnings do not fail this comparison unless --failOnNewWarnings is enabled.", AnsiUtils::dim));
            }
            if (result.newVariantsPass()) {
                logger.noFormat(ConsoleStyleUtils.commandHintsIn("New variants do not fail this comparison unless --failOnNewVariants is enabled.", AnsiUtils::dim));
            }
            if (result.notComparablePass()) {
                logger.noFormat(ConsoleStyleUtils.commandHintsIn("Unassessed target occurrences do not fail this comparison unless --failOnNotComparable is enabled.", AnsiUtils::dim));
            }
            renderNotComparableNote();
            renderTargetFindings();
            if (!verbose && hasOmittedDetails()) {
                logger.noFormat(ConsoleStyleUtils.commandHintsIn("Use cats compare -v for full per-occurrence details.", AnsiUtils::dim));
            }
        }

        private void renderTargetFindings() {
            if (reports != null && reports.target() != null) {
                long targetErrors = reports.target().getErrors();
                long targetWarnings = reports.target().getWarnings();
                String errText = targetErrors > 0 ? AnsiUtils.boldRed(ConsoleUtils.pluralize(targetErrors, "error")) : AnsiUtils.dim("0 errors");
                String warnText = targetWarnings > 0 ? AnsiUtils.boldColor(ConsoleUtils.pluralize(targetWarnings, "warning"), Ansi.Color.YELLOW) : AnsiUtils.dim("0 warnings");
                logger.noFormat("{}  {}{}{}", AnsiUtils.dim("Target findings"), errText, ConsoleUtils.dotSeparator(), warnText);
            }
        }

        private boolean hasOmittedDetails() {
            if (!result.notComparable().isEmpty() || !changedUnchanged().isEmpty()) {
                return true;
            }
            return Stream.of(result.newOccurrences(), result.newVariants(), result.escalatedOccurrences(), result.fixedOccurrences())
                    .anyMatch(section -> groupDeltas(section, false).size() < section.size());
        }

        // Occurrences that could not be assessed must never read as a clean pass.
        private String verdict() {
            if (result.regression()) {
                return AnsiUtils.boldRed(result.hasConfirmedRegressions()
                        ? "✖ New regressions detected."
                        : "✖ Unassessed target occurrences failed the comparison (--failOnNotComparable).");
            }
            int notComparable = result.notComparable().size();
            return notComparable == 0 ? AnsiUtils.boldGreen("✔ No new regressions detected.")
                    : AnsiUtils.boldColor("⚠ No new regressions among comparable occurrences; %s could not be assessed."
                    .formatted(ConsoleUtils.pluralize(notComparable, "occurrence")), Ansi.Color.YELLOW);
        }

        private void renderNotComparableNote() {
            Map<NotComparableReason, Long> reasons = result.notComparableByReason();
            if (!reasons.isEmpty()) {
                logger.noFormat(AnsiUtils.dim("Why not comparable: " + reasons.entrySet().stream()
                        .map(entry -> ConsoleUtils.formatNumber(entry.getValue()) + " " + entry.getKey().label())
                        .collect(Collectors.joining(ConsoleUtils.dotSeparator())) + "."));
            }
            boolean needsSameRequest = reasons.containsKey(NotComparableReason.DIFFERENT_REQUEST);
            boolean hasUnstable = reasons.containsKey(NotComparableReason.UNSTABLE_SCENARIO);
            if (needsSameRequest) {
                logger.noFormat(ConsoleStyleUtils.commandHintsIn("Fixes and new transport failures need the same request in both runs; the same --seed for both runs makes that likelier.", AnsiUtils::dim));
            }
            if (hasUnstable) {
                logger.noFormat(ConsoleStyleUtils.commandHintsIn("Unstable scenarios returned different HTTP status codes in the baseline, so CATS requires matching requests; using the same --seed for both runs makes that likelier.", AnsiUtils::dim));
            }
            if (needsSameRequest || hasUnstable) {
                renderDifferentSeedNote();
            }
            if (!result.notComparable().isEmpty()) {
                renderFilteringNote();
            }
        }

        private void renderDifferentSeedNote() {
            if (reports != null && reports.hasDifferentSeeds()) {
                logger.noFormat(ConsoleStyleUtils.commandHintsIn("Runs used different random seeds (baseline: %d, target: %d); re-run with the same --seed to compare identical requests."
                        .formatted(reports.baseline().getRandomSeed(), reports.target().getRandomSeed()), AnsiUtils::dim));
            }
        }

        private void renderFilteringNote() {
            if (reports != null && reports.baseline() != null && reports.target() != null
                    && (reports.baseline().getSkippedFromReporting() > 0 || reports.target().getSkippedFromReporting() > 0)) {
                logger.noFormat(AnsiUtils.dim("Reporting filters omitted results: baseline %d, target %d. Coverage uses saved tests."
                        .formatted(reports.baseline().getSkippedFromReporting(), reports.target().getSkippedFromReporting())));
            }
        }

        private static List<DeltaGroup> groupDeltas(List<OccurrenceDelta> deltas, boolean includeReasonAndRank) {
            Map<GroupKey, List<OccurrenceDelta>> grouped = deltas.stream()
                    .collect(Collectors.groupingBy(
                            delta -> GroupKey.of(delta, includeReasonAndRank),
                            LinkedHashMap::new,
                            Collectors.toList()));
            List<DeltaGroup> result = grouped.values().stream().map(DeltaGroup::new).toList();
            if (!includeReasonAndRank) {
                return result;
            }
            return result.stream()
                    .sorted(Comparator.comparing((DeltaGroup g) -> g.representative().isError()).reversed()
                            .thenComparing(Comparator.comparingInt(DeltaGroup::maxTests).reversed()))
                    .toList();
        }

        private static String testCount(State state, int tests) {
            return state == State.NOT_COMPARABLE && tests == 0 ? "not observed" : ConsoleUtils.pluralize(tests, "test");
        }
    }

    private record GroupKey(String operation, String problemId, String level, String title,
                            NotComparableReason reason, List<String> fuzzers, boolean missingBaseline) {
        static GroupKey of(OccurrenceDelta delta, boolean includeReason) {
            return new GroupKey(delta.operation(), delta.problemId(), delta.level(), delta.title(),
                    includeReason ? delta.reason() : null,
                    includeReason ? delta.fuzzers() : List.of(),
                    includeReason && delta.baselineTests() == 0);
        }
    }

    private record DeltaGroup(List<OccurrenceDelta> items) {
        OccurrenceDelta representative() {
            return items.getFirst();
        }

        int size() {
            return items.size();
        }

        int baselineTests() {
            return items.stream().mapToInt(OccurrenceDelta::baselineTests).sum();
        }

        int targetTests() {
            return items.stream().mapToInt(OccurrenceDelta::targetTests).sum();
        }

        int maxTests() {
            return Math.max(baselineTests(), targetTests());
        }

        List<String> distinctFields() {
            return items.stream().map(OccurrenceDelta::field).filter(Predicate.not(String::isEmpty)).distinct().toList();
        }

        String fieldBadge() {
            List<String> fields = distinctFields();
            if (fields.size() > 1) {
                return " " + AnsiUtils.dim("[" + ConsoleUtils.pluralize(fields.size(), "field") + "]");
            }
            if (fields.size() == 1) {
                return " " + AnsiUtils.dim("[" + fields.getFirst() + "]");
            }
            return items.size() > 1 ? " " + AnsiUtils.dim("[" + ConsoleUtils.pluralize(items.size(), "occurrence") + "]") : "";
        }

        String summaryDetail(String sep) {
            OccurrenceDelta first = representative();
            if (first.state() == State.NOT_COMPARABLE) {
                return sep + AnsiUtils.dim(compactReason(first));
            }
            List<String> fields = distinctFields();
            if (fields.size() <= 1) {
                return "";
            }
            String preview = fields.stream().limit(FIELD_PREVIEW_LIMIT).collect(Collectors.joining(", "));
            String tail = fields.size() > FIELD_PREVIEW_LIMIT ? ", +%d more".formatted(fields.size() - FIELD_PREVIEW_LIMIT) : "";
            return "  " + AnsiUtils.dim("(" + preview + tail + ")");
        }

        private static String compactReason(OccurrenceDelta delta) {
            String reason = Optional.ofNullable(delta.reason()).map(NotComparableReason::label).orElse("no equivalent test");
            return delta.fuzzers().isEmpty() ? reason : "%s (%s)".formatted(reason, String.join(", ", delta.fuzzers()));
        }
    }
}
