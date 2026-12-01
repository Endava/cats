package com.endava.cats;

import picocli.CommandLine;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Silently rewrites kebab-case long CLI options (e.g. {@code --skip-fuzzers}, {@code --export-refdata},
 * {@code --no-strict-types}) to their canonical camelCase names registered on the active Picocli command,
 * leaving {@code --help}, shell completions, short flags, option values, and tokens after {@code --} untouched.
 */
final class KebabCaseOptionNormalizer {
    private static final String LONG_PREFIX = "--";
    private static final String NEGATED_PREFIX = "--no-";

    private KebabCaseOptionNormalizer() {
    }

    static String[] normalize(CommandLine root, String... args) {
        if (root == null || args == null || args.length == 0) {
            return args;
        }
        return new NormalizerState(root).normalizeAll(args);
    }

    private static final class NormalizerState {
        private CommandLine activeCommand;
        private OptionLookup lookup;
        private boolean afterEndOfOptions;
        private int skipValues;

        private NormalizerState(CommandLine root) {
            this.activeCommand = root;
            this.lookup = buildLookup(root);
        }

        private String[] normalizeAll(String[] args) {
            String[] normalized = new String[args.length];
            for (int i = 0; i < args.length; i++) {
                normalized[i] = processToken(args[i]);
            }
            return normalized;
        }

        private String processToken(String token) {
            if (afterEndOfOptions || token == null) {
                return token;
            }
            if (skipValues > 0) {
                skipValues--;
                return token;
            }
            if (LONG_PREFIX.equals(token)) {
                afterEndOfOptions = true;
                return token;
            }
            if (!token.startsWith("-")) {
                maybeEnterSubcommand(token);
                return token;
            }
            String rewritten = rewriteToken(token, lookup);
            skipValues = consumedValueCount(activeCommand, rewritten);
            return rewritten;
        }

        private void maybeEnterSubcommand(String token) {
            resolveSubcommand(activeCommand, token).ifPresent(subcommand -> {
                activeCommand = subcommand;
                lookup = buildLookup(subcommand);
            });
        }

        private static Optional<CommandLine> resolveSubcommand(CommandLine parent, String token) {
            if (token.isEmpty() || parent.getSubcommands().isEmpty()) {
                return Optional.empty();
            }
            CommandLine exact = parent.getSubcommands().get(token);
            if (exact != null) {
                return Optional.of(exact);
            }
            if (!parent.isAbbreviatedSubcommandsAllowed()) {
                return Optional.empty();
            }
            List<CommandLine> matches = parent.getSubcommands().entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith(token))
                    .map(Map.Entry::getValue)
                    .distinct()
                    .toList();
            return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
        }

        private static OptionLookup buildLookup(CommandLine command) {
            Map<String, String> positive = new HashMap<>();
            Map<String, String> negated = new HashMap<>();
            for (CommandLine.Model.OptionSpec option : command.getCommandSpec().options()) {
                registerOptionNames(option, positive, negated);
            }
            return new OptionLookup(Map.copyOf(positive), Map.copyOf(negated));
        }

        private static void registerOptionNames(CommandLine.Model.OptionSpec option,
                                                Map<String, String> positive, Map<String, String> negated) {
            for (String name : option.names()) {
                if (name.startsWith(LONG_PREFIX)) {
                    String stripped = name.substring(LONG_PREFIX.length());
                    String key = normalizeKey(stripped);
                    positive.putIfAbsent(key, name);
                    if (option.negatable()) {
                        negated.putIfAbsent(key, NEGATED_PREFIX + stripped);
                    }
                }
            }
        }

        private static String rewriteToken(String token, OptionLookup lookup) {
            if (!token.startsWith(LONG_PREFIX) || token.length() <= LONG_PREFIX.length()) {
                return token;
            }
            int eqIndex = token.indexOf('=');
            String optionName = eqIndex >= 0 ? token.substring(0, eqIndex) : token;
            if (!optionName.substring(LONG_PREFIX.length()).contains("-")) {
                return token;
            }
            String canonical = lookup.resolve(optionName);
            if (canonical == null) {
                return token;
            }
            return eqIndex >= 0 ? canonical + token.substring(eqIndex) : canonical;
        }

        private static int consumedValueCount(CommandLine command, String resolvedToken) {
            if (resolvedToken == null || !resolvedToken.startsWith("-") || resolvedToken.contains("=")) {
                return 0;
            }
            CommandLine.Model.OptionSpec option = command.getCommandSpec().findOption(resolvedToken);
            return option != null ? option.arity().min() : 0;
        }
    }

    private static String normalizeKey(String rawName) {
        return rawName.replace("-", "").toLowerCase(Locale.ROOT);
    }

    private record OptionLookup(Map<String, String> positive, Map<String, String> negated) {
        String resolve(String optionName) {
            String direct = positive.get(normalizeKey(optionName.substring(LONG_PREFIX.length())));
            if (direct != null) {
                return direct;
            }
            if (optionName.toLowerCase(Locale.ROOT).startsWith(NEGATED_PREFIX)) {
                return negated.get(normalizeKey(optionName.substring(NEGATED_PREFIX.length())));
            }
            return null;
        }
    }
}
