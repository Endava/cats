package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.fuzzer.portfolio.PortfolioLintRunner.PortfolioRunRequest;
import com.endava.cats.fuzzer.portfolio.api.PortfolioLinter;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class PortfolioLintRunnerTest {

    @Inject
    PortfolioLintRunner portfolioLintRunner;

    @Inject
    ReportingArguments reportingArguments;

    @TempDir
    Path tempDir;

    @Test
    void shouldAutoDiscoverAllRegisteredPortfolioLintersViaCdi() {
        List<PortfolioLinter> all = portfolioLintRunner.getAllRegisteredPortfolioLinters();

        Assertions.assertThat(all)
                .hasSize(8)
                .extracting(PortfolioLinter::name)
                .containsExactlyInAnyOrder(
                        "DomainFieldDriftPortfolioLinter",
                        "ErrorEnvelopeDriftPortfolioLinter",
                        "ErrorStatusConventionDriftPortfolioLinter",
                        "NamingConventionDriftPortfolioLinter",
                        "PaginationConventionDriftPortfolioLinter",
                        "SecuritySchemeDriftPortfolioLinter",
                        "SharedComponentSchemaDriftPortfolioLinter",
                        "StandardHeaderDriftPortfolioLinter"
                );
    }

    @Test
    void shouldFilterPortfolioLintersByIncludeAndSkip() {
        List<PortfolioLinter> included = portfolioLintRunner.selectLinters(List.of("ErrorEnvelope", "DomainField"), List.of());
        Assertions.assertThat(included)
                .extracting(PortfolioLinter::name)
                .containsExactlyInAnyOrder("ErrorEnvelopeDriftPortfolioLinter", "DomainFieldDriftPortfolioLinter");

        List<PortfolioLinter> skipped = portfolioLintRunner.selectLinters(List.of(), List.of("NamingConvention", "SecurityScheme"));
        Assertions.assertThat(skipped).hasSize(6);
    }

    @Test
    void shouldReturnUsageErrorWhenNoContractsMatchOrNoLintersSelected() {
        int noContracts = portfolioLintRunner.run(new PortfolioRunRequest(
                List.of(tempDir.resolve("non-existent/*").toString()), List.of(), List.of(), List.of()));
        Assertions.assertThat(noContracts).isEqualTo(CatsExitCode.USAGE);

        boolean prevJson = reportingArguments.isJsonOutput();
        try {
            ReflectionTestUtils.setField(reportingArguments, "jsonOutput", true);
            int jsonUsage = portfolioLintRunner.run(new PortfolioRunRequest(
                    List.of(tempDir.resolve("non-existent/*").toString()), List.of(), List.of(), List.of()));
            Assertions.assertThat(jsonUsage).isEqualTo(CatsExitCode.USAGE);
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "jsonOutput", prevJson);
        }
    }

    @Test
    void shouldReturnRuntimeErrorWhenAllDiscoveredContractsFailToParse() throws IOException {
        Path broken = tempDir.resolve("broken.yaml");
        Files.writeString(broken, "openapi: 3.0.1\npaths: [invalid:::\n", StandardCharsets.UTF_8);

        int exit = portfolioLintRunner.run(new PortfolioRunRequest(
                List.of(broken.toString()), List.of(), List.of(), List.of()));

        Assertions.assertThat(exit).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @Test
    void shouldRunEndToEndAcrossGlobbedFoldersAndGenerateSarifAndHtmlReports() throws IOException {
        Path svcA = Files.createDirectories(tempDir.resolve("svc_a_contract"));
        Path svcB = Files.createDirectories(tempDir.resolve("svc_b_contract"));
        Path reportDir = tempDir.resolve("out-report");

        Files.writeString(svcA.resolve("svc_a.yaml"), """
                openapi: 3.0.3
                info:
                  title: Svc A
                  version: "1.0"
                paths:
                  /orders:
                    get:
                      responses:
                        '200':
                          description: ok
                        '400':
                          description: bad
                          content:
                            application/json:
                              schema:
                                $ref: '#/components/schemas/Error'
                components:
                  schemas:
                    Error:
                      type: object
                      properties:
                        errorCode:
                          type: string
                        message:
                          type: string
                """, StandardCharsets.UTF_8);

        Files.writeString(svcB.resolve("svc_b.yaml"), """
                openapi: 3.0.3
                info:
                  title: Svc B
                  version: "1.0"
                paths:
                  /payments:
                    get:
                      responses:
                        '200':
                          description: ok
                        '400':
                          description: bad
                          content:
                            application/json:
                              schema:
                                $ref: '#/components/schemas/Error'
                components:
                  schemas:
                    Error:
                      type: object
                      properties:
                        code:
                          type: string
                        message:
                          type: string
                """, StandardCharsets.UTF_8);

        List<ReportingArguments.ReportFormat> prevFormats = reportingArguments.getReportFormat();
        String prevOutput = reportingArguments.getOutputReportFolder();
        try {
            ReflectionTestUtils.setField(reportingArguments, "reportFormat",
                    List.of(ReportingArguments.ReportFormat.HTML_JS, ReportingArguments.ReportFormat.SARIF));
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", reportDir.toString());

            int exitCode = portfolioLintRunner.run(new PortfolioRunRequest(
                    List.of(tempDir.resolve("*_contract").toString()),
                    List.of(),
                    List.of("ErrorEnvelopeDrift"),
                    List.of()));

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
            Assertions.assertThat(reportDir.resolve("cats-report.sarif")).exists();
            Assertions.assertThat(reportDir.resolve("index.html")).exists();
            String sarif = Files.readString(reportDir.resolve("cats-report.sarif"), StandardCharsets.UTF_8);
            Assertions.assertThat(sarif).contains("ErrorEnvelopeDriftPortfolioLinter");
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "reportFormat", prevFormats);
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", prevOutput);
        }
    }
}
