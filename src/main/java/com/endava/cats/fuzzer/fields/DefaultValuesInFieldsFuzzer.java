package com.endava.cats.fuzzer.fields;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.FieldsIteratorExecutor;
import com.endava.cats.fuzzer.executor.FieldsIteratorExecutorContext;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.google.gson.JsonPrimitive;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Predicate;

/**
 * Fuzzer that send default values for each field, if defined.
 */
@Singleton
@FieldFuzzer
public class DefaultValuesInFieldsFuzzer implements Fuzzer {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final FieldsIteratorExecutor catsExecutor;

    /**
     * Creates a new DefaultValuesInFieldsFuzzer instance.
     *
     * @param ce the executor
     */
    public DefaultValuesInFieldsFuzzer(FieldsIteratorExecutor ce) {
        this.catsExecutor = ce;
    }

    @Override
    public void fuzz(FuzzingData data) {
        Predicate<Schema<?>> isNotEnum = schema -> schema.getEnum() == null;
        Predicate<Schema<?>> hasDefault = schema -> schema.getDefault() != null;
        BiFunction<Schema<?>, String, List<Object>> fuzzedValueProducer = (schema, field) -> List.of(formatDefaultValue(schema, schema.getDefault()));
        Predicate<String> isNotDiscriminator = catsExecutor::isFieldNotADiscriminator;
        Predicate<String> isFieldInRequestPayload = field -> JsonUtils.isFieldInJson(data.getPayload(), field);

        catsExecutor.execute(
                FieldsIteratorExecutorContext.builder()
                        .scenario("Iterate through each field with default value defined and send happy flow requests.")
                        .fuzzingData(data).fuzzingStrategy(FuzzingStrategy.replace())
                        .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                        .schemaFilter(isNotEnum.and(hasDefault))
                        .fieldFilter(isNotDiscriminator.and(isFieldInRequestPayload))
                        .fuzzValueProducer(fuzzedValueProducer)
                        .skipMessage("It does not have a defined default value.")
                        .logger(logger)
                        .simpleReplaceField(true)
                        .fuzzer(this)
                        .build());
    }

    private static Object formatDefaultValue(Schema<?> schema, Object value) {
        if (value instanceof Date date) {
            return CatsModelUtils.isDateSchema(schema)
                    ? LocalDate.ofInstant(date.toInstant(), ZoneOffset.UTC).toString()
                    : date.toInstant().toString();
        }
        if (value instanceof LocalDate localDate) {
            return localDate.format(DateTimeFormatter.ISO_LOCAL_DATE);
        }
        if (value instanceof OffsetDateTime dateTime) {
            return dateTime.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        }
        if (value instanceof String stringValue && CatsModelUtils.isStringSchema(schema) && JsonUtils.isValidJson(stringValue)) {
            return new JsonPrimitive(stringValue);
        }
        return value;
    }

    @Override
    public String description() {
        return "iterate through each field with default values defined and send a happy flow request";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }
}
