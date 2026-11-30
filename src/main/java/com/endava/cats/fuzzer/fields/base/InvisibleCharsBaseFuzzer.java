package com.endava.cats.fuzzer.fields.base;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;

import java.util.List;

/**
 * Base class for fuzzers adding leading or trailing invisible characters to fields,
 * adapting expectations based on {@code --edgeSpacesStrategy}.
 */
public abstract class InvisibleCharsBaseFuzzer extends ExpectOnly2XXBaseFieldsFuzzer {
    private final ProcessingArguments processingArguments;

    /**
     * Creates a new strategy-aware invisible chars fields fuzzer.
     *
     * @param sc the service caller
     * @param lr the test case listener
     * @param cp files arguments
     * @param pa processing arguments carrying the edge-spaces strategy
     */
    protected InvisibleCharsBaseFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp, ProcessingArguments pa) {
        super(sc, lr, cp);
        this.processingArguments = pa;
    }

    protected boolean isTrimFirst() {
        return processingArguments == null
                || processingArguments.getEdgeSpacesStrategy() == ProcessingArguments.TrimmingStrategy.TRIM_AND_VALIDATE;
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenRequiredFieldsAreFuzzed() {
        return isTrimFirst() ? super.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed() : ResponseCodeFamilyPredefined.FOURXX;
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenOptionalFieldsAreFuzzed() {
        return isTrimFirst() ? super.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed() : ResponseCodeFamilyPredefined.FOURXX;
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern() {
        return isTrimFirst() ? super.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern() : ResponseCodeFamilyPredefined.FOURXX;
    }

    @Override
    public List<FuzzingStrategy> getFieldFuzzingStrategy(FuzzingData data, String fuzzedField) {
        return this.getInvisibleChars()
                .stream().map(value -> concreteFuzzStrategy().withData(value)).toList();
    }

    @Override
    public boolean isFuzzerWillingToFuzz(FuzzingData data, String fuzzedField) {
        return testCaseListener.isFieldNotADiscriminator(fuzzedField);
    }

    @Override
    public String description() {
        return "iterate through each field and send " + this.typeOfDataSentToTheService();
    }

    /**
     * Returns the list of invisible characters used for fuzzing.
     *
     * @return the list of invisible characters
     */
    public abstract List<String> getInvisibleChars();

    /**
     * Returns the concrete fuzzing strategy to apply (e.g. prefix or trail).
     *
     * @return the concrete fuzzing strategy
     */
    public abstract FuzzingStrategy concreteFuzzStrategy();
}
