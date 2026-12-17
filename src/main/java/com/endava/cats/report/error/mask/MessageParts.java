package com.endava.cats.report.error.mask;

import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The messages of a masked signature. The masker joins distinct messages with {@code "; "}, so every message but the
 * last ends with a token carrying a trailing {@code ;}.
 */
public final class MessageParts {
    private static final String SEPARATOR = ";";
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private MessageParts() {
    }

    /**
     * A message as a token range.
     *
     * @param start the index of its first token
     * @param end   the index after its last token
     */
    public record Part(int start, int end) {
    }

    /**
     * Splits the tokens of a signature into its messages.
     *
     * @param tokens the masked tokens
     * @return the message ranges, in order
     */
    public static List<Part> of(List<String> tokens) {
        List<Integer> ends = Stream.concat(IntStream.range(0, tokens.size() - 1)
                .filter(index -> tokens.get(index).endsWith(SEPARATOR)).map(index -> index + 1).boxed(), Stream.of(tokens.size()))
                .toList();
        return IntStream.range(0, ends.size()).mapToObj(index -> new Part(index == 0 ? 0 : ends.get(index - 1), ends.get(index)))
                .filter(part -> part.end() > part.start()).toList();
    }

    /**
     * Returns the text of one message without its separator.
     *
     * @param tokens the tokens of the message
     * @return the message text
     */
    public static String text(List<String> tokens) {
        String text = String.join(" ", tokens);
        return text.endsWith(SEPARATOR) ? text.substring(0, text.length() - 1) : text;
    }

    /**
     * Joins messages the way the masker does: distinct, sorted, separated by {@code "; "}.
     *
     * @param messages the message texts
     * @param maxTokens the maximum number of tokens
     * @return the tokens
     */
    public static List<String> join(Collection<String> messages, int maxTokens) {
        String joined = String.join(SEPARATOR + " ", messages.stream().distinct().sorted().toList());
        return WHITESPACE.splitAsStream(joined).filter(token -> !token.isEmpty()).limit(maxTokens).toList();
    }
}
