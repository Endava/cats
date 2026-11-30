package com.endava.cats.util;

import com.endava.cats.command.CatsExitCode;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import picocli.CommandLine;

/**
 * Custom exception handler for picocli.
 */
public class CatsParamExceptionHandler implements CommandLine.IParameterExceptionHandler {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(CatsParamExceptionHandler.class);

    @Override
    public int handleParseException(CommandLine.ParameterException ex, String[] args) {
        logger.fatal(AnsiUtils.red("{}"), ex.getMessage());
        logger.fatal(AnsiUtils.bold("Try cats --help for the full list of arguments"));

        return CatsExitCode.USAGE;
    }
}
