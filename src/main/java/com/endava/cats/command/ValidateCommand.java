package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.command.model.ValidContractEntry;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiParseResult;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.VersionProvider;
import io.github.ludovicianul.prettylogger.PrettyLogger;
import io.github.ludovicianul.prettylogger.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import picocli.CommandLine;

import java.util.List;

/**
 * Performs strict validation for a given OpenAPI spec.
 */
@CommandLine.Command(
        name = "validate",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Performs strict validation for a given OpenAPI spec",
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:OpenAPI specification is valid",
                "@|bold 1|@:OpenAPI specification has validation errors",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: specification file could not be read"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Check if a given OpenAPI contract is valid:",
                "    cats validate -c openapi.yml"},
        versionProvider = VersionProvider.class)
@Unremovable
public class ValidateCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();
    private int exitCode = CatsExitCode.OK;

    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.Option(names = {"-c", "--contract"},
            description = "The OpenAPI contract/spec", required = true)
    private String contract;

    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output to console in JSON format")
    private boolean json;

    @CommandLine.Option(names = {"--detailed"},
            description = "Display details about why contract is not valid")
    private boolean detailed;

    @Override
    public void run() {
        boolean isValid = true;
        boolean ioError = false;
        List<String> reasons = List.of("valid");
        String version = "N/A";
        try {
            OpenApiParseResult parseResult = OpenApiUtils.readAsParseResult(contract);
            version = parseResult.getVersion().name();

            if (!parseResult.getSwaggerParseResult().getMessages().isEmpty()) {
                isValid = false;
                reasons = parseResult.getSwaggerParseResult().getMessages();
            }
        } catch (java.io.IOException e) {
            isValid = false;
            ioError = true;
            reasons = List.of(e.toString());
        } catch (Exception e) {
            isValid = false;
            reasons = List.of(e.toString());
        }
        ValidContractEntry validContractEntry = new ValidContractEntry(isValid, version, reasons);
        exitCode = isValid ? CatsExitCode.OK : (ioError ? CatsExitCode.RUNTIME_ERROR : CatsExitCode.FINDINGS);

        printEntry(validContractEntry);
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    private void printEntry(ValidContractEntry validContractEntry) {
        if (json) {
            displayJson(validContractEntry);
        } else {
            displayText(validContractEntry);
        }
    }

    void displayJson(ValidContractEntry validContractEntry) {
        logger.noFormat(JsonUtils.GSON.toJson(validContractEntry));
    }

    void displayText(ValidContractEntry validContractEntry) {
        logger.noFormat("Key           | Value");
        logger.noFormat("------------- | --------------------");
        logger.noFormat("Is Valid?     | " + validContractEntry.valid());
        logger.noFormat("Version       | " + validContractEntry.version());
        if (detailed) {
            displayReasonLine(validContractEntry);
        }
    }

    void displayReasonLine(ValidContractEntry validContractEntry) {
        validContractEntry.reasons().forEach(reason -> logger.noFormat("Reason        | " + reason));
    }
}
