package com.endava.cats;

import com.endava.cats.command.CatsCommand;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import picocli.CommandLine;

@QuarkusTest
class KebabCaseOptionNormalizerTest {

    @Inject
    CatsCommand catsCommand;

    @Inject
    CommandLine.IFactory factory;

    @ParameterizedTest
    @CsvSource({
            "--skip-fuzzers,--skipFuzzers",
            "--stop-after-time-in-sec,--stopAfterTimeInSec",
            "--export-refdata,--exportRefData",
            "--export-ref-data,--exportRefData",
            "--no-env-file,--noEnvFile",
            "--config-file,--configFile",
            "--no-strict-types,--no-strictTypes",
            "--no-reuse-successful-resources,--no-reuseSuccessfulResources",
            "--no-preseed-collection-gets,--no-preseedCollectionGets",
            "--no-use-examples,--no-useExamples",
            "--no-fail-on-new-variants,--no-failOnNewVariants",
            "--no-color,--no-color",
            "--rfc-7396,--rfc7396"
    })
    void shouldNormalizeRootKebabCaseOptionsToCamelCase(String input, String expected) {
        CommandLine root = new CommandLine(catsCommand, factory);

        String[] result = KebabCaseOptionNormalizer.normalize(root, input);

        Assertions.assertThat(result).containsExactly(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "triage,--include-warnings,--includeWarnings",
            "triage,--show-reproducers,--showReproducers",
            "triage,--export-refdata,--exportRefData",
            "triage,--export-ref-data,--exportRefData",
            "triage,--export-correlations,--exportCorrelations",
            "triage,--export-contract-patch,--exportContractPatch",
            "triage,--export-reproducers,--exportReproducers",
            "replay,--export-flow,--exportFlow",
            "compare,--fail-on-new-warnings,--failOnNewWarnings",
            "diff,--fail-on-new-warnings,--failOnNewWarnings",
            "compare,--fail-on-new-variants,--failOnNewVariants",
            "compare,--no-fail-on-new-variants,--no-failOnNewVariants",
            "compare,--fail-on-not-comparable,--failOnNotComparable",
            "compare,--no-fail-on-not-comparable,--no-failOnNotComparable",
            "tr,--include-warnings,--includeWarnings",
            "list,--fields-fuzzing-strategies,--fieldsFuzzingStrategies"
    })
    void shouldNormalizeSubcommandAliasAndAbbreviatedSubcommandOptions(String subcommand, String input, String expected) {
        CommandLine root = new CommandLine(catsCommand, factory).setAbbreviatedSubcommandsAllowed(true);

        String[] result = KebabCaseOptionNormalizer.normalize(root, subcommand, input);

        Assertions.assertThat(result).containsExactly(subcommand, expected);
    }

    @Test
    void shouldPreserveInlineEqualsValueVerbatim() {
        CommandLine root = new CommandLine(catsCommand, factory);

        String[] result = KebabCaseOptionNormalizer.normalize(root,
                "triage", "--export-ref-data=my-ref-data.yml", "--config-file=my-config.properties");

        Assertions.assertThat(result).containsExactly(
                "triage", "--exportRefData=my-ref-data.yml", "--configFile=my-config.properties");
    }

    @Test
    void shouldNotRewriteOptionValuesOrTokensAfterEndOfOptionsMarker() {
        CommandLine root = new CommandLine(catsCommand, factory);

        String[] result = KebabCaseOptionNormalizer.normalize(root,
                "--match-response-regex", "--skip-fuzzers", "-H", "--dry-run", "--", "--skip-fuzzers");

        Assertions.assertThat(result).containsExactly(
                "--matchResponseRegex", "--skip-fuzzers", "-H", "--dry-run", "--", "--skip-fuzzers");
    }

    @Test
    void shouldKeepShortFlagsCaseSensitiveAndUnknownOptionsUntouched() {
        CommandLine root = new CommandLine(catsCommand, factory);

        String[] result = KebabCaseOptionNormalizer.normalize(root,
                "-c", "openapi.yml", "-C", "-d", "-D", "--totally-unknown-option");

        Assertions.assertThat(result).containsExactly(
                "-c", "openapi.yml", "-C", "-d", "-D", "--totally-unknown-option");
    }

    @Test
    void shouldHandleRootFlagsBeforeSubcommandAndNotConfuseOptionValuesWithSubcommands() {
        CommandLine root = new CommandLine(catsCommand, factory);

        String[] withLeadingFlag = KebabCaseOptionNormalizer.normalize(root,
                "--no-color", "lint", "--skip-linters", "Versions");
        String[] withFileNamedLikeSubcommand = KebabCaseOptionNormalizer.normalize(root,
                "-c", "lint", "--skip-fuzzers", "HappyPath");

        Assertions.assertThat(withLeadingFlag).containsExactly("--no-color", "lint", "--skipLinters", "Versions");
        Assertions.assertThat(withFileNamedLikeSubcommand).containsExactly("-c", "lint", "--skipFuzzers", "HappyPath");
    }

    @Test
    void shouldParseNormalizedKebabCaseFlagsEndToEndWithPicocli() {
        CommandLine root = new CommandLine(catsCommand, factory)
                .setCaseInsensitiveEnumValuesAllowed(true)
                .setAbbreviatedOptionsAllowed(true)
                .setAbbreviatedSubcommandsAllowed(true);

        String[] normalized = KebabCaseOptionNormalizer.normalize(root,
                "triage", "--include-warnings", "--show-reproducers", "--export-refdata=ref.yml");
        CommandLine.ParseResult parsed = root.parseArgs(normalized);

        Assertions.assertThat(parsed.hasSubcommand()).isTrue();
        CommandLine.ParseResult sub = parsed.subcommand();
        Assertions.assertThat(sub.hasMatchedOption("--includeWarnings")).isTrue();
        Assertions.assertThat(sub.hasMatchedOption("--showReproducers")).isTrue();
        Assertions.assertThat(sub.matchedOptionValue("--exportRefData", "")).isEqualTo("ref.yml");
    }
}
