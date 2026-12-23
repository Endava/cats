package com.endava.cats;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.CatsCommand;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.CatsConfigDefaultProvider;
import com.endava.cats.config.CatsConfigDiscovery;
import com.endava.cats.config.CatsConfigValidationException;
import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.config.CatsProjectConfigLoader;
import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.util.CatsParamExceptionHandler;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.HelpSectionStyler;
import com.endava.cats.util.TerminalColorPolicy;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;
import jakarta.inject.Inject;
import org.fusesource.jansi.Ansi;
import picocli.CommandLine;

import java.util.Set;

/**
 * Main application entry point.
 */
@QuarkusMain
public class CatsMain implements QuarkusApplication {

    private static final String COLOR_OPTION = "--color";
    private static final Set<String> PICOCLI_BUILT_IN_SUBCOMMANDS = Set.of("help", "generate-completion");

    @Inject
    CatsCommand catsCommand;

    @Inject
    ConfigOptions configOptions;

    @Inject
    ReportingArguments reportingArguments;

    @Inject
    FilterArguments filterArguments;

    @Inject
    FilesArguments filesArguments;

    @Inject
    CommandLine.IFactory factory;

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(CatsMain.class);

    @Override
    public int run(String... args) {
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            logger.fatal("Something unexpected happened: {}", e.getMessage());
            logger.debug("Stacktrace", e);
        });
        CatsParamExceptionHandler paramExceptionHandler = new CatsParamExceptionHandler();
        CommandLine commandLine = new CommandLine(catsCommand, factory)
                .setCaseInsensitiveEnumValuesAllowed(true)
                .setColorScheme(colorScheme())
                .setAbbreviatedOptionsAllowed(true)
                .setAbbreviatedSubcommandsAllowed(true)
                .setParameterExceptionHandler(paramExceptionHandler)
                .setExecutionStrategy(this::executeCommand)
                .setExecutionExceptionHandler((ex, cmd, parseResult) -> {
                    if (ex instanceof CommandLine.ParameterException paramEx) {
                        return paramExceptionHandler.handleParseException(paramEx, parseResult.originalArgs().toArray(String[]::new));
                    }
                    logger.fatal("Something unexpected happened: {}", ex.getMessage());
                    logger.debug("Stacktrace", ex);
                    return CatsExitCode.RUNTIME_ERROR;
                });

        registerColorOptionOnAllSubcommands(commandLine);
        HelpSectionStyler.apply(commandLine);
        String[] normalizedArgs = TerminalColorPolicy.keepLastExplicitColorFlag(
                KebabCaseOptionNormalizer.normalize(commandLine, args));
        applyColorPolicy(commandLine, normalizedArgs);
        ConsoleUtils.registerTerminalWidthSource(commandLine.getCommandSpec());
        if (isHelpVersionOrMetaCommand(normalizedArgs)) {
            resetConfigOptions();
        } else {
            try {
                loadConfigIfSupplied(commandLine, normalizedArgs);
            } catch (CatsConfigValidationException e) {
                logger.fatal("{}", e.getMessage());
                return CatsExitCode.USAGE;
            } catch (RuntimeException e) {
                logger.fatal("Failed to load CATS configuration: {}", e.getMessage());
                logger.debug("Stacktrace", e);
                return CatsExitCode.RUNTIME_ERROR;
            }
        }
        try {
            return commandLine.execute(normalizedArgs);
        } finally {
            FingerprintingContext.resetProcessDefault();
        }
    }

    private int executeCommand(CommandLine.ParseResult parsed) {
        if (CommandLine.printHelpIfRequested(parsed)) {
            return CatsExitCode.OK;
        }
        CliExecutionPolicy.restoreLiveOptions(parsed, configOptions.getProjectConfig());
        boolean dryRun = CliExecutionPolicy.dryRunRequested(parsed, configOptions.getProjectConfig());
        boolean flowConfigured = filesArguments.getFunctionalFlowFile() != null || filesArguments.getSecurityFuzzerFile() != null;
        String violation = CliExecutionPolicy.violation(parsed, dryRun, flowConfigured);
        if (violation != null) {
            ConsoleUtils.renderLine("Error: " + violation);
            return CatsExitCode.USAGE;
        }
        filterArguments.setDryRun(dryRun && CliExecutionPolicy.supportsDryRun(parsed));
        return new CommandLine.RunLast().execute(parsed);
    }

    private static boolean isHelpVersionOrMetaCommand(String... args) {
        if (args == null || args.length == 0) {
            return false;
        }
        if (PICOCLI_BUILT_IN_SUBCOMMANDS.contains(args[0])) {
            return true;
        }
        for (String arg : args) {
            if ("--".equals(arg)) {
                return false;
            }
            if ("-h".equals(arg) || "--help".equals(arg) || "-V".equals(arg) || "--version".equals(arg)) {
                return true;
            }
        }
        return false;
    }

    private void loadConfigIfSupplied(CommandLine commandLine, String... args) {
        resetConfigOptions();
        CatsConfigDiscovery.discover(args)
                .ifPresent(found -> applyDiscoveredConfig(commandLine, found));
    }

    private void applyDiscoveredConfig(CommandLine commandLine, CatsConfigDiscovery.DiscoveredConfig found) {
        CatsProjectConfig projectConfig = CatsProjectConfigLoader.load(found.path(), found.explicit());
        CatsConfigDefaultProvider.validateOptionKeys(commandLine, projectConfig);
        if (configOptions != null) {
            configOptions.setResolvedConfigFile(projectConfig.sourcePath());
            configOptions.setProjectConfig(projectConfig);
        }
        FingerprintingContext.setProcessDefault(projectConfig.fingerprinting());
        commandLine.setDefaultValueProvider(new CatsConfigDefaultProvider(projectConfig));
    }

    private void resetConfigOptions() {
        FingerprintingContext.resetProcessDefault();
        if (configOptions != null) {
            configOptions.setResolvedConfigFile(null);
            configOptions.setProjectConfig(null);
        }
    }

    /**
     * Makes {@code --color} / {@code --no-color} valid on every subcommand. The effective value is resolved up front by
     * {@link TerminalColorPolicy}, so subcommands that do not declare the option themselves only need to accept it.
     */
    private static void registerColorOptionOnAllSubcommands(CommandLine commandLine) {
        commandLine.getSubcommands().values().stream()
                .distinct()
                .map(CommandLine::getCommandSpec)
                .filter(spec -> !PICOCLI_BUILT_IN_SUBCOMMANDS.contains(spec.name()))
                .filter(spec -> spec.findOption(COLOR_OPTION) == null)
                .forEach(spec -> spec.addOption(colorOption()));
    }

    private static CommandLine.Model.OptionSpec colorOption() {
        return CommandLine.Model.OptionSpec.builder(COLOR_OPTION)
                .type(boolean.class)
                .negatable(true)
                .description("If true, it enables coloured console output. Respects NO_COLOR, FORCE_COLOR, and TTY detection. Default: @|bold,underline true|@")
                .build();
    }

    private void applyColorPolicy(CommandLine commandLine, String... args) {
        boolean colorsEnabled = TerminalColorPolicy.shouldEnableColor(args);
        if (colorsEnabled) {
            PrettyLogger.enableColors();
            Ansi.setEnabled(true);
            commandLine.setColorScheme(colorScheme(CommandLine.Help.Ansi.ON));
        } else {
            PrettyLogger.disableColors();
            Ansi.setEnabled(false);
            commandLine.setColorScheme(colorScheme(CommandLine.Help.Ansi.OFF));
        }
        if (reportingArguments != null) {
            reportingArguments.setColor(colorsEnabled);
        }
    }

    CommandLine.Help.ColorScheme colorScheme() {
        return colorScheme(CommandLine.Help.Ansi.AUTO);
    }

    CommandLine.Help.ColorScheme colorScheme(CommandLine.Help.Ansi ansi) {
        return new CommandLine.Help.ColorScheme.Builder(ansi)
                .commands(CommandLine.Help.Ansi.Style.bold, CommandLine.Help.Ansi.Style.fg_cyan)
                .options(CommandLine.Help.Ansi.Style.fg_cyan)
                .parameters(CommandLine.Help.Ansi.Style.fg_cyan)
                .optionParams(CommandLine.Help.Ansi.Style.faint)
                .errors(CommandLine.Help.Ansi.Style.fg_red, CommandLine.Help.Ansi.Style.bold)
                .stackTraces(CommandLine.Help.Ansi.Style.italic)
                .build();
    }
}
