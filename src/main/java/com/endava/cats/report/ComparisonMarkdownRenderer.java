package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.report.problem.OccurrenceDelta;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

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
        appendHeader(md, result);
        appendSummaryTable(md, result);
        appendTopNewProblems(md, result.newOccurrences());
        appendFooter(md, result, reports);
        return enforceByteCap(md.toString());
    }

    private static void appendHeader(StringBuilder md, ComparisonResult result) {
        String verdict = result.regression()
                ? "**FAILED** — New regressions detected"
                : "**PASSED** — No new regressions detected";
        md.append("## CATS Regression Comparison\n\n")
                .append("Status: ").append(verdict).append("\n\n")
                .append("- **Baseline:** `").append(escapeCode(result.baseline())).append("`\n")
                .append("- **Target:** `").append(escapeCode(result.target())).append("`\n\n");
    }

    private static void appendSummaryTable(StringBuilder md, ComparisonResult result) {
        long newErrors = result.newOccurrences().stream().filter(OccurrenceDelta::isError).count();
        long newWarnings = result.newOccurrences().size() - newErrors;
        md.append("| Category | Count |\n")
                .append("| --- | ---: |\n")
                .append("| New Errors | ").append(newErrors).append(" |\n")
                .append("| New Warnings | ").append(newWarnings).append(" |\n")
                .append("| Fixed | ").append(result.fixedOccurrences().size()).append(" |\n")
                .append("| Unchanged | ").append(result.unchangedOccurrences().size()).append(" |\n")
                .append("| Not Comparable | ").append(result.notComparable().size()).append(" |\n");
    }

    private static void appendTopNewProblems(StringBuilder md, List<OccurrenceDelta> newOccurrences) {
        if (newOccurrences.isEmpty()) {
            return;
        }
        List<OccurrenceDelta> ranked = newOccurrences.stream()
                .sorted(Comparator.comparing(OccurrenceDelta::isError).reversed()
                        .thenComparing(Comparator.comparingInt(OccurrenceDelta::targetTests).reversed())
                        .thenComparing(OccurrenceDelta::problemId))
                .limit(TOP_NEW_PROBLEMS_LIMIT)
                .toList();
        md.append("\n### Top New Problems\n\n")
                .append("| Problem ID | Level | Operation | Reason | Tests |\n")
                .append("| --- | --- | --- | --- | ---: |\n");
        for (OccurrenceDelta delta : ranked) {
            String level = Optional.ofNullable(delta.level()).orElse("unknown").toUpperCase(Locale.ROOT);
            String operation = delta.field().isEmpty()
                    ? delta.operation()
                    : delta.operation() + " [" + delta.field() + "]";
            md.append("| `").append(escapeCell(delta.problemId())).append("` | ")
                    .append(escapeCell(level)).append(" | `")
                    .append(escapeCell(operation)).append("` | ")
                    .append(escapeCell(delta.title())).append(" | ")
                    .append(delta.targetTests()).append(" |\n");
        }
        if (newOccurrences.size() > TOP_NEW_PROBLEMS_LIMIT) {
            md.append("\n_Showing top ").append(TOP_NEW_PROBLEMS_LIMIT)
                    .append(" of ").append(newOccurrences.size()).append(" new problem occurrences._\n");
        }
    }

    private static void appendFooter(StringBuilder md, ComparisonResult result, BaselineComparisonEngine.Reports reports) {
        if (!result.notComparable().isEmpty()) {
            md.append("\n> ").append(result.notComparable().size())
                    .append(" occurrence(s) could not be assessed because their fuzzers were absent from one side's saved results.\n");
        }
        if (reports != null && reports.target() != null) {
            md.append("\n_Target run totals: ")
                    .append(reports.target().getErrors()).append(" error(s), ")
                    .append(reports.target().getWarnings()).append(" warning(s)._\n");
        }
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
