package com.endava.cats.fuzzer.executor;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.QueryParamAliases;
import com.endava.cats.model.RequestTargetResolver;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.FuzzingResult;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.endava.cats.io.ServiceCaller.CATS_REMOVE_FIELD;

/**
 * Executors are meant to be the units that will execute the fuzzer's payloads and facilitate the interaction with all the reporting.
 * <p>
 * <b>
 * They are not responsible for the creation of the payloads, but only for making sure the tests are executed within a testing context
 * and results are reported accordingly.
 * </b>
 * </p>
 * <p>
 * {@code FieldsIteratorExecutor} is an Executor that iterates through all fields and applies the supplied {@code FieldsIteratorExecutorContext#fuzzingStrategy}.
 * This is useful when Fuzzers want to fuzz each request field iteratively.
 * </p>
 * <p>
 * By default, the Executor will call {@code TestCaseListener#reportResult} matching against the supplied {@code FieldsIteratorExecutorContext#expectedResponseCode}.
 * You can also supply {@code FieldsIteratorExecutorContext#schemaFiler} and/or a  {@code FieldsIteratorExecutorContext#fieldFilter}if you want to skip reporting for specific schemas or fields.
 * If {@code matchArguments are supplied} and no {@code FieldsIteratorExecutorContext#expectedResponseCode} the Executor will match the arguments against the response.
 * </p>
 * <p>
 * You must also supply a  {@code FieldsIteratorExecutorContext#fuzzValueProducer} for the Executor that will be used as the source of fuzzing.
 * </p>
 */
@Singleton
public class FieldsIteratorExecutor {

    private final ServiceCaller serviceCaller;
    private final TestCaseListener testCaseListener;
    private final MatchArguments matchArguments;
    private final FilesArguments filesArguments;

    /**
     * Constructs a new instance of FieldsIteratorExecutor.
     *
     * <p>This executor is designed to iterate over fields, leveraging the provided ServiceCaller to make service calls,
     * TestCaseListener for handling test case events, CatsUtil for working with Cats DSL and configurations,
     * MatchArguments for specifying criteria for matching fields, and FilesArguments for handling files-related parameters.</p>
     *
     * @param serviceCaller    The ServiceCaller instance responsible for making service calls during field iteration.
     * @param testCaseListener The TestCaseListener instance responsible for handling test case events.
     * @param ma               The MatchArguments providing criteria for matching fields during iteration.
     * @param fa               The FilesArguments containing parameters related to working with files during iteration.
     */
    @Inject
    public FieldsIteratorExecutor(ServiceCaller serviceCaller, TestCaseListener testCaseListener, MatchArguments ma, FilesArguments fa) {
        this.serviceCaller = serviceCaller;
        this.testCaseListener = testCaseListener;
        this.matchArguments = ma;
        this.filesArguments = fa;
    }

    /**
     * Executes field iteration based on the provided FieldsIteratorExecutorContext.
     *
     * <p>This method processes field iteration by obtaining all fields associated with the HTTP method from the provided
     * FuzzingData. It logs information about all available fields and identifies fields marked for removal based on
     * reference data. The identified fields are then excluded from fuzzing, and additional processing is performed.</p>
     *
     * @param context The FieldsIteratorExecutorContext containing information for field iteration execution,
     *                including FuzzingData, logger, and other relevant parameters.
     */
    public void execute(FieldsIteratorExecutorContext context) {
        Set<String> allFields = new LinkedHashSet<>(context.getFuzzingData().getAllFieldsByHttpMethod());
        context.getLogger().debug("All fields: {}", allFields);
        List<String> fieldsToBeRemoved = FilesArguments.getFieldsToRemoveFromRefData(
                FilesArguments.resolveRefData(filesArguments, context.getFuzzingData().getPath(), context.getFuzzingData().getMethod()));
        context.getLogger().note("The following fields marked as [{}] in refData will not be fuzzed: {}", CATS_REMOVE_FIELD, fieldsToBeRemoved);

        fieldsToBeRemoved.stream()
                .map(field -> QueryParamAliases.resolveLocationSelector(
                        context.getFuzzingData().getQueryParamAliases(), field))
                .forEach(allFields::remove);

        for (String fuzzedField : allFields) {
            Schema<?> fuzzedFieldSchema = context.getFuzzingData().getRequestPropertyTypes().get(fuzzedField);
            if (context.getSchemaFilter().test(fuzzedFieldSchema) && context.getFieldFilter().test(fuzzedField)) {
                for (Object currentValue : context.getFuzzValueProducer().apply(fuzzedFieldSchema, fuzzedField)) {
                    testCaseListener.createAndExecuteTest(context.getLogger(), context.getFuzzer(), () -> executeTestCase(context, fuzzedField, currentValue), context.getFuzzingData());
                }
            } else {
                context.getLogger().debug("Skipping [{}]. " + context.getSkipMessage(), fuzzedField);
            }
        }
    }

    private void executeTestCase(FieldsIteratorExecutorContext context, String fuzzedField, Object currentValue) {
        FuzzingStrategy strategy = context.getFuzzingStrategy().withData(currentValue);
        context.getLogger().debug("Applying [{}] for field [{}]", strategy, fuzzedField);

        String displayField = QueryParamAliases.toWireName(context.getFuzzingData().getQueryParamAliases(), fuzzedField);
        ResponseCodeFamily expectedResponseCode = resolveExpectedResponseCode(context, fuzzedField);
        testCaseListener.addScenario(context.getLogger(), context.getScenario() + " Current field [{}] [{}]", displayField, strategy);
        testCaseListener.addExpectedResult(context.getLogger(), "Should return [{}]",
                expectedResponseCode != null ? expectedResponseCode.asString() : "a response that doesn't match" + matchArguments.getMatchString());

        if (!testCaseListener.shouldContinueExecution(context.getLogger(), expectedResponseCode)) {
            testCaseListener.skipTest(context.getLogger(), "Test skipped due to response code filtering");
            return;
        }

        FuzzingResult fuzzingResult = this.getFuzzingResult(context, fuzzedField, strategy);

        CatsResponse response = serviceCaller.call(
                ServiceData.from(context.getFuzzingData())
                        .payload(fuzzingResult.json())
                        .responseValidationField(displayField)
                        .mutationTargets(RequestTargetResolver.resolvePayloadField(
                                context.getFuzzingData(), fuzzedField))
                        .replaceRefData(context.isReplaceRefData())
                        .build());

        if (expectedResponseCode != null) {
            testCaseListener.reportResult(context.getLogger(), context.getFuzzingData(), response, expectedResponseCode);
        } else if (!testCaseListener.reportRateLimitedResponse(context.getLogger(), context.getFuzzingData(), response)
                && !testCaseListener.reportTruncatedResponse(context.getLogger(), context.getFuzzingData(), response)) {
            if (!matchArguments.isAnyMatchArgumentSupplied() || matchArguments.isMatchResponse(response) || matchArguments.isInputReflected(response, currentValue)) {
                testCaseListener.reportResultError(context.getLogger(), context.getFuzzingData(), CatsResultFactory.Reason.RESPONSE_MATCHES_ARGUMENTS.value(), "Response matches" + matchArguments.getMatchString());
            } else {
                testCaseListener.skipTest(context.getLogger(), "Skipping test as response does not match given matchers!");
            }
        }
    }

    private ResponseCodeFamily resolveExpectedResponseCode(FieldsIteratorExecutorContext context, String fuzzedField) {
        if (context.getExpectedResponseCodeResolver() != null) {
            return context.getExpectedResponseCodeResolver().apply(fuzzedField);
        }
        return context.getExpectedResponseCode();
    }

    private FuzzingResult getFuzzingResult(FieldsIteratorExecutorContext context, String fuzzedField, FuzzingStrategy strategy) {
        if (context.isSimpleReplaceField()) {
            return CatsUtil.justReplaceField(context.getFuzzingData().getPayload(), fuzzedField, strategy.getData());
        }
        return FuzzingStrategy.replaceField(context.getFuzzingData().getPayload(), fuzzedField, strategy);
    }

    /**
     * Checks if a given field is not a discriminator based on information provided by the associated TestCaseListener.
     *
     * <p>This method delegates the determination of whether a field is not a discriminator to the TestCaseListener.
     * It returns true if the associated TestCaseListener confirms that the specified field is not a discriminator;
     * otherwise, it returns false.</p>
     *
     * @param field The field to check for being not a discriminator.
     * @return {@code true} if the field is confirmed not to be a discriminator, {@code false} otherwise.
     */
    public boolean isFieldNotADiscriminator(String field) {
        return this.testCaseListener.isFieldNotADiscriminator(field);
    }

    /**
     * Checks whether the given field is pinned in {@code --refData} for the current path and HTTP method.
     *
     * @param data  the current fuzzing data
     * @param field the field path
     * @return {@code true} if the field has a reference data entry
     */
    public boolean isRefDataField(FuzzingData data, String field) {
        if (data == null) {
            return false;
        }
        return FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(), field)
                || (QueryParamAliases.isAliasedKey(data.getQueryParamAliases(), field)
                        && FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(),
                                "query." + QueryParamAliases.toWireName(data.getQueryParamAliases(), field)))
                || (!data.sendsRequestBody()
                        && QueryParamAliases.hasCollidingWireName(data.getQueryParamAliases(), field)
                        && FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(),
                                "path." + field));
    }

    /**
     * Returns the pinned {@code --refData} value for the given field, excluding {@code cats_remove_field}.
     *
     * @param data  the current fuzzing data
     * @param field the field path
     * @return the pinned reference data value, or empty if not pinned
     */
    public Optional<Object> getRefDataValue(FuzzingData data, String field) {
        if (data == null) {
            return Optional.empty();
        }
        if (QueryParamAliases.isAliasedKey(data.getQueryParamAliases(), field)) {
            Optional<Object> explicit = FilesArguments.resolveRefDataValue(filesArguments, data.getPath(),
                    data.getMethod(), "query." + QueryParamAliases.toWireName(data.getQueryParamAliases(), field));
            if (explicit.isPresent()) {
                return explicit;
            }
        } else if (!data.sendsRequestBody()
                && QueryParamAliases.hasCollidingWireName(data.getQueryParamAliases(), field)) {
            Optional<Object> explicit = FilesArguments.resolveRefDataValue(
                    filesArguments, data.getPath(), data.getMethod(), "path." + field);
            if (explicit.isPresent()) {
                return explicit;
            }
        }
        return FilesArguments.resolveRefDataValue(filesArguments, data.getPath(), data.getMethod(), field);
    }
}
