package com.endava.cats.command;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.IgnoreArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.command.model.CommandContext;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.fuzzer.FuzzerTypes;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.util.VersionProvider;
import io.quarkus.arc.Unremovable;
import jakarta.inject.Inject;
import picocli.CommandLine;

import java.util.List;
import java.util.Map;

/**
 * Runs continuous fuzzing based on random payloads, rather than pre-defined fuzzers.
 */
@CommandLine.Command(
        name = "random",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Run continuous fuzzing based on random mutators, rather than pre-defined fuzzers",
        abbreviateSynopsis = true,
        synopsisHeading = "%nUsage: ",
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful execution and quality gate passed",
                "@|bold 1|@:Fuzzing findings violated the quality gate",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: an execution or I/O error occurred",
                "@|bold 130|@:Execution cancelled by user"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Run continuous fuzzing for path /my-path for 100 seconds and match 500 http response codes:",
                "    cats random -H header=value -X POST -p /my-path -s http://localhost:8080 --mc 500 --stopAfterTimeInSec 100  ",
                "", "   Run continuous fuzzing for path /my-path and match 500 http response codes and stop after 10 errors:",
                "    cats random -H header=value -X POST -p /my-path -s http://localhost:8080 --mc 500 --stopAfterErrors 10"},
        versionProvider = VersionProvider.class)
@Unremovable
public class RandomCommand implements Runnable, CommandLine.IExitCodeGenerator {

    @CommandLine.Mixin
    ConfigOptions configOptions;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline API Options:|@%n", exclusive = false)
    ApiArguments apiArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Authentication Options:|@%n", exclusive = false)
    AuthArguments authArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Reporting Options:|@%n", exclusive = false)
    ReportingArguments reportingArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Match Options:|@%n", exclusive = false)
    MatchArguments matchArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Ignore Options:|@%n", exclusive = false)
    IgnoreArguments ignoreArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Files Options:|@%n", exclusive = false)
    FilesArguments filesArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Stop Options:|@%n", exclusive = false, multiplicity = "1")
    StopArguments stopArguments;

    @CommandLine.Option(names = {"-X", "--httpMethod"},
            description = "The HTTP method. If not supplied, all HTTP methods in the contract will be fuzzed.")
    HttpMethod httpMethod;

    @CommandLine.Option(names = {"--contentType"},
            description = "A custom mime type if the OpenAPI contract/spec uses content type negotiation versioning")
    private String contentType;
    @CommandLine.Option(names = {"--oneOfSelection", "--anyOfSelection"},
            description = "A @|bold name=value|@ list of discriminator names and values that can be used to filter request payloads when objects use oneOf or anyOf definitions" +
                    " which result in multiple payloads for a single endpoint and http method", split = ",")
    Map<String, String> xxxOfSelections;

    @CommandLine.Option(names = {"-p", "--path"},
            description = "An API path for continuous fuzzing. If not supplied, all paths in the contract will be fuzzed.")
    String path;

    @CommandLine.Option(names = {"--seed"},
            description = "The seed to be used for random number generation. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private long seed;

    @CommandLine.Option(names = {"--responseStatusField"},
            description = "Dot-separated JSON response field (e.g. @|bold result.providerCode|@) containing the effective HTTP status code (100-599) when an API wraps errors inside HTTP 200 envelopes.")
    private String responseStatusField;

    @Inject
    ProcessingArguments processingArguments;

    @CommandLine.ParentCommand
    CatsCommand catsCommand;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Override
    public void run() {
        // these are all throwing a ParameterException in case a mandatory argument is not provided
        apiArguments.validateRequired(spec);

        CommandContext context = new CommandContext();
        context.setFuzzerType(FuzzerTypes.RANDOM);
        context.setFilesArguments(filesArguments);
        context.setContentType(contentType);
        context.setXxxOfSelections(xxxOfSelections);
        context.setSeed(seed);
        if (path != null) {
            context.setPaths(List.of(path));
        }
        if (httpMethod != null) {
            context.setHttpMethods(List.of(httpMethod));
        }

        runWithStatusField(context);
    }

    private void runWithStatusField(CommandContext context) {
        String previousStatusField = processingArguments.getResponseStatusField();
        try {
            if (responseStatusField != null) {
                processingArguments.setResponseStatusField(responseStatusField);
            }
            catsCommand.runWithContext(context);
        } finally {
            processingArguments.setResponseStatusField(previousStatusField);
        }
    }

    @Override
    public int getExitCode() {
        return catsCommand.getExitCode();
    }
}
