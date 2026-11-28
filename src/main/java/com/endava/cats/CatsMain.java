package com.endava.cats;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.CatsCommand;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.exception.CatsException;
import com.endava.cats.util.CatsParamExceptionHandler;
import com.endava.cats.util.TerminalColorPolicy;
import io.github.ludovicianul.prettylogger.PrettyLogger;
import io.github.ludovicianul.prettylogger.PrettyLoggerFactory;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;
import jakarta.inject.Inject;
import org.fusesource.jansi.Ansi;
import picocli.CommandLine;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Main application entry point.
 */
@QuarkusMain
public class CatsMain implements QuarkusApplication {
    private static final List<String> DEFAULT_CONFIG_FILE_NAMES = List.of(".cats.properties");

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
        loadConfigIfSupplied(commandLine, normalizedArgs);
        return commandLine.execute(normalizedArgs);
    }

    private void loadConfigIfSupplied(CommandLine commandLine, String... args) {
        if (configOptions != null) {
            configOptions.setResolvedConfigFile(null);
        }
        File configFile = findConfigFile(args);
        if (configFile != null && configFile.exists()) {
            if (configOptions != null) {
                configOptions.setResolvedConfigFile(configFile.toPath().toAbsolutePath().normalize());
            }
            Properties props = new Properties();
            try (InputStream in = Files.newInputStream(configFile.toPath())) {
                props.load(in);
                addCatsPrefixedAliases(props);
                if (extractOptionValue(args, "--configFile") == null) {
                    removeAuthRefreshScriptKeys(props);
                }
                CommandLine.IDefaultValueProvider provider = new CommandLine.PropertiesDefaultProvider(props);
                commandLine.setDefaultValueProvider(provider);
            } catch (Exception e) {
                throw new CatsException(e);
            }
        }
    }

    private static void addCatsPrefixedAliases(Properties props) {
        for (String key : List.copyOf(props.stringPropertyNames())) {
            if (key.contains(".") && !key.startsWith("cats.")) {
                props.putIfAbsent("cats." + key, props.getProperty(key));
            }
        }
    }

    private static void removeAuthRefreshScriptKeys(Properties props) {
        for (String key : List.copyOf(props.stringPropertyNames())) {
            String lower = key.toLowerCase(Locale.ROOT);
            if ("authrefreshscript".equals(lower) || lower.endsWith(".authrefreshscript")) {
                props.remove(key);
            }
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
        String explicitConfig = extractOptionValue(args, "--configFile", "--config-file");
        if (explicitConfig != null) {
            return new File(explicitConfig);
        }

        String contractArg = extractOptionValue(args, "-c", "--contract");
        if (contractArg != null && !contractArg.startsWith("http://") && !contractArg.startsWith("https://")) {
            try {
                Path contractParent = Path.of(contractArg).toAbsolutePath().getParent();
                File fromContractDir = findDefaultPropertiesInDirectory(contractParent);
                if (fromContractDir != null) {
                    return fromContractDir;
                }
            } catch (InvalidPathException _) {
                // ignore malformed contract path and fall back to working/home directory
            }
        }

        return findDefaultPropertiesInDirectory(Path.of(System.getProperty("user.dir", ".")));
    }

    private static String extractOptionValue(String[] args, String... optionNames) {
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            for (String opt : optionNames) {
                if (opt.equals(arg) && i + 1 < args.length) {
                    return args[i + 1];
                }
                if (arg.startsWith(opt + "=")) {
                    return arg.substring(opt.length() + 1);
                }
            }
        }
        return null;
    }

    private static File findDefaultPropertiesInDirectory(Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return null;
        }
        for (String fileName : DEFAULT_CONFIG_FILE_NAMES) {
            Path candidate = directory.resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                return candidate.toFile();
            }
        }
        return null;
    }
}