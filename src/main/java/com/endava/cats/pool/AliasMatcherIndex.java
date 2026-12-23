package com.endava.cats.pool;

import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.WordUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Finds the stored aliases similar to a target field without comparing the target with every stored value.
 * Similarity depends only on names, so what is remembered for a target stays valid when resources are added, merged or evicted.
 * Not thread safe: {@link RuntimeResourcePool} guards all access.
 */
final class AliasMatcherIndex {
    private static final int MAX_ALIASES = 100_000;
    private static final int MAX_MATCHERS = 5_000;
    private static final int MIN_MIDDLE_QUALIFIER_LENGTH = 7;
    private static final int MIN_HEAD_WORD_LENGTH = 4;

    private final List<ResourceInstance> resources;
    private final List<String> aliases = new ArrayList<>();
    private final Set<String> knownAliases = new HashSet<>();
    private final Map<LookupKey, List<Integer>> positionsByKey = new HashMap<>();
    private final Map<MatcherKey, Matcher> matchers = new HashMap<>();
    private int aliasLimit = MAX_ALIASES;

    /**
     * The ways in which an alias might match a target. An alias similar to a target always shares at least one key with it.
     */
    private enum KeyType {
        NAME, NOUN_FORM, NAME_ENDS, BEFORE_NUMBER, HEAD_WORD
    }

    private record LookupKey(KeyType type, String text) {
    }

    private record MatcherKey(String targetPath, String path, String name, RequestTarget.Location location) {
    }

    AliasMatcherIndex(List<ResourceInstance> resources) {
        this.resources = resources;
    }

    void register(ResourceInstance resource) {
        resource.allAliases().forEach(this::addAlias);
        if (aliases.size() > aliasLimit) {
            clear();
            resources.forEach(existing -> existing.allAliases().forEach(this::addAlias));
            aliasLimit = Math.max(MAX_ALIASES, aliases.size() * 2);
        }
    }

    void clear() {
        aliases.clear();
        knownAliases.clear();
        positionsByKey.clear();
        matchers.clear();
        aliasLimit = MAX_ALIASES;
    }

    Matcher matcherFor(String targetPath, TargetField target) {
        if (matchers.size() >= MAX_MATCHERS) {
            matchers.clear();
        }
        MatcherKey key = new MatcherKey(targetPath, target.path(), target.name(), target.location());
        Matcher matcher = matchers.computeIfAbsent(key, _ -> new Matcher(ResourceSemanticNaming.createTargetMatchContext(
                targetPath, target, ResourceSemanticNaming.targetAliases(targetPath, target))));
        matcher.includeNewAliases(this);
        return matcher;
    }

    private void addAlias(String alias) {
        if (!knownAliases.add(alias)) {
            return;
        }
        int position = aliases.size();
        aliases.add(alias);
        aliasKeys(alias).forEach(key -> positionsByKey.computeIfAbsent(key, _ -> new ArrayList<>(1)).add(position));
    }

    private static Set<LookupKey> aliasKeys(String alias) {
        Set<LookupKey> keys = new HashSet<>();
        keys.add(new LookupKey(KeyType.NAME, alias));
        WordUtils.nounForms(alias).forEach(form -> addNounKeys(form, keys));
        IntStream.range(0, alias.length()).filter(i -> startsNumber(alias, i))
                .forEach(i -> keys.add(beforeNumberKey(alias, i)));
        addHeadWordKey(alias, keys);
        return keys;
    }

    private static Set<LookupKey> targetKeys(ResourceSemanticNaming.TargetMatchContext context) {
        Set<LookupKey> keys = new HashSet<>();
        context.targetAliases().forEach(alias -> keys.add(new LookupKey(KeyType.NAME, alias)));
        context.primaryResourceAliases().forEach(alias -> keys.add(new LookupKey(KeyType.NAME, alias)));
        context.targetSingulars().forEach(form -> addNounKeys(form, keys));
        if (context.digitMatchResource() != null) {
            keys.add(beforeNumberKey(context.digitMatchResource(), lengthWithoutTrailingDigits(context.digitMatchResource())));
        }
        if (context.singleWordTargetPrefix() != null) {
            addHeadWordKey(context.singleWordTargetPrefix(), keys);
        }
        return keys;
    }

    private static void addNounKeys(String form, Set<LookupKey> keys) {
        keys.add(new LookupKey(KeyType.NOUN_FORM, form));
        if (form.length() >= MIN_MIDDLE_QUALIFIER_LENGTH) {
            keys.add(new LookupKey(KeyType.NAME_ENDS, form.substring(0, 3) + form.substring(form.length() - 4)));
        }
    }

    private static boolean startsNumber(String text, int position) {
        return Character.isDigit(text.charAt(position)) && (position == 0 || !Character.isDigit(text.charAt(position - 1)));
    }

    private static int lengthWithoutTrailingDigits(String text) {
        int length = text.length();
        while (length > 0 && Character.isDigit(text.charAt(length - 1))) {
            length--;
        }
        return length;
    }

    /**
     * Keeps only the leading characters and the position of the number, because names built from UUID keys contain many numbers.
     */
    private static LookupKey beforeNumberKey(String text, int numberPosition) {
        return new LookupKey(KeyType.BEFORE_NUMBER, text.substring(0, Math.min(3, numberPosition)) + ":" + numberPosition);
    }

    private static void addHeadWordKey(String word, Set<LookupKey> keys) {
        String singular = ResourceSemanticNaming.singular(word);
        if (singular.length() >= MIN_HEAD_WORD_LENGTH) {
            keys.add(new LookupKey(KeyType.HEAD_WORD, singular.substring(0, MIN_HEAD_WORD_LENGTH)));
        }
    }

    /**
     * The stored aliases related to a target field.
     */
    static final class Matcher {
        private final ResourceSemanticNaming.TargetMatchContext context;
        private final Set<LookupKey> keys;
        private final Map<String, ResourceSemanticNaming.NameMatch> matches = new HashMap<>();
        private int checkedAliases;

        private Matcher(ResourceSemanticNaming.TargetMatchContext context) {
            this.context = context;
            this.keys = targetKeys(context);
        }

        ResourceSemanticNaming.TargetMatchContext context() {
            return context;
        }

        Set<String> matchingAliases() {
            return matches.keySet();
        }

        ResourceSemanticNaming.NameMatch match(StoredValue value) {
            ResourceSemanticNaming.NameMatch valueMatch = ResourceSemanticNaming.NameMatch.NONE;
            for (String alias : value.aliases()) {
                ResourceSemanticNaming.NameMatch aliasMatch = matches.get(alias);
                if (aliasMatch != null) {
                    valueMatch = valueMatch.combine(aliasMatch);
                }
            }
            return valueMatch;
        }

        private void includeNewAliases(AliasMatcherIndex index) {
            if (checkedAliases == index.aliases.size()) {
                return;
            }
            keys.stream().map(index.positionsByKey::get).filter(Objects::nonNull)
                    .forEach(positions -> includeNewAliases(positions, index.aliases));
            checkedAliases = index.aliases.size();
        }

        private ResourceSemanticNaming.NameMatch matchAlias(String alias) {
            ResourceSemanticNaming.NameMatch match = ResourceSemanticNaming.matchAlias(alias, context);
            return match.similarity() > 0 || match.targetSingular() ? match : null;
        }

        private void includeNewAliases(List<Integer> positions, List<String> aliases) {
            for (int i = positions.size() - 1; i >= 0 && positions.get(i) >= checkedAliases; i--) {
                matches.computeIfAbsent(aliases.get(positions.get(i)), this::matchAlias);
            }
        }
    }
}
