package com.endava.cats.command;

import com.endava.cats.config.CatsConfigDefaultProvider;
import com.endava.cats.util.AnsiUtils;
import picocli.CommandLine;

import java.util.Optional;

/**
 * Styles configuration values printed in verbose mode so only what the user changed stands out: values of options
 * supplied on the command line or through {@code cats.yml} are bold yellow, built-in defaults are dimmed, and derived
 * facts (counts, resolved files, seeds) are bold.
 */
final class ConfigValueStyler {
    private final CommandLine.Model.CommandSpec spec;

    ConfigValueStyler(CommandLine.Model.CommandSpec spec) {
        this.spec = spec;
    }

    /**
     * Styles the value of the given option according to whether it was customized.
     *
     * @param value      the effective value
     * @param optionName any name of the option, e.g. {@code --callTimeout}
     * @return the styled value
     */
    String option(Object value, String optionName) {
        String text = String.valueOf(value);
        return isCustomized(optionName) ? AnsiUtils.boldYellow(text) : AnsiUtils.dim(text);
    }

    /**
     * Styles a derived fact that is not a single option value.
     *
     * @param value the value
     * @return the styled value
     */
    static String fact(Object value) {
        return AnsiUtils.bold(String.valueOf(value));
    }

    boolean isCustomized(String optionName) {
        return Optional.ofNullable(spec)
                .map(commandSpec -> commandSpec.findOption(optionName))
                .map(option -> matchedOnCommandLine(option) || suppliedByProjectConfig(option))
                .orElse(false);
    }

    private boolean matchedOnCommandLine(CommandLine.Model.OptionSpec option) {
        return Optional.ofNullable(spec.commandLine())
                .map(CommandLine::getParseResult)
                .map(parseResult -> parseResult.hasMatchedOption(option))
                .orElse(false);
    }

    private boolean suppliedByProjectConfig(CommandLine.Model.OptionSpec option) {
        return Optional.ofNullable(spec.commandLine())
                .map(CommandLine::getDefaultValueProvider)
                .filter(CatsConfigDefaultProvider.class::isInstance)
                .map(CatsConfigDefaultProvider.class::cast)
                .map(provider -> provider.defaultValue(option) != null)
                .orElse(false);
    }
}
