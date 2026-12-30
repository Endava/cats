package com.endava.cats.pool;

import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.WordUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
    private final Map<LookupKey, List<IndexedAlias>> aliasesByKey = new HashMap<>();
    private final Map<MatcherKey, Matcher> matchers = new HashMap<>();
    private int aliasLimit = MAX_ALIASES;

    /**
     * The ways in which an alias might match a target. An alias similar to a target always shares at least one key with it.
     */
    private enum KeyType {
        NAME, NOUN_FORM, NAME_ENDS, BEFORE_NUMBER, HEAD_WORD
    }

    /**
     * @param type     the way in which names sharing this key might match
     * @param text     the part of the name which has to be the same
     * @param nounForm the noun form for which the key was created, which has to be compared when the key is only an approximation
     */
    private record NameKey(KeyType type, String text, String nounForm) {
        private NameKey(KeyType type, String text) {
            this(type, text, null);
        }

        private LookupKey lookupKey() {
            return new LookupKey(type, text);
        }

        /** Sharing the first and last letters is not enough: comparing the forms avoids scoring most of the other aliases. */
        private boolean mightMatch(IndexedAlias alias) {
            return type != KeyType.NAME_ENDS || WordUtils.matchesWithInsertedMiddleQualifier(alias.nounForm(), nounForm);
        }
    }

    private record LookupKey(KeyType type, String text) {
    }

    private record IndexedAlias(int position, String nounForm) {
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
        aliasesByKey.clear();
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
        aliasKeys(alias).forEach(key -> aliasesByKey.computeIfAbsent(key.lookupKey(), _ -> new ArrayList<>(1))
                .add(new IndexedAlias(position, key.nounForm())));
    }

    private static Set<NameKey> aliasKeys(String alias) {
        Set<NameKey> keys = new HashSet<>();
        keys.add(new NameKey(KeyType.NAME, alias));
        WordUtils.nounForms(alias).forEach(form -> addNounKeys(form, keys));
        IntStream.range(0, alias.length()).filter(i -> startsNumber(alias, i))
                .forEach(i -> keys.add(beforeNumberKey(alias, i)));
        addHeadWordKey(alias, keys);
        return keys;
    }

    private static void addNounKeys(String form, Set<NameKey> keys) {
        keys.add(new NameKey(KeyType.NOUN_FORM, form));
        if (form.length() >= MIN_MIDDLE_QUALIFIER_LENGTH) {
            keys.add(new NameKey(KeyType.NAME_ENDS, form.substring(0, 3) + form.substring(form.length() - 4), form));
        }
    }

    private static boolean startsNumber(String text, int position) {
        return Character.isDigit(text.charAt(position)) && (position == 0 || !Character.isDigit(text.charAt(position - 1)));
    }

    /**
     * Keeps only the leading characters and the position of the number, because names built from UUID keys contain many numbers.
     */
    private static NameKey beforeNumberKey(String text, int numberPosition) {
        return new NameKey(KeyType.BEFORE_NUMBER, text.substring(0, Math.min(3, numberPosition)) + ":" + numberPosition);
    }

    private static void addHeadWordKey(String word, Set<NameKey> keys) {
        String singular = ResourceSemanticNaming.singular(word);
        if (singular.length() >= MIN_HEAD_WORD_LENGTH) {
            keys.add(new NameKey(KeyType.HEAD_WORD, singular.substring(0, MIN_HEAD_WORD_LENGTH)));
        }
    }

    /**
     * The stored aliases related to a target field.
     */
    static final class Matcher {
        private final ResourceSemanticNaming.TargetMatchContext context;
        private final Set<NameKey> keys;
        private final Map<String, ResourceSemanticNaming.NameMatch> matches = new HashMap<>();
        private int checkedAliases;

        private Matcher(ResourceSemanticNaming.TargetMatchContext context) {
            this.context = context;
            this.keys = targetKeys(context);
        }

        private static Set<NameKey> targetKeys(ResourceSemanticNaming.TargetMatchContext context) {
            Set<NameKey> keys = new HashSet<>();
            context.targetAliases().forEach(alias -> keys.add(new NameKey(KeyType.NAME, alias)));
            context.primaryResourceAliases().forEach(alias -> keys.add(new NameKey(KeyType.NAME, alias)));
            context.targetSingulars().forEach(form -> addNounKeys(form, keys));
            if (context.digitMatchResource() != null) {
                keys.add(beforeNumberKey(context.digitMatchResource(), lengthWithoutTrailingDigits(context.digitMatchResource())));
            }
            if (context.singleWordTargetPrefix() != null) {
                addHeadWordKey(context.singleWordTargetPrefix(), keys);
            }
            return keys;
        }

        private static int lengthWithoutTrailingDigits(String text) {
            int length = text.length();
            while (length > 0 && Character.isDigit(text.charAt(length - 1))) {
                length--;
            }
            return length;
        }

        ResourceSemanticNaming.TargetMatchContext context() {
            return context;
        }

        Set<String> matchingAliases() {
            return matches.keySet();
        }

        ResourceSemanticNaming.NameMatch match(StoredValue value) {
            ResourceSemanticNaming.NameMatch valueMatch = ResourceSemanticNaming.NameMatch.NONE;
            Set<String> candidates = matches.size() < value.aliases().size() ? matches.keySet() : value.aliases();
            for (String alias : candidates) {
                ResourceSemanticNaming.NameMatch aliasMatch = matches.get(alias);
                if (aliasMatch != null && value.aliases().contains(alias)) {
                    valueMatch = valueMatch.combine(aliasMatch);
                }
            }
            return valueMatch;
        }

        private void includeNewAliases(AliasMatcherIndex index) {
            if (checkedAliases == index.aliases.size()) {
                return;
            }
            for (NameKey key : keys) {
                includeNewAliases(key, index.aliasesByKey.getOrDefault(key.lookupKey(), List.of()), index.aliases);
            }
            checkedAliases = index.aliases.size();
        }

        private ResourceSemanticNaming.NameMatch matchAlias(String alias) {
            ResourceSemanticNaming.NameMatch match = ResourceSemanticNaming.matchAlias(alias, context);
            return match.similarity() > 0 || match.targetSingular() ? match : null;
        }

        private void includeNewAliases(NameKey key, List<IndexedAlias> candidates, List<String> aliases) {
            for (int i = candidates.size() - 1; i >= 0 && candidates.get(i).position() >= checkedAliases; i--) {
                String alias = aliases.get(candidates.get(i).position());
                if (!matches.containsKey(alias) && key.mightMatch(candidates.get(i))) {
                    matches.computeIfAbsent(alias, this::matchAlias);
                }
            }
        }
    }
}
