package com.endava.cats.fuzzer.fields;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.fuzzer.fields.base.SanitizeStrategyBaseFieldsFuzzer;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import jakarta.inject.Singleton;

import java.util.List;

/**
 * Inserts Hangul Filler characters into field values, adapting expectations to {@code --sanitizationStrategy}.
 */
@FieldFuzzer
@Singleton
public class HangulFillerFieldsFuzzer extends SanitizeStrategyBaseFieldsFuzzer {
    private static final List<String> FILLERS = List.of("\u3164", "\uFFA0", "\u115F", "\u1160");

    /**
     * Creates a new HangulFillerFieldsFuzzer instance.
     *
     * @param sc the service caller
     * @param lr the test case listener
     * @param cp files arguments
     * @param pa processing arguments
     */
    public HangulFillerFieldsFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp, ProcessingArguments pa) {
        super(sc, lr, cp, pa);
    }

    @Override
    protected String typeOfDataSentToTheService() {
        return "Hangul filler characters";
    }

    @Override
    protected List<FuzzingStrategy> getFieldFuzzingStrategy(FuzzingData data, String fuzzedField) {
        return FuzzingStrategy.getFuzzingStrategies(data, fuzzedField, FILLERS, true);
    }

    @Override
    protected boolean isFuzzerWillingToFuzz(FuzzingData data, String fuzzedField) {
        return super.isFieldSkippableForSpecialCharsFuzzers(data, fuzzedField);
    }

    @Override
    public String description() {
        return "Inject Hangul filler characters to test for hidden-input handling";
    }
}
