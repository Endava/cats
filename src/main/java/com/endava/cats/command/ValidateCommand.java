package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.command.model.ValidContractEntry;
import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiParseResult;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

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

    @CommandLine.Option(names = {"--overlay"}, split = ",",
            description = "OpenAPI Overlay 1.0/1.1 YAML/JSON file(s) applied to the contract in supplied order. Repeatable or comma-separated.")
    private List<File> overlays;

    @CommandLine.Option(names = {"--strictOverlay"},
            description = "Fail with exit code 2 if any OpenAPI Overlay action target matches zero nodes.")
    private boolean strictOverlay;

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
        boolean usageError = false;
        List<String> reasons = List.of("valid");
        String version = "N/A";
        try {
            OpenApiParseResult parseResult = OpenApiUtils.readAsParseResult(
                    contract, Optional.ofNullable(overlays).orElse(Collections.emptyList()), strictOverlay);
            version = parseResult.getVersion().name();

            if (!parseResult.getSwaggerParseResult().getMessages().isEmpty()) {
                isValid = false;
                reasons = parseResult.getSwaggerParseResult().getMessages();
            }
        } catch (CatsUsageException e) {
            isValid = false;
            usageError = true;
            reasons = List.of(e.getMessage());
        } catch (IOException e) {
            isValid = false;
            ioError = true;
            reasons = List.of(e.toString());
        } catch (Exception e) {
            isValid = false;
            reasons = List.of(e.toString());
        }
        ValidContractEntry validContractEntry = new ValidContractEntry(isValid, version, reasons);
        exitCode = resolveExitCode(isValid, usageError, ioError);

        printEntry(validContractEntry);
    }

    private static int resolveExitCode(boolean isValid, boolean usageError, boolean ioError) {
        if (isValid) {
            return CatsExitCode.OK;
        }
        if (usageError) {
            return CatsExitCode.USAGE;
        }
        return ioError ? CatsExitCode.RUNTIME_ERROR : CatsExitCode.FINDINGS;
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
        String sep = ConsoleUtils.dotSeparator();
        String specName = specificationName(validContractEntry.version());
        String status = validContractEntry.valid()
                ? AnsiUtils.boldGreen("✔") + " " + AnsiUtils.bold("Valid " + specName + " contract")
                : AnsiUtils.boldRed("✖") + " " + AnsiUtils.bold("Invalid " + specName + " contract");
        String contractSuffix = contract != null ? "  " + AnsiUtils.dim(contract) : "";
        logger.noFormat("{}{}{}{}", status, contractSuffix, sep, formatIssueHint(validContractEntry));
        if (detailed) {
            displayReasonLine(validContractEntry);
        }
    }

    private static String specificationName(String version) {
        return switch (String.valueOf(version)) {
            case "V20" -> "Swagger 2.0";
            case "V30" -> "OpenAPI 3.0";
            case "V31" -> "OpenAPI 3.1";
            default -> "OpenAPI";
        };
    }

    private String formatIssueHint(ValidContractEntry entry) {
        if (entry.valid()) {
            return AnsiUtils.dim("0 issues");
        }
        String issues = AnsiUtils.boldRed(ConsoleUtils.pluralize(entry.reasons().size(), "issue"));
        return detailed ? issues : issues + " " + AnsiUtils.dim("(use ") + AnsiUtils.cyan("--detailed") + AnsiUtils.dim(")");
    }

    void displayReasonLine(ValidContractEntry validContractEntry) {
        String mark = validContractEntry.valid() ? AnsiUtils.green("✔") : AnsiUtils.red("✖");
        validContractEntry.reasons().forEach(reason -> logger.noFormat("  {} {}", mark, reason));
    }
}
