package com.endava.cats.command;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.util.ConsoleUtils;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@QuarkusTest
class StatsCommandTest {

    private StatsCommand statsCommand;

    @BeforeEach
    void setup() {
        statsCommand = new StatsCommand();
    }

    @Test
    void shouldRunStats() {
        ReflectionTestUtils.setField(statsCommand, "logger", Mockito.mock(PrettyLogger.class));
        StatsCommand statsCommandSpy = Mockito.spy(statsCommand);
        CommandLine commandLine = new CommandLine(statsCommandSpy);
        commandLine.execute("--contract", "src/test/resources/openapi.yml");
        Mockito.verify(statsCommandSpy, Mockito.times(1)).displayText(Mockito.any());
        commandLine.execute("--contract", "src/test/resources/openapi.yml", "-j");
        Mockito.verify(statsCommandSpy, Mockito.times(1)).displayJson(Mockito.any());
    }

    @Test
    void shouldEmitNumericPathAndOperationSizesInJson() {
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(statsCommand, "logger", logger);

        int exitCode = new CommandLine(statsCommand).execute("--contract", "src/test/resources/openapi.yml", "-j");

        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(logger).noFormat(jsonCaptor.capture());
        JsonObject parsed = JsonParser.parseString(jsonCaptor.getValue()).getAsJsonObject();
        Assertions.assertThat(parsed.get("pathSize").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(parsed.get("operationSize").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(parsed.get("pathSize").getAsInt()).isPositive();
        Assertions.assertThat(parsed.get("operationSize").getAsInt()).isPositive();
    }

    @Test
    void shouldReturnARuntimeErrorWhenTheContractCannotBeRead(@TempDir Path tempDir) {
        int exitCode = new CommandLine(statsCommand).execute("--contract", tempDir.resolve("missing.yml").toString());

        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.RUNTIME_ERROR);
    }

    @ParameterizedTest
    @CsvSource({"PATHS, operation", "OPERATIONS, path"})
    void shouldShowOnlyRequestedScopeCountAlongsideDetailedComponents(String skipped, String visibleCount) {
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(statsCommand, "logger", logger);
        int exitCode = new CommandLine(statsCommand).execute("--contract", "src/test/resources/openapi.yml",
                "--detailed", "--skip", skipped + ",TITLE,VERSION,OPENAPI_VERSION");

        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
        Mockito.verify(logger).noFormat(Mockito.<String>argThat(line -> ConsoleUtils.stripAnsi(line).matches("[0-9,]+ " + visibleCount + "s?")));
        Mockito.verify(logger, Mockito.atLeastOnce()).noFormat(Mockito.eq("  {}  {}  {}"), Mockito.contains("schemas"),
                Mockito.anyString(), Mockito.anyString());
    }

    @Test
    void shouldAddBreakdownsBeforeShowingOperationEvidence() {
        var commandLine = new CommandLine(statsCommand);
        String compact = renderStats(commandLine);
        String breakdowns = renderStats(commandLine, "-v");
        String full = renderStats(commandLine, "-vv");

        Assertions.assertThat(compact).doesNotContain("Top operation tags", "Most reused schemas", "/paths/~1pet");
        Assertions.assertThat(breakdowns).contains("Top operation tags", "Most reused schemas", "OAuth scopes")
                .doesNotContain("/paths/~1pet");
        Assertions.assertThat(full).contains("/paths/~1pet");
        Assertions.assertThat(full.lines().count()).isGreaterThan(breakdowns.lines().count());
        Assertions.assertThat(renderStats(commandLine, "--verbose", "--verbose")).isEqualTo(full);
        Assertions.assertThat(renderStats(commandLine, "--detailed")).isEqualTo(full);
        Assertions.assertThat(renderStats(commandLine)).isEqualTo(compact);
    }

    @Test
    void shouldKeepBreakdownsShortAndHonorSkippedSections(@TempDir Path tempDir) throws IOException {
        String tags = IntStream.rangeClosed(1, 25).mapToObj("tag-%02d"::formatted).collect(Collectors.joining(", "));
        Path spec = Files.writeString(tempDir.resolve("many-tags.yml"), """
                openapi: 3.1.1
                info: {title: Tags, version: '1'}
                paths:
                  /items:
                    get:
                      tags: [%s]
                      responses: {'204': {description: OK}}
                """.formatted(tags));
        var commandLine = new CommandLine(statsCommand);
        String breakdowns = renderStats(commandLine, "--contract", spec.toString(), "-v");

        Assertions.assertThat(breakdowns).contains("Top operation tags", "(+20 more)", "tag-05")
                .doesNotContain("tag-06");
        Assertions.assertThat(renderStats(commandLine, "--contract", spec.toString(), "-v", "--skip", "INVENTORY,HTTP_METHODS,TAGS_OPERATIONS"))
                .doesNotContain("Top operation tags", "Methods", "tag-05");
        Assertions.assertThat(renderStats(commandLine, "--contract", spec.toString(), "-vv")).contains("tag-25");
    }

    @Test
    void shouldShowTheSameDiagnosticsWithEitherFullDetailFlag(@TempDir Path tempDir) throws IOException {
        Path spec = Files.writeString(tempDir.resolve("unresolved.yml"), """
                openapi: 3.1.1
                info: {title: Diagnostics, version: '1'}
                components:
                  schemas:
                    Item: {$ref: '#/components/schemas/Missing'}
                """);
        var commandLine = new CommandLine(statsCommand);
        String full = renderStats(commandLine, "--contract", spec.toString(), "-vv");

        Assertions.assertThat(full).contains("Unresolved reference at #/components/schemas/Item");
        Assertions.assertThat(renderStats(commandLine, "--contract", spec.toString(), "--detailed")).isEqualTo(full);
    }

    @Test
    void shouldKeepStructuredOutputIndependentOfVerbosity() {
        var commandLine = new CommandLine(statsCommand);
        String json = renderStats(commandLine, "-j");

        Assertions.assertThat(JsonParser.parseString(json).getAsJsonObject().has("overview")).isTrue();
        Assertions.assertThat(renderStats(commandLine, "-j", "-v")).isEqualTo(json);
        Assertions.assertThat(renderStats(commandLine, "-j", "-vv", "--skip", "INVENTORY")).isEqualTo(json);
    }

    private static String renderStats(CommandLine commandLine, String... options) {
        var args = new ArrayList<>(List.of(options));
        if (!args.contains("--contract")) {
            args.addAll(List.of("--contract", "src/test/resources/openapi.yml"));
        }
        var originalOut = System.out;
        var captured = new ByteArrayOutputStream();
        try (var stream = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setOut(stream);
            Assertions.assertThat(commandLine.execute(args.toArray(String[]::new))).isEqualTo(CatsExitCode.OK);
        } finally {
            System.setOut(originalOut);
        }
        return ConsoleUtils.stripAnsi(captured.toString(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "webhooks: {/change: {post: {responses: {'200': {description: OK}}}}}",
            "components: {schemas: {Body: {type: string}}}"
    })
    void shouldAcceptOpenApi31WithoutPaths(String section, @TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Test, version: '1'}
                """ + section);

        Assertions.assertThat(stats.get("pathSize").getAsInt()).isZero();
        Assertions.assertThat(stats.get("operationSize").getAsInt()).isZero();
        Assertions.assertThat(stats.get("openApiVersion").getAsString()).isEqualTo("V31");
        Assertions.assertThat(stats.get("sourceOpenApiVersion").getAsString()).isEqualTo("3.1.1");
        Assertions.assertThat(overviewDetails(stats, "inventory").getAsJsonArray("declaredServers")).isEmpty();
    }

    @Test
    void shouldKeepSwaggerVersionAndNormalizedDialect(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                swagger: '2.0'
                info: {title: Test, version: '1'}
                paths: {}
                """);

        Assertions.assertThat(stats.get("openApiVersion").getAsString()).isEqualTo("V30");
        Assertions.assertThat(stats.get("sourceOpenApiVersion").getAsString()).isEqualTo("2.0");
    }

    @Test
    void shouldReportUnresolvedReferencesWithoutReadingExampleValues(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Test, version: '1'}
                components:
                  schemas:
                    A: {$ref: '#/components/schemas/Missing'}
                    B: {type: object, example: {$ref: '#/example-not-a-reference'}}
                    C: {$ref: '#anAnchor'}
                    default: {$ref: '#/components/schemas/Missing'}
                """);

        Assertions.assertThat(stats.getAsJsonArray("diagnostics").toString())
                .contains("Unresolved reference at #/components/schemas/A")
                .contains("Anchor reference not assessed at #/components/schemas/C")
                .contains("Unresolved reference at #/components/schemas/default")
                .doesNotContain("/schemas/B");
    }

    @Test
    void shouldCountAuthoredComponentsAndResolveOperationOverrides(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Inventory, version: '1'}
                servers: [{url: 'https://example.test/v1'}]
                paths:
                  /v2/items:
                    servers: [{url: 'https://example.test/version2'}]
                    parameters:
                      - {$ref: '#/components/parameters/Old'}
                    post:
                      servers: [{url: 'https://account:password@example.test/v3?token=redactme'}]
                      parameters: [{in: header, name: Idempotency-Key, schema: {type: string}}]
                      requestBody: {$ref: '#/components/requestBodies/Upload'}
                      responses:
                        '200': {$ref: '#/components/responses/Download'}
                    get:
                      responses:
                        '200': {description: OK, content: {application/json: {schema: {type: object}}}}
                components:
                  parameters:
                    Old: {in: header, name: Idempotency-Key, deprecated: true, schema: {type: string}}
                  requestBodies:
                    Upload: {content: {text/csv: {schema: {type: string}}}}
                  responses:
                    Download:
                      description: Download
                      headers: {RateLimit-Limit: {schema: {type: integer}}}
                      content: {'application/vnd.report+json;version=4': {schema: {type: string}}}
                  headers:
                    X-RateLimit-Unused: {schema: {type: integer}}
                """);

        Assertions.assertThat(stats.getAsJsonArray("schemas")).isEmpty();
        Assertions.assertThat(stats.getAsJsonArray("consumesContentTypes").toString()).isEqualTo("[\"text/csv\"]");
        Assertions.assertThat(stats.getAsJsonArray("producesContentTypes").toString()).contains("version=4");
        Assertions.assertThat(stats.getAsJsonArray("rateLimitHeaders").toString()).isEqualTo("[\"ratelimit-limit\"]");
        JsonObject details = overviewDetails(stats, "inventory");
        String post = details.getAsJsonObject("operations").getAsJsonObject("/paths/~1v2~1items/post").toString();
        Assertions.assertThat(post).contains("header:Idempotency-Key", "/v3", "text/csv")
                .doesNotContain("version2", "password", "redactme");
        Assertions.assertThat(details.getAsJsonObject("versionEvidence").toString()).contains("v3", "version2", "version=4");
    }

    @Test
    void shouldSeparateRestWebhookAndCallbackOperations(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Inventory, version: '1'}
                paths:
                  /Aa:
                    post:
                      operationId: duplicate
                      tags: [billing, billing]
                      responses: {'200': {description: OK}}
                      callbacks:
                        onUpdate: {$ref: '#/components/callbacks/Update'}
                  /BB:
                    get:
                      operationId: duplicate
                      tags: [accounts]
                      responses: {'200': {description: OK}}
                webhooks:
                  shipment:
                    post: {responses: {'200': {description: OK}}}
                components:
                  callbacks:
                    Update:
                      '{$request.body#/url}':
                        post: {responses: {'200': {description: OK}}}
                """);

        Assertions.assertThat(stats.get("operationSize").getAsInt()).isEqualTo(2);
        JsonObject section = stats.getAsJsonObject("overview").getAsJsonObject("inventory");
        Assertions.assertThat(section.getAsJsonObject("summary").get("callbackOperations").getAsInt()).isOne();
        Assertions.assertThat(section.getAsJsonObject("summary").get("webhookOperations").getAsInt()).isOne();
        JsonObject details = section.getAsJsonObject("details");
        Assertions.assertThat(details.getAsJsonObject("operationsByTag").toString())
                .isEqualTo("{\"accounts\":1,\"billing\":1}");
        Assertions.assertThat(stats.getAsJsonArray("operationsMissingDescription").toString())
                .isEqualTo("[\"GET /BB\",\"POST /Aa\"]");
    }

    @Test
    void shouldPreserveEffectiveSecurityAlternativesAndScopes(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Access, version: '1'}
                security: [{oauth: [read], key: []}, {bearer: []}]
                paths:
                  /required:
                    get:
                      parameters: [{in: header, name: X-Page-Token, schema: {type: string}}]
                      responses: {'200': {description: OK}}
                  /public:
                    post: {security: [], responses: {'200': {description: OK}}}
                  /optional:
                    get: {security: [{}, {oauth: [write]}], responses: {'200': {description: OK}}}
                  /missing:
                    get: {security: [{unknown: []}], responses: {'200': {description: OK}}}
                components:
                  securitySchemes:
                    key: {type: apiKey, in: header, name: X-Access-Key}
                    oauth: {type: oauth2, flows: {clientCredentials: {tokenUrl: 'https://example.test/token', scopes: {read: Read, write: Write}}}}
                    bearer: {type: http, scheme: bearer}
                """);

        JsonObject access = stats.getAsJsonObject("overview").getAsJsonObject("access");
        JsonObject counts = access.getAsJsonObject("summary");
        for (String state : new String[]{"required", "none", "optional", "unresolved", "writesWithoutDeclaredRequirement"}) {
            Assertions.assertThat(counts.get(state).getAsInt()).as(state).isOne();
        }
        JsonObject detail = access.getAsJsonObject("details").getAsJsonObject("operations");
        Assertions.assertThat(detail.getAsJsonObject("/paths/~1required/get").getAsJsonArray("alternatives"))
                .hasSize(2).anyMatch(item -> item.getAsJsonObject().has("key") && item.getAsJsonObject().has("oauth"));
        Assertions.assertThat(overviewDetails(stats, "access").getAsJsonObject("oauthScopesUsed").toString())
                .contains("read", "write");
        Assertions.assertThat(stats.getAsJsonArray("authenticationHeaders").toString())
                .contains("authorization", "x-access-key").doesNotContain("page-token");
    }

    @Test
    void shouldDistinguishAbsentSecurityFromExplicitAnonymousAccess(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.0.3
                info: {title: Access, version: '1'}
                paths:
                  /absent:
                    delete: {responses: {'200': {description: OK}}}
                  /anonymous:
                    post: {security: [{}], responses: {'200': {description: OK}}}
                """);

        JsonObject counts = stats.getAsJsonObject("overview").getAsJsonObject("access").getAsJsonObject("summary");
        Assertions.assertThat(counts.get("unspecified").getAsInt()).isOne();
        Assertions.assertThat(counts.get("none").getAsInt()).isOne();
        Assertions.assertThat(counts.get("writesWithoutDeclaredRequirement").getAsInt()).isEqualTo(2);
    }

    @Test
    void shouldSeparateSuccessSchemasBodylessResponsesAndErrorFallbacks(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Consumer contract, version: '1'}
                paths:
                  /search:
                    head: {responses: {'200': {description: OK}}}
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json: {schema: {type: string}, example: sample}
                            text/csv: {}
                            text/plain: {schema: {$ref: "#/components/schemas/Missing"}}
                        '4XX': {$ref: '#/components/responses/Error'}
                        '5XX': {$ref: '#/components/responses/Error'}
                  /update:
                    patch:
                      responses:
                        '204': {description: Updated}
                        '205': {description: Reset}
                        default: {$ref: '#/components/responses/Error'}
                components:
                  schemas:
                    Problem: {type: object}
                  responses:
                    Error:
                      description: Error
                      content:
                        application/problem+json: {schema: {$ref: '#/components/schemas/Problem'}}
                """);

        JsonObject counts = stats.getAsJsonObject("overview").getAsJsonObject("completeness").getAsJsonObject("summary");
        for (String key : new String[]{"successMediaTypesWithoutSchema", "successMediaTypesWithSchema",
                "successMediaTypesWithUnresolvedSchema", "explicitClientErrors", "explicitServerErrors",
                "defaultWithoutExplicitErrors", "noDeclaredErrors", "sharedErrorSchemas"}) {
            Assertions.assertThat(counts.get(key).getAsInt()).as(key).isOne();
        }
        Assertions.assertThat(counts.get("bodylessSuccessResponses").getAsInt()).isEqualTo(3);
        Assertions.assertThat(counts.get("successWithoutDeclaredContent").getAsInt()).isZero();
        Assertions.assertThat(counts.get("problemDetailsResponses").getAsInt()).isEqualTo(3);
    }

    @Test
    void shouldCountDistinctRequestAndResponseDependentsAcrossFilesAndCycles(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("schemas.yaml"), """
                Tree:
                  type: object
                  properties:
                    next: {$ref: '#/Tree'}
                    leaf: {$ref: './contract.yaml#/components/schemas/Leaf'}
                """);
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Graph, version: '1'}
                paths:
                  /trees:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema: {$ref: './schemas.yaml#/Tree'}
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: {allOf: [{$ref: './schemas.yaml#/Tree'}, {$ref: './schemas.yaml#/Tree'}]}
                webhooks:
                  leaf:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema: {$ref: '#/components/schemas/Leaf'}
                      responses: {'204': {description: OK}}
                components:
                  schemas:
                    Leaf: {type: string}
                    Unused: {type: integer}
                """);

        JsonObject graph = overviewDetails(stats, "schemas");
        JsonObject schemas = graph.getAsJsonObject("schemas");
        JsonObject tree = schemas.getAsJsonObject("schemas.yaml#/Tree");
        Assertions.assertThat(tree.get("operations").getAsInt()).isOne();
        Assertions.assertThat(tree.getAsJsonArray("requestOperations")).hasSize(1);
        Assertions.assertThat(tree.getAsJsonArray("responseOperations")).hasSize(1);
        Assertions.assertThat(schemas.getAsJsonObject("#/components/schemas/Leaf").get("operations").getAsInt()).isEqualTo(2);
        Assertions.assertThat(graph.getAsJsonArray("unusedDeclaredSchemas").toString()).contains("Unused").doesNotContain("Leaf");
    }

    @Test
    void shouldAvoidClaimingUnusedSchemasWhenReferencesAreUnresolved(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Graph, version: '1'}
                paths:
                  /data:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json: {schema: {$ref: '#/components/schemas/Undefined'}}
                components:
                  schemas:
                    Candidate: {type: string}
                """);

        JsonObject summary = stats.getAsJsonObject("overview").getAsJsonObject("schemas").getAsJsonObject("summary");
        Assertions.assertThat(summary.get("status").getAsString()).isEqualTo("partial");
        Assertions.assertThat(summary.has("unusedDeclaredSchemas")).isFalse();
        Assertions.assertThat(stats.getAsJsonArray("unusedSchemes")).isEmpty();
    }

    @Test
    void shouldRequirePaginationEvidenceForCollectionsAndKeepSingletonsSeparate(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Pagination, version: '1'}
                paths:
                  /accounts:
                    parameters:
                      - {in: query, name: starting_after, schema: {type: string}}
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  data: {type: array, items: {type: string}}
                                  has_more: {type: boolean}
                  /sessions:
                    get:
                      parameters:
                        - {in: query, name: cursor, schema: {type: string}}
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  items: {type: array, items: {type: string}}
                                  response_metadata:
                                    properties:
                                      next_cursor: {type: string}
                  /items:
                    get:
                      parameters:
                        - {in: query, name: sort, schema: {type: string}}
                        - {in: query, name: startDate, schema: {type: string}}
                      responses:
                        '200':
                          description: OK
                          headers: {Link: {description: 'See related resources', schema: {type: string}}}
                          content:
                            application/json: {schema: {type: array, items: {type: string}}}
                            application/vnd.metadata+json:
                              schema: {properties: {nextLink: {type: string}}}
                            application/vnd.alternatives+json:
                              schema:
                                oneOf:
                                  - {type: array, items: {type: string}}
                                  - {properties: {nextLink: {type: string}}}
                  /items/{id}/:
                    get:
                      parameters: [{in: query, name: locale, schema: {type: string}}]
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: {type: object, properties: {data: {type: array, items: {type: string}}}}
                  /unknown:
                    get: {responses: {'200': {description: OK}}}
                """);

        JsonObject byOperation = overviewDetails(stats, "pagination").getAsJsonObject("operations");
        Assertions.assertThat(byOperation.getAsJsonObject("GET /accounts").getAsJsonArray("styles").toString()).contains("keyset");
        Assertions.assertThat(byOperation.getAsJsonObject("GET /sessions").toString()).contains("response_metadata.next_cursor", "cursor");
        Assertions.assertThat(byOperation.has("GET /items/{id}/")).isFalse();
        Assertions.assertThat(byOperation.getAsJsonObject("GET /unknown").get("state").getAsString()).isEqualTo("responseShapeUnknown");
        Assertions.assertThat(stats.getAsJsonArray("pathsMissingPagination").toString()).isEqualTo("[\"/items\"]");
    }

    @Test
    void shouldRequireProtocolEvidenceForPollingAndRestrictMonitoringCandidates(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Operations, version: '1'}
                paths:
                  /queued:
                    post:
                      parameters:
                        - {in: header, name: Idempotency-Key, schema: {type: string}}
                        - {in: header, name: TraceParent, schema: {type: string}}
                        - {in: header, name: If-Match, schema: {type: string}}
                      responses:
                        '202': {description: Accepted}
                        '429': {description: Slow down, headers: {Retry-After: {schema: {type: integer}}}}
                  /creates:
                    post:
                      responses:
                        '201': {description: Created, headers: {Location: {schema: {type: string}}}}
                  /jobs:
                    post:
                      responses:
                        '201': {description: Started, headers: {Operation-Location: {schema: {type: string}}}}
                  /linked:
                    post:
                      responses:
                        '202':
                          description: Started
                          links: {status: {operationId: jobStatus}}
                  /jobs/{id}/status:
                    get:
                      operationId: jobStatus
                      responses:
                        '200': {description: OK, headers: {ETag: {schema: {type: string}}}}
                  /events:
                    get:
                      responses:
                        '200':
                          description: Stream
                          content: {'text/event-stream; charset=utf-8': {schema: {type: string}}}
                  /v1/status:
                    get: {responses: {'200': {description: OK}}}
                  /write/health:
                    post: {responses: {'200': {description: OK}}}
                """);

        JsonObject details = overviewDetails(stats, "operational");
        Assertions.assertThat(details.getAsJsonObject("polling").keySet()).containsExactly("POST /jobs", "POST /linked");
        Assertions.assertThat(details.getAsJsonObject("accepted202").keySet()).containsExactly("POST /linked", "POST /queued");
        Assertions.assertThat(details.getAsJsonObject("monitoringCandidates").keySet()).containsExactly("GET /v1/status");
        Assertions.assertThat(details.getAsJsonObject("retryAfter429Or503").keySet()).containsExactly("POST /queued");
        Assertions.assertThat(details.getAsJsonObject("ifMatch").keySet()).containsExactly("POST /queued");
        Assertions.assertThat(details.getAsJsonObject("etag").keySet()).containsExactly("GET /jobs/{id}/status");
        Assertions.assertThat(details.getAsJsonObject("serverSentEvents").keySet()).containsExactly("GET /events");
        Assertions.assertThat(stats.getAsJsonArray("traceIdHeaders").toString()).contains("traceparent");
        Assertions.assertThat(stats.getAsJsonArray("idempotencyHeaders").toString()).contains("idempotency-key");
    }

    @Test
    void shouldMarkMissingPathItemsAsAnIncompleteSchemaInventory(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.1.1
                info: {title: Broken path, version: '1'}
                paths:
                  /unresolved: {$ref: '#/components/pathItems/Missing'}
                components:
                  schemas:
                    Data: {type: string}
                """);

        JsonObject graph = stats.getAsJsonObject("overview").getAsJsonObject("schemas");
        Assertions.assertThat(graph.getAsJsonObject("summary").get("status").getAsString()).isEqualTo("partial");
        Assertions.assertThat(stats.getAsJsonArray("unusedSchemes")).isEmpty();
    }

    @Test
    void shouldResolveParameterAndResponseReferencesToOtherOperations(@TempDir Path tempDir) throws IOException {
        JsonObject stats = readStats(tempDir, """
                openapi: 3.0.3
                info: {title: Pagination across paths, version: '1'}
                paths:
                  /account/keys:
                    get:
                      parameters:
                        - {in: query, name: page, schema: {type: integer}}
                        - {in: query, name: per_page, schema: {type: integer}}
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                properties:
                                  ssh_keys: {type: array, items: {type: string}}
                  /keys:
                    get:
                      parameters:
                        - {$ref: '#/paths/~1account~1keys/get/parameters/0'}
                        - {$ref: '#/paths/~1account~1keys/get/parameters/1'}
                      responses:
                        '200': {$ref: '#/paths/~1account~1keys/get/responses/200'}
                """);

        JsonObject pagination = overviewDetails(stats, "pagination").getAsJsonObject("operations");
        Assertions.assertThat(pagination.getAsJsonObject("GET /account/keys").toString()).contains("paginationDeclaredOrInferred");
        Assertions.assertThat(pagination.getAsJsonObject("GET /keys").toString()).contains("paginationDeclaredOrInferred", "per_page");
    }

    private static JsonObject overviewDetails(JsonObject stats, String section) {
        return stats.getAsJsonObject("overview").getAsJsonObject(section).getAsJsonObject("details");
    }

    private JsonObject readStats(Path tempDir, String content) throws IOException {
        Path contract = Files.writeString(tempDir.resolve("contract.yaml"), content);
        PrettyLogger logger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(statsCommand, "logger", logger);
        int exitCode = new CommandLine(statsCommand).execute("--contract", contract.toString(), "-j");

        Assertions.assertThat(exitCode).isEqualTo(CatsExitCode.OK);
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        Mockito.verify(logger).noFormat(json.capture());
        return JsonParser.parseString(json.getValue()).getAsJsonObject();
    }
}
