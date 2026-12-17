package com.endava.cats.report;

import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.report.error.template.FieldSupport;
import com.endava.cats.report.problem.OccurrenceKey;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Builds the comparison units of two reports. Field evidence is pooled across both reports, so a message seen with
 * one field name in each run still matches; everything else is a pure function of one report's persisted evidence.
 */
public final class ComparisonUnits {
    private static final Comparator<OccurrenceKey> KEY_TIE_BREAKER =
            Comparator.comparing(OccurrenceKey::field).thenComparing(OccurrenceKey::problemId);

    private ComparisonUnits() {
    }

    /**
     * The units of the baseline and target reports, keyed by their gating key.
     *
     * @param baseline the baseline units
     * @param target   the target units
     */
    record Pair(Map<OccurrenceKey, ComparisonUnit> baseline, Map<OccurrenceKey, ComparisonUnit> target) {
    }

    /** A variant before field resolution. A typed key, when present, is the unit key. */
    private record Draft(ComparisonUnit.Variant variant, Optional<OccurrenceKey> typed, Problem.FieldEvidence field, OccurrenceKey fieldKey) {
        OccurrenceKey unitKey(OccurrenceKey resolvedVariant) {
            return typed.orElse(resolvedVariant);
        }
    }

    static Pair of(CatsTestReport baseline, CatsTestReport target) {
        List<Draft> left = drafts(baseline.getProblems());
        List<Draft> right = drafts(target.getProblems());
        FieldSupport<OccurrenceKey> support = support(Stream.concat(left.stream(), right.stream()));
        return new Pair(units(left, support), units(right, support));
    }

    /**
     * The canonical comparison key of each failing test of one report, without single-run field-slot threshold pooling
     * so static fingerprints (SARIF, triage) never flip when another field is observed in a later run.
     *
     * @param problems the persisted problems
     * @return the unit key per test id
     */
    public static Map<String, OccurrenceKey> keysByTestId(List<Problem> problems) {
        List<Draft> drafts = drafts(problems);
        return units(drafts, new FieldSupport<>()).values().stream()
                .flatMap(unit -> unit.testIds().stream().map(testId -> Map.entry(testId, unit.key())))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (first, second) -> KEY_TIE_BREAKER.compare(first, second) <= 0 ? first : second));
    }

    private static FieldSupport<OccurrenceKey> support(Stream<Draft> drafts) {
        FieldSupport<OccurrenceKey> support = new FieldSupport<>();
        drafts.filter(draft -> draft.field() != null).forEach(draft -> support.observe(draft.variant().key(), draft.fieldKey(), draft.field()));
        return support;
    }

    private static Map<OccurrenceKey, ComparisonUnit> units(List<Draft> drafts, FieldSupport<OccurrenceKey> support) {
        Map<OccurrenceKey, List<ComparisonUnit.Variant>> grouped = new LinkedHashMap<>();
        drafts.forEach(draft -> add(grouped, draft, support));
        return grouped.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                entry -> new ComparisonUnit(entry.getKey(), entry.getValue()), (first, _) -> first, LinkedHashMap::new));
    }

    private static void add(Map<OccurrenceKey, List<ComparisonUnit.Variant>> grouped, Draft draft, FieldSupport<OccurrenceKey> support) {
        ComparisonUnit.Variant resolved = resolve(draft.variant(), support);
        grouped.computeIfAbsent(draft.unitKey(resolved.key()), _ -> new ArrayList<>()).add(resolved);
    }

    private static ComparisonUnit.Variant resolve(ComparisonUnit.Variant variant, FieldSupport<OccurrenceKey> support) {
        OccurrenceKey resolved = support.resolve(variant.key());
        return resolved.equals(variant.key()) ? variant
                : new ComparisonUnit.Variant(resolved, variant.problem(), variant.occurrence(), variant.tests());
    }

    private static List<Draft> drafts(List<Problem> problems) {
        return Optional.ofNullable(problems).orElse(List.of()).stream()
                .flatMap(problem -> problem.occurrences().stream().flatMap(occurrence -> drafts(problem, occurrence))).toList();
    }

    private static Stream<Draft> drafts(Problem problem, Problem.Occurrence occurrence) {
        if (problem.kind().isIdentifiedByServerMessage()) {
            return messageVariants(problem, occurrence).stream().map(variant -> messageDraft(problem, occurrence, variant));
        }
        if (problem.kind() == ProblemKind.ACCEPTED_REQUEST && !occurrence.fields().isEmpty()) {
            Stream<Draft> fields = occurrence.fields().stream().map(field -> fieldDraft(problem, occurrence, field));
            return Stream.concat(fields, withoutField(problem, occurrence).map(variant -> typedDraft(variant.key(), variant)));
        }
        if (problem.kind() == ProblemKind.RESPONSE_VIOLATION && !occurrence.messageVariants().isEmpty()) {
            return occurrence.messageVariants().stream().map(variant -> violationDraft(problem, occurrence, variant));
        }
        OccurrenceKey unit = new OccurrenceKey(problem.id(), occurrence.operation(), "");
        return Stream.of(typedDraft(unit, new ComparisonUnit.Variant(unit, problem, occurrence, occurrence.testIds().size())));
    }

    private static Draft fieldDraft(Problem problem, Problem.Occurrence occurrence, Problem.FieldCount field) {
        OccurrenceKey fieldKey = new OccurrenceKey(problem.id(), occurrence.operation(), field.field());
        return typedDraft(fieldKey, new ComparisonUnit.Variant(fieldKey, problem, fieldScoped(occurrence, field), field.tests()));
    }

    private static Draft violationDraft(Problem problem, Problem.Occurrence occurrence, Problem.MessageVariant variant) {
        requireComplete(problem, variant);
        var scoped = new Problem.Occurrence(occurrence.operation(), occurrence.fields(), variant.testIds(),
                occurrence.statuses(), variant.fuzzers(), List.of(variant));
        boolean hasMessage = !variant.message().isBlank();
        var key = new OccurrenceKey(hasMessage ? problem.id() + "|violation:" + variant.message() : problem.id(), occurrence.operation(), "");
        var shown = problem.toBuilder().level(variant.level())
                .title(hasMessage ? problem.title() + ": " + variant.message() + " [" + variant.testIds().getFirst() + "]" : problem.title()).build();
        return typedDraft(key, new ComparisonUnit.Variant(key, shown, scoped, variant.testIds().size()));
    }

    // Tests that changed no field still belong to the occurrence, as the variant without a field.
    private static Stream<ComparisonUnit.Variant> withoutField(Problem problem, Problem.Occurrence occurrence) {
        Set<String> withField = occurrence.fields().stream().flatMap(field -> field.testIds().stream()).collect(Collectors.toSet());
        List<String> rest = occurrence.testIds().stream().filter(Predicate.not(withField::contains)).toList();
        Problem.Occurrence scoped = new Problem.Occurrence(occurrence.operation(), List.of(), rest, occurrence.statuses(), occurrence.fuzzers());
        return rest.isEmpty() ? Stream.empty() : Stream.of(new ComparisonUnit.Variant(new OccurrenceKey(problem.id(), occurrence.operation(), ""),
                problem, scoped, rest.size()));
    }

    // A field variant carries only its own tests, so the evidence for a new field is checked for that field.
    private static Problem.Occurrence fieldScoped(Problem.Occurrence occurrence, Problem.FieldCount field) {
        return new Problem.Occurrence(occurrence.operation(), List.of(field), field.testIds(), occurrence.statuses(), occurrence.fuzzers());
    }

    private static Draft typedDraft(OccurrenceKey unit, ComparisonUnit.Variant variant) {
        return new Draft(variant, Optional.of(unit), null, null);
    }

    // Hand-written or filtered reports may omit variants; the learned message then stands for the whole occurrence.
    private static List<Problem.MessageVariant> messageVariants(Problem problem, Problem.Occurrence occurrence) {
        if (!occurrence.messageVariants().isEmpty()) {
            return occurrence.messageVariants();
        }
        return List.of(new Problem.MessageVariant(StringUtils.defaultIfBlank(problem.errorTemplate(), problem.title()), "", "",
                occurrence.testIds(), occurrence.fuzzers(), problem.level(), null));
    }

    private static Draft messageDraft(Problem problem, Problem.Occurrence occurrence, Problem.MessageVariant variant) {
        requireComplete(problem, variant);
        var scoped = new Problem.Occurrence(occurrence.operation(), occurrence.fields(), variant.testIds(),
                occurrence.statuses(), variant.fuzzers(), List.of(variant));
        var observed = new ComparisonUnit.Variant(OccurrenceKey.message(problem, occurrence, variant, variant.message()),
                display(problem, variant), scoped, variant.testIds().size());
        OccurrenceKey fieldKey = variant.field() == null ? null : OccurrenceKey.message(problem, occurrence, variant, variant.field().pattern());
        return new Draft(observed, OccurrenceKey.typed(problem, occurrence, variant), variant.field(), fieldKey);
    }

    private static void requireComplete(Problem problem, Problem.MessageVariant variant) {
        boolean complete = variant.testIds() != null && !variant.testIds().isEmpty() && variant.message() != null
                && variant.fuzzers() != null && variant.level() != null && validField(variant.field());
        if (!complete) {
            throw new UnsupportedReportException("Incomplete message evidence for problem " + problem.id());
        }
    }

    private static boolean validField(Problem.FieldEvidence field) {
        return field == null || (StringUtils.isNotBlank(field.name()) && field.pattern() != null && field.pattern().contains("<FIELD>"));
    }

    // The learned template can hide which message changed, so a variant shows its own message and first test.
    private static Problem display(Problem problem, Problem.MessageVariant variant) {
        String title = StringUtils.defaultString(problem.title());
        String template = problem.errorTemplate();
        if (template != null && title.endsWith(template) && !template.equals(variant.message())) {
            title = title.substring(0, title.lastIndexOf(template)) + variant.message();
        }
        return problem.toBuilder().level(variant.level()).title(title + " [" + variant.testIds().getFirst() + "]").build();
    }
}
