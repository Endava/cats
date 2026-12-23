package com.endava.cats.command;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

@QuarkusTest
class CliOptionsConsistencyTest {
    private static final Set<String> BUILTIN_SUBCOMMANDS = Set.of("help", "generate-completion");
    private static final Set<String> STANDARD_PICOCLI_SHORT_FLAGS = Set.of("-h", "-V");

    @Inject
    CatsCommand catsCommand;

    @Inject
    CommandLine.IFactory factory;

    @Test
    void shouldUseCamelCaseForAllLongOptions() {
        List<String> kebabOptions = allCatsCommands().stream()
                .flatMap(CliOptionsConsistencyTest::nonCamelCaseLongOptions)
                .toList();

        Assertions.assertThat(kebabOptions).isEmpty();
    }

    @Test
    void shouldNotHaveGlobalSingleLetterShortFlagCollisions() {
        Map<String, Set<String>> conceptsByShortFlag = new LinkedHashMap<>();
        for (CommandLine command : allCatsCommands()) {
            recordShortFlags(command, conceptsByShortFlag);
        }

        Map<String, Set<String>> collisions = new LinkedHashMap<>();
        conceptsByShortFlag.forEach((shortFlag, concepts) -> {
            if (concepts.size() > 1) {
                collisions.put(shortFlag, concepts);
            }
        });

        Assertions.assertThat(collisions).isEmpty();
    }

    @Test
    void shouldExposeConfigFileOptionOnEveryCatsSubcommand() {
        List<String> missingConfigFile = allCatsCommands().stream()
                .filter(command -> command.getCommandSpec().findOption("--configFile") == null)
                .map(CommandLine::getCommandName)
                .toList();

        Assertions.assertThat(missingConfigFile).isEmpty();
    }

    @Test
    void shouldUseConsistentReportOptionAcrossReportSubcommands() {
        CommandLine root = new CommandLine(catsCommand, factory);
        CommandLine replay = root.getSubcommands().get("replay");
        CommandLine triage = root.getSubcommands().get("triage");

        Assertions.assertThat(replay.getCommandSpec().findOption("--report")).isNotNull();
        Assertions.assertThat(replay.getCommandSpec().findOption("-r")).isNotNull();
        Assertions.assertThat(replay.getCommandSpec().findOption("--reportFolder")).isNull();
        Assertions.assertThat(triage.getCommandSpec().findOption("--report")).isNotNull();
        Assertions.assertThat(triage.getCommandSpec().findOption("-r")).isNotNull();
    }

    @Test
    void shouldNotExposeFuzzAliasOnTemplateCommand() {
        CommandLine root = new CommandLine(catsCommand, factory);

        Assertions.assertThat(root.getSubcommands()).containsKey("template").doesNotContainKey("fuzz");
    }

    @Test
    void shouldAdvertiseTheFunctionalFlowDeprecation() {
        CommandLine root = new CommandLine(catsCommand, factory);

        Assertions.assertThat(root.getCommandSpec().findOption("--functionalFlow").description())
                .anySatisfy(description -> Assertions.assertThat(description).contains("Deprecated", "cats run"));
    }

    @Test
    void shouldPlaceShortFlagsBeforeLongFlags() {
        List<String> misordered = allCatsCommands().stream()
                .flatMap(CliOptionsConsistencyTest::misorderedShortFlagOptions)
                .toList();

        Assertions.assertThat(misordered).isEmpty();
    }

    @Test
    void shouldNotDuplicateLongOptionsWithDifferentCasing() {
        List<String> duplicateCasing = allCatsCommands().stream()
                .flatMap(CliOptionsConsistencyTest::caseDuplicateLongOptions)
                .toList();

        Assertions.assertThat(duplicateCasing).isEmpty();
    }

    @Test
    void shouldNotExposeLegacyDebugFlagOnAnyCommand() {
        List<String> legacyDebug = allCatsCommands().stream()
                .filter(command -> command.getCommandSpec().findOption("--debug") != null
                        || command.getCommandSpec().findOption("-D") != null)
                .map(CommandLine::getCommandName)
                .toList();

        Assertions.assertThat(legacyDebug).isEmpty();
    }

    @Test
    void shouldExposeQualityGateOptionsOnTemplateCommand() {
        CommandLine root = new CommandLine(catsCommand, factory);
        CommandLine template = root.getSubcommands().get("template");

        Assertions.assertThat(template.getCommandSpec().findOption("--failOn")).isNotNull();
        Assertions.assertThat(template.getCommandSpec().findOption("--qualityGate")).isNotNull();
        Assertions.assertThat(template.getCommandSpec().findOption("--baseline")).isNotNull();
    }

    @Test
    void shouldNotExposeContractOrLintingInclusionOptionsOnRootCommand() {
        CommandLine root = new CommandLine(catsCommand, factory);

        Assertions.assertThat(root.getCommandSpec().findOption("-C")).isNull();
        Assertions.assertThat(root.getCommandSpec().findOption("--checkContract")).isNull();
        Assertions.assertThat(root.getCommandSpec().findOption("--includeContract")).isNull();
        Assertions.assertThat(root.getCommandSpec().findOption("--includeLinters")).isNull();
        Assertions.assertThat(root.getCommandSpec().findOption("--linters")).isNull();
        Assertions.assertThat(root.getCommandSpec().findOption("--rules")).isNull();
        Assertions.assertThat(root.getCommandSpec().findOption("--portfolio")).isNull();
    }

    @Test
    void shouldExposeNonNegatableExtremePayloadsFlagOnRootCommand() {
        CommandLine root = new CommandLine(catsCommand, factory);
        CommandLine.Model.OptionSpec option = root.getCommandSpec().findOption("--extremePayloads");

        Assertions.assertThat(option).isNotNull();
        Assertions.assertThat(option.negatable()).isFalse();
    }

    private List<CommandLine> allCatsCommands() {
        CommandLine root = new CommandLine(catsCommand, factory);
        List<CommandLine> commands = new ArrayList<>();
        commands.add(root);
        root.getSubcommands().forEach((name, subcommand) -> {
            if (!BUILTIN_SUBCOMMANDS.contains(name) && !commands.contains(subcommand)) {
                commands.add(subcommand);
            }
        });
        return List.copyOf(commands);
    }

    private static Stream<String> nonCamelCaseLongOptions(CommandLine command) {
        return command.getCommandSpec().options().stream()
                .flatMap(option -> Stream.of(option.names()))
                .filter(name -> name.startsWith("--"))
                .filter(name -> name.substring(2).contains("-"))
                .map(name -> command.getCommandName() + " " + name);
    }

    private static void recordShortFlags(CommandLine command, Map<String, Set<String>> conceptsByShortFlag) {
        for (CommandLine.Model.OptionSpec option : command.getCommandSpec().options()) {
            String concept = canonicalConcept(option);
            for (String name : option.names()) {
                if (name.length() == 2 && name.startsWith("-") && !STANDARD_PICOCLI_SHORT_FLAGS.contains(name)) {
                    conceptsByShortFlag.computeIfAbsent(name, _ -> new LinkedHashSet<>()).add(concept);
                }
            }
        }
    }

    private static Stream<String> misorderedShortFlagOptions(CommandLine command) {
        return command.getCommandSpec().options().stream()
                .filter(option -> hasShortFlagAfterLongFlag(option.names()))
                .map(option -> command.getCommandName() + " " + String.join(",", option.names()));
    }

    private static boolean hasShortFlagAfterLongFlag(String[] names) {
        boolean seenLong = false;
        for (String name : names) {
            if (name.startsWith("--")) {
                seenLong = true;
            } else if (seenLong && name.length() == 2 && name.startsWith("-")) {
                return true;
            }
        }
        return false;
    }

    private static Stream<String> caseDuplicateLongOptions(CommandLine command) {
        return command.getCommandSpec().options().stream()
                .filter(option -> hasCaseDuplicateLongNames(option.names()))
                .map(option -> command.getCommandName() + " " + String.join(",", option.names()));
    }

    private static boolean hasCaseDuplicateLongNames(String[] names) {
        Set<String> seen = new LinkedHashSet<>();
        return Stream.of(names)
                .filter(name -> name.startsWith("--"))
                .map(name -> name.toLowerCase(Locale.ROOT))
                .anyMatch(normalized -> !seen.add(normalized));
    }

    private static String canonicalConcept(CommandLine.Model.OptionSpec option) {
        String longName = Stream.of(option.names())
                .filter(name -> name.startsWith("--"))
                .findFirst()
                .orElse(option.longestName());
        String normalized = longName.substring(2).toLowerCase(Locale.ROOT);
        return normalized.endsWith("s") && normalized.length() > 3
                ? normalized.substring(0, normalized.length() - 1)
                : normalized;
    }
}
