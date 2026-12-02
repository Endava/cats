package com.endava.cats.fuzzer.contract;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import java.util.Collections;
import java.util.Set;

@QuarkusTest
class RecommendedHttpCodesLinterTest {

    private TestCaseListener testCaseListener;

    private RecommendedHttpCodesLinter recommendedHttpCodesContractInfoFuzzer;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        recommendedHttpCodesContractInfoFuzzer = new RecommendedHttpCodesLinter(testCaseListener);
    }

    @ParameterizedTest
    @CsvSource(value = {"400,500,200;POST", "400,500,201;POST", "400,500,202;POST", "400,500,204;POST", "400,404,500,201;PUT", "404,500,202;GET", "404,200;HEAD",
            "404,202;HEAD", "404,500,200;DELETE", "404,500,201;DELETE", "404,500,202;DELETE", "404,500,204;DELETE",
            "400,404,500,200;PATCH", "400,404,500,201;PATCH", "400,404,500,202;PATCH", "400,404,500,204;PATCH", "500,200;TRACE", "200;OPTIONS", "204;OPTIONS"}, delimiter = ';')
    void shouldReportInfoWhenAllResponseCodesAreValid(String responseCode, HttpMethod method) {
        FuzzingData data = ContractFuzzerDataUtilForTesting.prepareFuzzingData("PetStore", "lastName", method, responseCode.split(","));

        recommendedHttpCodesContractInfoFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultInfo(Mockito.any(), Mockito.any(), Mockito.eq("All recommended HTTP codes are defined!"));
    }

    @ParameterizedTest
    @CsvSource(value = {"400,500;POST;200|201|202|204", "400,500;POST;200|201|202|204", "400,202;POST;500", "500,204;POST;400", "404,500,201;PUT;400", "400,500,202;GET;404", "200;HEAD;404",
            "404;HEAD;200|202", "500,201;DELETE;404", "404,202;DELETE;500", "400,404,500;DELETE;200|201|202|204",
            "404,500,200;PATCH;400", "400,500,201;PATCH;404", "400,404,202;PATCH;500", "400,404,500;PATCH;200|201|202|204", "500,400;TRACE;200", "400,200;TRACE;500", "400;OPTIONS;200|204"}, delimiter = ';')
    void shouldReportErrorWhenAllResponseCodesAreValid(String responseCode, HttpMethod method, String missing) {
        FuzzingData data = ContractFuzzerDataUtilForTesting.prepareFuzzingData("PetStore", "lastName", method, responseCode.split(","));

        recommendedHttpCodesContractInfoFuzzer.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultError(Mockito.any(), Mockito.any(), Mockito.anyString(),
                Mockito.eq("The following recommended HTTP response codes are missing: {}"), Mockito.eq(Collections.singletonList(missing)));
    }


    @Test
    void shouldReturnSimpleClassNameForToString() {
        Assertions.assertThat(recommendedHttpCodesContractInfoFuzzer).hasToString(recommendedHttpCodesContractInfoFuzzer.getClass().getSimpleName());
    }

    @Test
    void shouldReturnMeaningfulDescription() {
        Assertions.assertThat(recommendedHttpCodesContractInfoFuzzer.description()).isEqualTo("verifies that the current path contains all recommended HTTP response codes for all operations");
    }

    @Test
    void shouldNotRequire404OnNonItemGetPathAndAllowRedirectCodes() {
        PathItem pathItem = new PathItem();
        pathItem.setGet(new Operation());

        FuzzingData singletonGet = FuzzingData.builder()
                .path("/settings/resolved")
                .method(HttpMethod.GET)
                .pathItem(pathItem)
                .responseCodes(Set.of("200", "500"))
                .build();
        recommendedHttpCodesContractInfoFuzzer.fuzz(singletonGet);

        FuzzingData redirectGet = FuzzingData.builder()
                .path("/payment-links/validate")
                .method(HttpMethod.GET)
                .pathItem(pathItem)
                .responseCodes(Set.of("302", "500"))
                .build();
        recommendedHttpCodesContractInfoFuzzer.fuzz(redirectGet);

        Mockito.verify(testCaseListener, Mockito.times(2))
                .reportResultInfo(Mockito.any(), Mockito.any(), Mockito.eq("All recommended HTTP codes are defined!"));
    }
}
