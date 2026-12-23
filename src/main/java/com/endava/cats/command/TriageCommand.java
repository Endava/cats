package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.command.triage.ReproducerScriptRenderer;
import com.endava.cats.command.triage.TriageEngine;
import com.endava.cats.command.triage.TriageConsoleRenderer;
import com.endava.cats.command.triage.TriageOptions;
import com.endava.cats.command.triage.TriageReport;
import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.config.ResponseStatusMappingConfig;
import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.inject.Inject;
import lombok.Getter;
import org.apache.commons.lang3.StringUtils;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Contract-aware triage of the report's problems per occurrence (one problem on one operation), live fix verification ({@code --verify}), {@code --refData} mining from
 * successful {@code 2XX} exchanges, OpenAPI contract-drift patch generation, and {@code --correlations} synthesis.
 */
@CommandLine.Command(
        name = "triage",
        aliases = {"diagnose", "doctor"},
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Triage the problems of a CATS report per operation (root-cause category, diagnosis, remediation, reproducer), verify fixes live against a server, mine working --refData from 2XX exchanges, and generate OpenAPI contract patches and --correlations rules.",
        abbreviateSynopsis = true,
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Report triaged (and every server-error occurrence FIXED when --verify is enabled)",
                "@|bold 1|@:A server-error (5XX) problem occurrence is not FIXED (still failing or inconclusive) during --verify",
                "@|bold 2|@:Usage error: wrong input, missing report folder, or report without problems written by this CATS version",
                "@|bold 3|@:Runtime error: an I/O or internal execution error occurred"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Triage the error problems of the default cats-report folder:",
                "    cats triage",
                "", "  Triage both error and warning problems, as JSON:",
                "    cats triage --includeWarnings -j",
                "", "  Replay 1 representative test per problem occurrence against a live server to verify fixes:",
                "    cats triage -r cats-report --verify -s http://localhost:8080",
                "", "  Mine a ready-to-use --refData file from 2XX exchanges and synthesize --correlations rules:",
                "    cats triage -r cats-report -c openapi.yml --exportRefData refData.yml --exportCorrelations correlations.yml",
                "", "  Generate an OpenAPI Overlay 1.0.0 document for undocumented status codes observed during the run:",
                "    cats triage -r cats-report -c openapi.yml --exportContractPatch contract-overlay.yml"},
        synopsisHeading = "%nUsage: ",
        versionProvider = VersionProvider.class)
@Unremovable
public class TriageCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();

    @Inject
    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.Option(names = {"-r", "--report"}, defaultValue = "cats-report",
            description = "The CATS report folder containing Test*.json files (default: ${DEFAULT-VALUE}).")
    String reportFolder = "cats-report";

    @CommandLine.Option(names = {"-c", "--contract"},
            description = "Optional OpenAPI contract used to detect undocumented status codes, validate synthesized field names and type placeholder values.")
    String contractPath;

    @CommandLine.Option(names = {"--overlay"}, split = ",",
            description = "OpenAPI Overlay 1.0/1.1 YAML/JSON file(s) applied on top of --contract before detecting contract drift.")
    List<File> overlays;

    @CommandLine.Option(names = {"--strictOverlay"},
            description = "Fail with exit code 2 if any OpenAPI Overlay action target matches zero nodes.")
    boolean strictOverlay;

    @CommandLine.Option(names = {"--includeResponseFields"},
            description = "When generating --exportContractPatch, also emit OpenAPI Overlay actions for undeclared top-level 2XX JSON response properties.")
    boolean includeResponseFields;

    @CommandLine.Option(names = {"-s", "--server"},
            description = "Optional target server base URL override when running --verify.")
    String serverUrl;

    @CommandLine.Option(names = {"-H", "--header"},
            description = "Optional header(s) (name=value) to override when replaying problem occurrences with --verify.")
    Map<String, String> customHeaders = new LinkedHashMap<>();

    @CommandLine.Option(names = {"--verify"},
            description = "Replay 1 representative request per problem occurrence against the server and report FIXED, STILL_FAILING or INCONCLUSIVE.")
    boolean verify;

    @CommandLine.Option(names = {"--responseStatusField"},
            description = "Dot-separated JSON response field (e.g. @|bold result.providerCode|@) containing the effective HTTP status code (100-599) when verifying envelope APIs with --verify.")
    String responseStatusField;

    @CommandLine.Option(names = {"--showReproducers"},
            description = "Include full curl commands in console output. JSON and --exportReproducers always retain them.")
    boolean showReproducers;

    @CommandLine.Option(names = {"--includeWarnings"},
            description = "Include warning test cases in triage. By default only errors are triaged.")
    boolean includeWarnings;

    @CommandLine.Option(names = {"--exportCorrelations"},
            description = "Write synthesized --correlations YAML rules inferred from 4XX validation errors to the given file.")
    String exportCorrelationsFile;

    @CommandLine.Option(names = {"--exportRefData"},
            description = "Mine working path parameters and resource IDs from 2XX exchanges in the report and write a ready-to-use --refData YAML file.")
    String exportRefDataFile;

    @CommandLine.Option(names = {"--exportContractPatch"},
            description = "Write an OpenAPI Overlay 1.0.0 YAML document containing undocumented status codes observed during the run.")
    String exportContractPatchFile;

    @CommandLine.Option(names = {"--exportReproducers"},
            description = "Write a shell script with one minimal curl reproducer per problem occurrence.")
    String exportReproducersFile;

    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output the triage report as JSON.")
    boolean json;

    UnaryOperator<String> environment = System::getenv;

    @Getter
    private int exitCode = CatsExitCode.OK;

    @Getter
    private TriageReport lastReport;

    @Override
    public void run() {
        try (var _ = FingerprintingContext.useIfPresent(configOptions != null ? configOptions.getProjectConfig() : null)) {
            Path folder = Paths.get(reportFolder);
            if (!Files.isDirectory(folder)) {
                throw new IllegalArgumentException("Report directory does not exist: " + folder);
            }
            lastReport = new TriageEngine(triageOptions()).triage(folder, loadOpenApiIfSupplied());
            writeExports(lastReport);
            renderReport(lastReport);
            exitCode = verify && TriageEngine.hasUnfixedServerCrash(lastReport) ? CatsExitCode.FINDINGS : CatsExitCode.OK;
        } catch (CatsUsageException | UnsupportedReportException | IllegalArgumentException e) {
            logger.error("Cannot triage CATS report: {}", e.getMessage());
            exitCode = CatsExitCode.USAGE;
        } catch (IOException | RuntimeException e) {
            logger.error("Failed to triage CATS report: {}", e.getMessage());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        }
    }

    private TriageOptions triageOptions() {
        Map<String, String> responseRefs = StringUtils.isBlank(contractPath)
                ? Map.of() : OpenApiUtils.readComponentResponseRefs(contractPath);
        Set<String> declaredSchemas = StringUtils.isBlank(contractPath)
                ? Set.of() : OpenApiUtils.readDeclaredComponentSchemas(contractPath);
        return new TriageOptions(includeWarnings, verify, serverUrl, customHeaders, environment,
                includeResponseFields, responseRefs, declaredSchemas, effectiveResponseStatusMapping());
    }

    private ResponseStatusMappingConfig effectiveResponseStatusMapping() {
        CatsProjectConfig projectConfig = configOptions != null ? configOptions.getProjectConfig() : null;
        ResponseStatusMappingConfig base = projectConfig != null
                ? projectConfig.responseStatusMapping() : ResponseStatusMappingConfig.EMPTY;
        return base.withFieldOverride(responseStatusField);
    }

    private OpenAPI loadOpenApiIfSupplied() {
        if (StringUtils.isBlank(contractPath)) {
            return null;
        }
        try {
            return OpenApiUtils.readOpenApi(contractPath, Optional.ofNullable(overlays).orElse(Collections.emptyList()), strictOverlay);
        } catch (CatsUsageException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            logger.warn("Could not read contract {}: {}", contractPath, e.getMessage());
            return null;
        }
    }

    private void writeExports(TriageReport report) throws IOException {
        writeIfRequested(exportCorrelationsFile, report.synthesizedCorrelationsYaml());
        writeIfRequested(exportRefDataFile, report.minedRefDataYaml());
        writeIfRequested(exportContractPatchFile, report.contractPatchYaml());
        writeIfRequested(exportReproducersFile, ReproducerScriptRenderer.render(report));
    }

    private static void writeIfRequested(String file, String content) throws IOException {
        if (StringUtils.isNotBlank(file)) {
            Path targetPath = Paths.get(file);
            if (targetPath.getParent() != null) {
                Files.createDirectories(targetPath.getParent());
            }
            Files.writeString(targetPath, content, StandardCharsets.UTF_8);
        }
    }

    private void renderReport(TriageReport report) {
        if (json) {
            logger.noFormat(JsonUtils.GSON.toJson(report));
            return;
        }
        TriageConsoleRenderer.render(logger, report, showReproducers);
    }

}
