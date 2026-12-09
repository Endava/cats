package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.State;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleUtils;
import org.fusesource.jansi.Ansi;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Presents occurrence changes without confusing missing coverage with a verified fix or a clean target run. */
final class ComparisonConsoleRenderer {
    private ComparisonConsoleRenderer() {
    }

    static void render(PrettyLogger logger, ComparisonResult result, BaselineComparisonEngine.Reports reports) {
        new Context(logger, result, reports).render();
    }

    private record Context(PrettyLogger logger, ComparisonResult result, BaselineComparisonEngine.Reports reports) {
        void render() {
            logger.noFormat("{}  {}", AnsiUtils.dim("Baseline"), result.baseline());
            logger.noFormat("{}    {}", AnsiUtils.dim("Target"), result.target());
            logger.noFormat("");
            logger.noFormat(formatOverview());
            renderSection("New", result.newOccurrences());
            renderSection("Fixed", result.fixedOccurrences());
            renderSection("Not comparable", result.notComparable());
            renderCountChanges();
            renderVerdict();
        }

        private String formatOverview() {
            String sep = ConsoleUtils.dotSeparator();
            int newCount = result.newOccurrences().size();
            int fixedCount = result.fixedOccurrences().size();
            int unchangedCount = result.unchangedOccurrences().size();
            int notCompCount = result.notComparable().size();
            String newText = newCount == 0 ? AnsiUtils.dim("0 new")
                    : (result.regression() ? AnsiUtils.boldRed(newCount + " new")
                    : AnsiUtils.boldColor(newCount + " new", Ansi.Color.YELLOW));
            String fixedText = fixedCount == 0 ? AnsiUtils.dim("0 fixed") : AnsiUtils.green(fixedCount + " fixed");
            String unchangedText = unchangedCount == 0 ? AnsiUtils.dim("0 unchanged") : unchangedCount + " unchanged";
            String notCompText = notCompCount == 0 ? AnsiUtils.dim("0 not comparable")
                    : AnsiUtils.boldColor(notCompCount + " not comparable", Ansi.Color.YELLOW);
            return newText + sep + fixedText + sep + unchangedText + sep + notCompText;
        }

        private void renderSection(String name, List<OccurrenceDelta> deltas) {
            if (deltas.isEmpty()) {
                return;
            }
            logger.noFormat("");
            logger.noFormat("{} {}", AnsiUtils.bold(name), AnsiUtils.dim("(" + deltas.size() + ")"));
            deltas.forEach(this::renderOccurrence);
        }

        private void renderCountChanges() {
            List<OccurrenceDelta> changed = result.unchangedOccurrences().stream()
                    .filter(delta -> delta.baselineTests() != delta.targetTests()).toList();
            if (!changed.isEmpty()) {
                renderSection("Unchanged · test counts changed (%d total)".formatted(result.unchangedOccurrences().size()), changed);
            }
        }

        private void renderOccurrence(OccurrenceDelta delta) {
            String level = Optional.ofNullable(delta.level()).orElse("unknown").toUpperCase(Locale.ROOT);
            String badge = formatBadge(delta, level);
            String field = delta.field().isEmpty() ? "" : " " + AnsiUtils.dim("[" + delta.field() + "]");
            String sep = ConsoleUtils.dotSeparator();
            logger.noFormat("  {} {}{}  {}", badge, AnsiUtils.bold(delta.operation()), field, AnsiUtils.dim(delta.problemId()));
            logger.noFormat("    {}", delta.title());
            logger.noFormat("    {} {}{}{} {}",
                    AnsiUtils.dim("baseline"), testCount(delta, true), sep,
                    AnsiUtils.dim("target"), testCount(delta, false));
            if (delta.state() == State.NOT_COMPARABLE) {
                String side = delta.baselineTests() == 0 ? "baseline" : "target";
                List<String> fuzzers = fuzzers(delta);
                String fuzzerText = fuzzers.isEmpty() ? "this occurrence's fuzzers" : String.join(", ", fuzzers);
                logger.noFormat("    {}", AnsiUtils.dim("Coverage: no saved " + side + " results for " + fuzzerText + "."));
            }
        }

        private static String formatBadge(OccurrenceDelta delta, String level) {
            if (delta.state() == State.FIXED) {
                return AnsiUtils.green("✔ [" + level + "]");
            }
            if (delta.state() == State.NOT_COMPARABLE) {
                return AnsiUtils.dim("? [" + level + "]");
            }
            return "ERROR".equals(level)
                    ? AnsiUtils.boldRed("✖ [ERROR]")
                    : AnsiUtils.boldColor("⚠ [" + level + "]", Ansi.Color.YELLOW);
        }

        private List<String> fuzzers(OccurrenceDelta delta) {
            if (reports == null) {
                return List.of();
            }
            CatsTestReport source = delta.baselineTests() == 0 ? reports.target() : reports.baseline();
            return source.getProblems().stream().filter(problem -> problem.id().equals(delta.problemId()))
                    .flatMap(problem -> problem.occurrences().stream()).filter(occurrence -> occurrence.operation().equals(delta.operation()))
                    .flatMap(occurrence -> occurrence.fuzzers().stream()).distinct().toList();
        }

        private void renderVerdict() {
            logger.noFormat("");
            logger.noFormat(result.regression()
                    ? AnsiUtils.boldRed("✖ New regressions detected.")
                    : AnsiUtils.boldGreen("✔ No new regressions detected."));
            if (!result.regression() && !result.newOccurrences().isEmpty()) {
                logger.noFormat(AnsiUtils.dim("New warnings do not fail this comparison unless --failOnNewWarnings is enabled."));
            }
            if (!result.notComparable().isEmpty()) {
                logger.noFormat(AnsiUtils.dim(count(result.notComparable().size(), "occurrence") + " could not be assessed."));
                renderFilteringNote();
            }
            if (reports != null) {
                long targetErrors = reports.target().getErrors();
                long targetWarnings = reports.target().getWarnings();
                String errText = targetErrors > 0 ? AnsiUtils.boldRed(count(targetErrors, "error")) : AnsiUtils.dim("0 errors");
                String warnText = targetWarnings > 0 ? AnsiUtils.boldColor(count(targetWarnings, "warning"), Ansi.Color.YELLOW) : AnsiUtils.dim("0 warnings");
                logger.noFormat("{}  {}{}{}", AnsiUtils.dim("Target findings"), errText, ConsoleUtils.dotSeparator(), warnText);
            }
        }

        private void renderFilteringNote() {
            if (reports != null && (reports.baseline().getSkippedFromReporting() > 0 || reports.target().getSkippedFromReporting() > 0)) {
                logger.noFormat(AnsiUtils.dim("Reporting filters omitted results: baseline %d, target %d. Coverage uses saved tests."
                        .formatted(reports.baseline().getSkippedFromReporting(), reports.target().getSkippedFromReporting())));
            }
        }

        private static String testCount(OccurrenceDelta delta, boolean baseline) {
            int tests = baseline ? delta.baselineTests() : delta.targetTests();
            return delta.state() == State.NOT_COMPARABLE && tests == 0 ? "not observed" : count(tests, "test");
        }

        private static String count(long value, String noun) {
            return "%s %s%s".formatted(ConsoleUtils.formatNumber(value), noun, value == 1 ? "" : "s");
        }
    }
}
