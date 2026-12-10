package com.endava.cats.fuzzer.portfolio.base;

import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.api.PortfolioLinter;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;

import java.util.List;

public abstract class BasePortfolioLinter implements PortfolioLinter {
    protected static final String N_A = "N/A";
    protected final TestCaseListener testCaseListener;
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    protected BasePortfolioLinter(TestCaseListener testCaseListener) {
        this.testCaseListener = testCaseListener;
    }

    @Override
    public void lint(PortfolioContext portfolio) {
        FuzzingData data = FuzzingData.builder().path(N_A).contractPath(N_A).build();
        testCaseListener.createAndExecuteTest(log, fuzzerAdapter(), () -> executePortfolioCheck(portfolio, data), data);
    }

    private void executePortfolioCheck(PortfolioContext portfolio, FuzzingData data) {
        addPortfolioDefaults();
        if (portfolio == null || portfolio.contractCount() < 2) {
            testCaseListener.skipTest(log, "At least 2 contracts are required for cross-contract portfolio linting");
            return;
        }
        analyze(portfolio, data);
    }

    protected void addPortfolioDefaults() {
        testCaseListener.addServer(N_A);
        testCaseListener.addPath(N_A);
        testCaseListener.addContractPath(N_A);
        testCaseListener.addFullRequestPath(N_A);
        CatsRequest request = CatsRequest.empty();
        request.setHttpMethod(N_A);
        testCaseListener.addRequest(request);
    }

    protected void reportDrift(FuzzingData data, DriftReportSpec spec, List<String> findings) {
        testCaseListener.addScenario(log, spec.scenario());
        testCaseListener.addExpectedResult(log, spec.expected());
        if (findings.isEmpty()) {
            testCaseListener.reportResultInfo(log, data, spec.passMessage());
        } else {
            testCaseListener.reportResultWarn(log, data, spec.warnTitle(), String.join("\n", findings));
        }
    }

    public record DriftReportSpec(String scenario, String expected, String passMessage, String warnTitle) {
    }

    protected abstract void analyze(PortfolioContext portfolio, FuzzingData data);

    private Fuzzer fuzzerAdapter() {
        BasePortfolioLinter owner = this;
        return new Fuzzer() {
            @Override
            public void fuzz(FuzzingData data) {
                // invoked through PortfolioLinter.lint(PortfolioContext)
            }

            @Override
            public String description() {
                return owner.description();
            }

            @Override
            public String toString() {
                return owner.toString();
            }
        };
    }

    @Override
    public String toString() {
        return name();
    }
}
