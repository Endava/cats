package com.endava.cats.command;

import com.endava.cats.config.CatsConfigDefaultProvider;
import com.endava.cats.config.CatsProjectConfig;
import com.endava.cats.util.ConsoleUtils;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.fusesource.jansi.Ansi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import picocli.CommandLine;

import java.util.Map;

@QuarkusTest
class ConfigValueStylerTest {
    @Inject
    CommandLine.IFactory factory;

    private boolean previousAnsi;

    @BeforeEach
    void enableColors() {
        previousAnsi = Ansi.isEnabled();
        Ansi.setEnabled(true);
    }

    @AfterEach
    void restoreColors() {
        Ansi.setEnabled(previousAnsi);
    }

    @ParameterizedTest
    @ValueSource(strings = {"--callTimeout", "--edgeSpacesStrategy", "--envFile", "--extremePayloads", "--fillTimeBudget",
            "--followRedirects", "--httpMethods", "--ignoreResponseCodes", "--insecure", "--largeStringsSize", "--limitFuzzedFields",
            "--limitXxxOfCombinations", "--maxRateLimitRetries", "--maxRedirects", "--maxRequestsPerMinute", "--maxResponseBytes",
            "--maxRetryAfterInSec", "--output", "--profile", "--qualityGate", "--randomHeadersNumber", "--reuseSuccessfulResources",
            "--sanitizationStrategy", "--seed", "--selfReferenceDepth", "--showSecrets", "--skipReportingForIgnored",
            "--skipReportingForSuccess", "--skipReportingForWarning", "--stopAfterConsecutiveUnavailable", "--stopAfterErrors",
            "--stopAfterTests", "--stopAfterTimeInSec", "--useDefaults", "--usePropertyExamples", "--useRequestBodyExamples",
            "--useResponseBodyExamples", "--useSchemaExamples"})
    void shouldResolveEveryOptionPrintedInVerboseConfiguration(String optionName) {
        CommandLine.Model.CommandSpec spec = new CommandLine(CatsCommand.class, factory).getCommandSpec();

        Assertions.assertThat(spec.findOption(optionName)).as(optionName).isNotNull();
    }

    @Test
    void shouldHighlightOnlyOptionsSuppliedOnTheCommandLine() {
        CommandLine commandLine = new CommandLine(CatsCommand.class, factory);
        commandLine.parseArgs("--callTimeout", "5");
        ConfigValueStyler styler = new ConfigValueStyler(commandLine.getCommandSpec());

        Assertions.assertThat(styler.option(5, "--callTimeout")).isEqualTo("\u001B[1;33m5\u001B[m");
        Assertions.assertThat(styler.option(10, "--readTimeout")).isEqualTo("\u001B[2m10\u001B[m");
        Assertions.assertThat(styler.option("x", "--doesNotExist")).isEqualTo("\u001B[2mx\u001B[m");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConfigValueStyler.fact(42))).isEqualTo("42");
    }

    @Test
    void shouldHighlightOptionsSuppliedByProjectConfiguration() {
        CommandLine commandLine = new CommandLine(CatsCommand.class, factory);
        CatsProjectConfig config = Mockito.mock(CatsProjectConfig.class);
        Mockito.when(config.subcommandOptionDefaults()).thenReturn(Map.of());
        CatsConfigDefaultProvider provider = Mockito.spy(new CatsConfigDefaultProvider(config));
        Mockito.doAnswer(invocation -> ((CommandLine.Model.OptionSpec) invocation.getArgument(0)).longestName().equals("--insecure") ? "true" : null)
                .when(provider).defaultValue(Mockito.any());
        commandLine.setDefaultValueProvider(provider);
        commandLine.parseArgs();
        ConfigValueStyler styler = new ConfigValueStyler(commandLine.getCommandSpec());

        Assertions.assertThat(styler.isCustomized("--insecure")).isTrue();
        Assertions.assertThat(styler.isCustomized("--callTimeout")).isFalse();
    }

    @Test
    void shouldTreatMissingSpecAsNotCustomized() {
        Assertions.assertThat(new ConfigValueStyler(null).isCustomized("--callTimeout")).isFalse();
    }
}
