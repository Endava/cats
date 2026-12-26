package com.endava.cats.fuzzer.fields.base;


import com.endava.cats.args.FilesArguments;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.FuzzingConstraints;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.QueryParamAliases;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.RequestTargetResolver;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.FuzzingResult;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.media.Schema;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * This class performs the actual fuzzing. It can be extended to provide expected result codes based on different fuzzing scenarios.
 */
public abstract class BaseFieldsFuzzer implements Fuzzer {
    private static final int HTTP_URL_PARAM_SAFE_LENGTH = 4096;

    /**
     * The logger used by all subclasses.
     */
    protected final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    /**
     * The test case listener to report test events.
     */
    protected final TestCaseListener testCaseListener;
    /**
     * Files arguments.
     */
    protected final FilesArguments filesArguments;
    private final ServiceCaller serviceCaller;

    /**
     * Constructor for initializing common dependencies for fuzzing fields.
     *
     * @param sc The {@link ServiceCaller} used to make service calls
     * @param lr The {@link TestCaseListener} for reporting test case events
     * @param cp The {@link FilesArguments} for file-related arguments
     */
    protected BaseFieldsFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp) {
        this.serviceCaller = sc;
        this.testCaseListener = lr;
        this.filesArguments = cp;
    }


    @Override
    public boolean isApplicableTo(FuzzingData data) {
        return data.isRootTextPayload() || Fuzzer.super.isApplicableTo(data);
    }

    @Override
    public void fuzz(FuzzingData data) {
        Set<String> allFields = new HashSet<>(data.getAllFieldsByHttpMethod());
        if (data.isRootTextPayload()) {
            allFields.add("$");
        }
        logger.debug("All required fields, including subfields: {}", data.getAllRequiredFields());
        logger.debug("All fields {}", allFields);

        List<String> fieldsToBeRemoved = FilesArguments.getFieldsToRemoveFromRefData(
                FilesArguments.resolveRefData(filesArguments, data.getPath(), data.getMethod()));
        logger.note("The following fields marked as [{}] in refData will not be fuzzed: {}",
                ServiceCaller.CATS_REMOVE_FIELD, fieldsToBeRemoved);
        fieldsToBeRemoved.stream()
                .map(field -> QueryParamAliases.resolveLocationSelector(data.getQueryParamAliases(), field))
                .forEach(allFields::remove);

        if (allFields.isEmpty()) {
            logger.skip("Skipped due to: no fields to fuzz!");
            return;
        }
        for (String fuzzedField : allFields) {
            fuzzSingleField(data, fuzzedField);
        }
    }

    private void fuzzSingleField(FuzzingData data, String fuzzedField) {
        logger.debug("Fuzzing {}", fuzzedField);
        for (FuzzingStrategy fuzzingStrategy : this.getFieldFuzzingStrategy(data, fuzzedField)
                .stream().filter(strategy -> !strategy.isSkip())
                .toList()) {
            logger.debug("Running strategy {} for {}", fuzzingStrategy.name(), fuzzedField);
            logger.debug("Payload {}", data.getPayload());
            testCaseListener.createAndExecuteTest(logger, this, () -> process(data, fuzzedField, fuzzingStrategy), data);
        }
    }

    /**
     * Does the actual fuzzing logic.
     *
     * @param data            data with all the fuzzing context
     * @param fuzzedField     the field being fuzzed
     * @param fuzzingStrategy the strategy applied for fuzzing
     */
    protected void process(FuzzingData data, String fuzzedField, FuzzingStrategy fuzzingStrategy) {
        FuzzingConstraints fuzzingConstraints = this.createFuzzingConstraints(data, fuzzingStrategy, fuzzedField);
        if (!this.isFuzzingPossible(data, fuzzedField, fuzzingStrategy)) {
            logger.debug("Fuzzing not possible!");
            FuzzingStrategy strategy = this.createSkipStrategy(fuzzingStrategy);
            testCaseListener.skipTest(logger, (String) strategy.process(""));
            logger.info("{} " + strategy.getData().toString(), fuzzedField);
            return;
        }
        String displayField = QueryParamAliases.toWireName(data.getQueryParamAliases(), fuzzedField);
        testCaseListener.addScenario(logger, "Send [{}] in request fields: field [{}], value [{}], is required [{}]",
                this.typeOfDataSentToTheService(), displayField, fuzzingStrategy.truncatedValue(), fuzzingConstraints.getRequiredString());
        logger.debug("Fuzzing possible...");
        boolean rootText = data.isRootTextPayload() && "$".equals(fuzzedField);
        FuzzingResult fuzzingResult = rootText ? fuzzRootTextPayload(data.getPayload(), fuzzingStrategy)
                : FuzzingStrategy.replaceField(data.getPayload(), fuzzedField, fuzzingStrategy);
        boolean isFuzzedValueMatchingPattern = this.isFuzzedValueMatchingPattern(fuzzingResult.fuzzedValue(), data, fuzzedField);

        List<RequestTarget> mutationTargets = rootText ? List.of(RequestTarget.requestBody())
                : RequestTargetResolver.resolvePayloadField(data, fuzzedField);
        ServiceData.ServiceDataBuilder serviceDataBuilder = ServiceData.from(data)
                .payload(fuzzingResult.json())
                .mutationTargets(mutationTargets);
        if (!rootText) {
            serviceDataBuilder.responseValidationField(displayField);
        }
        ServiceData serviceData = serviceDataBuilder.build();
        ResponseCodeFamily expectedResponseCodeBasedOnConstraints = adjustForTransportConstraints(
                this.getExpectedResponseCodeBasedOnConstraints(data, fuzzedField, isFuzzedValueMatchingPattern, fuzzingConstraints),
                mutationTargets, fuzzingStrategy);

        testCaseListener.addExpectedResult(logger, "Should return [{}]", expectedResponseCodeBasedOnConstraints.asString());
        if (!testCaseListener.shouldContinueExecution(logger, expectedResponseCodeBasedOnConstraints)) {
            testCaseListener.skipTest(logger, "Test skipped due to response code filtering");
            return;
        }
        CatsResponse response = serviceCaller.call(serviceData);
        boolean transportRejected = isTransportRejectedUrlRequest(response, mutationTargets, fuzzingStrategy, fuzzingResult.fuzzedValue());
        testCaseListener.reportResult(logger, data, response, expectedResponseCodeBasedOnConstraints,
                !transportRejected && this.shouldMatchResponseSchema(data),
                !transportRejected && this.shouldMatchContentType(data));
    }

    private static ResponseCodeFamily adjustForTransportConstraints(ResponseCodeFamily expected,
                                                                    List<RequestTarget> mutationTargets,
                                                                    FuzzingStrategy fuzzingStrategy) {
        if (expected == ResponseCodeFamilyPredefined.TWOXX && isNulByteInPathParameter(mutationTargets, fuzzingStrategy)) {
            return ResponseCodeFamilyPredefined.FOURXX_TWOXX;
        }
        return expected;
    }

    private static boolean isTransportRejectedUrlRequest(CatsResponse response, List<RequestTarget> mutationTargets,
                                                         FuzzingStrategy fuzzingStrategy, Object fuzzedValue) {
        if (response == null) {
            return false;
        }
        int code = response.getResponseCode();
        if (code == 400 && isNulByteInPathParameter(mutationTargets, fuzzingStrategy)) {
            return true;
        }
        return (code == 400 || code == 414 || code == 431) && isOversizedUrlParameter(mutationTargets, fuzzedValue);
    }

    private static boolean isNulByteInPathParameter(List<RequestTarget> mutationTargets, FuzzingStrategy fuzzingStrategy) {
        return hasTargetLocation(mutationTargets, RequestTarget.Location.PATH)
                && fuzzingStrategy.getData() != null
                && String.valueOf(fuzzingStrategy.getData()).indexOf('\u0000') >= 0;
    }

    private static boolean isOversizedUrlParameter(List<RequestTarget> mutationTargets, Object fuzzedValue) {
        boolean isUrlParam = hasTargetLocation(mutationTargets, RequestTarget.Location.PATH)
                || hasTargetLocation(mutationTargets, RequestTarget.Location.QUERY);
        return isUrlParam && fuzzedValue != null && String.valueOf(fuzzedValue).length() > HTTP_URL_PARAM_SAFE_LENGTH;
    }

    private static boolean hasTargetLocation(List<RequestTarget> mutationTargets, RequestTarget.Location location) {
        return mutationTargets != null && mutationTargets.stream().anyMatch(target -> target.location() == location);
    }

    private FuzzingResult fuzzRootTextPayload(String payload, FuzzingStrategy fuzzingStrategy) {
        String currentValue = JsonUtils.parseAsJsonElement(payload).getAsString();
        Object fuzzedValue = fuzzingStrategy.process(currentValue);
        return new FuzzingResult(JsonUtils.serialize(fuzzedValue), fuzzedValue);
    }

    private FuzzingStrategy createSkipStrategy(FuzzingStrategy fuzzingStrategy) {
        return fuzzingStrategy.isSkip() ? fuzzingStrategy : FuzzingStrategy.skip().withData(
                "field could not be fuzzed. Possible reasons: field is not a primitive, is a discriminator, is passed as refData or is not matching the Fuzzer schemas");
    }

    /**
     * Fuzzing is not always possible. We will skip fuzzing if:
     * <ol>
     *     <li>the field is not a JSON primitive</li>
     *     <li>the field is not marked as skipped</li>
     *     <li>FuzzingStrategy is marked as skipped. This might happen if there is no boundary defined for the field, the Fuzzer cannot be applied to the current fuzzedField type or the String format is not recognized. </li>
     *     <li>each Fuzzer can have additional logic to skip its execution</li>
     * </ol>
     *
     * @param data            the current FuzzingData object
     * @param fuzzedField     the current fuzzed field
     * @param fuzzingStrategy the current FuzzingStrategy return by the current fuzzer
     * @return true if fuzzing is possible, false otherwise
     */
    private boolean isFuzzingPossible(FuzzingData data, String fuzzedField, FuzzingStrategy fuzzingStrategy) {
        boolean rootText = data.isRootTextPayload() && "$".equals(fuzzedField);
        boolean primitive = rootText ? JsonUtils.parseAsJsonElement(data.getPayload()).isJsonPrimitive()
                : JsonUtils.isPrimitive(data.getPayload(), fuzzedField);
        return !fuzzingStrategy.isSkip() && primitive && isFuzzerWillingToFuzz(data, fuzzedField)
                && !isSkippedField(data, fuzzedField);
    }

    private boolean isSkippedField(FuzzingData data, String fuzzedField) {
        return skipForFields().stream()
                .anyMatch(skipped -> QueryParamAliases.matchesFieldSelector(
                        data.getQueryParamAliases(), fuzzedField, skipped));
    }

    /**
     * Compute the expected response code based on various constraints. Each specific Fuzzer will override the methods to return what is expected when the following criteria are met:
     * <ol>
     *     <li>what is the expected response code when the fuzzed value is not matching the pattern defined inside the contract</li>
     *     <li>is the fuzzed field mandatory or not</li>
     * </ol>
     *
     * @param isFuzzedValueMatchingPattern is the fuzzed value matching the pattern defined in the contract?
     * @param fuzzingConstraints           fuzzing constraints associated to the current fuzzed field
     * @return the appropriate ResponseCodeFamily based on the supplied conditions
     */
    protected ResponseCodeFamily getExpectedResponseCodeBasedOnConstraints(FuzzingData data, String fuzzedField, boolean isFuzzedValueMatchingPattern, FuzzingConstraints fuzzingConstraints) {
        logger.trace("Evaluating response code constraints for field {} on path {}", fuzzedField, data.getPath());
        return this.getExpectedResponseCodeBasedOnConstraints(isFuzzedValueMatchingPattern, fuzzingConstraints);
    }

    private ResponseCodeFamily getExpectedResponseCodeBasedOnConstraints(boolean isFuzzedValueMatchingPattern, FuzzingConstraints fuzzingConstraints) {
        if (!isFuzzedValueMatchingPattern) {
            return this.getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern();
        }
        return this.getResultCodeBasedOnMandatoryFieldsFuzzed(fuzzingConstraints.hasMinLengthOrMandatoryFieldsFuzzed());
    }

    private FuzzingConstraints createFuzzingConstraints(FuzzingData data, FuzzingStrategy strategy, String fuzzedField) {
        boolean hasMinLength = this.hasMinValue(data, fuzzedField) && strategy.getData() != null;
        boolean rootText = data.isRootTextPayload() && "$".equals(fuzzedField);
        boolean hasRequiredFieldsFuzzed = rootText
                ? data.isRequestBodyRequired() : data.getAllRequiredFields().contains(fuzzedField);

        return FuzzingConstraints.builder().hasMinlength(hasMinLength)
                .hasRequiredFieldsFuzzed(hasRequiredFieldsFuzzed).build();
    }

    /**
     * For byte format OpenAPI is expecting a base64 encoded string. We consider this matching any pattern.
     *
     * @param fieldValue  the current value of the field
     * @param data        the current FuzzingData object
     * @param fuzzedField the name of the field being fuzzed
     * @return true if the fuzzed value matches the pattern, false otherwise
     */
    private boolean isFuzzedValueMatchingPattern(Object fieldValue, FuzzingData data, String fuzzedField) {
        if (!this.shouldCheckForFuzzedValueMatchingPattern()) {
            return true;
        }
        Schema<?> fieldSchema = data.getRequestPropertyTypes().get(fuzzedField);
        if (CatsModelUtils.isByteArraySchema(fieldSchema) || fieldValue == null) {
            return true;
        }
        String sanitized = this.sanitizeString(fieldValue);
        if (violatesLengthOrEnumBounds(fieldSchema, sanitized)) {
            return false;
        }
        if (fieldSchema.getPattern() != null) {
            return Pattern.compile(fieldSchema.getPattern()).matcher(sanitized).matches();
        }
        return CatsModelUtils.isValueMatchingFormat(fieldSchema, sanitized);
    }

    private static boolean violatesLengthOrEnumBounds(Schema<?> fieldSchema, String sanitized) {
        if (fieldSchema.getMaxLength() != null && sanitized.length() > fieldSchema.getMaxLength()) {
            return true;
        }
        if (fieldSchema.getMinLength() != null && sanitized.length() < fieldSchema.getMinLength()) {
            return true;
        }
        return fieldSchema.getEnum() != null && !fieldSchema.getEnum().isEmpty()
                && fieldSchema.getEnum().stream().noneMatch(enumVal -> String.valueOf(enumVal).equals(sanitized));
    }

    /**
     * We need to sanitize the fuzzed value before matching it to the pattern as APIs are expected to
     * also sanitize data before validating it.
     *
     * @param fieldValue the initial fuzzed value
     * @return the initial value with unicode control chars removed
     */
    private String sanitizeString(Object fieldValue) {
        return FuzzingStrategy.stripSpecialAndInvisibleChars(String.valueOf(fieldValue));
    }

    private boolean hasMinValue(FuzzingData data, String fuzzedField) {
        Schema<?> fieldSchema = data.getRequestPropertyTypes().get(fuzzedField);
        return fieldSchema != null && fieldSchema.getMinLength() != null && fieldSchema.getMinLength() > 0;
    }

    private ResponseCodeFamily getResultCodeBasedOnMandatoryFieldsFuzzed(boolean mandatoryFieldsFuzzed) {
        return mandatoryFieldsFuzzed ? this.getExpectedHttpCodeWhenRequiredFieldsAreFuzzed() : this.getExpectedHttpCodeWhenOptionalFieldsAreFuzzed();
    }

    /**
     * Checks if the field is skippable for special chars fuzzers.
     * This is true if the field is not a discriminator, does not have an enum defined and is not a reference data field.
     *
     * @param data        the current fuzzing data context
     * @param fuzzedField the name of the field being fuzzed
     * @return true if the field is skippable for special chars fuzzers, false otherwise
     */
    public boolean isFieldSkippableForSpecialCharsFuzzers(FuzzingData data, String fuzzedField) {
        Schema<?> fuzzedFieldSchema = data.getRequestPropertyTypes().get(fuzzedField);
        boolean isRefDataField = FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(), fuzzedField);
        return testCaseListener.isFieldNotADiscriminator(fuzzedField) && fuzzedFieldSchema.getEnum() == null && !isRefDataField;
    }

    /**
     * When sending large or malformed values the payload might not reach the application layer, but rather be rejected by the HTTP server.
     * In those cases response content-type is typically html which will most likely won't match the OpenAPI spec.
     * <p>
     * Override this to return false to avoid content type checking.
     *
     * @param data the current fuzzing data context
     * @return true if the fuzzer should check if the response content type matches the contract, false otherwise
     */
    protected boolean shouldMatchContentType(FuzzingData data) {
        return true;
    }

    /**
     * When sending large or malformed values the payload might not reach the application layer, but rather be rejected by the HTTP server.
     * In those cases response is typically html which will most likely won't match the OpenAPI spec.
     * <p>
     * Override this to return false to avoid response schema checking.
     *
     * @param data the current fuzzing data context
     * @return true if the fuzzer should check if the response matches the schema from the contract, false otherwise
     */
    protected boolean shouldMatchResponseSchema(FuzzingData data) {
        return true;
    }

    /**
     * Sometimes you might not want to check if the fuzzed value is still matching field's pattern.
     * Override this to return false to avoid checking.
     *
     * @return true if the fuzzer should check if the fuzzed values matches field's pattern, false otherwise
     */
    protected boolean shouldCheckForFuzzedValueMatchingPattern() {
        return true;
    }

    /**
     * A simple description of the current data being sent to the service. This will be used as a description in the final report.
     *
     * @return type of data to be sent to the service
     */
    protected abstract String typeOfDataSentToTheService();

    /**
     * What is the expected HTTP code when a required field is fuzzed with an invalid value
     *
     * @return expected HTTP code
     */
    protected abstract ResponseCodeFamily getExpectedHttpCodeWhenRequiredFieldsAreFuzzed();

    /**
     * What is the expected HTTP code when an optional field is fuzzed with an invalid value
     *
     * @return expected HTTP code
     */
    protected abstract ResponseCodeFamily getExpectedHttpCodeWhenOptionalFieldsAreFuzzed();

    /**
     * What is the expected HTTP code when the fuzzed value does not match the supplied Schema pattern (if defined)
     *
     * @return expected HTTP code
     */
    protected abstract ResponseCodeFamily getExpectedHttpCodeWhenFuzzedValueNotMatchesPattern();

    /**
     * What is the fuzzing strategy for the implementing Fuzzer
     *
     * @param data        contains all details related to the current contract path
     * @param fuzzedField the name of the current field being fuzzed
     * @return a list of FuzzingStrategies to be applied by the Fuzzer
     */
    protected abstract List<FuzzingStrategy> getFieldFuzzingStrategy(FuzzingData data, String fuzzedField);

    /**
     * Override this in order to prevent the fuzzer from running for context particular to the given fuzzer.
     *
     * @param data        the current FuzzingData object
     * @param fuzzedField the current field being fuzzed
     * @return true by default
     */
    protected boolean isFuzzerWillingToFuzz(FuzzingData data, String fuzzedField) {
        return true;
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }
}
