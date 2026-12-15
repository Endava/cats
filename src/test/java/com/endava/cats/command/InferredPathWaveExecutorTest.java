package com.endava.cats.command;

import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.fields.SqlInjectionInStringFieldsFuzzer;
import com.endava.cats.fuzzer.http.BypassAuthenticationFuzzer;
import com.endava.cats.fuzzer.http.MalformedJsonFuzzer;
import com.endava.cats.fuzzer.http.PathNormalizationAclBypassFuzzer;
import com.endava.cats.fuzzer.http.SensitiveDataExposureFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.TestReportsGenerator;
import com.endava.cats.report.wfc.WfcReportBuilder;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import com.endava.cats.util.KeyValuePair;
import com.webfuzzing.commons.faults.DefinedFaultCategory;
import com.webfuzzing.commons.report.FaultCategoryId;
import com.webfuzzing.commons.report.Report;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

@QuarkusTest
class InferredPathWaveExecutorTest {

    private static final String ROUTES_SPEC = """
            openapi: 3.0.3
            info: { title: Routes API, version: 1.0.0 }
            paths:
              /routes/{routeOwner}/rules/{ruleId}:
                get:
                  parameters:
                    - name: routeOwner
                      in: path
                      required: true
                      schema: { type: string }
                    - name: ruleId
                      in: path
                      required: true
                      schema: { type: string }
                  responses:
                    '200':
                      description: ok
                      content:
                        application/json:
                          schema: { type: object }
            """;

    @Inject
    FuzzingDataFactory fuzzingDataFactory;
    @InjectSpy
    TestCaseListener testCaseListener;
    @Inject
    ReportingArguments reportingArguments;

    private ProcessingArguments processingArguments;
    private FilterArguments filterArguments;
    private ServiceCaller serviceCaller;
    private CatsExecutionEventPublisher eventPublisher;
    private List<CatsExecutionEvent> capturedEvents;
    private CatsCommand command;
    private InferredPathWaveExecutor executor;

    @BeforeEach
    void setup() {
        processingArguments = new ProcessingArguments();
        processingArguments.setInferUndocumentedPaths(true);
        processingArguments.setMaxInferredPaths(25);
        filterArguments = Mockito.mock(FilterArguments.class);
        Mockito.when(filterArguments.isHttpMethodSupplied(Mockito.any())).thenReturn(true);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                .thenReturn(List.of());
        serviceCaller = Mockito.mock(ServiceCaller.class);
        eventPublisher = new CatsExecutionEventPublisher();
        capturedEvents = new ArrayList<>();
        eventPublisher.subscribe(capturedEvents::add);
        ReflectionTestUtils.setField(testCaseListener, "testReportsGenerator", Mockito.mock(TestReportsGenerator.class));
        ReflectionTestUtils.setField(reportingArguments, "verbose", new boolean[]{true, true});
        testCaseListener.startSession();

        command = new CatsCommand();
        ReflectionTestUtils.setField(command, "processingArguments", processingArguments);
        ReflectionTestUtils.setField(command, "filterArguments", filterArguments);
        ReflectionTestUtils.setField(command, "fuzzingDataFactory", fuzzingDataFactory);
        ReflectionTestUtils.setField(command, "testCaseListener", testCaseListener);
        ReflectionTestUtils.setField(command, "serviceCaller", serviceCaller);
        ReflectionTestUtils.setField(command, "simpleExecutor", new SimpleExecutor(testCaseListener, serviceCaller));
        ReflectionTestUtils.setField(command, "executionEventPublisher", eventPublisher);
        executor = new InferredPathWaveExecutor(command, PrettyLoggerFactory.getLogger(InferredPathWaveExecutorTest.class));
    }

    @Test
    void shouldLeaveDiscoveryIdleWhenThereIsNoBudgetOrNoCandidate() {
        processingArguments.setMaxInferredPaths(0);

        Assertions.assertThat(executor.isEnabled()).isFalse();
        executor.runWave(parse(ROUTES_SPEC), List.of(), 5);

        processingArguments.setMaxInferredPaths(25);
        Assertions.assertThat(executor.isEnabled()).isTrue();
        executor.runWave(new OpenAPI(), List.of(), 5);

        Mockito.verifyNoInteractions(serviceCaller);
        Assertions.assertThat(capturedEvents).noneMatch(CatsExecutionEvent.WaveStarted.class::isInstance);
    }

    @Test
    void shouldAvoidSendingRequestsForInferredPathsInDryRun() {
        Mockito.when(filterArguments.isDryRun()).thenReturn(true);

        executor.runWave(parse(ROUTES_SPEC), List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);

        Mockito.verifyNoInteractions(serviceCaller);
        Assertions.assertThat(capturedEvents).anyMatch(CatsExecutionEvent.WaveStarted.class::isInstance);
    }

    @Test
    void shouldDetectConfirmedUndocumented2xxPathRunFollowUpsAndExportWfc310() {
        OpenAPI openAPI = parse(ROUTES_SPEC);
        BypassAuthenticationFuzzer bypassAuth = Mockito.mock(BypassAuthenticationFuzzer.class);
        SensitiveDataExposureFuzzer sensitiveData = Mockito.mock(SensitiveDataExposureFuzzer.class);
        SqlInjectionInStringFieldsFuzzer sqlInjection = Mockito.mock(SqlInjectionInStringFieldsFuzzer.class);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Set.of(HttpMethod.GET), "/routes/{routeOwner}/rules"))
                .thenReturn(List.of(bypassAuth, sensitiveData, sqlInjection));

        stubServiceCaller(data -> {
            if ("/routes/{routeOwner}/rules".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.GET) {
                return CatsResponse.builder().responseCode(200).responseContentType("application/json")
                        .httpMethod("GET").body("[{\"id\":\"r1\"}]").build();
            }
            return CatsResponse.builder().responseCode(404).responseContentType("application/json")
                    .httpMethod(data.getHttpMethod().name()).body("{\"error\":\"not found\"}").build();
        });

        executor.runWave(openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);

        Assertions.assertThat(capturedEvents)
                .anySatisfy(e -> Assertions.assertThat(e).isInstanceOfSatisfying(CatsExecutionEvent.WaveStarted.class,
                        w -> {
                            Assertions.assertThat(w.waveIndex()).isEqualTo(5);
                            Assertions.assertThat(w.totalWaves()).isEqualTo(5);
                            Assertions.assertThat(w.waveName()).isEqualTo("Undocumented Paths");
                        }));

        List<CatsTestCaseSummary> summaries = summaries();
        Assertions.assertThat(summaries)
                .hasSize(1)
                .allSatisfy(s -> {
                    Assertions.assertThat(s.getPath()).isEqualTo("/routes/{routeOwner}/rules");
                    Assertions.assertThat(s.getResultReason()).isEqualTo(Reason.UNDOCUMENTED_PATH_ACCESSIBLE.value());
                    Assertions.assertThat(s.getConfidence()).isEqualTo(FindingConfidence.CONFIRMED);
                    Assertions.assertThat(s.getError()).isTrue();
                });

        Mockito.verify(bypassAuth).fuzz(Mockito.argThat(FuzzingData::isInferredPath));
        Mockito.verify(sensitiveData).fuzz(Mockito.argThat(FuzzingData::isInferredPath));
        Mockito.verify(sqlInjection).fuzz(Mockito.argThat(FuzzingData::isInferredPath));

        Report wfcReport = WfcReportBuilder.build(summaries, null, openAPI, List.of(), null, "1.0.0", 1L);
        Assertions.assertThat(wfcReport.getProblemDetails().getRest().getEndpointIds())
                .containsExactly("GET:/routes/{routeOwner}/rules/{ruleId}");
        Assertions.assertThat(wfcReport.getFaults().getFoundFaults())
                .hasSize(1)
                .allSatisfy(ff -> {
                    Assertions.assertThat(ff.getOperationId()).isEqualTo("GET:/routes/{routeOwner}/rules/{ruleId}");
                    Assertions.assertThat(ff.getFaultCategories())
                            .extracting(FaultCategoryId::getCode, FaultCategoryId::getContext)
                            .containsExactly(Assertions.tuple(
                                    DefinedFaultCategory.SECURITY_HIDDEN_ACCESSIBLE_ENDPOINT.getCode(),
                                    "GET /routes/{routeOwner}/rules"));
                });
    }

    @Test
    void shouldSuppressSoft404HtmlCatchAllWithZeroFalsePositives() {
        OpenAPI openAPI = parse(ROUTES_SPEC);
        BypassAuthenticationFuzzer bypassAuth = Mockito.mock(BypassAuthenticationFuzzer.class);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.anyString()))
                .thenReturn(List.of(bypassAuth));

        stubServiceCaller(data -> CatsResponse.builder()
                .responseCode(200)
                .responseContentType("text/html; charset=utf-8")
                .httpMethod(data.getHttpMethod().name())
                .body("<!doctype html><html><head><title>SPA</title></head><body>root</body></html>")
                .build());

        executor.runWave(openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);

        Assertions.assertThat(summaries()).isEmpty();
        Mockito.verifyNoInteractions(bypassAuth);
    }

    @Test
    void shouldReportFirmFindingOn405AllowAndFuzzSafeWriteMethodsOnly() {
        OpenAPI openAPI = parse(ROUTES_SPEC);
        MalformedJsonFuzzer malformedJson = Mockito.mock(MalformedJsonFuzzer.class);
        BypassAuthenticationFuzzer bypassAuth = Mockito.mock(BypassAuthenticationFuzzer.class);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.eq("/routes")))
                .thenReturn(List.of(malformedJson, bypassAuth));

        stubServiceCaller(data -> {
            if ("/routes".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.GET) {
                return CatsResponse.builder()
                        .responseCode(405)
                        .httpMethod("GET")
                        .headers(List.of(new KeyValuePair<>("Allow", "POST, DELETE, OPTIONS")))
                        .body("")
                        .build();
            }
            return CatsResponse.builder().responseCode(404).httpMethod(data.getHttpMethod().name()).body("").build();
        });

        executor.runWave(openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);

        Assertions.assertThat(summaries())
                .hasSize(1)
                .allSatisfy(s -> {
                    Assertions.assertThat(s.getPath()).isEqualTo("/routes");
                    Assertions.assertThat(s.getResultReason()).isEqualTo(Reason.UNDOCUMENTED_PATH_ACCESSIBLE.value());
                    Assertions.assertThat(s.getConfidence()).isEqualTo(FindingConfidence.FIRM);
                });

        Mockito.verify(malformedJson).fuzz(Mockito.argThat(d -> d.getMethod() == HttpMethod.POST && d.isInferredPath()));
        Mockito.verify(malformedJson, Mockito.never()).fuzz(Mockito.argThat(d -> d.getMethod() == HttpMethod.DELETE));
    }

    @Test
    void shouldSkipDiscoveryOn403AndRunPathNormalizationAclBypass() {
        OpenAPI openAPI = parse(ROUTES_SPEC);
        PathNormalizationAclBypassFuzzer aclBypass = Mockito.mock(PathNormalizationAclBypassFuzzer.class);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Set.of(HttpMethod.GET), "/routes"))
                .thenReturn(List.of(aclBypass));

        stubServiceCaller(data -> {
            if ("/routes".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.GET) {
                return CatsResponse.builder().responseCode(403).httpMethod("GET").body("{\"error\":\"forbidden\"}").build();
            }
            return CatsResponse.builder().responseCode(404).httpMethod(data.getHttpMethod().name()).body("").build();
        });

        executor.runWave(openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);

        Assertions.assertThat(summaries()).isEmpty();
        Mockito.verify(aclBypass).fuzz(Mockito.argThat(d -> "/routes".equals(d.getPath()) && d.isInferredPath()));
    }

    @Test
    void shouldReportServerErrorWhenInferredPathReturns500AndCanaryReturns404() {
        OpenAPI openAPI = parse(ROUTES_SPEC);
        stubServiceCaller(data -> {
            if ("/routes".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.GET) {
                return CatsResponse.builder().responseCode(500).httpMethod("GET").body("NullPointerException").build();
            }
            return CatsResponse.builder().responseCode(404).httpMethod(data.getHttpMethod().name()).body("").build();
        });

        executor.runWave(openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);

        Assertions.assertThat(summaries())
                .hasSize(1)
                .allSatisfy(s -> {
                    Assertions.assertThat(s.getPath()).isEqualTo("/routes");
                    Assertions.assertThat(s.getResultReason()).isEqualTo(Reason.SERVER_ERROR.value());
                    Assertions.assertThat(s.getError()).isTrue();
                });
    }

    @Test
    void shouldNotCallServiceInDryRunMode() {
        OpenAPI openAPI = parse(ROUTES_SPEC);
        Mockito.when(filterArguments.isDryRun()).thenReturn(true);

        executor.runWave(openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);

        Mockito.verifyNoInteractions(serviceCaller);
        Assertions.assertThat(capturedEvents)
                .anySatisfy(e -> Assertions.assertThat(e).isInstanceOf(CatsExecutionEvent.WaveStarted.class));
    }

    @Test
    void shouldSuppressUndocumentedCodeAndSchemaWarningsInTestCaseListenerForInferredPaths() {
        OpenAPI openAPI = parse(ROUTES_SPEC);
        FuzzingData inferredData = fuzzingDataFactory.forInferredPath(new FuzzingDataFactory.InferredPathRequest(
                "/routes", "/routes/{routeOwner}/rules/{ruleId}", HttpMethod.GET, new io.swagger.v3.oas.models.PathItem(), openAPI));
        PrettyLogger log = PrettyLoggerFactory.getLogger(InferredPathWaveExecutorTest.class);
        Fuzzer dummyFuzzer = new Fuzzer() {
            @Override
            public void fuzz(FuzzingData data) {
                // no-op
            }

            @Override
            public String description() {
                return "test";
            }
        };

        testCaseListener.beforeFuzz(dummyFuzzer.getClass(), inferredData.getContractPath(), "GET");
        testCaseListener.createAndExecuteTest(log, dummyFuzzer, () -> {
            CatsResponse response = CatsResponse.builder().responseCode(200).responseContentType("application/json")
                    .httpMethod("GET").body("{\"ok\":true}").build();
            testCaseListener.addResponse(response);
            testCaseListener.reportResult(log, inferredData, response, ResponseCodeFamilyPredefined.TWOXX);
        }, inferredData);
        testCaseListener.afterFuzz(inferredData.getContractPath());

        Assertions.assertThat(summaries())
                .hasSize(1)
                .allSatisfy(s -> {
                    Assertions.assertThat(s.getError()).isFalse();
                    Assertions.assertThat(s.getWarning()).isFalse();
                });
    }

    @Test
    void shouldHandleOptionsFallback400Rejected405NoDistinctMethodsAndInvalidResponses() {
        OpenAPI openAPI = parse(ROUTES_SPEC);
        // 1. OPTIONS fallback advertises POST while GET returns 404
        MalformedJsonFuzzer malformedJson = Mockito.mock(MalformedJsonFuzzer.class);
        Mockito.when(filterArguments.filterOutFuzzersNotMatchingHttpMethodsAndPath(Mockito.any(), Mockito.eq("/routes")))
                .thenReturn(List.of(malformedJson));

        stubServiceCaller(data -> {
            if ("/routes".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.OPTIONS) {
                return CatsResponse.builder().responseCode(200).httpMethod("OPTIONS")
                        .headers(List.of(new KeyValuePair<>("Allow", "POST, GET"))).body("").build();
            }
            if ("/routes/{routeOwner}/rules".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.GET) {
                return CatsResponse.builder().responseCode(400).httpMethod("GET").body("{\"err\":\"bad param\"}").build();
            }
            if ("/routes/{routeOwner}".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.GET) {
                return CatsResponse.builder().responseCode(999).httpMethod("GET").body("").build();
            }
            return CatsResponse.builder().responseCode(404).httpMethod(data.getHttpMethod().name()).body("").build();
        });

        executor.runWave(openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);

        Assertions.assertThat(summaries())
                .anySatisfy(s -> {
                    Assertions.assertThat(s.getPath()).isEqualTo("/routes");
                    Assertions.assertThat(s.getConfidence()).isEqualTo(FindingConfidence.FIRM);
                });
        Mockito.verify(malformedJson).fuzz(Mockito.argThat(d -> d.getMethod() == HttpMethod.POST && d.isInferredPath()));

        // 2. 405 without distinct Allow methods (GET only) -> skipped, no finding
        summaries().clear();
        stubServiceCaller(data -> {
            if ("/routes".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.GET) {
                return CatsResponse.builder().responseCode(405).httpMethod("GET")
                        .headers(List.of(new KeyValuePair<>("Allow", "GET"))).body("").build();
            }
            if ("/routes/{routeOwner}".equals(data.getRelativePath()) && data.getHttpMethod() == HttpMethod.GET) {
                return CatsResponse.builder().responseCode(400).httpMethod("GET").body("").build();
            }
            return CatsResponse.builder().responseCode(404).httpMethod(data.getHttpMethod().name()).body("").build();
        });
        executor.runWave(openAPI, List.of("/routes/{routeOwner}/rules/{ruleId}"), 5);
        Assertions.assertThat(summaries()).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private List<CatsTestCaseSummary> summaries() {
        return (List<CatsTestCaseSummary>) ReflectionTestUtils.getField(testCaseListener, "testCaseSummaryDetails");
    }

    private void stubServiceCaller(Function<ServiceData, CatsResponse> handler) {
        Mockito.when(serviceCaller.call(Mockito.any(ServiceData.class))).thenAnswer(inv -> {
            ServiceData data = inv.getArgument(0);
            CatsResponse response = handler.apply(data);
            testCaseListener.addResponse(response);
            return response;
        });
    }

    private static OpenAPI parse(String yaml) {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        return new OpenAPIV3Parser().readContents(yaml, null, options).getOpenAPI();
    }
}
