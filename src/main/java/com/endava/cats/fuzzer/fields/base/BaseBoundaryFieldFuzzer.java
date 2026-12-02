package com.endava.cats.fuzzer.fields.base;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.generator.format.api.InvalidDataFormat;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.JsonUtils;
import io.swagger.v3.oas.models.media.Schema;

import java.util.List;

/**
 * Extend this class to provide concrete boundary values to be used for fuzzing.
 * The assumption is that expected response is a 4XX code when sending out of boundary values for the fuzzed fields.
 */
public abstract class BaseBoundaryFieldFuzzer extends ExpectOnly4XXBaseFieldsFuzzer {

    /**
     * Constructor for initializing common dependencies for fuzzing boundary fields.
     *
     * @param sc The {@link ServiceCaller} used to make service calls
     * @param lr The {@link TestCaseListener} for reporting test case events
     * @param cp The {@link FilesArguments} for file-related arguments
     */
    protected BaseBoundaryFieldFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp) {
        super(sc, lr, cp);
    }

    @Override
    public String typeOfDataSentToTheService() {
        return "outside the boundary values";
    }

    @Override
    public List<FuzzingStrategy> getFieldFuzzingStrategy(FuzzingData data, String fuzzedField) {
        Schema<?> schema = data.getRequestPropertyTypes().get(fuzzedField);
        if (!this.fuzzedFieldHasAnAssociatedSchema(schema) || !this.isFieldPartOfPayload(fuzzedField, data.getPayload())) {
            return List.of(FuzzingStrategy.skip().withData("Data type not matching " + getSchemaTypesTheFuzzerWillApplyTo()));
        }
        logger.debug("Field {} has an associated schema", fuzzedField);
        logger.note("Field [{}] schema is [{}] and type [{}]", fuzzedField, schema.getClass().getSimpleName(), schema.getType());
        Object generatedBoundaryValue = this.getBoundaryValue(schema, fuzzedField);
        if (this.isFieldFuzzable(fuzzedField, data) && generatedBoundaryValue != null) {
            logger.debug("Field {} is fuzzable and has boundary value", fuzzedField);
            logger.debug("{} type matching. Start fuzzing...", getSchemaTypesTheFuzzerWillApplyTo());
            return List.of(FuzzingStrategy.replace().withData(generatedBoundaryValue));
        }
        if (!this.hasBoundaryDefined(fuzzedField, data)) {
            logger.debug("Field {} does not have a boundary defined", fuzzedField);
            logger.skip("Boundaries not defined. Will skip fuzzing...");
            return List.of(FuzzingStrategy.skip().withData("No LEFT or RIGHT boundary info within the contract!"));
        }
        logger.debug("Data type not matching. Skipping fuzzing for {}", fuzzedField);
        logger.skip("Not {}. Will skip fuzzing...", getSchemaTypesTheFuzzerWillApplyTo());
        return List.of(FuzzingStrategy.skip().withData("Data type not matching " + getSchemaTypesTheFuzzerWillApplyTo()));
    }

    /**
     * There are cases when field is part of a different oneOf, anyOf element.
     *
     * @param field   the field being fuzzed
     * @param payload the payload
     * @return true if field is part of the payload, false otherwise
     */
    private boolean isFieldPartOfPayload(String field, String payload) {
        return JsonUtils.isFieldInJson(payload, field);
    }

    /**
     * Checks if the current field is fuzzable by the boundary fuzzers. The following cases might skip the current fuzzer:
     * <ol>
     *     <li>the fuzzed field schema is not fuzzable by the current fuzzer. Each boundary Fuzzer provides a list with all applicable schemas.</li>
     *     <li>there is no boundary defined for the current field. This is also specific for each Fuzzer</li>
     *     <li>the string format is not recognizable. Check {@link InvalidDataFormat} for supported formats</li>
     * </ol>
     *
     * @param fuzzedField the current fuzzed field
     * @param data        the current FuzzingData
     * @return true if the field is fuzzble, false otherwise
     */
    protected boolean isFieldFuzzable(String fuzzedField, FuzzingData data) {
        Schema schema = data.getRequestPropertyTypes().get(fuzzedField);
        return this.isRequestSchemaMatchingFuzzerType(schema) && this.hasBoundaryDefined(fuzzedField, data);
    }

    @Override
    public boolean isFuzzerWillingToFuzz(FuzzingData data, String fuzzedField) {
        return !FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(), fuzzedField);
    }

    private boolean fuzzedFieldHasAnAssociatedSchema(Schema schema) {
        return schema != null;
    }

    boolean isRequestSchemaMatchingFuzzerType(Schema schema) {
        return getSchemaTypesTheFuzzerWillApplyTo().stream()
                .anyMatch(currentSchemaType -> CatsModelUtils.isType(schema, currentSchemaType));
    }

    /**
     * Override this to provide information about which Schema {@code type} the Fuzzer is applicable to.
     * For example if the current Schema is of type String, but the Fuzzer applies to Integer values then the Fuzzer will get skipped.
     *
     * @return schema type for which the Fuzzer will apply.
     */
    public abstract List<String> getSchemaTypesTheFuzzerWillApplyTo();

    /**
     * The value that will be used for fuzzing.
     *
     * @param schema used to extract boundary information
     * @return a value to be used for fuzzing
     */
    public abstract Object getBoundaryValue(Schema schema);

    /**
     * Generates the boundary value with awareness of the target field name. Subclasses may override
     * to incorporate semantic field naming (such as ISO currency or country codes).
     *
     * @param schema      used to extract boundary information
     * @param fuzzedField the name/path of the field being fuzzed
     * @return a value to be used for fuzzing
     */
    protected Object getBoundaryValue(Schema schema, String fuzzedField) {
        return this.getBoundaryValue(schema);
    }

    /**
     * Override this to provide information about whether the current field has boundaries defined or not. For example a String
     * field without minLength defined is not considered to have a left boundary.
     *
     * @param fuzzedField used to extract boundary information
     * @param data        FuzzingData constructed by CATS
     * @return true if the filed has a boundary defined or false otherwise
     */
    public abstract boolean hasBoundaryDefined(String fuzzedField, FuzzingData data);
}
