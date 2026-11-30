package com.endava.cats;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.CatsCommand;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.CatsConfigDefaultProvider;
import com.endava.cats.config.CatsConfigDiscovery;
import com.endava.cats.config.CatsConfigValidationException;
import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.config.CatsProjectConfigLoader;
import com.endava.cats.util.CatsParamExceptionHandler;
import com.endava.cats.util.TerminalColorPolicy;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;
import jakarta.inject.Inject;
import org.fusesource.jansi.Ansi;
import picocli.CommandLine;

import java.io.File;
import java.util.Optional;

/**
 * Main application entry point.
 */
@QuarkusMain
public class CatsMain implements QuarkusApplication {

    @Inject
    CatsCommand catsCommand;

    @Inject
    ConfigOptions configOptions;

    @Inject
    ReportingArguments reportingArguments;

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
                .setExecutionExceptionHandler((ex, cmd, parseResult) -> {
                    if (ex instanceof CommandLine.ParameterException paramEx) {
                        return paramExceptionHandler.handleParseException(paramEx, parseResult.originalArgs().toArray(String[]::new));
                    }
                    logger.fatal("Something unexpected happened: {}", ex.getMessage());
                    logger.debug("Stacktrace", ex);
                    return CatsExitCode.RUNTIME_ERROR;
                });

        String[] normalizedArgs = KebabCaseOptionNormalizer.normalize(commandLine, args);
        applyColorPolicy(commandLine, normalizedArgs);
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
        return commandLine.execute(normalizedArgs);
    }

    private static boolean isHelpVersionOrMetaCommand(String... args) {
        if (args == null || args.length == 0) {
            return false;
        }
        if ("help".equals(args[0]) || "generate-completion".equals(args[0])) {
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
        Optional<CatsConfigDiscovery.DiscoveredConfig> discovered = CatsConfigDiscovery.discover(args);
        if (discovered.isEmpty()) {
            return;
        }
        CatsConfigDiscovery.DiscoveredConfig found = discovered.get();
        CatsProjectConfig projectConfig = CatsProjectConfigLoader.load(found.path(), found.explicit());
        CatsConfigDefaultProvider.validateOptionKeys(commandLine, projectConfig);
        if (configOptions != null) {
            configOptions.setResolvedConfigFile(projectConfig.sourcePath());
            configOptions.setProjectConfig(projectConfig);
        }
        commandLine.setDefaultValueProvider(new CatsConfigDefaultProvider(projectConfig));
    }

    private void resetConfigOptions() {
        if (configOptions != null) {
            configOptions.setResolvedConfigFile(null);
            configOptions.setProjectConfig(null);
        }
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
                .commands(CommandLine.Help.Ansi.Style.bold)
                .options(CommandLine.Help.Ansi.Style.fg_yellow)
                .parameters(CommandLine.Help.Ansi.Style.fg_yellow)
                .optionParams(CommandLine.Help.Ansi.Style.faint)
                .errors(CommandLine.Help.Ansi.Style.fg_red, CommandLine.Help.Ansi.Style.bold)
                .stackTraces(CommandLine.Help.Ansi.Style.italic)
                .build();
    }

    File findConfigFile(String[] args) {
        return CatsConfigDiscovery.discover(args)
                .map(found -> found.path().toFile())
                .orElse(null);
    }
}