package com.endava.cats.fuzzer.fields;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.fuzzer.fields.base.ExactValuesInFieldsFuzzer;
import com.endava.cats.generator.format.api.ValidDataFormat;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.report.TestCaseListener;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.function.Function;

/**
 * Fuzzer that min length exact values in string fields if 'minLength' property is defined.
 */
@Singleton
@FieldFuzzer
public class MinLengthExactValuesInStringFieldsFuzzer extends ExactValuesInFieldsFuzzer {

    /**
     * Creates a new MinLengthExactValuesInStringFieldsFuzzer instance.
     *
     * @param sc the service caller
     * @param lr the test case listener
     * @param cp files arguments
     */
    public MinLengthExactValuesInStringFieldsFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp) {
        this(sc, lr, cp, null);
    }

    /**
     * Creates a new MinLengthExactValuesInStringFieldsFuzzer instance.
     *
     * @param sc              the service caller
     * @param lr              the test case listener
     * @param cp              files arguments
     * @param validDataFormat format generator registry for semantic property values
     */
    @Inject
    public MinLengthExactValuesInStringFieldsFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp, ValidDataFormat validDataFormat) {
        super(sc, lr, cp, validDataFormat);
    }

    @Override
    protected String exactValueTypeString() {
        return "minLength";
    }

    @Override
    public Function<Schema, Number> getExactMethod() {
        return Schema::getMinLength;
    }
}