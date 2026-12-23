package com.endava.cats.command;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.VersionProvider;
import com.google.gson.JsonParser;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.logging.PrettyLevel;
import io.quarkus.arc.Unremovable;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import jakarta.inject.Inject;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * Generates payloads based on the OpenAPI contract and supplied arguments.
 */
@CommandLine.Command(
        name = "generate",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Generates valid requests based on the given OpenAPI spec",
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful program execution",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: contract could not be parsed or payload could not be generated"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Generate payloads for a POST on /test from a given OpenAPI contract:",
                "    cats generate -c openapi.yml -X POST -p /test",
                "", "  Generate pretty-printed payloads using a deterministic seed:",
                "    cats generate -c openapi.yml -X POST -p /test --seed 42 --pretty"},
        versionProvider = VersionProvider.class)
@Unremovable
public class GenerateCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();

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

    @CommandLine.Option(names = {"-X", "--httpMethod"},
            description = "The HTTP method. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    HttpMethod httpMethod = HttpMethod.POST;

    @CommandLine.Option(names = {"-p", "--path"},
            description = "The path to generate the payload for", required = true)
    private String path;

    @CommandLine.Option(names = {"--limit"},
            description = "Max number of payloads to return. This might be useful when request body uses oneOf/anyOf combinations")
    private int limit;

    @CommandLine.Option(names = {"-v", "--verbose"},
            description = "Increase console output verbosity. Repeat for more detail: @|bold -v|@ diagnostic info, @|bold -vv|@ / @|bold -vvv|@ full debug trace (all internal logs and stacktraces)")
    private boolean[] verbose = new boolean[0];

    @CommandLine.Option(names = {"--pretty"},
            description = "Pretty print output")
    private boolean pretty;

    @CommandLine.Option(names = {"--contentType"},
            description = "Generate payloads for this request media type.")
    private String contentType;

    @CommandLine.Option(names = {"-L", "--selfReferenceDepth"},
            description = "Max depth for request objects having cyclic dependencies. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private int selfReferenceDepth = 2;

    @CommandLine.Option(names = {"--useExamples"}, negatable = true, fallbackValue = "true",
            description = "When set to @|bold true|@, it will use request body examples, schema examples and primitive properties examples from the OpenAPI contract when available. " +
                    "This is equivalent of using @|bold,underline --useRequestBodyExamples|@ @|bold,underline --useSchemaExamples|@ @|bold,underline --usePropertyExamples|@ @|bold,underline --useResponseBodyExamples|@." +
                    "Default: @|bold,underline true|@")
    private Boolean useExamples;

    @CommandLine.Option(names = {"--seed"},
            description = "The seed to be used for random number generation. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private long seed;

    FuzzingDataFactory fuzzingDataFactory;
    CatsGlobalContext globalContext;
    ProcessingArguments processingArguments;

    @Inject
    public GenerateCommand(FuzzingDataFactory fuzzingDataFactory, CatsGlobalContext globalContext, ProcessingArguments processingArguments) {
        this.fuzzingDataFactory = fuzzingDataFactory;
        this.globalContext = globalContext;
        this.processingArguments = processingArguments;
    }

    private int exitCodeDueToErrors = CatsExitCode.OK;

    @Override
    public void run() {
        exitCodeDueToErrors = CatsExitCode.OK;
        String previousContentType = processingArguments.isCustomContentTypeSupplied() ? processingArguments.getDefaultContentType() : null;
        try {
            processingArguments.setSelfReferenceDepth(this.selfReferenceDepth);
            processingArguments.setUseExamples(this.useExamples);
            if (contentType != null) {
                processingArguments.setContentType(contentType);
            }
            CatsRandom.initRandom(seed);

            applyVerbosity();
            printResult(generatePayloads());
        } catch (CatsUsageException e) {
            logger.fatal("Invalid overlay or input: {}", e.getMessage());
            exitCodeDueToErrors = CatsExitCode.USAGE;
        } catch (IOException | IllegalArgumentException e) {
            logger.fatal("Something went wrong while running CATS: {}", e.toString());
            logger.debug("Stacktrace: {}", e);
            exitCodeDueToErrors = CatsExitCode.RUNTIME_ERROR;
        } finally {
            if (contentType != null) {
                processingArguments.setContentType(previousContentType);
            }
        }
    }

    private List<String> generatePayloads() throws IOException {
        OpenAPI openAPI = OpenApiUtils.readOpenApi(contract, Optional.ofNullable(overlays).orElse(Collections.emptyList()), strictOverlay);
        checkOpenAPI(openAPI);
        globalContext.init(openAPI, List.of(processingArguments.getDefaultContentType()), new Properties(), null, Set.of(), Set.of());

        PathItem pathItem = openAPI.getPaths().entrySet().stream()
                .filter(openApiPath -> openApiPath.getKey().equalsIgnoreCase(path))
                .map(Map.Entry::getValue).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Provided path does not exist!"));
        return fuzzingDataFactory.fromPathItemForGeneration(path, pathItem, openAPI).stream()
                .filter(data -> data.getMethod().equals(httpMethod))
                .map(FuzzingData::getPayload)
                .toList();
    }

    void printResult(List<String> filteredBasedOnHttpMethod) {
        List<String> toPrintList = filteredBasedOnHttpMethod.stream()
                .limit(limit > 0 ? limit : filteredBasedOnHttpMethod.size())
                .toList();

        if (pretty) {
            toPrintList = toPrintList.stream()
                    .map(JsonParser::parseString)
                    .map(JsonUtils.GSON::toJson).toList();
        }

        Object toPrint = toPrintList.size() == 1 ? toPrintList.getFirst() : toPrintList;

        logger.noFormat(toPrint.toString());
    }

    private void applyVerbosity() {
        int level = verbose == null ? 0 : verbose.length;
        CatsUtil.setCatsLogLevel(level >= 2 ? "ALL" : "INFO");
        if (level >= 2) {
            PrettyLogger.enableLevels(PrettyLevel.values());
        } else if (level == 1) {
            PrettyLogger.enableLevels(PrettyLevel.CONFIG, PrettyLevel.INFO, PrettyLevel.WARNING, PrettyLevel.ERROR, PrettyLevel.FATAL);
        } else {
            PrettyLogger.enableLevels(PrettyLevel.CONFIG, PrettyLevel.FATAL);
        }
    }

    private void checkOpenAPI(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null || openAPI.getPaths().isEmpty()) {
            throw new IllegalArgumentException("Provided OpenAPI specs are invalid!");
        }
    }

    @Override
    public int getExitCode() {
        return exitCodeDueToErrors;
    }
}
