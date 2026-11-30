package com.endava.cats.fuzzer.fields.trailing;

import com.endava.cats.annotations.EmojiFuzzer;
import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.fuzzer.fields.base.InvisibleCharsBaseFuzzer;
import com.endava.cats.generator.simple.UnicodeGenerator;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import jakarta.inject.Singleton;

import java.util.List;

/**
 * Fuzzer trailing valid field values with multi code point emojis, adapting expectations to {@code --edgeSpacesStrategy}.
 */
@Singleton
@FieldFuzzer
@EmojiFuzzer
public class TrailingMultiCodePointEmojisInFieldsFuzzer extends InvisibleCharsBaseFuzzer {

    /**
     * Creates a new TrailingMultiCodePointEmojisInFieldsFuzzer instance.
     *
     * @param sc the service caller
     * @param lr the test case listener
     * @param cp files arguments
     * @param pa processing arguments
     */
    protected TrailingMultiCodePointEmojisInFieldsFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp, ProcessingArguments pa) {
        super(sc, lr, cp, pa);
    }

    @Override
    protected String typeOfDataSentToTheService() {
        return "values trailed with multi code point emojis";
    }

    @Override
    public List<String> getInvisibleChars() {
        return UnicodeGenerator.getMultiCodePointEmojis();
    }

    @Override
    public FuzzingStrategy concreteFuzzStrategy() {
        return FuzzingStrategy.trail();
    }
}
