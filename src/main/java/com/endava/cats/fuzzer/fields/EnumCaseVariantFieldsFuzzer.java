package com.endava.cats.fuzzer.fields;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.fuzzer.executor.FieldsIteratorExecutor;
import com.endava.cats.fuzzer.fields.base.BaseEnumIteratorFieldsFuzzer;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Predicate;

@Singleton
@FieldFuzzer
public class EnumCaseVariantFieldsFuzzer extends BaseEnumIteratorFieldsFuzzer {
    private final ProcessingArguments processingArguments;

    /**
     * Constructor for initializing the fuzzer with the provided executor and processing arguments.
     *
     * @param executor            the executor used to perform the fuzzing
     * @param processingArguments the processing arguments
     */
    @Inject
    public EnumCaseVariantFieldsFuzzer(FieldsIteratorExecutor executor, ProcessingArguments processingArguments) {
        super(executor);
        this.processingArguments = processingArguments;
    }

    @Override
    protected ResponseCodeFamily getExpectedResponseCode() {
        return processingArguments.isAllowDifferentCaseEnumValues()
                ? ResponseCodeFamilyPredefined.TWOXX
                : ResponseCodeFamilyPredefined.FOURXX;
    }

    @Override
    protected Predicate<String> additionalFieldFilter(FuzzingData data) {
        return field -> !data.isQueryParam(field);
    }

    @Override
    protected BiFunction<Schema<?>, String, List<Object>> fuzzValueProducer() {
        return (schema, _) -> generateCaseVariants(schema.getEnum(), schema.getEnum());
    }

    @Override
    protected BiFunction<Schema<?>, String, List<Object>> fuzzValueProducer(FuzzingData data) {
        return (schema, field) -> {
            if (processingArguments.isAllowDifferentCaseEnumValues()) {
                Optional<Object> pinnedValue = catsExecutor.getRefDataValue(data, field);
                if (pinnedValue.isPresent()) {
                    return generateCaseVariants(List.of(pinnedValue.get()), schema.getEnum());
                }
            }
            return generateCaseVariants(schema.getEnum(), schema.getEnum());
        };
    }

    private static List<Object> generateCaseVariants(List<?> sourceValues, List<?> enumValues) {
        return sourceValues.stream()
                .filter(Objects::nonNull)
                .map(Object::toString)
                .map(CatsUtil::randomizeCase)
                .filter(fuzzed -> enumValues == null || !enumValues.contains(fuzzed))
                .map(Object.class::cast)
                .toList();
    }

    @Override
    protected String scenario() {
        return "Iterate through each possible enum values and send random casing.";
    }

    @Override
    public String description() {
        return "iterate through each enum field and send case-variant values to test case sensitivity of enum handling";
    }
}