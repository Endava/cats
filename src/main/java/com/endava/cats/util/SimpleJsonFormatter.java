package com.endava.cats.util;

/**
 * Simple utility class to format JSON strings.
 * It provides methods to check if a string looks like JSON and to format it with indentation.
 */
public abstract class SimpleJsonFormatter {
    private static final int MAX_INDENT_LEVEL = 32;
    private static final String INDENT = "  ";

    private SimpleJsonFormatter() {
        // Utility class, no instantiation allowed
    }

    private static boolean looksLikeJson(String str) {
        String trimmed = str.trim();
        return trimmed.startsWith("{") || trimmed.startsWith("[");
    }

    private static String formatJsonString(String jsonStr) {
        StringBuilder formatted = new StringBuilder();
        int indentLevel = 0;
        boolean inString = false;
        boolean escapeNext = false;

        for (int i = 0; i < jsonStr.length(); i++) {
            char currentChar = jsonStr.charAt(i);
            char prevChar = i > 0 ? jsonStr.charAt(i - 1) : '\0';
            char nextChar = i < jsonStr.length() - 1 ? jsonStr.charAt(i + 1) : '\0';

            if (escapeNext) {
                formatted.append(currentChar);
                escapeNext = false;
                continue;
            }

            if (currentChar == '\\' && inString) {
                formatted.append(currentChar);
                escapeNext = true;
                continue;
            }

            if (currentChar == '"' && prevChar != '\\') {
                inString = !inString;
            }

            if (!inString) {
                switch (currentChar) {
                    case '{', '[' -> {
                        formatted.append(currentChar);
                        indentLevel++;
                        if (nextChar != '}' && nextChar != ']') {
                            breakLine(formatted, indentLevel, indentLevel);
                        }
                    }
                    case '}', ']' -> {
                        if (prevChar != '{' && prevChar != '[' && prevChar != '\n') {
                            breakLine(formatted, indentLevel, indentLevel - 1);
                        }
                        indentLevel--;
                        formatted.append(currentChar);
                    }
                    case ',' -> {
                        formatted.append(currentChar);
                        if (nextChar != '\n') {
                            breakLine(formatted, indentLevel, indentLevel);
                        }
                    }
                    case ':' -> formatted.append(currentChar).append(' ');
                    case ' ', '\t', '\n', '\r' -> {
                        // Skip whitespace outside strings
                    }
                    default -> formatted.append(currentChar);
                }
            } else {
                formatted.append(currentChar);
            }
        }

        return formatted.toString();
    }


    /**
     * Formats a JSON string if it looks like JSON.
     *
     * @param input the input string to format
     * @return the formatted JSON string or the original string if it does not look like JSON
     */
    public static String formatJson(String input) {
        if (input == null || input.trim().isEmpty()) {
            return input;
        }

        if (looksLikeJson(input)) {
            return formatJsonString(input);
        } else {
            return input;
        }
    }

    /**
     * Checks if a JSON string is nested deeper than the levels which get their own indentation.
     *
     * @param json the JSON string to check
     * @return {@code true} if at least one object or array is nested below the indentation limit
     */
    public static boolean isNestedBeyondIndentLimit(String json) {
        if (json == null) {
            return false;
        }
        int level = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < json.length() && level <= MAX_INDENT_LEVEL; i++) {
            char current = json.charAt(i);
            if (inString) {
                inString = escaped || current != '"';
                escaped = !escaped && current == '\\';
            } else if (current == '"') {
                inString = true;
            } else {
                level += nestingChange(current);
            }
        }
        return level > MAX_INDENT_LEVEL;
    }

    private static int nestingChange(char current) {
        return switch (current) {
            case '{', '[' -> 1;
            case '}', ']' -> -1;
            default -> 0;
        };
    }

    /**
     * Content nested below the limit stays on one line, otherwise indentation grows quadratically with the nesting depth.
     */
    private static void breakLine(StringBuilder formatted, int contentLevel, int indentLevel) {
        if (contentLevel <= MAX_INDENT_LEVEL) {
            formatted.append('\n').repeat(INDENT, Math.max(0, indentLevel));
        }
    }
}
