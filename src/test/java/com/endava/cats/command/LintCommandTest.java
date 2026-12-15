package com.endava.cats.command;

import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.fuzzer.portfolio.PortfolioLintRunner;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

@QuarkusTest
class LintCommandTest {
    @Inject
    ReportingArguments reportingArguments;
    @Inject
    LintCommand lintCommand;
    @Inject
    CatsCommand catsCommand;
    @InjectSpy
    TestCaseListener testCaseListener;
    @Inject
    FilterArguments filterArguments;
    CommandLine.Model.CommandSpec spec;


    @BeforeEach
    void init() {
        CommandLine commandLine = new CommandLine(lintCommand);
        spec = commandLine.getCommandSpec();
        ReflectionTestUtils.setField(lintCommand, "contract", "contract");
        ReflectionTestUtils.setField(filterArguments, "fuzzersToBeRunComputed", false);
        ReflectionTestUtils.setField(filterArguments, "profile", "full");
        ReflectionTestUtils.setField(lintCommand, "catsCommand", catsCommand);
        ReflectionTestUtils.setField(catsCommand, "spec", spec);
        ReflectionTestUtils.setField(lintCommand, "skipLinters", Collections.emptyList());
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
    }

    @Test
    void shouldRunContractFuzzers() {
        ReflectionTestUtils.setField(lintCommand, "contract", "src/test/resources/petstore-empty.yml");

        lintCommand.run();
        Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath()).hasSize(68);
        Mockito.verify(testCaseListener, Mockito.times(62)).afterFuzz("/pets/{id}");
    }

    @Test
    void shouldRunOnlySelectedLintersWhenLintersOptionProvided() {
        ReflectionTestUtils.setField(lintCommand, "contract", "src/test/resources/petstore-empty.yml");
        ReflectionTestUtils.setField(lintCommand, "linters", List.of("PathPlurals", "TopLevelElements"));
        ReflectionTestUtils.setField(lintCommand, "skipPaths", List.of("/non-existent"));

        try {
            lintCommand.run();
            Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                    .containsExactlyInAnyOrder("PathPluralsLinter", "TopLevelElementsLinter");
            Assertions.assertThat(filterArguments.getSkipPaths()).containsExactly("/non-existent");
        } finally {
            ReflectionTestUtils.setField(lintCommand, "linters", null);
            ReflectionTestUtils.setField(lintCommand, "skipPaths", null);
        }
    }

    @Test
    void shouldReturnNonZeroExitCode() {
        ExecutionStatisticsListener listener = Mockito.mock(ExecutionStatisticsListener.class);
        Mockito.when(listener.getErrors()).thenReturn(10L);
        Mockito.when(listener.getWarns()).thenReturn(0L);
        ReflectionTestUtils.setField(catsCommand, "executionStatisticsListener", listener);
        int exitCode = lintCommand.getExitCode();
        Assertions.assertThat(exitCode).isEqualTo(1);
    }

    @Test
    void shouldParseSkipLintersForExtensionWithoutSplittingCommaSeparatedLinters() {
        new CommandLine(lintCommand).parseArgs(
                "-c", "src/test/resources/petstore-empty.yml",
                "--skipLintersForExtension", "x-public=true:PathPlurals,TopLevelElements,x-internal=yes:Versions");

        try {
            lintCommand.run();
            var result = filterArguments.getSkipFuzzersForExtension();
            Assertions.assertThat(result).containsKeys("x-public", "x-internal");
            Assertions.assertThat(result.get("x-public").get("true"))
                    .containsExactly("PathPlurals", "TopLevelElements");
            Assertions.assertThat(result.get("x-internal").get("yes"))
                    .containsExactly("Versions");
        } finally {
            ReflectionTestUtils.setField(lintCommand, "skipLintersForExtension", null);
            ReflectionTestUtils.setField(filterArguments, "skipFuzzersForExtension", null);
            filterArguments.getSkipFuzzersForExtension().clear();
        }
    }

    @Test
    void shouldRejectCombiningPortfolioAndSingleContractOption() {
        ReflectionTestUtils.setField(lintCommand, "contract", "src/test/resources/petstore-empty.yml");
        ReflectionTestUtils.setField(lintCommand, "portfolio", List.of("src/test/resources"));
        try {
            lintCommand.run();
            Assertions.assertThat(lintCommand.getExitCode()).isEqualTo(CatsExitCode.USAGE);
        } finally {
            ReflectionTestUtils.setField(lintCommand, "portfolio", null);
        }
    }

    @Test
    void shouldRejectRulesOnlyWithoutRulesOption() {
        ReflectionTestUtils.setField(lintCommand, "contract", "src/test/resources/petstore-empty.yml");
        ReflectionTestUtils.setField(lintCommand, "rulesOnly", true);
        ReflectionTestUtils.setField(lintCommand, "rules", null);
        try {
            lintCommand.run();
            Assertions.assertThat(lintCommand.getExitCode()).isEqualTo(CatsExitCode.USAGE);
        } finally {
            ReflectionTestUtils.setField(lintCommand, "rulesOnly", false);
        }
    }

    @Test
    void shouldRunCustomRulesOnlyOnSingleContractEndToEnd(@TempDir Path tempDir) throws IOException {
        Path rulesFile = tempDir.resolve("rules.yml");
        Files.writeString(rulesFile, """
                rules:
                  - name: "forbidPetsRoute"
                    description: "Custom rule forbids /pets"
                    severity: error
                    on: operation
                    when: "path matches '^/pets/.*'"
                    expect:
                      forbid: true
                """, StandardCharsets.UTF_8);

        ReflectionTestUtils.setField(lintCommand, "contract", "src/test/resources/petstore-empty.yml");
        ReflectionTestUtils.setField(lintCommand, "rules", List.of(rulesFile.toFile()));
        ReflectionTestUtils.setField(lintCommand, "rulesOnly", true);
        try {
            lintCommand.run();
            Mockito.verify(testCaseListener, Mockito.never()).afterFuzz("/pets/{id}");
            Mockito.verify(testCaseListener).afterFuzz("N/A");
            Assertions.assertThat(lintCommand.getExitCode()).isEqualTo(CatsExitCode.FINDINGS);
        } finally {
            ReflectionTestUtils.setField(lintCommand, "rules", null);
            ReflectionTestUtils.setField(lintCommand, "rulesOnly", false);
        }
    }

    @Test
    void shouldEmitJsonUsageErrorAndRejectEmptyRulesListWithRulesOnly() {
        ReflectionTestUtils.setField(reportingArguments, "jsonOutput", true);
        ReflectionTestUtils.setField(lintCommand, "rulesOnly", true);
        ReflectionTestUtils.setField(lintCommand, "rules", List.of());
        try {
            lintCommand.run();
            Assertions.assertThat(lintCommand.getExitCode()).isEqualTo(CatsExitCode.USAGE);
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "jsonOutput", false);
            ReflectionTestUtils.setField(lintCommand, "rulesOnly", false);
            ReflectionTestUtils.setField(lintCommand, "rules", null);
        }
    }

    @Test
    void shouldRunPortfolioLintWithExcludesAndSuppliedLinters(@TempDir Path tempDir) {
        PortfolioLintRunner mockRunner = Mockito.mock(PortfolioLintRunner.class);
        Mockito.when(mockRunner.run(Mockito.any())).thenReturn(CatsExitCode.OK);
        Object originalRunner = ReflectionTestUtils.getField(lintCommand, "portfolioLintRunner");

        ReflectionTestUtils.setField(lintCommand, "portfolioLintRunner", mockRunner);
        ReflectionTestUtils.setField(lintCommand, "contract", "   ");
        ReflectionTestUtils.setField(lintCommand, "portfolio", List.of(tempDir.toString()));
        ReflectionTestUtils.setField(lintCommand, "excludes", List.of("**/ignore.yml"));
        ReflectionTestUtils.setField(lintCommand, "linters", List.of("ServerAndExposureBoundaryPortfolioLinter"));
        try {
            lintCommand.run();
            Assertions.assertThat(lintCommand.getExitCode()).isEqualTo(CatsExitCode.OK);
            Mockito.verify(mockRunner).run(Mockito.argThat(req ->
                    req.inputs().equals(List.of(tempDir.toString()))
                            && req.excludes().equals(List.of("**/ignore.yml"))
                            && req.linterFilter().includeLinters().equals(List.of("ServerAndExposureBoundaryPortfolioLinter"))));
        } finally {
            ReflectionTestUtils.setField(lintCommand, "portfolioLintRunner", originalRunner);
            ReflectionTestUtils.setField(lintCommand, "portfolio", null);
            ReflectionTestUtils.setField(lintCommand, "excludes", null);
            ReflectionTestUtils.setField(lintCommand, "linters", null);
        }
    }

    @Test
    void shouldPassSuppliedLintersToSingleContractContext() {
        ReflectionTestUtils.setField(lintCommand, "contract", "src/test/resources/petstore-empty.yml");
        ReflectionTestUtils.setField(lintCommand, "linters", List.of("TopLevelElementsLinter"));
        ReflectionTestUtils.setField(lintCommand, "portfolio", List.of());
        try {
            lintCommand.run();
            Assertions.assertThat(filterArguments.getFirstPhaseFuzzersForPath())
                    .containsExactly("TopLevelElementsLinter");
        } finally {
            ReflectionTestUtils.setField(lintCommand, "linters", null);
            ReflectionTestUtils.setField(lintCommand, "portfolio", null);
        }
    }
}
