package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.TerminalHyperlinkPolicy;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import io.quarkus.bootstrap.graal.ImageInfo;
import lombok.Getter;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.fusesource.jansi.Ansi;
import picocli.CommandLine;

/**
 * Display info relate to the environment where CATS is running.
 */
@CommandLine.Command(
        name = "info",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful program execution",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: an internal exception occurred while executing command"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Get info about current environment:",
                "    cats info",
                "", "  Get info about current environment in json format:",
                "    cats info -j"},
        description = "Get environment debug info to help in bug reports",
        versionProvider = VersionProvider.class)
@Unremovable
public class InfoCommand implements Runnable {
    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();

    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output to console in JSON format.")
    private boolean json;

    @Getter
    @ConfigProperty(name = "quarkus.application.version", defaultValue = "1.0.0")
    String appVersion;
    @ConfigProperty(name = "app.timestamp", defaultValue = "1-1-1")
    String appBuildTime;

    @CommandLine.ParentCommand
    CatsCommand catsCommand;

    @Override
    public void run() {
        ConsoleUtils.initTerminalWidth(catsCommand.spec);
        String imageType = ImageInfo.inImageRuntimeCode() ? "native" : "uber-jar";
        String osName = System.getProperty("os.name");
        String osVersion = System.getProperty("os.version");
        String osArch = System.getProperty("os.arch");
        int terminalWidth = ConsoleUtils.getTerminalWidth();
        String terminalType = ConsoleUtils.getTerminalType();
        String shell = ConsoleUtils.getShell();

        CatsInfo catsInfo = new CatsInfo(osName, osVersion, osArch, appVersion, imageType, appBuildTime, terminalWidth, terminalType, shell);

        if (json) {
            displayJson(catsInfo);
        } else {
            displayText(catsInfo);
        }

    }

    void displayJson(CatsInfo catsInfo) {
        logger.noFormat(JsonUtils.GSON.toJson(catsInfo));
    }

    void displayText(CatsInfo catsInfo) {
        String sep = ConsoleUtils.dotSeparator();
        logger.noFormat("{} {}{}{}{}{}",
                ConsoleStyleUtils.brand("CATS"), AnsiUtils.dim(catsInfo.version),
                sep, AnsiUtils.dim(catsInfo.imageType),
                sep, AnsiUtils.dim("built " + catsInfo.buildTime));
        logger.noFormat("  {}  {} {} {}",
                AnsiUtils.dim("%-10s".formatted("OS")),
                catsInfo.osName, catsInfo.osVersion, AnsiUtils.dim("(" + catsInfo.osArch + ")"));
        logger.noFormat("  {}  {}{}{}",
                AnsiUtils.dim("%-10s".formatted("Terminal")),
                catsInfo.terminalType, sep, AnsiUtils.dim(catsInfo.terminalWidth + " cols"));
        logger.noFormat("  {}  {}",
                AnsiUtils.dim("%-10s".formatted("Shell")),
                catsInfo.shell);
        logger.noFormat("  {}  {}{}{}",
                AnsiUtils.dim("%-10s".formatted("Styling")),
                capability("colors", Ansi.isEnabled()), sep, capability("hyperlinks", Ansi.isEnabled() && TerminalHyperlinkPolicy.isSupported()));
    }

    private static String capability(String name, boolean enabled) {
        return enabled ? AnsiUtils.green("✔") + " " + name : AnsiUtils.dim("✖ " + name);
    }

    /**
     * A record representing information about Cats, including details about the operating system,
     * Cats version, image type, build time, terminal properties, and shell information.
     *
     * @param osName        the name of the operating system
     * @param osVersion     the version of the operating system
     * @param osArch        the architecture of the operating system
     * @param version       the version of Cats
     * @param imageType     the type of the Cats image
     * @param buildTime     the build time of the Cats image
     * @param terminalWidth the width of the terminal
     * @param terminalType  the type of the terminal
     * @param shell         the shell used by Cats
     */
    public record CatsInfo(String osName, String osVersion, String osArch, String version, String imageType,
                           String buildTime, int terminalWidth, String terminalType, String shell) {
    }
}
