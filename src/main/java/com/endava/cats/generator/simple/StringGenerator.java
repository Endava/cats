package com.endava.cats.generator.simple;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.github.curiousoddman.rgxgen.RgxGen;
import com.github.curiousoddman.rgxgen.config.RgxGenOption;
import com.github.curiousoddman.rgxgen.config.RgxGenProperties;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;
import org.cornutum.regexpgen.RegExpGen;
import org.cornutum.regexpgen.RegExpGenBuilder;
import org.cornutum.regexpgen.js.Provider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Function;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static com.endava.cats.util.CatsModelUtils.isEmail;
import static com.endava.cats.util.CatsModelUtils.isPassword;
import static com.endava.cats.util.CatsModelUtils.isUri;

/**
 * Generates strings based on different criteria.
 */
public class StringGenerator {
    /**
     * Constant use to prefix certain fuzz values.
     */
    public static final String FUZZ = "fuzz";

    /**
     * Default max length when no maxLength is specified for a schema.
     */
    public static final int DEFAULT_MAX_LENGTH = 4096;

    /**
     * Default alphanumeric pattern.
     */
    public static final String ALPHANUMERIC_PLUS = "[a-zA-Z0-9]+";
    private static final int MAX_ATTEMPTS_GENERATE = 5;
    private static final String ALPHANUMERIC_VALUE = "CatsIsCool";

    private static final Pattern HAS_LENGTH_PATTERN = Pattern.compile("(\\*|\\+|\\?|\\{\\d+(,\\d*)?\\})");
    private static final Pattern SINGLE_CHAR_PATTERN = Pattern.compile("^\\[[^\\]]+\\]$");
    private static final Pattern LENGTH_INLINE_PATTERN = Pattern.compile("(\\^)?(\\[[^]]*]\\{\\d+}|\\(\\[[^]]*]\\{\\d+}\\)\\?)*(\\$)?");

    private static final String ALPHANUMERIC = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final String[] DOMAINS = {"example", "cats", "google", "yahoo"};
    private static final String[] TLDS = {".com", ".net", ".org", ".io"};
    private static final List<String> URI_SCHEMES = List.of("https", "http", "ftp", "file");
    private static final String DEFAULT_URL_SCHEME = "https";
    private static final long REGEX_MATCH_STACK_SIZE = 16L * 1024 * 1024;
    private static final int MAX_CACHED_PATTERNS = 1024;
    /** Text whose only control characters are the ones used by formats with several lines, such as certificates. */
    private static final Pattern LINE_BREAKS_ONLY = Pattern.compile("[\\P{Cntrl}\\r\\n\\t]++");
    private static final Pattern CONTROL_CHARACTER_ESCAPE = Pattern.compile("(?<!\\\\)((?:\\\\\\\\)*)\\\\([nrtf])");
    private static final Map<String, Character> CONTROL_CHARACTERS = Map.of("n", '\n', "r", '\r', "t", '\t', "f", '\f');
    private static final Map<String, Pattern> PATTERN_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, SimplifiedPattern> SIMPLIFIED_PATTERN_CACHE = new ConcurrentHashMap<>();

    private static final List<String> SIMPLE_REGEXES = List.of("[A-Z]+", "[a-z]+", "[A-Za-z]+", "[0-9]+", "[A-Za-z0-9]+", "[A-Z0-9]+", "[a-z0-9]+", "\\w+", "[A-Za-z0-9_\\-#!]");

    /**
     * Represents an empty string.
     */
    public static final String EMPTY = "";

    /**
     * List of random content types that is expected to not be supported via API requests.
     */
    private static final List<String> UNSUPPORTED_MEDIA_TYPES = Arrays.asList("application/java-archive",
            "application/javascript",
            "application/octet-stream",
            "application/ogg",
            "application/pdf",
            "application/xhtml+xml",
            "application/x-shockwave-flash",
            "application/ld+json",
            "application/xml",
            "application/zip",
            "application/x-www-form-urlencoded",
            "image/gif",
            "image/jpeg",
            "image/png",
            "image/tiff",
            "image/vnd.microsoft.icon",
            "image/x-icon",
            "image/vnd.djvu",
            "image/svg+xml",
            "multipart/mixed; boundary=cats",
            "multipart/alternative; boundary=cats",
            "multipart/related; boundary=cats",
            "multipart/form-data; boundary=cats",
            "text/css",
            "text/csv",
            "text/html",
            "text/javascript",
            "text/plain",
            "text/xml");

    private static final org.cornutum.regexpgen.Provider REGEXPGEN_PROVIDER = Provider.forEcmaScript();

    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(StringGenerator.class);
    public static final int DEFAULT_MAX_WHEN_NOT_PRESENT = 256;
    public static final int DEFAULT_MIN_WHEN_NOT_PRESENT = 1;

    private StringGenerator() {
        //ntd
    }

    /**
     * Generates a random alphanumeric string prefixed with string "fuzz"
     *
     * @return a random alphanumeric string
     */
    public static String generateRandomString() {
        return FUZZ + CatsRandom.alphabetic(4);
    }

    /**
     * Repeats the string "fuzz" the number of {@code times}.
     *
     * @param times the number of times to repeat string "fuzz"
     * @return a string of length times * 4
     */
    public static String generateLargeString(int times) {
        return StringUtils.repeat(FUZZ, times);
    }

    /**
     * This method makes sure that the generated size of the string is matching the given length.
     * When patterns have length inside, for example {@code "\\d{6,10}" }, the generated value
     * will have a variable length, in the case of the example between 6 and 10.
     *
     * @param regex  the given  pattern
     * @param length the desired length
     * @return a generated value of exact length provided
     */
    public static String generateExactLength(Schema<?> schema, String regex, int length) {
        if (length <= 0) {
            return EMPTY;
        }

        String stringFromComplexRegex = generateComplexRegex(schema, length);
        if (stringFromComplexRegex != null) {
            return stringFromComplexRegex;
        }

        StringBuilder initialValue = new StringBuilder(StringGenerator.sanitize(generate(regex, length, length)));

        if (initialValue.isEmpty()) {
            return EMPTY;
        }

        if (initialValue.length() < length) {
            char lastChar = initialValue.charAt(initialValue.length() - 1);
            int charsToAdd = length - initialValue.length();
            initialValue.repeat(String.valueOf(lastChar), charsToAdd);
        }

        return initialValue.substring(0, length);
    }

    /**
     * This method generates a random string according to the given input.
     * If the pattern already has length information the min/max will be ignored.
     * <p>
     * It tries to generate a valid value using 3 types of generators in a fallback manner.
     *
     * @param pattern the regex pattern
     * @param min     min length of the generated string
     * @param max     max length of the generated string
     * @return a random string corresponding to the given pattern and min, max restrictions
     */
    public static String generate(String pattern, int min, int max) {
        LOGGER.debug("Generate for pattern {} min {} max {}", pattern, min, max);
        int effectiveMin = min;
        int effectiveMax = max;
        if (isAnchoredSingleChar(pattern) && min <= 1 && (max < 0 || max >= 1)) {
            effectiveMin = 1;
            effectiveMax = 1;
        }
        SimplifiedPattern simplified = simplify(pattern);
        String cleanedPattern = simplified.cleaned();
        String flattenedPattern = simplified.flattened();
        int finalMin = effectiveMin;
        int finalMax = effectiveMax;

        List<Supplier<Optional<String>>> attempts = List.of(
                () -> generateString(pattern, finalMin, finalMax, cleanedPattern, flattenedPattern),
                () -> generateString(cleanedPattern, finalMin, finalMax, cleanedPattern, flattenedPattern),
                () -> generateString(cleanedPattern, finalMin, finalMax, cleanedPattern, cleanedPattern),
                () -> generateString(flattenedPattern, finalMin, finalMax, cleanedPattern, flattenedPattern),
                () -> generateString(flattenedPattern, finalMin, finalMax, flattenedPattern, flattenedPattern)
        );

        return attempts.stream()
                .flatMap(attempt -> attempt.get().stream())
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        String.format("Could not generate a string for pattern %s with min %d and max %d", pattern, min, max)
                ));
    }

    /**
     * Generates a random string based on the given pattern and min/max restrictions.
     * It tries to generate a valid value using 3 types of generators in a fallback manner.
     *
     * @param pattern          the regex pattern
     * @param min              min length of the generated string
     * @param max              max length of the generated string
     * @param cleanedPattern   the cleaned pattern
     * @param flattenedPattern the flattened pattern
     * @return a random string corresponding to the given pattern and min, max restrictions
     */
    private static Optional<String> generateString(String pattern, int min, int max, String cleanedPattern, String flattenedPattern) {
        String valueBasedOnSimpleRegexes = tryGenerateWithSimpleRegexes(pattern, min, max, cleanedPattern);

        if (valueBasedOnSimpleRegexes != null) {
            return Optional.of(valueBasedOnSimpleRegexes);
        }

        GeneratorParams generatorParams = new GeneratorParams(flattenedPattern, min, max, cleanedPattern);

        Optional<String> generatedWithInitialMinMax = callGeneratorsInOrder(generatorParams);
        if (generatedWithInitialMinMax.isPresent()) {
            return generatedWithInitialMinMax;
        }

        if (min == -1 && max == -1) {
            GeneratorParams generatorParamsWithMinMax = new GeneratorParams(flattenedPattern, 1, 300, cleanedPattern);

            Optional<String> generatedWithAdjustedMinMax = callGeneratorsInOrder(generatorParamsWithMinMax);
            if (generatedWithAdjustedMinMax.isPresent()) {
                return generatedWithAdjustedMinMax;
            }
        }

        return Optional.empty();
    }

    /**
     * Calls the generators in a specific order and returns the first successful result.
     *
     * @param generatorParams the generator parameters
     * @return the generated string
     */
    private static Optional<String> callGeneratorsInOrder(GeneratorParams generatorParams) {
        String rgxGeneratedWithMinMax = callGenerateTwice(StringGenerator::generateUsingRgxGenerator, generatorParams);
        if (rgxGeneratedWithMinMax != null) {
            return Optional.of(rgxGeneratedWithMinMax);
        }

        String generatedWithCatsRegexGenerator = callGenerateTwice(StringGenerator::generateUsingCatsRegexGenerator, generatorParams);
        if (generatedWithCatsRegexGenerator != null) {
            return Optional.of(generatedWithCatsRegexGenerator);
        }

        String generatedWithRegexpGen = callGenerateTwice(StringGenerator::generateUsingRegexpGen, generatorParams);
        if (generatedWithRegexpGen != null) {
            return Optional.of(generatedWithRegexpGen);
        }
        return Optional.empty();
    }

    public static String tryGenerateWithSimpleRegexes(String originalPattern, int min, int max, String cleanedPattern) {
        for (String simpleRegex : SIMPLE_REGEXES) {
            String generated = generateUsingRgxGenerator(new GeneratorParams(simpleRegex, min, max, simpleRegex));
            if (matchesPattern(generated, originalPattern) || matchesPattern(generated, cleanedPattern)) {
                LOGGER.debug("Generated value {} with simple regex matches original pattern {}", generated, originalPattern);
                return generated;
            }
        }
        return null;
    }

    public static String callGenerateTwice(Function<GeneratorParams, String> generator, GeneratorParams generatorParams) {
        try {
            String initialVersion = generator.apply(generatorParams);
            if (matchesPattern(initialVersion, generatorParams.originalPattern())) {
                LOGGER.debug("Generated value " + initialVersion + " matched " + generatorParams.originalPattern());
                return initialVersion;
            }
        } catch (Exception _) {
            LOGGER.debug("Generator {} failed #atempt 1", generator.getClass().getSimpleName());
        }
        try {
            String strippedLookarounds = stripLookaroundAssertions(generatorParams.cleanedPattern());
            if (!strippedLookarounds.equals(generatorParams.cleanedPattern())) {
                String generated = generateFromLookaroundStrippedPattern(generator, generatorParams, strippedLookarounds);
                if (generated != null) {
                    return generated;
                }
            }
            String patternWithLookaheadsRemoved = removeLookaheadAssertions(generatorParams.cleanedPattern());
            LOGGER.debug("Pattern with lookaheads removed {}", patternWithLookaheadsRemoved);

            String secondVersion = generator.apply(new GeneratorParams(patternWithLookaheadsRemoved, generatorParams.min, generatorParams.max, generatorParams.originalPattern()));
            if (matchesPattern(secondVersion, generatorParams.originalPattern())) {
                LOGGER.debug("Generated value with lookaheads removed " + secondVersion + " matched " + generatorParams.originalPattern());
                return secondVersion;
            }
        } catch (Exception _) {
            LOGGER.debug("Generator {} failed #atempt 2", generator.getClass().getSimpleName());
        }
        return null;
    }

    private static String generateFromLookaroundStrippedPattern(Function<GeneratorParams, String> generator,
                                                                GeneratorParams params,
                                                                String strippedPattern) {
        List<String> positiveLookaheads = extractPositiveLookaheadAtoms(params.cleanedPattern());
        GeneratorParams strippedParams = new GeneratorParams(strippedPattern, params.min, params.max, strippedPattern);
        for (int attempt = 0; attempt < MAX_ATTEMPTS_GENERATE; attempt++) {
            String candidate = generator.apply(strippedParams);
            if (candidate == null) {
                continue;
            }
            if (matchesPattern(candidate, params.originalPattern())) {
                return candidate;
            }
            String patched = satisfyPositiveLookaheads(candidate, positiveLookaheads);
            if (matchesPattern(patched, params.originalPattern())) {
                return patched;
            }
        }
        return null;
    }

    private static String satisfyPositiveLookaheads(String candidate, List<String> lookaheadAtoms) {
        if (lookaheadAtoms.isEmpty() || candidate.length() < lookaheadAtoms.size()) {
            return candidate;
        }
        StringBuilder builder = new StringBuilder(candidate);
        int replaceIndex = 0;
        for (String atom : lookaheadAtoms) {
            String sample = sampleAtomCharacter(atom);
            if (sample != null && !sample.isEmpty() && replaceIndex < builder.length()) {
                builder.setCharAt(replaceIndex++, sample.charAt(0));
            }
        }
        return builder.toString();
    }

    private static String sampleAtomCharacter(String atom) {
        try {
            return RgxGen.parse(atom).generate(CatsRandom.instance());
        } catch (Exception _) {
            return null;
        }
    }

    static String stripLookaroundAssertions(String regex) {
        if (regex == null || !regex.contains("(?")) {
            return regex;
        }
        List<int[]> spans = findLookaroundSpans(regex, false);
        if (spans.isEmpty()) {
            return regex;
        }
        StringBuilder out = new StringBuilder(regex.length());
        int cursor = 0;
        for (int[] span : spans) {
            out.append(regex, cursor, span[0]);
            cursor = span[1] + 1;
        }
        return out.append(regex, cursor, regex.length()).toString();
    }

    private static List<String> extractPositiveLookaheadAtoms(String regex) {
        if (regex == null || !regex.contains("(?=")) {
            return List.of();
        }
        return findLookaroundSpans(regex, true).stream()
                .map(span -> regex.substring(span[0] + 3, span[1]).replaceFirst("^\\.\\*\\??", ""))
                .filter(StringUtils::isNotEmpty)
                .toList();
    }

    private static List<int[]> findLookaroundSpans(String regex, boolean positiveOnly) {
        List<int[]> spans = new ArrayList<>();
        boolean inCharClass = false;
        int i = 0;
        while (i < regex.length()) {
            char c = regex.charAt(i);
            int next = i + 1;
            if (c == '\\' && i + 1 < regex.length()) {
                next++;
            } else {
                inCharClass = updateCharClassState(c, inCharClass);
                if (!inCharClass && matchesLookaroundStart(regex, i, positiveOnly)) {
                    int end = findMatchingParen(regex, i);
                    if (end > i) {
                        spans.add(new int[]{i, end});
                        next = end + 1;
                    }
                }
            }
            i = next;
        }
        return spans;
    }

    private static boolean updateCharClassState(char c, boolean inCharClass) {
        if (c == '[' && !inCharClass) {
            return true;
        }
        return !(c == ']' && inCharClass) && inCharClass;
    }

    private static boolean matchesLookaroundStart(String regex, int index, boolean positiveOnly) {
        if (positiveOnly) {
            return regex.startsWith("(?=", index);
        }
        return regex.startsWith("(?=", index)
                || regex.startsWith("(?!", index)
                || regex.startsWith("(?<=", index)
                || regex.startsWith("(?<!", index);
    }

    private static int findMatchingParen(String regex, int openIndex) {
        int depth = 0;
        boolean inCharClass = false;
        int i = openIndex;
        while (i < regex.length()) {
            char c = regex.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            inCharClass = updateCharClassState(c, inCharClass);
            if (!inCharClass) {
                depth += c == '(' ? 1 : (c == ')' ? -1 : 0);
                if (depth == 0) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }


    static String generateUsingRegexpGen(GeneratorParams generatorParams) {
        String pattern = generatorParams.cleanedPattern();
        String originalPattern = generatorParams.originalPattern();
        int min = generatorParams.min;
        int max = generatorParams.max;

        RegExpGen generator = RegExpGenBuilder.generateRegExp(REGEXPGEN_PROVIDER).exactly().matching(pattern);

        for (int i = 0; i < MAX_ATTEMPTS_GENERATE; i++) {
            if (min == max) {
                min = 0;
            }
            String generated = generator.generate(CatsRandom.regexpRandomGen(), min, max);
            String cleaned = stripIsoControlChars(generated);

            if (!cleaned.isEmpty() && matchesPattern(cleaned, originalPattern)) {
                LOGGER.debug("Generated using REGEXP {} matches {}", cleaned, pattern);
                return cleaned;
            }
            if (!containsIsoControlChars(generated) && matchesPattern(generated, originalPattern)) {
                LOGGER.debug("Generated using REGEXP {} matches {}", generated, pattern);
                return generated;
            }
        }

        LOGGER.debug("Returning alphanumeric random string using REGEXP");
        return RegExpGenBuilder.generateRegExp(REGEXPGEN_PROVIDER)
                .exactly()
                .matching(ALPHANUMERIC_PLUS)
                .generate(CatsRandom.regexpRandomGen(), min, max);
    }

    private static String generateUsingCatsRegexGenerator(GeneratorParams generatorParams) {
        String pattern = generatorParams.cleanedPattern();
        String originalPattern = generatorParams.originalPattern();
        int min = generatorParams.min;
        int max = generatorParams.max;
        Pattern compiledPattern = compileCachedPattern(pattern);

        for (int i = 0; i < MAX_ATTEMPTS_GENERATE; i++) {
            String secondVersionBase = stripIsoControlChars(generateWithinStack(compiledPattern, min, max));

            if (!secondVersionBase.isEmpty() && matchesPattern(secondVersionBase, originalPattern)) {
                LOGGER.debug("Generated using CATS generator {} and matches {}", secondVersionBase, pattern);
                return secondVersionBase;
            }
            String generatedString = composeString(secondVersionBase, min, max);

            if (!containsIsoControlChars(generatedString) && matchesPattern(generatedString, originalPattern)) {
                LOGGER.debug("Generated using CATS generator {} and matches {}", generatedString, pattern);
                return generatedString;
            }
        }
        throw new IllegalStateException("Could not generate regex ");
    }

    private static String generateWithinStack(Pattern compiledPattern, int min, int max) {
        try {
            return RegexGenerator.generate(compiledPattern, EMPTY, min, max);
        } catch (StackOverflowError _) {
            LOGGER.trace("RegexGenerator.generate() exhausted the stack for {}", compiledPattern);
            return EMPTY;
        }
    }

    private static String generateUsingRgxGenerator(GeneratorParams generatorParams) {
        String escapedPattern = withUnicodeControlCharacters(generatorParams.cleanedPattern());
        try {
            String generatedValue = generateFromRgxGen(RgxGen.parse(escapedPattern), generatorParams);
            if (!isAccepted(generatedValue, generatorParams) && generatorParams.max > 0) {
                String bounded = generateFromRgxGen(parseBoundedRgxGen(escapedPattern, generatorParams.min, generatorParams.max), generatorParams);
                if (isAccepted(bounded, generatorParams)) {
                    generatedValue = bounded;
                }
            }
            LOGGER.debug("Generated using RGX {}", generatedValue);
            return generatedValue;
        } catch (Exception e) {
            LOGGER.debug("RGX generator failed, returning empty.", e);
            return ALPHANUMERIC_VALUE;
        }
    }

    private static String generateFromRgxGen(RgxGen rgxGen, GeneratorParams generatorParams) {
        int attempts = 0;
        String generatedValue;
        String originalPattern = generatorParams.originalPattern();
        int min = generatorParams.min;
        int max = generatorParams.max;
        do {
            generatedValue = rgxGen.generate(CatsRandom.instance());
            String sanitized = stripIsoControlChars(generatedValue);
            if (sanitized.isEmpty() == generatedValue.isEmpty() && isAccepted(sanitized, generatorParams)) {
                return sanitized;
            }
            if (LINE_BREAKS_ONLY.matcher(generatedValue).matches() && isAccepted(generatedValue, generatorParams)) {
                return generatedValue;
            }
            generatedValue = composeString(sanitized, min, max);
            attempts++;
        } while (attempts < MAX_ATTEMPTS_GENERATE && !matchesPattern(generatedValue, originalPattern));
        return generatedValue;
    }

    private static RgxGen parseBoundedRgxGen(String pattern, int min, int max) {
        int effectiveMin = Math.max(1, Math.min(min, max));
        int repetition = Math.min(100, Math.max(effectiveMin, Math.min(max / 3, 10)));
        RgxGenProperties properties = new RgxGenProperties();
        RgxGenOption.INFINITE_PATTERN_REPETITION.setInProperties(properties, repetition);
        return RgxGen.parse(properties, pattern);
    }

    /** The library reads escapes such as {@code \\n} as plain letters. */
    private static String withUnicodeControlCharacters(String pattern) {
        return CONTROL_CHARACTER_ESCAPE.matcher(pattern).replaceAll(escape -> Matcher.quoteReplacement(escape.group(1)
                + "\\u%04X".formatted((int) CONTROL_CHARACTERS.get(escape.group(2)))));
    }

    /**
     * Writes a pattern so that the {@code RgxGen} library reads it like CATS does.
     *
     * @param pattern the pattern declared by a contract
     * @return the pattern without the delimiters of a JavaScript literal and with readable control characters
     */
    public static String toGeneratorPattern(String pattern) {
        return withUnicodeControlCharacters(CatsModelUtils.withoutLiteralDelimiters(pattern));
    }

    private static boolean isAccepted(String value, GeneratorParams params) {
        return matchesLength(params.cleanedPattern(), params.min(), params.max(), value) && matchesPattern(value, params.originalPattern());
    }

    /**
     * Matches a generated value against a pattern while protecting the caller's stack from patterns
     * whose backtracking depth grows with the input size. The larger-stack retry uses the same Java
     * regex engine and therefore preserves the pattern's matching semantics.
     *
     * @param value   the value to match
     * @param pattern the regular expression
     * @return whether the value matches the pattern
     */
    public static boolean matchesPattern(String value, String pattern) {
        Pattern compiled = compileCachedPattern(pattern);
        return matchWithStackRetry(() -> compiled.matcher(value).matches());
    }

    private record SimplifiedPattern(String cleaned, String flattened) {
        private static SimplifiedPattern of(String pattern) {
            String cleaned = RegexCleaner.cleanPattern(pattern);
            return new SimplifiedPattern(cleaned, RegexFlattener.flattenRegex(cleaned));
        }
    }

    private static SimplifiedPattern simplify(String pattern) {
        return computeBounded(SIMPLIFIED_PATTERN_CACHE, pattern, SimplifiedPattern::of);
    }

    private static Pattern compileCachedPattern(String pattern) {
        return computeBounded(PATTERN_CACHE, pattern, CatsModelUtils::compilePattern);
    }

    private static <T> T computeBounded(Map<String, T> cache, String pattern, Function<String, T> producer) {
        T cached = cache.get(pattern);
        if (cached != null) {
            return cached;
        }
        if (cache.size() >= MAX_CACHED_PATTERNS) {
            cache.clear();
        }
        return cache.computeIfAbsent(pattern, producer);
    }

    /**
     * Checks whether any substring matches a JSON Schema pattern.
     *
     * @param value the value to search
     * @param pattern the compiled pattern
     * @return whether the pattern occurs in the value
     */
    public static boolean containsPattern(String value, Pattern pattern) {
        return matchWithStackRetry(() -> pattern.matcher(value).find());
    }

    private static boolean matchWithStackRetry(BooleanSupplier match) {
        try {
            return match.getAsBoolean();
        } catch (StackOverflowError _) {
            LOGGER.debug("Regex matching exhausted the current thread stack; retrying on a larger stack");
            return matchWithLargerStack(match);
        }
    }

    private static boolean matchWithLargerStack(BooleanSupplier operation) {
        FutureTask<Boolean> match = new FutureTask<>(operation::getAsBoolean);
        Thread matcherThread = new Thread(null, match, "cats-regex-matcher", REGEX_MATCH_STACK_SIZE);
        matcherThread.setDaemon(true);
        matcherThread.start();

        try {
            return match.get();
        } catch (InterruptedException _) {
            match.cancel(true);
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof StackOverflowError) {
                LOGGER.debug("Regex matching also exhausted the larger worker stack");
                return false;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Could not match generated value against pattern", cause);
        }
    }

    private static boolean matchesLength(String pattern, int min, int max, String generatedValue) {
        return hasLengthInline(pattern) || isSetOfAlternatives(pattern) || (min <= 0 && max <= 0) || hasLengthBetween(generatedValue, min, max);
    }

    private static boolean hasLengthBetween(String string, int min, int max) {
        return string.length() >= min && string.length() <= max;
    }

    private static boolean isSetOfAlternatives(String regex) {
        try {
            String[] alternatives = regex.split("\\|", -1);

            if (alternatives.length > 1) {
                for (String alternative : alternatives) {
                    Pattern.compile(alternative);
                }
                return true;
            } else {
                return false;
            }
        } catch (PatternSyntaxException _) {
            return false;
        }
    }

    private static boolean hasLengthInline(String pattern) {
        Matcher groupMatcher = LENGTH_INLINE_PATTERN.matcher(pattern);

        return groupMatcher.matches();
    }

    static boolean hasLength(String pattern) {
        Matcher groupMatcher = HAS_LENGTH_PATTERN.matcher(pattern);

        return groupMatcher.find();
    }

    private static boolean containsIsoControlChars(String value) {
        return value != null && value.codePoints().anyMatch(Character::isISOControl);
    }

    private static String stripIsoControlChars(String value) {
        if (!containsIsoControlChars(value)) {
            return value;
        }
        StringBuilder out = new StringBuilder(value.length());
        value.codePoints().filter(cp -> !Character.isISOControl(cp)).forEach(out::appendCodePoint);
        return out.toString();
    }

    static boolean isSingleChar(String pattern) {
        Matcher groupMatcher = SINGLE_CHAR_PATTERN.matcher(pattern);

        return groupMatcher.find();
    }

    static boolean isAnchoredSingleChar(String pattern) {
        return pattern != null && pattern.startsWith("^") && pattern.endsWith("$")
                && isSingleChar(pattern.substring(1, pattern.length() - 1));
    }

    public static String composeString(String initial, int min, int max) {
        if (min <= 0 && max <= 0) {
            return initial;
        }

        if (max < min) {
            max = min;
        }

        StringBuilder trimmed = new StringBuilder(StringUtils.isBlank(initial) ? "a" : initial.trim());

        while (trimmed.length() < min) {
            int substringPosition = Math.clamp(trimmed.length() - 1L, 0, Math.min(trimmed.length() - 1, 4));
            if (substringPosition > 0 && substringPosition < trimmed.length()) {
                trimmed.append(trimmed.substring(substringPosition));
            } else {
                trimmed.append(trimmed);
            }
        }

        if (trimmed.length() > max) {
            int randomReduction = max == min ? 0 : CatsRandom.instance().nextInt(max - min + 1);
            int newLength = max - randomReduction;
            trimmed = new StringBuilder(trimmed.substring(0, newLength));
        }

        return trimmed.toString();
    }

    /**
     * Generates a random right boundary String value. If the maxLength of the associated schema is between {@code Integer.MAX_VALUE - 10}
     * and {@code Integer.MAX_VALUE} (including), the generated String length will be {@code Integer.MAX_VALUE - 2}, which is the maximum length
     * allowed for a char array on most JVMs. If the maxLength is less than
     * {@code Integer.MAX_VALUE - 10}, then the generated value will have maxLength + 10 length. If the Schema has no maxLength
     * defined, it will default to {@code DEFAULT_MAX_LENGTH}.
     *
     * @param schema the associated schema of current fuzzed field
     * @return a random String whose length is bigger than maxLength
     */
    public static String generateRightBoundString(Schema<?> schema) {
        return generateRightBoundString(schema, DEFAULT_MAX_LENGTH);
    }

    /**
     * Generates a random right boundary String value, using {@code defaultMaxLength} when the schema has no
     * explicit {@code maxLength}, enum, or fixed-length format.
     *
     * @param schema           the associated schema of current fuzzed field
     * @param defaultMaxLength fallback length when no boundary is declared on the schema
     * @return a random String whose length is bigger than maxLength
     */
    public static String generateRightBoundString(Schema<?> schema, int defaultMaxLength) {
        long maxLength = getRightBoundaryLength(schema, defaultMaxLength);
        return generate(ALPHANUMERIC_PLUS, (int) maxLength, (int) maxLength);
    }

    /**
     * Generates a string larger than schema's max length. If schema has no maxLength it will default to DEFAULT_MAX_LENGTH.
     *
     * @param schema the OpenAPI schema
     * @return a string larger than Schema's maxLength
     */
    public static long getRightBoundaryLength(Schema<?> schema) {
        return getRightBoundaryLength(schema, DEFAULT_MAX_LENGTH);
    }

    /**
     * Computes the right-boundary length for a schema, falling back to {@code defaultMaxLength} when unconstrained.
     *
     * @param schema           the OpenAPI schema
     * @param defaultMaxLength fallback length when no boundary is declared on the schema
     * @return the target right-boundary string length
     */
    public static long getRightBoundaryLength(Schema<?> schema, int defaultMaxLength) {
        if (schema.getMaxLength() != null) {
            long maxLength = schema.getMaxLength().longValue() + 10;
            return maxLength > Integer.MAX_VALUE ? Integer.MAX_VALUE / 100 : maxLength;
        }
        if (!CatsUtil.isEmpty(schema.getEnum())) {
            int maxEnumLength = schema.getEnum().stream()
                    .filter(Objects::nonNull)
                    .mapToInt(val -> String.valueOf(val).length())
                    .max()
                    .orElse(0);
            return Math.max(maxEnumLength, 1) + 10L;
        }
        Long fixedFormatLength = getFixedFormatRightBoundaryLength(schema);
        return fixedFormatLength != null ? fixedFormatLength : defaultMaxLength;
    }

    private static Long getFixedFormatRightBoundaryLength(Schema<?> schema) {
        if (CatsModelUtils.isDateSchema(schema)) {
            return 20L;
        }
        if (CatsModelUtils.isUUIDSchema(schema)) {
            return 46L;
        }
        if (CatsModelUtils.isDateTimeSchema(schema)) {
            return 45L;
        }
        if ("time".equalsIgnoreCase(schema.getFormat())) {
            return 34L;
        }
        return null;
    }

    /**
     * Generates a string smaller than schema's min length. If schema has no minLength it will default to 0.
     *
     * @param schema the OpenAPI schema
     * @return a string smaller than Schema's minLength
     */
    public static String generateLeftBoundString(Schema<?> schema) {
        if (schema.getEnum() != null) {
            String value = String.valueOf(schema.getEnum().getFirst());
            return CatsRandom.alphanumeric(Math.max(DEFAULT_MIN_WHEN_NOT_PRESENT, value.length()));
        }

        int minLength = schema.getMinLength() != null ? schema.getMinLength() - 1 : 0;

        if (minLength <= 0) {
            return EMPTY;
        }

        return generate(ALPHANUMERIC_PLUS, minLength, minLength);
    }

    /**
     * Generates a random unicode string.
     *
     * @return a random unicode string
     */
    public static String generateRandomUnicode() {
        StringBuilder builder = new StringBuilder(UnicodeGenerator.getBadPayload().length() + 1000);
        builder.append(UnicodeGenerator.getBadPayload());

        int count = 1000;
        while (count > 0) {
            int codePoint = CatsRandom.instance().nextInt(Character.MAX_CODE_POINT + 1);
            int type = Character.getType(codePoint);

            if (!Character.isDefined(codePoint) || type == Character.PRIVATE_USE || type == Character.SURROGATE || type == Character.UNASSIGNED) {
                continue;
            }

            builder.appendCodePoint(codePoint);
            count--;
        }

        return builder.toString();
    }

    /**
     * Generates a string value with size between  minLength and maxLength.
     * If the field is an enum, it will return the first element in the enum.
     *
     * @param property the OpenAPI schema
     * @return a random string with size between minLength and maxLength
     */
    public static String generateValueBasedOnMinMax(Schema<?> property) {
        if (CatsUtil.isNotEmpty(property.getEnum())) {
            return String.valueOf(property.getEnum().getFirst());
        }
        int minLength = property.getMinLength() != null ? property.getMinLength() : DEFAULT_MIN_WHEN_NOT_PRESENT;
        int maxLength = property.getMaxLength() != null
                ? (property.getMaxLength() > DEFAULT_MAX_LENGTH ? Math.max(minLength, DEFAULT_MAX_WHEN_NOT_PRESENT) : property.getMaxLength())
                : DEFAULT_MAX_WHEN_NOT_PRESENT;
        String pattern = StringUtils.isNotBlank(property.getPattern()) ? property.getPattern() : StringGenerator.ALPHANUMERIC_PLUS;
        if (maxLength < minLength) {
            maxLength = minLength;
        }

        String complexRegexGenerated = generateComplexRegex(property, Math.max(1, maxLength));
        if (complexRegexGenerated != null) {
            return complexRegexGenerated;
        }

        return StringGenerator.generate(pattern, minLength, maxLength);
    }

    /**
     * Sanitizes the given input string by removing special Unicode characters.
     *
     * @param input the given string
     * @return a sanitized version of the given string
     */
    public static String sanitize(String input) {
        return input
                .replaceAll("(^[\\p{Z}\\p{C}\\p{So}\\p{M}\\p{Sk}]+)|([\\p{Z}\\p{C}\\p{So}\\p{M}\\p{Sk}]+$)", EMPTY)
                .replaceAll("[\\p{C}\\p{So}\\p{M}\\p{Sk}\r\n]+", EMPTY);
    }

    /**
     * Returns a list of random content types that is expected to not be supported via API requests.
     *
     * @return a list of random content types to be used for fuzzing
     */
    public static List<String> getUnsupportedMediaTypes() {
        return UNSUPPORTED_MEDIA_TYPES;
    }

    /**
     * Removes lookaheads which might cause current generators to fail.
     *
     * @param regex the given regex
     * @return a regex with lookaheads removed
     */
    public static String removeLookaheadAssertions(String regex) {
        regex = regex.replaceAll("\\(\\?=([^)]*)\\)", "($1)");
        regex = regex.replaceAll("\\(\\?!([^)]*)\\)", "");
        regex = regex.replaceAll("\\(\\?<=([^)]*)\\)", "($1)");
        regex = regex.replaceAll("\\(\\?<!([^)]*)\\)", "(^$1)");

        return regex;
    }

    public static String generateFixedLengthEmail(int length) {
        String domain = DOMAINS[CatsRandom.instance().nextInt(DOMAINS.length)];
        String tld = TLDS[CatsRandom.instance().nextInt(TLDS.length)];

        int localPartLength = length - domain.length() - tld.length() - 1; // -1 for '@'

        StringBuilder localPart = new StringBuilder();
        for (int i = 0; i < localPartLength; i++) {
            localPart.append(ALPHANUMERIC.charAt(CatsRandom.instance().nextInt(ALPHANUMERIC.length())));
        }

        return localPart + "@" + domain + tld;
    }

    public static String generateFixedLengthUri(int length) {
        return generateFixedLengthUri(length, null, false);
    }

    public static String generateFixedLengthUri(int length, String pattern, boolean urlOnly) {
        String scheme = resolveScheme(pattern, urlOnly);

        String domain = DOMAINS[CatsRandom.instance().nextInt(DOMAINS.length)];
        String tld = TLDS[CatsRandom.instance().nextInt(TLDS.length)];

        String fixedPart = scheme + "://" + domain + tld;

        int pathLength = length - fixedPart.length();
        if (pathLength <= 0) {
            return fixedPart.substring(0, length);
        }

        StringBuilder path = new StringBuilder();
        path.append("/");
        for (int i = 0; i < pathLength - 1; i++) {
            path.append(ALPHANUMERIC.charAt(CatsRandom.instance().nextInt(ALPHANUMERIC.length())));
        }

        return fixedPart + path;
    }

    private static String resolveScheme(String pattern, boolean urlOnly) {
        if (urlOnly) {
            if (StringUtils.isNotBlank(pattern)
                    && !safeMatches("https://www.test.com", pattern)
                    && safeMatches("http://www.test.com", pattern)) {
                return "http";
            }
            return DEFAULT_URL_SCHEME;
        }
        List<String> matchingSchemes = StringUtils.isBlank(pattern)
                ? URI_SCHEMES
                : URI_SCHEMES.stream()
                        .filter(scheme -> safeMatches(scheme + "://www.test.com", pattern))
                        .toList();
        if (matchingSchemes.isEmpty()) {
            return DEFAULT_URL_SCHEME;
        }
        return matchingSchemes.get(CatsRandom.instance().nextInt(matchingSchemes.size()));
    }

    private static boolean safeMatches(String value, String pattern) {
        try {
            return value.matches(pattern);
        } catch (PatternSyntaxException _) {
            return false;
        }
    }

    /**
     * There are complex regexes which will fail to generate a string of a given length, especially for a fixed and large length.
     * This is particularly true for email addresses and URIs where patterns can be quite complex.
     * Sometimes, for large generated strings, the match of the generated string against the given regex will fail with StackOverflowError.
     * <p>
     * This method tries to generate a string of a given length for such complex regexes. It only supports URIs and emails for now.
     *
     * @param schema the schema
     * @param length the length
     * @return a string of given length matching patterns schema
     */
    private static String generateComplexRegex(Schema<?> schema, int length) {
        if (StringUtils.isBlank(schema.getPattern())) {
            return null;
        }

        String lowerCaseFieldName = Optional.ofNullable(schema.getExtensions()).orElse(Collections.emptyMap()).getOrDefault(CatsModelUtils.X_CATS_FIELD_NAME, "").toString().toLowerCase(Locale.ROOT);
        String pattern = schema.getPattern();
        LOGGER.debug("Checking if the field {} with pattern {} is a complex regex", lowerCaseFieldName, pattern);

        if (isUri(pattern, lowerCaseFieldName)) {
            boolean urlOnly = "url".equalsIgnoreCase(schema.getFormat())
                    || lowerCaseFieldName.endsWith("url")
                    || lowerCaseFieldName.endsWith("link");
            String candidate = generateFixedLengthUri(length, pattern, urlOnly);
            return candidate != null && candidate.length() == length && matchesPattern(candidate, pattern)
                    ? candidate
                    : null;
        }
        if (isEmail(pattern, lowerCaseFieldName)) {
            return generateFixedLengthEmail(length);
        }
        if (isPassword(pattern, lowerCaseFieldName)) {
            return "catsISC00l#" + CatsRandom.ascii(length - 11);
        }

        return null;
    }

    /**
     * A record that holds the parameters for the string generator.
     *
     * @param cleanedPattern  the pattern to check
     * @param min             the minimum length
     * @param max             the maximum length
     * @param originalPattern the original pattern
     */
    public record GeneratorParams(String cleanedPattern, int min, int max, String originalPattern) {
        /**
         * Instantiates a new Generator params.
         *
         * @param cleanedPattern  the pattern
         * @param min             the min
         * @param max             the max
         * @param originalPattern the original pattern
         */
        public GeneratorParams(String cleanedPattern, int min, int max, String originalPattern) {
            this.min = min;
            this.max = max;
            this.originalPattern = inlineLengthIfNeeded(originalPattern, min, max);
            this.cleanedPattern = inlineLengthIfNeeded(cleanedPattern, min, max);
        }

        private String inlineLengthIfNeeded(String pattern, int min, int max) {
            if (isSingleChar(pattern) && (min > 0 || max > 0)) {
                return pattern + "{" + min + "," + max + "}";
            }
            return pattern;
        }
    }
}
