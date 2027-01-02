package com.endava.cats;

import com.endava.cats.config.CatsProjectConfig;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

@QuarkusTest
class CliExecutionPolicyTest {

    enum Mode {FAST, FULL}

    @CommandLine.Command(name = "cats", subcommands = {
            RunSub.class, SmokeSub.class, ReplaySub.class, TriageSub.class, CompareSub.class, InfoSub.class})
    static class RootCmd {
        @CommandLine.Option(names = "--dryRun")
        boolean dryRun;
        @CommandLine.Option(names = "-v")
        boolean[] verbosity;
        @CommandLine.Option(names = {"-H", "--header"})
        Map<String, String> headers;
        @CommandLine.Option(names = "--tags")
        List<String> tags;
        @CommandLine.Option(names = "--paths")
        Set<String> paths;
        @CommandLine.Option(names = "--out")
        String out;
        @CommandLine.Option(names = "--mode")
        String mode;
        @CommandLine.Option(names = "--count")
        int count;
        @CommandLine.Option(names = "--flag")
        boolean flag;
    }

    @CommandLine.Command(name = "run")
    static class RunSub {
        @CommandLine.Option(names = "--dryRun")
        boolean dryRun;
        @CommandLine.Option(names = "-v")
        boolean verbose;
        @CommandLine.Option(names = {"-H", "--header"})
        Map<String, String> headers;
        @CommandLine.Option(names = "--tags")
        List<String> tags;
        @CommandLine.Option(names = "--paths")
        Set<String> paths;
        @CommandLine.Option(names = "--out")
        File out;
        @CommandLine.Option(names = "--mode")
        Mode mode;
        @CommandLine.Option(names = "--count")
        String count;
        @CommandLine.Option(names = "--flag")
        Boolean flag;
    }

    @CommandLine.Command(name = "smoke")
    static class SmokeSub {
        @CommandLine.Option(names = "--dryRun")
        boolean dryRun;
        @CommandLine.Option(names = "-v")
        boolean[] verbosity;
    }

    @CommandLine.Command(name = "replay")
    static class ReplaySub {
        @CommandLine.Option(names = "--server")
        String server;
    }

    @CommandLine.Command(name = "triage")
    static class TriageSub {
        @CommandLine.Option(names = "--verify")
        boolean verify;
        @CommandLine.Option(names = "--server")
        String server;
        @CommandLine.Option(names = "--exportCorrelations")
        File exportCorrelations;
        @CommandLine.Option(names = "--exportRefData")
        File exportRefData;
        @CommandLine.Option(names = "--exportContractPatch")
        File exportContractPatch;
        @CommandLine.Option(names = "--exportReproducers")
        File exportReproducers;
    }

    @CommandLine.Command(name = "compare")
    static class CompareSub {
        @CommandLine.Option(names = "--markdownOut")
        File markdownOut;
    }

    @CommandLine.Command(name = "info")
    static class InfoSub {
    }

    @Test
    void shouldApplyExplicitRootOptionsConvertTypesAndMergeHeadersCaseInsensitively() {
        CommandLine cli = new CommandLine(new RootCmd());
        CommandLine.ParseResult rootOnly = cli.parseArgs("--dryRun");
        CliExecutionPolicy.applyExplicitOptions(rootOnly);
        Assertions.assertThat(CliExecutionPolicy.supportsDryRun(rootOnly)).isTrue();

        CommandLine.ParseResult runParsed = cli.parseArgs(
                "-vv", "-H", "Authorization=Bearer root", "-H", "X-Root=1",
                "--out", "report.json", "--mode", "full", "--count", "7", "--flag",
                "--tags", "a", "--paths", "/p1",
                "run", "-H", "authorization=Bearer sub", "--tags", "b");
        CliExecutionPolicy.applyExplicitOptions(runParsed);

        RunSub runSub = runParsed.subcommand().commandSpec().commandLine().getCommand();
        Assertions.assertThat(runSub.verbose).isTrue();
        Assertions.assertThat(runSub.out).isEqualTo(new File("report.json"));
        Assertions.assertThat(runSub.mode).isEqualTo(Mode.FULL);
        Assertions.assertThat(runSub.count).isEqualTo("7");
        Assertions.assertThat(runSub.flag).isTrue();
        Assertions.assertThat(runSub.headers)
                .containsEntry("X-Root", "1")
                .containsEntry("authorization", "Bearer sub")
                .doesNotContainKey("Authorization");
        Assertions.assertThat(runSub.tags).containsExactly("b");
        Assertions.assertThat(runSub.paths).containsExactly("/p1");

        CommandLine.ParseResult smokeParsed = cli.parseArgs("-vv", "smoke");
        CliExecutionPolicy.applyExplicitOptions(smokeParsed);
        SmokeSub smokeSub = smokeParsed.subcommand().commandSpec().commandLine().getCommand();
        Assertions.assertThat(smokeSub.verbosity).hasSize(2);
    }

    @Test
    void shouldEvaluateDryRunRequestsAndPolicyViolationsAcrossSubcommands() {
        CommandLine cli = new CommandLine(new RootCmd());
        CatsProjectConfig dryRunConfig = new CatsProjectConfig(
                Path.of("cats.yml"), true, Map.of("dryRun", "true"), Map.of("info", Map.of("dryRun", "false")),
                Map.of(), Map.of(), Map.of(), Map.of(), List.of(), Map.of(), new Properties(), Set.of(), List.of());

        CommandLine.ParseResult rootDryRun = cli.parseArgs("--dryRun");
        Assertions.assertThat(CliExecutionPolicy.dryRunRequested(rootDryRun, null)).isTrue();
        Assertions.assertThat(CliExecutionPolicy.violation(rootDryRun, true, true))
                .contains("--dryRun is unavailable for flow execution");
        Assertions.assertThat(CliExecutionPolicy.violation(rootDryRun, true, false)).isNull();

        CommandLine.ParseResult infoParsed = cli.parseArgs("info");
        Assertions.assertThat(CliExecutionPolicy.dryRunRequested(infoParsed, dryRunConfig)).isFalse();
        Assertions.assertThat(CliExecutionPolicy.dryRunRequested(infoParsed, null)).isFalse();
        Assertions.assertThat(CliExecutionPolicy.violation(infoParsed, true, false)).isNull();

        CommandLine.ParseResult smokeWithFlow = cli.parseArgs("smoke", "--dryRun");
        Assertions.assertThat(CliExecutionPolicy.supportsDryRun(smokeWithFlow)).isTrue();
        Assertions.assertThat(CliExecutionPolicy.dryRunRequested(smokeWithFlow, null)).isTrue();
        Assertions.assertThat(CliExecutionPolicy.violation(smokeWithFlow, false, true))
                .contains("'cats smoke' does not accept --functionalFlow");

        CommandLine.ParseResult runWithRootScope = cli.parseArgs("--paths", "/orders", "run");
        Assertions.assertThat(CliExecutionPolicy.violation(runWithRootScope, false, false))
                .contains("Root option --paths does not select operations for 'cats run'");
        Assertions.assertThat(CliExecutionPolicy.violation(runWithRootScope, true, false))
                .contains("--dryRun is unavailable for 'cats run'");

        CommandLine.ParseResult badReplay = cli.parseArgs("replay", "--server", "localhost:8080");
        Assertions.assertThat(CliExecutionPolicy.violation(badReplay, false, false))
                .contains("--server must be an absolute HTTP or HTTPS URL");
        CommandLine.ParseResult validReplay = cli.parseArgs("replay", "--server", "https://api.example.com");
        Assertions.assertThat(CliExecutionPolicy.violation(validReplay, false, false)).isNull();

        CommandLine.ParseResult badTriageVerify = cli.parseArgs("triage", "--verify", "--server", "ftp://bad");
        Assertions.assertThat(CliExecutionPolicy.violation(badTriageVerify, false, false))
                .contains("--server must be an absolute HTTP or HTTPS URL");
        Assertions.assertThat(CliExecutionPolicy.violation(badTriageVerify, true, false))
                .contains("--dryRun is unavailable for 'cats triage'");

        CommandLine.ParseResult triageExport = cli.parseArgs("triage", "--exportReproducers", "out");
        Assertions.assertThat(CliExecutionPolicy.violation(triageExport, true, false))
                .contains("--dryRun is unavailable for 'cats triage'");

        CommandLine.ParseResult compareWrite = cli.parseArgs("compare", "--markdownOut", "diff.md");
        Assertions.assertThat(CliExecutionPolicy.violation(compareWrite, true, false))
                .contains("--dryRun is unavailable for 'cats compare'");
        CommandLine.ParseResult compareReadOnly = cli.parseArgs("compare");
        Assertions.assertThat(CliExecutionPolicy.violation(compareReadOnly, true, false)).isNull();
    }
}
