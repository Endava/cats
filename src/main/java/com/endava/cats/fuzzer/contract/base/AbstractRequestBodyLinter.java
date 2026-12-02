package com.endava.cats.fuzzer.contract.base;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.parameters.RequestBody;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public abstract class AbstractRequestBodyLinter extends BaseLinter {
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    protected AbstractRequestBodyLinter(TestCaseListener tcl) {
        super(tcl);
    }

    protected abstract HttpMethod targetHttpMethod();

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check if %s methods does not have a body".formatted(targetHttpMethod()));
        testCaseListener.addExpectedResult(log, "%s methods must define a requestBody with a valid schema".formatted(targetHttpMethod()));

        if (data.getMethod() != null && data.getMethod() != targetHttpMethod()) {
            testCaseListener.skipTest(log, "%s method not matching target %s".formatted(data.getMethod(), targetHttpMethod()));
            return;
        }

        Operation op = HttpMethod.getOperation(targetHttpMethod(), data.getPathItem());
        if (op == null) {
            testCaseListener.skipTest(log, "%s method not present".formatted(targetHttpMethod()));
            return;
        }

        RequestBody body = OpenApiUtils.resolveRequestBody(op.getRequestBody(), data.getOpenApi());
        boolean missing = true;

        if (body != null && body.getContent() != null) {
            for (Map.Entry<String, MediaType> entry : body.getContent().entrySet()) {
                if (entry.getValue() != null && entry.getValue().getSchema() != null) {
                    missing = false;
                    break;
                }
            }
        }

        if (missing) {
            testCaseListener.reportResultWarn(
                    log,
                    data,
                    "%s without request body".formatted(targetHttpMethod()),
                    "%s method should have a body".formatted(targetHttpMethod())
            );
        } else {
            testCaseListener.reportResultInfo(log, data, "%s method does have a body".formatted(targetHttpMethod()));
        }
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return Stream.concat(HttpMethod.restMethods().stream(), HttpMethod.discoveryMethods().stream())
                .filter(method -> method != targetHttpMethod())
                .toList();
    }

    @Override
    protected String runKey(FuzzingData data) {
        return data.getPath() + targetHttpMethod();
    }


    @Override
    public String description() {
        return "verifies that all %s operations define a request body schema (not null or empty)".formatted(targetHttpMethod());
    }
}
