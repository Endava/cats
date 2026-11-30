package com.endava.cats.fuzzer.fields.base;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.report.TestCaseListener;

/**
 * Base class for field fuzzers whose expectations depend on {@code --sanitizationStrategy}
 * ({@link ProcessingArguments.SanitizationStrategy#SANITIZE_AND_VALIDATE} vs
 * {@link ProcessingArguments.SanitizationStrategy#VALIDATE_AND_SANITIZE}).
 */
public abstract class SanitizeStrategyBaseFieldsFuzzer extends ExpectOnly2XXBaseFieldsFuzzer {
    private final ProcessingArguments processingArguments;

    /**
     * Creates a new strategy-aware sanitize fields fuzzer.
     *
     * @param sc the service caller
     * @param lr the test case listener
     * @param cp files arguments
     * @param pa processing arguments carrying the sanitization strategy
     */
    protected SanitizeStrategyBaseFieldsFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp, ProcessingArguments pa) {
        super(sc, lr, cp);
        this.processingArguments = pa;
    }

    protected boolean isSanitizeFirst() {
        return processingArguments == null || processingArguments.isSanitizeFirst();
    }

    public boolean shouldMaintainSize() {
        return !isSanitizeFirst();
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenRequiredFieldsAreFuzzed() {
        return isSanitizeFirst() ? super.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed() : ResponseCodeFamilyPredefined.FOURXX;
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenOptionalFieldsAreFuzzed() {
        return isSanitizeFirst() ? super.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed() : ResponseCodeFamilyPredefined.FOURXX;
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern() {
        return isSanitizeFirst() ? super.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern() : ResponseCodeFamilyPredefined.FOURXX;
    }
}
