package com.endava.cats.fuzzer.fields.base;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.generator.format.api.ValidDataFormat;
import com.endava.cats.generator.simple.StringGenerator;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Abstract base class for fuzzers targeting exact values in fields.
 * Extends the {@link BaseBoundaryFieldFuzzer} class and provides a constructor
 * to initialize common dependencies for fuzzing exact values in fields.
 */
public abstract class ExactValuesInFieldsFuzzer extends BaseBoundaryFieldFuzzer {
    private final ValidDataFormat validDataFormat;

    /**
     * Constructor for initializing common dependencies for fuzzing exact values in fields.
     *
     * @param sc The {@link ServiceCaller} used to make service calls.
     * @param lr The {@link TestCaseListener} for reporting test case events.
     * @param cp The {@link FilesArguments} for file-related arguments.
     */
    protected ExactValuesInFieldsFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp) {
        this(sc, lr, cp, null);
    }

    /**
     * Constructor for initializing common dependencies including {@link ValidDataFormat}.
     *
     * @param sc              The {@link ServiceCaller} used to make service calls.
     * @param lr              The {@link TestCaseListener} for reporting test case events.
     * @param cp              The {@link FilesArguments} for file-related arguments.
     * @param validDataFormat Optional format generator registry used for semantic property values.
     */
    protected ExactValuesInFieldsFuzzer(ServiceCaller sc, TestCaseListener lr, FilesArguments cp, ValidDataFormat validDataFormat) {
        super(sc, lr, cp);
        this.validDataFormat = validDataFormat;
    }

    @Override
    public String typeOfDataSentToTheService() {
        return String.format("exact %s size values", this.exactValueTypeString());
    }

    @Override
    public List<String> getSchemaTypesTheFuzzerWillApplyTo() {
        return List.of("string");
    }

    /**
     * This method will generate a boundary value based on the supplied schema.
     * There are 2 cases when this method gets involved (see {@link BaseBoundaryFieldFuzzer#isFieldFuzzable(String, FuzzingData)}):
     * <ol>
     *     <li>When the schema has left or right boundaries defined</li>
     *     <li>When the field has a defined format and the format is recognizable</li>
     * </ol>
     * <p>
     * The method will generate a boundary value only if there is a left or right boundary defined.
     * It won't generate values if the format is recognized, but it doesn't have any boundaries defined,
     * as those scenarios are already covered by the HappyPathFuzzer.
     *
     * @param schema used to extract boundary information
     * @return null of the schema has proper boundaries defined or a generated string value matching the boundaries otherwise
     */
    @Override
    public Object getBoundaryValue(Schema schema) {
        return getStringBoundaryValue(schema, null);
    }

    @Override
    protected Object getBoundaryValue(Schema schema, String fuzzedField) {
        if (!getSchemaTypesTheFuzzerWillApplyTo().contains("string")) {
            return getBoundaryValue(schema);
        }
        return getStringBoundaryValue(schema, fuzzedField);
    }

    private Object getStringBoundaryValue(Schema schema, String fuzzedField) {
        Number fromSchemaLength = getExactMethod().apply(schema);
        if (fromSchemaLength == null) {
            logger.debug("Null value for applied boundary function!");
            return null;
        }
        logger.debug("Length from schema {}", fromSchemaLength);
        /* Sometimes the regex generators will generate weird chars at the beginning or end of string.
          So we generate a larger one and substring the right size. */
        try {
            return generateWithAdjustedLength(schema, fuzzedField, 0);
        } catch (IllegalArgumentException _) {
            try {
                return generateWithAdjustedLength(schema, fuzzedField, 15);
            } catch (Exception _) {
                testCaseListener.recordError("Fuzzer %s could not generate a value for patten %s, min %s, max %s"
                        .formatted(this.getClass().getSimpleName(), schema.getPattern(), schema.getMinLength(), schema.getMaxLength()));
                return null;
            }
        }
    }

    private String generateWithAdjustedLength(Schema schema, String fuzzedField, int adjustedLength) {
        Number fromSchemaLength = getExactMethod().apply(schema);
        if (fromSchemaLength.intValue() <= 0) {
            return "";
        }
        String pattern = schema.getPattern() != null ? schema.getPattern() : StringGenerator.ALPHANUMERIC_PLUS;

        int fromSchemaLengthAdjusted = (fromSchemaLength.intValue() > Integer.MAX_VALUE / 100 - adjustedLength) ? Integer.MAX_VALUE / 100 : fromSchemaLength.intValue();
        if (adjustedLength == 0 && validDataFormat != null && !CatsModelUtils.isByteArraySchema(schema)) {
            Optional<String> formatGenerated = validDataFormat.generateExactLength(schema, fuzzedField, fromSchemaLengthAdjusted);
            if (formatGenerated.isPresent()) {
                return formatGenerated.get();
            }
        }
        int generatedStringLength = fromSchemaLengthAdjusted + adjustedLength;

        String generated = StringGenerator.generateExactLength(schema, pattern, generatedStringLength);
        logger.debug("Generated value: {}, fromSchemaAdjusted: {}", generated, fromSchemaLengthAdjusted);

        if (generated.isEmpty()) {
            return generated;
        }
        if (CatsModelUtils.isByteArraySchema(schema)) {
            return Base64.getEncoder().encodeToString(generated.getBytes(StandardCharsets.UTF_8));
        }
        if (fromSchemaLengthAdjusted > 0) {
            return generated.substring(0, fromSchemaLengthAdjusted);
        }

        return generated;
    }

    @Override
    public boolean hasBoundaryDefined(String fuzzedField, FuzzingData data) {
        Schema schema = data.getRequestPropertyTypes().get(fuzzedField);
        boolean isRefDataField = FilesArguments.isRefDataField(filesArguments, data.getPath(), data.getMethod(), fuzzedField);
        return !isRefDataField && getExactMethod().apply(schema) != null && StringUtils.isBlank(schema.getFormat());
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenRequiredFieldsAreFuzzed() {
        return ResponseCodeFamilyPredefined.TWOXX;
    }

    @Override
    public ResponseCodeFamily getExpectedHttpCodeWhenOptionalFieldsAreFuzzed() {
        return ResponseCodeFamilyPredefined.TWOXX;
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return Arrays.asList(HttpMethod.GET, HttpMethod.DELETE);
    }

    @Override
    public String description() {
        return String.format("iterate through each %s fields that have %s defined and send values matching the %s size/value",
                getSchemaTypesTheFuzzerWillApplyTo(), exactValueTypeString(), exactValueTypeString());
    }

    protected static Object normalizeNumericBoundary(Schema<?> schema, Number value) {
        if (!(value instanceof BigDecimal bd)) {
            return value;
        }
        if (CatsModelUtils.isIntegerSchema(schema) && bd.stripTrailingZeros().scale() <= 0) {
            return bd.setScale(0, RoundingMode.UNNECESSARY);
        }
        return bd.scale() < 0 ? bd.setScale(0, RoundingMode.UNNECESSARY) : bd;
    }

    /**
     * Either minimum or maximum String.
     *
     * @return minimum or maximum string
     */
    protected abstract String exactValueTypeString();

    /**
     * The exact Function used to generate the exact values. This is either getMinimum, getMaximum, getMinLength or getMaxLength.
     *
     * @return the function to apply to get the exact value
     */
    protected abstract Function<Schema, Number> getExactMethod();
}