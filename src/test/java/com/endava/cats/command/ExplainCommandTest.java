package com.endava.cats.command;

import com.endava.cats.args.util.ProfileLoader;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.CatsProjectConfig;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@QuarkusTest
class ExplainCommandTest {
    @Inject
    ExplainCommand injectedExplainCommand;

    private ExplainCommand explainCommand;

    @BeforeEach
    void setup() {
        explainCommand = spy(injectedExplainCommand);
    }

    @Test
    void testRun_FuzzerType_CallsDisplayFuzzerInfo() {
        explainCommand.type = ExplainCommand.Type.FUZZER;
        explainCommand.info = "TestFuzzer";
        explainCommand.run();
        verify(explainCommand).displayFuzzerInfo();
        verify(explainCommand, never()).displayMutatorInfo();
        verify(explainCommand, never()).displayResponseCodeInfo();
        verify(explainCommand, never()).displayErrorReason();
    }

    @Test
    void testRun_MutatorType_CallsDisplayMutatorInfo() {
        explainCommand.type = ExplainCommand.Type.MUTATOR;
        explainCommand.info = "TestMutator";
        explainCommand.run();
        verify(explainCommand).displayMutatorInfo();
        verify(explainCommand, never()).displayFuzzerInfo();
        verify(explainCommand, never()).displayResponseCodeInfo();
        verify(explainCommand, never()).displayErrorReason();
    }

    @Test
    void testRun_ResponseCodeType_CallsDisplayResponseCodeInfo() {
        explainCommand.type = ExplainCommand.Type.RESPONSE_CODE;
        explainCommand.info = "TestResponseCode";
        explainCommand.run();
        verify(explainCommand).displayResponseCodeInfo();
        verify(explainCommand, never()).displayFuzzerInfo();
        verify(explainCommand, never()).displayMutatorInfo();
        verify(explainCommand, never()).displayErrorReason();
    }

    @Test
    void testRun_ErrorReasonType_CallsDisplayErrorReason() {
        explainCommand.type = ExplainCommand.Type.ERROR_REASON;
        explainCommand.info = "TestErrorReason";
        explainCommand.run();
        verify(explainCommand).displayErrorReason();
        verify(explainCommand, never()).displayFuzzerInfo();
        verify(explainCommand, never()).displayMutatorInfo();
        verify(explainCommand, never()).displayResponseCodeInfo();
    }

    @Test
    void testRun_LinterType_CallsDisplayLinterInfo() {
        explainCommand.type = ExplainCommand.Type.LINTER;
        explainCommand.info = "Linter";
        explainCommand.run();
        verify(explainCommand).displayLinterInfo();
        verify(explainCommand, never()).displayFuzzerInfo();
        verify(explainCommand, never()).displayProfileInfo();
    }

    @Test
    void testRun_ProfileType_CallsDisplayProfileInfo() {
        explainCommand.type = ExplainCommand.Type.PROFILE;
        explainCommand.info = "ci";
        explainCommand.run();
        verify(explainCommand).displayProfileInfo();
        verify(explainCommand, never()).displayFuzzerInfo();
        verify(explainCommand, never()).displayLinterInfo();

        explainCommand.info = "sec";
        explainCommand.displayProfileInfo();
    }

    @Test
    void shouldExplainMatchesNoMatchesStandardHttpCodeAndCustomProfiles() {
        explainCommand.type = ExplainCommand.Type.FUZZER;
        explainCommand.info = "HappyPath";
        explainCommand.run();

        explainCommand.type = ExplainCommand.Type.MUTATOR;
        explainCommand.info = "NullString";
        explainCommand.run();

        explainCommand.type = ExplainCommand.Type.RESPONSE_CODE;
        explainCommand.info = "953";
        explainCommand.run();
        explainCommand.info = "404";
        explainCommand.run();

        explainCommand.type = ExplainCommand.Type.ERROR_REASON;
        explainCommand.info = "";
        explainCommand.run();
        explainCommand.info = "Error details leak";
        explainCommand.run();

        explainCommand.type = ExplainCommand.Type.PROFILE;
        explainCommand.info = "full";
        explainCommand.run();
        explainCommand.info = "nonexistent-profile-xyz";
        explainCommand.run();

        ConfigOptions originalConfig = explainCommand.configOptions;
        try {
            ReflectionTestUtils.setField(explainCommand, "configOptions", null);
            explainCommand.info = "security";
            explainCommand.displayProfileInfo();

            ConfigOptions customOptions = Mockito.mock(ConfigOptions.class);
            CatsProjectConfig badConfig = Mockito.mock(CatsProjectConfig.class);
            Mockito.when(badConfig.customProfiles()).thenReturn(Map.of(
                    "bad-cycle", new ProfileLoader.Profile("bad-cycle", "bad", List.of(), List.of("missing-parent"))));
            Mockito.when(customOptions.getProjectConfig()).thenReturn(badConfig);
            ReflectionTestUtils.setField(explainCommand, "configOptions", customOptions);
            explainCommand.spec = null;
            Assertions.assertThatThrownBy(() -> explainCommand.displayProfileInfo())
                    .isInstanceOf(IllegalArgumentException.class);

            CommandLine cli = new CommandLine(explainCommand);
            explainCommand.spec = cli.getCommandSpec();
            Assertions.assertThatThrownBy(() -> explainCommand.displayProfileInfo())
                    .isInstanceOf(CommandLine.ParameterException.class);
        } finally {
            ReflectionTestUtils.setField(explainCommand, "configOptions", originalConfig);
            explainCommand.spec = null;
            explainCommand.profileLoader.resetToBuiltInProfiles();
        }
    }
}
