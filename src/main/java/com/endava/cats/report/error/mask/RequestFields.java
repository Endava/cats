package com.endava.cats.report.error.mask;

import com.endava.cats.model.ErrorSignature.Field;
import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.util.WordUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Identifies request names in error text. Delimiters disambiguate repeated words, never the meaning of a field. */
final class RequestFields {
    private static final Pattern NAME = Pattern.compile("[\\p{L}_$][\\p{L}\\p{M}\\p{N}_$-]{0,63}");
    private static final Pattern ASCII = Pattern.compile("[a-zA-Z0-9_$-]+");
    private static final Pattern LOCATION = Pattern.compile("[\\p{L}\\p{M}\\p{N}_$.-]+");
    private static final Pattern ARRAY_INDEX = Pattern.compile("\\[(?:NUM|LIST|\\d*)]");
    private static final Pattern BRACKET_FIELD = Pattern.compile("\\[([\\p{L}_$][\\p{L}\\p{M}\\p{N}_$-]*)]");
    private static final Set<String> WRAPPERS = Set.of("''", "\"\"", "[]", "``", "“”", "‘’", "«»");
    private static final Pattern SEPARATORS = Pattern.compile("[_-]");
    private static final Pattern PUNCTUATION = Pattern.compile("[.:;,!?]$");

    private RequestFields() {
    }

    /** Keep single bracketed names available for the same analysis as other field mentions. */
    static String bracketed(String text, RequestVocabulary vocabulary) {
        String name = text.substring(1, text.length() - 1);
        // A hierarchy such as [Size.bean.name,Size.name,Size] carries the validation code.
        String code = name.substring(name.lastIndexOf(',') + 1).strip();
        if (NAME.matcher(code).matches() && name.startsWith(code + ".")) {
            return "'" + code + "'";
        }
        return vocabulary.singleMutation() && targetOf(name, vocabulary) != null ? text : "[LIST]";
    }

    /** A location needs a delimiter. A word repeated in the explanation may be part of the rule itself. */
    static List<String> maskLocations(List<String> tokens, RequestVocabulary vocabulary) {
        if (tokens.isEmpty() || vocabulary.fieldNames().isEmpty()) {
            return tokens;
        }
        String first = tokens.getFirst();
        boolean colon = first.endsWith(":");
        if (!colon && (tokens.size() < 2 || !tokens.get(1).equals("-"))) {
            return tokens;
        }
        String core = colon ? first.substring(0, first.length() - 1) : first;
        String name = normalizeLocation(wrappedCore(core) ? core.substring(1, core.length() - 1) : core);
        if (!LOCATION.matcher(name).matches() || !isSentField(leaf(name), vocabulary)) {
            return tokens;
        }
        var masked = new ArrayList<>(tokens);
        masked.set(0, colon ? ErrorSignatureMasker.FIELD + ":" : ErrorSignatureMasker.FIELD);
        return List.copyOf(masked);
    }

    // Frameworks such as ASP.NET report the C# property name for a camelCase JSON field. Fuzzed keys with invisible
    // characters must not match, otherwise identical responses would depend on an incidental request key.
    private static boolean isSentField(String name, RequestVocabulary vocabulary) {
        String spelling = spelling(name);
        return vocabulary.fieldNames().contains(name)
                || vocabulary.fieldNames().stream().map(RequestFields::spelling).anyMatch(spelling::equals);
    }

    private static String spelling(String name) {
        return SEPARATORS.matcher(name).replaceAll("").toLowerCase(Locale.ROOT);
    }

    private static String normalizeLocation(String location) {
        String withoutIndices = ARRAY_INDEX.matcher(location).replaceAll("");
        return BRACKET_FIELD.matcher(withoutIndices).replaceAll(".$1");
    }

    private static String leaf(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    /** A located message can still repeat the field name as its subject, e.g. {@code Email: The Email field is required}. */
    static Field candidate(List<String> tokens, RequestVocabulary vocabulary) {
        if (!vocabulary.singleMutation() || vocabulary.mutatedFieldNames().isEmpty()) {
            return null;
        }
        return mention(tokens, vocabulary);
    }

    /**
     * Finds the mutated target named by each message of a test that changed several targets. Template mining only
     * uses a mention when tests that changed one target already established the same message pattern.
     *
     * @param tokens     the masked tokens, messages separated by a trailing {@code ;}
     * @param vocabulary the request vocabulary
     * @return the mentions, with token indices of the whole signature
     */
    static List<Field> mentions(List<String> tokens, RequestVocabulary vocabulary) {
        if (vocabulary.singleMutation() || vocabulary.mutatedFieldNames().isEmpty()) {
            return List.of();
        }
        return MessageParts.of(tokens).stream().map(part -> mentionIn(tokens, part, vocabulary)).flatMap(Optional::stream).toList();
    }

    private static Optional<Field> mentionIn(List<String> tokens, MessageParts.Part part, RequestVocabulary vocabulary) {
        return Optional.ofNullable(mention(tokens.subList(part.start(), part.end()), vocabulary))
                .filter(field -> field.replacement() != null)
                .map(field -> new Field(field.name(), part.start() + field.index(), field.replacement()));
    }

    private static Field mention(List<String> tokens, RequestVocabulary vocabulary) {
        if (tokens.size() < 2) {
            return null;
        }
        List<Field> hits = IntStream.range(0, tokens.size()).mapToObj(i -> match(tokens.get(i), i, vocabulary))
                .filter(Objects::nonNull).toList();
        return single(hits, tokens).map(hit -> hasContext(tokens, hit.index()) ? hit : new Field(hit.name(), hit.index(), null))
                .orElse(null);
    }

    // Delimiters break ties. Otherwise the first of several mentions of the same target is the subject.
    private static Optional<Field> single(List<Field> hits, List<String> tokens) {
        if (hits.size() == 1) {
            return Optional.of(hits.getFirst());
        }
        List<Field> wrappedHits = hits.stream().filter(hit -> wrapped(tokens.get(hit.index()))).toList();
        if (wrappedHits.size() == 1) {
            return Optional.of(wrappedHits.getFirst());
        }
        boolean sameTarget = hits.stream().map(Field::name).distinct().count() == 1;
        return sameTarget ? Optional.of(hits.getFirst()) : Optional.empty();
    }

    private static boolean hasContext(List<String> tokens, int field) {
        if (tokens.size() == 2 && field == 1 && tokens.getFirst().endsWith(":")) {
            return false;
        }
        return IntStream.range(0, tokens.size()).filter(i -> i != field).mapToObj(tokens::get)
                .filter(token -> !QuotedFragments.isPlaceholder(token) && !wrapped(token))
                .anyMatch(token -> token.codePoints().anyMatch(Character::isLetter));
    }

    private static Field match(String token, int index, RequestVocabulary vocabulary) {
        String core = PUNCTUATION.matcher(token).replaceFirst("");
        String name = wrappedCore(core) ? core.substring(1, core.length() - 1) : core;
        // A qualified name needs an exact path match. A leaf or an alias could also be a code expression.
        if (!isRequestName(name, vocabulary) || QuotedFragments.isPlaceholder(name)) {
            return null;
        }
        String target = targetOf(name, vocabulary);
        return target == null ? null : new Field(target, index, ErrorSignatureMasker.FIELD + token.substring(core.length()));
    }

    private static boolean isRequestName(String name, RequestVocabulary vocabulary) {
        return NAME.matcher(name).matches() || (name.contains(".") && name.length() <= 200
                && vocabulary.mutatedFieldNames().contains(name) && LOCATION.matcher(name).matches());
    }

    private static boolean wrapped(String token) {
        return wrappedCore(PUNCTUATION.matcher(token).replaceFirst(""));
    }

    private static boolean wrappedCore(String core) {
        return core.length() >= 2 && WRAPPERS.contains("" + core.charAt(0) + core.charAt(core.length() - 1));
    }

    private static String targetOf(String name, RequestVocabulary vocabulary) {
        if (vocabulary.mutatedFieldNames().contains(name)) {
            return name;
        }
        if (!ASCII.matcher(name).matches()) {
            return null;
        }
        String normalized = WordUtils.normalizeAlphaNumeric(name);
        if (normalized.isEmpty() || vocabulary.fieldNames().stream()
                .filter(field -> normalized.equals(WordUtils.normalizeAlphaNumeric(field))).limit(2).count() != 1) {
            return null;
        }
        return vocabulary.mutatedFieldNames().stream().filter(field -> ASCII.matcher(field).matches())
                .filter(field -> normalized.equals(WordUtils.normalizeAlphaNumeric(field))).findFirst().orElse(null);
    }
}
