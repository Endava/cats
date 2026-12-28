package com.endava.cats.fuzzer.special;

import com.endava.cats.util.PathSegment;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Finds the contract path which a flow step is for.
 *
 * @param resolver   replaces the expressions from a text with their current values
 * @param candidates the parsed contract paths, because security flows look for them for each operation
 */
record FlowPathMatcher(UnaryOperator<String> resolver, Map<String, Candidate> candidates) {
    FlowPathMatcher(UnaryOperator<String> resolver) {
        this(resolver, new ConcurrentHashMap<>());
    }

    /**
     * A contract path with the values which the step has for its parameters.
     *
     * @param contractPath the path declared by the contract
     * @param pathValues   the values by parameter name, which can still have expressions
     */
    record Match(String contractPath, Map<String, String> pathValues) {
    }

    record Candidate(String contractPath, FlowPath parsed, List<PathSegment> template) {
        private static Candidate of(String contractPath) {
            FlowPath parsed = FlowPath.of(contractPath);
            return new Candidate(contractPath, parsed, parsed.templateSegments());
        }

        private int literalLength() {
            return template.stream().mapToInt(PathSegment::literalLength).sum();
        }

        private boolean matches(List<String> segments) {
            return template.size() == segments.size()
                    && IntStream.range(0, segments.size()).allMatch(i -> template.get(i).match(segments.get(i)).isPresent());
        }

        /** Values are read from the declared text of the step when possible, so its expressions keep their type. */
        private Match read(List<String> segments, List<String> values) {
            Map<String, String> pathValues = new LinkedHashMap<>();
            IntStream.range(0, values.size())
                    .mapToObj(i -> template.get(i).match(segments.get(i)).or(() -> template.get(i).match(values.get(i))).orElse(Map.of()))
                    .forEach(pathValues::putAll);
            return new Match(contractPath, pathValues);
        }
    }

    /**
     * Finds the closest path for a step.
     *
     * @param target        the path of the step, and its query with the current values
     * @param contractPaths the paths which can be used by the step
     * @return the path with the most text in common, or empty when the contract does not have one
     */
    Optional<Match> find(FlowPath target, Collection<String> contractPaths) {
        List<Candidate> possible = contractPaths.stream().map(path -> candidates.computeIfAbsent(path, Candidate::of)).filter(candidate -> target.hasFixedQueryValuesOf(candidate.parsed())).toList();
        Comparator<Candidate> closestQuery = Comparator.comparingInt((Candidate candidate) -> target.queryNamesInCommonWith(candidate.parsed()))
                .thenComparing(candidate -> candidate.parsed().queryValues().size(), Comparator.reverseOrder());
        return possible.stream().filter(candidate -> candidate.parsed().path().equalsIgnoreCase(target.path())).max(closestQuery)
                .map(candidate -> new Match(candidate.contractPath(), Map.of()))
                .or(() -> findTemplate(target, possible, Comparator.comparingInt(Candidate::literalLength).thenComparing(closestQuery)));
    }

    /** The value of an expression is usually part of one segment, such as an ID, but can also be a longer path. */
    private Optional<Match> findTemplate(FlowPath target, List<Candidate> possible, Comparator<Candidate> closest) {
        List<String> segments = target.segments();
        List<String> values = segments.stream().map(resolver).toList();
        List<String> splitValues = FlowPath.splitValues(values);
        return possible.stream().filter(candidate -> candidate.matches(values) || candidate.matches(splitValues)).max(closest)
                .map(candidate -> candidate.matches(values) ? candidate.read(segments, values) : candidate.read(splitValues, splitValues));
    }

    /**
     * Replaces the expressions of a query.
     *
     * @param target the path of the step
     * @return the same path, whose query has the current values
     */
    FlowPath withCurrentQuery(FlowPath target) {
        return target.query().isEmpty() ? target : new FlowPath(target.path(), resolver.apply(target.query()));
    }

    /**
     * Replaces the expressions from the names of query parameters, such as {@code ?${filters}}, which can have several parameters. The expressions
     * from their values are kept, because they can have a different value for each request.
     */
    Stream<String> expandQueryNames(String pair) {
        if (!FlowPath.hasNameExpression(pair)) {
            return Stream.of(pair);
        }
        String name = resolver.apply(FlowPath.nameOf(pair));
        return pair.contains("=") ? Stream.of(name + pair.substring(pair.indexOf('='))) : Stream.of(name.split("&"));
    }
}
