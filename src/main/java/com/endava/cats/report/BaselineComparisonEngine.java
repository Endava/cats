package com.endava.cats.report;

import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.report.ComparisonEvidence.Gap;
import com.endava.cats.report.ComparisonEvidence.Proof;
import com.endava.cats.report.problem.OccurrenceDelta;
import com.endava.cats.report.problem.OccurrenceDelta.MatchedBy;
import com.endava.cats.report.problem.OccurrenceDelta.State;
import com.endava.cats.report.problem.OccurrenceKey;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Compares persisted problem occurrences. Test-count changes never create regressions. */
public final class BaselineComparisonEngine {
    public static final String SUMMARY_FILE_NAME = "cats-summary-report.json";

    private BaselineComparisonEngine() {
    }

    public static CatsTestReport loadReport(Path reportPath) throws IOException {
        Path resolved = resolveSummaryFile(reportPath);
        try (Reader reader = Files.newBufferedReader(resolved, StandardCharsets.UTF_8)) {
            CatsTestReport report = JsonUtils.GSON.fromJson(reader, CatsTestReport.class);
            if (report == null) {
                throw new IOException("Empty or invalid CATS summary report: " + resolved);
            }
            requireProblems(report, resolved.toString());
            return report;
        } catch (JsonParseException | IllegalArgumentException e) {
            throw new IOException("Invalid CATS summary report: " + resolved, e);
        }
    }

    private static void requireProblems(CatsTestReport report, String file) {
        if (report.getProblemKeyVersion() != Problem.KEY_VERSION || report.getProblems() == null) {
            throw new UnsupportedReportException("%s has incompatible or missing persisted problems (problemKeyVersion %d, expected %d); re-run it with this CATS version"
                    .formatted(file, report.getProblemKeyVersion(), Problem.KEY_VERSION));
        }
    }

    static Path resolveSummaryFile(Path path) throws IOException {
        if (path == null) {
            throw new IOException("Report path must not be null");
        }
        Path candidate = Files.isDirectory(path) ? path.resolve(SUMMARY_FILE_NAME) : path;
        if (!Files.isRegularFile(candidate)) {
            throw new IOException("CATS summary report not found at: " + candidate);
        }
        return candidate;
    }

    public static ComparisonResult compareReports(Path baseline, Path target, ComparisonPolicy policy) throws IOException {
        return compare(new Reports(baseline.toString(), target.toString(), loadReport(baseline), loadReport(target)), policy);
    }

    /**
     * Compares the units of two reports: exact keys first, then typed errors whose crash site only moved, then the
     * remaining units. A unit is new only when the baseline ran an equivalent test, and fixed only when the target
     * resent the same request; otherwise it is not comparable, with the reason.
     *
     * @param reports the reports
     * @param policy  what counts as a regression
     * @return the comparison
     */
    public static ComparisonResult compare(Reports reports, ComparisonPolicy policy) {
        requireProblems(reports.baseline(), reports.baselineName());
        requireProblems(reports.target(), reports.targetName());
        ComparisonUnits.Pair units = ComparisonUnits.of(reports.baseline(), reports.target());
        Map<OccurrenceKey, ComparisonUnit> baselineOnly = difference(units.baseline(), units.target().keySet());
        Map<OccurrenceKey, ComparisonUnit> targetOnly = difference(units.target(), units.baseline().keySet());
        List<Match> matches = Stream.concat(exactMatches(units), relocated(baselineOnly, targetOnly).stream()).toList();
        return result(reports, deltas(matches, baselineOnly, targetOnly, Evidence.of(reports)), policy);
    }

    private static Stream<Match> exactMatches(ComparisonUnits.Pair units) {
        return units.target().keySet().stream().filter(units.baseline()::containsKey)
                .map(key -> Match.exact(units.baseline().get(key), units.target().get(key)));
    }

    private static List<OccurrenceDelta> deltas(List<Match> matches, Map<OccurrenceKey, ComparisonUnit> baselineOnly,
                                                Map<OccurrenceKey, ComparisonUnit> targetOnly, Evidence evidence) {
        return Stream.of(matches.stream().map(evidence::matched), matches.stream().flatMap(match -> match.newVariants(evidence)),
                        baselineOnly.values().stream().map(evidence::fixedOrIncomparable),
                        targetOnly.values().stream().map(evidence::newOrIncomparable))
                .flatMap(Function.identity()).toList();
    }

    private static ComparisonResult result(Reports reports, List<OccurrenceDelta> deltas, ComparisonPolicy policy) {
        List<OccurrenceDelta> added = inState(deltas, State.NEW);
        List<OccurrenceDelta> variants = inState(deltas, State.NEW_VARIANT);
        List<OccurrenceDelta> escalated = inState(deltas, State.ESCALATED);
        List<OccurrenceDelta> incomparable = inState(deltas, State.NOT_COMPARABLE);
        boolean regression = added.stream().anyMatch(policy::gates) || !escalated.isEmpty()
                || (policy.failOnNewVariants() && variants.stream().anyMatch(policy::gates))
                || incomparable.stream().anyMatch(policy::gatesNotComparable);
        return new ComparisonResult(reports.baselineName(), reports.targetName(), Problem.KEY_VERSION, regression, added, variants, escalated,
                inState(deltas, State.FIXED), inState(deltas, State.UNCHANGED), incomparable,
                (int) deltas.stream().filter(delta -> delta.matchedBy() == MatchedBy.PATTERN).count(), policy);
    }

    private static List<OccurrenceDelta> inState(List<OccurrenceDelta> deltas, State state) {
        return deltas.stream().filter(delta -> delta.state() == state).toList();
    }

    private static Map<OccurrenceKey, ComparisonUnit> difference(Map<OccurrenceKey, ComparisonUnit> units, Set<OccurrenceKey> excluded) {
        return units.values().stream().filter(unit -> !excluded.contains(unit.key()))
                .collect(Collectors.toMap(ComparisonUnit::key, Function.identity(), (first, _) -> first, LinkedHashMap::new));
    }

    /** Pairs each moved crash site once, closest lines first, removing both sides from the unmatched units. */
    private static List<Match> relocated(Map<OccurrenceKey, ComparisonUnit> baseline, Map<OccurrenceKey, ComparisonUnit> target) {
        List<Match> matches = new ArrayList<>();
        target.values().stream().flatMap(right -> baseline.values().stream().filter(left -> left.key().sameCrashSiteAs(right.key()))
                        .map(left -> new Match(left, right, MatchedBy.PATTERN)))
                .sorted(Comparator.comparingInt(Match::lineDistance)).toList()
                .forEach(candidate -> pairOnce(candidate, new ComparisonUnits.Pair(baseline, target), matches));
        return matches;
    }

    private static void pairOnce(Match candidate, ComparisonUnits.Pair unmatched, List<Match> matches) {
        if (unmatched.baseline().containsKey(candidate.baseline().key()) && unmatched.target().containsKey(candidate.target().key())) {
            unmatched.baseline().remove(candidate.baseline().key());
            unmatched.target().remove(candidate.target().key());
            matches.add(candidate);
        }
    }

    private static OccurrenceDelta delta(State state, ComparisonUnit baseline, ComparisonUnit target, MatchedBy matchedBy) {
        return delta(state, new Sides(baseline, target), matchedBy, null);
    }

    private static OccurrenceDelta delta(State state, Sides sides, MatchedBy matchedBy, Gap gap) {
        ComparisonUnit shown = sides.shown();
        ComparisonUnit.Variant representative = shown.representative();
        Problem problem = representative.problem();
        return new OccurrenceDelta(state, problem.id(), problem.kind(), shown.level(), problem.title(), shown.key().operation(),
                shown.key().field(), representative.occurrence().statuses(), sides.tests(sides.baseline()),
                sides.tests(sides.target()), matchedBy, shown.fuzzers(),
                gap == null ? null : gap.reason(), shown.key().problemId(), gap == null ? null : gap.detail());
    }

    private static OccurrenceDelta variantDelta(ComparisonUnit.Variant variant) {
        Problem problem = variant.problem();
        return new OccurrenceDelta(State.NEW_VARIANT, problem.id(), problem.kind(), problem.level(), problem.title(),
                variant.occurrence().operation(), variant.key().field(), variant.occurrence().statuses(), 0, variant.tests(), null,
                variant.occurrence().fuzzers(), null, variant.key().problemId());
    }

    /** Two units that are the same regression unit in both runs. */
    private record Match(ComparisonUnit baseline, ComparisonUnit target, MatchedBy matchedBy) {
        static Match exact(ComparisonUnit baseline, ComparisonUnit target) {
            boolean sameProblem = baseline.representative().problem().id().equals(target.representative().problem().id());
            return new Match(baseline, target, sameProblem ? MatchedBy.ID : MatchedBy.SIGNATURE);
        }

        OccurrenceDelta delta(State state) {
            return BaselineComparisonEngine.delta(state, baseline, target, matchedBy);
        }

        int lineDistance() {
            return baseline.key().lineDistance(target.key());
        }

        /** Variants the baseline did not show although it exercised an equivalent test. */
        Stream<OccurrenceDelta> newVariants(Evidence evidence) {
            Set<OccurrenceKey> known = baseline.variantKeys();
            return target.variants().stream().filter(variant -> !known.contains(variant.key()))
                    .filter(variant -> evidence.baselineExercised(variant, target.key().operation()))
                    .map(BaselineComparisonEngine::variantDelta);
        }
    }

    /** The units of one regression in both runs; one side is absent for new and fixed occurrences. */
    private record Sides(ComparisonUnit baseline, ComparisonUnit target) {
        ComparisonUnit shown() {
            return target == null ? baseline : target;
        }

        int tests(ComparisonUnit side) {
            return side == null ? 0 : side.tests();
        }
    }

    /** The test evidence of both runs, plus the declared contract operations so new endpoints are told apart from skipped or undeclared ones. */
    private record Evidence(ComparisonEvidence baseline, ComparisonEvidence target, Set<String> addedOperations,
                            Set<String> baselineContractOperations, Set<String> targetContractOperations) {
        private static final Set<String> HTTP_METHODS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS", "TRACE");
        private static final Pattern PATH_PARAM = Pattern.compile("\\{[^}]+}");

        static Evidence of(Reports reports) {
            return new Evidence(ComparisonEvidence.of(reports.baseline(), "baseline"), ComparisonEvidence.of(reports.target(), "target"),
                    Set.copyOf(Optional.ofNullable(reports.target().getAddedOperations()).orElse(List.of())),
                    normalizeOperations(reports.baseline().getContractOperations()),
                    normalizeOperations(reports.target().getContractOperations()));
        }

        private static Set<String> normalizeOperations(List<String> operations) {
            return Optional.ofNullable(operations).orElse(List.of()).stream()
                    .map(Evidence::normalizeOperation)
                    .collect(Collectors.toUnmodifiableSet());
        }

        private static String normalizeOperation(String operation) {
            return operation == null ? "" : PATH_PARAM.matcher(operation).replaceAll("{}");
        }

        /** A known occurrence whose target now holds errors where the baseline only warned, for an equivalent test. */
        OccurrenceDelta matched(Match match) {
            List<String> errors = errorTests(target, match.target());
            boolean escalated = !errors.isEmpty() && errorTests(baseline, match.baseline()).isEmpty() && baseline.gap(
                    new ComparisonEvidence.Observation(errors, match.target().fuzzers(), match.target().key().operation()),
                    target, newProof(match.target())).isEmpty();
            return match.delta(escalated ? State.ESCALATED : State.UNCHANGED);
        }

        // Summaries say which tests failed as errors; without them the unit level stands for all its tests.
        private static List<String> errorTests(ComparisonEvidence evidence, ComparisonUnit unit) {
            return evidence.errorTests(unit.testIds()).orElseGet(() -> unit.isError() ? unit.testIds() : List.of());
        }

        boolean baselineExercised(ComparisonUnit.Variant variant, String operation) {
            var observation = new ComparisonEvidence.Observation(variant.occurrence().testIds(), variant.occurrence().fuzzers(), operation);
            return baseline.gap(observation, target, Proof.EQUIVALENT_TEST).isEmpty();
        }

        OccurrenceDelta newOrIncomparable(ComparisonUnit unit) {
            Optional<Gap> gap = isNewOperation(unit) ? Optional.empty()
                    : baseline.gap(observation(unit), target, newProof(unit));
            return delta(gap.isEmpty() ? State.NEW : State.NOT_COMPARABLE, new Sides(null, unit), null, gap.orElse(null));
        }

        private boolean isNewOperation(ComparisonUnit unit) {
            if (unit.representative().problem().kind() == ProblemKind.NO_RESPONSE) {
                return false;
            }
            String operation = unit.key().operation();
            if (addedOperations.contains(operation)) {
                return true;
            }
            if (baselineContractOperations.isEmpty() || !isHttpOperation(operation)) {
                return false;
            }
            String normalized = normalizeOperation(operation);
            return targetContractOperations.contains(normalized) && !baselineContractOperations.contains(normalized);
        }

        private static boolean isHttpOperation(String operation) {
            int space = operation == null ? -1 : operation.indexOf(' ');
            return space > 0 && HTTP_METHODS.contains(operation.substring(0, space));
        }

        OccurrenceDelta fixedOrIncomparable(ComparisonUnit unit) {
            Optional<Gap> gap = target.gap(observation(unit), baseline, Proof.SAME_REQUEST);
            return delta(gap.isEmpty() ? State.FIXED : State.NOT_COMPARABLE, new Sides(unit, null), null, gap.orElse(null));
        }

        private static Proof newProof(ComparisonUnit unit) {
            return unit.representative().problem().kind() == ProblemKind.NO_RESPONSE ? Proof.SAME_REQUEST : Proof.EQUIVALENT_TEST;
        }

        private static ComparisonEvidence.Observation observation(ComparisonUnit unit) {
            return new ComparisonEvidence.Observation(unit.testIds(), unit.fuzzers(), unit.key().operation());
        }
    }

    public static void renderToConsole(PrettyLogger logger, ComparisonResult result) {
        ComparisonConsoleRenderer.render(logger, result, null, false);
    }

    public static void renderToConsole(PrettyLogger logger, ComparisonResult result, Reports reports) {
        ComparisonConsoleRenderer.render(logger, result, reports, false);
    }

    public static void renderToConsole(PrettyLogger logger, ComparisonResult result, Reports reports, boolean verbose) {
        ComparisonConsoleRenderer.render(logger, result, reports, verbose);
    }

    public static String renderToMarkdown(ComparisonResult result, Reports reports) {
        return ComparisonMarkdownRenderer.render(result, reports);
    }

    /** Named inputs also appear verbatim in the JSON result. */
    public record Reports(String baselineName, String targetName, CatsTestReport baseline, CatsTestReport target) {
        boolean hasDifferentSeeds() {
            if (baseline == null || target == null) {
                return false;
            }
            long baseSeed = baseline.getRandomSeed();
            long targetSeed = target.getRandomSeed();
            return baseSeed != 0 && targetSeed != 0 && baseSeed != targetSeed;
        }
    }
}
