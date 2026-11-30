package com.endava.cats.config;

import picocli.CommandLine;

import java.util.Map;

/**
 * Picocli {@link CommandLine.IDefaultValueProvider} backed by a parsed {@link CatsProjectConfig}.
 * <p>
 * Looks up option defaults first in the owning subcommand's block (e.g. {@code lint:}), then in
 * {@code rootOptionDefaults} (top-level {@code contract}, {@code server}, {@code profile},
 * {@code options}, and {@code qualityGate}).
 */
public class CatsConfigDefaultProvider implements CommandLine.IDefaultValueProvider {
    private static final String LONG_OPTION_PREFIX = "--";

    private final CatsProjectConfig config;

    public CatsConfigDefaultProvider(CatsProjectConfig config) {
        this.config = config != null ? config : CatsProjectConfig.empty();
    }

    @Override
    public String defaultValue(CommandLine.Model.ArgSpec argSpec) {
        if (argSpec == null || !argSpec.isOption()) {
            return null;
        }
        CommandLine.Model.OptionSpec optionSpec = (CommandLine.Model.OptionSpec) argSpec;
        String commandName = optionSpec.command() != null ? optionSpec.command().name() : "";
        Map<String, String> subcommandDefaults = config.subcommandOptionDefaults().getOrDefault(commandName, Map.of());
        String subcommandValue = findMatchingOption(optionSpec, subcommandDefaults);
        if (subcommandValue != null) {
            return subcommandValue;
        }
        return findMatchingOption(optionSpec, config.rootOptionDefaults());
    }

    private static String findMatchingOption(CommandLine.Model.OptionSpec optionSpec, Map<String, String> defaults) {
        if (defaults.isEmpty()) {
            return null;
        }
        for (String name : optionSpec.names()) {
            if (name.startsWith(LONG_OPTION_PREFIX)) {
                String value = defaults.get(name.substring(LONG_OPTION_PREFIX.length()));
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }
}
