package com.endava.cats.util;

import com.endava.cats.command.CatsExitCode;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import picocli.CommandLine;

import java.util.List;
import java.util.Optional;

/**
 * Custom exception handler for picocli: prints the usage error with the offending flags highlighted, "did you mean"
 * suggestions for mistyped options or subcommands, and the help command of the subcommand that failed.
 * The full argument list is never echoed, so secrets supplied on the command line cannot leak into the output.
 */
public class CatsParamExceptionHandler implements CommandLine.IParameterExceptionHandler {
    private static final int MAX_SUGGESTIONS = 3;
    private static final String ROOT_COMMAND = "cats";

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(CatsParamExceptionHandler.class);

    @Override
    public int handleParseException(CommandLine.ParameterException ex, String[] args) {
        logger.fatal("{}", ConsoleStyleUtils.commandHintsIn(String.valueOf(ex.getMessage()), AnsiUtils::bold, AnsiUtils::yellow));
        suggestions(ex).ifPresent(suggestions -> logger.fatal("{} {}", AnsiUtils.dim("Did you mean"),
                String.join(AnsiUtils.dim(", "), suggestions.stream().map(AnsiUtils::cyan).toList()) + AnsiUtils.dim("?")));
        logger.fatal("{} {} {}", AnsiUtils.dim("See"), AnsiUtils.cyan(helpCommand(ex)), AnsiUtils.dim("for the full list of arguments"));

        return CatsExitCode.USAGE;
    }

    private static Optional<List<String>> suggestions(CommandLine.ParameterException ex) {
        if (!(ex instanceof CommandLine.UnmatchedArgumentException unmatched)) {
            return Optional.empty();
        }
        List<String> suggestions = unmatched.getSuggestions().stream().limit(MAX_SUGGESTIONS).toList();
        return suggestions.isEmpty() ? Optional.empty() : Optional.of(suggestions);
    }

    private static String helpCommand(CommandLine.ParameterException ex) {
        String command = Optional.ofNullable(ex.getCommandLine())
                .map(CommandLine::getCommandSpec)
                .map(CommandLine.Model.CommandSpec::qualifiedName)
                .filter(name -> !name.isBlank())
                .orElse(ROOT_COMMAND);
        return command + " --help";
    }
}
