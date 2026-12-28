package com.endava.cats;

import com.endava.cats.config.CatsProjectConfig;
import okhttp3.HttpUrl;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.ParseResult;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** Checks shared options before a command starts its own execution. */
final class CliExecutionPolicy {
    private static final String DRY_RUN = "--dryRun";
    private static final String DRY_RUN_CONFIG_KEY = "dryRun";
    private static final String SERVER = "--server";
    private static final String HEADER = "--header";
    private static final Set<String> LIVE_OR_WRITING_COMMANDS = Set.of("run", "random", "template", "replay", "init");
    private static final Set<String> COMMANDS_WITH_OWN_SCOPE = Set.of("run", "random", "generate");
    private static final Set<String> COMMANDS_WITHOUT_LEGACY_FLOW = Set.of("smoke", "random", "run");
    private static final List<String> ROOT_SCOPE = List.of("--paths", "--skipPaths", "--httpMethods", "--skipHttpMethods",
            "--tags", "--skipTags", "--operationIds", "--skipOperationIds", "--skipDeprecatedOperations");

    private CliExecutionPolicy() {
    }

    /**
     * Applies the explicit options of the root command to the subcommand, which can have its own fields for them. Explicit values
     * are set again even when both commands share a field, because Picocli applies the defaults of the root command last.
     */
    static void applyExplicitOptions(ParseResult root) {
        ParseResult command = selected(root);
        if (root == command) {
            return;
        }
        root.matchedOptions().stream().filter(option -> !HEADER.equals(option.longestName()))
                .forEach(option -> sameOption(command, option).filter(target -> !command.hasMatchedOption(target)).ifPresent(target -> applyValue(option, target)));
        command.matchedOptions().stream().filter(option -> !HEADER.equals(option.longestName())).forEach(option -> applyValue(option, option));
        restoreHeaders(root, command);
    }

    /** Commands can have fewer names for an option, or another long name, such as {@code -X} for one or several HTTP methods. */
    private static Optional<OptionSpec> sameOption(ParseResult command, OptionSpec option) {
        return Stream.concat(Stream.of(option.longestName()), Stream.of(option.names()))
                .map(command.commandSpec()::findOption).filter(Objects::nonNull).findFirst();
    }

    private static void applyValue(OptionSpec explicit, OptionSpec target) {
        if (explicit.getValue() instanceof boolean[] occurrences) {
            // Picocli only keeps repeated flags, such as -vv, in the value of the option.
            applyFlags(occurrences, target);
            return;
        }
        if (explicit.typedValues().isEmpty()) {
            return;
        }
        if (target.type() == explicit.type()) {
            target.setValue(parsedValue(explicit));
        } else if (explicit.originalStringValues().size() == 1) {
            convert(explicit.typedValues().getLast(), explicit.originalStringValues().getLast(), target.type()).ifPresent(target::setValue);
        }
    }

    private static void applyFlags(boolean[] occurrences, OptionSpec target) {
        if (target.type() == boolean[].class) {
            target.setValue(occurrences);
        } else if (target.type() == boolean.class && occurrences.length > 0) {
            target.setValue(occurrences[occurrences.length - 1]);
        }
    }

    private static Optional<Object> convert(Object value, String text, Class<?> type) {
        if (type == boolean.class || type == Boolean.class) {
            return value instanceof Boolean ? Optional.of(value) : Optional.empty();
        }
        if (type == String.class) {
            return Optional.of(text);
        }
        if (type == File.class) {
            return Optional.of(new File(text));
        }
        return type.isEnum() ? Stream.of(type.getEnumConstants()).filter(constant -> constant.toString().equalsIgnoreCase(text)).map(Object.class::cast).findFirst()
                : Optional.empty();
    }

    private static void restoreHeaders(ParseResult root, ParseResult command) {
        OptionSpec option = command.commandSpec().findOption(HEADER);
        if (option == null || (!root.hasMatchedOption(HEADER) && !command.hasMatchedOption(HEADER))) {
            return;
        }
        Map<String, String> headers = new LinkedHashMap<>();
        addHeaders(headers, root.matchedOption(HEADER));
        addHeaders(headers, command.matchedOption(HEADER));
        option.setValue(headers);
    }

    private static void addHeaders(Map<String, String> headers, OptionSpec option) {
        if (option != null && parsedValue(option) instanceof Map<?, ?> values) {
            values.forEach((name, value) -> {
                headers.keySet().removeIf(key -> key.equalsIgnoreCase(name.toString()));
                headers.put(name.toString(), value.toString());
            });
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
