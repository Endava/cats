package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.report.ComparisonRunSummary.ScopeOverlap;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.NotComparableReason;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Renders a concise GitHub-Flavored Markdown (GFM) summary of a {@link ComparisonResult} suitable for
 * {@code $GITHUB_STEP_SUMMARY} or PR comments, strictly bounded to {@value #MAX_BYTES} UTF-8 bytes.
 */
public final class ComparisonMarkdownRenderer {
    static final int MAX_BYTES = 60 * 1024;
    private static final int TOP_NEW_PROBLEMS_LIMIT = 10;
    private static final String TRUNCATION_NOTICE = "\n\n_Output truncated to fit the 60 KB PR comment limit._\n";

    private ComparisonMarkdownRenderer() {
    }

    public static String render(ComparisonResult result) {
        return render(result, null);
    }

    public static String render(ComparisonResult result, BaselineComparisonEngine.Reports reports) {
        StringBuilder md = new StringBuilder();
        appendHeader(md, result, reports);
        appendSummaryTable(md, result);
        appendProblemTable(md, "Top New Problems", "new problem", result.newOccurrences());
        if (result.newVariantsGate()) {
            appendProblemTable(md, "New Variants", "new variant", result.newVariants());
        }
        appendProblemTable(md, "Escalated To Error", "escalated", result.escalatedOccurrences());
        if (result.notComparableGate()) {
            List<OccurrenceDelta> gatingNotComparable = result.notComparable().stream()
                    .filter(result.policy()::gatesNotComparable)
                    .toList();
            appendProblemTable(md, "Not Comparable (Target)", "not comparable target", gatingNotComparable);
        }
        appendFooter(md, result, reports);
        return enforceByteCap(md.toString());
    }

    private static void appendHeader(StringBuilder md, ComparisonResult result, BaselineComparisonEngine.Reports reports) {
        String verdict = verdict(result);
        ComparisonRunSummary baselineSummary = reports == null ? ComparisonRunSummary.EMPTY : ComparisonRunSummary.from(reports.baseline());
        ComparisonRunSummary targetSummary = reports == null ? ComparisonRunSummary.EMPTY : ComparisonRunSummary.from(reports.target());
        ScopeOverlap scope = ScopeOverlap.of(baselineSummary, targetSummary);
        md.append("## CATS Regression Comparison\n\n")
                .append("Status: ").append(verdict).append("\n\n")
                .append("- **Baseline:** `").append(escapeCode(result.baseline())).append("`").append(runMeta(baselineSummary)).append("\n")
                .append("- **Target:** `").append(escapeCode(result.target())).append("`").append(runMeta(targetSummary)).append("\n");
        if (scope.mismatch()) {
            md.append("- **Scope:** ").append(scope.describe(" · ")).append("\n");
        }
        md.append("\n");
    }

    private static String runMeta(ComparisonRunSummary summary) {
        return summary.hasMetadata() ? " (" + summary.formatParts(" · ") + ")" : "";
    }

    // Occurrences that could not be assessed must never read as a clean pass.
    private static String verdict(ComparisonResult result) {
        if (result.regression()) {
            return result.hasConfirmedRegressions()
                    ? "**FAILED** — New regressions detected"
                    : "**FAILED** — Unassessed target occurrences failed the comparison (`--failOnNotComparable`)";
        }
        int notComparable = result.notComparable().size();
        return notComparable == 0 ? "**PASSED** — No new regressions detected"
                : "**PASSED WITH GAPS** — No new regressions among comparable occurrences; %d could not be assessed".formatted(notComparable);
    }

    private static void appendSummaryTable(StringBuilder md, ComparisonResult result) {
        long newErrors = result.newOccurrences().stream().filter(OccurrenceDelta::isError).count();
        long newWarnings = result.newOccurrences().size() - newErrors;
        md.append("| Category | Count |\n")
                .append("| --- | ---: |\n")
                .append("| New Errors | ").append(newErrors).append(" |\n")
                .append("| New Warnings | ").append(newWarnings).append(" |\n")
                .append("| New Variants | ").append(result.newVariants().size()).append(" |\n")
                .append("| Escalated To Error | ").append(result.escalatedOccurrences().size()).append(" |\n")
                .append("| Fixed | ").append(result.fixedOccurrences().size()).append(" |\n")
                .append("| Unchanged | ").append(result.unchangedOccurrences().size()).append(" |\n")
                .append("| Not Comparable | ").append(result.notComparable().size()).append(" |\n");
    }

    private static void appendProblemTable(StringBuilder md, String heading, String noun, List<OccurrenceDelta> deltas) {
        if (deltas.isEmpty()) {
            return;
        }
        List<OccurrenceDelta> ranked = deltas.stream()
                .sorted(Comparator.comparing(OccurrenceDelta::isError).reversed()
                        .thenComparing(Comparator.comparingInt(OccurrenceDelta::targetTests).reversed())
                        .thenComparing(OccurrenceDelta::problemId))
                .limit(TOP_NEW_PROBLEMS_LIMIT)
                .toList();
        md.append("\n### ").append(heading).append("\n\n")
                .append("| Problem ID | Level | Operation | Title | Tests |\n")
                .append("| --- | --- | --- | --- | ---: |\n");
        ranked.forEach(delta -> appendRow(md, delta));
        if (deltas.size() > TOP_NEW_PROBLEMS_LIMIT) {
            md.append("\n_Showing top ").append(TOP_NEW_PROBLEMS_LIMIT)
                    .append(" of ").append(deltas.size()).append(" ").append(noun).append(" occurrences._\n");
        }
    }

    private static void appendRow(StringBuilder md, OccurrenceDelta delta) {
        String level = Optional.ofNullable(delta.level()).orElse("unknown").toUpperCase(Locale.ROOT);
        String operation = delta.field().isEmpty() ? delta.operation() : delta.operation() + " [" + delta.field() + "]";
        md.append("| `").append(escapeCell(delta.problemId())).append("` | ")
                .append(escapeCell(level)).append(" | `")
                .append(escapeCell(operation)).append("` | ")
                .append(escapeCell(delta.title())).append(" | ")
                .append(delta.targetTests()).append(" |\n");
    }

    private static void appendFooter(StringBuilder md, ComparisonResult result, BaselineComparisonEngine.Reports reports) {
        if (!result.notComparable().isEmpty()) {
            md.append("\n> ").append(result.notComparable().size())
                    .append(" occurrence(s) could not be assessed: ").append(reasons(result)).append(".\n");
        }
        var reasonMap = result.notComparableByReason();
        boolean needsSameRequest = reasonMap.containsKey(NotComparableReason.DIFFERENT_REQUEST);
        boolean hasUnstable = reasonMap.containsKey(NotComparableReason.UNSTABLE_SCENARIO);
        if (needsSameRequest) {
            md.append("\n> Fixes and new transport failures need the same request in both runs; the same `--seed` for both runs makes that likelier.\n");
        }
        if (hasUnstable) {
            md.append("\n> Unstable scenarios returned different HTTP status codes in the baseline, so CATS requires matching requests; using the same `--seed` for both runs makes that likelier.\n");
        }
        if ((needsSameRequest || hasUnstable) && reports != null && reports.hasDifferentSeeds()) {
            md.append("\n> Runs used different random seeds (baseline: `").append(reports.baseline().getRandomSeed())
                    .append("`, target: `").append(reports.target().getRandomSeed())
                    .append("`); re-run with the same `--seed` to compare identical requests.\n");
        }
        if (result.newWarningsPass()) {
            md.append("\n> New warnings do not fail this comparison unless `--failOnNewWarnings` is enabled.\n");
        }
        if (result.newVariantsPass()) {
            md.append("\n> ").append(result.newVariants().size())
                    .append(" new variant(s) of unchanged occurrences do not fail this comparison unless `--failOnNewVariants` is enabled.\n");
        }
        if (result.notComparablePass()) {
            md.append("\n> Unassessed target occurrences do not fail this comparison unless `--failOnNotComparable` is enabled.\n");
        }
        if (reports != null && reports.target() != null) {
            md.append("\n_Target run totals: ")
                    .append(reports.target().getErrors()).append(" error(s), ")
                    .append(reports.target().getWarnings()).append(" warning(s)._\n");
        }
    }

    private static String reasons(ComparisonResult result) {
        return result.notComparableByReason().entrySet().stream()
                .map(entry -> entry.getValue() + " " + entry.getKey().label()).collect(Collectors.joining(", "));
    }

    static String enforceByteCap(String markdown) {
        byte[] bytes = markdown.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_BYTES) {
            return markdown;
        }
        byte[] noticeBytes = TRUNCATION_NOTICE.getBytes(StandardCharsets.UTF_8);
        int limit = MAX_BYTES - noticeBytes.length;
        int cut = limit;
        while (cut > 0 && (bytes[cut] & 0xC0) == 0x80) {
            cut--;
        }
        return new String(bytes, 0, cut, StandardCharsets.UTF_8) + TRUNCATION_NOTICE;
    }

    private static String escapeCell(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ").trim();
    }

    private static String escapeCode(String value) {
        return value == null ? "" : value.replace("`", "'");
    }
}
