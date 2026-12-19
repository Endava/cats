package com.endava.cats.command.triage;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.ConsoleUtils;
import com.google.common.base.Splitter;
import org.apache.commons.lang3.StringUtils;
import org.fusesource.jansi.Ansi;

import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;

/** Human-readable triage output; full reproducer data remains available independently of console verbosity. */
public final class TriageConsoleRenderer {
    private static final String RAIL_INDENT = "    ";
    private static final int MIN_VALUE_WIDTH = 30;

    private TriageConsoleRenderer() {
    }

    public static void render(PrettyLogger logger, TriageReport report, boolean showReproducers) {
        new Context(logger, report, showReproducers).render();
    }

    private record Context(PrettyLogger logger, TriageReport report, boolean showReproducers) {
        void render() {
            renderSummary();
            List<TriageProblem> problems = report.problems();
            IntStream.range(0, problems.size()).forEach(index -> renderProblem(index + 1, problems.get(index)));
            renderCorrelations();
            if (!showReproducers && !problems.isEmpty()) {
                logger.noFormat(ConsoleStyleUtils.commandHintsIn("Reproducers: add --showReproducers or --exportReproducers <file>.", AnsiUtils::dim));
            }
        }

        private void renderSummary() {
            String sep = ConsoleUtils.dotSeparator();
            logger.noFormat(ConsoleStyleUtils.commandTitle("CATS Triage", report.reportFolder()));
            String errText = report.totalErrors() > 0
                    ? AnsiUtils.boldRed(count(report.totalErrors(), "error")) : AnsiUtils.dim("0 errors");
            String warnText = report.totalWarnings() > 0
                    ? AnsiUtils.boldColor(count(report.totalWarnings(), "warning"), Ansi.Color.YELLOW) : AnsiUtils.dim("0 warnings");
            logger.noFormat("%s%s%s%s%s%s%s %s".formatted(
                    ConsoleStyleUtils.count(report.totalTestsScanned(), "test"), sep,
                    errText, sep, warnText, sep,
                    AnsiUtils.bold(count(report.totalProblems(), "problem")),
                    AnsiUtils.dim("(%s · %s%% reduction)".formatted(
                            count(report.totalOccurrences(), "occurrence"), report.groupingReductionPercent()))));
            logger.noFormat(ConsoleUtils.hairline(Math.min(ConsoleUtils.getTerminalWidth(), 80)));
        }

        private void renderProblem(int rank, TriageProblem problem) {
            logger.noFormat("%s %s  %s".formatted(
                    rankBadge(rank, problem), AnsiUtils.bold(ConsoleStyleUtils.statusCodesIn(problem.title())), AnsiUtils.dim(problem.problemId())));
            logger.noFormat(rail(AnsiUtils.dim(
                    String.join(" · ", problem.reasons()) + " · " + count(problem.testCount(), "test")
                            + " · " + count(problem.occurrences().size(), "operation"))));
            problem.occurrences().forEach(this::renderOccurrence);
            logger.noFormat("");
        }

        private void renderOccurrence(TriageOccurrence occurrence) {
            logger.noFormat(rail("%s %s %s %s%s".formatted(
                    categoryBadge(occurrence), ConsoleStyleUtils.operation(occurrence.operation()),
                    AnsiUtils.dim("→"), statuses(occurrence.statusCodes()),
                    " " + AnsiUtils.dim("(" + count(occurrence.testCount(), "test") + ")") + verificationBadge(occurrence))));
            renderField("Observed", occurrence.diagnosis());
            if (StringUtils.isNotBlank(occurrence.attribution())) {
                renderField("Attribution", TriageOccurrence.SAME_AS_BASELINE.equals(occurrence.attribution())
                        ? "Also observed on an unmodified request; see next check." : occurrence.attribution());
            }
            renderSample(occurrence);
            renderField("Next check", ConsoleStyleUtils.commandHintsIn(ConsoleStyleUtils.routesIn(occurrence.remediation())));
            renderDetails(occurrence);
        }

        private void renderDetails(TriageOccurrence occurrence) {
            if (!occurrence.fields().isEmpty()) {
                renderField("Fields", abbreviated(occurrence.fields()));
            }
            renderField("Fuzzers", abbreviated(occurrence.fuzzers()));
            if (occurrence.messages().size() > 1) {
                renderField("Messages", abbreviated(occurrence.messages()));
            }
            renderField("Sample Tests", String.join(", ", occurrence.sampleTestIds()));
            if (showReproducers) {
                logger.noFormat(rail("  %s  %s".formatted(AnsiUtils.dim("%-12s".formatted("Reproducer")), occurrence.curlReproducer())));
            }
            if (StringUtils.isNotBlank(occurrence.verificationNote())) {
                renderField("Verification", occurrence.verificationNote());
            }
        }

        private void renderSample(TriageOccurrence occurrence) {
            TriageSample sample = occurrence.sample();
            if (sample == null) {
                return;
            }
            String expected = sample.expectedResponseCodes().isEmpty() ? "not recorded" : String.join(" | ", sample.expectedResponseCodes());
            renderField("Sample", "%s — expected %s; received %s".formatted(sample.testId(), expected, status(sample.statusCode())));
            if (sample.confidence() != null) {
                renderField("Confidence", sample.confidence() + " (recorded by the detector)");
            } else if ("SECURITY_REVIEW".equals(occurrence.category())) {
                renderField("Confidence", "not recorded; no confirmation inferred");
            }
            renderField("Evidence", sample.evidence());
        }

        private void renderField(String label, String value) {
            String labelColumn = "  %s  ".formatted(AnsiUtils.dim("%-12s".formatted(label)));
            String continuation = " ".repeat(ConsoleUtils.visibleLength(labelColumn));
            int width = Math.max(ConsoleUtils.getTerminalWidth() - RAIL_INDENT.length() - 2 - continuation.length() - 1, MIN_VALUE_WIDTH);
            List<String> lines = ConsoleStyleUtils.wrap(value, width);
            if (lines.isEmpty()) {
                logger.noFormat(rail(labelColumn.stripTrailing()));
                return;
            }
            ConsoleStyleUtils.hangingIndent(lines, labelColumn, continuation, UnaryOperator.identity())
                    .forEach(line -> logger.noFormat(rail(line)));
        }

        private static String rail(String content) {
            return RAIL_INDENT + AnsiUtils.dim("│") + " " + content;
        }

        private static String abbreviated(List<String> values) {
            String visible = String.join(", ", values.stream().limit(4).map(value -> StringUtils.abbreviate(value, 90)).toList());
            return values.size() > 4 ? visible + " (+%d more; see JSON)".formatted(values.size() - 4) : visible;
        }

        private static String statuses(List<Integer> codes) {
            return String.join(", ", codes.stream().map(Context::status).toList());
        }

        private static String status(int code) {
            String styled = ConsoleStyleUtils.statusCode(code);
            return code >= 100 && code < 600 ? "HTTP " + styled : "CATS code " + styled;
        }

        private static String rankBadge(int rank, TriageProblem problem) {
            Ansi.Color color = "error".equals(problem.level()) ? Ansi.Color.RED : Ansi.Color.YELLOW;
            return AnsiUtils.badge("%2d".formatted(rank), color);
        }

        private static String categoryBadge(TriageOccurrence occurrence) {
            String badge = "[" + occurrence.category() + "]";
            return switch (occurrence.severityRank()) {
                case 0 -> AnsiUtils.red(badge);
                case 1 -> AnsiUtils.yellow(badge);
                default -> AnsiUtils.dim(badge);
            };
        }

        private static String verificationBadge(TriageOccurrence occurrence) {
            if (occurrence.verificationStatus() == null) {
                return "";
            }
            String text = " [%s → HTTP %s]".formatted(occurrence.verificationStatus().replace('_', ' '),
                    occurrence.verifiedStatusCode() == null ? "n/a" : occurrence.verifiedStatusCode());
            return switch (occurrence.verificationStatus()) {
                case "FIXED" -> AnsiUtils.green(text);
                case "STILL_FAILING" -> AnsiUtils.red(text);
                default -> AnsiUtils.yellow(text);
            };
        }

        private void renderCorrelations() {
            if (report.synthesizedCorrelations().isEmpty()) {
                return;
            }
            logger.noFormat(ConsoleStyleUtils.sectionTitle("Synthesized --correlations rules") + " "
                    + ConsoleStyleUtils.commandHintsIn("(pass --exportCorrelations <file>)", AnsiUtils::dim));
            Splitter.on('\n').split(report.synthesizedCorrelationsYaml()).forEach(line -> logger.noFormat("  " + line));
            logger.noFormat("");
        }

        private static String count(int value, String noun) {
            return "%s %s%s".formatted(ConsoleUtils.formatNumber(value), noun, value == 1 ? "" : "s");
        }
    }
}
