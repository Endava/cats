package com.endava.cats.fuzzer.contract.base;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.List;

@QuarkusTest
class AbstractRequestWithoutBodyLinterTest {

    private TestCaseListener testCaseListener;
    private AbstractRequestWithoutBodyLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        linter = new AbstractRequestWithoutBodyLinter(testCaseListener) {
            @Override
            protected HttpMethod targetHttpMethod() {
                return HttpMethod.GET;
            }
        };
    }

    @Test
    void shouldSkipWhenMethodDoesNotMatchOrOperationMissing() {
        FuzzingData postData = FuzzingData.builder().path("/items").method(HttpMethod.POST).pathItem(new PathItem()).build();
        linter.process(postData);
        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.contains("not matching target GET"));

        FuzzingData missingGet = FuzzingData.builder().path("/items").method(HttpMethod.GET).pathItem(new PathItem()).build();
        linter.process(missingGet);
        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.contains("GET method not present"));
    }

    @Test
    void shouldReportErrorWhenBodyPresentInRootOrParametersAndInfoWhenClean() {
        FuzzingData withRootBody = FuzzingData.builder()
                .path("/a")
                .method(HttpMethod.GET)
                .pathItem(new PathItem().get(new Operation().requestBody(new RequestBody())))
                .build();
        linter.process(withRootBody);

        FuzzingData withBodyParamName = FuzzingData.builder()
                .path("/b")
                .method(null)
                .pathItem(new PathItem().get(new Operation().parameters(Arrays.asList(null, new Parameter().name("body").in("query")))))
                .build();
        linter.process(withBodyParamName);

        FuzzingData withBodyParamIn = FuzzingData.builder()
                .path("/c")
                .method(HttpMethod.GET)
                .pathItem(new PathItem().get(new Operation().parameters(List.of(new Parameter().name("payload").in("BODY")))))
                .build();
        linter.process(withBodyParamIn);

        Mockito.verify(testCaseListener, Mockito.times(3))
                .reportResultError(Mockito.any(), Mockito.any(), Mockito.eq("GET has body"), Mockito.anyString());

        FuzzingData clean = FuzzingData.builder()
                .path("/d")
                .method(HttpMethod.GET)
                .pathItem(new PathItem().get(new Operation().parameters(List.of(new Parameter().name("limit").in("query")))))
                .build();
        linter.process(clean);
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.eq(clean), Mockito.eq("GET method does not have a body"));

        Assertions.assertThat(linter.skipForHttpMethods()).doesNotContain(HttpMethod.GET).contains(HttpMethod.POST, HttpMethod.OPTIONS);
        Assertions.assertThat(linter.runKey(clean)).isEqualTo("/dGET");
        Assertions.assertThat(linter.description()).isEqualTo("checks if GET methods have a body");
    }
}
