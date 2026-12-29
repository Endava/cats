package com.endava.cats.args;

import com.endava.cats.util.CatsUtil;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.util.Map;

@QuarkusTest
class ProcessingArgumentsTest {

    @Test
    void shouldUseAppReachablePayloadSizeDefaults() {
        ProcessingArguments processingArguments = new ProcessingArguments();

        new CommandLine(processingArguments).parseArgs();

        Assertions.assertThat(processingArguments.isExtremePayloads()).isFalse();
        Assertions.assertThat(processingArguments.getLargeStringsSize()).isEqualTo(ProcessingArguments.DEFAULT_LARGE_STRINGS_SIZE);
        Assertions.assertThat(processingArguments.getLargeUnicodeUrlStringsSize()).isEqualTo(ProcessingArguments.DEFAULT_URL_UNICODE_STRINGS_SIZE);
        Assertions.assertThat(processingArguments.getLargeNumbersSize()).isEqualTo(ProcessingArguments.DEFAULT_LARGE_NUMBERS_SIZE);
        Assertions.assertThat(processingArguments.getOverflowArraySize()).isEqualTo(ProcessingArguments.DEFAULT_OVERFLOW_ARRAY_SIZE);
        Assertions.assertThat(processingArguments.getOverflowArrayMaxBytes()).isEqualTo(ProcessingArguments.DEFAULT_OVERFLOW_ARRAY_MAX_BYTES);
        Assertions.assertThat(processingArguments.getOverflowMapSize()).isEqualTo(ProcessingArguments.DEFAULT_OVERFLOW_MAP_SIZE);
        Assertions.assertThat(processingArguments.getRandomHeadersNumber()).isEqualTo(ProcessingArguments.DEFAULT_RANDOM_HEADERS_NUMBER);
    }

    @Test
    void shouldSwitchToExtremePayloadSizesWhenExtremePayloadsEnabled() {
        ProcessingArguments processingArguments = new ProcessingArguments();

        new CommandLine(processingArguments).parseArgs("--extremePayloads");

        Assertions.assertThat(processingArguments.isExtremePayloads()).isTrue();
        Assertions.assertThat(processingArguments.getLargeStringsSize()).isEqualTo(ProcessingArguments.EXTREME_LARGE_STRINGS_SIZE);
        Assertions.assertThat(processingArguments.getLargeUnicodeUrlStringsSize()).isEqualTo(ProcessingArguments.EXTREME_LARGE_STRINGS_SIZE);
        Assertions.assertThat(processingArguments.getLargeNumbersSize()).isEqualTo(ProcessingArguments.EXTREME_LARGE_STRINGS_SIZE);
        Assertions.assertThat(processingArguments.getOverflowArraySize()).isEqualTo(ProcessingArguments.EXTREME_LARGE_STRINGS_SIZE);
        Assertions.assertThat(processingArguments.getOverflowArrayMaxBytes()).isEqualTo(CatsUtil.MAX_ARRAY_LENGTH);
        Assertions.assertThat(processingArguments.getOverflowMapSize()).isEqualTo(ProcessingArguments.EXTREME_LARGE_STRINGS_SIZE / 4);
        Assertions.assertThat(processingArguments.getRandomHeadersNumber()).isEqualTo(ProcessingArguments.EXTREME_RANDOM_HEADERS_NUMBER);
    }

    @Test
    void shouldAllowExplicitSizeOverridesToTakePrecedenceOverExtremePayloads() {
        ProcessingArguments processingArguments = new ProcessingArguments();

        new CommandLine(processingArguments).parseArgs("--extremePayloads", "--largeStringsSize=12000", "--randomHeadersNumber=250");

        Assertions.assertThat(processingArguments.isExtremePayloads()).isTrue();
        Assertions.assertThat(processingArguments.getLargeStringsSize()).isEqualTo(12000);
        Assertions.assertThat(processingArguments.getLargeUnicodeUrlStringsSize()).isEqualTo(12000);
        Assertions.assertThat(processingArguments.getLargeNumbersSize()).isEqualTo(12000);
        Assertions.assertThat(processingArguments.getOverflowArraySize()).isEqualTo(12000);
        Assertions.assertThat(processingArguments.getOverflowMapSize()).isEqualTo(3000);
        Assertions.assertThat(processingArguments.getRandomHeadersNumber()).isEqualTo(250);
    }

    @Test
    void shouldKeepExtremePayloadsNonNegatable() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        CommandLine commandLine = new CommandLine(processingArguments);

        Assertions.assertThat(commandLine.getCommandSpec().findOption("--extremePayloads").negatable()).isFalse();
        Assertions.assertThatThrownBy(() -> commandLine.parseArgs("--no-extremePayloads"))
                .isInstanceOf(CommandLine.UnmatchedArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({"0", "-1", "-50"})
    void shouldRejectNonPositiveLargeStringsSize(int invalidSize) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        CommandLine commandLine = new CommandLine(processingArguments);
        commandLine.parseArgs("--largeStringsSize=" + invalidSize);

        Assertions.assertThatThrownBy(() -> processingArguments.validatePayloadSizes(commandLine.getCommandSpec()))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("--largeStringsSize must be greater than 0");
    }

    @Test
    void shouldRejectNegativeRandomHeadersNumber() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        CommandLine commandLine = new CommandLine(processingArguments);
        commandLine.parseArgs("--randomHeadersNumber=-1");

        Assertions.assertThatThrownBy(() -> processingArguments.validatePayloadSizes(commandLine.getCommandSpec()))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("--randomHeadersNumber must be 0 or greater");
    }

    @Test
    void shouldEnableRuntimeResourceReuseByDefault() {
        ProcessingArguments processingArguments = new ProcessingArguments();

        new CommandLine(processingArguments).parseArgs();

        Assertions.assertThat(processingArguments.isReuseSuccessfulResources()).isTrue();
    }

    @Test
    void shouldDisableRuntimeResourceReuseFromCommandLine() {
        ProcessingArguments processingArguments = new ProcessingArguments();

        new CommandLine(processingArguments).parseArgs("--no-reuseSuccessfulResources");

        Assertions.assertThat(processingArguments.isReuseSuccessfulResources()).isFalse();
    }

    @Test
    void shouldEnablePreseedCollectionGetsByDefaultWithLimitTwenty() {
        ProcessingArguments processingArguments = new ProcessingArguments();

        new CommandLine(processingArguments).parseArgs();

        Assertions.assertThat(processingArguments.isPreseedCollectionGets()).isTrue();
        Assertions.assertThat(processingArguments.getMaxPreseedCollectionGets()).isEqualTo(20);
    }

    @Test
    void shouldDisablePreseedCollectionGetsFromCommandLine() {
        ProcessingArguments processingArguments = new ProcessingArguments();

        new CommandLine(processingArguments).parseArgs("--no-preseedCollectionGets");

        Assertions.assertThat(processingArguments.isPreseedCollectionGets()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"0", "1", "50"})
    void shouldConfigurePreseedGetLimit(int limit) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        CommandLine commandLine = new CommandLine(processingArguments);

        commandLine.parseArgs("--preseedCollectionGets", "--maxPreseedCollectionGets=" + limit);
        processingArguments.validatePreseedCollectionGets(commandLine.getCommandSpec());

        Assertions.assertThat(processingArguments.isPreseedCollectionGets()).isTrue();
        Assertions.assertThat(processingArguments.getMaxPreseedCollectionGets()).isEqualTo(limit);
    }

    @Test
    void shouldRejectNegativePreseedGetLimit() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        CommandLine commandLine = new CommandLine(processingArguments);
        commandLine.parseArgs("--maxPreseedCollectionGets=-1");

        Assertions.assertThatThrownBy(() -> processingArguments.validatePreseedCollectionGets(commandLine.getCommandSpec()))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("--maxPreseedCollectionGets must be 0 or greater");
    }

    @ParameterizedTest
    @CsvSource({"2", "3"})
    void shouldConfigurePairwiseStrategyAndInteractionStrength(int strength) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        CommandLine commandLine = new CommandLine(processingArguments);

        commandLine.parseArgs("--fieldsFuzzingStrategy=PAIRWISE", "--interactionStrength=" + strength);
        processingArguments.validateInteractionStrength(commandLine.getCommandSpec());

        Assertions.assertThat(processingArguments.getFieldsFuzzingStrategy())
                .isEqualTo(com.endava.cats.model.FuzzingData.SetFuzzingStrategy.PAIRWISE);
        Assertions.assertThat(processingArguments.getInteractionStrength()).isEqualTo(strength);
    }

    @ParameterizedTest
    @CsvSource({"0", "1", "4", "-2"})
    void shouldRejectInvalidInteractionStrength(int invalidStrength) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        CommandLine commandLine = new CommandLine(processingArguments);
        commandLine.parseArgs("--interactionStrength=" + invalidStrength);

        Assertions.assertThatThrownBy(() -> processingArguments.validateInteractionStrength(commandLine.getCommandSpec()))
                .isInstanceOf(CommandLine.ParameterException.class)
                .hasMessageContaining("--interactionStrength must be 2 or 3");
    }

    @Test
    void shouldMatchXxxSelectionWhenArgumentNotProvided() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        Assertions.assertThat(processingArguments.matchesXxxSelection("")).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"address.line2,Local,true", "address.type,Local,true", "address.type,Global,false"})
    void shouldMatchXxxSelectionWhenArgumentProvidedButNotPresentInPayload(String field, String value, boolean expected) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        String payload = """
                {
                  "address": {
                    "type": "Local",
                    "line1": "my street"
                  }
                }
                """;
        processingArguments.xxxOfSelections = Map.of(field, value);
        Assertions.assertThat(processingArguments.matchesXxxSelection(payload)).isEqualTo(expected);
    }

    @Test
    void shouldRequireAllXxxSelectionsToMatchWhenMultipleProvided() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        String payload = """
                {
                  "address": {
                    "type": "Local",
                    "country": "RO"
                  }
                }
                """;
        processingArguments.xxxOfSelections = Map.of("address.type", "Local", "address.country", "US");
        Assertions.assertThat(processingArguments.matchesXxxSelection(payload)).isFalse();

        processingArguments.xxxOfSelections = Map.of("address.type", "Local", "address.country", "RO");
        Assertions.assertThat(processingArguments.matchesXxxSelection(payload)).isTrue();
    }

    @Test
    void shouldReturnDefaultContentTypes() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        Assertions.assertThat(processingArguments.getContentType()).containsExactly(
                "(?:application|text)\\/(?:json(?:\\+[^;]+)?|[^;]+\\+json)(?:;.*)?",
                "application/x-www-form-urlencoded",
                "application/xml", "text/xml", "application/.*\\+xml",
                "application/yaml", "application/x-yaml", "text/yaml", "text/x-yaml", "application/.*\\+yaml",
                "text/plain", "application/x-ndjson", "application/ndjson",
                "application/octet-stream");
    }

    @Test
    void shouldReturnProvidedContentType() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        ReflectionTestUtils.setField(processingArguments, "contentType", "app/xml");
        Assertions.assertThat(processingArguments.getContentType()).doesNotContain("application/json", "application/x-www-form-urlencoded").containsExactly("app/xml");
    }

    @Test
    void shouldReturnDefaultContentType() {
        ProcessingArguments processingArguments = new ProcessingArguments();
        Assertions.assertThat(processingArguments.getDefaultContentType()).isEqualTo("application/json");
    }

    @ParameterizedTest
    @CsvSource({"true,true,true", "true,false,false", "false,true,true", "false,false,false"})
    void shouldTestUsePropertyExamples(boolean usePropertyExamples, boolean useExamples, boolean expected) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        ReflectionTestUtils.setField(processingArguments, "usePropertyExamples", usePropertyExamples);
        ReflectionTestUtils.setField(processingArguments, "useExamples", useExamples);

        Assertions.assertThat(processingArguments.isUsePropertyExamples()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"true,true,true", "true,false,false", "false,true,true", "false,false,false"})
    void shouldTestUseSchemaExamples(boolean usePropertyExamples, boolean useExamples, boolean expected) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        ReflectionTestUtils.setField(processingArguments, "useSchemaExamples", usePropertyExamples);
        ReflectionTestUtils.setField(processingArguments, "useExamples", useExamples);

        Assertions.assertThat(processingArguments.isUseSchemaExamples()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"true,true,true", "true,false,false", "false,true,true", "false,false,false"})
    void shouldTestUseResponseBodyExamples(boolean usePropertyExamples, boolean useExamples, boolean expected) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        ReflectionTestUtils.setField(processingArguments, "useResponseBodyExamples", usePropertyExamples);
        ReflectionTestUtils.setField(processingArguments, "useExamples", useExamples);

        Assertions.assertThat(processingArguments.isUseResponseBodyExamples()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"true,true,true", "true,false,false", "false,true,true", "false,false,false"})
    void shouldTestUseRequestBodyExamples(boolean usePropertyExamples, boolean useExamples, boolean expected) {
        ProcessingArguments processingArguments = new ProcessingArguments();
        ReflectionTestUtils.setField(processingArguments, "useRequestBodyExamples", usePropertyExamples);
        ReflectionTestUtils.setField(processingArguments, "useExamples", useExamples);

        Assertions.assertThat(processingArguments.isUseRequestBodyExamples()).isEqualTo(expected);
    }
}
