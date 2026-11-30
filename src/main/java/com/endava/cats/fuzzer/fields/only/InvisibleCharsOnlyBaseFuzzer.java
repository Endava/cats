package com.endava.cats.fuzzer.fields.only;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.fuzzer.fields.base.Expect4XXForRequiredBaseFieldsFuzzer;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import io.swagger.v3.oas.models.media.Schema;

import java.util.List;

/**
 * Base class for fuzzers sending only invisible characters in fields,
 * adapting optional-field expectations based on {@code --edgeSpacesStrategy}.
 */
public abstract class InvisibleCharsOnlyBaseFuzzer extends Expect4XXForRequiredBaseFieldsFuzzer {
    private final FilterArguments filterArguments;

    /**
     * Creates a new strategy-aware invisible-chars-only fields fuzzer.
     *
     * @param sc the service caller
     * @param lr the test case listener
     * @param cp files arguments
     * @param fa filter arguments (also providing processing arguments)
     */
    protected InvisibleCharsOnlyBaseFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp, FilterArguments fa) {
        super(sc, lr, cp);
        this.filterArguments = fa;
    }

    protected boolean isTrimFirst() {
        ProcessingArguments pa = filterArguments == null ? null : filterArguments.getProcessingArguments();
        return pa == null || pa.getEdgeSpacesStrategy() == ProcessingArguments.TrimmingStrategy.TRIM_AND_VALIDATE;
    }

    @Override
    protected List<FuzzingStrategy> getFieldFuzzingStrategy(FuzzingData data, String fuzzedField) {
        Schema<?> schema = data.getRequestPropertyTypes().get(fuzzedField);
        return this.getInvisibleChars().stream()
                .map(value -> FuzzingStrategy.getFuzzStrategyWithRepeatedCharacterReplacingValidValue(schema, value))
                .toList();
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenOptionalFieldsAreFuzzed() {
        return isTrimFirst() ? super.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed() : ResponseCodeFamilyPredefined.FOURXX;
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern() {
        return ResponseCodeFamilyPredefined.FOURXX;
    }

    @Override
    public List<String> skipForFields() {
        return filterArguments.getSkipFields();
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
    abstract List<String> getInvisibleChars();
}
