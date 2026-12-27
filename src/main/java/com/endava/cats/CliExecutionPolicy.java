package com.endava.cats;

import com.endava.cats.config.CatsProjectConfig;
import okhttp3.HttpUrl;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.ParseResult;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/** Checks shared options before a command starts its own execution. */
final class CliExecutionPolicy {
    private static final String DRY_RUN = "--dryRun";
    private static final String DRY_RUN_CONFIG_KEY = "dryRun";
    private static final String SERVER = "--server";
    private static final String HEADER = "--header";
    private static final Set<String> REPORT_COMMANDS = Set.of("replay", "triage");
    private static final Set<String> SHARED_ARGUMENT_COMMANDS = Set.of("smoke", "run", "random");
    private static final Set<String> LIVE_OR_WRITING_COMMANDS = Set.of("run", "random", "template", "replay", "init");
    private static final Set<String> COMMANDS_WITH_OWN_SCOPE = Set.of("run", "random", "generate");
    private static final Set<String> COMMANDS_WITHOUT_LEGACY_FLOW = Set.of("smoke", "random", "run");
    private static final List<String> ROOT_SCOPE = List.of("--paths", "--skipPaths", "--httpMethods", "--skipHttpMethods",
            "--tags", "--skipTags", "--operationIds", "--skipOperationIds", "--skipDeprecatedOperations");

    private CliExecutionPolicy() {
    }

    static void restoreLiveOptions(ParseResult root, CatsProjectConfig config) {
        ParseResult command = selected(root);
        String commandName = command.commandSpec().name();
        restoreSharedOptions(root, command);
        if (REPORT_COMMANDS.contains(commandName)) {
            // Report commands bind their own fields. Only forward explicit flags.
            restoreExplicitOption(root, command, SERVER);
            restoreExplicitOption(root, command, "--responseStatusField");
        } else if (SHARED_ARGUMENT_COMMANDS.contains(commandName)) {
            restoreConfiguredOptions(root, command, config);
        } else {
            return;
        }
        restoreHeaders(root, command);
    }

    // The defaults of the root command are applied to the shared beans after the values parsed for the subcommand.
    private static void restoreSharedOptions(ParseResult root, ParseResult command) {
        if (root == command) {
            return;
        }
        Stream.concat(root.matchedOptions().stream(), command.matchedOptions().stream())
                .map(OptionSpec::longestName)
                .distinct()
                .filter(name -> !HEADER.equals(name) && bindsSameField(root, command, name))
                .forEach(name -> restoreExplicitOption(root, command, name));
    }

    private static boolean bindsSameField(ParseResult root, ParseResult command, String name) {
        OptionSpec rootOption = root.commandSpec().findOption(name);
        OptionSpec commandOption = command.commandSpec().findOption(name);
        return rootOption != null && commandOption != null && Objects.equals(rootOption.userObject(), commandOption.userObject());
    }

    // Picocli can apply defaults twice when root and subcommand bind the same argument beans.
    private static void restoreConfiguredOptions(ParseResult root, ParseResult command, CatsProjectConfig config) {
        if (config == null) {
            return;
        }
        Set<String> defaults = new LinkedHashSet<>(config.rootOptionDefaults().keySet());
        defaults.addAll(config.subcommandOptionDefaults().getOrDefault(command.commandSpec().name(), Map.of()).keySet());
        defaults.remove("header");
        for (String key : defaults) {
            restoreExplicitOption(root, command, "--" + key);
        }
    }

    private static void restoreHeaders(ParseResult root, ParseResult command) {
        if (!root.hasMatchedOption(HEADER) && !command.hasMatchedOption(HEADER)) {
            return;
        }
        Map<String, String> headers = new LinkedHashMap<>();
        addHeaders(headers, root.matchedOption(HEADER));
        addHeaders(headers, command.matchedOption(HEADER));
        command.commandSpec().findOption(HEADER).setValue(headers);
    }

    private static void addHeaders(Map<String, String> headers, OptionSpec option) {
        if (option != null && parsedValue(option) instanceof Map<?, ?> values) {
            values.forEach((name, value) -> {
                headers.keySet().removeIf(key -> key.equalsIgnoreCase(name.toString()));
                headers.put(name.toString(), value.toString());
            });
        }
    }

    private static void restoreExplicitOption(ParseResult root, ParseResult command, String name) {
        OptionSpec option = command.commandSpec().findOption(name);
        OptionSpec explicit = command.hasMatchedOption(name) ? command.matchedOption(name) : root.matchedOption(name);
        if (option != null && explicit != null && option.type() == explicit.type()
                && !explicit.typedValues().isEmpty() && !option.type().isArray()) {
            option.setValue(parsedValue(explicit));
        }
    }

    private static Object parsedValue(OptionSpec option) {
        if (Map.class.isAssignableFrom(option.type())) {
            Map<Object, Object> values = new LinkedHashMap<>();
            option.typedValues().stream().filter(Map.class::isInstance).map(Map.class::cast).forEach(values::putAll);
            return values;
        }
        if (!Collection.class.isAssignableFrom(option.type())) {
            return option.typedValues().getLast();
        }
        Collection<Object> values = Set.class.isAssignableFrom(option.type()) ? new LinkedHashSet<>() : new ArrayList<>();
        for (Object value : option.typedValues()) {
            if (value instanceof Collection<?> elements) {
                values.addAll(elements);
            } else {
                values.add(value);
            }
        }
        return values;
    }

    static boolean dryRunRequested(ParseResult root, CatsProjectConfig config) {
        ParseResult selected = selected(root);
        Boolean rootFlag = explicitDryRun(root);
        Boolean commandFlag = explicitDryRun(selected);
        if (rootFlag != null || commandFlag != null) {
            return Boolean.TRUE.equals(rootFlag) || Boolean.TRUE.equals(commandFlag);
        }
        return config != null && configuredDryRun(selected, config);
    }

    private static Boolean explicitDryRun(ParseResult parsed) {
        OptionSpec option = parsed.matchedOption(DRY_RUN);
        // The root and smoke bind the same field. Use the value parsed for each option occurrence.
        return option == null ? null : (Boolean) option.typedValues().getLast();
    }

    private static boolean configuredDryRun(ParseResult selected, CatsProjectConfig config) {
        Map<String, String> commandDefaults = config.subcommandOptionDefaults()
                .getOrDefault(selected.commandSpec().name(), Map.of());
        return Boolean.parseBoolean(commandDefaults.getOrDefault(DRY_RUN_CONFIG_KEY,
                config.rootOptionDefaults().get(DRY_RUN_CONFIG_KEY)));
    }

    static String violation(ParseResult root, boolean dryRun, boolean flowConfigured) {
        ParseResult selected = selected(root);
        String command = selected.commandSpec().name();
        if (dryRun && flowConfigured && selected == root) {
            return "--dryRun is unavailable for flow execution.";
        }
        if (dryRun && !supportsDryRun(root) && (hasExplicitDryRun(root) || hasSideEffects(selected))) {
            return "--dryRun is unavailable for 'cats %s' in this mode.".formatted(command);
        }
        if (flowConfigured && COMMANDS_WITHOUT_LEGACY_FLOW.contains(command)) {
            return "'cats %s' does not accept --functionalFlow or --securityFlow. Pass a flow file to 'cats run <flow.yml>'."
                    .formatted(command);
        }
        if (invalidReplayServer(selected)) {
            return "--server must be an absolute HTTP or HTTPS URL.";
        }
        return unsupportedRootScope(root, selected);
    }

    private static boolean invalidReplayServer(ParseResult selected) {
        String command = selected.commandSpec().name();
        if (!"replay".equals(command) && !("triage".equals(command) && Boolean.TRUE.equals(option(selected, "--verify")))) {
            return false;
        }
        String server = (String) option(selected, SERVER);
        return server != null && (!server.contains("://") || HttpUrl.parse(server) == null);
    }

    static boolean supportsDryRun(ParseResult root) {
        return !root.hasSubcommand() || "smoke".equals(selected(root).commandSpec().name());
    }

    private static String unsupportedRootScope(ParseResult root, ParseResult selected) {
        String command = selected.commandSpec().name();
        if (!COMMANDS_WITH_OWN_SCOPE.contains(command)) {
            return null;
        }
        return ROOT_SCOPE.stream().filter(root::hasMatchedOption).findFirst()
                .map(option -> "Root option %s does not select operations for 'cats %s'. Use that command's scope options."
                        .formatted(option, command))
                .orElse(null);
    }

    private static boolean hasExplicitDryRun(ParseResult root) {
        return root.hasMatchedOption(DRY_RUN) || selected(root).hasMatchedOption(DRY_RUN);
    }

    private static boolean hasSideEffects(ParseResult selected) {
        String command = selected.commandSpec().name();
        return LIVE_OR_WRITING_COMMANDS.contains(command) || switch (command) {
            case "triage" -> Boolean.TRUE.equals(option(selected, "--verify"))
                    || option(selected, "--exportCorrelations") != null || option(selected, "--exportRefData") != null
                    || option(selected, "--exportContractPatch") != null || option(selected, "--exportReproducers") != null;
            case "compare" -> option(selected, "--markdownOut") != null;
            default -> false;
        };
    }

    private static Object option(ParseResult selected, String name) {
        OptionSpec option = selected.commandSpec().findOption(name);
        return option == null ? null : option.getValue();
    }

    private static ParseResult selected(ParseResult root) {
        return root.hasSubcommand() ? root.subcommand() : root;
    }
}
