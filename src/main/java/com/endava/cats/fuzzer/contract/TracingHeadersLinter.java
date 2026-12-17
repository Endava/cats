package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.inject.Singleton;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Checks if OpenAPI contract defines tracing information.
 */
@Linter
@Singleton
public class TracingHeadersLinter extends BaseLinter {
    static final List<String> HEADERS = Arrays.asList(
            "traceid", "correlationid", "requestid", "sessionid",
            "traceparent", "tracestate", "b3", "spanid", "amzntraceid", "cloudtracecontext"
    );
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());
    private final AtomicReference<MonitoringCache> monitoringCache = new AtomicReference<>();

    private record MonitoringCache(int openApiIdentity, Set<String> endpoints) {
    }

    /**
     * Creates a new TracingHeadersLinter instance.
     *
     * @param tcl the test case listener
     */
    public TracingHeadersLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check if the current path contains recommended headers such as CorrelationId/TraceId for HTTP method {}", data.getMethod());
        testCaseListener.addExpectedResult(log, "Recommended headers [TraceId/CorrelationId] must be present");

        if (data.getOpenApi() != null && data.getPath() != null
                && data.getOpenApi().getPaths() != null
                && monitoringEndpointsFor(data.getOpenApi()).contains(data.getPath())) {
            testCaseListener.skipTest(log, "Skipping tracing header check for monitoring endpoint");
            return;
        }

        List<CatsHeader> recommendedHeaders = data.getHeaders().stream()
                .filter(catsHeader -> HEADERS.parallelStream().anyMatch(this.replaceSpecialChars(catsHeader.getName()).toLowerCase(Locale.ROOT)::contains)).toList();

        if (recommendedHeaders.isEmpty()) {
            testCaseListener.reportResultError(log, data, "No traceId/correlationId headers", "Path does not contain the recommended [TracedId/CorrelationId] headers for HTTP method {}", data.getMethod());
        } else {
            testCaseListener.reportResultInfo(log, data, "Path contains the recommended [TracedId/CorrelationId] headers for HTTP method {}", data.getMethod());
        }
    }

    @Override
    protected String runKey(FuzzingData data) {
        return data.getPath() + data.getMethod();
    }

    private Set<String> monitoringEndpointsFor(OpenAPI openAPI) {
        int identity = System.identityHashCode(openAPI);
        MonitoringCache current = monitoringCache.get();
        if (current != null && current.openApiIdentity() == identity) {
            return current.endpoints();
        }
        Set<String> computed = OpenApiUtils.getMonitoringEndpoints(openAPI);
        monitoringCache.set(new MonitoringCache(identity, computed));
        return computed;
    }

    private String replaceSpecialChars(String header) {
        return header.replaceAll("[\\s-_]+", "");
    }

    @Override
    public String description() {
        return "verifies that all OpenAPI contract paths contain recommended headers like: CorrelationId/TraceId, etc. ";
    }
}
