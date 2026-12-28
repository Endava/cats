package com.endava.cats.config;

import picocli.CommandLine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Picocli {@link CommandLine.IDefaultValueProvider} backed by a parsed {@link CatsProjectConfig}.
 * <p>
 * Looks up option defaults first in the owning subcommand's block (e.g. {@code lint:}), then in
 * {@code rootOptionDefaults} (top-level {@code contract}, {@code server}, {@code profile},
 * {@code options}, and {@code qualityGate}), while isolating subcommands whose option semantics
 * conflict with root fuzzing defaults (such as {@code init} and {@code replay}) and never handing a
 * root default to a same-named subcommand option of a different shape (for example root
 * {@code --fuzzers <list>} versus the {@code cats list --fuzzers} boolean flag).
 */
public class CatsConfigDefaultProvider implements CommandLine.IDefaultValueProvider {
    private static final String LONG_OPTION_PREFIX = "--";
    private static final Set<String> ISOLATED_FROM_ROOT_DEFAULTS = Set.of("init");
    private static final Map<String, Set<String>> EXCLUDED_ROOT_OPTIONS_BY_SUBCOMMAND = Map.of(
            "replay", Set.of("output", "server"));

    private final CatsProjectConfig config;
    private CommandLine.Model.CommandSpec selectedSubcommand;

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
        String subcommandValue = findMatchingOption(optionSpec, subcommandDefaults, _ -> true);
        if (subcommandValue != null) {
            return subcommandValue;
        }
        if (ISOLATED_FROM_ROOT_DEFAULTS.contains(commandName)) {
            return null;
        }
        if (isRootOption(optionSpec)) {
            String sharedValue = sharedSubcommandValue(optionSpec);
            if (sharedValue != null) {
                return sharedValue;
            }
        } else {
            selectedSubcommand = optionSpec.command();
        }
        Set<String> excludedRootOptions = EXCLUDED_ROOT_OPTIONS_BY_SUBCOMMAND.getOrDefault(commandName, Set.of());
        return findMatchingOption(optionSpec, config.rootOptionDefaults(),
                optionKey -> !excludedRootOptions.contains(optionKey) && hasRootOptionShape(optionSpec, optionKey));
    }

    private static boolean isRootOption(CommandLine.Model.OptionSpec option) {
        return option.command() == null || option.command().root() == option.command();
    }

    /**
     * Picocli applies the defaults of the root command after the ones of the subcommand. They would replace the values from the
     * section of the subcommand when both commands use the same field.
     */
    private String sharedSubcommandValue(CommandLine.Model.OptionSpec rootOption) {
        if (selectedSubcommand == null || rootOption.command() != selectedSubcommand.root()) {
            return null;
        }
        Map<String, String> defaults = config.subcommandOptionDefaults().getOrDefault(selectedSubcommand.name(), Map.of());
        return findMatchingOption(rootOption, defaults, key -> {
            CommandLine.Model.OptionSpec option = selectedSubcommand.findOption(LONG_OPTION_PREFIX + key);
            return option != null && Objects.equals(option.userObject(), rootOption.userObject());
        });
    }

    private static boolean hasRootOptionShape(CommandLine.Model.OptionSpec optionSpec, String optionKey) {
        CommandLine.Model.CommandSpec root = optionSpec.command() != null ? optionSpec.command().root() : null;
        if (root == null || root == optionSpec.command()) {
            return true;
        }
        CommandLine.Model.OptionSpec rootOption = root.findOption(LONG_OPTION_PREFIX + optionKey);
        return rootOption == null || isBooleanFlag(rootOption) == isBooleanFlag(optionSpec);
    }

    private static boolean isBooleanFlag(CommandLine.Model.OptionSpec optionSpec) {
        return optionSpec.type() == boolean.class || optionSpec.type() == Boolean.class;
    }

    /**
     * Validates that every configured key in {@code options:} and per-subcommand sections matches
     * a registered long CLI option on the corresponding Picocli command.
     *
     * @param rootCommand the root Picocli {@link CommandLine}
     * @param config      the loaded project configuration
     * @throws CatsConfigValidationException if any configured option name is unknown
     */
    public static void validateOptionKeys(CommandLine rootCommand, CatsProjectConfig config) {
        if (rootCommand == null || config == null) {
            return;
        }
        List<String> errors = new ArrayList<>();
        Set<String> rootKnownOptions = registeredLongOptionNames(rootCommand);
        config.rootOptionDefaults().keySet().stream()
                .filter(key -> !rootKnownOptions.contains(key))
                .map("options.%s: unknown option (use camelCase CLI option names; run 'cats --help' to list valid options)"::formatted)
                .forEach(errors::add);

        config.subcommandOptionDefaults().forEach((subcommandName, defaults) ->
                validateSubcommandOptionKeys(rootCommand, subcommandName, defaults, errors));

        if (!errors.isEmpty()) {
            throw new CatsConfigValidationException(
                    "Invalid CATS configuration in %s:%n  - %s".formatted(config.sourcePath(), String.join(System.lineSeparator() + "  - ", errors)));
        }
    }

    private static void validateSubcommandOptionKeys(CommandLine rootCommand, String subcommandName,
                                                     Map<String, String> defaults, List<String> errors) {
        CommandLine subcommand = rootCommand.getSubcommands().get(subcommandName);
        if (subcommand == null) {
            return;
        }
        Set<String> knownOptions = registeredLongOptionNames(subcommand);
        defaults.keySet().stream()
                .filter(key -> !knownOptions.contains(key))
                .map(key -> "%s.%s: unknown option for subcommand '%s' (run 'cats %s --help' to list valid options)"
                        .formatted(subcommandName, key, subcommandName, subcommandName))
                .forEach(errors::add);
    }

    private static Set<String> registeredLongOptionNames(CommandLine command) {
        return command.getCommandSpec().options().stream()
                .flatMap(option -> Stream.of(option.names()))
                .filter(name -> name.startsWith(LONG_OPTION_PREFIX))
                .map(name -> name.substring(LONG_OPTION_PREFIX.length()))
                .filter(name -> !"configFile".equals(name))
                .collect(Collectors.toSet());
    }

    private static String findMatchingOption(CommandLine.Model.OptionSpec optionSpec,
                                             Map<String, String> defaults,
                                             Predicate<String> optionKeyAllowed) {
        return Stream.of(optionSpec.names())
                .filter(name -> name.startsWith(LONG_OPTION_PREFIX))
                .map(name -> name.substring(LONG_OPTION_PREFIX.length()))
                .filter(optionKeyAllowed)
                .map(defaults::get)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }
}
