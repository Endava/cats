package com.endava.cats.command;

import com.endava.cats.annotations.Linter;
import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.special.mutators.api.Mutator;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.util.AnnotationUtils;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import picocli.CommandLine;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

@CommandLine.Command(
        name = "explain",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful program execution",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: an internal exception occurred while executing command"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {" Explain a 9XX response code:",
                "    cats explain --type response_code 953",
                "", " Get more information about an error reason:",
                "    cats explain --type error_reason \"Error details leak\"",
                "", " Explain a profile and its fuzzers:",
                "    cats explain --type profile security"},
        description = "Provides detailed information about a fuzzer, linter, profile, mutator, response code or error reason.",
        versionProvider = VersionProvider.class)
@Unremovable
public class ExplainCommand implements Runnable {
    private static final int NAME_COLUMN_MAX_WIDTH = 34;
    private static final Pattern STANDARD_HTTP_CODE = Pattern.compile("[1-5]\\d{2}");
    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Inject
    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.Option(names = {"--type"},
            description = "The type of element to explain. Valid values: ${COMPLETION-CANDIDATES}", required = true)
    Type type;

    @CommandLine.Parameters(index = "0",
            paramLabel = "<info>",
            description = "The information you want to get details about.")
    String info;

    @Inject
    Instance<Fuzzer> fuzzers;

    @Inject
    Instance<Mutator> mutators;

    @Inject
    ProfileLoader profileLoader;


    @Override
    public void run() {
        CatsRandom.initRandom(0);
        switch (type) {
            case FUZZER -> displayFuzzerInfo();
            case LINTER -> displayLinterInfo();
            case PROFILE -> displayProfileInfo();
            case MUTATOR -> displayMutatorInfo();
            case RESPONSE_CODE -> displayResponseCodeInfo();
            case ERROR_REASON -> displayErrorReason();
        }
    }

    void displayErrorReason() {
        render(Arrays.stream(CatsResultFactory.Reason.values())
                .filter(reason -> matches(reason.value()) || info.isBlank())
                .sorted()
                .map(reason -> new ConsoleStyleUtils.Definition(reason.value(), reason.description()))
                .toList(), AnsiUtils::bold);
    }

    void displayFuzzerInfo() {
        render(fuzzers.stream()
                .filter(fuzzer -> matches(fuzzer.getClass().getSimpleName()))
                .sorted(Comparator.comparing(fuzzer -> fuzzer.getClass().getSimpleName()))
                .map(fuzzer -> new ConsoleStyleUtils.Definition(fuzzer.getClass().getSimpleName(), fuzzer.description()))
                .toList(), AnsiUtils::bold);
    }

    void displayLinterInfo() {
        render(fuzzers.stream()
                .filter(fuzzer -> AnnotationUtils.findAnnotation(fuzzer.getClass(), Linter.class) != null)
                .filter(fuzzer -> matches(fuzzer.getClass().getSimpleName()))
                .sorted(Comparator.comparing(fuzzer -> fuzzer.getClass().getSimpleName()))
                .map(fuzzer -> new ConsoleStyleUtils.Definition(fuzzer.getClass().getSimpleName(), fuzzer.description()))
                .toList(), AnsiUtils::bold);
    }

    void displayProfileInfo() {
        syncProjectProfiles();
        var allProfiles = profileLoader.getAvailableProfilesDetails();
        boolean hasExactMatch = allProfiles.stream()
                .anyMatch(profile -> profile.name().equalsIgnoreCase(info));
        String lowerInfo = info.toLowerCase(Locale.ROOT);
        List<ProfileLoader.Profile> matching = allProfiles.stream()
                .filter(profile -> hasExactMatch
                        ? profile.name().equalsIgnoreCase(info)
                        : profile.name().toLowerCase(Locale.ROOT).contains(lowerInfo)
                                || profile.description().toLowerCase(Locale.ROOT).contains(lowerInfo))
                .sorted(Comparator.comparing(ProfileLoader.Profile::name))
                .toList();
        if (matching.isEmpty()) {
            renderNoMatch();
        }
        matching.forEach(this::renderProfile);
    }

    private void renderProfile(ProfileLoader.Profile profile) {
        String fuzzerCount = profile.fuzzers().isEmpty() ? "all fuzzers" : ConsoleUtils.pluralize(profile.fuzzers().size(), "fuzzer");
        logger.noFormat(ConsoleStyleUtils.sectionTitle(profile.name(), fuzzerCount));
        logger.noFormat("  {}", AnsiUtils.dim(profile.displayDescription()));
        List<ConsoleStyleUtils.Definition> definitions = profile.fuzzers().stream()
                .map(fuzzerName -> new ConsoleStyleUtils.Definition(fuzzerName, fuzzerDescription(fuzzerName)))
                .toList();
        printDefinitions(definitions, AnsiUtils::bold);
    }

    private String fuzzerDescription(String fuzzerName) {
        return fuzzers.stream()
                .filter(fuzzer -> ConsoleUtils.removeFuzzerSuffix(fuzzer.toString())
                        .equalsIgnoreCase(ConsoleUtils.removeFuzzerSuffix(fuzzerName)))
                .findFirst()
                .map(Fuzzer::description)
                .orElse("");
    }

    private boolean matches(String candidate) {
        return candidate.toLowerCase(Locale.ROOT).contains(info.toLowerCase(Locale.ROOT));
    }

    private void render(List<ConsoleStyleUtils.Definition> definitions, UnaryOperator<String> termStyle) {
        if (definitions.isEmpty()) {
            renderNoMatch();
            return;
        }
        printDefinitions(definitions, termStyle);
    }

    private void printDefinitions(List<ConsoleStyleUtils.Definition> definitions, UnaryOperator<String> termStyle) {
        ConsoleStyleUtils.definitionList(definitions, ConsoleStyleUtils.termWidth(definitions, NAME_COLUMN_MAX_WIDTH),
                termStyle, AnsiUtils::dim).forEach(logger::noFormat);
    }

    private void renderNoMatch() {
        logger.noFormat("{} No {} matches {}", AnsiUtils.yellow("⚠"),
                type.name().toLowerCase(Locale.ROOT).replace('_', ' '), AnsiUtils.bold("'" + info + "'"));
    }

    private void syncProjectProfiles() {
        if (configOptions == null) {
            return;
        }
        profileLoader.resetToBuiltInProfiles();
        if (configOptions.getProjectConfig() != null) {
            try {
                profileLoader.loadProfiles(configOptions.getProjectConfig().customProfiles());
            } catch (IllegalArgumentException e) {
                if (spec != null) {
                    throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage(), e);
                }
                throw e;
            }
        }
    }

    void displayMutatorInfo() {
        render(mutators.stream()
                .filter(mutator -> matches(mutator.getClass().getSimpleName()))
                .sorted()
                .map(mutator -> new ConsoleStyleUtils.Definition(mutator.getClass().getSimpleName(), mutator.description()))
                .toList(), AnsiUtils::bold);
    }

    void displayResponseCodeInfo() {
        List<ConsoleStyleUtils.Definition> definitions = Arrays.stream(CatsResponse.ExceptionalResponse.values())
                .filter(response -> matches(response.asString()))
                .sorted()
                .map(ExplainCommand::responseCodeDefinition)
                .toList();
        if (definitions.isEmpty() && STANDARD_HTTP_CODE.matcher(info.strip()).matches()) {
            renderStandardHttpCodeHint();
            return;
        }
        render(definitions, ExplainCommand::styleResponseCodeTerm);
    }

    private void renderStandardHttpCodeHint() {
        logger.noFormat("{} {} is a standard HTTP status code, not a CATS-specific one", AnsiUtils.yellow("⚠"),
                ConsoleStyleUtils.statusCode(info.strip()));
        logger.noFormat("  {}", AnsiUtils.dim("CATS uses these 9XX codes when no HTTP response is received:"));
        printDefinitions(Arrays.stream(CatsResponse.ExceptionalResponse.values()).sorted()
                .map(ExplainCommand::responseCodeDefinition).toList(), ExplainCommand::styleResponseCodeTerm);
    }

    private static ConsoleStyleUtils.Definition responseCodeDefinition(CatsResponse.ExceptionalResponse response) {
        return new ConsoleStyleUtils.Definition("%d %s".formatted(response.responseCode(), response.name().toLowerCase(Locale.ROOT)),
                response.responseBody());
    }

    private static String styleResponseCodeTerm(String term) {
        int space = term.indexOf(' ');
        return space < 0 ? ConsoleStyleUtils.statusCode(term)
                : ConsoleStyleUtils.statusCode(term.substring(0, space)) + " " + AnsiUtils.bold(term.substring(space + 1));
    }

    public enum Type {
        FUZZER,
        LINTER,
        PROFILE,
        MUTATOR,
        RESPONSE_CODE,
        ERROR_REASON
    }
}
