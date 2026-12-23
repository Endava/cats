package com.endava.cats.generator.simple;

import com.endava.cats.util.CatsRandom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates strings based on regexes.
 */
public class RegexGenerator {
    /**
     * Represents the string "DEFAULT_CATS"
     */
    public static final String DEFAULT = "DEFAULT_CATS";
    private static final int MAX_ITERATIONS = 10;
    /**
     * Characters the regex engine may read for one generated value. A limit on work rather than on time stops slow
     * patterns at the same point on every run, so a seed gives the same values regardless of the machine load.
     */
    private static final int MAX_CHARACTERS_READ = 20_000_000;

    private RegexGenerator() {
        //ntd
    }

    /**
     * Generates a string based on the specified pattern, prefix, minimum, and maximum length.
     *
     * @param pattern The pattern to generate the string.
     * @param prefix  The prefix to prepend to the generated string.
     * @param min     The minimum length of the generated string.
     * @param max     The maximum length of the generated string.
     * @return The generated string based on the given pattern, prefix, minimum, and maximum length.
     * If the generated string is equal to the default value and the number of iterations
     * is within the maximum limit, it retries generating the string.
     * @throws IllegalStateException if the pattern needs too much work
     */
    public static String generate(Pattern pattern, String prefix, int min, int max) {
        ReadLimit limit = new ReadLimit(MAX_CHARACTERS_READ);
        String result = generateString(pattern, limit.on(prefix), min, max);
        int iterations = 0;
        while (result.equalsIgnoreCase(DEFAULT) && iterations < MAX_ITERATIONS) {
            result = generateString(pattern, limit.on(prefix), min, max);
            iterations++;
        }

        return result;
    }

    private static String generateString(Pattern pattern, LimitedText prefix, int min, int max) {
        if (min <= 0 && max >= 0 && pattern.matcher(prefix).matches())
            return prefix.toString();
        if (max <= 0) {
            return DEFAULT;
        }
        List<Character> candidates = new ArrayList<>();
        generateCandidates(candidates, pattern, prefix);
        Collections.shuffle(candidates, CatsRandom.instance());
        return verifyAndReturn(pattern, prefix, min, max, candidates);
    }

    private static void generateCandidates(List<Character> candidates, Pattern p, LimitedText prefix) {
        for (char c = 0; c <= 255; c++) {
            Matcher m = p.matcher(prefix.plus(c));
            if (m.matches() || m.hitEnd()) {
                candidates.add(c);
            }
        }
    }

    private static String verifyAndReturn(Pattern p, LimitedText prefix, int min, int max, List<Character> candidates) {
        for (char candidate : candidates) {
            String match = generateString(p, prefix.plus(candidate), min - 1, max - 1);
            if (match != null) {
                return match;
            }
        }
        return DEFAULT;
    }

    private static final class ReadLimit {
        private int remaining;

        private ReadLimit(int remaining) {
            this.remaining = remaining;
        }

        private LimitedText on(String text) {
            return new LimitedText(text, this);
        }

        private void read() {
            if (--remaining < 0) {
                throw new IllegalStateException("Pattern needs too much work to generate a value");
            }
        }
    }

    private record LimitedText(String text, ReadLimit limit) implements CharSequence {
        private LimitedText plus(char next) {
            return new LimitedText(text + next, limit);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public char charAt(int index) {
            limit.read();
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new LimitedText(text.substring(start, end), limit);
        }

        @Override
        public String toString() {
            return text;
        }
    }
}
