package com.endava.cats.fuzzer.portfolio.base;

import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

@QuarkusTest
class BasePortfolioLinterTest {

    @Test
    void shouldSkipNullPortfolioAndExposeFuzzerAdapterMetadata() {
        TestCaseListener listener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(inv -> {
            inv.getArgument(2, Runnable.class).run();
            return null;
        }).when(listener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

        BasePortfolioLinter linter = new BasePortfolioLinter(listener) {
            @Override
            protected void analyze(PortfolioContext portfolio, FuzzingData data) {
                Assertions.fail("should not analyze null portfolio");
            }

            @Override
            public String description() {
                return "sample portfolio linter";
            }
        };

        linter.lint(null);

        ArgumentCaptor<Fuzzer> fuzzerCaptor = ArgumentCaptor.forClass(Fuzzer.class);
        Mockito.verify(listener).createAndExecuteTest(Mockito.any(), fuzzerCaptor.capture(), Mockito.any(), Mockito.any());
        Mockito.verify(listener).skipTest(Mockito.any(), Mockito.contains("At least 2 contracts"));

        Fuzzer adapter = fuzzerCaptor.getValue();
        adapter.fuzz(FuzzingData.builder().build());
        Assertions.assertThat(adapter.description()).isEqualTo("sample portfolio linter");
        Assertions.assertThat(adapter.toString()).isEqualTo(linter.toString());
    }
}
