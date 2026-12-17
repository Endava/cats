package com.endava.cats.report.error.template;

import com.endava.cats.model.ErrorSignature;
import com.endava.cats.report.error.mask.MessageParts;
import com.endava.cats.report.error.mask.QuotedFragments;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Mines error templates with Drain (He et al., <i>Drain: An Online Log Parsing Approach with Fixed Depth Tree</i>,
 * ICWS 2017): a token-count layer, one prefix-token layer, at most 100 children per node, and first tokens containing
 * digits routed to the wildcard branch (as in Drain3).
 * <p>
 * Unlike Drain's single similarity ratio, a sample joins a template only when at most
 * {@code max(1, floor(n * (1 - similarity)))} of its {@code n} tokens differ, with existing wildcards counted as
 * differences. Error messages are much shorter than log lines, so a plain ratio either merges distinct crash sites in
 * long messages or splits short messages that differ by one echoed value. Counting wildcards as differences also
 * means a template never holds more wildcards than that allowance, so it cannot keep generalizing by chaining.
 * Quoted code identifiers ({@code (reading 'id')}, {@code "String.length()"}) are never generalized, because they name
 * the crash site or the validated field.
 * Calibrated on 13.9k RESTgym error responses: similarity {@code 0.8}.
 * <p>
 * Samples are only compared within their {@link ErrorSample#partitionKey() partition}. Mining runs in two passes so the
 * first learns from distinct signatures in canonical order, and the second assigns every sample to the most
 * specific matching template, preserving the original test order.
 */
public final class ErrorTemplateMiner {
    static final String WILDCARD = "<*>";
    static final double DEFAULT_SIMILARITY = 0.8;
    private static final int MAX_CHILDREN = 100;
    private static final int MAX_WORD_LENGTH = 64;
    private static final String NO_PREFIX = "";

    private final double similarity;
    private final Map<LengthNodeKey, Map<String, List<TemplateCluster>>> tree = new HashMap<>();
    private int nextClusterId;

    private ErrorTemplateMiner(double similarity) {
        this.similarity = similarity;
    }

    /**
     * Mines the templates of the given samples with the default similarity.
     *
     * @param samples the error samples, in observation order
     * @return one template per sample, in the same order as the samples
     */
    public static List<ErrorTemplate> mine(List<ErrorSample> samples) {
        return mine(samples, DEFAULT_SIMILARITY);
    }

    static List<ErrorTemplate> mine(List<ErrorSample> samples, double similarity) {
        ErrorTemplateMiner miner = new ErrorTemplateMiner(similarity);
        List<ErrorSample> resolved = resolveFields(resolveMentions(samples));
        // Drain is greedy. Learn once per distinct observation in a canonical order, then restore test order.
        Map<ErrorSample, TemplateCluster> learned = new HashMap<>();
        resolved.stream().distinct().sorted(ErrorTemplateMiner::compareTokens)
                .forEach(sample -> learned.put(sample, miner.learn(sample)));
        return resolved.stream().map(sample -> templateOf(sample, learned.get(sample))).toList();
    }

    /**
     * Generalizes a message of a test that changed several targets only when tests that changed one target already
     * established the same field pattern. The messages are then deduplicated, so the same rule violated by different
     * combinations of fields reads the same. Other samples are returned unchanged.
     *
     * @param samples the error samples, in observation order
     * @return the samples, in the same order
     */
    public static List<ErrorSample> resolveMentions(List<ErrorSample> samples) {
        FieldSupport<ErrorSample> support = support(samples);
        return samples.stream().map(sample -> withMentionsResolved(sample, support)).toList();
    }

    private static int compareTokens(ErrorSample first, ErrorSample second) {
        var left = first.signature().tokens();
        var right = second.signature().tokens();
        return IntStream.range(0, Math.min(left.size(), right.size())).map(index -> right.get(index).compareTo(left.get(index)))
                .filter(order -> order != 0).findFirst().orElseGet(() -> Integer.compare(left.size(), right.size()));
    }

    private static List<ErrorSample> resolveFields(List<ErrorSample> samples) {
        FieldSupport<ErrorSample> support = support(samples);
        return samples.stream().map(sample -> resolve(sample, support)).toList();
    }

    private static FieldSupport<ErrorSample> support(List<ErrorSample> samples) {
        var support = new FieldSupport<ErrorSample>();
        samples.forEach(sample -> observe(support, sample));
        return support;
    }

    private static void observe(FieldSupport<ErrorSample> support, ErrorSample sample) {
        Optional.ofNullable(ErrorSample.evidence(sample.signature(), false))
                .ifPresent(evidence -> support.observe(literal(sample), withSignature(sample, sample.signature().withFieldMasked()), evidence));
    }

    private static ErrorSample withMentionsResolved(ErrorSample sample, FieldSupport<ErrorSample> support) {
        ErrorSignature signature = sample.signature();
        if (signature.mentions().isEmpty()) {
            return sample;
        }
        List<String> messages = MessageParts.of(signature.tokens()).stream().map(part -> messageText(sample, part, support)).toList();
        List<String> tokens = MessageParts.join(messages, signature.tokens().size());
        return tokens.equals(signature.tokens()) ? sample
                : withSignature(sample, signature.withTokens(tokens));
    }

    private static String messageText(ErrorSample sample, MessageParts.Part part, FieldSupport<ErrorSample> support) {
        List<String> tokens = sample.signature().tokens().subList(part.start(), part.end());
        return sample.signature().mentions().stream().filter(mention -> mention.index() >= part.start() && mention.index() < part.end())
                .findFirst().map(mention -> masked(tokens, mention.index() - part.start(), mention.replacement()))
                .filter(text -> support.supports(asSingleMessage(sample, text)))
                .orElseGet(() -> MessageParts.text(tokens));
    }

    // A single-target test with this one message would have produced exactly this pattern.
    private static ErrorSample asSingleMessage(ErrorSample sample, String message) {
        return withSignature(sample, sample.signature().withTokens(List.of(message.split(" "))));
    }

    private static String masked(List<String> tokens, int index, String replacement) {
        var masked = new ArrayList<>(tokens);
        masked.set(index, replacement);
        return MessageParts.text(masked);
    }

    private static ErrorSample withSignature(ErrorSample sample, ErrorSignature signature) {
        return new ErrorSample(sample.scope(), sample.statusCode(), signature);
    }

    private static ErrorSample literal(ErrorSample sample) {
        return withSignature(sample, sample.signature().literal());
    }

    private static ErrorSample resolve(ErrorSample sample, FieldSupport<ErrorSample> support) {
        ErrorSample literal = literal(sample);
        ErrorSample resolved = support.resolve(literal);
        return resolved.equals(literal) ? sample : resolved;
    }

    private static ErrorTemplate templateOf(ErrorSample sample, TemplateCluster learned) {
        return ErrorTemplate.of(sample, mostSpecificMatch(sample, learned).tokens());
    }

    private static TemplateCluster mostSpecificMatch(ErrorSample sample, TemplateCluster learned) {
        List<String> tokens = sample.signature().tokens();
        return learned.leaf().stream()
                .filter(cluster -> cluster.matches(tokens))
                .min(Comparator.comparingLong(TemplateCluster::wildcardCount).thenComparingInt(TemplateCluster::id))
                .orElse(learned);
    }

    private TemplateCluster learn(ErrorSample sample) {
        List<String> tokens = sample.signature().tokens();
        return searchLeaf(sample)
                .flatMap(leaf -> bestMatch(leaf, tokens))
                .map(cluster -> cluster.absorb(tokens))
                .orElseGet(() -> createCluster(sample));
    }

    private Optional<List<TemplateCluster>> searchLeaf(ErrorSample sample) {
        Map<String, List<TemplateCluster>> lengthNode = tree.get(LengthNodeKey.of(sample));
        if (lengthNode == null) {
            return Optional.empty();
        }
        String prefix = firstToken(sample);
        return Optional.ofNullable(lengthNode.get(lengthNode.containsKey(prefix) ? prefix : WILDCARD));
    }

    private Optional<TemplateCluster> bestMatch(List<TemplateCluster> leaf, List<String> tokens) {
        long allowedDifferences = allowedDifferences(tokens.size());
        return leaf.stream()
                .filter(cluster -> cluster.differences(tokens) <= allowedDifferences)
                .min(Comparator.<TemplateCluster>comparingLong(cluster -> cluster.differences(tokens))
                        .thenComparing(Comparator.comparingLong(TemplateCluster::wildcardCount).reversed())
                        .thenComparingInt(TemplateCluster::id));
    }

    private long allowedDifferences(int tokenCount) {
        return Math.max(1, (long) Math.floor(tokenCount * (1 - similarity) + 1e-9));
    }

    private TemplateCluster createCluster(ErrorSample sample) {
        Map<String, List<TemplateCluster>> lengthNode = tree.computeIfAbsent(LengthNodeKey.of(sample), _ -> new LinkedHashMap<>());
        List<TemplateCluster> leaf = lengthNode.computeIfAbsent(insertionPrefix(lengthNode, sample), _ -> new ArrayList<>());
        TemplateCluster cluster = new TemplateCluster(nextClusterId++, leaf, sample.signature().tokens());
        leaf.add(cluster);
        return cluster;
    }

    private static String insertionPrefix(Map<String, List<TemplateCluster>> lengthNode, ErrorSample sample) {
        String first = firstToken(sample);
        if (first.isEmpty() || lengthNode.containsKey(first)) {
            return first;
        }
        boolean routeToWildcard = hasDigit(first) || lengthNode.size() >= MAX_CHILDREN - 1;
        return routeToWildcard ? WILDCARD : first;
    }

    private static String firstToken(ErrorSample sample) {
        List<String> tokens = sample.signature().tokens();
        return tokens.isEmpty() ? NO_PREFIX : tokens.getFirst();
    }

    private static boolean hasDigit(String token) {
        return token.chars().anyMatch(Character::isDigit);
    }

    private record LengthNodeKey(String partition, int length, String unresolved) {
        static LengthNodeKey of(ErrorSample sample) {
            var signature = sample.signature();
            String unresolved = signature.field() == null ? "" : signature.field().name();
            return new LengthNodeKey(sample.partitionKey(), signature.tokens().size(), unresolved);
        }
    }

    /**
     * A Drain log group. Its template only ever generalizes (tokens turn into {@link #WILDCARD}), so every sample that
     * joined it keeps matching it.
     */
    private static final class TemplateCluster {
        private final int id;
        private final List<TemplateCluster> leaf;
        private final boolean protectWords;
        private List<String> tokens;

        private TemplateCluster(int id, List<TemplateCluster> leaf, List<String> tokens) {
            this.id = id;
            this.leaf = leaf;
            // A terse diagnosis or a numeric rule has little room for a second, speculative variable.
            this.protectWords = tokens.size() <= 2 || tokens.getLast().equals("NUM");
            this.tokens = tokens;
        }

        int id() {
            return id;
        }

        List<TemplateCluster> leaf() {
            return leaf;
        }

        List<String> tokens() {
            return tokens;
        }

        TemplateCluster absorb(List<String> sampleTokens) {
            tokens = IntStream.range(0, tokens.size()).mapToObj(index -> mergedToken(index, sampleTokens)).toList();
            return this;
        }

        private String mergedToken(int index, List<String> sampleTokens) {
            return tokens.get(index).equals(sampleTokens.get(index)) ? tokens.get(index) : WILDCARD;
        }

        /**
         * Counts the positions that differ, or returns {@link Long#MAX_VALUE} when a pinned token (a quoted code
         * identifier, see {@link QuotedFragments#isPinned(String)}) differs: such samples never share a template.
         */
        long differences(List<String> sampleTokens) {
            List<Integer> differing = IntStream.range(0, tokens.size())
                    .filter(index -> isWildcard(index) || !tokens.get(index).equals(sampleTokens.get(index))).boxed().toList();
            boolean pinConflict = differing.stream().anyMatch(index -> pinned(tokens.get(index)) || pinned(sampleTokens.get(index)));
            return pinConflict ? Long.MAX_VALUE : differing.size();
        }

        private boolean pinned(String token) {
            return token.startsWith("<FIELD>") || QuotedFragments.isPinned(token)
                    || (protectWords && token.length() <= MAX_WORD_LENGTH && token.codePoints().allMatch(Character::isLetter));
        }

        boolean matches(List<String> sampleTokens) {
            return IntStream.range(0, tokens.size())
                    .allMatch(index -> tokens.get(index).equals(sampleTokens.get(index))
                            || (isWildcard(index) && !pinned(sampleTokens.get(index))));
        }

        long wildcardCount() {
            return tokens.stream().filter(WILDCARD::equals).count();
        }

        private boolean isWildcard(int index) {
            return WILDCARD.equals(tokens.get(index));
        }
    }
}
