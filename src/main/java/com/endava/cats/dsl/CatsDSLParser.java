package com.endava.cats.dsl;

import com.endava.cats.dsl.api.Parser;
import com.endava.cats.dsl.impl.AuthScriptProviderParser;
import com.endava.cats.dsl.impl.ContextExpressionParser;
import com.endava.cats.dsl.impl.EnvVariableParser;
import com.endava.cats.dsl.impl.NoOpParser;
import com.endava.cats.dsl.impl.ShorthandFunctionParser;

import java.util.Map;

/**
 * Allows parsing of different types of dynamic values through different parsers.
 */
public class CatsDSLParser {
    private static final Parser DEFAULT_PARSER = new NoOpParser();
    private static final Parser CONTEXT_PARSER = new ContextExpressionParser();
    private static final Map<String, Parser> PARSERS = Map.of(
            "$$", new EnvVariableParser(),
            "$request", CONTEXT_PARSER,
            "$path", CONTEXT_PARSER,
            "${", CONTEXT_PARSER,
            "auth_script", new AuthScriptProviderParser(),
            "#(", new ShorthandFunctionParser());

    private CatsDSLParser() {
        //ntd
    }

    /**
     * Gets the appropriate parser based on the {@code valueFromFile} and runs it against the given payload.
     * If no Parser is found, it will default to {@link NoOpParser}.
     *
     * @param valueFromFile the expression retrieved from the CATS files
     * @param context       a given context: JSON request or response, a Map of values
     * @return the result after the appropriate parser runs
     */
    public static String parseAndGetResult(String valueFromFile, Map<String, String> context) {
        if (valueFromFile == null) {
            return null;
        }
        return resolveParser(valueFromFile).parse(valueFromFile, context);
    }

    private static Parser resolveParser(String value) {
        return PARSERS.entrySet()
                .stream()
                .filter(entry -> value.startsWith(entry.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElseGet(() -> value.contains("${") ? CONTEXT_PARSER : DEFAULT_PARSER);
    }
}
