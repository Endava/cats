package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.fuzzer.portfolio.PortfolioLintRunner.CustomRulesOptions;
import com.endava.cats.fuzzer.portfolio.PortfolioLintRunner.LinterFilter;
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
                .hasSize(13)
                .extracting(PortfolioLinter::name)
                .containsExactlyInAnyOrder(
                        "DomainFieldDriftPortfolioLinter",
                        "EffectiveSecurityAndScopeDriftPortfolioLinter",
                        "ErrorEnvelopeDriftPortfolioLinter",
                        "ErrorStatusConventionDriftPortfolioLinter",
                        "NamingConventionDriftPortfolioLinter",
                        "PaginationConventionDriftPortfolioLinter",
                        "ResourceIdentifierDriftPortfolioLinter",
                        "RouteAndOperationCollisionPortfolioLinter",
                        "SecuritySchemeDriftPortfolioLinter",
                        "ServerAndExposureBoundaryPortfolioLinter",
                        "SharedComponentSchemaDriftPortfolioLinter",
                        "SharedEnumDriftPortfolioLinter",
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
        Assertions.assertThat(skipped).hasSize(11);
        Assertions.assertThat(portfolioLintRunner.selectLinters(null, null)).hasSize(13);

        LinterFilter nullFilter = new LinterFilter(null, null);
        Assertions.assertThat(nullFilter.includeLinters()).isEmpty();
        Assertions.assertThat(nullFilter.skipLinters()).isEmpty();
        CustomRulesOptions nullRules = new CustomRulesOptions(null, false);
        Assertions.assertThat(nullRules.files()).isEmpty();
        PortfolioRunRequest nullReq = new PortfolioRunRequest(null, null, (LinterFilter) null, null);
        Assertions.assertThat(nullReq.inputs()).isEmpty();
        Assertions.assertThat(nullReq.excludes()).isEmpty();
        Assertions.assertThat(nullReq.customRules()).isEqualTo(CustomRulesOptions.NONE);

        int rulesOnlyEmptyExit = portfolioLintRunner.run(new PortfolioRunRequest(
                List.of(), List.of(), new LinterFilter(List.of(), List.of()), new CustomRulesOptions(List.of(), true)));
        Assertions.assertThat(rulesOnlyEmptyExit).isEqualTo(CatsExitCode.USAGE);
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

    @Test
    void shouldHandleNoSelectedLintersJsonOutputPartialParseFailuresAndDuplicateParentFolders() throws IOException {
        Path shared = Files.createDirectories(tempDir.resolve("shared_contracts"));
        Path validA = shared.resolve("a.yaml");
        Path validB = shared.resolve("b.yaml");
        Path broken = shared.resolve("broken.yaml");
        Path reportDir = tempDir.resolve("json-report");

        Files.writeString(validA, "openapi: 3.0.3\ninfo:\n  title: A\n  version: '1'\npaths: {}\n", StandardCharsets.UTF_8);
        Files.writeString(validB, "swagger: '2.0'\ninfo:\n  title: B\n  version: '1'\npaths: {}\n", StandardCharsets.UTF_8);
        Files.writeString(broken, "openapi: 3.0.3\npaths: [:::\n", StandardCharsets.UTF_8);

        int noLinters = portfolioLintRunner.run(new PortfolioRunRequest(
                List.of(shared.toString()), List.of(), List.of("NonExistentPortfolioLinter"), List.of()));
        Assertions.assertThat(noLinters).isEqualTo(CatsExitCode.USAGE);

        boolean prevJson = reportingArguments.isJsonOutput();
        String prevOutput = reportingArguments.getOutputReportFolder();
        try {
            ReflectionTestUtils.setField(reportingArguments, "jsonOutput", true);
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", reportDir.toString());
            int jsonExit = portfolioLintRunner.run(new PortfolioRunRequest(
                    List.of(shared.toString()), List.of(), List.of("SecurityScheme"), List.of()));
            Assertions.assertThat(jsonExit).isEqualTo(CatsExitCode.OK);
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "jsonOutput", prevJson);
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", prevOutput);
        }
    }

    @Test
    void shouldRunPhaseOnePortfolioLintersEndToEndWithRealOpenApiParserAndReportAllFindings() throws IOException {
        Path svcA = Files.createDirectories(tempDir.resolve("p1_orders"));
        Path svcB = Files.createDirectories(tempDir.resolve("p1_billing"));
        Path reportDir = tempDir.resolve("p1-report");

        Files.writeString(svcA.resolve("orders.yaml"), """
                openapi: 3.0.3
                info:
                  title: Orders
                  version: "1.0"
                servers:
                  - url: https://api.acme.com/v1
                security:
                  - oauth: [orders:write]
                paths:
                  /customers/{customerId}:
                    get:
                      operationId: getCustomer
                      parameters:
                        - name: customerId
                          in: path
                          required: true
                          schema:
                            type: string
                            format: uuid
                      responses:
                        '200':
                          description: ok
                    post:
                      operationId: updateCustomer
                      parameters:
                        - name: customerId
                          in: path
                          required: true
                          schema:
                            type: string
                            format: uuid
                      responses:
                        '200':
                          description: ok
                components:
                  securitySchemes:
                    oauth:
                      type: oauth2
                      flows:
                        clientCredentials:
                          tokenUrl: https://auth.acme.com/token
                          scopes:
                            orders:write: Write orders
                  schemas:
                    OrderStatus:
                      type: string
                      enum: [PENDING, CANCELED]
                """, StandardCharsets.UTF_8);

        Files.writeString(svcB.resolve("billing.yaml"), """
                openapi: 3.0.3
                info:
                  title: Billing
                  version: "1.0"
                servers:
                  - url: https://api.acme.com/v1
                  - url: http://localhost:8080
                paths:
                  /customers/{id}:
                    get:
                      operationId: getCustomer
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema:
                            type: integer
                            format: int64
                      responses:
                        '200':
                          description: ok
                    post:
                      operationId: mutateCustomer
                      parameters:
                        - name: id
                          in: path
                          required: true
                          schema:
                            type: integer
                            format: int64
                      responses:
                        '200':
                          description: ok
                  /internal/reconcile:
                    get:
                      operationId: reconcile
                      responses:
                        '200':
                          description: ok
                components:
                  securitySchemes:
                    basicAuth:
                      type: http
                      scheme: basic
                  schemas:
                    OrderStatus:
                      type: string
                      enum: [PENDING, CANCELLED]
                """, StandardCharsets.UTF_8);

        List<ReportingArguments.ReportFormat> prevFormats = reportingArguments.getReportFormat();
        String prevOutput = reportingArguments.getOutputReportFolder();
        try {
            ReflectionTestUtils.setField(reportingArguments, "reportFormat",
                    List.of(ReportingArguments.ReportFormat.SARIF));
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", reportDir.toString());

            int exitCode = portfolioLintRunner.run(new PortfolioRunRequest(
                    List.of(tempDir.resolve("p1_*").toString()),
                    List.of(),
                    List.of("RouteAndOperationCollision", "EffectiveSecurityAndScope",
                            "ServerAndExposureBoundary", "SharedEnumDrift", "ResourceIdentifierDrift"),
                    List.of()));

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
            String sarif = Files.readString(reportDir.resolve("cats-report.sarif"), StandardCharsets.UTF_8);
            Assertions.assertThat(sarif)
                    .contains("RouteAndOperationCollisionPortfolioLinter")
                    .contains("EffectiveSecurityAndScopeDriftPortfolioLinter")
                    .contains("ServerAndExposureBoundaryPortfolioLinter")
                    .contains("SharedEnumDriftPortfolioLinter")
                    .contains("ResourceIdentifierDriftPortfolioLinter");
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "reportFormat", prevFormats);
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", prevOutput);
        }
    }

    @Test
    void shouldRunCustomPortfolioRulesEndToEndAndWriteSarif() throws IOException {
        Path svcA = Files.createDirectories(tempDir.resolve("cr_svc_a"));
        Path svcB = Files.createDirectories(tempDir.resolve("cr_svc_b"));
        Path rulesFile = tempDir.resolve("org-rules.yml");
        Path reportDir = tempDir.resolve("custom-rules-sarif");

        Files.writeString(svcA.resolve("orders.yaml"), """
                openapi: 3.0.3
                info:
                  title: Orders
                  version: "1.0"
                  x-audience: public
                  x-api-id: dup-api
                servers:
                  - url: https://api.acme.com/orders/v1
                paths:
                  /orders:
                    get:
                      parameters:
                        - name: X-Tenant-Id
                          in: header
                          required: true
                          schema:
                            type: string
                      responses:
                        '200':
                          description: ok
                """, StandardCharsets.UTF_8);

        Files.writeString(svcB.resolve("billing.yaml"), """
                openapi: 3.0.3
                info:
                  title: Billing
                  version: "1.0"
                  x-audience: public
                  x-api-id: dup-api
                servers:
                  - url: https://rogue.acme.com/billing/v1
                paths:
                  /billing:
                    get:
                      parameters:
                        - name: Tenant-Id
                          in: header
                          required: false
                          schema:
                            type: string
                      responses:
                        '200':
                          description: ok
                """, StandardCharsets.UTF_8);

        Files.writeString(rulesFile, """
                variables:
                  gatewayHost: "api\\\\.acme\\\\.com"
                rules:
                  - name: "publicGatewayHost"
                    description: "Public APIs must use production gateway"
                    severity: error
                    on: server
                    when: "contract.x-audience == 'public'"
                    expect:
                      that:
                        - "url matches '^https://${gatewayHost}/.*'"
                  - name: "uniqueApiId"
                    description: "Every API must have a unique x-api-id"
                    severity: error
                    on: contract
                    expect:
                      unique: "${x-api-id}"
                  - name: "consistentTenantHeader"
                    description: "Tenant header must be consistent"
                    severity: warn
                    on: parameter
                    when: "in == 'header' && name matches '(?i).*tenant.*'"
                    expect:
                      consistent: "${name} (${type}, required=${required})"
                """, StandardCharsets.UTF_8);

        List<ReportingArguments.ReportFormat> prevFormats = reportingArguments.getReportFormat();
        String prevOutput = reportingArguments.getOutputReportFolder();
        try {
            ReflectionTestUtils.setField(reportingArguments, "reportFormat",
                    List.of(ReportingArguments.ReportFormat.SARIF));
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", reportDir.toString());

            int exitCode = portfolioLintRunner.run(new PortfolioRunRequest(
                    List.of(tempDir.resolve("cr_*").toString()),
                    List.of(),
                    new LinterFilter(List.of(), List.of()),
                    new CustomRulesOptions(List.of(rulesFile.toFile()), true)));

            Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.FINDINGS);
            String sarif = Files.readString(reportDir.resolve("cats-report.sarif"), StandardCharsets.UTF_8);
            Assertions.assertThat(sarif)
                    .contains("CustomRule:publicGatewayHost")
                    .contains("CustomRule:uniqueApiId")
                    .contains("CustomRule:consistentTenantHeader");
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "reportFormat", prevFormats);
            ReflectionTestUtils.setField(reportingArguments, "outputReportFolder", prevOutput);
        }
    }

    @Test
    void shouldReturnUsageExitCodeForMissingOrInvalidCustomRulesInTextAndJsonModes() {
        int missingFileExit = portfolioLintRunner.run(new PortfolioRunRequest(
                List.of(tempDir.toString()), List.of(),
                new LinterFilter(List.of(), List.of()),
                new CustomRulesOptions(List.of(tempDir.resolve("does-not-exist.yml").toFile()), false)));
        Assertions.assertThat(missingFileExit).isEqualTo(CatsExitCode.USAGE);

        boolean prevJson = reportingArguments.isJsonOutput();
        try {
            ReflectionTestUtils.setField(reportingArguments, "jsonOutput", true);
            int rulesOnlyNoFiles = portfolioLintRunner.run(new PortfolioRunRequest(
                    List.of(tempDir.toString()), List.of(),
                    new LinterFilter(List.of(), List.of()),
                    new CustomRulesOptions(List.of(), true)));
            Assertions.assertThat(rulesOnlyNoFiles).isEqualTo(CatsExitCode.USAGE);
        } finally {
            ReflectionTestUtils.setField(reportingArguments, "jsonOutput", prevJson);
        }
    }
}
